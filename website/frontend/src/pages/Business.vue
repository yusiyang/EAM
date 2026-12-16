<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import FeatureView from '../FeatureView.vue'
import CrudMatrix from '../CrudMatrix.vue'
import type { Collection } from '../fields'

interface Tab { key: string; title: string; description: string; types?: string[]; collections?: Collection[]; graph?: boolean; diff?: boolean }
type EntityView = 'ledger' | 'crud'

const route = useRoute(), router = useRouter()
const tabs: Tab[] = [
  { key: 'domain', title: '领域建模', description: '按业务板块划分领域，维护目的、范围、责任部门与关联系统。', types: ['DOMAIN'], graph: true },
  { key: 'process', title: '流程建模', description: '按 L1–L4 拆解流程，维护节点属性与承载系统。', types: ['PROCESS'], graph: true },
  { key: 'entity', title: '实体建模', description: '维护业务对象、业务实体、主外键与实体关系。', types: ['BUSINESS_OBJECT', 'ENTITY'], graph: true },
  { key: 'product', title: '产品建模', description: '维护产品线、产品组、基础产品与产品条件。', types: ['PRODUCT'], graph: true },
  { key: 'market', title: '市场建模', description: '维护客户、渠道、合作方分类及关联产品与流程。', types: ['MARKET'], graph: true },
  { key: 'capability', title: '能力建模', description: '维护多级业务能力目录及其承载应用。', types: ['CAPABILITY'], graph: true },
  { key: 'requirements', title: '高阶需求', description: '管理业务高阶需求、优先级及与能力的关联。', types: ['HIGH_REQUIREMENT'], graph: true },
  { key: 'stakeholders', title: '干系人 / 角色 / 事件', description: '维护利益干系人、业务角色与业务事件。', types: ['STAKEHOLDER', 'BUSINESS_ROLE', 'BUSINESS_EVENT', 'BUSINESS_COMPONENT', 'TOPIC'], graph: false },
  { key: 'templates', title: '模板库', description: '沉淀业务架构模板，支持版本与复用。', collections: ['business-templates'] },
  { key: 'scenarios', title: '场景架构', description: '将领域、流程、产品与能力打包为场景架构。', collections: ['business-scenarios'] },
  { key: 'compare', title: '流程对比', description: '比较同一流程的历史版本与关系差异。', types: ['PROCESS'], diff: true },
  { key: 'maturity', title: '成熟度评估', description: '按五个维度评估业务架构成熟度并跟踪短板。', collections: ['business-assessments'] },
  { key: 'issues', title: '问题台账', description: '汇总业务架构问题、责任人与整改状态。', collections: ['risks'] },
]
const entityViews: { key: EntityView; title: string }[] = [
  { key: 'ledger', title: '对象列表' },
  { key: 'crud', title: 'CRUD矩阵' },
]
const active = computed(() => {
  const requested = route.query.tab === 'crud' ? 'entity' : route.query.tab
  return tabs.find(tab => tab.key === requested) || tabs[0]
})
const entityView = computed<EntityView>(() => route.query.tab === 'crud' || (route.query.tab === 'entity' && route.query.view === 'crud') ? 'crud' : 'ledger')
function change(key: string) {
  void router.replace({ query: key === 'entity' ? { tab: 'entity', view: 'ledger' } : { tab: key } })
}
function changeEntityView(view: EntityView) {
  void router.replace({ query: { tab: 'entity', view } })
}
watch(() => route.fullPath, () => {
  if (route.query.tab === 'crud') void router.replace({ query: { ...route.query, tab: 'entity', view: 'crud' } })
  else if (route.query.tab === 'entity' && route.query.view !== 'ledger' && route.query.view !== 'crud') void router.replace({ query: { ...route.query, view: 'ledger' } })
}, { immediate: true })
</script>

<template>
  <header class="page-heading"><div><h1>业务架构</h1><p>以业务领域为顶层入口，管理流程、实体、产品、市场与能力，并沉淀模板和场景资产。</p></div></header>
  <div class="tabs module-tabs" aria-label="业务架构功能"><button v-for="tab in tabs" :key="tab.key" :aria-pressed="active.key === tab.key" @click="change(tab.key)">{{ tab.title }}</button></div>
  <div v-if="active.key === 'entity'" class="entity-views" role="tablist" aria-label="实体建模视图">
    <button v-for="view in entityViews" :key="view.key" type="button" role="tab" :aria-selected="entityView === view.key" :class="{ active: entityView === view.key }" @click="changeEntityView(view.key)">{{ view.title }}</button>
  </div>
  <CrudMatrix v-if="active.key === 'entity' && entityView === 'crud'" />
  <FeatureView v-else :key="active.key === 'entity' ? 'entity-ledger' : active.key" :title="active.title" :description="active.description" domain="BUSINESS" :types="active.types ? [...active.types] : []" :collections="active.collections ? [...active.collections] : []" :graph="!!active.graph" :diff="!!active.diff" :new-type="active.types?.[0] || ''" />
</template>

<style scoped>
.entity-views { display: inline-flex; align-self: flex-start; gap: 2px; padding: 3px; border: 1px solid var(--line); border-radius: 10px; background: #f2f4f7; }
.entity-views button { border: 0; background: transparent; padding: 5px 16px; border-radius: 7px; font-size: 13px; line-height: 1.45; color: var(--muted); cursor: pointer; }
.entity-views button:hover { color: var(--ink); }
.entity-views button.active { background: var(--surface); color: var(--action); font-weight: 600; box-shadow: 0 1px 2px rgba(16, 24, 40, .1); }
</style>
