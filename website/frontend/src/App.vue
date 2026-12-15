<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Bell, Boxes, BriefcaseBusiness, Building2, ChartNoAxesColumnIncreasing, ChevronDown,
  ClipboardCheck, Database, Layers3, LayoutDashboard, LogOut, Menu, Network, Plus, Route,
  Server, Settings2, ShieldCheck, Workflow, X,
} from 'lucide-vue-next'
import { api, apiBusy, logout, user } from './api'
import { recents } from './recents'
import { domainLabels, roleLabel } from './ui'

interface NavChild { key: string; label: string; to: string; children?: NavChild[] }
interface NavModule { key: string; label: string; path: string; icon: unknown; children?: NavChild[] }
interface Shortcut { id: string; label: string; to: string }
type NavStructureEntry = { type: 'module'; key: string; module: NavModule } | { type: 'group'; key: string; label: string; modules: NavModule[] }
type NavRenderEntry = { type: 'group'; key: string; label: string } | { type: 'module'; key: string; module: NavModule }

const route = useRoute()
const router = useRouter()
const railOpen = ref(false)
const signingOut = ref(false)
const account = ref<HTMLDetailsElement>()
const pending = ref<number | null>(null)
const editingNav = ref(false)
const navSettingsOpen = ref(false)
const addShortcutKey = ref('')

const child = (key: string, label: string, to: string, children?: NavChild[]): NavChild => ({ key, label, to, ...(children?.length ? { children } : {}) })

