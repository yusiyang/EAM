const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const origin = process.env.EAM_TEST_URL || 'http://127.0.0.1:18080';
const password = process.env.EAM_ADMIN_PASSWORD || process.env.EAM_DEMO_PASSWORD;
assert.ok(password, 'Set EAM_ADMIN_PASSWORD or EAM_DEMO_PASSWORD');

async function test() {
  const browser = await chromium.launch({
    headless: true,
    ...(process.env.EAM_CHROME_PATH ? { executablePath: process.env.EAM_CHROME_PATH } : {}),
  });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    const runtimeErrors = [];
    page.on('pageerror', error => runtimeErrors.push(error.message));
    await page.goto(origin + '/login', { waitUntil: 'networkidle' });
    await page.locator('#username').fill('admin');
    await page.locator('#password').fill(password);
    const signedIn = page.waitForResponse(response => response.url().includes('/api/v1/session/login') && response.ok());
    await page.getByRole('button', { name: '登录' }).click();
    await signedIn;
    await page.waitForURL('**/workbench');
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(1600);
    assert.ok(await page.locator('.top-nav').isVisible(), 'Top navigation is visible');
    assert.ok(await page.locator('.kpi-card').count() >= 5, 'Workbench KPI cards render');

    const routes = [
      ['/business', '业务架构'],
      ['/it?domain=APPLICATION', '应用架构'],
      ['/it?domain=DATA', '数据架构'],
      ['/it?domain=TECHNOLOGY', '技术架构'],
      ['/it?domain=INTEGRATION', '集成架构'],
      ['/modeling', '智能建模'],
      ['/governance', '智能管控'],
      ['/simulation', '影响仿真'],
      ['/projects', '项目联动'],
      ['/reports', '统计分析'],
      ['/admin', '系统管理'],
    ];
    for (const [path, name] of routes) {
      await page.goto(origin + path, { waitUntil: 'networkidle' });
      await page.waitForTimeout(700);
      assert.equal(new URL(page.url()).origin, new URL(origin).origin, `Navigation stays on site: ${name}`);
      assert.deepEqual(runtimeErrors, [], `No runtime errors after navigating to ${name}`);
    }

    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.locator('body').isVisible(), 'Application is visible on a narrow viewport');
    assert.deepEqual(runtimeErrors, [], 'No JavaScript runtime errors');
    if (process.env.EAM_BROWSER_SCREENSHOT) await page.screenshot({ path: process.env.EAM_BROWSER_SCREENSHOT });
    console.log('Browser smoke passed: login, workbench dashboard, eleven module routes and narrow viewport.');
  } finally {
    await browser.close();
  }
}

test().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
