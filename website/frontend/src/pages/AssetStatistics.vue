<script setup lang="ts">
import { computed, ref } from 'vue'
import type { EChartsOption } from 'echarts'
import type { Asset, RecordRow } from '../api'
import { domainLabels, label } from '../ui'
import FilteredLedger from './FilteredLedger.vue'
import Chart from '../Chart.vue'
import ReportLibrary from './ReportLibrary.vue'

const props = defineProps<{ mode: string; assets: Asset[]; risks: RecordRow[]; records: RecordRow[] }>()
const dimension = ref(props.mode === 'regions' ? 'region' : 'domain')
const byAsset = computed(() => {
  const map = new Map<string, RecordRow[]>()
  for (const risk of props.risks) {
    if (risk.status === 'CLOSED' || !risk.data?.assetId) continue
    const key = String(risk.data.assetId)
    if (!map.has(key)) map.set(key, [])
    map.get(key)!.push(risk)
  }
  return map
})
function attribute(row: Asset, ...keys: string[]) {
  for (const key of keys) {
    const value = row.attributes?.[key]
    if (typeof value === 'string' && value.trim()) return value.trim()
  }
  return '未标注'
}
const rows = computed(() => props.assets.map(asset => {
  const open = byAsset.value.get(String(asset.id)) || []
  const status = attribute(asset, 'complianceStatus', '合规状态')
  return { asset, domain: domainLabels[asset.domain] || asset.domain, type: label(asset.type), org: String(asset.orgId),
    business: attribute(asset,'businessDomain','所属业务域','业务域'), system: attribute(asset,'systemType','应用系统类型','系统类型'),
    region: attribute(asset,'region','所属区域','区域'), branch: attribute(asset,'branchName','分支机构','所属机构'),
    compliance: ['合规','COMPLIANT'].includes(status) ? '合规' : ['不合规','NON_COMPLIANT'].includes(status) ? '不合规' : '未判定',
    high: open.filter(item => ['HIGH','CRITICAL'].includes(String(item.data?.severity))).length, open: open.length, violations: open.filter(item => item.data?.riskType === 'COMPLIANCE').length }
}).sort((a,b) => b.high - a.high || b.open - a.open))
type Row = typeof rows.value[number]
const dimensions = { domain: '架构域', type: '资产类型', business: '业务域', system: '系统类型', org: '机构编号', branch: '分支机构', region: '区域' }
const columns = computed(() => ['资产','架构域','资产类型','业务域','系统类型','机构编号','分支机构','区域','状态','合规状态','未关闭风险','高及重大风险','未关闭合规风险','更新时间'])
function cells(row: Row) {
  return [row.asset.name, row.domain, row.type, row.business, row.system, row.org, row.branch, row.region, label(row.asset.status), row.compliance, row.open, row.high, row.violations, row.asset.updatedAt]
}
function metrics(items: Row[]) {
  const pass = items.filter(row => row.compliance === '合规').length
  const failed = items.filter(row => row.compliance === '不合规').length
  if (props.mode === 'compliance') return { 合规: pass, 不合规: failed, 未判定: items.length-pass-failed, 已判定合规率: pass+failed ? `${(100*pass/(pass+failed)).toFixed(1)}%` : '—' }
  return { 资产数: items.length, 关联开放风险的资产: items.filter(row => row.open).length, 涉及高及重大风险的资产: items.filter(row => row.high).length, 有合规结论的资产: pass+failed }
}
function chart(items: Row[]): EChartsOption {
  const map = new Map<string, Row[]>()
  for (const item of items) {
    const key = item[dimension.value as keyof typeof dimensions]
    if (!map.has(key)) map.set(key, [])
    map.get(key)!.push(item)
  }
  const groups = [...map.entries()].sort((a,b) => b[1].length-a[1].length)
  const sets = props.mode === 'compliance' ? ['合规','不合规','未判定'] : ['关联开放风险','无关联开放风险']
  return { tooltip: { trigger: 'axis' }, toolbox: { feature: { saveAsImage: {} } }, legend: {}, grid: { left: 56, right: 24, bottom: 64 },
    xAxis: { type: 'category', data: groups.map(([key]) => key), axisLabel: { rotate: 20, width: 110, overflow: 'truncate' } }, yAxis: { type: 'value', minInterval: 1 },
    series: sets.map((name,i) => ({ name, type: 'bar', stack: 'assets', barMaxWidth: 40, data: groups.map(([,list]) => list.filter(row => props.mode === 'compliance' ? row.compliance === name : Boolean(row.open) === (i === 0)).length) })) }
}
const notes: Record<string,string> = {
  health: '健康度按资产、业务域和全域汇总，缺少观测的指标不计入权重。',
  dimensions: '按当前基线的资产属性汇总。业务域、系统类型和分支机构缺失时单列为未标注。',
  regions: '仅使用资产明确标注的区域。跨境接口备案单独列示，不能推断机构所属区域或区域变更量。',
  compliance: '仅统计资产明确标注的合规结论。未判定资产不计入合规率，巡检任务状态不代表合规结论。',
  summary: '统计当前生效资产，日期按资产更新时间筛选。',
}
</script>

<template>
  <p class="muted">{{ notes[mode] }}</p>
  <ReportLibrary v-if="mode === 'health'" health />
  <FilteredLedger v-else title="资产分类统计" :rows="rows" :columns="columns" :cells="cells" :filters="['架构域','资产类型','业务域','系统类型','机构编号','分支机构','区域','合规状态']" date="更新时间" :preset="mode">
    <template #default="{ filtered }">
      <section class="metrics"><div v-for="(value,key) in metrics(filtered)" :key="key" class="metric"><span>{{ key }}</span><strong>{{ value }}</strong></div></section>
      <div class="card-head"><h2>资产分布</h2><select v-model="dimension" aria-label="统计维度"><option v-for="(name,key) in dimensions" :key="key" :value="key">{{ name }}</option></select></div>
      <Chart v-if="filtered.length" :option="chart(filtered)" label="资产分类分布" />
    </template>
    <template #cell="{ column, value, row }"><strong v-if="column === '高及重大风险' && row.high" class="inline-error">{{ value }}</strong><template v-else>{{ value }}</template></template>
    <template #action="{ row }"><RouterLink class="link" :to="{path: row.asset.domain === 'BUSINESS' ? '/business' : '/it',query:{domain:row.asset.domain, asset:row.asset.id}}">资产详情</RouterLink> <RouterLink v-if="row.open" class="link" to="/governance?tab=risks">风险治理</RouterLink></template>
  </FilteredLedger>
  <FilteredLedger v-if="mode === 'compliance'" title="合规巡检任务" :rows="records" :columns="['任务','范围','架构域','规则版本','状态','更新时间']" :filters="['范围','状态']" :cells="row => [row.name, label(row.data?.scope), label(row.data?.domain), row.data?.ruleSetVersion, label(row.status),row.updatedAt]" />
  <FilteredLedger v-if="mode === 'regions'" title="跨境接口备案" :rows="records" :columns="['名称','接口编号','来源区域','目的区域','状态','更新时间']" :filters="['来源区域','目的区域','状态']" :cells="row => [row.name,row.data?.interfaceId,row.data?.sourceRegion,row.data?.destinationRegion,label(row.status),row.updatedAt]" />
</template>
