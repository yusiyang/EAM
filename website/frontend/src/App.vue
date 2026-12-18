<script setup lang="ts">
import InboxAlert from './InboxAlert.vue'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Bell, Building2, ChevronDown, LogOut, Menu, PanelLeftClose, PanelLeftOpen, Plus, X } from 'lucide-vue-next'
import { modules, type NavChild, type NavModule } from './navigation'
import { api, apiBusy, logout, user } from './api'
import logo from './cnpc.png?inline'
import { recents } from './recents'
import { domainLabels, roleLabel } from './ui'

interface Shortcut { id: string; label: string; to: string }

const route = useRoute()
const router = useRouter()
const railOpen = ref(false)
const compact = ref(readStorage('eam.nav.compact', false))
function setCompact(value: boolean) {
  compact.value = value
  try { localStorage.setItem('eam.nav.compact', JSON.stringify(value)) } catch { /* Session only */ }
}
const rail = ref<HTMLElement>()
const openingIcon = ref(false)
async function openModule({ key, path }: NavModule) {
  if (!compact.value || !window.matchMedia('(min-width: 1081px)').matches) return toggleExpand(key)
  openingIcon.value = true
  setCompact(false)
  try {
    await router.push(path)
    if (route.fullPath !== path || compact.value) return
    syncExpanded()
    await nextTick()
  } finally { openingIcon.value = false }
  const nav = rail.value
  const link = nav?.querySelector<HTMLElement>('.nav-subitem[aria-current="page"]')
  if (!nav || !link) return
  const top = link.getBoundingClientRect().top - nav.getBoundingClientRect().top
  if (top < 140 || top + link.offsetHeight > nav.clientHeight - 24) {
    nav.scrollTop += top - Math.min(150, nav.clientHeight / 2)
  }
}
const signingOut = ref(false)
const account = ref<HTMLDetailsElement>()
const pending = ref<number | null>(null)
const editingNav = ref(false)
const navSettingsOpen = ref(false)
const addShortcutKey = ref('')

const defaultShortcuts: Shortcut[] = [
  { id: 'new-asset', label: '新建资产', to: '/modeling?new=1' },
  { id: 'er-diagrams', label: 'ER图纸中心', to: '/er?tab=diagrams' },
  { id: 'imports', label: '成果导入', to: '/imports' },
  { id: 'pending', label: '我的审批', to: '/workbench?tab=pending' },
  { id: 'risks', label: '风险整改', to: '/governance?tab=risks' },
]
function readStorage<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    return raw ? JSON.parse(raw) as T : fallback
  } catch { return fallback }
}
const hiddenKeys = ref<string[]>(readStorage<string[]>('eam.nav.hidden', []).filter(key => modules.some(module => module.key === key)))
const domainShortcut = { id: 'business-domain', label: '流程模型 / 业务领域', to: '/business?tab=process&view=domain' }
const shortcuts = ref<Shortcut[]>(readStorage('eam.nav.shortcuts', defaultShortcuts).map(item =>
  item.to === '/business?tab=domain' ? domainShortcut : item,
))
const expanded = ref<string[]>([])
const expandedNested = ref<string[]>([])
const menus = ref<string[]>([])
const menuError = ref('')
const allowedModules = computed(() => modules.filter(module => menus.value.includes(module.key)))
const visibleModules = computed(() => allowedModules.value.filter(module => !hiddenKeys.value.includes(module.key)))
const permitted = (to: string) => {
  const path = router.resolve(to).path
  const module = destinations.find(d => d.target.fullPath === to)?.module ?? modules.find(m => router.resolve(m.path).path === path)
  return menus.value.includes(module?.key ?? (path.startsWith('/er') || path === '/imports' ? 'modeling' : 'business'))
}
const allowedShortcuts = computed(() => shortcuts.value.filter(item => permitted(item.to)).map(item => {
  if (defaultShortcuts.some(entry => entry.id === item.id)) return item
  const dest = destinations.find(entry => entry.leaf.to === item.to)
  return dest ? { ...item, label: dest.leaf.label } : item
}))
watch(user, async (actor, _, cleanup) => {
  menus.value = []
  menuError.value = ''
  if (!actor) return
  let active = true, timer = 0
  cleanup(() => { active = false; clearTimeout(timer) })
  try {
    const grant = actor.role==='ADMIN' ? {} as {menus?:string[];until?:string} : await api<{menus?:string[];until?:string}>('/session/resources')
    if (!active) return
    menus.value = grant.menus ?? modules.map(m => m.key)
    function expire() {
      const left = Date.parse(grant.until!) - Date.now()
      if (left > 0) timer = window.setTimeout(expire, Math.min(left, 2147483647))
      else menus.value = []
    }
    if (grant.until) expire()
  } catch (e) { if (active) menuError.value = e instanceof Error ? e.message : '无法加载菜单权限' }
}, { immediate:true })
const allEntries = computed(() => {
  const entries: { key: string; label: string; to: string }[] = []
  const walk = (items: NavChild[], moduleKey: string, prefix: string, pathKey: string) => {
    for (const item of items) {
      const key = `child:${moduleKey}:${pathKey}:${item.key}`
      entries.push({ key, label: `${prefix} / ${item.label}`, to: item.to })
      if (item.children?.length) walk(item.children, moduleKey, `${prefix} / ${item.label}`, `${pathKey}:${item.key}`)
    }
  }
  for (const module of allowedModules.value) {
    entries.push({ key: `module:${module.key}`, label: module.label, to: module.path })
    if (module.children?.length) walk(module.children, module.key, module.label, '')
  }
  for (const item of [...defaultShortcuts, domainShortcut, { id: 'crud', label: 'CRUD矩阵', to: '/business?tab=entity&view=crud' }, { id: 'er', label: 'ER 图导入批次', to: '/er?tab=batches' }]) {
    if (permitted(item.to) && !entries.some(entry => entry.to === item.to)) entries.push({ key: item.id, label: item.label, to: item.to })
  }
  return entries
})