const workbench: NavModule = { key: 'workbench', label: '工作台', path: '/workbench', icon: LayoutDashboard }
const business: NavModule = {
  key: 'business', label: '业务架构', path: '/business', icon: Layers3, children: [
    child('domain', '领域建模', '/business?tab=domain'),
    child('process', '流程建模', '/business?tab=process'),
    child('entity', '实体建模', '/business?tab=entity', [
      child('entity-ledger', '业务对象与实体台账', '/business?tab=entity'),
      child('entity-attributes', '实体属性', '/er?tab=attributes'),
      child('entity-keys', '主外键', '/er?tab=keys'),
      child('entity-relations', '关系约束', '/er?tab=relations'),
      child('entity-diagrams', 'ER 图纸台账', '/er?tab=diagrams'),
    ]),
    child('product', '产品建模', '/business?tab=product'),
    child('market', '市场建模', '/business?tab=market'),
    child('capability', '能力建模', '/business?tab=capability'),
    child('requirements', '高阶需求', '/business?tab=requirements'),
    child('stakeholders', '干系人 / 角色 / 事件', '/business?tab=stakeholders'),
    child('templates', '模板库', '/business?tab=templates'),
    child('scenarios', '场景架构', '/business?tab=scenarios'),
    child('compare', '流程对比', '/business?tab=compare'),
    child('maturity', '成熟度评估', '/business?tab=maturity'),
    child('issues', '问题台账', '/business?tab=issues'),
  ],
}
const application: NavModule = {
  key: 'application', label: '应用架构', path: '/it?domain=APPLICATION', icon: Boxes, children: [
    child('entry', '数据录入', '/it?domain=APPLICATION&tab=entry'),
    child('capability', '能力与需求', '/it?domain=APPLICATION&tab=capability'),
    child('ledger', '应用台账与拓扑', '/it?domain=APPLICATION&tab=ledger'),
    child('dependency', '依赖与影响', '/it?domain=APPLICATION&tab=dependency'),
    child('baseline', '基线与版本', '/it?domain=APPLICATION&tab=baseline'),
    child('retire', '退役与冗余', '/it?domain=APPLICATION&tab=retire'),
    child('maturity', '评级与成熟度', '/it?domain=APPLICATION&tab=maturity'),
  ],
}
const data: NavModule = {
  key: 'data', label: '数据架构', path: '/it?domain=DATA', icon: Database, children: [
    child('entry', '数据录入', '/it?domain=DATA&tab=entry'),
    child('model', '三层模型与台账', '/it?domain=DATA&tab=model'),
    child('lineage', '血缘与流转', '/it?domain=DATA&tab=lineage'),
    child('standard', '标准与质量', '/it?domain=DATA&tab=standard'),
    child('classification', '分级与瘦身', '/it?domain=DATA&tab=classification'),
    child('version', '版本与变更', '/it?domain=DATA&tab=version'),
    child('mapping', '数据架构映射', '/er?tab=mappings'),
  ],
}
const technology: NavModule = {
  key: 'technology', label: '技术架构', path: '/it?domain=TECHNOLOGY', icon: Server, children: [
    child('entry', '数据录入', '/it?domain=TECHNOLOGY&tab=entry'),
    child('deploy', '组件与部署', '/it?domain=TECHNOLOGY&tab=deploy'),
    child('lifecycle', '生命周期与老旧', '/it?domain=TECHNOLOGY&tab=lifecycle'),
    child('xinchuang', '信创与兼容', '/it?domain=TECHNOLOGY&tab=xinchuang'),
    child('cost', '成本与路线', '/it?domain=TECHNOLOGY&tab=cost'),
    child('risk', '机柜与风险', '/it?domain=TECHNOLOGY&tab=risk'),
  ],
}
const integration: NavModule = {
  key: 'integration', label: '集成架构', path: '/it?domain=INTEGRATION', icon: Network, children: [
    child('entry', '数据录入', '/it?domain=INTEGRATION&tab=entry'),
    child('interface', '接口与流程', '/it?domain=INTEGRATION&tab=interface'),
    child('monitor', '拓扑与监控', '/it?domain=INTEGRATION&tab=monitor'),
    child('template', '模板与异常', '/it?domain=INTEGRATION&tab=template'),
    child('cross', '性能与跨境', '/it?domain=INTEGRATION&tab=cross'),
    child('baseline', '版本与基线', '/it?domain=INTEGRATION&tab=baseline'),
  ],
}
const imports: NavModule = {
  key: 'imports', label: '成果导入', path: '/imports', icon: ClipboardCheck, children: [
    child('six-model', '六模型资料导入', '/imports'),
    child('er-batches', 'ER 图导入批次', '/er?tab=batches'),
    child('release-records', '发布记录与基线', '/governance?tab=baselines'),
  ],
}
const governance: NavModule = {
  key: 'governance', label: '智能管控', path: '/governance', icon: ShieldCheck, children: [
    child('changes', '变更工单', '/governance?tab=changes'),
    child('baselines', '历史基线', '/governance?tab=baselines'),
    child('audit', '审计追溯', '/governance?tab=audit'),
    child('compliance-runs', '合规巡检', '/governance?tab=compliance-runs'),
    child('risks', '风险预警', '/governance?tab=risks'),
    child('remediations', '整改督办', '/governance?tab=remediations'),
    child('retirements', '资产处置', '/governance?tab=retirements'),
  ],
}
const simulation: NavModule = { key: 'simulation', label: '影响仿真', path: '/simulation', icon: Route }
const projects: NavModule = { key: 'projects', label: '项目联动', path: '/projects', icon: BriefcaseBusiness }
const modeling: NavModule = {
  key: 'modeling', label: '建模工作台', path: '/modeling', icon: Workflow, children: [
    child('drafts', '我的草稿', '/modeling?tab=drafts'),
    child('freshness', '资产保鲜', '/modeling?tab=freshness'),
    child('metamodels', '元模型', '/modeling?tab=metamodels'),
  ],
}
const reports: NavModule = {
  key: 'reports', label: '统计分析', path: '/reports', icon: ChartNoAxesColumnIncreasing, children: [
    child('summary', '治理指标', '/reports?tab=summary'),
    child('report-schedules', '报表计划', '/reports?tab=report-schedules'),
    child('designer', '看板设计器', '/reports?tab=designer'),
    child('report-dashboards', '已保存看板', '/reports?tab=report-dashboards'),
  ],
}
const admin: NavModule = {
  key: 'admin', label: '系统管理', path: '/admin', icon: Settings2, children: [
    child('users', '账号管理', '/admin?tab=users'),
    child('roles', '角色权限', '/admin?tab=roles'),
    child('audit', '操作审计', '/admin?tab=audit'),
    child('jobs', '发布任务', '/admin?tab=jobs'),
    child('files', '文件存储', '/admin?tab=files'),
    child('backup', '备份恢复', '/admin?tab=backup'),
    child('config', '平台配置', '/admin?tab=config'),
    child('message', '消息模板', '/admin?tab=message'),
  ],
}

