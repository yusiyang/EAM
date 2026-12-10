<script setup lang="ts">
import { ref, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { LayoutDashboard, Workflow, PanelsTopLeft, Network, Route, ShieldCheck, BriefcaseBusiness, ChartNoAxesColumnIncreasing, Settings2, Menu, X, ChevronRight, ChevronDown, LogOut, Building2, Layers3 } from 'lucide-vue-next'
import { logout, user } from './api'
import { roleLabel } from './ui'

const route = useRoute()
const router = useRouter()
const menu = ref(false)
const signingOut = ref(false)
const account = ref<HTMLDetailsElement>()
const main = ref<HTMLElement>()
const groups = [
  { label: '工作空间', items: [{ path: '/workbench', label: '工作台', icon: LayoutDashboard }] },
  { label: '架构资产', items: [{ path: '/business', label: '业务架构', icon: Workflow }, { path: '/it', label: 'IT 架构', icon: PanelsTopLeft }, { path: '/modeling', label: '智能建模', icon: Network }] },
  { label: '治理与交付', items: [{ path: '/simulation', label: '影响仿真', icon: Route }, { path: '/governance', label: '智能管控', icon: ShieldCheck }, { path: '/projects', label: '项目联动', icon: BriefcaseBusiness }] },
  { label: '平台管理', items: [{ path: '/reports', label: '统计报表', icon: ChartNoAxesColumnIncreasing }, { path: '/admin', label: '系统管理', icon: Settings2 }] },
]
watch(() => route.path, async (_path, previous) => {
  menu.value = false
  if (account.value) account.value.open = false
  if (previous && previous !== '/login') { await nextTick(); main.value?.focus() }
})
async function signOut() {
  signingOut.value = true
  try { await logout() } catch { /* Local session is cleared even if the server is unreachable. */ }
  finally { signingOut.value = false; await router.replace('/login') }
}
</script>

<template>
  <RouterView v-if="route.path === '/login' || !user" />
  <div v-else class="shell" @keydown.esc="menu = false; account && (account.open = false)">
    <a class="skip" href="#workspace">跳到主内容</a>
    <button v-if="menu" class="mobile-scrim" aria-label="关闭导航" @click="menu = false"></button>
    <aside id="workspace-nav" class="sidebar" :class="{ 'menu-open': menu }">
      <RouterLink to="/workbench" class="brand"><span class="brand-symbol"><Layers3 :size="22" /></span><span><strong>EAM 架构资产</strong><small>企业架构管理平台</small></span></RouterLink>
      <nav aria-label="主导航">
        <div v-for="group in groups" :key="group.label" class="nav-group">
          <div class="nav-label">{{ group.label }}</div>
          <RouterLink v-for="item in group.items" :key="item.path" :to="item.path" class="nav-item" active-class="nav-current">
            <component :is="item.icon" :size="17" :stroke-width="1.8" />{{ item.label }}
          </RouterLink>
        </div>
      </nav>
      <div class="sidebar-foot"><Building2 :size="16" /><span>当前机构</span><strong :title="String(user.orgId)">{{ user.orgId }}</strong></div>
    </aside>
    <div class="shell-main">
      <header class="topbar">
        <div class="crumb"><button class="icon-button mobile-toggle" :aria-expanded="menu" aria-controls="workspace-nav" aria-label="切换导航" @click="menu = !menu"><X v-if="menu" :size="20" /><Menu v-else :size="20" /></button><span>{{ route.meta.group }}</span><ChevronRight :size="14" /><strong>{{ route.meta.title }}</strong></div>
        <details ref="account" class="account">
          <summary aria-label="账号菜单"><span class="avatar">{{ (user.displayName || user.username).slice(0, 1) }}</span><span class="account-name"><strong>{{ user.displayName || user.username }}</strong><small>{{ roleLabel(user.role) }}</small></span><ChevronDown :size="15" /></summary>
          <div class="account-pop"><span>{{ user.username }}</span><button class="button plain" :disabled="signingOut" @click="signOut"><LogOut :size="16" />{{ signingOut ? '正在退出…' : '退出登录' }}</button></div>
        </details>
      </header>
      <main id="workspace" ref="main" class="workspace" tabindex="-1"><RouterView v-slot="{ Component, route: current }"><component :is="Component" :key="current.path" /></RouterView></main>
    </div>
  </div>
</template>
