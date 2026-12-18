import { createApp } from 'vue'
import { createRouter, createWebHistory } from 'vue-router'
import App from './App.vue'
import { errorText, onSessionExpired, restoreSession, user } from './api'
import './styles.css'
import './theme.css'
import logo from './cnpc.png?inline'

const icon = document.createElement('link')
icon.rel = 'icon'
icon.href = logo
document.head.append(icon)

const router = createRouter({
  history: createWebHistory(),
  scrollBehavior: (to, from) => to.path === from.path ? undefined : { top: 0 },
  routes: [
    { path: '/', redirect: '/workbench' },
    { path: '/login', component: () => import('./pages/Login.vue'), meta: { title: '登录' } },
    { path: '/workbench', component: () => import('./pages/Workbench.vue'), meta: { title: '工作台', group: '工作空间' } },
    { path: '/business', component: () => import('./pages/Business.vue'), meta: { title: '业务架构', group: '架构资产' } },
    { path: '/it', alias: '/it-architecture', component: () => import('./pages/IT.vue'), meta: { title: 'IT 架构', group: '架构资产' } },
    { path: '/modeling', component: () => import('./pages/Modeling.vue'), meta: { title: '智能模型', group: '架构资产' } },
    { path: '/imports', component: () => import('./pages/ImportCenter.vue'), meta: { title: '咨询成果导入', group: '治理与交付' } },
    { path: '/er', component: () => import('./pages/ErCenter.vue'), meta: { title: 'ER图纸与实体模型', group: '治理与交付' } },
    { path: '/er/diagrams/:id', component: () => import('./pages/ErDiagram.vue'), meta: { title: 'ER图纸详情', group: '治理与交付' } },
    { path: '/simulation', component: () => import('./pages/Simulation.vue'), meta: { title: '影响仿真', group: '治理与交付' } },
    { path: '/governance', component: () => import('./pages/Governance.vue'), meta: { title: '智能管控', group: '治理与交付' } },
    { path: '/projects', component: () => import('./pages/Projects.vue'), meta: { title: '项目联动', group: '治理与交付' } },
    { path: '/reports', alias: '/reporting', component: () => import('./pages/Reports.vue'), meta: { title: '统计报表', group: '平台管理' } },
    { path: '/admin', component: () => import('./pages/Admin.vue'), meta: { title: '系统管理', group: '平台管理' } },
    { path: '/:pathMatch(.*)*', redirect: '/workbench' },
  ],
})
router.beforeEach(async to => {
  if (!user.value) {
    try { await restoreSession() } catch (error) {
      if (to.path !== '/login') return { path: '/login', query: { redirect: to.fullPath, error: errorText(error) } }
    }
  }
  if (to.path !== '/login' && !user.value) return { path: '/login', query: { redirect: to.fullPath } }
  if (to.path === '/login' && user.value) return '/workbench'
})
router.afterEach(to => { document.title = `${String(to.meta.title ?? '工作台')} · EAM` })
onSessionExpired(() => {
  const current = router.currentRoute.value
  if (current.matched.length && current.path !== '/login') void router.replace({ path: '/login', query: { redirect: current.fullPath } })
})
createApp(App).use(router).mount('#app')
