// Klyd stats receiver.
//
// Stores weekly anonymous listening-statistics snapshots on the Redmi host.
// Runs as an Android/Termux service, listens on loopback and is exposed through
// the existing reverse SSH tunnel + nginx location /klyd/stats.
package main

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	maxBodyBytes = 8 << 20
	version      = "1.1.0"
)

var deviceRe = regexp.MustCompile(`^[A-Za-z0-9._-]{1,80}$`)

type config struct {
	addr          string
	dir           string
	token         string
	adminToken    string
	retentionDays int
}

type reportMeta struct {
	Type       string          `json:"type"`
	Level      string          `json:"level"`
	Project    string          `json:"project"`
	Timestamp  string          `json:"timestamp"`
	AppVersion string          `json:"app_version"`
	DeviceID   string          `json:"device_id"`
	Device     string          `json:"device"`
	OS         string          `json:"os"`
	Platform   string          `json:"platform"`
	Stats      json.RawMessage `json:"stats"`
}

type server struct {
	cfg     config
	started time.Time
	mu      sync.Mutex
	hits    map[string][]time.Time
}

func main() {
	cfg := config{
		addr:          env("KLYD_STATS_ADDR", "127.0.0.1:8002"),
		dir:           env("KLYD_STATS_DIR", defaultDir()),
		token:         os.Getenv("KLYD_STATS_TOKEN"),
		adminToken:    os.Getenv("KLYD_STATS_ADMIN_TOKEN"),
		retentionDays: envInt("KLYD_STATS_RETENTION_DAYS", 730),
	}
	if err := os.MkdirAll(cfg.dir, 0o700); err != nil {
		log.Fatalf("cannot create data dir: %v", err)
	}

	srv := &server{
		cfg:     cfg,
		started: time.Now(),
		hits:    make(map[string][]time.Time),
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/klyd/stats", srv.handleStats)
	mux.HandleFunc("/klyd/stats/summary", srv.handleSummary)
	mux.HandleFunc("/klyd/stats/health", srv.handleHealth)
	mux.HandleFunc("/health", srv.handleHealth)

	httpServer := &http.Server{
		Addr:              cfg.addr,
		Handler:           withCommonHeaders(mux),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       30 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       60 * time.Second,
	}

	go srv.cleanupLoop()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	go func() {
		<-stop
		log.Printf("shutting down")
		_ = httpServer.Close()
	}()

	log.Printf("klyd-stats %s listening on %s, data=%s", version, cfg.addr, cfg.dir)
	if err := httpServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatalf("listen: %v", err)
	}
}

func (s *server) handleStats(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if !s.allow(clientIP(r)) {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{
			"ok":    false,
			"error": "too many reports",
		})
		return
	}
	if s.cfg.token != "" {
		got := []byte(r.Header.Get("X-Klyd-Stats-Token"))
		want := []byte(s.cfg.token)
		if len(got) != len(want) || subtle.ConstantTimeCompare(got, want) != 1 {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"ok": false, "error": "unauthorized"})
			return
		}
	}

	r.Body = http.MaxBytesReader(w, r.Body, maxBodyBytes)
	raw, err := io.ReadAll(r.Body)
	if err != nil {
		writeJSON(w, http.StatusRequestEntityTooLarge, map[string]any{
			"ok":    false,
			"error": "body too large",
		})
		return
	}

	if !json.Valid(raw) {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid json"})
		return
	}
	var meta reportMeta
	if err := json.Unmarshal(raw, &meta); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid json"})
		return
	}
	if meta.Type != "stats" || meta.Project != "klyd" {
		writeJSON(w, http.StatusBadRequest, map[string]any{
			"ok":    false,
			"error": "expected type=stats, project=klyd",
		})
		return
	}
	if !deviceRe.MatchString(meta.DeviceID) {
		writeJSON(w, http.StatusBadRequest, map[string]any{
			"ok":    false,
			"error": "invalid device_id",
		})
		return
	}
	if len(meta.Stats) == 0 || string(meta.Stats) == "null" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "missing stats"})
		return
	}
	var probe map[string]any
	if err := json.Unmarshal(meta.Stats, &probe); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid stats object"})
		return
	}

	now := time.Now().UTC()
	file, err := s.store(meta, raw, now)
	if err != nil {
		log.Printf("store failed for %s: %v", meta.DeviceID, err)
		writeJSON(w, http.StatusInternalServerError, map[string]any{"ok": false, "error": "storage error"})
		return
	}
	log.Printf(
		"stored stats device=%s platform=%s version=%s bytes=%d file=%s",
		meta.DeviceID, meta.Platform, meta.AppVersion, len(raw), filepath.Base(file),
	)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          true,
		"received_at": now.Format(time.RFC3339),
		"device_id":   meta.DeviceID,
	})
}

