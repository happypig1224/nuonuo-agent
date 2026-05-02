"""Run after npm run build. Requires Python Playwright and its Chromium browser."""

from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import mkdtemp
from threading import Thread

from playwright.sync_api import expect, sync_playwright


DIST = Path(__file__).resolve().parents[1] / "dist"
MOCK_API = r"""
localStorage.setItem('nuonuo_auth_token', 'ui-test');
const originalFetch = window.fetch.bind(window);
window.fetch = (input, options) => {
    const url = String(input);
    if (url.includes('/api/v1/chat/stream')) {
        return Promise.resolve(new Response(new ReadableStream({
            start(controller) {
                window.sendDelta = () => controller.enqueue(new TextEncoder().encode(
                    'event: delta\ndata: {"content":"收到你的消息"}\n\n'
                ));
                window.endReply = () => controller.close();
            }
        }), {headers: {'Content-Type': 'text/event-stream'}}));
    }
    if (url.includes('/api/v1/')) return Promise.resolve(Response.json([]));
    return originalFetch(input, options);
};
"""


def check_avatar(browser, url, output, compact):
    name = "compact" if compact else "normal"
    viewport = {"width": 390, "height": 844}
    context = browser.new_context(viewport=viewport, device_scale_factor=2,
                                  record_video_dir=output, record_video_size=viewport)
    page = context.new_page()
    try:
        page.add_init_script(MOCK_API)
        page.goto(url)
        avatar = page.locator(".avatar-model")
        expect(avatar).to_be_visible()
        if compact:
            page.evaluate("""() => {
                Object.defineProperty(visualViewport, 'height', {value: 520});
                visualViewport.dispatchEvent(new Event('resize'));
            }""")
        width, height = (44, 44) if compact else (132, 128)
        expect(avatar).to_have_css("width", f"{width}px")
        expect(avatar).to_have_css("height", f"{height}px")
        page.get_by_role("button", name="输入消息").click()
        field = page.locator(".dock-input")
        field.fill("护肤咨询")
        field.press("Enter")
        expect(avatar).to_have_attribute("data-pose", "listening")
        page.wait_for_timeout(400)  # Capture a pose within the listening clip.
        page.screenshot(path=output / f"{name}.png")
        # Observe before sending the delta so slow polling cannot miss the return.
        page.evaluate("""() => {
            const el = document.querySelector('.avatar-model');
            window.poses = [el.dataset.pose];
            new MutationObserver(() => poses.push(el.dataset.pose))
                .observe(el, {attributes: true, attributeFilter: ['data-pose']});
            sendDelta();
        }""")
        page.wait_for_function("window.poses.includes('idle')", timeout=2000)
        assert page.evaluate("window.poses") == ["listening", "returning", "idle"]
        expect(page.get_by_text("收到你的消息", exact=True)).to_be_visible()
        page.evaluate("endReply()")
        print(f"PASS {name} ({width} x {height})")
    finally:
        video = page.video
        context.close()
        Path(video.path()).rename(output / f"{name}.webm")


def main():
    if not (DIST / "index.html").exists():
        raise SystemExit("Build nuonuo-h5 first with npm run build.")
    output = Path(mkdtemp(prefix="nuonuo-listen-ui-"))
    print(f"Artifacts: {output}", flush=True)
    handler = partial(SimpleHTTPRequestHandler, directory=str(DIST))
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        Thread(target=server.serve_forever, daemon=True).start()
        try:
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(args=[
                    "--enable-unsafe-swiftshader", "--use-angle=swiftshader",
                ])
                for compact in (False, True):
                    check_avatar(browser, f"http://127.0.0.1:{server.server_port}", output, compact)
                browser.close()
        finally:
            server.shutdown()


if __name__ == "__main__":
    main()
