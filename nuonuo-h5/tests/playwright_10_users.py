import asyncio
import os
import sys
import time
from playwright.async_api import async_playwright

BASE_URL = os.environ.get("NUONUO_H5_URL", "http://127.0.0.1:5175")
CONCURRENT_USERS = 10

PROMPTS = [
    "我是干敏肌，平时怎么温和保湿？",
    "果酸和水杨酸能一起刷吗？",
    "玻色因和胜肽可以搭配抗老吗？",
    "我对酒精过敏，有什么面霜推荐？",
    "早晚护肤流程怎么安排最精简？",
]


async def simulate_user(playwright, idx: int) -> tuple[int, bool, str]:
    phone = f"137{str(int(time.time()))[-6:]}{idx:02d}"
    pwd = "LoadUser@2026"
    prompt = PROMPTS[idx % len(PROMPTS)]

    # Stagger registration slightly to respect single-node PBKDF2 CPU semaphore, then chat concurrently
    await asyncio.sleep(idx * 1.2)

    browser = await playwright.chromium.launch(headless=True)
    context = await browser.new_context(viewport={"width": 390, "height": 844})
    page = await context.new_page()
    page_errors = []
    page.on("pageerror", lambda err: page_errors.append(str(err)))

    try:
        await page.goto(BASE_URL, wait_until="networkidle", timeout=25000)
        await page.get_by_role("button", name="注册账号").click()
        await page.wait_for_timeout(200)
        await page.locator("input[type='tel'], input[placeholder*='手机'], input[placeholder*='账号']").first.fill(phone)

        pwd_inputs = page.locator("input[type='password']")
        for i in range(await pwd_inputs.count()):
            if await pwd_inputs.nth(i).is_visible():
                await pwd_inputs.nth(i).fill(pwd)

        await page.locator("input[type='checkbox']").first.check()
        await page.locator("button[type='submit']").first.click()

        await page.locator('button[aria-label="小糯记住了我"]').first.wait_for(state="visible", timeout=15000)

        kbd_toggle = page.locator("button[aria-label*='键盘'], button[aria-label*='文字'], button[aria-label*='输入']").first
        if await kbd_toggle.count() > 0 and await kbd_toggle.is_visible():
            await kbd_toggle.click()
            await page.wait_for_timeout(200)

        chat_input = page.locator("textarea, input:not([type='hidden']):not([type='checkbox']):not([type='password']), [contenteditable='true']").last
        await chat_input.wait_for(state="visible", timeout=10000)
        await chat_input.fill(prompt)

        send_btn = page.locator("button:has-text('发送'), button[aria-label*='发送'], button[type='submit']").last
        if await send_btn.count() > 0 and await send_btn.is_visible():
            await send_btn.click()
        else:
            await chat_input.press("Enter")

        await page.wait_for_timeout(4000)
        if page_errors:
            return idx, False, f"page_errors={page_errors}"
        return idx, True, f"user={phone} ok"
    except Exception as exc:
        return idx, False, str(exc)
    finally:
        await browser.close()


async def main():
    start = time.time()
    async with async_playwright() as p:
        tasks = [simulate_user(p, i) for i in range(CONCURRENT_USERS)]
        results = await asyncio.gather(*tasks)

    elapsed = time.time() - start
    passed = sum(1 for _, ok, _ in results if ok)
    for idx, ok, msg in results:
        status = "PASS" if ok else "FAIL"
        print(f"[User-{idx:02d}] {status}: {msg}")

    print(f"Summary: {passed}/{CONCURRENT_USERS} concurrent users passed in {elapsed:.2f}s")
    if passed < CONCURRENT_USERS:
        sys.exit(1)


if __name__ == "__main__":
    asyncio.run(main())
