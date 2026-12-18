#!/usr/bin/env python3
"""Klyd sync relay.

Devices authenticate with their rival account and connect over WebSocket. The relay forwards
presence and sync frames between devices of the same account in memory. Library manifests and
audio bytes pass through but are never stored on disk or retained after forwarding.
"""
import asyncio
import json
import os
import struct
import time

import aiohttp
from aiohttp import web

AUTH_ME = os.environ.get("SYNC_AUTH_ME", "https://auth.rival-afk.com/v1/web/me")
PORT = int(os.environ.get("SYNC_PORT", "8791"))
MAX_MSG_SIZE = 8 * 1024 * 1024
VERSION = "2.0.0"

# account -> device_id -> {ws, name, state, last_seen, lock, transfer_target}
devices: dict[str, dict[str, dict]] = {}


async def account_of(cookie: str) -> str | None:
    if not cookie:
        return None
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8)) as session:
            async with session.get(AUTH_ME, headers={"Cookie": cookie}) as resp:
                if resp.status != 200:
                    return None
                data = await resp.json(content_type=None)
                for key in ("username", "user", "login", "id", "sub"):
                    if isinstance(data, dict) and data.get(key):
                        return str(data[key])
                return json.dumps(data, sort_keys=True)
    except Exception:
        return None


async def send_json(ws: web.WebSocketResponse, payload: dict, lock: asyncio.Lock | None = None) -> bool:
    if ws.closed:
        return False
    text = json.dumps(payload, separators=(",", ":"))
    try:
        if lock is not None:
            async with lock:
                if ws.closed:
                    return False
                await ws.send_str(text)
        else:
            await ws.send_str(text)
        return True
    except Exception:
        return False


async def broadcast_peers(account: str) -> None:
    bucket = devices.get(account)
    if not bucket:
        return
    peers = [
        {
            "deviceId": did,
            "name": info["name"],
            "state": info["state"],
        }
        for did, info in bucket.items()
        if info["state"] is not None
    ]
    message = {"type": "peers", "peers": peers}
    for info in list(bucket.values()):
        await send_json(info["ws"], message, info["lock"])


async def handle_text(account: str, device_id: str, info: dict, data: dict) -> None:
    kind = data.get("type")
    if kind == "state":
        # Presence is intentionally tiny: only the library revision timestamp, never the manifest.
        raw = data.get("state")
        updated = 0
        if isinstance(raw, dict):
            try:
                updated = int(raw.get("updatedAt", 0))
            except Exception:
                updated = 0
        info["state"] = {"updatedAt": updated}
        info["last_seen"] = time.time()
        await broadcast_peers(account)
        return

    target = data.get("target")
    if not isinstance(target, str) or not target or target == device_id:
        return
    bucket = devices.get(account, {})
    target_info = bucket.get(target)
    if target_info is None or target_info["ws"].closed:
        await send_json(info["ws"], {"type": "error", "message": "peer offline"}, info["lock"])
        return

    if kind == "file-start":
        info["transfer_target"] = target
    info["last_seen"] = time.time()

    forwarded = dict(data)
    forwarded["from"] = device_id
    ok = await send_json(target_info["ws"], forwarded, target_info["lock"])
    if not ok:
        await send_json(info["ws"], {"type": "error", "message": "peer offline"}, info["lock"])
        if kind == "file-start":
            info["transfer_target"] = None
        return
    if kind in ("file-end", "sync-done"):
        info["transfer_target"] = None


async def handle_binary(account: str, device_id: str, info: dict, payload: bytes) -> None:
    target = info.get("transfer_target")
    if not target:
        return
    target_info = devices.get(account, {}).get(target)
    if target_info is None or target_info["ws"].closed:
        info["transfer_target"] = None
        return
    sender = device_id.encode("utf-8")
    if len(sender) > 65535:
        return
    # Binary frames carry the sender id so the receiver can route concurrent incoming files.
    header = struct.pack(">H", len(sender)) + sender
    async with target_info["lock"]:
        if target_info["ws"].closed:
            return
        try:
            await target_info["ws"].send_bytes(header + payload)
        except Exception:
            return
    info["last_seen"] = time.time()


async def cleanup(account: str, device_id: str, ws: web.WebSocketResponse) -> None:
    bucket = devices.get(account)
    if not bucket:
        return
    current = bucket.get(device_id)
    if current is None or current["ws"] is not ws:
        return
    info = bucket.pop(device_id)
    if not bucket:
        devices.pop(account, None)
        return

    peer_message = {"type": "sync-error", "from": device_id, "message": "peer disconnected"}
    for peer in list(bucket.values()):
        if peer.get("transfer_target") == device_id:
            peer["transfer_target"] = None
            await send_json(peer["ws"], peer_message, peer["lock"])

    target = info.get("transfer_target")
    if target and target in bucket:
        await send_json(
            bucket[target]["ws"],
            {"type": "sync-error", "from": device_id, "message": "sender disconnected"},
            bucket[target]["lock"],
        )
    await broadcast_peers(account)


async def ws_handler(request: web.Request) -> web.WebSocketResponse:
    ws = web.WebSocketResponse(heartbeat=25, max_msg_size=MAX_MSG_SIZE)
    await ws.prepare(request)
    account = await account_of(request.headers.get("Cookie", ""))
    if account is None:
        await send_json(ws, {"type": "error", "message": "auth required"})
        await ws.close(code=4001, message=b"auth required")
        return ws

    device_id = request.query.get("deviceId", "").strip()[:128]
    name = request.query.get("name", "device")[:80]
    if not device_id:
        await ws.close(code=4000, message=b"deviceId required")
        return ws

    bucket = devices.setdefault(account, {})
    old = bucket.get(device_id)
    if old is not None and old["ws"] is not ws:
        old_ws = old["ws"]
        if not old_ws.closed:
            try:
                await old_ws.close(code=4002, message=b"replaced")
            except Exception:
                pass

    info = {
        "ws": ws,
        "name": name,
        "state": None,
        "last_seen": time.time(),
        "lock": asyncio.Lock(),
        "transfer_target": None,
    }
    bucket[device_id] = info

    try:
        async for msg in ws:
            if msg.type == aiohttp.WSMsgType.TEXT:
                try:
                    data = json.loads(msg.data)
                except Exception:
                    continue
                if not isinstance(data, dict):
                    continue
                await handle_text(account, device_id, info, data)
            elif msg.type == aiohttp.WSMsgType.BINARY:
                await handle_binary(account, device_id, info, msg.data)
            elif msg.type in (
                aiohttp.WSMsgType.ERROR,
                aiohttp.WSMsgType.CLOSE,
                aiohttp.WSMsgType.CLOSED,
            ):
                break
    finally:
        await cleanup(account, device_id, ws)
    return ws


async def health(request: web.Request) -> web.Response:
    return web.json_response(
        {
            "status": "ok",
            "version": VERSION,
            "accounts": len(devices),
            "devices": sum(len(v) for v in devices.values()),
            "note": "in-memory relay only; manifests and music are not stored on disk",
        }
    )


def create_app() -> web.Application:
    app = web.Application()
    app.router.add_get("/", health)
    app.router.add_get("/health", health)
    app.router.add_get("/ws", ws_handler)
    return app


app = create_app()

if __name__ == "__main__":
    print(f"Klyd sync relay {VERSION} on 0.0.0.0:{PORT}", flush=True)
    web.run_app(app, host="0.0.0.0", port=PORT)
