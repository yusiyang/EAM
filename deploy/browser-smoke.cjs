const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const origin = process.env.EAM_TEST_URL || `http://127.0.0.1:${process.env.EAM_WEB_PORT || '18080'}`;
const password = process.env.EAM_ADMIN_PASSWORD || process.env.EAM_DEMO_PASSWORD;
assert.ok(password, 'Load the local demo environment with node --env-file=deploy/.env');

async function test() {
  const browser = await chromium.launch({
    headless: true,
    ...(process.env.EAM_CHROME_PATH ? { executablePath: process.env.EAM_CHROME_PATH } : {}),
  });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    const runtimeErrors = [];
    page.on('pageerror', error => runtimeErrors.push(error.message));
    await page.goto(origin, { waitUntil: 'networkidle' });
    const user = page.locator('input[autocomplete="username"], input[name="username"], input[type="text"]').first();
    const secret = page.locator('input[type="password"]').first();
    await user.fill('admin');
    await secret.fill(password);
    const signIn = page.getByRole('button', { name: /登录|登 录|登入|sign in/i }).first();
    const signedIn = page.waitForResponse(response => response.url().includes('/api/v1/session/login') && response.ok());
    await signIn.click();
    await signedIn;
    await secret.waitFor({ state: 'hidden' });

    const navigation = [
      [/工作台/, '工作台'], [/业务架构/, '业务架构'], [/IT\s*架构|应用架构/, 'IT 架构'],
      [/统计分析|统计报表|报表分析/, '统计分析'], [/系统管理|基础运维/, '系统管理'],
      [/项目联动|项目管理/, '项目联动'], [/智能建模|建模工作台/, '智能建模'],
      [/智能仿真|影响仿真/, '智能仿真'], [/智能管控|资产治理/, '智能管控'],
    ];
    const menu = page.locator('nav, aside, [role="menu"], .el-menu');
    for (const [pattern, name] of navigation) {
      const item = menu.getByText(pattern).first();
      await item.waitFor({ state: 'visible', timeout: 8000 });
      await item.click();
      await page.waitForLoadState('networkidle');
      assert.equal(new URL(page.url()).origin, origin, `Navigation stays on local site: ${name}`);
      assert.deepEqual(runtimeErrors, [], `No runtime errors after navigating to ${name}`);
    }

    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.locator('body').isVisible(), 'Application is visible on a narrow viewport');
    assert.deepEqual(runtimeErrors, [], 'No JavaScript runtime errors');
    if (process.env.EAM_BROWSER_SCREENSHOT) await page.screenshot({ path: process.env.EAM_BROWSER_SCREENSHOT });
    console.log('Browser smoke passed: login, nine module entry points and narrow viewport.');
  } finally {
    await browser.close();
  }
}

test().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
