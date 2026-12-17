<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import FeatureView from '../FeatureView.vue'
import CapabilityBinding from '../CapabilityBinding.vue'
import DomainDataEntry from '../DomainDataEntry.vue'
import Operations from '../Operations.vue'
import ITAnalysis from './ITAnalysis.vue'
import { domainLabels, label } from '../ui'
import { domainTypes, type Collection } from '../fields'
import { titles } from '../navigation'
import type { Domain } from '../api'

type ITDomain = Exclude<Domain, 'BUSINESS'>
interface Feature {
  description: string
  types?: string[]
  collection?: Collection
  analysis?: 'graph' | 'lineage' | 'review'
  link?: [string, string]
}
const apps = ['SYSTEM', 'SERVICE', 'COMPONENT']
const models = ['CONCEPT', 'LOGICAL_MODEL', 'TABLE', 'FIELD']
const baseline: [string, string] = ['/governance?tab=baselines', '历史基线与对比']
const features: Record<ITDomain, Record<number, Feature>> = {
  APPLICATION: {
    410: { description: '核对业务能力的承载系统，选择应用提交能力绑定变更。', analysis: 'review' },
    415: { description: '检索系统、服务和组件，查看厂商、投产时间、信创状态及版本历史。', types: apps },
    422: { description: '查看应用、服务和组件的直接关联。拖动仅调整当前布局，修改关系需发起变更。', types: apps, analysis: 'graph' },
    427: { description: '选择应用查看直接入向和出向关系。依赖强度以已登记信息为准。', types: apps, analysis: 'graph' },
    432: { description: '比较应用属性和关联版本，或进入历史基线核对整批发布内容。', types: apps, link: baseline },
    437: { description: '从应用出发逐层检查跨域关联，关联范围供变更评审参考。', types: apps, analysis: 'graph', link: ['/simulation', '运行影响仿真'] },
    442: { description: '登记迁移策略、替代资产和计划日期，跟踪迁移或退役任务。', collection: 'app-migrations' },
    447: { description: '按已登记关系双向追溯需求、业务能力和承载应用。', types: ['REQUIREMENT', 'SYSTEM', 'SERVICE'], analysis: 'graph' },
    452: { description: '查看系统分类与密级，按应用登记业务、安全、运维和覆盖评分。', types: ['SYSTEM'], collection: 'app-assessments' },
    457: { description: '筛选由多个系统共同支撑的能力，核实后登记冗余评估。', analysis: 'review', collection: 'app-assessments' },
    462: { description: '核对责任人、关系覆盖及信创适配情况。尚无统一成熟度分级规则。', analysis: 'review', collection: 'app-assessments' },
  },
  DATA: {
    469: { description: '核对概念、逻辑模型、表和字段关联。业务实体与数据资产可在数据映射中维护。', types: models, analysis: 'graph' },
    476: { description: '按类型检索数据资产，查看来源、引用标准、字段及 DDL。', types: domainTypes.DATA },
    481: { description: '查看数据集、表、视图及指标的已登记流转关系，未接入自动采集。', types: ['DATASET', 'TABLE', 'VIEW', 'METRIC'], analysis: 'graph' },
    486: { description: '按物理表名筛选重名表，结合系统和 Schema 复核。缺少访问频次与存储成本数据。', types: ['TABLE'], analysis: 'review' },
    491: { description: '维护标准版本、业务定义、数据类型和值域，对照字段引用。', collection: 'data-standards', types: ['FIELD'] },
    496: { description: '从字段、表或指标出发，按方向与层级追溯已登记的上下游关系。', analysis: 'lineage' },
    501: { description: '筛选表与字段的密级，定位未标注资产后发起变更。', types: ['TABLE', 'FIELD'], analysis: 'review' },
    506: { description: '按完整性、唯一性等维度维护校验规则与阈值，跟踪执行记录。', collection: 'data-quality' },
    511: { description: '选择同一模型或物理资产的两个版本，核对属性和关系差异。', types: domainTypes.DATA, link: baseline },
    516: { description: '从资产详情发起变更、追溯生效基线，进入工单查看审批记录。', types: domainTypes.DATA, link: ['/governance?tab=changes', '变更工单'] },
  },
  TECHNOLOGY: {
    523: { description: '管理组件和中间件的厂商、产品版本、环境与维保信息。', types: ['COMPONENT', 'MIDDLEWARE'] },
    530: { description: '查看服务器、网络、存储、数据库与应用间的部署关系。', types: domainTypes.TECHNOLOGY, analysis: 'graph' },
    535: { description: '按维保日期筛查到期资产及缺失信息，结合厂商支持情况复核。', types: domainTypes.TECHNOLOGY, analysis: 'review' },
    540: { description: '按组件规划目标版本、里程碑、目标日期和关联项目。', collection: 'tech-roadmaps' },
    545: { description: '登记目标信创平台、待测版本及测试计划，适配结果需以测试证据为准。', collection: 'tech-compatibility', types: ['SERVER', 'DATABASE', 'MIDDLEWARE', 'COMPONENT'] },
    550: { description: '按组件维护授权、支持、基础设施与运营费用，记录币种及成本期间。', collection: 'tech-costs' },
    555: { description: '按组件版本与目标平台跟踪兼容预检，尚未接入自动冲突规则库。', collection: 'tech-compatibility' },
    560: { description: '核查软硬件状态、责任人和维保日期，通过版本历史追溯变动。', types: domainTypes.TECHNOLOGY, analysis: 'review' },
    565: { description: '按位置检索机柜编号和容量。尚无机位占用明细。', types: ['RACK'], analysis: 'review' },
    570: { description: '在共享风险台账中登记并跟踪技术风险，列表包含其他领域的风险。', collection: 'risks' },
  },
  INTEGRATION: {
    577: { description: '维护接口协议、服务地址、调用方式、提供方和调用方。', types: ['INTERFACE'] },
    582: { description: '沿接口、报文和流程关系查看集成路径，通过资产变更维护重试和异常策略。', types: ['INTEGRATION_FLOW', 'INTERFACE', 'MESSAGE'], analysis: 'graph' },
    587: { description: '从接口和集成流程查看关联系统与调用方向。', types: ['INTERFACE', 'INTEGRATION_FLOW'], analysis: 'graph' },
    592: { description: '复核协议、调用方式和地址相同的接口。共享风险台账包含所有架构域。', analysis: 'review', collection: 'risks' },
    597: { description: '检查接口超时配置与调用双方，核查已登记异常。尚未接入实时流量和响应指标。', analysis: 'review', collection: 'interface-incidents' },
    602: { description: '维护模板协议、结构引用、版本和密级，对照报文资产。', collection: 'integration-templates', types: ['MESSAGE'] },
    607: { description: '按接口记录告警时间、严重度与症状，跟踪调查、解决和验证。', collection: 'interface-incidents' },
    612: { description: '输入目标响应时间，对照接口超时配置。尚无历史性能样本和压测执行服务，无法推算承载能力。', analysis: 'review' },
    617: { description: '核对来源与目标地区、备案引用、加密证据及有效期，跟踪审批。', collection: 'cross-border' },
    622: { description: '比对接口、报文和流程版本，追溯基线内的资产与关系变化。', types: domainTypes.INTEGRATION, link: baseline },
  },
}
const legacy: Record<ITDomain, Record<string, number>> = {
  APPLICATION: { capability: 410, ledger: 415, dependency: 427, baseline: 432, retire: 442, maturity: 462 },
  DATA: { model: 469, lineage: 496, standard: 491, classification: 501, version: 511 },
  TECHNOLOGY: { deploy: 530, lifecycle: 560, xinchuang: 545, cost: 550, risk: 570 },
  INTEGRATION: { interface: 577, monitor: 597, template: 602, cross: 617, baseline: 622 },
}
const route = useRoute(), router = useRouter()
const domain = computed(() => Object.hasOwn(features, String(route.query.domain)) ? route.query.domain as ITDomain : 'APPLICATION')
const tab = computed(() => Number(route.query.tab))
const active = computed(() => features[domain.value][tab.value])
const entry = computed(() => route.query.tab === 'entry')
const first = computed(() => Object.keys(features[domain.value])[0])
const ledgers = { APPLICATION: 415, DATA: 476, TECHNOLOGY: 523, INTEGRATION: 577 }
watch(() => [route.path, route.query.domain, route.query.tab, route.query.asset], () => {
  if (!/^\/it(?:-architecture)?\/?$/.test(route.path)) return
  if (route.path === '/it' && route.query.domain === domain.value && (entry.value || active.value)) return
  const key = String(route.query.tab)
  if (domain.value === 'DATA' && ['mapping', 'mappings'].includes(key)) {
    void router.replace({ path: '/er', query: { ...route.query, tab: 'mappings' } })
    return
  }
  const aliases = legacy[domain.value]
  const fallback = route.query.asset ? String(ledgers[domain.value]) : first.value
  const target = entry.value || active.value ? key : Object.hasOwn(aliases, key) ? String(aliases[key]) : fallback
  void router.replace({ path: '/it', query: { ...route.query, domain: domain.value, tab: target }, hash: route.hash })
}, { immediate: true })
</script>