const modules: NavModule[] = [workbench, business, application, data, technology, integration, imports, governance, simulation, projects, modeling, reports, admin]
const structure: NavStructureEntry[] = [
  { type: 'module', key: 'workbench', module: workbench },
  { type: 'group', key: 'assets', label: '架构资产', modules: [business, application, data, technology, integration] },
  { type: 'group', key: 'delivery', label: '治理与交付', modules: [imports, governance, simulation, projects, modeling] },
  { type: 'module', key: 'reports', module: reports },
  { type: 'module', key: 'admin', module: admin },
]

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
const hiddenKeys = ref<string[]>(readStorage('eam.nav.hidden', []))
const shortcuts = ref<Shortcut[]>(readStorage('eam.nav.shortcuts', defaultShortcuts))
const expanded = ref<string[]>([])
const expandedNested = ref<string[]>([])
const groupExpanded = ref<Record<string, boolean>>({ assets: true, delivery: true })
const visibleModules = computed(() => modules.filter(module => !hiddenKeys.value.includes(module.key)))
const visibleNavEntries = computed<NavRenderEntry[]>(() => {
  const entries: NavRenderEntry[] = []
  for (const entry of structure) {
    if (entry.type === 'module') {
      if (!hiddenKeys.value.includes(entry.module.key)) entries.push({ type: 'module', key: `m:${entry.module.key}`, module: entry.module })
    } else {
      const visible = entry.modules.filter(module => !hiddenKeys.value.includes(module.key))
      if (!visible.length) continue
      entries.push({ type: 'group', key: `g:${entry.key}`, label: entry.label })
      if (groupExpanded.value[entry.key] !== false) visible.forEach(module => entries.push({ type: 'module', key: `m:${module.key}`, module }))
    }
  }
  return entries
})
const allEntries = computed(() => {
  const entries: { key: string; label: string; to: string }[] = []
  const walk = (items: NavChild[], moduleKey: string, prefix: string, pathKey: string) => {
    for (const item of items) {
      const key = `child:${moduleKey}:${pathKey}:${item.key}`
      entries.push({ key, label: `${prefix} / ${item.label}`, to: item.to })
      if (item.children?.length) walk(item.children, moduleKey, `${prefix} / ${item.label}`, `${pathKey}:${item.key}`)
    }
  }
  for (const module of modules) {
    entries.push({ key: `module:${module.key}`, label: module.label, to: module.path })
    if (module.children?.length) walk(module.children, module.key, module.label, '')
  }
  return entries
})

