#!/usr/bin/env python3
import json
import os
import sys
import time
import uuid
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlencode, urlsplit, urlunsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

CONFIG = Path(os.environ.get("DSH_WHALE_CONFIG", "~/.config/dsh-whale/config.json")).expanduser()


class SetupNeeded(Exception):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = build_opener(NoRedirect())


def emit(value):
    print(json.dumps(value, ensure_ascii=False, separators=(",", ":")))


def load_config():
    if not CONFIG.is_file():
        raise SetupNeeded("未配置 DSH 主机")
    try:
        raw = json.loads(CONFIG.read_text())
        launch = raw["launchUrl"]
        parsed = urlsplit(launch)
        if parsed.scheme not in ("http", "https") or not parsed.netloc:
            raise ValueError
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
        raise RuntimeError("DSH 启动令牌无效或已过期")
    raw = headers.get("Set-Cookie", "")
    cookie = raw.split(";", 1)[0]
    if not cookie.startswith("dsh-auth-"):
        raise RuntimeError("DSH 登录没有返回会话 Cookie")
    CONFIG.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    cache = cookie_file()
    cache.write_text(json.dumps({"base": base, "cookie": cookie}))
    os.chmod(cache, 0o600)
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


def message_text(message):
    return "".join(
        part.get("text", "")
        for part in message.get("content", [])
        if isinstance(part, dict) and part.get("type") == "text"
    ).strip()


def short(text, limit=180):
    text = " ".join((text or "").split())
    return text if len(text) <= limit else text[:limit - 1] + "…"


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
        args = data.get("arguments", "")
        try:
            decoded = json.loads(args)
            detail = decoded.get("command") or decoded.get("path") or decoded.get("description") or args
        except (json.JSONDecodeError, AttributeError):
            detail = args
        return base | {"label": data.get("name", "工具"), "detail": short(detail)}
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
    if ends and now_ms - ends[-1].get("time", 0) < 5000:
        if ends[-1].get("reason") == "completed":
            return "attention", 0
        if ends[-1].get("reason") == "error":
            return "error", 0
    last_time = selected.get("updatedAt", 0)
    return ("sleeping" if now_ms - last_time > 60000 else "idle"), 0


def session_view(session):
    values = (session.get("projections") or {}).get("values") or {}
    model = ((values.get("modelSelection") or {}).get("next") or
             (values.get("modelSelection") or {}).get("lastUsed") or {})
    return {
        "id": session.get("sessionId", ""),
        "title": values.get("title") or ("新会话" if session.get("blank") else "未命名会话"),
        "running": bool(session.get("running")),
        "updatedAt": session.get("updatedAt", 0),
        "cwd": session.get("cwd") or "",
        "model": model.get("model") or "默认模型",
    }


def make_snapshot(selected_id, force_login=False):
    base, token, cookie = connect(force_login)
    try:
        value = rpc(base, cookie, "session/list", {"_request": {}})
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return make_snapshot(selected_id, True)
        raise
    items = value.get("items", [])
    roots = [s for s in items if s.get("origin") != "subagent"]
    selected = next((s for s in roots if s.get("sessionId") == selected_id), None)
    if selected is None:
        selected = next((s for s in roots if s.get("running")), roots[0] if roots else None)
    result = {
        "ok": True,
        "connected": True,
        "host": base,
        "sessions": [session_view(s) for s in roots[:30]],
        "running": sum(bool(s.get("running")) for s in roots),
        "selected": None,
        "events": [],
        "todos": [],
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
        "selected": session_view(selected),
        "events": events[-12:],
        "todos": [{"content": t.get("content", ""), "status": t.get("status", "pending")} for t in (values.get("todos") or [])[:6]],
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
            value = rpc(base, cookie, "session/create", {"request": {}})
        else:
            raise RuntimeError("未知操作")
        return {"ok": True, "value": value}
    except HTTPError as error:
        if error.code == 401 and not force_login:
            return action(action_name, args, True)
        raise


def main():
    try:
        if len(sys.argv) >= 2 and sys.argv[1] == "snapshot":
            emit(make_snapshot(sys.argv[2] if len(sys.argv) > 2 else ""))
        elif len(sys.argv) >= 2 and sys.argv[1] in ("prompt", "cancel", "create"):
            emit(action(sys.argv[1], sys.argv[2:]))
        else:
            emit({"ok": False, "error": "用法: snapshot | prompt | cancel | create"})
    except SetupNeeded as error:
        emit({"ok": False, "connected": False, "setup": True, "error": str(error), "sessions": [], "events": [], "mood": "idle"})
    except (HTTPError, URLError, TimeoutError, ConnectionError, OSError) as error:
        reason = getattr(error, "reason", None) or getattr(error, "code", None) or "连接失败"
        emit({"ok": False, "connected": False, "error": "无法连接 DSH：%s" % reason, "sessions": [], "events": [], "mood": "idle"})
    except Exception as error:
        emit({"ok": False, "connected": False, "error": short(str(error), 240), "sessions": [], "events": [], "mood": "idle"})


if __name__ == "__main__":
    main()
