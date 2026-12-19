#!/usr/bin/env python3
import base64
import fcntl
import hashlib
import hmac
import json
import os
import re
import secrets
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlencode, urlsplit, urlunsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

CONFIG = Path(os.environ.get("DSH_WHALE_CONFIG", "~/.config/dsh-whale/config.json")).expanduser()
ROUTE_PATTERN = re.compile(r"^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$")
CREDENTIAL_PATTERN = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
PROVIDER_APIS = ("openai-completions", "openai-responses", "anthropic-messages")
SETTINGS_NAMESPACES = ("llm-pi-ai", "agent-preset-registry", "subagent", "subagent-model-selection-settings")
MAX_SAFE_INTEGER = 9007199254740991
CREDENTIAL_BODY_LIMIT = 16 * 1024
CREDENTIAL_WORKERS = 2
EXPORT_BYTE_LIMIT = 1024 * 1024 * 1024
DOWNLOAD = Path(os.environ.get("DSH_WHALE_DOWNLOAD", "/sdcard/Download")).expanduser()
ANDROID_CONFIG = Path(os.environ.get("DSH_WHALE_NATIVE_CONFIG", str(CONFIG.parent / "controller.json"))).expanduser()
ANDROID_ORIGIN = "http://127.0.0.1:38742"
ANDROID_ACTIONS = ("tap", "swipe", "visual", "text", "type", "scroll", "key", "collect", "back", "home", "open", "intent", "notify", "clipboard", "shell", "handoff", "bg_open", "bg_visual", "bg_key", "bg_text")


class SetupNeeded(Exception):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = build_opener(NoRedirect())


def emit(value):
    print(json.dumps(value, ensure_ascii=False, separators=(",", ":")), flush=True)


