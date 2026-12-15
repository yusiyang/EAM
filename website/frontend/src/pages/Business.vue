<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import FeatureView from '../FeatureView.vue'
import type { Collection } from '../fields'

interface Tab { key: string; title: string; description: string; types?: string[]; collections?: Collection[]; graph?: boolean; diff?: boolean }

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
const active = computed(() => tabs.find(tab => tab.key === route.query.tab) || tabs[0])
function change(key: string) { void router.replace({ query: { tab: key } }) }
</script>

<template>
  <header class="page-heading"><div><h1>业务架构</h1><p>以业务领域为顶层入口，管理流程、实体、产品、市场与能力，并沉淀模板和场景资产。</p></div></header>
  <div class="tabs module-tabs" aria-label="业务架构功能"><button v-for="tab in tabs" :key="tab.key" :aria-pressed="active.key === tab.key" @click="change(tab.key)">{{ tab.title }}</button></div>
  <FeatureView :key="active.key" :title="active.title" :description="active.description" domain="BUSINESS" :types="active.types ? [...active.types] : []" :collections="active.collections ? [...active.collections] : []" :graph="!!active.graph" :diff="!!active.diff" :new-type="active.types?.[0] || ''" />
</template>