function persist() {
  try {
    localStorage.setItem('eam.nav.hidden', JSON.stringify(hiddenKeys.value))
    localStorage.setItem('eam.nav.shortcuts', JSON.stringify(shortcuts.value))
  } catch { /* storage unavailable */ }
}
const destinations = modules.flatMap(module => module.children.flatMap(item =>
  (item.children || [item]).map(leaf => ({ module, item, leaf, target: router.resolve(leaf.to) }))))
const active = computed(() => {
  const path = route.matched[0]?.aliasOf?.path || route.path
  const tab = String(route.query.tab || '')
  const match = destinations.find(({ target }) => target.path === path && target.query.tab === tab
    && (path === '/business' || target.query.domain === route.query.domain)
    && (target.query.view === 'export') === (route.query.view === 'export'))
  if (match) return match
  let key: number | undefined
  if (path === '/imports' || (path === '/er' && (!tab || tab === 'batches'))) key = 803
  else if (path.startsWith('/er')) key = tab === 'mappings' ? 469 : 354
  else if (path === '/business') key = tab === 'requirements' ? 375 : tab === 'stakeholders' || tab === 'domain' ? 347 : tab === 'crud' ? 354 : 340
  else if (path === '/modeling') key = tab === 'metamodels' ? 798 : tab === 'graph' || (!tab && route.query.asset && !route.query.new) ? 738 : 813
  else if (path === '/projects') key = tab === 'project-gates' ? 710 : tab === 'project-closeouts' ? 725 : 705
  else if (path === '/simulation') key = ['cases', 'simulation-cases'].includes(tab) ? 852 : 832
  else if (path === '/governance') key = tab === 'risks' ? 888 : 867
  else if (path === '/reports') key = tab === 'report-dashboards' ? 636 : 629
  else if (path === '/it') return destinations.find(d => d.target.query.domain === (route.query.domain || 'APPLICATION'))
  return destinations.find(d => key ? d.leaf.key === String(key) : d.target.path === path)
})
function isChildActive(item: NavChild) { return active.value?.item === item }
function isExpanded(key: string) { return expanded.value.includes(key) }
function toggleExpand(key: string) {
  expanded.value = isExpanded(key) ? expanded.value.filter(item => item !== key) : [...expanded.value, key]
}
function nestedKey(moduleKey: string, childKey: string) { return `${moduleKey}:${childKey}` }
function isChildExpanded(moduleKey: string, childKey: string) { return expandedNested.value.includes(nestedKey(moduleKey, childKey)) }
function toggleChildExpand(moduleKey: string, childKey: string) {
  const key = nestedKey(moduleKey, childKey)
  expandedNested.value = isChildExpanded(moduleKey, childKey) ? expandedNested.value.filter(item => item !== key) : [...expandedNested.value, key]
}
function expandAll(open: boolean) {
  expanded.value = open ? visibleModules.value.map(module => module.key) : []
  expandedNested.value = open ? visibleModules.value.flatMap(module =>
    module.children.filter(item => item.children).map(item => nestedKey(module.key, item.key))) : []
}
function hideModule(key: string) {
  if (!hiddenKeys.value.includes(key)) hiddenKeys.value = [...hiddenKeys.value, key]
  persist()
}
function toggleModule(key: string, visible?: boolean) {
  const show = visible ?? hiddenKeys.value.includes(key)
  hiddenKeys.value = show ? hiddenKeys.value.filter(item => item !== key) : [...new Set([...hiddenKeys.value, key])]
  persist()
}
function removeShortcut(id: string) {
  shortcuts.value = shortcuts.value.filter(item => item.id !== id)
  persist()
}
function addShortcut() {
  const entry = allEntries.value.find(item => item.key === addShortcutKey.value)
  if (!entry) return
  if (!shortcuts.value.some(item => item.to === entry.to)) {
    shortcuts.value = [...shortcuts.value, { id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`, label: entry.label, to: entry.to }]
  }
  addShortcutKey.value = ''
  persist()
}
function resetShortcuts() { shortcuts.value = [...defaultShortcuts]; persist() }
function syncExpanded() {
  const current = active.value
  if (!current) return
  const { module, item, leaf } = current
  if (!isExpanded(module.key)) toggleExpand(module.key)
  if (item.children && !isChildExpanded(module.key, item.key)) toggleChildExpand(module.key, item.key)
  document.title = `${leaf.label} · 架构资产管控平台`
}

const orgLabel = computed(() => {
  const org = user.value?.orgId
  if (!org) return '当前机构'
  return String(org).endsWith('0001') ? '集团总部' : String(org).slice(0, 8)
})
const assetLink = (item: { id: string }) => `/modeling?asset=${encodeURIComponent(item.id)}`
const domainName = (domain: string) => domainLabels[domain as keyof typeof domainLabels] || domain

let pendingAt = 0
let pendingRequest: AbortController | undefined
async function loadPending() {
  if (!user.value || pendingRequest || Date.now() - pendingAt < 30000) return
  const request = pendingRequest = new AbortController()
  try {
    const overview = await api<{ pendingCount: number }>('/workbench/overview', { signal: request.signal })
    if (request.signal.aborted) return
    pending.value = overview.pendingCount
    pendingAt = Date.now()
  } catch {
    if (!request.signal.aborted) pending.value = null
  } finally {
    if (pendingRequest === request) pendingRequest = undefined
  }
}
watch(user, () => {
  pendingRequest?.abort()
  pendingRequest = undefined
  pending.value = null
  pendingAt = 0
  void loadPending()
}, { immediate: true })
onMounted(syncExpanded)
watch(() => route.fullPath, () => {
  railOpen.value = false
  if (account.value) account.value.open = false
  syncExpanded()
  void loadPending()
})
async function signOut() {
  signingOut.value = true
  try { await logout() } catch { /* Clear local session even if unreachable. */ }
  finally { signingOut.value = false; await router.replace('/login') }
}
</script>

<template>
  <RouterView v-if="route.path === '/login' || !user" />
  <div v-else class="app-shell">
    <div v-if="apiBusy > 0" class="global-loading-bar" aria-hidden="true"></div>
    <InboxAlert :key="user.id" />
    <a class="skip" href="#workspace">跳到主内容</a>
    <header class="top-nav">
      <RouterLink to="/workbench" class="top-brand">
        <img class="brand-mark" :src="logo" alt="中国石油">
        <strong>架构资产管控平台</strong>
      </RouterLink>
      <div class="top-actions">
        <span class="org-pill"><Building2 :size="15" />{{ orgLabel }}</span>
        <RouterLink to="/workbench?tab=pending" class="bell" aria-label="待办通知">
          <Bell :size="19" /><span v-if="pending" class="bell-count">{{ pending > 99 ? '99+' : pending }}</span>
        </RouterLink>
        <details ref="account" class="account">
          <summary aria-label="账号菜单">
            <span class="avatar">{{ (user.displayName || user.username).slice(0, 1) }}</span>
            <span class="account-name"><strong>{{ user.displayName || user.username }}</strong><small>{{ roleLabel(user.role) }}</small></span>
            <ChevronDown :size="15" />
          </summary>
          <div class="account-pop">
            <span>{{ user.username }}</span>
            <button class="button plain" :disabled="signingOut" @click="signOut"><LogOut :size="16" />{{ signingOut ? '正在退出…' : '退出登录' }}</button>
          </div>
        </details>
        <button class="icon-button mobile-only" :aria-expanded="railOpen" aria-controls="side-navigation" aria-label="切换导航" @click="railOpen = !railOpen">
          <X v-if="railOpen" :size="20" /><Menu v-else :size="20" />
        </button>
      </div>
    </header>

    <div class="app-body">
      <button v-if="railOpen" class="mobile-scrim" aria-label="关闭导航" @click="railOpen = false"></button>
      <aside ref="rail" id="side-navigation" class="quick-rail side-nav" :class="{ open: railOpen, compact }">
        <div class="rail-size">
          <strong>导航</strong>
          <button class="icon-button" :aria-label="compact ? '展开侧栏' : '收起侧栏'" :title="compact ? '展开侧栏' : '收起侧栏'" :aria-expanded="!compact" @click="setCompact(!compact)">
            <PanelLeftOpen v-if="compact" :size="18" /><PanelLeftClose v-else :size="18" />
          </button>
        </div>
        <div class="nav-mobile-head"><strong>导航</strong><button class="icon-button" aria-label="关闭导航" @click="railOpen = false"><X :size="18" /></button></div>

        <section class="nav-section quick-module">
          <div class="nav-section-head">
            <span>快捷入口</span>
            <div class="nav-head-actions">
              <button class="nav-text-btn" @click="navSettingsOpen = true">管理</button>
              <button class="nav-text-btn" :class="{ active: editingNav }" @click="editingNav = !editingNav">{{ editingNav ? '完成' : '编辑' }}</button>
            </div>
          </div>
          <div v-for="item in allowedShortcuts" :key="item.id" class="nav-shortcut">
            <RouterLink :to="item.to" class="nav-shortcut-link" :class="{ active: route.fullPath === item.to }" @click="railOpen = false">
              <span class="nav-dot"></span><span>{{ item.label }}</span>
            </RouterLink>
            <button v-if="editingNav" class="nav-remove" :aria-label="`删除快捷入口 ${item.label}`" @click="removeShortcut(item.id)"><X :size="13" /></button>
          </div>
          <p v-if="!allowedShortcuts.length" class="rail-empty">暂无快捷入口，点击“管理”添加。</p>
        </section>

        <section class="nav-section modules-section">
          <div class="nav-section-head">
            <span>全部功能</span>
            <div class="nav-head-actions">
              <button class="nav-text-btn" @click="expandAll(true)">全部展开</button>
              <button class="nav-text-btn" @click="expandAll(false)">全部折叠</button>
            </div>
          </div>
          <nav class="nav-modules" aria-label="功能导航">
            <div v-for="module in visibleModules" :key="module.key" class="nav-module" :class="{ active: active?.module === module }">
              <div class="nav-module-row">
                <button class="nav-module-link nav-module-toggle" :aria-label="module.label" :title="compact ? module.label : undefined" :aria-expanded="(!compact || railOpen) && isExpanded(module.key)" @click="openModule(module)">
                  <component :is="module.icon" :size="17" /><span>{{ module.label }}</span>
                  <ChevronDown class="nav-chevron" :class="{ open: isExpanded(module.key) }" :size="14" />
                </button>
                <button v-if="editingNav" class="nav-remove" :aria-label="`移除模块 ${module.label}`" @click="hideModule(module.key)"><X :size="13" /></button>
              </div>
              <Transition name="slide" :css="!openingIcon">
              <div v-if="isExpanded(module.key)" class="nav-submenu">
                <div v-for="item in module.children" :key="item.key" class="nav-subgroup">
                  <button v-if="item.children" class="nav-subitem nav-subtoggle" :class="{ active: isChildActive(item) }" :aria-expanded="isChildExpanded(module.key, item.key)" @click="toggleChildExpand(module.key, item.key)">
                    <span>{{ item.label }}</span><ChevronDown class="nav-chevron" :class="{ open: isChildExpanded(module.key, item.key) }" :size="12" />
                  </button>
                  <Transition name="slide" :css="!openingIcon">
                  <div v-if="!item.children || isChildExpanded(module.key, item.key)" :class="{ 'nav-submenu-deep': item.children }">
                    <RouterLink v-for="leaf in item.children || [item]" :key="leaf.key" :to="leaf.to" custom v-slot="{ href, navigate }">
                      <a :href="href" class="nav-subitem" :class="{ active: active?.leaf === leaf }" :aria-current="active?.leaf === leaf ? 'page' : undefined" @click="navigate($event); railOpen = false">{{ leaf.label }}</a>
                    </RouterLink>
                  </div>
                  </Transition>
                </div>
              </div>
              </Transition>
            </div>
          </nav>
          <button v-if="editingNav || hiddenKeys.length" class="nav-add-module" @click="navSettingsOpen = true"><Plus :size="13" />{{ hiddenKeys.length ? `恢复或管理模块（已隐藏 ${hiddenKeys.length}）` : '管理模块' }}</button>
        </section>

        <section v-if="recents.length" class="nav-section recent-section">
          <div class="nav-section-head"><span>最近访问</span></div>
          <RouterLink v-for="item in recents.slice(0, 6)" :key="item.id" :to="assetLink(item)" class="rail-recent" @click="railOpen = false">
            <span>{{ item.name }}</span><small>{{ domainName(item.domain) }}</small>
          </RouterLink>
        </section>
      </aside>

      <div class="app-main">
        <main id="workspace" class="workspace" tabindex="-1">
          <div v-if="active" class="module-trail" aria-label="当前位置">
            <span>{{ active.module.label }}</span>
            <span v-if="active.item.children">{{ active.item.label }}</span>
            <strong>{{ active.leaf.label }}</strong>
          </div>
          <p v-if="menuError" role="alert">{{ menuError }}</p>
          <p v-else-if="!menus.length || !(active ? menus.includes(active.module.key) : permitted(route.fullPath))" role="status">当前账号未获得此菜单的访问权限。</p>
          <RouterView v-else v-slot="{ Component, route: current }">
            <component :is="Component" :key="current.path" />
          </RouterView>
        </main>
      </div>
    </div>

    <div v-if="navSettingsOpen" class="nav-modal-scrim" @click.self="navSettingsOpen = false">
      <section class="panel nav-modal" role="dialog" aria-modal="true" aria-label="导航设置">
        <div class="panel-heading">
          <div><h2>导航设置</h2><p>可添加或删除左侧模块，也可维护快捷入口。</p></div>
          <button class="icon-button" aria-label="关闭导航设置" @click="navSettingsOpen = false"><X :size="18" /></button>
        </div>
        <div class="nav-modal-body">
          <h3>功能模块</h3>
          <div class="nav-module-checks">
            <label v-for="module in allowedModules" :key="module.key" class="nav-check">
              <input type="checkbox" :checked="!hiddenKeys.includes(module.key)" @change="toggleModule(module.key, ($event.target as HTMLInputElement).checked)" />
              <component :is="module.icon" :size="15" /><span>{{ module.label }}</span>
            </label>
          </div>
          <div class="nav-modal-subhead"><h3>快捷入口</h3><button class="nav-text-btn" @click="resetShortcuts">恢复默认</button></div>
          <div class="quick-manage-list">
            <div v-for="item in allowedShortcuts" :key="item.id" class="quick-manage-item">
              <span>{{ item.label }}</span><small>{{ item.to }}</small>
              <button class="nav-text-btn danger" @click="removeShortcut(item.id)">删除</button>
            </div>
            <p v-if="!allowedShortcuts.length" class="muted">暂无快捷入口。</p>
          </div>
          <div class="quick-add-row">
            <select v-model="addShortcutKey" aria-label="选择要添加的模块或子菜单">
              <option value="">选择模块或子菜单</option>
              <option v-for="entry in allEntries" :key="entry.key" :value="entry.key">{{ entry.label }}</option>
            </select>
            <button class="button primary" :disabled="!addShortcutKey" @click="addShortcut"><Plus :size="14" />添加快捷入口</button>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>
