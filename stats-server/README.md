# Klyd stats server

Small Go service that receives the weekly Klyd statistics snapshot and stores it
on the Redmi host.

- Listen: `127.0.0.1:8002`
- Public route: `https://nolejje.rival-afk.com:8443/klyd/stats`
  (nginx -> `127.0.0.1:18004` -> reverse SSH tunnel -> Redmi `127.0.0.1:8002`)
- Storage: `~/klyd-stats/data/devices/<device_id>/<timestamp>.json`
  plus `latest.json` and `index.jsonl`
- Operator summary: `GET /klyd/stats/summary?limit=20`
  (aggregates every device's `latest.json`; requires
  `X-Klyd-Stats-Token: $KLYD_STATS_ADMIN_TOKEN`)

The service is intentionally loopback-only; the only public entry point is the
existing nginx TLS terminator on the VPS.

## Run on the Redmi

```sh
# binary
mkdir -p ~/klyd-stats
cp klyd-stats ~/klyd-stats/
chmod +x ~/klyd-stats/klyd-stats

# runsv service
mkdir -p ~/../usr/var/service/klyd-stats
cat > ~/../usr/var/service/klyd-stats/run <<'EOF'
#!/data/data/com.termux/files/usr/bin/sh
export HOME=/data/data/com.termux/files/home
export KLYD_STATS_ADDR=127.0.0.1:8002
export KLYD_STATS_DIR=$HOME/klyd-stats/data
export KLYD_STATS_ADMIN_TOKEN=change-me
exec $HOME/klyd-stats/klyd-stats >> $HOME/klyd-stats/server.log 2>&1
EOF
chmod +x ~/../usr/var/service/klyd-stats/run
```

`runsvdir` picks the new directory up automatically.

Query the aggregate from any machine:

```sh
curl -H "X-Klyd-Stats-Token: $KLYD_STATS_ADMIN_TOKEN" \
  "https://nolejje.rival-afk.com:8443/klyd/stats/summary?limit=20"
```

## Build

```sh
./build.sh              # linux/arm, GOARM=7
GOARCH=amd64 ./build.sh # local test build
```

## Environment

| Variable | Default | Meaning |
| --- | --- | --- |
| `KLYD_STATS_ADDR` | `127.0.0.1:8002` | listen address |
| `KLYD_STATS_DIR` | `~/klyd-stats/data` | storage root |
| `KLYD_STATS_TOKEN` | empty | optional write token (`X-Klyd-Stats-Token`) |
| `KLYD_STATS_ADMIN_TOKEN` | empty | summary token; if empty only direct loopback reads are allowed |
| `KLYD_STATS_RETENTION_DAYS` | `730` | delete old snapshots |