<template>
  <header class="page-heading">
    <div><h1>{{ entry ? `${domainLabels[domain]}数据录入` : titles[Number(route.query.tab)] }}</h1><p>{{ active?.description }}</p></div>
    <div class="button-row">
      <RouterLink v-if="active?.link" class="button" :to="active.link[0]">{{ active.link[1] }}</RouterLink>
      <RouterLink v-if="domain === 'DATA'" class="button" to="/er?tab=mappings">数据映射</RouterLink>
      <RouterLink class="button" :to="{ path: '/it', query: { domain, tab: entry ? first : 'entry' } }">{{ entry ? domainLabels[domain] : '数据录入' }}</RouterLink>
    </div>
  </header>
  <DomainDataEntry v-if="entry" :key="domain" :domain="domain" />
  <div v-else-if="active" :key="`${domain}-${tab}-${route.query.asset || ''}`" class="it-content">
    <ITAnalysis v-if="active.analysis" :mode="active.analysis" :domain="domain" :tab="tab" :types="active.types || []" />
    <CapabilityBinding v-if="tab === 410" class="it-binding" />
    <Operations v-if="active.collection" :collection="active.collection" />
    <FeatureView v-if="active.types" :title="active.types.map(label).join('、')" :domain="domain" :types="active.types" :new-type="active.types[0]" :diff="[432, 511, 622].includes(tab)" />
  </div>
</template>

<style scoped>
.it-content { display: grid; gap: 16px; grid-template-columns: minmax(0, 1fr); }
/* 原组件的演示评分会写入评估台账，仅开放绑定操作。 */
.it-binding :deep(.binding-layout) { grid-template-columns: minmax(0, 1fr); }
.it-binding :deep(.binding-score), .it-binding :deep(.binding-actions button:last-child), .it-binding :deep(.panel-heading > div) { display: none; }
</style>
