"""Local acceptance test for architecture section 4.4, using synthetic accounts."""
import json
import secrets
import time
import uuid
from urllib.request import Request, urlopen

from live_chat_memory import chat, request


def account():
    password = secrets.token_urlsafe(16)
    with request("/user/register", {"account": uuid.uuid4().hex[:12] + "@example.com",
                                    "password": password, "confirmPassword": password}) as response:
        return json.load(response)["data"]


def rows(user):
    payload = {"collectionName": "user_episodic_memory",
               "filter": "user_id == " + json.dumps(user),
               "outputFields": ["source_message_id", "session_id", "event_summary"]}
    query = Request("http://127.0.0.1:19530/v2/vectordb/entities/query",
                    data=json.dumps(payload).encode(), headers={"Content-Type": "application/json"})
    with urlopen(query, timeout=10) as response:
        result = json.load(response)
    if result["code"] == 1807 and "collection not found" in result.get("message", ""):
        return []
    assert result["code"] == 0, result
    return result["data"]


if __name__ == "__main__":
    a, b = account(), account()
    session = uuid.uuid4().hex
    marker = secrets.token_hex(4)
    chat(a["token"], session, f"昨天我在海边晒伤了，脸发红，用了代号为{marker}的面霜后缓解了。")
    for _ in range(40):
        events = rows(a["userId"])
        if events:
            break
        time.sleep(0.5)
    assert len(events) == 1 and events[0]["session_id"] == session and events[0]["source_message_id"]
    question = "我上次海边回来脸发红，用的面霜代号是什么？"
    assert marker in chat(a["token"], uuid.uuid4().hex, question)
    assert marker not in chat(b["token"], session, question)
    assert not rows(b["userId"])
    print("PASS: durable event, cross-session recall, private account isolation")
