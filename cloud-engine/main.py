"""ATHENS v3.0 Cloud Engine — Zero-dependency Async HTTP + RFC 6455 WebSocket + MCP JSON-RPC 2.0 + Firestore REST API.

Features:
- Standard MCP JSON-RPC 2.0 methods (initialize, notifications/initialized, ping, tools/list, tools/call)
- Direct ATHENS JSON-RPC 2.0 methods:
  * athens.firestore.write / athens.firestore.read / athens.firestore.list
  * athens.sub_agent.list / athens.sub_agent.status / athens.sub_agent.command
- Active Keep-Alive heartbeat broadcast (system.heartbeat every 15s) to all connected WebSocket clients
- SIGTERM / graceful shutdown pre-shutdown alert broadcast (system.pre_shutdown_alert)
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import json
import os
import signal
import struct
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timezone
from typing import Any

FIRESTORE_PROJECT_ID = os.environ.get("FIRESTORE_PROJECT_ID", "waking-inn-mfx4d")
FIRESTORE_DATABASE_ID = os.environ.get("FIRESTORE_DATABASE_ID", "athens-db")
PORT = int(os.environ.get("PORT", os.environ.get("MCP_PORT", "8080")))
MCP_PORT = int(os.environ.get("MCP_PORT", str(PORT)))
WS_PORT = int(os.environ.get("WS_PORT", str(PORT)))
HEARTBEAT_INTERVAL_SEC = 15

COLLECTIONS = (
    "sub_agent_memory",
    "sub_agent_state",
    "task_queue",
    "audit_log",
)

WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

active_ws_clients: set[asyncio.StreamWriter] = set()
_ws_seq_counter = 0

MCP_TOOLS: list[dict[str, Any]] = [
    {
        "name": "memory_write",
        "description": "Write a memory entry into the Firestore sub_agent_memory collection, preserving all metadata fields.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "document_id": {"type": "string"},
                "ownerId": {"type": "string"},
                "agentId": {"type": "string"},
                "namespace": {"type": "string", "default": "episodic"},
                "title": {"type": "string"},
                "content": {"type": "string"},
                "sourceType": {"type": "string"},
                "sourceAppLabel": {"type": "string"},
                "importance": {"type": "integer"},
                "contentHash": {"type": "string"},
                "tags": {"type": "array", "items": {"type": "string"}},
            },
            "required": ["agentId", "content"],
        },
    },
    {
        "name": "memory_query",
        "description": "Query recent memory entries from sub_agent_memory.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "limit": {"type": "integer", "default": 20},
            },
        },
    },
    {
        "name": "state_update",
        "description": "Upsert a sub-agent runtime state in sub_agent_state.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "ownerId": {"type": "string"},
                "agentId": {"type": "string"},
                "status": {"type": "string"},
                "currentTaskId": {"type": "string"},
                "checkpoint": {"type": "object"},
            },
            "required": ["agentId", "status"],
        },
    },
    {
        "name": "state_get",
        "description": "Fetch a sub-agent runtime state from sub_agent_state.",
        "inputSchema": {
            "type": "object",
            "properties": {"agentId": {"type": "string"}},
            "required": ["agentId"],
        },
    },
    {
        "name": "task_enqueue",
        "description": "Enqueue a task in the Firestore task_queue collection.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "ownerId": {"type": "string"},
                "taskType": {"type": "string"},
                "priority": {"type": "integer", "default": 0},
                "payload": {"type": "object"},
            },
            "required": ["taskType"],
        },
    },
    {
        "name": "task_list",
        "description": "List tasks from the Firestore task_queue collection.",
        "inputSchema": {
            "type": "object",
            "properties": {"limit": {"type": "integer", "default": 20}},
        },
    },
    {
        "name": "audit_log_write",
        "description": "Append an audit trail record into the Firestore audit_log collection.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "ownerId": {"type": "string"},
                "actor": {"type": "string"},
                "action": {"type": "string"},
                "outcome": {"type": "string", "default": "success"},
                "metadata": {"type": "object"},
            },
            "required": ["actor", "action"],
        },
    },
]


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def utc_now_ms() -> int:
    return int(time.time() * 1000)


def next_ws_seq() -> int:
    global _ws_seq_counter
    _ws_seq_counter += 1
    return _ws_seq_counter


def make_ws_envelope(
    msg_type: str,
    payload: dict[str, Any],
    dst: str = "broadcast",
    correlation_id: str | None = None,
) -> dict[str, Any]:
    return {
        "msg_id": str(uuid.uuid4()),
        "ts": utc_now_ms(),
        "src": "athens-engine",
        "dst": dst,
        "type": msg_type,
        "payload": payload,
        "seq": next_ws_seq(),
        "correlation_id": correlation_id,
    }


def _get_metadata_token() -> str:
    req = urllib.request.Request(
        "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token",
        headers={"Metadata-Flavor": "Google"},
    )
    with urllib.request.urlopen(req, timeout=3) as resp:
        data = json.loads(resp.read().decode("utf-8"))
        return data["access_token"]


def _to_fs_value(value: Any) -> dict[str, Any]:
    if value is None:
        return {"nullValue": None}
    if isinstance(value, bool):
        return {"booleanValue": value}
    if isinstance(value, int):
        return {"integerValue": str(value)}
    if isinstance(value, float):
        return {"doubleValue": value}
    if isinstance(value, str):
        return {"stringValue": value}
    if isinstance(value, list):
        return {"arrayValue": {"values": [_to_fs_value(v) for v in value]}}
    if isinstance(value, dict):
        return {"mapValue": {"fields": {k: _to_fs_value(v) for k, v in value.items()}}}
    return {"stringValue": str(value)}


def _from_fs_value(val: dict[str, Any]) -> Any:
    if "stringValue" in val:
        return val["stringValue"]
    if "integerValue" in val:
        return int(val["integerValue"])
    if "doubleValue" in val:
        return float(val["doubleValue"])
    if "booleanValue" in val:
        return bool(val["booleanValue"])
    if "nullValue" in val:
        return None
    if "arrayValue" in val:
        return [_from_fs_value(v) for v in val["arrayValue"].get("values", [])]
    if "mapValue" in val:
        return {k: _from_fs_value(v) for k, v in val["mapValue"].get("fields", {}).items()}
    return val


def _from_fs_doc(doc: dict[str, Any]) -> dict[str, Any]:
    fields = doc.get("fields", {})
    parsed = {k: _from_fs_value(v) for k, v in fields.items()}
    if "name" in doc:
        parsed["id"] = doc["name"].rsplit("/", 1)[-1]
    return parsed


def _fs_base_url(project_id: str | None = None, database_id: str | None = None) -> str:
    proj = (project_id or FIRESTORE_PROJECT_ID).strip() or FIRESTORE_PROJECT_ID
    db = (database_id or FIRESTORE_DATABASE_ID).strip() or FIRESTORE_DATABASE_ID
    return f"https://firestore.googleapis.com/v1/projects/{proj}/databases/{db}/documents"


def _fs_request(
    method: str,
    path: str,
    body: dict[str, Any] | None = None,
    project_id: str | None = None,
    database_id: str | None = None,
) -> dict[str, Any]:
    token = _get_metadata_token()
    url = f"{_fs_base_url(project_id, database_id)}/{path.lstrip('/')}"
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {
        "Authorization": f"Bearer {token}",
        "Content-Type": "application/json",
    }
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=10) as resp:
        raw = resp.read().decode("utf-8")
        return json.loads(raw) if raw else {}


def _validate_collection(collection: str) -> str:
    clean = (collection or "").strip()
    if clean not in COLLECTIONS:
        raise ValueError(f"Unsupported collection '{clean}'. Allowed: {', '.join(COLLECTIONS)}")
    return clean


def _firestore_write_sync(params: dict[str, Any]) -> dict[str, Any]:
    collection = _validate_collection(str(params.get("collection", "")))
    data = params.get("data")
    if not isinstance(data, dict):
        raise ValueError("Missing or invalid 'data' object for athens.firestore.write")
    raw_doc_id = str(params.get("document_id") or data.get("contentHash") or uuid.uuid4()).strip()
    doc_id = raw_doc_id[:128] if raw_doc_id else str(uuid.uuid4())
    encoded_id = urllib.parse.quote(doc_id, safe="")
    doc_payload = dict(data)
    doc_payload.setdefault("updatedAt", utc_now_iso())
    _fs_request(
        "PATCH",
        f"{collection}/{encoded_id}",
        {"fields": {k: _to_fs_value(v) for k, v in doc_payload.items()}},
        project_id=params.get("project_id"),
        database_id=params.get("database_id"),
    )
    return {"id": doc_id, "collection": collection, "written": True, **doc_payload}


def _firestore_read_sync(params: dict[str, Any]) -> dict[str, Any]:
    collection = _validate_collection(str(params.get("collection", "")))
    doc_id = str(params.get("document_id", "")).strip()
    if not doc_id:
        raise ValueError("Missing 'document_id' for athens.firestore.read")
    encoded_id = urllib.parse.quote(doc_id, safe="")
    try:
        res = _fs_request(
            "GET",
            f"{collection}/{encoded_id}",
            project_id=params.get("project_id"),
            database_id=params.get("database_id"),
        )
        return {"found": True, "collection": collection, **_from_fs_doc(res)}
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            return {"found": False, "collection": collection, "id": doc_id}
        raise


def _firestore_list_sync(params: dict[str, Any]) -> dict[str, Any]:
    collection = _validate_collection(str(params.get("collection", "")))
    limit = max(1, min(int(params.get("limit", 20)), 100))
    res = _fs_request(
        "GET",
        f"{collection}?pageSize={limit}",
        project_id=params.get("project_id"),
        database_id=params.get("database_id"),
    )
    items = [_from_fs_doc(d) for d in res.get("documents", [])]
    return {"collection": collection, "items": items, "count": len(items)}


def _sub_agent_list_sync(params: dict[str, Any]) -> dict[str, Any]:
    limit = max(1, min(int(params.get("limit", 20)), 100))
    res = _fs_request("GET", f"sub_agent_state?pageSize={limit}")
    items = [_from_fs_doc(d) for d in res.get("documents", [])]
    return {"items": items, "count": len(items)}


def _sub_agent_status_sync(params: dict[str, Any]) -> dict[str, Any]:
    agent_id = str(params.get("agent_id") or params.get("agentId") or "").strip()
    if not agent_id:
        raise ValueError("Missing 'agent_id' for athens.sub_agent.status")
    encoded_id = urllib.parse.quote(agent_id, safe="")
    try:
        res = _fs_request("GET", f"sub_agent_state/{encoded_id}")
        return {"found": True, **_from_fs_doc(res)}
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            return {"found": False, "agentId": agent_id}
        raise


def _sub_agent_command_sync(params: dict[str, Any]) -> dict[str, Any]:
    agent_id = str(params.get("agent_id") or params.get("agentId") or "").strip()
    command = str(params.get("command") or "").strip()
    payload = params.get("payload") if isinstance(params.get("payload"), dict) else {}
    if not agent_id or not command:
        raise ValueError("Both 'agent_id' and 'command' are required for athens.sub_agent.command")
    now = utc_now_iso()
    task_id = str(uuid.uuid4())
    task_doc = {
        "ownerId": str(params.get("ownerId", "athens-android")),
        "agentId": agent_id,
        "taskType": f"sub_agent.{command}",
        "command": command,
        "status": "queued",
        "priority": int(params.get("priority", 1)),
        "payload": payload,
        "result": {},
        "createdAt": now,
        "updatedAt": now,
    }
    _fs_request("PATCH", f"task_queue/{task_id}", {"fields": {k: _to_fs_value(v) for k, v in task_doc.items()}})

    encoded_agent = urllib.parse.quote(agent_id, safe="")
    state_doc = {
        "ownerId": task_doc["ownerId"],
        "agentId": agent_id,
        "status": "command_queued",
        "currentTaskId": task_id,
        "lastCommand": command,
        "updatedAt": now,
    }
    _fs_request("PATCH", f"sub_agent_state/{encoded_agent}", {"fields": {k: _to_fs_value(v) for k, v in state_doc.items()}})
    return {"taskId": task_id, "agentId": agent_id, "command": command, "status": "queued", "updatedAt": now}


def _execute_mcp_tool_sync(name: str, arguments: dict[str, Any]) -> dict[str, Any]:
    now = utc_now_iso()

    if name == "memory_write":
        raw_doc_id = str(arguments.get("document_id") or arguments.get("contentHash") or "").strip()
        doc_id = raw_doc_id[:128] if raw_doc_id else str(uuid.uuid4())
        doc = dict(arguments)
        doc.pop("document_id", None)
        doc.setdefault("ownerId", "athens-engine")
        doc.setdefault("agentId", "athens-android")
        doc.setdefault("namespace", "episodic")
        doc.setdefault("tags", [])
        doc.setdefault("createdAt", now)
        doc["updatedAt"] = now
        encoded_id = urllib.parse.quote(doc_id, safe="")
        _fs_request("PATCH", f"sub_agent_memory/{encoded_id}", {"fields": {k: _to_fs_value(v) for k, v in doc.items()}})
        return {"id": doc_id, **doc}

    if name == "memory_query":
        limit = max(1, min(int(arguments.get("limit", 20)), 100))
        res = _fs_request("GET", f"sub_agent_memory?pageSize={limit}")
        items = [_from_fs_doc(d) for d in res.get("documents", [])]
        return {"items": items, "count": len(items)}

    if name == "state_update":
        agent_id = urllib.parse.quote(arguments["agentId"], safe="")
        doc = {
            "ownerId": arguments.get("ownerId", "athens-engine"),
            "agentId": arguments["agentId"],
            "status": arguments["status"],
            "currentTaskId": arguments.get("currentTaskId", ""),
            "checkpoint": arguments.get("checkpoint", {}),
            "updatedAt": now,
        }
        _fs_request("PATCH", f"sub_agent_state/{agent_id}", {"fields": {k: _to_fs_value(v) for k, v in doc.items()}})
        return doc

    if name == "state_get":
        agent_id = urllib.parse.quote(arguments["agentId"], safe="")
        try:
            res = _fs_request("GET", f"sub_agent_state/{agent_id}")
            return {"found": True, **_from_fs_doc(res)}
        except urllib.error.HTTPError as exc:
            if exc.code == 404:
                return {"found": False, "agentId": arguments["agentId"]}
            raise

    if name == "task_enqueue":
        task_id = str(uuid.uuid4())
        doc = {
            "ownerId": arguments.get("ownerId", "athens-engine"),
            "taskType": arguments["taskType"],
            "status": "queued",
            "priority": int(arguments.get("priority", 0)),
            "payload": arguments.get("payload", {}),
            "result": {},
            "createdAt": now,
            "updatedAt": now,
        }
        _fs_request("PATCH", f"task_queue/{task_id}", {"fields": {k: _to_fs_value(v) for k, v in doc.items()}})
        return {"id": task_id, **doc}

    if name == "task_list":
        limit = max(1, min(int(arguments.get("limit", 20)), 100))
        res = _fs_request("GET", f"task_queue?pageSize={limit}")
        items = [_from_fs_doc(d) for d in res.get("documents", [])]
        return {"items": items, "count": len(items)}

    if name == "audit_log_write":
        log_id = str(uuid.uuid4())
        doc = {
            "ownerId": arguments.get("ownerId", "athens-engine"),
            "actor": arguments["actor"],
            "action": arguments["action"],
            "outcome": arguments.get("outcome", "success"),
            "metadata": arguments.get("metadata", {}),
            "timestamp": now,
        }
        _fs_request("PATCH", f"audit_log/{log_id}", {"fields": {k: _to_fs_value(v) for k, v in doc.items()}})
        return {"id": log_id, **doc}

    raise ValueError(f"Unknown MCP tool: {name}")


DIRECT_JSONRPC_HANDLERS = {
    "athens.firestore.write": _firestore_write_sync,
    "athens.firestore.read": _firestore_read_sync,
    "athens.firestore.list": _firestore_list_sync,
    "athens.sub_agent.list": _sub_agent_list_sync,
    "athens.sub_agent.status": _sub_agent_status_sync,
    "athens.sub_agent.command": _sub_agent_command_sync,
}


async def handle_jsonrpc(payload: dict[str, Any]) -> dict[str, Any] | None:
    req_id = payload.get("id")
    method = payload.get("method")
    params = payload.get("params") or {}

    if payload.get("jsonrpc") != "2.0" or not isinstance(method, str):
        return {
            "jsonrpc": "2.0",
            "id": req_id,
            "error": {"code": -32600, "message": "Invalid JSON-RPC 2.0 Request"},
        }

    if method == "notifications/initialized":
        return None
    if method == "ping":
        return {"jsonrpc": "2.0", "id": req_id, "result": {"status": "active", "ts": utc_now_ms()}}
    if method == "initialize":
        return {
            "jsonrpc": "2.0",
            "id": req_id,
            "result": {
                "protocolVersion": "2024-11-05",
                "capabilities": {"tools": {"listChanged": False}},
                "serverInfo": {"name": "athens-engine", "version": "3.1.0"},
            },
        }
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": req_id, "result": {"tools": MCP_TOOLS}}
    if method == "tools/call":
        tool_name = params.get("name")
        tool_args = params.get("arguments") or {}
        if not isinstance(tool_name, str):
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "error": {"code": -32602, "message": "Missing tool name"},
            }
        try:
            result = await asyncio.to_thread(_execute_mcp_tool_sync, tool_name, tool_args)
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "content": [{"type": "text", "text": json.dumps(result)}],
                    "isError": False,
                },
            }
        except Exception as exc:
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "content": [{"type": "text", "text": str(exc)}],
                    "isError": True,
                },
            }

    direct_handler = DIRECT_JSONRPC_HANDLERS.get(method)
    if direct_handler is not None:
        if not isinstance(params, dict):
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "error": {"code": -32602, "message": "Params must be a JSON object"},
            }
        try:
            result = await asyncio.to_thread(direct_handler, params)
            return {"jsonrpc": "2.0", "id": req_id, "result": result}
        except ValueError as exc:
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "error": {"code": -32602, "message": str(exc)},
            }
        except Exception as exc:
            return {
                "jsonrpc": "2.0",
                "id": req_id,
                "error": {"code": -32000, "message": str(exc)},
            }

    return {
        "jsonrpc": "2.0",
        "id": req_id,
        "error": {"code": -32601, "message": f"Method not found: {method}"},
    }


def _ws_build_frame(opcode: int, payload: bytes) -> bytes:
    header = bytearray([0x80 | (opcode & 0x0F)])
    length = len(payload)
    if length < 126:
        header.append(length)
    elif length < 65536:
        header.append(126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", length))
    return bytes(header) + payload


async def _ws_read_frame(reader: asyncio.StreamReader) -> tuple[int, bytes] | None:
    try:
        hdr = await reader.readexactly(2)
    except asyncio.IncompleteReadError:
        return None
    opcode = hdr[0] & 0x0F
    masked = bool(hdr[1] & 0x80)
    length = hdr[1] & 0x7F
    if length == 126:
        length = struct.unpack("!H", await reader.readexactly(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", await reader.readexactly(8))[0]
    mask = await reader.readexactly(4) if masked else b""
    data = bytearray(await reader.readexactly(length))
    if masked:
        for i in range(length):
            data[i] ^= mask[i % 4]
    return opcode, bytes(data)


async def broadcast_ws_json(message: dict[str, Any]) -> None:
    if not active_ws_clients:
        return
    frame = _ws_build_frame(0x1, json.dumps(message, ensure_ascii=False).encode("utf-8"))
    dead_clients: list[asyncio.StreamWriter] = []
    for client_writer in list(active_ws_clients):
        if client_writer.is_closing():
            dead_clients.append(client_writer)
            continue
        try:
            client_writer.write(frame)
            await asyncio.wait_for(client_writer.drain(), timeout=2.0)
        except Exception:
            dead_clients.append(client_writer)
    for dead in dead_clients:
        active_ws_clients.discard(dead)


async def heartbeat_broadcaster(stop_event: asyncio.Event) -> None:
    while not stop_event.is_set():
        try:
            await asyncio.wait_for(stop_event.wait(), timeout=HEARTBEAT_INTERVAL_SEC)
            break
        except asyncio.TimeoutError:
            pass
        if active_ws_clients:
            heartbeat_msg = make_ws_envelope(
                msg_type="system.heartbeat",
                payload={"status": "active", "ts": utc_now_ms(), "connected_clients": len(active_ws_clients)},
            )
            await broadcast_ws_json(heartbeat_msg)


async def broadcast_pre_shutdown_alert() -> None:
    alert_msg = make_ws_envelope(
        msg_type="system.pre_shutdown_alert",
        payload={
            "reason": "cloud_instance_shutting_down",
            "status": "warning",
            "message": "Cloud Engine กำลังจะปิดตัวหรือสเกลลง",
            "ts": utc_now_ms(),
        },
    )
    await broadcast_ws_json(alert_msg)


async def _send_http_json(
    writer: asyncio.StreamWriter, status_code: int, status_text: str, body: dict[str, Any]
) -> None:
    encoded = json.dumps(body, ensure_ascii=False).encode("utf-8")
    resp = (
        f"HTTP/1.1 {status_code} {status_text}\r\n"
        f"Content-Type: application/json\r\n"
        f"Content-Length: {len(encoded)}\r\n"
        f"Access-Control-Allow-Origin: *\r\n"
        f"Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
        f"Access-Control-Allow-Headers: *\r\n"
        f"Connection: close\r\n\r\n"
    ).encode("utf-8") + encoded
    writer.write(resp)
    await writer.drain()


async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    registered_ws = False
    try:
        raw_head = await reader.readuntil(b"\r\n\r\n")
    except Exception:
        writer.close()
        return

    try:
        lines = raw_head.decode("utf-8", errors="replace").split("\r\n")
        request_line = lines[0].split(" ")
        if len(request_line) < 2:
            writer.close()
            return
        method, full_path = request_line[0].upper(), request_line[1]
        path = full_path.split("?", 1)[0]

        headers: dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()

        if method == "OPTIONS":
            await _send_http_json(writer, 200, "OK", {"ok": True})
            return

        if headers.get("upgrade", "").lower() == "websocket" and (path == "/ws" or path.startswith("/ws/")):
            ws_key = headers.get("sec-websocket-key", "")
            accept = base64.b64encode(
                hashlib.sha1((ws_key + WS_MAGIC_GUID).encode("utf-8")).digest()
            ).decode("utf-8")
            handshake = (
                "HTTP/1.1 101 Switching Protocols\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
            ).encode("utf-8")
            writer.write(handshake)
            await writer.drain()

            active_ws_clients.add(writer)
            registered_ws = True

            client_id = path.split("/ws/", 1)[1] if path.startswith("/ws/") else "default"
            welcome = make_ws_envelope(
                msg_type="connected",
                payload={"service": "athens-engine", "clientId": client_id, "status": "active"},
                dst=client_id,
            )
            writer.write(_ws_build_frame(0x1, json.dumps(welcome, ensure_ascii=False).encode("utf-8")))
            await writer.drain()

            while True:
                frame = await _ws_read_frame(reader)
                if frame is None:
                    break
                opcode, data = frame
                if opcode == 0x8:
                    writer.write(_ws_build_frame(0x8, b""))
                    await writer.drain()
                    break
                if opcode == 0x9:
                    writer.write(_ws_build_frame(0xA, data))
                    await writer.drain()
                    continue
                if opcode == 0x1:
                    try:
                        msg = json.loads(data.decode("utf-8"))
                    except json.JSONDecodeError:
                        err = {
                            "jsonrpc": "2.0",
                            "id": None,
                            "error": {"code": -32700, "message": "Parse error"},
                        }
                        writer.write(_ws_build_frame(0x1, json.dumps(err).encode("utf-8")))
                        await writer.drain()
                        continue

                    if isinstance(msg, dict) and msg.get("jsonrpc") == "2.0":
                        reply = await handle_jsonrpc(msg)
                        if reply is not None:
                            writer.write(_ws_build_frame(0x1, json.dumps(reply, ensure_ascii=False).encode("utf-8")))
                            await writer.drain()
                    elif isinstance(msg, dict) and msg.get("type") == "ping":
                        pong = make_ws_envelope(
                            msg_type="pong",
                            payload={"status": "active", "ts": utc_now_ms()},
                            dst=str(msg.get("src", client_id)),
                            correlation_id=msg.get("msg_id"),
                        )
                        writer.write(_ws_build_frame(0x1, json.dumps(pong, ensure_ascii=False).encode("utf-8")))
                        await writer.drain()
                    else:
                        ack = make_ws_envelope(
                            msg_type="ack",
                            payload={"clientId": client_id, "echo": msg},
                            dst=client_id,
                            correlation_id=msg.get("msg_id") if isinstance(msg, dict) else None,
                        )
                        writer.write(_ws_build_frame(0x1, json.dumps(ack, ensure_ascii=False).encode("utf-8")))
                        await writer.drain()
            return

        content_length = int(headers.get("content-length", "0"))
        body_bytes = await reader.readexactly(content_length) if content_length > 0 else b""

        if method == "GET" and path in ("/", "/health"):
            await _send_http_json(
                writer,
                200,
                "OK",
                {
                    "status": "ok",
                    "service": "athens-engine",
                    "version": "3.1.0",
                    "firestoreProjectId": FIRESTORE_PROJECT_ID,
                    "firestoreDatabaseId": FIRESTORE_DATABASE_ID,
                    "collections": list(COLLECTIONS),
                    "directMethods": sorted(DIRECT_JSONRPC_HANDLERS.keys()),
                    "connectedWsClients": len(active_ws_clients),
                    "endpoints": {"mcp": "/mcp", "websocket": "/ws", "health": "/health"},
                    "ports": {"mcp": MCP_PORT, "ws": WS_PORT},
                    "timestamp": utc_now_iso(),
                },
            )
            return

        if method == "POST" and path == "/mcp":
            try:
                payload = json.loads(body_bytes.decode("utf-8") or "{}")
            except json.JSONDecodeError:
                await _send_http_json(
                    writer,
                    400,
                    "Bad Request",
                    {
                        "jsonrpc": "2.0",
                        "id": None,
                        "error": {"code": -32700, "message": "Parse error"},
                    },
                )
                return
            reply = await handle_jsonrpc(payload)
            if reply is None:
                await _send_http_json(writer, 202, "Accepted", {"accepted": True})
            else:
                await _send_http_json(writer, 200, "OK", reply)
            return

        await _send_http_json(writer, 404, "Not Found", {"error": "Not Found", "path": path})
    finally:
        if registered_ws:
            active_ws_clients.discard(writer)
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass


async def main() -> None:
    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()

    def _request_shutdown() -> None:
        stop_event.set()

    for sig in (signal.SIGTERM, signal.SIGINT):
        try:
            loop.add_signal_handler(sig, _request_shutdown)
        except NotImplementedError:
            pass

    server = await asyncio.start_server(handle_client, "0.0.0.0", PORT)
    heartbeat_task = asyncio.create_task(heartbeat_broadcaster(stop_event))
    print(
        f"ATHENS Cloud Engine v3.1.0 listening on 0.0.0.0:{PORT} "
        f"(project={FIRESTORE_PROJECT_ID}, db={FIRESTORE_DATABASE_ID})"
    )

    try:
        async with server:
            await stop_event.wait()
            print("ATHENS Cloud Engine received shutdown signal; broadcasting pre-shutdown alert...")
            await broadcast_pre_shutdown_alert()
    finally:
        stop_event.set()
        heartbeat_task.cancel()
        try:
            await heartbeat_task
        except asyncio.CancelledError:
            pass
        for client_writer in list(active_ws_clients):
            try:
                client_writer.close()
            except Exception:
                pass
        active_ws_clients.clear()


if __name__ == "__main__":
    asyncio.run(main())