func (s *server) handleHealth(w http.ResponseWriter, r *http.Request) {
	devices := 0
	if entries, err := os.ReadDir(filepath.Join(s.cfg.dir, "devices")); err == nil {
		for _, entry := range entries {
			if entry.IsDir() {
				devices++
			}
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"status":         "ok",
		"version":        version,
		"devices":        devices,
		"storage":        "redmi",
		"data_dir":       s.cfg.dir,
		"uptime_seconds": int(time.Since(s.started).Seconds()),
		"time":           time.Now().UTC().Format(time.RFC3339),
	})
}

func (s *server) store(meta reportMeta, raw []byte, now time.Time) (string, error) {
	devDir := filepath.Join(s.cfg.dir, "devices", meta.DeviceID)
	if err := os.MkdirAll(devDir, 0o700); err != nil {
		return "", err
	}
	name := now.Format("20060102T150405Z") + ".json"
	path := filepath.Join(devDir, name)
	if err := writeAtomic(path, raw); err != nil {
		return "", err
	}
	if err := writeAtomic(filepath.Join(devDir, "latest.json"), raw); err != nil {
		return "", err
	}

	indexLine, _ := json.Marshal(map[string]any{
		"received_at": now.Format(time.RFC3339),
		"device_id":   meta.DeviceID,
		"platform":    meta.Platform,
		"app_version": meta.AppVersion,
		"file":        filepath.ToSlash(filepath.Join("devices", meta.DeviceID, name)),
		"bytes":       len(raw),
	})

	s.mu.Lock()
	defer s.mu.Unlock()
	f, err := os.OpenFile(
		filepath.Join(s.cfg.dir, "index.jsonl"),
		os.O_CREATE|os.O_APPEND|os.O_WRONLY,
		0o600,
	)
	if err != nil {
		return "", err
	}
	defer f.Close()
	if _, err := f.Write(append(indexLine, '\n')); err != nil {
		return "", err
	}
	return path, nil
}

func (s *server) allow(ip string) bool {
	const window = 10 * time.Minute
	const limit = 12
	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	list := s.hits[ip]
	kept := list[:0]
	for _, t := range list {
		if now.Sub(t) < window {
			kept = append(kept, t)
		}
	}
	if len(kept) >= limit {
		s.hits[ip] = kept
		return false
	}
	s.hits[ip] = append(kept, now)
	if len(s.hits) > 4096 {
		for key, times := range s.hits {
			if len(times) == 0 || now.Sub(times[len(times)-1]) > window {
				delete(s.hits, key)
			}
		}
	}
	return true
}

func (s *server) cleanupLoop() {
	s.cleanup()
	ticker := time.NewTicker(24 * time.Hour)
	defer ticker.Stop()
	for range ticker.C {
		s.cleanup()
	}
}

func (s *server) cleanup() {
	if s.cfg.retentionDays <= 0 {
		return
	}
	cutoff := time.Now().Add(-time.Duration(s.cfg.retentionDays) * 24 * time.Hour)
	root := filepath.Join(s.cfg.dir, "devices")
	_ = filepath.WalkDir(root, func(path string, entry os.DirEntry, err error) error {
		if err != nil || entry.IsDir() {
			return nil
		}
		if filepath.Base(path) == "latest.json" || !strings.HasSuffix(path, ".json") {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return nil
		}
		if info.ModTime().Before(cutoff) {
			_ = os.Remove(path)
		}
		return nil
	})
}

func writeAtomic(path string, data []byte) error {
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func withCommonHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Cache-Control", "no-store")
		next.ServeHTTP(w, r)
	})
}

func clientIP(r *http.Request) string {
	if forwarded := r.Header.Get("X-Forwarded-For"); forwarded != "" {
		if ip, _, ok := strings.Cut(forwarded, ","); ok {
			return strings.TrimSpace(ip)
		}
		return strings.TrimSpace(forwarded)
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func defaultDir() string {
	home, err := os.UserHomeDir()
	if err != nil || home == "" {
		home = "/data/data/com.termux/files/home"
	}
	return filepath.Join(home, "klyd-stats", "data")
}

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

func envInt(key string, fallback int) int {
	value := os.Getenv(key)
	if value == "" {
		return fallback
	}
	n, err := strconv.Atoi(value)
	if err != nil {
		return fallback
	}
	return n
}
