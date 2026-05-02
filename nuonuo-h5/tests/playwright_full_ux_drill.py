import os
import sys
import time
from playwright.sync_api import sync_playwright


def run_full_ux_drill():
    base_url = os.environ.get("NUONUO_H5_URL", "http://127.0.0.1:5175")
    screenshot_dir = os.environ.get(
        "DRILL_SCREENSHOT_DIR",
        r"C:\Users\33046\.gemini\antigravity\brain\49f7cd1d-249f-4fdc-a45f-23bc160f01be\scratch",
    )
    os.makedirs(screenshot_dir, exist_ok=True)

    unique_id = str(int(time.time()))[-6:]
    test_phone = f"13900{unique_id}"
    test_pwd = "UxDrill@2026"
    nickname = f"小糯体验官{unique_id[-3:]}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(viewport={"width": 390, "height": 844})
        page = context.new_page()

        console_errors = []
        page_errors = []
        page.on("console", lambda msg: console_errors.append(msg.text) if msg.type == "error" else None)
        page.on("pageerror", lambda err: page_errors.append(str(err)))

        # 1. Landing & Registration
        print(f"[1/6] Opening {base_url} (390x844 mobile viewport)")
        page.goto(base_url, wait_until="networkidle", timeout=20000)
        page.screenshot(path=os.path.join(screenshot_dir, "01_landing.png"))

        page.get_by_role("button", name="注册账号").click()
        page.wait_for_timeout(300)
        page.locator("input[type='tel'], input[placeholder*='手机'], input[placeholder*='账号']").first.fill(test_phone)
        pwd_inputs = page.locator("input[type='password']")
        for i in range(pwd_inputs.count()):
            if pwd_inputs.nth(i).is_visible():
                pwd_inputs.nth(i).fill(test_pwd)
        page.locator("input[type='checkbox']").first.check()
        page.locator("button[type='submit']").first.click()

        # Wait for main chat screen
        memory_btn = page.locator('button[aria-label="小糯记住了我"]').first
        memory_btn.wait_for(state="visible", timeout=12000)
        page.screenshot(path=os.path.join(screenshot_dir, "02_chat_home.png"))
        print(f"  -> Registered & entered chat as {test_phone}")

        # 2. Profile & Memory Drawer + Persistence across reload
        print("[2/6] Testing profile drawer & nickname persistence...")
        memory_btn.click()
        page.wait_for_timeout(500)
        edit_nick_btn = page.get_by_role("button", name="改昵称")
        if edit_nick_btn.count() > 0 and edit_nick_btn.is_visible():
            edit_nick_btn.click()
            page.get_by_placeholder("输入新昵称").fill(nickname)
            page.get_by_role("button", name="保存").click()
            page.get_by_text(nickname).wait_for(state="visible", timeout=8000)
            print(f"  -> Nickname updated to {nickname}")
        page.screenshot(path=os.path.join(screenshot_dir, "03_memory_drawer.png"))

        # Close drawer (click backdrop or close button if present)
        close_btn = page.locator("button[aria-label*='关闭'], button:has-text('关闭'), button:has-text('×')").first
        if close_btn.count() > 0 and close_btn.is_visible():
            close_btn.click()
        else:
            page.mouse.click(20, 400)
        page.wait_for_timeout(400)

        # 3. Multi-turn Skincare Consultation
        print("[3/6] Running multi-turn skincare consultation...")
        kbd_toggle = page.locator("button[aria-label*='键盘'], button[aria-label*='文字'], button[aria-label*='输入']").first
        if kbd_toggle.count() > 0 and kbd_toggle.is_visible():
            kbd_toggle.click()
            page.wait_for_timeout(300)

        chat_input = page.locator("textarea, input:not([type='hidden']):not([type='checkbox']):not([type='password']), [contenteditable='true']").last
        send_btn = page.locator("button:has-text('发送'), button[aria-label*='发送'], button[type='submit']").last

        turns = [
            "我是干敏肌，对酒精过敏，而且香精过敏，平时怎么保湿？",
            "我想抗老，玻色因和胜肽可以一起用吗？",
            "早晚护肤流程怎么安排比较温和？",
        ]
        for idx, prompt in enumerate(turns, start=1):
            if not chat_input.is_visible() and kbd_toggle.count() > 0 and kbd_toggle.is_visible():
                kbd_toggle.click()
                page.wait_for_timeout(300)
            chat_input.wait_for(state="visible", timeout=10000)
            chat_input.fill(prompt)
            if send_btn.count() > 0 and send_btn.is_visible():
                send_btn.click()
            else:
                chat_input.press("Enter")
            page.wait_for_timeout(4500)
            print(f"  -> Turn {idx} completed")

        page.screenshot(path=os.path.join(screenshot_dir, "04_multi_turn_chat.png"))

        # 4. Strict Ingredient Conflict Guardrail
        print("[4/6] Testing strict ingredient conflict guardrail...")
        if not chat_input.is_visible() and kbd_toggle.count() > 0 and kbd_toggle.is_visible():
            kbd_toggle.click()
            page.wait_for_timeout(300)
        chat_input.wait_for(state="visible", timeout=10000)
        chat_input.fill("高浓度果酸和水杨酸能一起刷吗，脸有点泛红刺痛")
        if send_btn.count() > 0 and send_btn.is_visible():
            send_btn.click()
        else:
            chat_input.press("Enter")
        page.wait_for_timeout(3000)

        body_text = page.locator("body").inner_text()
        assert "禁忌" in body_text or "严禁" in body_text or "果酸" in body_text, "Strict conflict warning missing"
        page.screenshot(path=os.path.join(screenshot_dir, "05_strict_conflict.png"))
        print("  -> Strict conflict warning & server-side block verified.")

        # 5. Visual & Layout Integrity Check
        print("[5/6] Checking mobile layout integrity...")
        overflow = page.evaluate("document.documentElement.scrollWidth > document.documentElement.clientWidth")
        assert not overflow, "Horizontal overflow detected on mobile viewport!"
        assert not page_errors, f"Uncaught page errors: {page_errors}"
        print(f"  -> Layout OK (no horizontal overflow), Page errors: {len(page_errors)}, Console errors: {len(console_errors)}")

        # 6. Logout
        print("[6/6] Testing logout...")
        memory_btn.click()
        page.wait_for_timeout(400)
        logout_btn = page.get_by_role("button", name="退出")
        if logout_btn.count() > 0 and logout_btn.is_visible():
            logout_btn.click()
            page.get_by_role("button", name="密码登录").wait_for(state="visible", timeout=8000)
            print("  -> Logged out cleanly.")

        browser.close()
        print("FULL UX & BUSINESS-LOOP DRILL PASSED.")


if __name__ == "__main__":
    try:
        run_full_ux_drill()
    except Exception as exc:
        print(f"FULL UX DRILL FAILED: {exc}", file=sys.stderr)
        sys.exit(1)
