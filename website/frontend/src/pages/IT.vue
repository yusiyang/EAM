<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Boxes, Database, Plug, Server } from 'lucide-vue-next'
import FeatureView from '../FeatureView.vue'
import CapabilityBinding from '../CapabilityBinding.vue'
import { domainLabels } from '../ui'
import type { Domain } from '../api'
import type { Collection } from '../fields'

const route = useRoute(), router = useRouter()
const domains: { key: Domain; label: string; icon: unknown; description: string }[] = [
  { key: 'APPLICATION', label: '应用架构', icon: Boxes, description: '管理应用系统、服务与组件，追踪业务能力承载和应用依赖。' },
  { key: 'DATA', label: '数据架构', icon: Database, description: '管理业务概念、逻辑模型与物理数据，追踪标准、血缘与质量。' },
  { key: 'TECHNOLOGY', label: '技术架构', icon: Server, description: '管理技术组件、基础设施与部署关系，跟踪信创、成本与生命周期。' },
  { key: 'INTEGRATION', label: '集成架构', icon: Plug, description: '管理接口、报文与集成流程，追踪调用链路、异常与跨境合规。' },
]
const tabsByDomain: Partial<Record<Domain, { key: string; title: string; description: string; types?: string[]; collections?: string[]; graph?: boolean; diff?: boolean }[]>> = {
  APPLICATION: [
    { key: 'capability', title: '能力与需求', description: '业务能力目录、需求与承载应用关联。', types: ['REQUIREMENT', 'SYSTEM', 'SERVICE'], graph: true },
    { key: 'ledger', title: '应用台账与拓扑', description: '应用系统全生命周期台账及调用拓扑。', types: ['SYSTEM', 'SERVICE', 'COMPONENT'], graph: true },
    { key: 'dependency', title: '依赖与影响', description: '基于当前基线分析上下游依赖和变更影响。', graph: true },
    { key: 'baseline', title: '基线与版本', description: '应用基线归档与版本差异比较。', types: ['SYSTEM', 'SERVICE'], diff: true },
    { key: 'retire', title: '退役与冗余', description: '应用迁移、退役和冗余治理。', collections: ['app-migrations', 'app-assessments'] },
    { key: 'maturity', title: '评级与成熟度', description: '应用分级、评级与架构成熟度评估。', collections: ['app-assessments'] },
  ],
  DATA: [
    { key: 'model', title: '三层模型与台账', description: '业务概念、逻辑模型、物理表与字段台账。', types: ['CONCEPT', 'LOGICAL_MODEL', 'TABLE', 'SCHEMA', 'FIELD', 'VIEW', 'DATASET', 'METRIC'], graph: true },
    { key: 'lineage', title: '血缘与流转', description: '字段级血缘和数据流转拓扑。', graph: true },
    { key: 'standard', title: '标准与质量', description: '数据标准、字典和质量问题治理。', collections: ['data-standards', 'data-quality'] },
    { key: 'classification', title: '分级与瘦身', description: '数据分级分类、冗余与冷数据治理。', types: ['TABLE', 'VIEW'], graph: true },
    { key: 'version', title: '版本与变更', description: '数据模型版本差异与变更追溯。', types: ['LOGICAL_MODEL', 'TABLE'], diff: true },
  ],
  TECHNOLOGY: [
    { key: 'deploy', title: '组件与部署', description: '技术组件、服务器、网络、存储与部署拓扑。', types: ['SERVER', 'MIDDLEWARE', 'NETWORK', 'STORAGE', 'DATABASE', 'COMPONENT', 'RACK'], graph: true },
    { key: 'lifecycle', title: '生命周期与老旧', description: '软硬件生命周期、老旧资产与退役风险。', types: ['SERVER', 'MIDDLEWARE', 'DATABASE'], graph: true },
    { key: 'xinchuang', title: '信创与兼容', description: '信创适配评估与组件兼容性校验。', collections: ['tech-compatibility'] },
    { key: 'cost', title: '成本与路线', description: '软硬件成本台账与中长期技术路线。', collections: ['tech-costs', 'tech-roadmaps'] },
    { key: 'risk', title: '机柜与风险', description: '机柜机位资源与技术风险台账。', types: ['RACK'], collections: ['risks'] },
  ],
  INTEGRATION: [
    { key: 'interface', title: '接口与流程', description: '接口资产、报文与端到端集成流程。', types: ['INTERFACE', 'MESSAGE', 'INTEGRATION_FLOW'], graph: true },
    { key: 'monitor', title: '拓扑与监控', description: '集成拓扑全景与接口运行异常。', graph: true, collections: ['interface-incidents'] },
    { key: 'template', title: '模板与异常', description: '报文标准模板、接口异常与故障复盘。', collections: ['integration-templates', 'interface-incidents'] },
    { key: 'cross', title: '性能与跨境', description: '链路性能评估与跨境集成合规。', collections: ['cross-border'] },
    { key: 'baseline', title: '版本与基线', description: '集成架构版本差异与基线归档。', types: ['INTERFACE', 'INTEGRATION_FLOW'], diff: true },
  ],
}
const domain = computed<Domain>(() => (route.query.domain as Domain) || 'APPLICATION')
const currentDomain = computed(() => domains.find(item => item.key === domain.value) || domains[0])
const tabs = computed(() => tabsByDomain[domain.value] || [])
const active = computed(() => tabs.value.find(tab => tab.key === route.query.tab) || tabs.value[0])
function setDomain(key: Domain) { void router.push({ query: { domain: key } }) }
function change(key: string) { void router.replace({ query: { domain: domain.value, tab: key } }) }
watch(domain, () => { if (!tabs.value.some(tab => tab.key === route.query.tab)) void router.replace({ query: { domain: domain.value } }) })
</script>

<template>
  <header class="page-heading"><div><h1>{{ currentDomain.label }}</h1><p>{{ currentDomain.description }}</p></div></header>
  <div class="segmented domain-switch" aria-label="IT 架构域">
    <button v-for="item in domains" :key="item.key" :aria-pressed="domain === item.key" @click="setDomain(item.key)"><component :is="item.icon" :size="16" />{{ item.label }}</button>
  </div>
  <div class="tabs module-tabs" aria-label="架构功能"><button v-for="tab in tabs" :key="tab.key" :aria-pressed="active?.key === tab.key" @click="change(tab.key)">{{ tab.title }}</button></div>
  <CapabilityBinding v-if="domain === 'APPLICATION' && active?.key === 'capability'" />
  <FeatureView v-else-if="active" :key="`${domain}-${active.key}`" :title="active.title" :description="active.description" :domain="domain" :types="active.types || []" :collections="(active.collections || []) as Collection[]" :graph="!!active.graph" :diff="!!active.diff" :new-type="active.types?.[0] || ''" />
</template>
