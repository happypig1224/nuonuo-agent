"""Exercise the local H5 proxy, real model and memory with a fresh synthetic account."""
import json
import secrets
import uuid
from urllib.request import Request, urlopen


BASE = "http://127.0.0.1:5175/api/v1"


def request(path, payload=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(payload).encode() if payload is not None else None
    return urlopen(Request(BASE + path, data=data, headers=headers), timeout=70)


def chat(token, session, prompt):
    parts = []
    events = []
    with request("/chat/stream", {"sessionId": session, "prompt": prompt}, token) as stream:
        assert stream.headers.get_content_type() == "text/event-stream"
        event = ""
        for raw in stream:
            line = raw.decode().strip()
            if line.startswith("event:"):
                event = line[6:].strip()
                events.append(event)
            elif line.startswith("data:") and event == "delta":
                parts.append(json.loads(line[5:])["content"])
    assert "error" not in events and "done" in events and parts, events
    reply = "".join(parts)
    assert "尚未配置 API Key" not in reply
    print(reply, flush=True)
    return reply


def main():
    password = secrets.token_urlsafe(16)
    account = f"local-{uuid.uuid4().hex[:10]}@example.com"
    with request("/user/register", {"account": account, "password": password,
                                    "confirmPassword": password}) as response:
        token = json.load(response)["data"]["token"]
    session = uuid.uuid4().hex
    marker = secrets.token_hex(4)
    reply = chat(token, session, f"我是干皮，目标是保湿。今天的记录编号是 {marker}。"
                                "给我一句洗澡后的护理建议，并附本次参考资料的完整网址。")
    assert "dermatologists-tips-relieve-dry-skin" in reply
    with request("/memories", token=token) as response:
        memories = json.load(response)["data"]
    assert {"干皮", "保湿"} <= {entry["profileValue"] for entry in memories}
    assert marker in chat(token, session, "我刚才说的记录编号是什么？只回答编号。")
    recalled = chat(token, uuid.uuid4().hex, "请按我的护肤档案说出肤质和目标。")
    assert ("干" in recalled) and ("保湿" in recalled)
    print("PASS: source retrieval, model SSE, same-session recall, cross-session profile")


if __name__ == "__main__":
    main()