function persist() {
  try {
    localStorage.setItem('eam.nav.hidden', JSON.stringify(hiddenKeys.value))
    localStorage.setItem('eam.nav.shortcuts', JSON.stringify(shortcuts.value))
  } catch { /* storage unavailable */ }
}
function parts(to: string) {
  const [path, query = ''] = to.split('?')
  return { path, query: new URLSearchParams(query) }
}
function linkMatches(to: string, defaultFirst = false, index = 0) {
  const { path, query } = parts(to)
  if (route.path !== path) return false
  for (const [key, value] of query.entries()) {
    if (key === 'tab') {
      const current = typeof route.query.tab === 'string' ? route.query.tab : ''
      if (current ? current !== value : !(defaultFirst && index === 0)) return false
    } else if (route.query[key] !== value) return false
  }
  return true
}
function isExactLinkActive(to: string) { return linkMatches(to, false, 0) }
function isChildActive(item: NavChild, index: number) {
  if (linkMatches(item.to, true, index)) return true
  return !!item.children?.some(grand => isExactLinkActive(grand.to))
}
function isModuleActive(module: NavModule) {
  if (linkMatches(module.path, false, 0)) return true
  return !!module.children?.some((item, index) => isChildActive(item, index))
}
function isExpanded(key: string) { return expanded.value.includes(key) }
function toggleExpand(key: string) {
  expanded.value = isExpanded(key) ? expanded.value.filter(item => item !== key) : [...expanded.value, key]
}
function isGroupExpanded(key: string) { return groupExpanded.value[key] !== false }
function toggleGroup(key: string) {
  groupExpanded.value = { ...groupExpanded.value, [key]: !isGroupExpanded(key) }
}
function nestedKey(moduleKey: string, childKey: string) { return `${moduleKey}:${childKey}` }
function isChildExpanded(moduleKey: string, childKey: string) { return expandedNested.value.includes(nestedKey(moduleKey, childKey)) }
function toggleChildExpand(moduleKey: string, childKey: string) {
  const key = nestedKey(moduleKey, childKey)
  expandedNested.value = isChildExpanded(moduleKey, childKey) ? expandedNested.value.filter(item => item !== key) : [...expandedNested.value, key]
}
function handleModuleClick(module: NavModule) {
  if (!module.children?.length) {
    railOpen.value = false
    void router.push(module.path)
    return
  }
  const active = isModuleActive(module)
  if (active && isExpanded(module.key)) {
    toggleExpand(module.key)
    return
  }
  if (!isExpanded(module.key)) expanded.value = [...expanded.value, module.key]
  if (!active) void router.push(module.path)
  railOpen.value = false
}
function handleChildClick(module: NavModule, item: NavChild) {
  railOpen.value = false
  if (!item.children?.length) { void router.push(item.to); return }
  const key = nestedKey(module.key, item.key)
  const containsCurrent = isExactLinkActive(item.to) || item.children.some(grand => isExactLinkActive(grand.to))
  if (containsCurrent && isChildExpanded(module.key, item.key)) {
    expandedNested.value = expandedNested.value.filter(value => value !== key)
    return
  }
  if (!isChildExpanded(module.key, item.key)) expandedNested.value = [...expandedNested.value, key]
  void router.push(item.to)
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
  if (!shortcuts.value.some(item => item.to === entry.to && item.label === entry.label)) {
    shortcuts.value = [...shortcuts.value, { id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`, label: entry.label, to: entry.to }]
  }
  addShortcutKey.value = ''
  persist()
}
function resetShortcuts() { shortcuts.value = [...defaultShortcuts]; persist() }
function syncExpanded() {
  const nextModules = new Set(expanded.value)
  const nextNested = new Set(expandedNested.value)
  for (const module of modules) {
    if (module.children?.length && isModuleActive(module)) nextModules.add(module.key)
    for (const [index, item] of (module.children || []).entries()) {
      if (item.children?.length && isChildActive(item, index)) nextNested.add(nestedKey(module.key, item.key))
    }
  }
  expanded.value = [...nextModules]
  expandedNested.value = [...nextNested]
}

const orgLabel = computed(() => {
  const org = user.value?.orgId
  if (!org) return '当前机构'
  return String(org).endsWith('0001') ? '集团总部' : String(org).slice(0, 8)
})
const assetLink = (item: { id: string }) => `/modeling?asset=${encodeURIComponent(item.id)}`
const domainName = (domain: string) => domainLabels[domain as keyof typeof domainLabels] || domain

async function loadPending() {
  if (!user.value) { pending.value = null; return }
  try {
    const overview = await api<{ pendingCount?: number }>('/workbench/overview')
    pending.value = typeof overview.pendingCount === 'number' ? overview.pendingCount : null
  } catch { pending.value = null }
}
onMounted(() => { syncExpanded(); void loadPending() })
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
    <a class="skip" href="#workspace">跳到主内容</a>
    <header class="top-nav">
      <RouterLink to="/workbench" class="top-brand">
        <span class="brand-mark"><Layers3 :size="22" /></span>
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
      <aside id="side-navigation" class="quick-rail side-nav" :class="{ open: railOpen }">
        <div class="nav-mobile-head"><strong>导航</strong><button class="icon-button" aria-label="关闭导航" @click="railOpen = false"><X :size="18" /></button></div>

        <section class="nav-section quick-module">
          <div class="nav-section-head">
            <span>快捷入口</span>
            <div class="nav-head-actions">
              <button class="nav-text-btn" @click="navSettingsOpen = true">管理</button>
              <button class="nav-text-btn" :class="{ active: editingNav }" @click="editingNav = !editingNav">{{ editingNav ? '完成' : '编辑' }}</button>
            </div>
          </div>
          <div v-for="item in shortcuts" :key="item.id" class="nav-shortcut">
            <RouterLink :to="item.to" class="nav-shortcut-link" :class="{ active: route.fullPath === item.to }" @click="railOpen = false">
              <span class="nav-dot"></span><span>{{ item.label }}</span>
            </RouterLink>
            <button v-if="editingNav" class="nav-remove" :aria-label="`删除快捷入口 ${item.label}`" @click="removeShortcut(item.id)"><X :size="13" /></button>
          </div>
          <p v-if="!shortcuts.length" class="rail-empty">暂无快捷入口，点击“管理”添加。</p>
        </section>

        <section class="nav-section modules-section">
          <div class="nav-section-head"><span>功能模块</span><span class="nav-count">{{ visibleModules.length }}</span></div>
          <nav class="nav-modules" aria-label="功能导航">
            <template v-for="entry in visibleNavEntries" :key="entry.key">
              <button v-if="entry.type === 'group'" class="nav-group-head" :aria-expanded="isGroupExpanded(entry.key.slice(2))" @click="toggleGroup(entry.key.slice(2))">
                <span>{{ entry.label }}</span><ChevronDown class="nav-chevron" :class="{ open: isGroupExpanded(entry.key.slice(2)) }" :size="14" />
              </button>
              <div v-else class="nav-module" :class="{ active: isModuleActive(entry.module) }">
                <div class="nav-module-row">
                  <button v-if="entry.module.children?.length" class="nav-module-link nav-module-toggle" :class="{ active: isModuleActive(entry.module) }" :aria-expanded="isExpanded(entry.module.key)" @click="handleModuleClick(entry.module)">
                    <component :is="entry.module.icon" :size="17" /><span>{{ entry.module.label }}</span>
                    <ChevronDown class="nav-chevron" :class="{ open: isExpanded(entry.module.key) }" :size="14" />
                  </button>
                  <RouterLink v-else :to="entry.module.path" class="nav-module-link" :class="{ active: isModuleActive(entry.module) }" @click="railOpen = false">
                    <component :is="entry.module.icon" :size="17" /><span>{{ entry.module.label }}</span>
                  </RouterLink>
                  <button v-if="editingNav" class="nav-remove" :aria-label="`移除模块 ${entry.module.label}`" @click="hideModule(entry.module.key)"><X :size="13" /></button>
                </div>
                <div v-if="entry.module.children?.length && isExpanded(entry.module.key)" class="nav-submenu">
                  <template v-for="(item, index) in entry.module.children" :key="item.key">
                    <div v-if="item.children?.length" class="nav-subgroup">
                      <button class="nav-subitem nav-subtoggle" :class="{ active: isChildActive(item, index) }" :aria-expanded="isChildExpanded(entry.module.key, item.key)" @click="handleChildClick(entry.module, item)">
                        <span>{{ item.label }}</span><ChevronDown class="nav-chevron" :class="{ open: isChildExpanded(entry.module.key, item.key) }" :size="12" />
                      </button>
                      <div v-if="isChildExpanded(entry.module.key, item.key)" class="nav-submenu-deep">
                        <RouterLink v-for="grand in item.children" :key="grand.key" :to="grand.to" class="nav-subitem" :class="{ active: isExactLinkActive(grand.to) }" @click="railOpen = false">{{ grand.label }}</RouterLink>
                      </div>
                    </div>
                    <RouterLink v-else :to="item.to" class="nav-subitem" :class="{ active: isChildActive(item, index) }" @click="railOpen = false">{{ item.label }}</RouterLink>
                  </template>
                </div>
              </div>
            </template>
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
          <RouterView v-slot="{ Component, route: current }">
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
            <label v-for="module in modules" :key="module.key" class="nav-check">
              <input type="checkbox" :checked="!hiddenKeys.includes(module.key)" @change="toggleModule(module.key, ($event.target as HTMLInputElement).checked)" />
              <component :is="module.icon" :size="15" /><span>{{ module.label }}</span>
            </label>
          </div>
          <div class="nav-modal-subhead"><h3>快捷入口</h3><button class="nav-text-btn" @click="resetShortcuts">恢复默认</button></div>
          <div class="quick-manage-list">
            <div v-for="item in shortcuts" :key="item.id" class="quick-manage-item">
              <span>{{ item.label }}</span><small>{{ item.to }}</small>
              <button class="nav-text-btn danger" @click="removeShortcut(item.id)">删除</button>
            </div>
            <p v-if="!shortcuts.length" class="muted">暂无快捷入口。</p>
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
