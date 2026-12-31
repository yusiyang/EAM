<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText, segment, type Asset } from '../api'
import { businessTarget, businessTabs } from '../businessModel'
import { useRoute, useRouter } from 'vue-router'
import { titles } from '../navigation'
import FeatureView from '../FeatureView.vue'
import type { Collection } from '../fields'
import BusinessStudio from '../BusinessStudio.vue'

interface Tab { key: string; title: string; description: string; types?: string[]; collections?: Collection[]; graph?: boolean; diff?: boolean }
type EntityView = 'ledger' | 'relations' | 'crud'

const route = useRoute(), router = useRouter()
const tabs: Tab[] = [
  { key: 'capability', title: titles[375], description: '维护多级业务能力目录及其承载应用。', types: ['CAPABILITY'], graph: true },
  { key: 'process', title: titles[347], description: '按 L1–L4 拆解业务领域和流程，维护节点属性与承载系统。', types: ['PROCESS'], graph: true },
  { key: 'object', title: titles[340], description: '维护业务对象的主题、定义、范围和负责人。', types: ['BUSINESS_OBJECT'], graph: true },
  { key: 'entity', title: titles[354], description: '维护业务实体、所属业务对象、主外键与实体关系。', types: ['ENTITY'], graph: true },
  { key: 'product', title: titles[361], description: '维护产品线、产品组、基础产品与产品条件。', types: ['PRODUCT'], graph: true },
  { key: 'market', title: titles[368], description: '维护客户、渠道、合作方分类及关联产品与流程。', types: ['MARKET'], graph: true },
  { key: 'requirements', title: '高阶需求', description: '管理业务高阶需求、优先级及与能力的关联。', types: ['HIGH_REQUIREMENT'], graph: true },
  { key: 'stakeholders', title: '干系人 / 角色 / 事件', description: '维护利益干系人、业务角色与业务事件。', types: ['STAKEHOLDER', 'BUSINESS_ROLE', 'BUSINESS_EVENT', 'BUSINESS_COMPONENT', 'TOPIC'], graph: false },
  { key: 'templates', title: titles[382], description: '沉淀业务架构模板，支持版本与复用。', collections: ['business-templates'] },
  { key: 'scenarios', title: titles[387], description: '将领域、流程、产品与能力打包为场景架构。', collections: ['business-scenarios'] },
  { key: 'compare', title: titles[392], description: '比较同一流程的历史版本与关系差异。', types: ['PROCESS'], diff: true },
  { key: 'maturity', title: titles[397], description: '按五个维度评估业务架构成熟度并跟踪短板。', collections: ['business-assessments'] },
  { key: 'issues', title: titles[402], description: '汇总业务架构问题、责任人与整改状态。', collections: ['risks'] },
]
const entityViews: { key: EntityView; title: string }[] = [
  { key: 'relations', title: '关系画布' },
  { key: 'ledger', title: '实体列表' },
  { key: 'crud', title: 'CRU矩阵' },
]
const active = computed(() => {
  const requested = route.query.tab === 'crud' ? 'entity' : route.query.tab === 'domain' ? 'process' : route.query.tab
  return tabs.find(tab => tab.key === requested) || tabs[0]
})
const entityView = computed<EntityView>(() => {
  if (route.query.tab === 'crud' || (route.query.tab === 'entity' && route.query.view === 'crud')) return 'crud'
  if (route.query.view === 'relations') return 'relations'
  if (route.query.view === 'ledger') return 'ledger'
  return typeof route.query.asset === 'string' && route.query.asset ? 'ledger' : 'relations'
})
function changeEntityView(view: EntityView) {
  void router.replace({ query: { ...route.query, tab: 'entity', view } })
}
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
  } else if (route.query.tab === 'domain') {
    // 旧领域入口合并为流程模型默认的领域总览。
    void router.replace({ query: { ...route.query, tab: 'process', view: undefined } })
  } else if (route.query.tab === 'process' && route.query.view === 'domain') {
    // 兼容上一版流程模型内领域模型视图链接，去掉临时视图参数。
    const next = { ...route.query }
    delete next.view
    void router.replace({ query: next })
  } else if (route.query.tab === 'crud') void router.replace({ query: { ...route.query, tab: 'entity', view: 'crud' } })
  else if (route.query.tab === 'entity' && !entityViews.some(v => v.key === route.query.view)) {
    const defaultView = typeof route.query.asset === 'string' && route.query.asset ? 'ledger' : 'relations'
    void router.replace({ query: { ...route.query, view: defaultView } })
  }
}, { immediate: true })
</script>

<template>
  <p v-if="locateError" role="alert" class="inline-error">{{ locateError }}</p>
  <p v-else-if="locating" role="status">正在定位业务资产…</p>
  <Transition v-else name="model-view-swap" mode="out-in">
  <BusinessStudio v-if="active.key !== 'stakeholders'" :key="active.key"
    :tab="active.key" :title="active.title" :types="active.types || []"
    :relations="active.key === 'entity' && entityView === 'relations'"
    :view="active.key === 'entity' ? entityView : undefined">
    <template #subnav>
      <div v-if="active.key === 'entity'" class="entity-subnav">
        <div class="segmented entity-views" aria-label="实体模型视图">
          <button v-for="view in entityViews" :key="view.key" :aria-pressed="entityView === view.key" @click="changeEntityView(view.key)">{{ view.title }}</button>
        </div>
      </div>
    </template>
    <template #actions>
      <RouterLink v-if="active.key === 'process'" class="button" to="/business?tab=stakeholders">干系人 / 角色 / 事件</RouterLink>
      <RouterLink v-if="active.key === 'capability'" class="button" to="/business?tab=requirements">高阶需求</RouterLink>
      <RouterLink v-if="active.key === 'requirements'" class="button" to="/business?tab=capability">返回能力模型</RouterLink>
    </template>
  </BusinessStudio>
  <FeatureView v-else page-title :key="active.key" :title="active.title" :description="active.description" domain="BUSINESS" :types="active.types ? [...active.types] : []" :collections="active.collections ? [...active.collections] : []" :graph="!!active.graph" :diff="!!active.diff" :new-type="active.types?.[0] || ''">
    <template #actions>
      <RouterLink v-if="active.key === 'stakeholders'" class="button" to="/business?tab=process">返回流程模型</RouterLink>
      <RouterLink v-else class="button" to="/business?tab=capability">返回能力模型</RouterLink>
    </template>
  </FeatureView>
  </Transition>
</template>

<style scoped>
.entity-subnav { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px; }
</style>
