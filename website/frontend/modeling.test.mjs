// Run with node --test modeling.test.mjs and playwright-core available via NODE_PATH.
import test from 'node:test'
import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

const root = fileURLToPath(new URL('.', import.meta.url))
const entry = `import {createApp} from 'vue'
import {createMemoryHistory,createRouter,RouterView} from 'vue-router'
import Modeling from '/src/pages/Modeling.vue'
import {user} from '/src/api.ts'
import '/src/styles.css'
import '/src/theme.css'
user.value={orgId:'A',id:'author',role:'DESIGNER'}
const router=createRouter({history:createMemoryHistory(),routes:[{path:'/modeling',component:Modeling},{path:'/:rest(.*)',component:{template:'<div/>'}}]})
window.visit=async (query,role='DESIGNER')=>{user.value.role=role;await router.push({path:'/modeling',query})}
createApp(RouterView).use(router).mount('#app')`

test('modeling tabs, autosave, server validation and read-only role without a server', async () => {
  const { chromium } = createRequire(import.meta.url)('playwright-core')
  const result = await build({
    root,
    configFile: false,
    logLevel: 'error',
    plugins: [
      vue(),
      Components({ resolvers: [ElementPlusResolver()], dts: false }),
      {
        name: 'model-test',
        resolveId: (id) => (id === 'model-test' ? id : null),
        load: (id) => (id === 'model-test' ? entry : null),
      },
    ],
    build: {
      write: false,
      minify: false,
      rollupOptions: { input: 'model-test', output: { inlineDynamicImports: true, format: 'iife' } },
    },
  })
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH })
  try {
    const page = await browser.newPage({ viewport: { width: 1320, height: 850 } })
    page.setDefaultTimeout(7000)
    const errors = [],
      writes = []
    page.on('pageerror', (e) => errors.push(e.message))
    const drafts = []
    await page.route('**/*', async (route) => {
      const req = route.request(),
        path = new URL(req.url()).pathname.replace('/api/v1', '')
      if (path === '/') return route.fulfill({ contentType: 'text/html', body: '<div id="app"></div>' })
      let json = []
      if (req.method() !== 'GET') writes.push(path)
      if (path === '/modeling/workspace/spaces') json = ['A']
      if (path === '/modeling/workspace/spaces/A') json = { graph: { nodes: [], edges: [] }, drafts: 0, created: {} }
      const asset = {
        id: 'domain',
        domain: 'BUSINESS',
        type: 'DOMAIN',
        code: 'DOMAIN',
        name: 'Source',
        version: 2,
        attributes: { owner: 'current' },
      }
      if (path === '/operations/business-templates')
        json = [
          {
            id: 'template',
            status: 'PUBLISHED',
            name: 'Template',
            data: { modelRef: 'domain:1', templateType: 'DOMAIN', version: '1' },
          },
        ]
      if (path === '/modeling/graph') json = { nodes: [asset], edges: [] }
      if (path === '/modeling/assets/domain/versions/1') json = { asset: { ...asset, version: 1, attributes: { owner: 'pinned' } } }
      if (path === '/modeling/assets') json = { items: [], total: 0 }
      if (path === '/modeling/workspace/drafts') {
        const { draft, relations } = req.postDataJSON()
        json = { ...draft, relations, id: 'test', revision: 1, status: 'DRAFT' }
        drafts.push(json)
      }
      if (path === '/modeling/drafts') json = drafts
      if (path === '/modeling/drafts/test') {
        const patch = req.postDataJSON()
        assert.equal(patch.revision, 1)
        json = { ...drafts[0], ...patch, revision: 2 }
        drafts[0] = json
      }
      return route.fulfill({ json })
    })
    await page.goto('http://modeling.test/')
    for (const file of result.output)
      if (file.type === 'asset' && file.fileName.endsWith('.css')) await page.addStyleTag({ content: file.source })
    await page.addScriptTag({ content: result.output.find((x) => x.type === 'chunk').code })
    for (const tab of [
      '738',
      '745',
      '750',
      '755',
      '761',
      '767',
      '772',
      '777',
      '782',
      '787',
      '792',
      '798',
      '803',
      '808',
      '813',
      '818',
    ]) {
      await page.evaluate((tab) => window.visit({ tab }), tab)
      await page.locator('h1').first().waitFor()
      await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))))
      assert.ok(await page.locator('h1').first().innerText(), tab)
    }
    await page.evaluate(() => window.visit({ new: '1', template: 'template' }))
    await page.getByText(/已应用 Template/).waitFor()
    await page.locator('.draft-grid input').nth(2).waitFor()
    assert.equal(await page.locator('.draft-grid input').nth(2).inputValue(), 'pinned')
    assert.equal(writes.length, 0)
    await page.locator('.draft-grid input').nth(0).fill('TEST')
    await page.locator('.draft-grid input').nth(1).fill('Test')
    await page.getByText('编辑草稿', { exact: true }).waitFor()
    await page.locator('.draft-grid input').nth(1).fill('Revision')
    await page.locator('.draft-toolbar').getByText('2', { exact: true }).waitFor()
    assert.deepEqual(writes, ['/modeling/workspace/drafts', '/modeling/drafts/test'])
    await page.getByText('版本快照', { exact: true }).click()
    await page.getByText('暂无快照', { exact: true }).waitFor()
    await page.keyboard.press('Escape')
    await page.setViewportSize({ width: 390, height: 844 })
    await page.evaluate(() => window.visit({ new: '1' }, 'VIEWER'))
    await page.getByText('只读', { exact: true }).first().waitFor()
    assert.equal(await page.getByText('保存草稿', { exact: true }).count(), 0)
    assert.deepEqual(errors, [])
  } finally {
    await browser.close()
  }
})
