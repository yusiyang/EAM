<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AlertTriangle, Bell, Boxes, BriefcaseBusiness, Building2, ChartNoAxesColumnIncreasing, ChevronDown,
  ClipboardCheck, Database, FolderOpen, Layers3, LayoutDashboard, LogOut, Menu, Network, Plus, Route,
  Search, Server, Settings2, ShieldCheck, Workflow, X,
} from 'lucide-vue-next'
import { api, logout, user } from './api'
import { recents } from './recents'
import { domainLabels, roleLabel } from './ui'

const route = useRoute()
const router = useRouter()
const navOpen = ref(false)
const railOpen = ref(false)
const signingOut = ref(false)
const account = ref<HTMLDetailsElement>()
const pending = ref<number | null>(null)

const domainLinks = [
  { path: '/business', label: '业务架构' },
  { path: '/it?domain=APPLICATION', label: '应用架构' },
  { path: '/it?domain=DATA', label: '数据架构' },
  { path: '/it?domain=TECHNOLOGY', label: '技术架构' },
  { path: '/it?domain=INTEGRATION', label: '集成架构' },
]
const navGroups = [
  {
    key: 'governance',
    label: '专项治理',
    items: [
      { path: '/modeling', label: '智能建模' },
      { path: '/governance', label: '智能管控' },
      { path: '/simulation', label: '影响仿真' },
      { path: '/projects', label: '项目联动' },
      { path: '/imports', label: '咨询成果导入' },
      { path: '/er', label: 'ER图纸与实体模型' },
    ],
  },
]
const quickLinks = [
  { to: '/modeling?new=1', label: '新建资产', icon: Plus },
  { to: '/modeling', label: '架构建模', icon: Network },
  { to: '/governance', label: '发起评审', icon: ClipboardCheck },
  { to: '/workbench?tab=pending', label: '我的审批', icon: FolderOpen },
  { to: '/governance?tab=risks', label: '风险整改', icon: AlertTriangle },
  { to: '/modeling', label: '资产查询', icon: Search },
  { to: '/imports', label: '咨询成果导入', icon: Boxes },
  { to: '/er?tab=diagrams', label: 'ER图纸中心', icon: Boxes },
]
const groupFor = computed(() => (['/modeling', '/governance', '/simulation', '/projects', '/imports', '/er'].some(path => route.path.startsWith(path)) ? 'governance' : ''))
const orgLabel = computed(() => {
  const org = user.value?.orgId
  if (!org) return '当前机构'
  return String(org).endsWith('0001') ? '集团总部' : String(org).slice(0, 8)
})
const isActive = (path: string) => {
  const [base, query = ''] = path.split('?')
  if (base === '/it') {
    const domain = new URLSearchParams(query).get('domain')
    return route.path === '/it' && route.query.domain === domain
  }
  return route.path === base && !route.query.domain
}
const assetLink = (item: { id: string; domain: string }) =>
  `/modeling?asset=${encodeURIComponent(item.id)}`
const domainName = (domain: string) => domainLabels[domain as keyof typeof domainLabels] || domain

async function loadPending() {
  if (!user.value) { pending.value = null; return }
  try {
    const overview = await api<{ pendingCount?: number }>('/workbench/overview')
    pending.value = typeof overview.pendingCount === 'number' ? overview.pendingCount : null
  } catch {
    pending.value = null
  }
}
onMounted(loadPending)
watch(() => route.fullPath, () => {
  navOpen.value = false
  railOpen.value = false
  if (account.value) account.value.open = false
  void loadPending()
})
async function signOut() {
  signingOut.value = true
  try { await logout() } catch { /* Local session is cleared even if the server is unreachable. */ }
  finally { signingOut.value = false; await router.replace('/login') }
}
</script>

