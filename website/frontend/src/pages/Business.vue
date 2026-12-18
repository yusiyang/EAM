<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText, segment, type Asset } from '../api'
import { businessTarget, businessTabs } from '../businessModel'
import { useRoute, useRouter } from 'vue-router'
import { titles } from '../navigation'
import FeatureView from '../FeatureView.vue'
import CrudMatrix from '../CrudMatrix.vue'
import type { Collection } from '../fields'
import BusinessStudio from '../BusinessStudio.vue'

interface Tab { key: string; title: string; description: string; types?: string[]; collections?: Collection[]; graph?: boolean; diff?: boolean }
type EntityView = 'ledger' | 'relations' | 'crud'

const route = useRoute(), router = useRouter()
const tabs: Tab[] = [
  { key: 'capability', title: titles[375], description: '维护多级业务能力目录及其承载应用。', types: ['CAPABILITY'], graph: true },
  { key: 'market', title: titles[368], description: '维护客户、渠道、合作方分类及关联产品与流程。', types: ['MARKET'], graph: true },
  { key: 'product', title: titles[361], description: '维护产品线、产品组、基础产品与产品条件。', types: ['PRODUCT'], graph: true },
  { key: 'process', title: titles[347], description: '按 L1–L4 拆解业务领域和流程，维护节点属性与承载系统。', types: ['PROCESS'], graph: true },
  { key: 'object', title: titles[340], description: '维护业务对象的主题、定义、范围和负责人。', types: ['BUSINESS_OBJECT'], graph: true },
  { key: 'entity', title: titles[354], description: '维护业务实体、所属业务对象、主外键与实体关系。', types: ['ENTITY'], graph: true },
  { key: 'requirements', title: '高阶需求', description: '管理业务高阶需求、优先级及与能力的关联。', types: ['HIGH_REQUIREMENT'], graph: true },
  { key: 'stakeholders', title: '干系人 / 角色 / 事件', description: '维护利益干系人、业务角色与业务事件。', types: ['STAKEHOLDER', 'BUSINESS_ROLE', 'BUSINESS_EVENT', 'BUSINESS_COMPONENT', 'TOPIC'], graph: false },
  { key: 'templates', title: titles[382], description: '沉淀业务架构模板，支持版本与复用。', collections: ['business-templates'] },
  { key: 'scenarios', title: titles[387], description: '将领域、流程、产品与能力打包为场景架构。', collections: ['business-scenarios'] },
  { key: 'compare', title: titles[392], description: '比较同一流程的历史版本与关系差异。', types: ['PROCESS'], diff: true },
  { key: 'maturity', title: titles[397], description: '按五个维度评估业务架构成熟度并跟踪短板。', collections: ['business-assessments'] },
  { key: 'issues', title: titles[402], description: '汇总业务架构问题、责任人与整改状态。', collections: ['risks'] },
]
const entityViews: { key: EntityView; title: string }[] = [
  { key: 'ledger', title: '实体列表' },
  { key: 'relations', title: '关系画布' },
  { key: 'crud', title: 'CRUD矩阵' },
]
const active = computed(() => {
  const requested = route.query.tab === 'crud' ? 'entity' : route.query.tab === 'domain' ? 'process' : route.query.tab
  return tabs.find(tab => tab.key === requested) || tabs[0]
})
const entityView = computed<EntityView>(() => route.query.tab === 'crud' || (route.query.tab === 'entity' && route.query.view === 'crud') ? 'crud' : route.query.view === 'relations' ? 'relations' : 'ledger')
function changeEntityView(view: EntityView) {
  void router.replace({ query: { ...route.query, tab: 'entity', view } })
}
const domainView = computed(() => active.value.key === 'process' && (route.query.tab === 'domain' || route.query.view === 'domain'))
const locating = computed(() => !route.query.tab && typeof route.query.asset === 'string' && !!route.query.asset)
const locateError = ref('')
watch(() => route.fullPath, async (_, __, cleanup) => {
  locateError.value = ''
  if (locating.value) {
    const request = new AbortController()
    cleanup(() => request.abort())
    try {
      const asset = await api<Asset>(`/modeling/assets/${segment(String(route.query.asset))}`, { signal: request.signal })
      if (!request.signal.aborted) await router.replace(businessTabs[asset.type]
        ? businessTarget(asset) : { path: '/modeling', query: { asset: asset.id } })
    } catch (e) {
      if (!request.signal.aborted) locateError.value = errorText(e)
    }
  } else if (route.query.tab === 'domain') void router.replace({ query: { ...route.query, tab: 'process', view: 'domain' } })
  else if (route.query.tab === 'crud') void router.replace({ query: { ...route.query, tab: 'entity', view: 'crud' } })
  else if (route.query.tab === 'entity' && !entityViews.some(v => v.key === route.query.view)) void router.replace({ query: { ...route.query, view: 'ledger' } })
}, { immediate: true })
</script>

<template>
  <header v-if="active.key === 'entity'" class="page-heading">
    <h1>{{ active.title }}</h1>
    <div class="button-row">
      <div class="segmented entity-views" aria-label="实体模型视图">
        <button v-for="view in entityViews" :key="view.key" :aria-pressed="entityView === view.key" @click="changeEntityView(view.key)">{{ view.title }}</button>
      </div>
      <RouterLink class="button" to="/er?tab=attributes">实体属性</RouterLink>
      <RouterLink class="button" to="/er?tab=keys">主外键</RouterLink>
      <RouterLink class="button" to="/er?tab=relations">关系约束</RouterLink>
      <RouterLink class="button" to="/er?tab=diagrams">ER 图纸台账</RouterLink>
    </div>
  </header>
  <p v-if="locateError" role="alert" class="inline-error">{{ locateError }}</p>
  <p v-else-if="locating" role="status">正在定位业务资产…</p>
  <CrudMatrix v-else-if="active.key === 'entity' && entityView === 'crud'" />
  <BusinessStudio v-else-if="!['requirements','stakeholders'].includes(active.key)" :key="active.key"
    :tab="domainView ? 'domain' : active.key" :title="active.title" :types="domainView ? ['DOMAIN'] : active.types || []"
    :relations="active.key === 'entity' && entityView === 'relations'">
    <template #actions>
      <template v-if="active.key === 'process'">
        <div class="segmented" aria-label="流程模型视图">
          <button :aria-pressed="!domainView" @click="router.replace({ query: { tab: 'process' } })">流程目录</button>
          <button :aria-pressed="domainView" @click="router.replace({ query: { tab: 'process', view: 'domain' } })">业务领域</button>
        </div>
        <RouterLink class="button" to="/business?tab=stakeholders">干系人 / 角色 / 事件</RouterLink>
      </template>
      <RouterLink v-if="active.key === 'capability'" class="button" to="/business?tab=requirements">高阶需求</RouterLink>
    </template>
  </BusinessStudio>
  <FeatureView v-else page-title :key="active.key" :title="active.title" :description="active.description" domain="BUSINESS" :types="active.types ? [...active.types] : []" :collections="active.collections ? [...active.collections] : []" :graph="!!active.graph" :diff="!!active.diff" :new-type="active.types?.[0] || ''">
    <template #actions>
      <RouterLink v-if="active.key === 'stakeholders'" class="button" to="/business?tab=process">返回流程模型</RouterLink>
      <RouterLink v-else class="button" to="/business?tab=capability">返回能力模型</RouterLink>
    </template>
  </FeatureView>
</template>

<style scoped>
.entity-views { align-self: flex-start; }
</style>
