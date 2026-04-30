import { chromium } from 'playwright';
import fs from 'node:fs';
import path from 'node:path';

const BASE_URL = 'http://127.0.0.1:5174';
const FRAMES_ROOT = 'C:/Users/33046/.gemini/antigravity/brain/39d0c167-67be-484b-b897-8a7a0a0241bc/scratch/frames';

function ensureDir(dir) {
  fs.mkdirSync(dir, { recursive: true });
}

async function snap(page, userDir, stepName) {
  const filePath = path.join(userDir, `${stepName}.png`);
  await page.screenshot({ path: filePath, fullPage: false });
  return filePath;
}

async function registerAndLogin(page, userDir, email, password) {
  await page.goto(BASE_URL, { waitUntil: 'domcontentloaded' });
  await snap(page, userDir, '01_landing_auth');

  await page.getByRole('button', { name: '注册账号' }).click();
  await page.getByPlaceholder('请输入手机号或邮箱').fill(email);
  await page.locator('input[type="password"]').nth(0).fill(password);
  await page.locator('input[type="password"]').nth(1).fill(password);
  await page.locator('input[type="checkbox"]').check();
  await snap(page, userDir, '02_register_filled');

  await page.locator('button[type="submit"]').click();
  await page.locator('button[aria-label="小糯记住了我"]').first().waitFor({ state: 'visible', timeout: 15000 });
  await snap(page, userDir, '03_logged_in_home');
}

async function sendChat(page, userDir, stepName, text) {
  const toggleBtn = page.locator('button[aria-label="输入消息"]');
  if (await toggleBtn.isVisible().catch(() => false)) {
    await toggleBtn.click();
  }
  const input = page.getByPlaceholder('输入想问小糯的成分或肤况...');
  await input.waitFor({ state: 'visible', timeout: 8000 });
  await input.fill(text);
  await snap(page, userDir, `${stepName}_before_send`);
  await input.press('Enter');
  await page.waitForTimeout(4500);
  await snap(page, userDir, `${stepName}_after_reply`);
}

async function runUserA(browser, ts) {
  const userDir = path.join(FRAMES_ROOT, 'user_a');
  ensureDir(userDir);
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
  const page = await context.newPage();
  const email = `drill_a_${ts}@nuonuo.ai`;

  await registerAndLogin(page, userDir, email, 'Password123!');
  await sendChat(page, userDir, '04_conflict_chat', '我是干敏肌，维A醇和果酸可以一起用吗');
  await page.locator('button[aria-label="小糯记住了我"]').first().click();
  await page.waitForTimeout(1000);
  await snap(page, userDir, '05_memory_drawer');
  await context.close();
  console.log(`[User A] Done: ${email}`);
}

async function runUserB(browser, ts) {
  const userDir = path.join(FRAMES_ROOT, 'user_b');
  ensureDir(userDir);
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
  const page = await context.newPage();
  const email = `drill_b_${ts}@nuonuo.ai`;

  await registerAndLogin(page, userDir, email, 'Password123!');
  await sendChat(page, userDir, '04_routine_chat', '帮我安排一个早晚护肤流程');
  await context.close();
  console.log(`[User B] Done: ${email}`);
}

async function runUserC(browser, ts) {
  const userDir = path.join(FRAMES_ROOT, 'user_c');
  ensureDir(userDir);
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
  const page = await context.newPage();
  const email = `drill_c_${ts}@nuonuo.ai`;

  await registerAndLogin(page, userDir, email, 'Password123!');
  await sendChat(page, userDir, '04_normal_chat', '日常保湿用什么比较好');
  await context.close();
  console.log(`[User C] Done: ${email}`);
}

async function main() {
  const ts = Math.floor(Date.now() / 1000);
  const browser = await chromium.launch({ headless: true });
  try {
    await runUserA(browser, ts);
    await runUserB(browser, ts);
    await runUserC(browser, ts);
    console.log('ALL_3_USERS_PLAYWRIGHT_DRILL_OK');
  } finally {
    await browser.close();
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