<template>
  <RouterView v-if="route.path === '/login' || !user" />
  <div v-else class="app-shell">
    <a class="skip" href="#workspace">跳到主内容</a>

    <header class="top-nav">
      <RouterLink to="/workbench" class="top-brand">
        <span class="brand-mark"><Layers3 :size="22" /></span>
        <strong>架构资产管控平台</strong>
      </RouterLink>
      <nav class="top-menu" aria-label="主导航">
        <RouterLink to="/workbench" class="top-link" :class="{ active: route.path === '/workbench' }">工作台</RouterLink>
        <RouterLink v-for="item in domainLinks" :key="item.path" :to="item.path" class="top-link" :class="{ active: isActive(item.path) }">{{ item.label }}</RouterLink>
        <details v-for="group in navGroups" :key="group.key" class="top-group">
          <summary :class="{ active: groupFor === group.key }">{{ group.label }}<ChevronDown :size="14" /></summary>
          <div class="top-drop">
            <RouterLink v-for="item in group.items" :key="item.path" :to="item.path" :class="{ active: isActive(item.path) }">{{ item.label }}</RouterLink>
          </div>
        </details>
        <RouterLink to="/reports" class="top-link" :class="{ active: route.path === '/reports' }">统计分析</RouterLink>
        <RouterLink to="/admin" class="top-link" :class="{ active: route.path === '/admin' }" aria-label="系统管理"><Settings2 :size="17" /><span class="nav-admin-label">系统管理</span></RouterLink>
      </nav>
      <div class="top-actions">
        <span class="org-pill"><Building2 :size="15" />{{ orgLabel }}</span>
        <RouterLink to="/workbench?tab=pending" class="bell" aria-label="待办通知">
          <Bell :size="19" />
          <span v-if="pending" class="bell-count">{{ pending > 99 ? '99+' : pending }}</span>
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
        <button class="icon-button mobile-only" :aria-expanded="navOpen" aria-controls="mobile-nav" aria-label="切换导航" @click="navOpen = !navOpen">
          <X v-if="navOpen" :size="20" /><Menu v-else :size="20" />
        </button>
      </div>
    </header>

    <div class="app-body">
      <button v-if="railOpen" class="mobile-scrim" aria-label="关闭快捷入口" @click="railOpen = false"></button>
      <aside id="quick-rail" class="quick-rail" :class="{ open: railOpen }">
        <div class="rail-title">快捷入口</div>
        <RouterLink v-for="item in quickLinks" :key="item.label" :to="item.to" class="rail-link">
          <component :is="item.icon" :size="18" />{{ item.label }}
        </RouterLink>
        <div class="rail-title">最近访问</div>
        <template v-if="recents.length">
          <RouterLink v-for="item in recents" :key="item.id" :to="assetLink(item)" class="rail-recent">
            <span>{{ item.name }}</span><small>{{ domainName(item.domain) }}</small>
          </RouterLink>
        </template>
        <p v-else class="rail-empty">浏览资产后会自动记录</p>
      </aside>
      <div class="app-main">
        <main id="workspace" class="workspace" tabindex="-1">
          <RouterView v-slot="{ Component, route: current }">
            <component :is="Component" :key="current.path" />
          </RouterView>
        </main>
      </div>
    </div>

    <div v-if="navOpen" id="mobile-nav" class="mobile-nav">
      <RouterLink to="/workbench" @click="navOpen = false">工作台</RouterLink>
      <RouterLink v-for="item in domainLinks" :key="item.path" :to="item.path" @click="navOpen = false">{{ item.label }}</RouterLink>
      <template v-for="group in navGroups" :key="group.key">
        <div class="mobile-nav-title">{{ group.label }}</div>
        <RouterLink v-for="item in group.items" :key="item.path" :to="item.path" @click="navOpen = false">{{ item.label }}</RouterLink>
      </template>
      <RouterLink to="/reports" @click="navOpen = false">统计分析</RouterLink>
      <RouterLink to="/admin" @click="navOpen = false">系统管理</RouterLink>
    </div>
  </div>
</template>
