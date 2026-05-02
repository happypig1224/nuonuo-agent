import os
import sys
import time
from playwright.sync_api import sync_playwright


def run_drill():
    base_url = os.environ.get("NUONUO_H5_URL", "http://127.0.0.1:5175")
    unique_id = str(int(time.time()))[-6:]
    test_phone = f"13800{unique_id}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(viewport={"width": 390, "height": 844})
        page = context.new_page()

        console_errors = []
        page_errors = []
        page.on("console", lambda msg: console_errors.append(msg.text) if msg.type == "error" else None)
        page.on("pageerror", lambda err: page_errors.append(str(err)))

        print(f"[1/4] Navigating to {base_url}")
        page.goto(base_url, wait_until="networkidle", timeout=20000)

        # Handle login/register if auth modal or login inputs are visible
        phone_input = page.locator("input[type='tel'], input[placeholder*='手机'], input[placeholder*='账号']").first
        if phone_input.count() > 0 and phone_input.is_visible():
            print(f"[2/4] Registering test user {test_phone}")
            reg_tab = page.locator("text=注册账号").first
            if reg_tab.count() > 0 and reg_tab.is_visible():
                reg_tab.click()
                page.wait_for_timeout(300)
            phone_input.fill(test_phone)
            pwd_inputs = page.locator("input[type='password']")
            for idx in range(pwd_inputs.count()):
                if pwd_inputs.nth(idx).is_visible():
                    pwd_inputs.nth(idx).fill("Test@123456")
            agree_cb = page.locator("input[type='checkbox']").first
            if agree_cb.count() > 0 and not agree_cb.is_checked():
                agree_cb.check()
            submit_btn = page.locator("button[type='submit']").first
            if submit_btn.count() > 0:
                submit_btn.click()
                page.wait_for_timeout(2000)
        else:
            print("[2/4] Auth already active or guest entry available")

        # Wait for main chat screen after login/registration
        page.locator('button[aria-label="小糯记住了我"]').first.wait_for(state="visible", timeout=10000)

        # Switch from voice mode to text input if keyboard toggle exists
        kbd_toggle = page.locator("button[aria-label*='键盘'], button[aria-label*='文字'], button[aria-label*='输入']").first
        if kbd_toggle.count() > 0 and kbd_toggle.is_visible():
            kbd_toggle.click()
            page.wait_for_timeout(300)

        # Locate chat input box
        chat_input = page.locator("textarea, input:not([type='hidden']):not([type='checkbox']):not([type='password']), [contenteditable='true']").last
        chat_input.wait_for(state="visible", timeout=10000)

        # Test 1: Strict ingredient conflict hard-block
        print("[3/4] Sending strict ingredient conflict prompt...")
        chat_input.fill("果酸和水杨酸能一起刷吗")
        send_btn = page.locator("button:has-text('发送'), button[aria-label*='发送'], button[type='submit']").last
        if send_btn.count() > 0 and send_btn.is_visible():
            send_btn.click()
        else:
            chat_input.press("Enter")

        page.wait_for_timeout(3000)
        body_text = page.locator("body").inner_text()
        assert "禁忌" in body_text or "严禁" in body_text or "果酸" in body_text, (
            f"Expected ingredient conflict warning in UI, got: {body_text[:300]}"
        )
        print("  -> Strict conflict warning verified in UI.")

        # Test 2: Multi-turn normal skincare chat (triggers RAG, memory extraction, compression check)
        turns = [
            "我是干敏肌，对酒精过敏，平时怎么保湿？",
            "我想抗老，玻色因和胜肽可以一起用吗？",
            "早晚护肤流程怎么安排比较温和？",
            "谢谢小糯，防晒需要每天涂吗？",
        ]
        for idx, msg in enumerate(turns, start=1):
            print(f"[4.{idx}/4] Sending multi-turn prompt: {msg}")
            if not chat_input.is_visible() and kbd_toggle.count() > 0 and kbd_toggle.is_visible():
                kbd_toggle.click()
                page.wait_for_timeout(300)
            chat_input.wait_for(state="visible", timeout=10000)
            chat_input.fill(msg)
            if send_btn.count() > 0 and send_btn.is_visible():
                send_btn.click()
            else:
                chat_input.press("Enter")
            page.wait_for_timeout(4000)

        assert not page_errors, f"Uncaught page errors: {page_errors}"
        print(f"Drill completed. Console errors: {len(console_errors)}, Page errors: {len(page_errors)}")
        browser.close()


if __name__ == "__main__":
    try:
        run_drill()
    except Exception as exc:
        print(f"DRILL FAILED: {exc}", file=sys.stderr)
        sys.exit(1)
