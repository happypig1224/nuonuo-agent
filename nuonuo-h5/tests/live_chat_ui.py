"""Run against local H5, Java, Redis, MySQL, Milvus and the configured live model."""
import json
import secrets
from pathlib import Path
from tempfile import mkdtemp

from playwright.sync_api import expect, sync_playwright

URL = "http://127.0.0.1:5175"


def send(page, prompt, output):
    canvas = page.locator(".avatar-model")
    expect(canvas).to_be_visible(timeout=20000)
    canvas.evaluate("""el => {
        window.poseHistory = [];
        new MutationObserver(() => poseHistory.push(el.dataset.pose))
            .observe(el, {attributes:true, attributeFilter:['data-pose']});
    }""")
    page.get_by_role("button", name="输入消息").click()
    field = page.locator(".dock-input")
    field.fill(prompt)
    with page.expect_response(lambda r: r.url.endswith("/api/v1/chat/stream"), timeout=70000) as stream:
        field.press("Enter")
    response = stream.value
    assert response.ok and "text/event-stream" in response.headers["content-type"]
    session = response.request.post_data_json["sessionId"]
    page.wait_for_function("poseHistory.includes('listening') && poseHistory.at(-1) === 'idle'", timeout=70000)
    body = response.text()
    # Chromium's network inspector may decode an unlabelled text response as
    # Windows-1252. SSE itself always uses UTF-8, as does the page's decoder.
    if not any("\u4e00" <= char <= "\u9fff" for char in body):
        octets = {bytes([i]).decode("cp1252", errors="surrogateescape"): i for i in range(256)}
        octets.update({chr(i): i for i in range(256)})
        body = bytes(octets[ch] for ch in body).decode("utf-8")
    body = body.replace("\r\n", "\n")
    chunks = []
    events = []
    for block in body.split("\n\n"):
        lines = block.splitlines()
        event = next((s[6:].strip() for s in lines if s.startswith("event:")), "")
        events.append(event)
        if event == "delta":
            chunks.append(json.loads(next(s[5:] for s in lines if s.startswith("data:")))["content"])
    reply = "".join(chunks)
    assert reply and "done" in events and "error" not in events and "尚未配置 API Key" not in reply
    expect(page.locator(".msg-bubble.is-assistant.selectable-text").last).to_have_text(reply)
    poses = page.evaluate("poseHistory")
    assert poses in (["listening", "returning", "idle"], ["listening", "idle"]), poses
    print("Avatar:", " -> ".join(poses), flush=True)
    page.screenshot(path=output)
    return session, reply


def main():
    folder = Path(mkdtemp(prefix="nuonuo-live-ui-"))
    print(folder, flush=True)
    marker = secrets.token_hex(5)
    account = f"ui-{marker}@example.com"
    password = secrets.token_urlsafe(16)
    with sync_playwright() as p:
        browser = p.chromium.launch(args=["--enable-unsafe-swiftshader", "--use-angle=swiftshader"])
        context = browser.new_context(viewport={"width": 390, "height": 844})
        page = context.new_page()
        page.goto(URL)
        page.get_by_role("button", name="注册账号").click()
        page.get_by_placeholder("请输入手机号或邮箱").fill(account)
        page.get_by_placeholder("请设置密码（不少于 6 位）").fill(password)
        page.get_by_placeholder("请再次输入密码确认").fill(password)
        page.get_by_role("checkbox").check()
        page.get_by_role("button", name="立即注册").click()
        page.get_by_role("button", name="小糯记住了我").first.click()
        page.get_by_role("button", name="退出").click()
        page.get_by_placeholder("请输入手机号或邮箱").fill(account)
        page.get_by_placeholder("请输入密码", exact=True).fill(password)
        page.get_by_role("checkbox").check()
        page.get_by_role("button", name="登录", exact=True).click()
        first, _ = send(page, f"昨天我在海边晒伤了，脸发红，用了代号为{marker}的面霜后缓解了。",
                        folder / "first.png")
        context.close()
        fresh = browser.new_page(viewport={"width": 390, "height": 844})
        fresh.goto(URL)
        fresh.get_by_placeholder("请输入手机号或邮箱").fill(account)
        fresh.get_by_placeholder("请输入密码", exact=True).fill(password)
        fresh.get_by_role("checkbox").check()
        fresh.get_by_role("button", name="登录", exact=True).click()
        expect(fresh.locator(".msg-bubble.is-user")).to_have_count(0)
        second, reply = send(fresh, "我上次海边回来脸发红，用的面霜代号是什么？", folder / "recall.png")
        assert second != first and marker in reply
        print("PASS: login, two real SSE replies, avatar playback, distinct-session recall")
        browser.close()


if __name__ == "__main__":
    main()