def write_private_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    temporary = path.with_name("%s.%s.%s.tmp" % (path.name, os.getpid(), uuid.uuid4().hex))
    try:
        descriptor = os.open(temporary, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(descriptor, "w", encoding="utf-8") as output:
            output.write(json.dumps(value, separators=(",", ":")))
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def load_config():
    if not CONFIG.is_file():
        raise SetupNeeded("未配置 DSH 主机")
    try:
        raw = json.loads(CONFIG.read_text())
        launch = raw["launchUrl"]
        parsed = urlsplit(launch)
        if parsed.scheme not in ("http", "https") or not parsed.netloc or parsed.hostname is None:
            raise ValueError
        parsed.port
        if parsed.username is not None or parsed.password is not None:
            raise ValueError
        if parsed.scheme == "http" and parsed.hostname not in ("127.0.0.1", "localhost", "::1"):
            raise SetupNeeded("远程 DSH 必须使用 HTTPS；HTTP 仅限本机回环地址")
        base = urlunsplit((parsed.scheme, parsed.netloc, parsed.path.rstrip("/"), "", ""))
        token = parse_qs(parsed.query).get("token", [None])[0]
        return base, token
    except (KeyError, ValueError, TypeError, json.JSONDecodeError):
        raise SetupNeeded("config.json 需要有效的 launchUrl") from None


def cookie_file():
    return CONFIG.parent / ".cookie.json"


def login(base, token):
    if not token:
        raise SetupNeeded("登录已过期，请更新 launchUrl")
    url = base + "/?" + urlencode({"token": token})
    try:
        response = OPENER.open(Request(url), timeout=5)
        status = response.status
        headers = response.headers
    except HTTPError as error:
        status = error.code
        headers = error.headers
    if status not in (302, 303):
        raise SetupNeeded("DSH 启动令牌无效或已过期，请更新 launchUrl")
    raw = headers.get("Set-Cookie", "")
    cookie = raw.split(";", 1)[0]
    if not cookie.startswith("dsh-auth-"):
        raise RuntimeError("DSH 登录没有返回会话 Cookie")
    CONFIG.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    cache = cookie_file()
    write_private_json(cache, {"base": base, "cookie": cookie})
    return cookie


def connect(force_login=False):
    base, token = load_config()
    cache = cookie_file()
    if not force_login and cache.is_file():
        try:
            saved = json.loads(cache.read_text())
            if saved["base"] == base and saved["cookie"].startswith("dsh-auth-"):
                return base, token, saved["cookie"]
        except (KeyError, TypeError, json.JSONDecodeError):
            pass
    return base, token, login(base, token)


def rpc(base, cookie, endpoint, args):
    rpc_id = str(uuid.uuid4())
    body = json.dumps({
        "type": "client-request",
        "rpcId": rpc_id,
        "method": endpoint,
        "payload": {"args": args},
    }).encode()
    request = Request(
        base + "/api/" + endpoint,
        data=body,
        headers={"Content-Type": "application/json", "Cookie": cookie},
        method="POST",
    )
    response = OPENER.open(request, timeout=6)
    reply = json.loads(response.read())
    if reply.get("type") != "server-response" or reply.get("rpcId") != rpc_id:
        raise RuntimeError("DSH 返回了无法识别的 RPC 响应")
    result = reply.get("result", {})
    if not result.get("ok"):
        error = result.get("error", {})
        raise RuntimeError(error.get("message") or error.get("code") or "DSH RPC 失败")
    return result.get("value")


class MuxSocket:
    def __init__(self, base, cookie):
        parsed = urlsplit(base)
        port = parsed.port or (443 if parsed.scheme == "https" else 80)
        self.socket = socket.create_connection((parsed.hostname, port), timeout=6)
        if parsed.scheme == "https":
            self.socket = ssl.create_default_context().wrap_socket(self.socket, server_hostname=parsed.hostname)
        self.buffer = b""
        key = base64.b64encode(os.urandom(16)).decode()
        path = parsed.path.rstrip("/") + "/api/remote.mux"
        handshake = (
            "GET %s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\nCookie: %s\r\n\r\n"
            % (path, parsed.netloc, key, cookie)
        ).encode()
        self.socket.sendall(handshake)
        while b"\r\n\r\n" not in self.buffer:
            chunk = self.socket.recv(4096)
            if not chunk or len(self.buffer) > 65536:
                raise ConnectionError("DSH WebSocket 握手失败")
            self.buffer += chunk
        head, self.buffer = self.buffer.split(b"\r\n\r\n", 1)
        lines = head.decode("iso-8859-1").split("\r\n")
        try:
            status = int(lines[0].split()[1])
        except (IndexError, ValueError):
            raise ConnectionError("DSH WebSocket 握手响应无效") from None
        if status != 101:
            raise HTTPError(base, status, "WebSocket upgrade refused", None, None)
        headers = {}
        for line in lines[1:]:
            name, separator, value = line.partition(":")
            if separator:
                headers[name.lower()] = value.strip()
        expected = base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        if headers.get("sec-websocket-accept") != expected:
            raise ConnectionError("DSH WebSocket 握手校验失败")
        self.socket.settimeout(12)

    def _read(self, size):
        while len(self.buffer) < size:
            chunk = self.socket.recv(max(4096, size - len(self.buffer)))
            if not chunk:
                raise ConnectionError("DSH 事件流已断开")
            self.buffer += chunk
        result, self.buffer = self.buffer[:size], self.buffer[size:]
        return result

    def send(self, value, opcode=1):
        payload = value if isinstance(value, bytes) else json.dumps(value, separators=(",", ":")).encode()
        mask = os.urandom(4)
        size = len(payload)
        header = bytes((0x80 | opcode,))
        if size < 126:
            header += bytes((0x80 | size,))
        elif size < 65536:
            header += bytes((0x80 | 126,)) + struct.pack("!H", size)
        else:
            header += bytes((0x80 | 127,)) + struct.pack("!Q", size)
        masked = bytes(byte ^ mask[index % 4] for index, byte in enumerate(payload))
        self.socket.sendall(header + mask + masked)

    def receive(self):
        chunks = []
        while True:
            first, second = self._read(2)
            final = first & 0x80
            opcode = first & 0x0F
            size = second & 0x7F
            if size == 126:
                size = struct.unpack("!H", self._read(2))[0]
            elif size == 127:
                size = struct.unpack("!Q", self._read(8))[0]
            if size > 8 * 1024 * 1024:
                raise ConnectionError("DSH 事件帧过大")
            mask = self._read(4) if second & 0x80 else None
            payload = self._read(size)
            if mask:
                payload = bytes(byte ^ mask[index % 4] for index, byte in enumerate(payload))
            if opcode == 8:
                raise ConnectionError("DSH 事件流已关闭")
            if opcode == 9:
                self.send(payload, 10)
                continue
            if opcode == 10:
                continue
            chunks.append(payload)
            if final:
                return json.loads(b"".join(chunks))

    def close(self):
        self.socket.close()


def open_events(base, cookie):
    stream = MuxSocket(base, cookie)
    stream.send({"type": "open", "streamId": "events", "endpoint": "$events", "payload": {"args": {}}})
    return stream


def open_follow(base, cookie, selected_id):
    stream = MuxSocket(base, cookie)
    stream.send({
        "type": "open", "streamId": "chat", "endpoint": "session/follow",
        "payload": {"args": {"request": {
            "address": {"kind": "session", "sessionId": selected_id},
            "assistantStream": True,
            "maxMessages": 100,
            "turnWindow": {"minMessages": 50, "minTurns": 2},
        }}},
    })
    return stream


def assistant_draft(attempt, texts, reasoning):
    if not attempt or not texts and not reasoning:
        return None
    ordered = lambda values: "".join(values[key] for key in sorted(values))
    return {
        "key": "stream-" + attempt, "kind": "assistant", "seq": -1,
        "time": int(time.time() * 1000), "text": clip(ordered(texts), 12000),
        "reasoning": clip(ordered(reasoning), 4000), "interrupted": False, "streaming": True,
    }


def restore_assistant_prefix(opening):
    texts = {}
    reasoning = {}
    for record in opening.get("stream") or []:
        if not isinstance(record, dict):
            continue
        kind = record.get("type")
        if kind in ("text-chunks", "reasoning-chunks") and isinstance(record.get("texts"), list):
            chunk = {"type": "text-delta" if kind == "text-chunks" else "reasoning-delta", "index": record.get("index", 0), "text": "".join(record["texts"])}
        elif kind == "chunk":
            chunk = record.get("chunk") or {}
        else:
            continue
        chunk_kind = chunk.get("type")
        if chunk_kind not in ("text-delta", "reasoning-delta") or not isinstance(chunk.get("text"), str):
            continue
        target = texts if chunk_kind == "text-delta" else reasoning
        index = chunk.get("index", 0)
        target[index] = target.get(index, "") + chunk["text"]
    return texts, reasoning


def follow_session(selected_id):
    if not selected_id:
        emit({"ok": False, "connected": False, "sessionId": "", "draft": None, "error": "等待选择会话"})
        return
    force_login = False
    while True:
        stream = None
        try:
            base, token, cookie = connect(force_login)
            stream = open_follow(base, cookie, selected_id)
            attempt = ""
            revision = -1
            expected_index = 0
            texts = {}
            reasoning = {}
            while True:
                frame = stream.receive()
                if frame.get("streamId") == "chat" and frame.get("type") in ("error", "end"):
                    raise ConnectionError("DSH 对话流已结束" if frame.get("type") == "end" else "DSH 对话流返回错误")
                if frame.get("type") != "item" or frame.get("streamId") != "chat":
                    continue
                value = frame.get("value") or {}
                kind = value.get("type")
                if kind == "snapshot":
                    force_login = False
                    baseline = value.get("assistantStream") or {}
                    opening = baseline.get("activeAttempt") or {}
                    attempt = opening.get("attemptId") or ""
                    revision = baseline.get("revision", 0) if isinstance(baseline.get("revision"), int) else 0
                    expected_index = opening.get("nextIndex", 0) if isinstance(opening.get("nextIndex"), int) else 0
                    texts, reasoning = restore_assistant_prefix(opening)
                    emit({"ok": True, "connected": True, "sessionId": selected_id, "draft": assistant_draft(attempt, texts, reasoning)})
                elif kind == "assistant-stream":
                    part = value.get("frame") or {}
                    part_kind = part.get("type")
                    next_attempt = part.get("attemptId") or ""
                    if part_kind == "start":
                        if attempt or texts or reasoning:
                            raise ConnectionError("DSH 对话流需要重新同步")
                        attempt = next_attempt
                        revision = part.get("revision", 0) if isinstance(part.get("revision"), int) else 0
                        expected_index = 0
                        texts = {}
                        reasoning = {}
                        continue
                    if not attempt or next_attempt != attempt:
                        continue
                    next_revision = part.get("revision")
                    if isinstance(next_revision, int) and not isinstance(next_revision, bool):
                        if next_revision < revision:
                            continue
                        revision = next_revision
                    if part.get("index") != expected_index:
                        raise ConnectionError("DSH 对话流需要重新同步")
                    expected_index += 1
                    if part_kind != "chunk":
                        continue
                    chunk = part.get("chunk") or {}
                    chunk_kind = chunk.get("type")
                    if chunk_kind not in ("text-delta", "reasoning-delta") or not isinstance(chunk.get("text"), str):
                        continue
                    index = chunk.get("index", 0)
                    target = texts if chunk_kind == "text-delta" else reasoning
                    target[index] = target.get(index, "") + chunk["text"]
                    emit({"ok": True, "connected": True, "sessionId": selected_id, "draft": assistant_draft(attempt, texts, reasoning)})
                elif kind == "event" and (value.get("event") or {}).get("type") in ("assistant/message", "turn/end"):
                    attempt = ""
                    revision = -1
                    expected_index = 0
                    texts = {}
                    reasoning = {}
                    invalidate_snapshot(base, selected_id)
                    emit({"ok": True, "connected": True, "sessionId": selected_id, "draft": None, "refresh": True, "refreshSeq": (value.get("event") or {}).get("seq", -1)})
        except SetupNeeded as error:
            emit({"ok": False, "connected": False, "setup": True, "sessionId": selected_id, "draft": None, "error": short(str(error), 160)})
            return
        except HTTPError as error:
            force_login = error.code == 401 and not force_login
            emit({"ok": False, "connected": False, "sessionId": selected_id, "draft": None, "error": "对话连接已失效"})
            time.sleep(3)
        except (URLError, TimeoutError, ConnectionError, OSError, ValueError) as error:
            emit({"ok": False, "connected": False, "sessionId": selected_id, "draft": None, "error": short(str(error), 160)})
            time.sleep(3)
        finally:
            if stream is not None:
                stream.close()


def event_requests(selected_id):
    force_login = False
    while True:
        stream = None
        try:
            base, token, cookie = connect(force_login)
            stream = open_events(base, cookie)
            pending = {}
            while True:
                frame = stream.receive()
                if frame.get("streamId") == "events" and frame.get("type") in ("error", "end"):
                    raise ConnectionError("DSH 事件流已结束" if frame.get("type") == "end" else "DSH 事件流返回错误")
                if frame.get("type") != "item" or frame.get("streamId") != "events":
                    continue
                value = frame.get("value") or {}
                kind = value.get("type")
                if kind == "ready":
                    force_login = False
                    pending = {}
                    emit({"ok": True, "connected": True, "sessionId": selected_id, "requests": []})
                elif kind == "waterfall":
                    request = request_view(value)
                    if request is not None and request["sessionId"] == selected_id:
                        pending[request["id"]] = request
                        emit({"ok": True, "connected": True, "sessionId": selected_id, "requests": list(pending.values())})
                elif kind == "cancel" and pending.pop(value.get("eventId", ""), None) is not None:
                    emit({"ok": True, "connected": True, "sessionId": selected_id, "requests": list(pending.values())})
        except SetupNeeded as error:
            emit({"ok": False, "connected": False, "setup": True, "sessionId": selected_id, "requests": [], "error": short(str(error), 160)})
            return
        except HTTPError as error:
            force_login = error.code == 401 and not force_login
            emit({"ok": False, "connected": False, "sessionId": selected_id, "requests": [], "error": "事件连接已失效"})
            time.sleep(3)
        except (URLError, TimeoutError, ConnectionError, OSError, ValueError) as error:
            emit({"ok": False, "connected": False, "sessionId": selected_id, "requests": [], "error": short(str(error), 160)})
            time.sleep(3)
        finally:
            if stream is not None:
                stream.close()


def respond_request(session_id, event_id, outcome, force_login=False):
    base, token, cookie = connect(force_login)
    stream = None
    try:
        stream = open_events(base, cookie)
        deadline = time.monotonic() + 6
        client_id = None
        found = None
        while time.monotonic() < deadline:
            stream.socket.settimeout(max(0.1, deadline - time.monotonic()))
            frame = stream.receive()
            value = frame.get("value") or {}
            if frame.get("type") != "item":
                continue
            if value.get("type") == "ready":
                client_id = value.get("clientId")
            elif value.get("type") == "waterfall" and value.get("eventId") == event_id:
                found = value
                break
        if client_id is None:
            raise RuntimeError("DSH 事件流尚未就绪")
        if found is None:
            raise RuntimeError("请求已处理或不在当前连接中，请刷新")
        if found.get("agentId") != session_id:
            raise RuntimeError("请求不属于当前会话")
        rpc(base, cookie, "$events/result", {"clientId": client_id, "eventId": event_id, "outcome": outcome})
        return {"ok": True}
    except HTTPError as error:
        if error.code == 401 and not force_login:
            if stream is not None:
                stream.close()
            return respond_request(session_id, event_id, outcome, True)
        raise
    finally:
        if stream is not None:
            stream.close()


def message_text(message, kind="text"):
    return "".join(
        part.get("text", "")
        for part in message.get("content", [])
        if isinstance(part, dict) and part.get("type") == kind
    ).strip()


def tool_detail(name, arguments):
    try:
        decoded = json.loads(arguments or "{}")
    except json.JSONDecodeError:
        return short(arguments, 160)
    detail = decoded.get("command") or decoded.get("path") or decoded.get("description")
    if detail is None and name == "todo/write":
        todos = decoded.get("todos") or []
        detail = "%d 项任务" % len(todos)
    return short(detail if detail is not None else arguments, 160)


def tool_verb(name):
    if name in ("bash", "pwsh", "run_code"):
        return "运行"
    if name in ("edit", "write", "str_replace_editor"):
        return "修改"
    if name in ("read", "read_file"):
        return "读取"
    if name in ("web_search", "grep", "glob"):
        return "搜索"
    if name in ("web_fetch", "fetch"):
        return "访问网页"
    if name in ("subagent", "subagent_fork", "send_message"):
        return "子代理"
    if name == "todo/write":
        return "规划"
    return name or "工具"


def short(text, limit=180):
    text = " ".join((text or "").split())
    return text if len(text) <= limit else text[:limit - 1] + "…"


def clip(text, limit):
    text = (text or "").strip()
    return text if len(text) <= limit else text[:limit - 1] + "…"


def json_object(raw):
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        raise RuntimeError("JSON 格式无效") from None
    if not isinstance(value, dict):
        raise RuntimeError("JSON 必须是对象")
    return value


def required_text(value, label):
    if not isinstance(value, str) or not value.strip():
        raise RuntimeError("%s不能为空" % label)
    return value.strip()


def credential_ref(value):
    if not isinstance(value, str) or not CREDENTIAL_PATTERN.fullmatch(value):
        raise RuntimeError("凭据引用格式无效")
    return value


def bounded_integer(value, label, minimum, maximum=MAX_SAFE_INTEGER):
    if isinstance(value, bool) or not isinstance(value, int) or not minimum <= value <= maximum:
        raise RuntimeError("%s必须是 %d..%d 的整数" % (label, minimum, maximum))
    return value


def provider_input(raw):
    data = json_object(raw)
    if any(key in data for key in ("token", "value", "apiKey", "apiKeyValue")):
        raise RuntimeError("令牌必须通过 settings-server 提交")
    route = required_text(data.get("route"), "provider route")
    if not ROUTE_PATTERN.fullmatch(route):
        raise RuntimeError("provider route 格式无效")
    display_name = required_text(data.get("displayName") or route, "displayName")
    base_url = required_text(data.get("baseURL"), "baseURL")
    parsed = urlsplit(base_url)
    try:
        parsed.port
    except ValueError:
        raise RuntimeError("baseURL 端口无效") from None
    if any(character.isspace() for character in base_url):
        raise RuntimeError("baseURL 不能包含空白字符")
    if parsed.scheme not in ("http", "https") or not parsed.netloc or parsed.hostname is None:
        raise RuntimeError("baseURL 必须是有效的 http/https 地址")
    if parsed.scheme == "http" and parsed.hostname not in ("127.0.0.1", "localhost", "::1"):
        raise RuntimeError("远程 Provider 必须使用 HTTPS；HTTP 仅限本机回环地址")
    if parsed.username is not None or parsed.password is not None:
        raise RuntimeError("baseURL 不能包含凭据")
    api = data.get("api")
    if api not in PROVIDER_APIS:
        raise RuntimeError("api 不受支持")
    ref = credential_ref(data.get("apiKeyEnv"))
    models = data.get("models")
    if not isinstance(models, list) or len(models) != 1 or not isinstance(models[0], dict):
        raise RuntimeError("必须提供一个模型")
    model = models[0]
    model_id = required_text(model.get("id"), "模型 id")
    profile = {
        "displayName": display_name,
        "baseURL": base_url,
        "api": api,
        "apiKeyEnv": ref,
        "models": [{
            "id": model_id,
            "name": required_text(model.get("name") or model_id, "模型名称"),
            "contextWindow": bounded_integer(model.get("contextWindow"), "contextWindow", 1),
            "maxTokens": bounded_integer(model.get("maxTokens"), "maxTokens", 1),
            "input": ["text"],
        }],
    }
    return route, profile


def subagent_settings_input(raw, catalog):
    data = json_object(raw)
    depth = bounded_integer(data.get("maxDepth"), "maxDepth", 0, 8)
    active = bounded_integer(data.get("maxActiveSubagents"), "maxActiveSubagents", 1, 32)
    enabled = data.get("enabled")
    if not isinstance(enabled, bool):
        raise RuntimeError("enabled 必须是布尔值")
    allowed = data.get("allowedModels")
    if not isinstance(allowed, list):
        raise RuntimeError("allowedModels 必须是数组")
    available = {
        (group.get("id"), model.get("id"))
        for group in (catalog.get("groups") or []) if isinstance(group, dict)
        for model in (group.get("models") or []) if isinstance(model, dict)
    }
    routes = []
    seen = set()
    for route in allowed:
        if not isinstance(route, dict):
            raise RuntimeError("allowedModels 包含无效路由")
        provider = required_text(route.get("provider"), "provider")
        model = required_text(route.get("model"), "model")
        if (provider, model) not in available:
            raise RuntimeError("模型路由不在目录中：%s/%s" % (provider, model))
        if (provider, model) in seen:
            raise RuntimeError("模型路由重复：%s/%s" % (provider, model))
        seen.add((provider, model))
        routes.append({"provider": provider, "model": model})
    if enabled and not routes:
        raise RuntimeError("启用子代理模型选择时至少允许一个模型")
    return depth, active, enabled, routes


def namespace_view(description, name, required=False):
    view = next((item for item in (description.get("namespaces") or []) if item.get("ns") == name), None)
    if view is None:
        if required:
            raise RuntimeError("设置命名空间不可用：%s" % name)
        return None
    return view


def writable_namespace(description, name):
    view = namespace_view(description, name, True)
    if not description.get("writable"):
        raise RuntimeError("设置为只读")
    if not isinstance(view.get("revision"), int):
        raise RuntimeError("设置命名空间缺少 revision：%s" % name)
    return view


def mutate_namespace(base, cookie, description, name, ops):
    view = writable_namespace(description, name)
    written = rpc(base, cookie, "settings/mutate", {
        "ns": name, "ops": ops, "expectedRevision": view["revision"],
    }) or {}
    return {"revision": written.get("revision")}


def event_view(record):
    event = record.get("event", record)
    kind = event.get("type", "")
    data = event.get("data") or {}
    base = {"seq": event.get("seq", -1), "time": event.get("time", 0), "type": kind}
    if kind == "turn/start":
        return base | {"label": "开始新任务", "detail": "第 %s 轮" % data.get("turn", "?")}
    if kind == "user/message" and (data.get("source") or {}).get("kind") == "user":
        return base | {"label": "收到任务", "detail": short(message_text(data))}
    if kind == "assistant/message":
        message = data.get("message") or {}
        text = message_text(message)
        tools = [p.get("name", "tool") for p in message.get("content", []) if p.get("type") == "tool-call"]
        return base | {"label": "鲸娘回复", "detail": short(text or ("调用 " + ", ".join(tools) if tools else "回复已提交"))}
    if kind == "tool/call":
        name = data.get("name", "工具")
        return base | {"label": name, "detail": tool_detail(name, data.get("arguments", ""))}
    if kind == "tool/result":
        message = data.get("message") or {}
        failure = data.get("error") or {}
        detail = failure.get("reason") or failure.get("code") or message_text(message)
        return base | {"label": "工具失败" if failure else "工具完成", "detail": short(detail or "执行结束")}
    if kind == "approval/asked":
        return base | {"label": "等待确认", "detail": short(data.get("reason") or data.get("toolName") or "需要你的许可"), "approvalId": data.get("id")}
    if kind == "approval/decided":
        return base | {"label": "确认已处理", "detail": str(data.get("outcome", "")), "approvalId": data.get("id")}
    if kind == "turn/end":
        reason_value = data.get("reason") or {}
        reason = reason_value.get("kind", "unknown")
        failure = reason_value.get("error") or {}
        labels = {"completed": "任务完成", "error": "任务失败", "aborted": "任务已停止"}
        detail = failure.get("message") or failure.get("code") or reason
        return base | {"label": labels.get(reason, "本轮结束"), "detail": short(detail), "reason": reason}
    if kind == "todo/write":
        todos = data.get("todos") or []
        done = sum(t.get("status") == "completed" for t in todos)
        return base | {"label": "更新任务清单", "detail": "%d/%d 项完成" % (done, len(todos))}
    if kind in ("compaction/start", "compaction/end"):
        return base | {"label": "压缩上下文" if kind.endswith("start") else "压缩完成", "detail": "整理工作记忆"}
    if kind == "llm/retry":
        failure = data.get("failure") or {}
        return base | {"label": "模型请求重试", "detail": short(failure.get("message") or failure.get("code") or "稍后重试")}
    return None


def conversation_view(records):
    items = []
    tools = {}
    for record in records:
        event = record.get("event", record)
        kind = event.get("type", "")
        data = event.get("data") or {}
        seq = event.get("seq", -1)
        timestamp = event.get("time", 0)
        if kind == "user/message" and (data.get("source") or {}).get("kind") == "user":
            text = message_text(data)
            attachments = sum(
                part.get("type") in ("image", "file")
                for part in data.get("content", [])
                if isinstance(part, dict)
            )
            if attachments:
                text = (text + "\n" if text else "") + "[附件 ×%d]" % attachments
            if text:
                items.append({"key": "u%s" % seq, "kind": "user", "seq": seq, "time": timestamp, "text": clip(text, 12000)})
        elif kind == "assistant/message":
            message = data.get("message") or {}
            text = message_text(message)
            reasoning = message_text(message, "reasoning")
            if text or reasoning or data.get("interrupted"):
                items.append({
                    "key": "a%s" % seq,
                    "kind": "assistant",
                    "seq": seq,
                    "time": timestamp,
                    "text": clip(text, 12000),
                    "reasoning": clip(reasoning, 4000),
                    "interrupted": data.get("interrupted") == True,
                })
        elif kind == "tool/call":
            call_id = data.get("callId") or "seq-%s" % seq
            name = data.get("name") or "工具"
            item = {
                "key": "t%s-%s" % (seq, call_id),
                "kind": "tool",
                "seq": seq,
                "time": timestamp,
                "callId": call_id,
                "name": name,
                "verb": tool_verb(name),
                "detail": tool_detail(name, data.get("arguments", "")),
                "arguments": clip(data.get("arguments", ""), 5000),
                "result": "",
                "status": "running",
            }
            tools[call_id] = item
            items.append(item)
        elif kind == "tool/result":
            message = data.get("message") or {}
            call_id = message.get("toolCallId") or ""
            item = tools.get(call_id)
            if item is None:
                continue
            failure = data.get("error") or {}
            output = message_text(message)
            if failure:
                output = failure.get("reason") or failure.get("code") or output
            item["status"] = "failed" if failure or message.get("isError") else "done"
            item["result"] = clip(output or "执行结束", 5000)
        elif kind == "approval/asked":
            item = tools.get(data.get("callId") or "")
            if item is not None:
                item["status"] = "approval"
                item["approvalId"] = data.get("id", "")
        elif kind == "approval/decided":
            outcome = data.get("outcome", "")
            for item in tools.values():
                if item.get("approvalId") == data.get("id") and item["status"] == "approval":
                    item["status"] = "denied" if outcome in ("rejected", "cancelled", "unavailable") else "running"
        elif kind == "turn/end":
            reason_value = data.get("reason") or {}
            reason = reason_value.get("kind", "unknown")
            for item in tools.values():
                if item["status"] in ("running", "approval"):
                    item["status"] = "cancelled"
            if reason != "completed":
                failure = reason_value.get("error") or {}
                labels = {"aborted": "已停止", "error": "本轮失败", "max-tokens": "达到输出上限", "interrupted": "响应中断"}
                items.append({
                    "key": "n%s" % seq,
                    "kind": "notice",
                    "seq": seq,
                    "time": timestamp,
                    "status": "failed" if reason == "error" else "cancelled",
                    "text": short(failure.get("message") or failure.get("code") or labels.get(reason, reason), 1000),
                })
        elif kind == "llm/retry":
            failure = data.get("failure") or {}
            items.append({
                "key": "n%s" % seq,
                "kind": "notice",
                "seq": seq,
                "time": timestamp,
                "status": "retry",
                "text": "模型请求重试 · " + short(failure.get("message") or failure.get("code") or "稍后重试", 500),
            })
    return items


def request_view(value):
    event = value.get("event", "")
    request = value.get("request") or {}
    base = {
        "id": value.get("eventId", ""),
        "sessionId": value.get("agentId", ""),
        "callId": request.get("callId") or "",
    }
    if event == "approval/request":
        reason = request.get("displayReason") or {}
        return base | {
            "kind": "approval",
            "toolName": request.get("toolName") or "工具",
            "reason": reason.get("zh") or reason.get("zh-CN") or reason.get("en") or request.get("reason") or "此操作需要你的许可",
        }
    if event == "user-questions/request":
        return base | {
            "kind": "question",
            "questions": [
                {
                    "id": q.get("id", ""),
                    "header": q.get("header") or "",
                    "question": q.get("question", ""),
                    "detail": q.get("detail") or "",
                    "multi": q.get("multiSelect") == True,
                    "options": [
                        {"label": o.get("label", ""), "description": o.get("description") or ""}
                        for o in (q.get("options") or [])
                    ],
                }
                for q in (request.get("questions") or [])
            ],
        }
    return None


def mood_of(selected, items, events, projections):
    now_ms = int(time.time() * 1000)
    values = projections.get("values") or {}
    if (values.get("userQuestions") or {}).get("active"):
        return "notification", 0
    decided = {e.get("approvalId") for e in events if e["type"] == "approval/decided"}
    asked = [e for e in events if e["type"] == "approval/asked" and e.get("approvalId") not in decided]
    if asked and selected.get("running"):
        return "notification", 0
    running_subs = sum(bool(s.get("running")) and s.get("origin") == "subagent" for s in items)
    if running_subs:
        return "juggling", min(running_subs, 2)
    running_total = sum(bool(s.get("running")) and s.get("origin") != "subagent" for s in items)
    if selected.get("running"):
        last = events[-1] if events else {}
        last_type = last.get("type")
        compaction = [e for e in events if e["type"] in ("compaction/start", "compaction/end")]
        if compaction and compaction[-1]["type"] == "compaction/start":
            return "sweeping", 0
        if last_type == "tool/call":
            return "working", min(max(running_total, 1), 3)
        return "thinking", 0
    if running_total:
        return "working", min(running_total, 3)
    ends = [e for e in events if e["type"] == "turn/end"]
    if ends:
        elapsed = now_ms - ends[-1].get("time", 0)
        if ends[-1].get("reason") == "completed" and elapsed < 3040:
            return "attention", 0
        if ends[-1].get("reason") == "error" and elapsed < 1480:
            return "error", 0
    last_time = selected.get("updatedAt", 0)
    return ("sleeping" if now_ms - last_time > 60000 else "idle"), 0


def session_view(session, projections=None):
    values = ((projections if projections is not None else session.get("projections")) or {}).get("values") or {}
    model = ((values.get("modelSelection") or {}).get("next") or
             (values.get("modelSelection") or {}).get("lastUsed") or {})
    return {
        "id": session.get("sessionId", ""),
        "title": values.get("title") or session.get("title") or ("新会话" if session.get("blank") else "未命名会话"),
        "running": bool(session.get("running")),
        "updatedAt": session.get("updatedAt", 0),
        "cwd": session.get("cwd") or "",
        "provider": model.get("provider") or "",
        "model": model.get("model") or "默认模型",
    }


def subagent_roster(values, items):
    children = {session.get("sessionId"): session for session in items if session.get("origin") == "subagent"}
    roster = []
    for entry in (values.get("subagentCatalog") or []):
        if not isinstance(entry, dict):
            continue
        child = children.get(entry.get("id")) or {}
        child_view = session_view(child) if child else {}
        roster.append({
            "id": entry.get("id", ""),
            "label": entry.get("label") or entry.get("name") or child_view.get("title") or "子代理",
            "name": entry.get("name") or "",
            "mode": entry.get("mode") or "unknown",
            "running": bool(child.get("running")),
            "updatedAt": child.get("updatedAt", entry.get("createdAt", 0)),
            "provider": child_view.get("provider", ""),
            "model": child_view.get("model", ""),
        })
    return roster


def model_settings_view(model):
    context_window = model.get("contextWindow")
    max_tokens = model.get("maxTokens")
    modalities = model.get("input")
    return {
        "id": model.get("id") or "",
        "name": model.get("name") or model.get("id") or "",
        "contextWindow": context_window if isinstance(context_window, int) and not isinstance(context_window, bool) else 0,
        "maxTokens": max_tokens if isinstance(max_tokens, int) and not isinstance(max_tokens, bool) else 0,
        "input": [item for item in modalities if isinstance(item, str)] if isinstance(modalities, list) else ["text"],
    }


def configurable_provider_view(entry):
    native_auth = entry.get("nativeAuth") or {}
    return {
        "provider": entry.get("provider") or "",
        "displayName": entry.get("displayName") or entry.get("provider") or "",
        "settingsNs": entry.get("settingsNs") or "",
        "settingsPath": [part for part in (entry.get("settingsPath") or []) if isinstance(part, str)],
        "declared": entry.get("declared"),
        "defaultBaseURL": entry.get("defaultBaseURL") or "",
        "baseURLEnv": [part for part in (entry.get("baseURLEnv") or []) if isinstance(part, str)],
        "nativeAuth": {
            "env": [part for part in (native_auth.get("env") or []) if isinstance(part, str)],
            "oauth": bool(native_auth.get("oauth")),
        } if isinstance(native_auth, dict) and entry.get("nativeAuth") is not None else None,
    }


def optional_rpc(base, cookie, endpoint, args, fallback, errors, key):
    try:
        return rpc(base, cookie, endpoint, args)
    except HTTPError as error:
        if error.code == 401:
            raise
    except Exception:
        pass
    errors[key] = "可选设置读取失败"
    return fallback


def make_settings_snapshot(force_login=False):
    base, token, cookie = connect(force_login)
    try:
        description = rpc(base, cookie, "settings/describe", {}) or {}
        errors = {}
        values = {}
        namespaces = {}
        for name in SETTINGS_NAMESPACES:
            view = namespace_view(description, name)
            values[name] = view.get("value") if view is not None and isinstance(view.get("value"), dict) else {}
            namespaces[name] = {
                "available": view is not None,
                "revision": (view or {}).get("revision"),
                "writable": bool(description.get("writable")) and view is not None,
            }
            if view is None:
                errors[name] = "设置命名空间不可用"

        metadata = optional_rpc(base, cookie, "llm/listConfigurableProviders", {}, [], errors, "configurableProviders")
        metadata = [entry for entry in metadata if isinstance(entry, dict)]
        by_route = {entry.get("provider"): entry for entry in metadata}
        providers = []
        provider_values = values["llm-pi-ai"].get("providers")
        for route, profile in (provider_values or {}).items() if isinstance(provider_values, dict) else []:
            if not isinstance(profile, dict):
                continue
            declared = by_route.get(route) or {}
            models = profile.get("models")
            providers.append({
                "route": route,
                "displayName": profile.get("displayName") or declared.get("displayName") or route,
                "baseURL": profile.get("baseURL") or declared.get("defaultBaseURL") or "",
                "api": profile.get("api") or "",
                "apiKeyEnv": profile.get("apiKeyEnv") or "",
                "models": [model_settings_view(model) for model in (models or []) if isinstance(model, dict)] if isinstance(models, list) else [],
            })

        refs = sorted({provider["apiKeyEnv"] for provider in providers if provider["apiKeyEnv"]})
        credentials = {}
        try:
            for index in range(0, len(refs), 64):
                described = rpc(base, cookie, "credentials/describe", {"refs": refs[index:index + 64]}) or {}
                for ref, info in described.items():
                    if isinstance(info, dict):
                        credentials[ref] = {
                            "configured": bool(info.get("configured")),
                            "source": info.get("source") or "",
                            "writable": bool(info.get("writable")),
                        }
        except HTTPError as error:
            if error.code == 401:
                raise
            errors["credentials"] = "凭据状态读取失败"
        except Exception:
            errors["credentials"] = "凭据状态读取失败"

        roster = optional_rpc(base, cookie, "agentPresets/list", {}, {}, errors, "agentPresets") or {}
        presets = []
        for preset in (roster.get("presets") or []):
            if isinstance(preset, dict):
                presets.append({
                    "id": preset.get("id") or "",
                    "name": preset.get("name") or preset.get("id") or "",
                    "description": preset.get("description") or "",
                    "isDefault": bool(preset.get("isDefault")),
                    "broken": preset.get("broken") or "",
                })
        selected_default = values["agent-preset-registry"].get("selectedDefault")
        allowed_models = values["subagent-model-selection-settings"].get("allowedModels")
        return {
            "ok": True,
            "connected": True,
            "host": base,
            "writable": bool(description.get("writable")),
            "namespaces": namespaces,
            "providers": providers,
            "configurableProviders": [configurable_provider_view(entry) for entry in metadata],
            "credentials": credentials,
            "presets": presets,
            "selectedDefault": selected_default if isinstance(selected_default, str) else "",
            "subagent": {
                "maxDepth": values["subagent"].get("maxDepth"),
                "maxActiveSubagents": values["subagent"].get("maxActiveSubagents"),
            },
            "subagentModelSelection": {
                "enabled": bool(values["subagent-model-selection-settings"].get("enabled")),
                "allowedModels": [
                    {"provider": route.get("provider") or "", "model": route.get("model") or ""}
                    for route in (allowed_models or []) if isinstance(route, dict)
                ] if isinstance(allowed_models, list) else [],
            },
            "errors": errors,
        }
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return make_settings_snapshot(True)
        raise


def model_catalog(base, cookie):
    cache = CONFIG.parent / ".model-catalog.json"
    lock_path = CONFIG.parent / ".model-catalog.lock"
    CONFIG.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with lock_path.open("w") as lock:
        os.chmod(lock_path, 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX)
        cached = None
        try:
            candidate = json.loads(cache.read_text())
            if candidate.get("base") == base and isinstance(candidate.get("catalog"), dict):
                cached = candidate
                if 0 <= time.time() - candidate.get("createdAt", 0) < 30:
                    return candidate["catalog"]
        except (OSError, ValueError, TypeError, AttributeError, json.JSONDecodeError):
            pass
        try:
            catalog = rpc(base, cookie, "session/modelCatalog", {}) or {}
        except HTTPError:
            raise
        except (RuntimeError, URLError, TimeoutError, ConnectionError, OSError):
            if cached is not None:
                return cached["catalog"]
            return {"groups": [], "default": {}}
        write_private_json(cache, {"base": base, "createdAt": time.time(), "catalog": catalog})
        return catalog


def invalidate_model_catalog():
    CONFIG.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    lock_path = CONFIG.parent / ".model-catalog.lock"
    with lock_path.open("w") as lock:
        os.chmod(lock_path, 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX)
        (CONFIG.parent / ".model-catalog.json").unlink(missing_ok=True)


def snapshot_cache_path(base, selected_id):
    digest = hashlib.sha256((base + "\0" + selected_id).encode()).hexdigest()[:24]
    return CONFIG.parent / (".snapshot-" + digest + ".json")


def invalidate_snapshot(base, selected_id):
    cache = snapshot_cache_path(base, selected_id)
    lock_path = CONFIG.parent / ".snapshot.lock"
    CONFIG.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with lock_path.open("w") as lock:
        os.chmod(lock_path, 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX)
        cache.unlink(missing_ok=True)


def snapshot_with_cache(selected_id):
    base, token = load_config()
    cache = snapshot_cache_path(base, selected_id)
    lock_path = CONFIG.parent / ".snapshot.lock"
    CONFIG.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with lock_path.open("w") as lock:
        os.chmod(lock_path, 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX)
        try:
            cached = json.loads(cache.read_text())
            if 0 <= time.time() - cached.get("cachedAt", 0) < 1.5:
                return cached | {"cached": True}
        except (OSError, ValueError, TypeError, AttributeError, json.JSONDecodeError):
            pass
        result = make_snapshot(selected_id)
        result["cachedAt"] = time.time()
        write_private_json(cache, result)
        return result


def make_snapshot(selected_id, force_login=False):
    base, token, cookie = connect(force_login)
    try:
        return make_snapshot_with_connection(base, cookie, selected_id)
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return make_snapshot(selected_id, True)
        raise


def make_snapshot_with_connection(base, cookie, selected_id):
    value = rpc(base, cookie, "session/list", {"_request": {}})
    catalog = model_catalog(base, cookie)
    items = value.get("items", [])
    roots = [s for s in items if s.get("origin") != "subagent"]
    selected = next((s for s in roots if s.get("sessionId") == selected_id), None)
    if selected is None:
        selected = next((s for s in roots if s.get("running")), roots[0] if roots else None)
    result = {
        "ok": True,
        "connected": True,
        "host": base,
        "requestedId": selected_id,
        "selectionMatched": selected_id == "" or selected is not None and selected["sessionId"] == selected_id,
        "sessions": [session_view(s) for s in roots[:30]],
        "running": sum(bool(s.get("running")) for s in roots),
        "models": [
            {"provider": group.get("id", ""), "providerName": group.get("name") or group.get("id", ""), "id": model.get("id", ""), "name": model.get("name") or model.get("id", "")}
            for group in (catalog.get("groups") or [])
            for model in (group.get("models") or [])
        ],
        "defaultModel": catalog.get("default") or {},
        "selected": None,
        "events": [],
        "messages": [],
        "todos": [],
        "subagents": [],
        "mood": "idle",
        "tier": 0,
        "stats": {"tokens": 0, "output": 0, "turns": 0, "steps": 0},
    }
    if selected is None:
        return result
    sid = selected["sessionId"]
    projections = rpc(base, cookie, "session/projections", {"request": {"sessionId": sid}}) or {}
    seq = projections.get("asOfSeq", -1)
    records = []
    if seq >= 0:
        page = rpc(base, cookie, "session/page", {"request": {
            "address": {"kind": "session", "sessionId": sid},
            "throughSeq": seq,
            "maxMessages": 100,
            "turnWindow": {"minMessages": 50, "minTurns": 2},
        }})
        records = page.get("records", [])
    events = [view for record in records if (view := event_view(record)) is not None]
    values = projections.get("values") or {}
    usage = values.get("tokenUsage") or {}
    stats = values.get("sessionStats") or {}
    mood, tier = mood_of(selected, items, events, projections)
    result.update({
        "selected": session_view(selected, projections),
        "events": events[-12:],
        "messages": conversation_view(records)[-40:],
        "todos": [{"content": t.get("content", ""), "status": t.get("status", "pending")} for t in (values.get("todos") or [])[:6]],
        "subagents": subagent_roster(values, items),
        "mood": mood,
        "tier": tier,
        "stats": {
            "tokens": sum(usage.get(k, 0) or 0 for k in ("uncachedInputTokens", "outputTokens", "cacheReadTokens", "cacheWriteTokens")),
            "output": usage.get("outputTokens", 0) or 0,
            "turns": stats.get("turns", 0) or 0,
            "steps": stats.get("steps", 0) or 0,
        },
    })
    return result


def directory_listing(path="", force_login=False):
    base, token, cookie = connect(force_login)
    try:
        value = rpc(base, cookie, "directoryPicker/list", {"path": path} if path else {}) or {}
        return {
            "ok": True,
            "connected": True,
            "path": value.get("path") or "",
            "requested": path,
            "home": value.get("home") or "",
            "crumbs": [
                {"name": crumb.get("name") or "", "path": crumb.get("path") or "", "hidden": bool(crumb.get("hidden"))}
                for crumb in (value.get("crumbs") or []) if isinstance(crumb, dict)
            ],
            "entries": [
                {"name": entry.get("name") or "", "path": entry.get("path") or "", "hidden": bool(entry.get("hidden"))}
                for entry in (value.get("entries") or []) if isinstance(entry, dict)
            ],
            "truncated": bool(value.get("truncated")),
        }
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return directory_listing(path, True)
        raise


def directory_command(path):
    try:
        emit(directory_listing(path))
    except SetupNeeded as error:
        emit({"ok": False, "connected": False, "setup": True, "requested": path, "error": str(error)})
    except (HTTPError, URLError, TimeoutError, ConnectionError, OSError) as error:
        reason = getattr(error, "reason", None) or getattr(error, "code", None) or "连接失败"
        emit({"ok": False, "connected": False, "requested": path, "error": "无法读取 DSH 目录：%s" % reason})
    except Exception as error:
        emit({"ok": False, "connected": False, "requested": path, "error": short(str(error), 240)})


def export_session(session_id, kind, force_login=False):
    sid = required_text(session_id, "sessionId")
    if kind not in ("markdown", "zip"):
        raise RuntimeError("导出格式必须是 markdown 或 zip")
    base, token, cookie = connect(force_login)
    response = None
    temporary = None
    created = False
    try:
        endpoint = "session.markdown" if kind == "markdown" else "session.export"
        query = {"sessionId": sid}
        if kind == "zip":
            query["includeDescendants"] = "true"
        request = Request(base + "/api/" + endpoint + "?" + urlencode(query), headers={"Cookie": cookie})
        response = OPENER.open(request, timeout=30)
        content_type = response.headers.get_content_type()
        allowed = {"text/markdown"} if kind == "markdown" else {"application/zip", "application/octet-stream"}
        if content_type not in allowed:
            raise RuntimeError("DSH 导出返回了意外内容类型：%s" % content_type)
        raw_length = response.headers.get("Content-Length")
        if raw_length is not None:
            try:
                length = int(raw_length)
            except ValueError:
                raise RuntimeError("DSH 导出返回了无效 Content-Length") from None
            if length > EXPORT_BYTE_LIMIT:
                raise RuntimeError("导出超过 1 GiB 安全上限")
        DOWNLOAD.mkdir(parents=True, exist_ok=True)
        suffix = "md" if kind == "markdown" else "zip"
        name = "dsh-%s-%s-%s.%s" % (
            time.strftime("%Y%m%d-%H%M%S"), hashlib.sha256(sid.encode()).hexdigest()[:10],
            uuid.uuid4().hex[:6], suffix,
        )
        target = DOWNLOAD / name
        temporary = DOWNLOAD / ("." + name + "." + uuid.uuid4().hex + ".tmp")
        descriptor = os.open(temporary, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        created = True
        size = 0
        with os.fdopen(descriptor, "wb") as output:
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                size += len(chunk)
                if size > EXPORT_BYTE_LIMIT:
                    raise RuntimeError("导出超过 1 GiB 安全上限")
                output.write(chunk)
        os.replace(temporary, target)
        created = False
        temporary = None
        return {"ok": True, "value": {"path": str(target), "name": name, "bytes": size, "kind": kind}}
    except HTTPError as error:
        if created and temporary is not None:
            temporary.unlink(missing_ok=True)
        if error.code == 401 and not force_login:
            return export_session(session_id, kind, True)
        raise
    except Exception:
        if created and temporary is not None:
            temporary.unlink(missing_ok=True)
        raise
    finally:
        if response is not None:
            response.close()


def action(action_name, args, force_login=False):
    base, token, cookie = connect(force_login)
    try:
        if action_name == "prompt":
            sid, text = args
            value = rpc(base, cookie, "session/prompt", {"request": {
                "requestId": str(uuid.uuid4()), "sessionId": sid, "mode": "queue",
                "content": [{"type": "text", "text": text}],
            }})
        elif action_name == "cancel":
            value = rpc(base, cookie, "session/cancel", {"request": {"sessionId": args[0]}})
        elif action_name == "create":
            if args and (not isinstance(args[0], str) or args[0] == ""):
                raise RuntimeError("cwd不能为空")
            request = {"cwd": args[0]} if args else {}
            value = rpc(base, cookie, "session/create", {"request": request})
        elif action_name == "select-model":
            sid, provider, model = args
            value = rpc(base, cookie, "session/selectModel", {"request": {"sessionId": sid, "provider": provider, "model": model}})
            invalidate_model_catalog()
        elif action_name == "approval":
            sid, event_id, decision = args
            if decision not in ("allowed-once", "rejected"):
                raise RuntimeError("未知确认结果")
            value = respond_request(sid, event_id, {"kind": "result", "value": decision})
        elif action_name == "answer":
            sid, event_id, raw_answers = args
            answers = json.loads(raw_answers)
            if not isinstance(answers, list):
                raise RuntimeError("答案格式无效")
            clean_answers = []
            for answer in answers:
                clean = {"id": answer["id"], "selected": answer.get("selected") or []}
                if answer.get("custom"):
                    clean["custom"] = answer["custom"]
                clean_answers.append(clean)
            value = respond_request(sid, event_id, {"kind": "result", "value": {"answers": clean_answers}})
        elif action_name == "reject-question":
            sid, event_id = args
            value = respond_request(sid, event_id, {
                "kind": "rejected",
                "error": {"name": "UserQuestionError", "code": "cancelled", "message": "declined"},
            })
        elif action_name == "save-provider":
            route, profile = provider_input(args[0])
            description = rpc(base, cookie, "settings/describe", {}) or {}
            current_value = namespace_view(description, "llm-pi-ai", True).get("value") or {}
            current_providers = current_value.get("providers") or {}
            if not isinstance(current_providers, dict):
                raise RuntimeError("现有 providers 配置无效")
            current = current_providers.get(route) or {}
            if not isinstance(current, dict):
                raise RuntimeError("现有 Provider 配置无效")
            current_models = current.get("models", [])
            if not isinstance(current_models, list):
                raise RuntimeError("现有 Provider models 配置无效")
            replacement = profile["models"][0]
            models = []
            replaced = False
            for model in current_models:
                if not isinstance(model, dict):
                    raise RuntimeError("现有 Provider 包含无效模型")
                if model.get("id") == replacement["id"]:
                    merged = dict(model)
                    merged.update(replacement)
                    if "input" in model:
                        merged["input"] = model["input"]
                    models.append(merged)
                    replaced = True
                else:
                    models.append(model)
            if not replaced:
                models.append(replacement)
            merged_profile = dict(current)
            merged_profile.update(profile)
            merged_profile["models"] = models
            value = mutate_namespace(base, cookie, description, "llm-pi-ai", [
                {"op": "set", "path": ["providers", route], "value": merged_profile},
            ])
            invalidate_model_catalog()
        elif action_name == "forget-token":
            value = rpc(base, cookie, "credentials/unset", {"ref": credential_ref(args[0])})
            invalidate_model_catalog()
        elif action_name == "save-subagents":
            description = rpc(base, cookie, "settings/describe", {}) or {}
            catalog = rpc(base, cookie, "session/modelCatalog", {}) or {}
            depth, active, enabled, routes = subagent_settings_input(args[0], catalog)
            original = namespace_view(description, "subagent", True).get("value") or {}
            first = mutate_namespace(base, cookie, description, "subagent", [
                {"op": "set", "path": ["maxDepth"], "value": depth},
                {"op": "set", "path": ["maxActiveSubagents"], "value": active},
            ])
            try:
                selection = mutate_namespace(base, cookie, description, "subagent-model-selection-settings", [
                    {"op": "set", "path": ["enabled"], "value": enabled},
                    {"op": "set", "path": ["allowedModels"], "value": routes},
                ])
            except Exception:
                try:
                    rpc(base, cookie, "settings/mutate", {
                        "ns": "subagent",
                        "ops": [
                            {"op": "set", "path": ["maxDepth"], "value": original.get("maxDepth")},
                            {"op": "set", "path": ["maxActiveSubagents"], "value": original.get("maxActiveSubagents")},
                        ],
                        "expectedRevision": first.get("revision"),
                    })
                except Exception:
                    raise RuntimeError("子代理设置仅部分保存：并发与深度已更新，模型限制未保存，自动回滚失败，请立即检查设置") from None
                raise
            value = {"revision": selection.get("revision")}
        elif action_name == "select-preset":
            preset = required_text(args[0], "preset")
            description = rpc(base, cookie, "settings/describe", {}) or {}
            view = writable_namespace(description, "agent-preset-registry")
            written = rpc(base, cookie, "settings/update", {
                "ns": "agent-preset-registry",
                "patch": {"selectedDefault": preset},
                "expectedRevision": view["revision"],
            }) or {}
            value = {"revision": written.get("revision")}
        elif action_name == "session-preset":
            sid, preset = args
            value = rpc(base, cookie, "agentPresets/select", {
                "agentId": required_text(sid, "sessionId"),
                "agentPreset": required_text(preset, "preset"),
            })
        elif action_name == "subagent-prompt":
            child_id, text = args
            try:
                value = rpc(base, cookie, "subagents/prompt", {"request": {
                    "requestId": str(uuid.uuid4()),
                    "childSessionId": required_text(child_id, "childSessionId"),
                    "delivery": "queue",
                    "content": [{"type": "text", "text": required_text(text, "提示词")}],
                }})
            except RuntimeError as error:
                if "follow-up is temporarily unavailable" not in str(error):
                    raise
                raise RuntimeError("子代理暂时无法接收消息：运行树未激活、正在关闭或并发已满，请稍后重试") from None
        elif action_name == "subagent-stop":
            value = rpc(base, cookie, "subagents/interruptByUser", {
                "childSessionId": required_text(args[0], "childSessionId"),
            })
        else:
            raise RuntimeError("未知操作")
        return {"ok": True, "value": value}
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return action(action_name, args, True)
        raise


def save_credential(ref, value, force_login=False):
    base, token, cookie = connect(force_login)
    try:
        rpc(base, cookie, "credentials/set", {"ref": ref, "value": value})
        invalidate_model_catalog()
        return {"ok": True}
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return save_credential(ref, value, True)
        raise


def android_credentials():
    try:
        data = json.loads(ANDROID_CONFIG.read_text())
        token = data["token"]
        if not isinstance(token, str) or not re.fullmatch(r"[0-9a-f]{64}", token):
            raise ValueError
        return token
    except (OSError, KeyError, TypeError, ValueError, json.JSONDecodeError):
        return None


def android_native(method, path, data=None, token=None, raw=False):
    token = token or android_credentials()
    if not token:
        raise RuntimeError("尚未配对原生控制桥")
    body = None if data is None else json.dumps(data, separators=(",", ":")).encode()
    request = Request(ANDROID_ORIGIN + path, data=body, method=method, headers={
        "Authorization": "Bearer " + token,
        "Content-Type": "application/json",
    })
    try:
        response = OPENER.open(request, timeout=6)
    except HTTPError as error:
        if error.code == 401:
            raise RuntimeError("配对已失效，请在 APK 轮换令牌后重新配对") from None
        try:
            detail = json.loads(error.read(4096)).get("error")
        except Exception:
            detail = None
        raise RuntimeError("原生控制桥拒绝请求：%s" % (detail or error.code)) from None
    with response:
        payload = response.read(2 * 1024 * 1024 + 1)
    if len(payload) > 2 * 1024 * 1024:
        raise RuntimeError("原生控制桥响应过大")
    return payload if raw else json.loads(payload)


def android_local_host():
    try:
        base, unused_token = load_config()
    except SetupNeeded:
        return True
    if urlsplit(base).hostname not in ("127.0.0.1", "localhost", "::1"):
        raise RuntimeError("远程 DSH 不支持访问这台手机；请在手机本机 DSH 会话使用")


def android_pair(token):
    if not isinstance(token, str) or not re.fullmatch(r"[0-9a-f]{64}", token):
        raise RuntimeError("配对令牌格式无效")
    status = android_native("GET", "/v1/status", token=token)
    write_private_json(ANDROID_CONFIG, {"version": 1, "token": token})
    for old in (CONFIG.parent / "screens").glob("screen-*.jpg"):
        old.unlink(missing_ok=True)
    return {"paired": True, "status": status}


def android_state(action_id=""):
    if not android_credentials():
        return {"ok": True, "paired": False, "canControl": False, "canCapture": False, "pending": []}
    try:
        status = android_native("GET", "/v1/status")
        pending = android_native("GET", "/v1/actions").get("pending", [])
        result = {"ok": True, "paired": True, "pending": pending, **status}
        if action_id:
            if not re.fullmatch(r"[A-Za-z0-9_.:-]{8,100}", action_id):
                raise RuntimeError("操作 ID 格式无效")
            try:
                result["action"] = android_native("GET", "/v1/actions/" + action_id)
            except RuntimeError as error:
                if "UNKNOWN_ACTION" not in str(error):
                    raise
                result["action"] = {"requestId": action_id, "state": "unknown", "error": "APK 重启后不能确认操作是否执行，请勿自动重试"}
        return result
    except (HTTPError, URLError, TimeoutError, ConnectionError, OSError):
        return {"ok": False, "paired": True, "canControl": False, "canCapture": False, "pending": [], "error": "控制桥离线；请打开 APK 启动服务并开启无障碍"}
    except RuntimeError as error:
        return {"ok": False, "paired": True, "canControl": False, "canCapture": False, "pending": [], "error": str(error)}


def android_submit(data):
    android_local_host()
    if not isinstance(data, dict) or data.get("kind") not in ANDROID_ACTIONS:
        raise RuntimeError("未知 Android 操作")
    kind = data["kind"]
    fields = {
        "tap": {"x", "y", "screen", "id", "targetText", "long"},
        "swipe": {"x", "y", "x2", "y2", "durationMs"},
        "visual": {"observation", "x", "y", "x2", "y2", "action", "durationMs"},
        "text": {"text", "replace"}, "type": {"text", "replace", "submit", "screen", "id", "targetText"},
        "scroll": {"screen", "id", "targetText", "direction"}, "collect": {"screen", "id", "maxPages", "until"},
        "key": {"key", "screen"}, "back": set(), "home": set(),
        "open": {"app", "url"}, "intent": {"kind", "hour", "minute", "days", "seconds", "message", "title", "begin", "end", "all_day", "location", "description", "number", "text", "app", "destination", "lat", "lng", "mode", "map", "page"},
        "notify": {"title", "text"}, "clipboard": {"set", "get"}, "shell": {"command", "timeoutMs"}, "handoff": {"reason"},
        "bg_open": {"app"}, "bg_visual": {"observation", "x", "y", "x2", "y2", "action", "durationMs"}, "bg_key": {"key"}, "bg_text": {"text", "x", "y", "submit"},
    }
    allowed = {"kind", "requestId", "expectedPackage", "taskId"} | fields[kind]
    if set(data) - allowed:
        raise RuntimeError("Android 操作包含未知参数：%s" % ",".join(sorted(set(data) - allowed)))
    payload = {key: value for key, value in data.items() if key in allowed}
    if kind == "back":
        kind, payload["kind"] = "key", "key"; payload["key"] = "back"
    elif kind == "home":
        kind, payload["kind"] = "key", "key"; payload["key"] = "home"
    if kind in ("tap", "swipe") and "x" in payload:
        for key in (("x", "y", "x2", "y2") if kind == "swipe" else ("x", "y")):
            if isinstance(payload.get(key), bool) or not isinstance(payload.get(key), (int, float)) or not 0 <= payload[key] <= 1:
                raise RuntimeError("坐标必须在 0..1 之间")
    if kind == "swipe" and (isinstance(payload.get("durationMs"), bool) or not isinstance(payload.get("durationMs"), int) or not 100 <= payload["durationMs"] <= 2000):
        raise RuntimeError("滑动时长必须为 100..2000 ms")
    if kind in ("text", "type") and (not isinstance(payload.get("text"), str) or len(payload["text"]) > 8192):
        raise RuntimeError("文本参数无效")
    payload["requestId"] = payload.get("requestId") or str(uuid.uuid4())
    if not isinstance(payload["requestId"], str) or not re.fullmatch(r"[A-Za-z0-9_.:-]{8,100}", payload["requestId"]):
        raise RuntimeError("操作 ID 格式无效")
    if kind in ("tap", "swipe", "visual", "text", "type", "scroll", "key", "collect") and not payload.get("expectedPackage"):
        status = android_native("GET", "/v1/status")
        payload["expectedPackage"] = (status.get("screen") or {}).get("package") or ""
    return android_native("POST", "/v1/actions", payload)


def android_screenshot():
    android_local_host()
    return android_save_image(android_native("GET", "/v1/screenshot", raw=True))


def android_background_screenshot():
    android_local_host()
    return android_save_image(android_native("GET", "/v1/background/screenshot", raw=True))


def android_save_image(image):
    directory = CONFIG.parent / "screens"
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    target = directory / ("screen-%s.jpg" % uuid.uuid4().hex)
    descriptor = os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    with os.fdopen(descriptor, "wb") as output:
        output.write(image)
    screens = sorted(directory.glob("screen-*.jpg"), key=lambda path: path.stat().st_mtime, reverse=True)
    for old in screens[2:]:
        old.unlink(missing_ok=True)
    return {"ok": True, "path": str(target), "bytes": len(image), "capturedAt": int(time.time() * 1000)}


def android_stop():
    try:
        return android_native("POST", "/v1/emergency-stop", {})
    except (URLError, ConnectionError, TimeoutError, OSError):
        return {"ok": False, "error": "控制桥不可达；请在 APK 或前台通知中停止"}


def android_pause():
    return android_native("POST", "/v1/pause", {})


def android_ocr():
    android_local_host()
    return android_native("GET", "/v1/ocr")


def android_diagnostics():
    return android_native("GET", "/v1/diagnostics")


def android_selfcheck():
    return android_native("POST", "/v1/selfcheck", {})


def phone_tool(name, description, properties=None, required=None):
    return {"name": name, "description": description, "inputSchema": {"type": "object", "properties": properties or {}, "required": required or [], "additionalProperties": False}}


def phone_schema(kind, description=""):
    value = {"type": kind}
    if description:
        value["description"] = description
    return value


def phone_enum(*values):
    return {"type": "string", "enum": list(values)}


MCP_TOOLS = [
    phone_tool("apps", "列出本机能打开的应用，可按名称或包名筛选。", {"query": phone_schema("string")}),
    phone_tool("open", "打开应用或网址/深链（拒绝 file/javascript/intent）；启动回话不代表业务完成。background 需要特权后台屏，不可用时会明确拒绝。", {"app": phone_schema("string"), "url": phone_schema("string"), "background": phone_schema("boolean")}),
    phone_tool("intent", "交给系统应用处理 alarm/timer/calendar/dial/sms_draft/share/navigate/settings 事务，字段按类型提供。", {"kind": phone_enum("alarm", "timer", "calendar", "dial", "sms_draft", "share", "navigate", "settings"), "hour": phone_schema("integer"), "minute": phone_schema("integer"), "days": {"type": "array", "items": phone_schema("integer")}, "seconds": phone_schema("integer"), "message": phone_schema("string"), "title": phone_schema("string"), "begin": phone_schema("string"), "end": phone_schema("string"), "all_day": phone_schema("boolean"), "location": phone_schema("string"), "description": phone_schema("string"), "number": phone_schema("string"), "text": phone_schema("string"), "app": phone_schema("string"), "destination": phone_schema("string"), "lat": phone_schema("number"), "lng": phone_schema("number"), "mode": phone_enum("drive", "transit", "walk", "ride"), "map": phone_enum("amap", "baidu"), "page": phone_enum("home", "wifi", "bluetooth", "mobile_network", "airplane", "display", "sound", "battery", "location", "date", "language", "storage", "nfc", "app_notifications")}, ["kind"]),
    phone_tool("calendar_list", "读取手机时区日历，最多 31 天、50 条，需要用户授予只读日历权限。", {"start_date": phone_schema("string"), "end_date": phone_schema("string")}, ["start_date", "end_date"]),
    phone_tool("notify", "给用户发一条 Android 通知。", {"title": phone_schema("string"), "text": phone_schema("string")}, ["title", "text"]),
    phone_tool("clipboard", "set 写入剪贴板；get:true 读取，读取时 Android 要求控制 APK 在前台。", {"set": phone_schema("string"), "get": phone_schema("boolean")}),
    phone_tool("screen", "读取带一次性控件编号的当前屏幕。detail 附坐标，image 保存截图并返回 observation，ocr 使用本机 ML Kit；密码与证件样式文本脱敏。", {"detail": phone_schema("boolean"), "image": phone_schema("boolean"), "ocr": phone_schema("boolean"), "background": phone_schema("boolean")}),
    phone_tool("collect", "原生单次批准后自动滚动并收集列表，最多 30 页。", {"screen": phone_schema("string"), "list": phone_schema("integer"), "max_pages": phone_schema("integer"), "until": phone_schema("string")}, ["screen", "list"]),
    phone_tool("tap", "按 screen/id 或精确文字点击控件，long 可长按；也兼容归一化 x/y 坐标。", {"screen": phone_schema("string"), "id": phone_schema("integer"), "long": phone_schema("boolean"), "text": phone_schema("string"), "x": phone_schema("number"), "y": phone_schema("number")}),
    phone_tool("type", "在指定或当前聚焦输入框替换文本；submit 可提交，秘密字段交还用户。", {"screen": phone_schema("string"), "id": phone_schema("integer"), "target_text": phone_schema("string"), "text": phone_schema("string"), "submit": phone_schema("boolean")}, ["text"]),
    phone_tool("scroll", "滚动指定或主列表，方向 up/down/left/right。", {"screen": phone_schema("string"), "id": phone_schema("integer"), "text": phone_schema("string"), "direction": phone_enum("up", "down", "left", "right")}, ["direction"]),
    phone_tool("key", "按 back/home/recents/notifications 系统键。", {"key": phone_enum("back", "home", "recents", "notifications"), "screen": phone_schema("string")}, ["key"]),
    phone_tool("tap_xy", "按最近一次截图像素坐标执行 tap/long/swipe，每张 observation 只能使用一次，90 秒过期。", {"observation": phone_schema("string"), "x": phone_schema("integer"), "y": phone_schema("integer"), "action": phone_enum("tap", "long", "swipe"), "x2": phone_schema("integer"), "y2": phone_schema("integer"), "duration_ms": phone_schema("integer")}, ["observation", "x", "y"]),
    phone_tool("skills", "列出手机技能和待确认草稿，或从 Documents/Download 导入 .md 草稿；收下和停用必须在 Widget 操作。", {"action": phone_enum("list", "import"), "path": phone_schema("string")}, ["action"]),
    phone_tool("run", "顺序执行最多 30 步 read/open/tap/type/scroll/key/wait/collect；支持字面选择器、expect、optional 和 timeout_ms，失败即停且不重放。", {"steps": {"type": "array", "items": phone_schema("object")}, "skill": phone_schema("string"), "params": phone_schema("object"), "screen": phone_enum("main", "background")}),
    phone_tool("handoff", "把登录、验证码、支付或不确定步骤交给用户，等待原生界面继续或停止。", {"reason": phone_schema("string")}, ["reason"]),
    phone_tool("android_shell", "在独立开启后执行一次非交互 Android sh 命令；可选 App/Shizuku/Sui/Root/ADB 后端，返回真实 UID 和退出状态，每条原生确认，最多 60 秒、64KiB 输出。", {"command": phone_schema("string"), "timeout_ms": phone_schema("integer")}, ["command"]),
    phone_tool("diagnostics", "读取脱敏能力状态与最近 50 条不含屏幕内容/输入文本的操作记录。", {"refresh": phone_schema("boolean"), "section": phone_enum("summary", "actions", "capabilities", "selfcheck")}),
    phone_tool("status", "读取控制桥状态或指定 requestId 的执行结果。", {"requestId": phone_schema("string")}),
    phone_tool("stop", "紧急停止控制服务；已完成动作不能撤销。"),
    phone_tool("swipe", "兼容接口：按归一化坐标滑动。", {"x": phone_schema("number"), "y": phone_schema("number"), "x2": phone_schema("number"), "y2": phone_schema("number"), "durationMs": phone_schema("integer")}, ["x", "y", "x2", "y2", "durationMs"]),
    phone_tool("text", "兼容接口：在当前聚焦输入框输入文本，不自动提交。", {"text": phone_schema("string"), "replace": phone_schema("boolean")}, ["text"]),
]


def phone_elements(screen):
    values = []
    def visit(node, parent=None):
        if not isinstance(node, dict):
            return
        item = dict(node); item.pop("children", None); item["parent"] = parent
        values.append(item)
        for child in node.get("children") or []:
            visit(child, item)
    visit(screen.get("tree") or {})
    return values


def phone_select(screen, selector, unique=True):
    if not isinstance(selector, dict):
        raise RuntimeError("选择器必须是对象")
    if "id" in selector:
        values = [item for item in phone_elements(screen) if item.get("id") == selector["id"] and selector.get("screen", screen.get("id")) == screen.get("id")]
    else:
        if not any(key in selector for key in ("text", "desc", "view_id", "role")):
            raise RuntimeError("字面选择器至少需要 text/desc/view_id/role")
        values = []
        for item in phone_elements(screen):
            if "text" in selector and item.get("text") != selector["text"]:
                continue
            if "desc" in selector and item.get("description") != selector["desc"]:
                continue
            if "view_id" in selector and item.get("viewId") != selector["view_id"]:
                continue
            if "role" in selector and item.get("role") != selector["role"]:
                continue
            if "in" in selector:
                ancestors = phone_select(screen, selector["in"])
                if len(ancestors) != 1:
                    return []
                ancestor, parent = ancestors[0], item.get("parent")
                inside = False
                while parent is not None:
                    if parent.get("id") == ancestor.get("id"):
                        inside = True; break
                    parent = parent.get("parent")
                if not inside:
                    continue
            values.append(item)
    if "index" in selector:
        index = selector["index"]
        values = [values[index]] if isinstance(index, int) and not isinstance(index, bool) and 0 <= index < len(values) else []
    if unique and len(values) > 1:
        raise RuntimeError("TARGET_AMBIGUOUS")
    return values


def phone_condition(screen, condition, before=None):
    if not isinstance(condition, dict) or len(condition) != 1:
        return False
    kind, value = next(iter(condition.items()))
    if kind == "exists": return bool(phone_select(screen, value, False))
    if kind == "gone": return False if screen.get("treeAvailable") is False or screen.get("truncated") and isinstance(value, dict) and "in" not in value else not phone_select(screen, value, False)
    if kind == "app": return screen.get("packageVerified") is not False and screen.get("package") == value
    if kind == "changed": return value is True and before is not None and (screen.get("package"), screen.get("tree")) != (before.get("package"), before.get("tree"))
    if kind == "text_equals":
        if screen.get("treeAvailable") is False: return False
        selected = phone_select(screen, value.get("on") or {})
        return len(selected) == 1 and not selected[0].get("password") and (selected[0].get("content") if "content" in selected[0] else selected[0].get("text")) == value.get("text")
    if kind == "any": return bool(value) and any(phone_condition(screen, item, before) for item in value)
    if kind == "all": return bool(value) and all(phone_condition(screen, item, before) for item in value)
    return False


PHONE_LAST_SCREENS = {"main": None, "background": None}


def phone_screen(arguments=None):
    arguments = arguments or {}
    android_local_host()
    if arguments.get("background"):
        screen = android_native("GET", "/v1/background/screen")
        nodes = []
        for index, line in enumerate((screen.get("ocr") or {}).get("lines") or [], 1):
            nodes.append({"id": index, "role": "text", "text": line.get("text"), "bounds": line.get("bounds")})
        screen["tree"] = {"id": 0, "role": "display", "children": nodes}
        screen["elements"] = nodes
        PHONE_LAST_SCREENS["background"] = screen
        if arguments.get("image"): screen["capture"] = android_background_screenshot()
        return screen
    screen = android_native("GET", "/v1/screen")
    elements = phone_elements(screen)
    screen["elements"] = [{key: value for key, value in item.items() if key not in ("parent", "children") and (arguments.get("detail") or key != "bounds")} for item in elements]
    if not arguments.get("detail"):
        screen.pop("tree", None)
    if arguments.get("image"):
        capture = android_screenshot()
        screen["capture"] = capture; screen["observation"] = screen.get("id")
    if arguments.get("ocr"):
        screen["ocr"] = android_native("GET", "/v1/ocr")
    PHONE_LAST_SCREENS["main"] = screen
    return screen


def phone_wait_action(request_id, timeout=75):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        state = android_state(request_id)
        if not state.get("ok"):
            raise RuntimeError("控制桥断线，操作结果未知；不要自动重试")
        action = state.get("action") or {}
        if action.get("state") in ("succeeded", "failed", "cancelled", "denied", "expired", "unknown"):
            if action.get("state") != "succeeded":
                raise RuntimeError("%s: %s" % (action.get("state"), action.get("error") or "操作未完成"))
            return action
        time.sleep(.5 if deadline - time.monotonic() > timeout - 5 else 1)
    raise RuntimeError("操作等待超时，结果可能未知；不要自动重试")


def phone_execute(request, timeout=130):
    submitted = android_submit(request)
    action = phone_wait_action(submitted["requestId"], timeout)
    result = action.get("result")
    if isinstance(result, dict):
        return {"requestId": submitted["requestId"], "state": action.get("state"), **result}
    return action


def phone_background_target(arguments):
    screen = PHONE_LAST_SCREENS.get("background")
    if not screen: raise RuntimeError("请先读取后台屏幕")
    if arguments.get("screen") and arguments["screen"] != screen.get("id"): raise RuntimeError("STALE_BACKGROUND_SCREEN")
    selected = phone_select(screen, {"id": arguments["id"]} if arguments.get("id") is not None else {"text": arguments.get("targetText") or arguments.get("text")})
    if not selected: raise RuntimeError("TARGET_NOT_FOUND")
    bounds = selected[0].get("bounds")
    if not isinstance(bounds, list) or len(bounds) != 4: raise RuntimeError("OCR_TARGET_HAS_NO_COORDINATES")
    return screen, int((bounds[0] + bounds[2]) / 2), int((bounds[1] + bounds[3]) / 2)


def phone_background_run(arguments):
    steps = arguments.get("steps")
    if not isinstance(steps, list) or not 1 <= len(steps) <= 30: raise RuntimeError("后台 run 需要 1..30 个 steps；技能回放请使用主屏或展开步骤")
    results, current = [], None; deadline = time.monotonic() + 540
    def point(item):
        bounds = item.get("bounds")
        if not isinstance(bounds, list) or len(bounds) != 4: raise RuntimeError("OCR_TARGET_HAS_NO_COORDINATES")
        return int((bounds[0] + bounds[2]) / 2), int((bounds[1] + bounds[3]) / 2)
    for index, step in enumerate(steps):
        before = current
        try:
            kind = step["do"]
            if kind == "read": current = phone_screen({"background": True}); result = current
            elif kind == "open": result = phone_execute({"kind": "bg_open", "app": step["app"]}); current = None
            elif kind == "key": result = phone_execute({"kind": "bg_key", "key": step["key"]}); current = None
            elif kind == "wait": current = phone_screen({"background": True})
            else:
                current = current or phone_screen({"background": True})
                if kind == "tap":
                    selected = phone_select(current, step.get("on") or {})
                    if not selected: raise RuntimeError("TARGET_NOT_FOUND")
                    x, y = point(selected[0]); result = phone_execute({"kind": "bg_visual", "observation": current["id"], "x": x, "y": y, "action": "long" if step.get("long") else "tap"})
                elif kind == "type":
                    request = {"kind": "bg_text", "text": step["text"], "submit": step.get("submit", False)}
                    if step.get("on"):
                        selected = phone_select(current, step["on"])
                        if not selected: raise RuntimeError("TARGET_NOT_FOUND")
                        request["x"], request["y"] = point(selected[0])
                    result = phone_execute(request)
                elif kind == "scroll":
                    width, height = current.get("width"), current.get("height"); direction = step["dir"]
                    horizontal = direction in ("left", "right"); x = y = 0
                    if horizontal: x, y = int(width * (.75 if direction == "left" else .25)), height // 2
                    else: x, y = width // 2, int(height * (.75 if direction == "up" else .25))
                    x2 = int(width * (.25 if direction == "left" else .75)) if horizontal else x
                    y2 = y if horizontal else int(height * (.25 if direction == "up" else .75))
                    result = phone_execute({"kind": "bg_visual", "observation": current["id"], "x": x, "y": y, "x2": x2, "y2": y2, "action": "swipe", "durationMs": 400})
                else: raise RuntimeError("后台计划不支持 " + kind)
                current = None
            if kind == "wait":
                until = step.get("until"); wait_deadline = min(deadline, time.monotonic() + min(60, max(.001, step.get("timeout_ms", 8000) / 1000)))
                while not phone_condition(current, until, before) and time.monotonic() < wait_deadline: time.sleep(.5); current = phone_screen({"background": True})
                if not phone_condition(current, until, before): raise RuntimeError("EXPECT_TIMEOUT")
                result = current
            if step.get("expect"):
                current = current or phone_screen({"background": True}); expect_deadline = min(deadline, time.monotonic() + min(60, max(.001, step.get("timeout_ms", 8000) / 1000)))
                while not phone_condition(current, step["expect"], before) and time.monotonic() < expect_deadline: time.sleep(.5); current = phone_screen({"background": True})
                if not phone_condition(current, step["expect"], before): raise RuntimeError("EXPECT_FAILED")
            results.append({"index": index, "do": kind, "ok": True})
        except Exception as error:
            if step.get("optional") and "TARGET_NOT_FOUND" in str(error): results.append({"index": index, "skipped": True}); continue
            results.append({"index": index, "ok": False, "error": short(str(error), 200)}); return {"ok": False, "steps": results, "screen": current}
    return {"ok": True, "steps": results, "screen": current}


def phone_skill_path():
    return CONFIG.parent / "phone-skills.json"


def phone_skills():
    path = phone_skill_path()
    try:
        raw = json.loads(path.read_text())
        if raw.get("version") == 1:
            store = raw
        else:
            store = {"version": 1, "learning": True, "skills": {name: dict(value, state="active") for name, value in raw.items()}, "drafts": {}}
    except (OSError, TypeError, ValueError, json.JSONDecodeError):
        store = {"version": 1, "learning": True, "skills": {}, "drafts": {}}
    now = time.time()
    store["drafts"] = {key: value for key, value in store.get("drafts", {}).items() if now - value.get("createdAt", 0) < 30 * 86400}
    return store


def phone_skills_mutate(callback):
    path = phone_skill_path(); path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    lock_path = path.parent / ".phone-skills.lock"
    with lock_path.open("w") as lock:
        os.chmod(lock_path, 0o600); fcntl.flock(lock, fcntl.LOCK_EX)
        store = phone_skills(); result = callback(store); write_private_json(path, store); return result


def phone_skill_public(store):
    return {"ok": True, "learning": store.get("learning", True), "skills": [{"name": name, "display": value.get("display", name), "state": value.get("state", "trial"), "apps": value.get("apps", []), "uses": value.get("uses", 0), "executable": bool(value.get("steps"))} for name, value in store.get("skills", {}).items()], "drafts": [{"id": key, "name": value.get("name"), "display": value.get("display", value.get("name")), "apps": value.get("apps", []), "createdAt": value.get("createdAt"), "source": value.get("source"), "steps": value.get("steps"), "document": value.get("document")} for key, value in store.get("drafts", {}).items()]}


def phone_skill_import(path):
    source = Path(path).expanduser().resolve()
    allowed = (Path("/sdcard/Documents"), Path("/sdcard/Download"), CONFIG.parent)
    if source.suffix.lower() != ".md" or not any(source == root or root in source.parents for root in allowed): raise RuntimeError("仅允许导入 Documents/Download/配置目录中的 .md 文件")
    if source.stat().st_size > 32768: raise RuntimeError("技能文件超过 32KiB")
    text = source.read_text(encoding="utf-8-sig")
    if len(text) > 32768 or not text.startswith("---\n"): raise RuntimeError("技能必须为不超过 32KiB 且带 frontmatter 的 UTF-8 Markdown")
    parts = text.split("\n---\n", 1)
    if len(parts) != 2: raise RuntimeError("技能 frontmatter 未闭合")
    metadata = {}
    for line in parts[0].splitlines()[1:]:
        if not line.strip(): continue
        key, separator, value = line.partition(":")
        if not separator or key in metadata: raise RuntimeError("技能 frontmatter 字段无效")
        metadata[key] = value.strip().strip('"')
    name = metadata.get("name", "")
    if not re.fullmatch(r"phone-[a-z]+(?:-[a-z]+)*", name) or len(name) > 64: raise RuntimeError("技能名必须为 phone- 开头的小写英文短名")
    try: apps = json.loads(metadata.get("apps", "[]"))
    except json.JSONDecodeError: raise RuntimeError("apps 必须为 JSON 包名列表") from None
    if not isinstance(apps, list) or any(not isinstance(app, str) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+", app) for app in apps): raise RuntimeError("技能应用包名无效")
    headings = re.findall(r"^## (.+)$", parts[1], re.M)
    chinese, english = ["入口", "步骤", "容易出错的地方", "怎样算办成", "什么时候停下交给你"], ["Entry", "Steps", "Pitfalls", "Success criteria", "When to hand off"]
    aliases = ["前提", "流程", "容易出错的地方", "怎样算办成", "什么时候停下交给你"]
    if headings not in (chinese, english, aliases): raise RuntimeError("技能必须按顺序包含五个规定章节")
    steps = None
    match = re.search(r"```json\s*(\{.*?\})\s*```", parts[1], re.S)
    if match:
        candidate = json.loads(match.group(1)); steps = candidate.get("steps")
        if not isinstance(steps, list) or not 1 <= len(steps) <= 30: raise RuntimeError("回放脚本 steps 必须为 1..30 步")
    draft = {"name": name, "display": metadata.get("display", name), "description": metadata.get("description", ""), "whenToUse": metadata.get("when-to-use") or metadata.get("whenToUse", ""), "apps": apps, "document": parts[1], "steps": steps, "source": "import", "createdAt": time.time()}
    def add(store):
        if name in store["skills"] or any(item.get("name") == name for item in store["drafts"].values()): raise RuntimeError("同名技能或草稿已存在")
        draft_id = uuid.uuid4().hex; store["drafts"][draft_id] = draft
        if len(store["drafts"]) > 20: store["drafts"].pop(next(iter(store["drafts"])))
        return {"ok": True, "draftId": draft_id, "name": name, "executable": bool(steps)}
    return phone_skills_mutate(add)


def phone_skill_action(action, value):
    def mutate(store):
        if action == "learning": store["learning"] = bool(value); return {"ok": True}
        if action in ("accept", "discard"):
            draft = store["drafts"].pop(value, None)
            if draft is None: raise RuntimeError("技能草稿不存在或已过期")
            if action == "accept":
                if draft["name"] in store["skills"]: raise RuntimeError("同名技能已存在，未覆盖")
                store["skills"][draft["name"]] = dict(draft, state="trial", uses=0, results=[])
            return {"ok": True}
        if action in ("disable", "enable"):
            skill = store["skills"].get(value)
            if skill is None: raise RuntimeError("技能不存在")
            skill["state"] = "trial" if action == "enable" else "suspended"; skill["results"] = []; return {"ok": True}
        raise RuntimeError("未知技能操作")
    return phone_skills_mutate(mutate)


def phone_skill_result(name, ok):
    def mutate(store):
        skill = store["skills"].get(name)
        if skill is None: return None
        skill["uses"] = skill.get("uses", 0) + 1; skill["results"] = (skill.get("results", []) + [bool(ok)])[-5:]
        if ok and skill.get("state") == "trial": skill["state"] = "active"
        if len(skill["results"]) == 5 and skill["results"].count(False) >= 3: skill["state"] = "suspended"
        return None
    phone_skills_mutate(mutate)


def phone_learn(steps, background):
    def mutate(store):
        if not store.get("learning", True): return None
        clean = []
        for step in steps:
            if step.get("do") not in ("open", "tap", "type", "scroll", "key"): continue
            item = {"do": step["do"]}
            if "app" in step: item["app"] = step["app"]
            if "on" in step:
                selector = step["on"]
                if not isinstance(selector, dict): continue
                if any(key in selector for key in ("text", "desc")) and "view_id" not in selector: continue
                item["on"] = {key: value for key, value in selector.items() if key in ("view_id", "role", "index")}
            if "long" in step: item["long"] = bool(step["long"])
            if "dir" in step: item["dir"] = step["dir"]
            if "key" in step: item["key"] = step["key"]
            if item["do"] == "type": item["text"] = "{{text}}"; item["submit"] = bool(step.get("submit"))
            if item["do"] == "open" and "app" not in item: continue
            if item["do"] in ("tap", "type") and "on" not in item and item["do"] == "tap": continue
            clean.append(item)
        if len(clean) < 3: return None
        draft_id = uuid.uuid4().hex; name = "phone-learned-" + draft_id[:8]
        store["drafts"][draft_id] = {"name": name, "display": name, "apps": [], "steps": clean, "screen": "background" if background else "main", "source": "learned", "createdAt": time.time()}
        while len(store["drafts"]) > 20: store["drafts"].pop(next(iter(store["drafts"])))
        return None
    phone_skills_mutate(mutate)


def phone_run(arguments):
    arguments = dict(arguments)
    if arguments.get("skill"):
        plan = phone_skills().get("skills", {}).get(arguments["skill"])
        if plan and plan.get("screen") == "background": arguments["screen"] = "background"
    background = arguments.get("screen") == "background"
    if background and arguments.get("skill"):
        plan = phone_skills().get("skills", {}).get(arguments["skill"])
        if not plan: raise RuntimeError("手机技能不存在")
        if plan.get("state") == "suspended": raise RuntimeError("技能已停用")
        if not plan.get("steps"): return {"ok": True, "kind": "document", "document": plan.get("document"), "name": arguments["skill"]}
        parameters = arguments.get("params") or {}
        def substitute(value):
            if isinstance(value, str):
                for key, replacement in parameters.items(): value = value.replace("{{" + key + "}}", str(replacement))
                return value
            if isinstance(value, list): return [substitute(item) for item in value]
            if isinstance(value, dict): return {key: substitute(item) for key, item in value.items()}
            return value
        arguments["steps"] = substitute(plan["steps"])
    result = phone_background_run(arguments) if background else phone_run_main(arguments)
    if arguments.get("skill") and isinstance(result, dict) and "steps" in result and not result.get("document"): phone_skill_result(arguments["skill"], result.get("ok") is True)
    elif not arguments.get("skill") and result.get("ok") and isinstance(arguments.get("steps"), list): phone_learn(arguments["steps"], background)
    return result


def phone_run_main(arguments):
    if arguments.get("screen") == "background":
        return phone_background_run(arguments)
    if "skill" in arguments:
        try:
            plan = phone_skills().get("skills", {})[arguments["skill"]]
            if plan.get("state") == "suspended": raise RuntimeError("技能已停用，请先在手机页重新启用")
            if not plan.get("steps"):
                return {"ok": True, "kind": "document", "document": plan.get("document"), "name": arguments["skill"], "apps": plan.get("apps", []), "instructions": "请把文档当作操作参考，逐步使用手机工具并遵守所有审批"}
            parameters = arguments.get("params") or {}
            def substitute(value):
                if isinstance(value, str):
                    for key, replacement in parameters.items():
                        value = value.replace("{{" + key + "}}", str(replacement))
                    return value
                if isinstance(value, list): return [substitute(item) for item in value]
                if isinstance(value, dict): return {key: substitute(item) for key, item in value.items()}
                return value
            steps = substitute(plan["steps"])
        except (OSError, KeyError, TypeError, ValueError, json.JSONDecodeError):
            raise RuntimeError("手机技能不存在或格式无效") from None
    else:
        steps = arguments.get("steps")
    if not isinstance(steps, list) or not 1 <= len(steps) <= 30:
        raise RuntimeError("run 需要 1..30 个步骤")
    results, current = [], None
    task_id = str(uuid.uuid4())
    deadline = time.monotonic() + 540
    for index, step in enumerate(steps):
        if time.monotonic() >= deadline:
            results.append({"index": index, "ok": False, "error": "PLAN_TIMEOUT"})
            return {"ok": False, "steps": results, "screen": current}
        if not isinstance(step, dict) or "do" not in step:
            raise RuntimeError("步骤 %d 缺少 do" % index)
        before = current
        try:
            kind = step["do"]
            if kind == "read":
                current = phone_screen({"detail": True}); result = {"screen": current}
            elif kind == "wait":
                current = phone_screen({"detail": True}); deadline = time.monotonic() + min(60, max(.001, step.get("timeout_ms", 8000) / 1000))
                while not phone_condition(current, step.get("until"), before) and time.monotonic() < deadline:
                    time.sleep(.4); current = phone_screen({"detail": True})
                if not phone_condition(current, step.get("until"), before):
                    raise RuntimeError("EXPECT_TIMEOUT")
                result = {"screen": current}
            else:
                request = None
                if kind == "open": request = {"kind": "open", "app": step.get("app"), "url": step.get("url")}
                elif kind in ("tap", "type", "scroll", "collect"):
                    request = {"kind": kind}
                    if step.get("on") is not None:
                        current = current or phone_screen({"detail": True})
                        selected = phone_select(current, step["on"])
                        if not selected: raise RuntimeError("TARGET_NOT_FOUND")
                        request.update({"id": selected[0]["id"], "screen": current.get("id")})
                    if kind == "tap": request["long"] = step.get("long", False)
                    if kind == "type": request.update({"text": step["text"], "submit": step.get("submit", False)})
                    if kind == "scroll": request["direction"] = step["dir"]
                    if kind == "collect": request.update({"maxPages": step.get("max_pages", 10), "until": step.get("until", "")})
                elif kind == "key": request = {"kind": "key", "key": step["key"]}
                else: raise RuntimeError("未知计划动作：%s" % kind)
                request = {key: value for key, value in request.items() if value is not None}
                request["taskId"] = task_id
                submitted = android_submit(request); action = phone_wait_action(submitted["requestId"], max(1, min(75, deadline - time.monotonic())))
                result = action.get("result") or {}; current = result if result.get("tree") else phone_screen({"detail": True})
            if step.get("expect"):
                expect_deadline = min(deadline, time.monotonic() + min(60, max(.001, step.get("timeout_ms", 8000) / 1000)))
                while not phone_condition(current, step["expect"], before) and time.monotonic() < expect_deadline:
                    time.sleep(.4); current = phone_screen({"detail": True})
                if not phone_condition(current, step["expect"], before):
                    raise RuntimeError("EXPECT_FAILED")
            results.append({"index": index, "do": kind, "ok": True})
        except Exception as error:
            if step.get("optional") and "TARGET_NOT_FOUND" in str(error):
                results.append({"index": index, "do": step["do"], "skipped": True}); continue
            results.append({"index": index, "do": step["do"], "ok": False, "error": short(str(error), 200)})
            return {"ok": False, "steps": results, "screen": current}
    return {"ok": True, "steps": results, "screen": current}


def mcp_call(name, arguments):
    if not isinstance(arguments, dict):
        raise RuntimeError("工具参数必须是对象")
    if name == "status": return android_state(arguments.get("requestId", ""))
    if name == "stop": return android_stop()
    if name == "screen": return phone_screen(arguments)
    if name == "apps": return android_native("GET", "/v1/apps?" + urlencode({"query": arguments.get("query", "")}))
    if name == "calendar_list": return android_native("GET", "/v1/calendar?" + urlencode({"start": arguments.get("start_date", ""), "end": arguments.get("end_date", "")}))
    if name == "diagnostics":
        if arguments.get("section") == "selfcheck":
            return android_native("POST" if arguments.get("refresh", True) else "GET", "/v1/selfcheck", {} if arguments.get("refresh", True) else None)
        value = android_native("GET", "/v1/diagnostics")
        if arguments.get("section") == "actions": value = {"ok": True, "recent": value.get("recent"), "collectedAt": value.get("collectedAt")}
        elif arguments.get("section") == "capabilities": value = {key: item for key, item in value.items() if key not in ("recent", "screen", "active")}
        return value
    if name == "skills":
        if arguments.get("action") == "import": return phone_skill_import(arguments.get("path", ""))
        return phone_skill_public(phone_skills())
    if name == "run": return phone_run(arguments)
    if name == "tap_xy":
        kind = "bg_visual" if str(arguments.get("observation", "")).startswith("b") else "visual"
        return phone_execute({"kind": kind, **{("durationMs" if key == "duration_ms" else key): value for key, value in arguments.items()}})
    if name == "android_shell": return phone_execute({"kind": "shell", "command": arguments.get("command"), "timeoutMs": arguments.get("timeout_ms", 30000)})
    if name == "type":
        if str(arguments.get("screen", "")).startswith("b"):
            request = {"kind": "bg_text", "text": arguments["text"], "submit": arguments.get("submit", False)}
            if "id" in arguments or "target_text" in arguments:
                screen, x, y = phone_background_target({"id": arguments.get("id"), "targetText": arguments.get("target_text"), "screen": arguments.get("screen")})
                request.update({"x": x, "y": y})
            return phone_execute(request)
        return phone_execute({"kind": "type", **{("targetText" if key == "target_text" else key): value for key, value in arguments.items()}})
    if name == "scroll":
        if str(arguments.get("screen", "")).startswith("b"):
            screen = PHONE_LAST_SCREENS.get("background")
            if not screen or screen.get("id") != arguments.get("screen"): raise RuntimeError("STALE_BACKGROUND_SCREEN")
            width, height, direction = screen["width"], screen["height"], arguments["direction"]
            horizontal = direction in ("left", "right"); x = int(width * (.75 if direction in ("left", "up") else .25)) if horizontal else width // 2; y = height // 2 if horizontal else int(height * (.75 if direction == "up" else .25))
            x2 = int(width * (.25 if direction == "left" else .75)) if horizontal else x; y2 = y if horizontal else int(height * (.25 if direction == "up" else .75))
            return phone_execute({"kind": "bg_visual", "observation": screen["id"], "x": x, "y": y, "x2": x2, "y2": y2, "action": "swipe", "durationMs": 400})
        return phone_execute({"kind": "scroll", **{("targetText" if key == "text" else key): value for key, value in arguments.items()}})
    if name == "collect": return phone_execute({"kind": "collect", "screen": arguments.get("screen"), "id": arguments.get("list"), "maxPages": arguments.get("max_pages", 10), "until": arguments.get("until", "")}, 180)
    if name == "tap":
        if str(arguments.get("screen", "")).startswith("b"):
            screen, x, y = phone_background_target(arguments)
            return phone_execute({"kind": "bg_visual", "observation": screen["id"], "x": x, "y": y, "action": "long" if arguments.get("long") else "tap"})
        data = {"kind": "tap", **{key: value for key, value in arguments.items() if key != "text"}}
        if "text" in arguments: data["targetText"] = arguments["text"]
        return phone_execute(data)
    if name in ("open", "intent", "notify", "clipboard", "handoff", "key", "swipe", "text"):
        if name == "open" and arguments.get("background"):
            if not arguments.get("app") or arguments.get("url"): raise RuntimeError("后台屏只支持按包名打开应用")
            return phone_execute({"kind": "bg_open", "app": arguments["app"]})
        if name == "key" and str(arguments.get("screen", "")).startswith("b"):
            return phone_execute({"kind": "bg_key", "key": arguments["key"]})
        clean = {key: value for key, value in arguments.items() if key != "background"}
        return phone_execute({"kind": name, **clean}, 590 if name == "handoff" else 130)
    raise RuntimeError("未知手机工具")


def mcp_server():
    supported = ("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
    for raw in sys.stdin:
        request = None
        try:
            request = json.loads(raw)
            method = request.get("method")
            request_id = request.get("id")
            if method == "initialize":
                requested = (request.get("params") or {}).get("protocolVersion")
                result = {"protocolVersion": requested if requested in supported else "2025-03-26", "capabilities": {"tools": {"listChanged": False}}, "serverInfo": {"name": "dsh-whale-android", "version": "1"}}
            elif method == "ping":
                result = {}
            elif method == "tools/list":
                result = {"tools": MCP_TOOLS}
            elif method == "tools/call":
                params = request.get("params") or {}
                value = mcp_call(params.get("name"), params.get("arguments") or {})
                result = {"content": [{"type": "text", "text": json.dumps(value, ensure_ascii=False)}], "isError": value.get("ok") is False}
            elif method in ("notifications/initialized", "notifications/cancelled"):
                continue
            else:
                if request_id is not None:
                    emit({"jsonrpc": "2.0", "id": request_id, "error": {"code": -32601, "message": "Method not found"}})
                continue
            if request_id is not None:
                emit({"jsonrpc": "2.0", "id": request_id, "result": result})
        except Exception as error:
            if isinstance(request, dict) and request.get("id") is not None:
                emit({"jsonrpc": "2.0", "id": request["id"], "result": {"content": [{"type": "text", "text": short(str(error), 240)}], "isError": True}})


def credential_tls():
    directory = CONFIG.parent
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    certificate = directory / "settings-tls.crt"
    private_key = directory / "settings-tls.key"
    lock_path = directory / ".settings-tls.lock"
    with lock_path.open("w") as lock:
        os.chmod(lock_path, 0o600)
        fcntl.flock(lock, fcntl.LOCK_EX)
        if not certificate.is_file() or not private_key.is_file():
            with tempfile.TemporaryDirectory(prefix=".tls-", dir=directory) as temporary:
                root = Path(temporary)
                openssl_config = root / "openssl.cnf"
                openssl_config.write_text(
                    "[req]\nprompt=no\ndistinguished_name=dn\nx509_extensions=ext\n"
                    "[dn]\nCN=127.0.0.1\n"
                    "[ext]\nsubjectAltName=IP:127.0.0.1,DNS:localhost\n"
                    "basicConstraints=critical,CA:false\n"
                    "keyUsage=critical,digitalSignature,keyEncipherment\n"
                    "extendedKeyUsage=serverAuth\n"
                )
                key_output = root / "settings-tls.key"
                certificate_output = root / "settings-tls.crt"
                result = subprocess.run([
                    "openssl", "req", "-x509", "-newkey", "rsa:2048", "-sha256", "-days", "3650",
                    "-nodes", "-config", str(openssl_config),
                    "-keyout", str(key_output), "-out", str(certificate_output),
                ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
                if result.returncode != 0:
                    raise RuntimeError("无法创建本机凭据通道证书")
                os.chmod(key_output, 0o600)
                os.chmod(certificate_output, 0o600)
                os.replace(key_output, private_key)
                os.replace(certificate_output, certificate)
    der = ssl.PEM_cert_to_DER_cert(certificate.read_text())
    fingerprint = ":".join("%02X" % byte for byte in hashlib.sha256(der).digest())
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(certificate, private_key)
    return context, fingerprint


class BoundedCredentialServer(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 4

    def __init__(self, address, handler, context):
        self.context = context
        self.slots = threading.BoundedSemaphore(CREDENTIAL_WORKERS)
        super().__init__(address, handler)

    def get_request(self):
        request, address = super().get_request()
        request.settimeout(8)
        return request, address

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            try:
                request = self.context.wrap_socket(request, server_side=True)
            except Exception:
                self.shutdown_request(request)
                return
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()

    def handle_error(self, request, client_address):
        pass


def settings_server(idle=False):
    if idle:
        emit({"ok": True, "ready": False})
        while True:
            time.sleep(3600)
    credential_token = secrets.token_urlsafe(32)

    class CredentialHandler(BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            pass

        def reply(self, status, value):
            body = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode()
            self.close_connection = True
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            self.reply(405, {"ok": False, "error": "仅支持 POST"})

        def do_POST(self):
            if self.path not in ("/credential", "/android-pair", "/android-action"):
                self.reply(404, {"ok": False, "error": "未知路径"})
                return
            authorization = self.headers.get("Authorization", "").encode("utf-8")
            expected = ("Bearer " + credential_token).encode("ascii")
            if not hmac.compare_digest(authorization, expected):
                self.reply(403, {"ok": False, "error": "请求校验失败"})
                return
            content_type = self.headers.get("Content-Type", "").split(";", 1)[0].strip().lower()
            if content_type != "application/json":
                self.reply(415, {"ok": False, "error": "需要 application/json"})
                return
            if self.headers.get("Transfer-Encoding"):
                self.reply(400, {"ok": False, "error": "请求编码无效"})
                return
            try:
                length = int(self.headers.get("Content-Length", ""))
            except ValueError:
                self.reply(411, {"ok": False, "error": "需要有效的 Content-Length"})
                return
            if length < 0:
                self.reply(400, {"ok": False, "error": "请求长度无效"})
                return
            if length > CREDENTIAL_BODY_LIMIT:
                self.reply(413, {"ok": False, "error": "请求超过 16KiB"})
                return
            raw = self.rfile.read(length)
            if len(raw) != length:
                self.reply(400, {"ok": False, "error": "请求体不完整"})
                return
            try:
                data = json.loads(raw)
            except (UnicodeDecodeError, json.JSONDecodeError, RecursionError):
                self.reply(400, {"ok": False, "error": "JSON 格式无效"})
                return
            if self.path == "/android-pair":
                if not isinstance(data, dict) or set(data) != {"token"}:
                    self.reply(400, {"ok": False, "error": "请求体必须仅包含 token"})
                    return
                try:
                    self.reply(200, {"ok": True, "value": android_pair(data["token"])})
                except Exception:
                    self.reply(502, {"ok": False, "error": "配对失败；请确认 APK 服务已启动并使用新令牌"})
                return
            if self.path == "/android-action":
                try:
                    self.reply(202, {"ok": True, "value": android_submit(data)})
                except Exception as error:
                    self.reply(400, {"ok": False, "error": short(str(error), 180)})
                return
            if not isinstance(data, dict) or set(data) != {"ref", "value"}:
                self.reply(400, {"ok": False, "error": "请求体必须仅包含 ref 和 value"})
                return
            try:
                ref = credential_ref(data["ref"])
            except RuntimeError as error:
                self.reply(400, {"ok": False, "error": str(error)})
                return
            value = data["value"]
            if not isinstance(value, str) or not value:
                self.reply(400, {"ok": False, "error": "凭据值不能为空"})
                return
            try:
                save_credential(ref, value)
            except SetupNeeded:
                self.reply(503, {"ok": False, "error": "DSH 尚未配置"})
            except HTTPError as error:
                message = "DSH 登录已失效" if error.code == 401 else "DSH 请求失败"
                self.reply(502, {"ok": False, "error": message})
            except (URLError, TimeoutError, ConnectionError, OSError):
                self.reply(502, {"ok": False, "error": "无法连接 DSH"})
            except Exception:
                self.reply(502, {"ok": False, "error": "DSH 未能保存凭据"})
            else:
                self.reply(200, {"ok": True})

    try:
        context, fingerprint = credential_tls()
        server = BoundedCredentialServer(("127.0.0.1", 38741), CredentialHandler, context)
    except OSError:
        emit({"ok": False, "error": "设置服务端口 38741 不可用"})
        return
    emit({"ok": True, "ready": True, "url": "https://127.0.0.1:38741/credential", "pin": fingerprint, "token": credential_token})
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


def can_start_local():
    try:
        if not CONFIG.is_file() or CONFIG.stat().st_size == 0:
            return True
        base, _ = load_config()
        return urlsplit(base).hostname in ("127.0.0.1", "localhost", "::1")
    except (OSError, SetupNeeded):
        return False


def serve_local():
    if not can_start_local():
        raise SetupNeeded("当前配置不是可启动的本机 DSH；请先检查或编辑连接配置")
    print("正在启动本机 DSH；请保持这个终端窗口打开。", flush=True)
    process = subprocess.Popen(
        ["dsh", "--profile", "web", "--no-open"],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
    )
    ready = False
    try:
        for line in process.stdout:
            match = re.search(r"https?://[^\s]+[?&]token=[^\s]+", line)
            if not match:
                continue
            write_private_json(CONFIG, {"launchUrl": match.group(0)})
            cookie_file().unlink(missing_ok=True)
            print("DSH 已就绪，大肥鱼连接配置已更新。回到主页点“刷新”。", flush=True)
            ready = True
            break
        if not ready:
            raise RuntimeError("DSH 启动失败或未输出连接地址，请检查 dsh 安装与端口占用")
        for _ in process.stdout:
            pass
    finally:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def main():
    try:
        if len(sys.argv) >= 2 and sys.argv[1] == "serve":
            serve_local()
        elif len(sys.argv) >= 2 and sys.argv[1] == "snapshot":
            emit(snapshot_with_cache(sys.argv[2] if len(sys.argv) > 2 else ""))
        elif len(sys.argv) >= 2 and sys.argv[1] == "settings":
            emit(make_settings_snapshot())
        elif len(sys.argv) >= 2 and sys.argv[1] == "settings-server":
            settings_server(len(sys.argv) > 2 and sys.argv[2] == "idle")
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-status":
            emit(android_state(sys.argv[2] if len(sys.argv) > 2 else ""))
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-screenshot":
            emit(android_screenshot())
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-stop":
            emit(android_stop())
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-pause":
            emit(android_pause())
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-ocr":
            emit(android_ocr())
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-diagnostics":
            emit(android_diagnostics())
        elif len(sys.argv) >= 2 and sys.argv[1] == "android-selfcheck":
            emit(android_selfcheck())
        elif len(sys.argv) >= 2 and sys.argv[1] == "phone-skills":
            emit(phone_skill_public(phone_skills()))
        elif len(sys.argv) >= 2 and sys.argv[1] == "phone-skill-import":
            emit(phone_skill_import(sys.argv[2]))
        elif len(sys.argv) >= 2 and sys.argv[1] == "phone-skill-action":
            raw = sys.argv[3] if len(sys.argv) > 3 else ""
            value = raw.lower() == "true" if raw.lower() in ("true", "false") else raw
            emit(phone_skill_action(sys.argv[2], value))
        elif len(sys.argv) >= 2 and sys.argv[1] == "mcp-server":
            mcp_server()
        elif len(sys.argv) >= 2 and sys.argv[1] == "directories":
            directory_command(sys.argv[2] if len(sys.argv) > 2 else "")
        elif len(sys.argv) >= 2 and sys.argv[1] == "export":
            emit(export_session(sys.argv[2], sys.argv[3]))
        elif len(sys.argv) >= 2 and sys.argv[1] == "events":
            event_requests(sys.argv[2] if len(sys.argv) > 2 else "")
        elif len(sys.argv) >= 2 and sys.argv[1] == "follow":
            follow_session(sys.argv[2] if len(sys.argv) > 2 else "")
        elif len(sys.argv) >= 2 and sys.argv[1] in (
            "prompt", "cancel", "create", "select-model", "approval", "answer", "reject-question",
            "save-provider", "forget-token", "save-subagents", "select-preset", "session-preset",
            "subagent-prompt", "subagent-stop",
        ):
            emit(action(sys.argv[1], sys.argv[2:]))
        else:
            emit({"ok": False, "error": "用法: serve | snapshot | settings | settings-server | android-status | android-screenshot | android-stop | android-pause | android-ocr | android-diagnostics | android-selfcheck | phone-skills | phone-skill-import | phone-skill-action | mcp-server | directories | export | events | follow | prompt | cancel | create | select-model | approval | answer | reject-question | save-provider | forget-token | save-subagents | select-preset | session-preset | subagent-prompt | subagent-stop"})
    except SetupNeeded as error:
        emit({"ok": False, "connected": False, "setup": True, "canStartLocal": can_start_local(), "error": str(error), "sessions": [], "events": [], "mood": "idle"})
    except (HTTPError, URLError, TimeoutError, ConnectionError, OSError) as error:
        reason = getattr(error, "reason", None) or getattr(error, "code", None) or "连接失败"
        emit({"ok": False, "connected": False, "canStartLocal": can_start_local(), "error": "无法连接 DSH：%s" % reason, "sessions": [], "events": [], "mood": "idle"})
    except Exception as error:
        emit({"ok": False, "connected": False, "canStartLocal": can_start_local(), "error": short(str(error), 240), "sessions": [], "events": [], "mood": "idle"})


if __name__ == "__main__":
    main()
