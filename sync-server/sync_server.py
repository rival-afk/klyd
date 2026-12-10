#!/usr/bin/env python3
"""Klyd sync orchestrator.

The server only carries signalling (peer presence, WebRTC SDP/ICE). Music bytes are sent
device-to-device over WebRTC DataChannels and are never uploaded to or stored on this server.
"""
import asyncio
import json
import os
import time

import aiohttp
from aiohttp import web

AUTH_ME = "https://auth.rival-afk.com/v1/web/me"
PORT = int(os.environ.get("SYNC_PORT", "8791"))

# account -> device_id -> {"ws": ws, "name": str, "state": dict, "last_seen": float}
devices: dict[str, dict[str, dict]] = {}
ws_account: dict[web.WebSocketResponse, tuple[str, str]] = {}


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


async def broadcast_peers(account: str) -> None:
    peers = [
        {
            "deviceId": did,
            "name": info["name"],
            "state": info.get("state", {}),
        }
        for did, info in devices.get(account, {}).items()
    ]
    message = json.dumps({"type": "peers", "peers": peers})
    for did, info in list(devices.get(account, {}).items()):
        ws = info["ws"]
        if not ws.closed:
            try:
                await ws.send_str(message)
            except Exception:
                pass


async def ws_handler(request: web.Request) -> web.WebSocketResponse:
    ws = web.WebSocketResponse(heartbeat=25)
    await ws.prepare(request)
    cookie = request.headers.get("Cookie", "")
    account = await account_of(cookie)
    if account is None:
        await ws.send_json({"type": "error", "message": "auth required"})
        await ws.close()
        return ws

    device_id = request.query.get("deviceId", "").strip()
    name = request.query.get("name", "device")[:80]
    state_raw = request.query.get("state", "{}")
    try:
        state = json.loads(state_raw)
    except Exception:
        state = {}
    if not device_id:
        await ws.close()
        return ws

    bucket = devices.setdefault(account, {})
    bucket[device_id] = {"ws": ws, "name": name, "state": state, "last_seen": time.time()}
    ws_account[ws] = (account, device_id)
    await broadcast_peers(account)

    try:
        async for msg in ws:
            if msg.type != aiohttp.WSMsgType.TEXT:
                continue
            try:
                data = json.loads(msg.data)
            except Exception:
                continue
            kind = data.get("type")
            if kind == "state":
                if device_id in bucket:
                    bucket[device_id]["state"] = data.get("state", {})
                await broadcast_peers(account)
                continue
            target = data.get("target")
            if not target or target not in bucket:
                continue
            # Signalling only. No audio bytes ever pass through this server.
            forwarded = dict(data)
            forwarded["from"] = device_id
            target_ws = bucket[target]["ws"]
            if not target_ws.closed:
                await target_ws.send_json(forwarded)
    finally:
        bucket.pop(device_id, None)
        ws_account.pop(ws, None)
        if not bucket:
            devices.pop(account, None)
        await broadcast_peers(account)
    return ws


async def health(request: web.Request) -> web.Response:
    return web.json_response(
        {
            "status": "ok",
            "accounts": len(devices),
            "devices": sum(len(v) for v in devices.values()),
            "note": "signalling only; no music is stored or transferred here",
        }
    )


app = web.Application()
app.router.add_get("/health", health)
app.router.add_get("/ws", ws_handler)

if __name__ == "__main__":
    print(f"Klyd sync orchestrator on 0.0.0.0:{PORT}", flush=True)
    web.run_app(app, host="0.0.0.0", port=PORT)
