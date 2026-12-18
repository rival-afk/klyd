# Klyd sync relay

WebSocket relay for Klyd device sync. Devices authenticate with the rival account
cookie, announce only their library revision timestamp, and then exchange manifests
and audio bytes through the relay.

- Listen: `0.0.0.0:8791` on the VPS
- Public path: `wss://nolejje.rival-afk.com:8443/klyd/ws`
  (nginx `location /klyd/` -> `127.0.0.1:8791/`)
- Health: `https://nolejje.rival-afk.com:8443/klyd/health`
- Transport: JSON control frames plus binary audio chunks over the same WebSocket
- Storage: none. Presence is in memory only and disappears on disconnect. Manifests
  and audio bytes are forwarded immediately and never written to disk by the relay.

## Protocol

1. Client connects with `?deviceId=...&name=...` and the rival `Cookie` header.
2. Client sends `{"type":"state","state":{"updatedAt":<library timestamp>}}`.
3. Server broadcasts `peers` containing the connected devices of the same account.
4. The device that pressed Synchronize compares timestamps with the newest peer and
   either sends its `manifest` or sends `sync-request` so the newer peer sends it.
5. The receiver replies with `request` for missing files. The sender emits
   `file-start`, binary chunks, `file-end` and finally `sync-done`.
6. Binary frames are prefixed with the sender device id (2-byte big-endian length +
   UTF-8 id) so the receiver can attribute chunks.

The server keeps only `{ws, name, state:{updatedAt}, last_seen, transfer_target}` per
device while connected. It never persists state.

## Deploy

```sh
cp sync_server.py /root/klyd-sync/sync_server.py
cp klyd-sync.service /etc/systemd/system/klyd-sync.service
systemctl daemon-reload
systemctl enable --now klyd-sync
curl -sS http://127.0.0.1:8791/health
```

Nginx on the VPS needs a WebSocket-capable `/klyd/` location:

```nginx
location /klyd/ {
    proxy_pass http://127.0.0.1:8791/;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_read_timeout 3600s;
    proxy_send_timeout 3600s;
}
```

The relay uses `aiohttp` (available from the system Python on the VPS). Override
`SYNC_PORT` or `SYNC_AUTH_ME` in the service environment for testing.
