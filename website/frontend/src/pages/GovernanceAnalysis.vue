<script setup lang="ts">
import { computed, ref } from 'vue'
import type { EChartsOption } from 'echarts'
import { sameId, user, type Asset, type RecordRow } from '../api'
import { label } from '../ui'
import Chart from '../Chart.vue'
import { api, errorText } from '../api'
import FilteredLedger from './FilteredLedger.vue'

const props = defineProps<{ mode: 'risks' | 'progress'; report?: boolean; records: RecordRow[]; changes: RecordRow[]; assets: Asset[] }>()
const dimension = ref('severity'), year = ref(''), quarter = ref('')
const showTask = ref(false), saving = ref(false), failure = ref(''), created = ref('')
const task = ref({ code: '', name: '', riskId: '', owner: '', correctiveAction: '', dueDate: '' })
function createTask(row: RecordRow) {
  task.value = { code: '', name: `${row.name || row.code}整改`, riskId: String(row.id), owner: String(row.data?.owner || ''), correctiveAction: '', dueDate: String(row.data?.dueDate || '') }
  failure.value = ''; created.value = ''; showTask.value = true
}
async function submitTask() {
  if (saving.value) return
  saving.value = true; failure.value = ''
  try {
    const { code, name, ...data } = task.value
    const result = await api<RecordRow>('/operations/remediations', { method: 'POST', body: { code, name, description: '', data } })
    created.value = result.code || code; showTask.value = false
  } catch (error) { failure.value = errorText(error) } finally { saving.value = false }
}
const today = new Date().toLocaleDateString('sv-SE')
const types: Record<string, string> = { SECURITY: '安全', COMPLIANCE: '合规', REDUNDANCY: '冗余', OBSOLESCENCE: '老旧', AVAILABILITY: '可用性', OTHER: '其他' }
const assets = computed(() => new Map(props.assets.map(row => [String(row.id), row])))
const asset = (row: RecordRow) => assets.value.get(String(row.data?.assetId))
const riskType = (row: RecordRow) => types[String(row.data?.riskType)] || label(row.data?.riskType)
const overdue = (row: RecordRow) => row.status !== 'CLOSED' && !!row.data?.dueDate && String(row.data.dueDate) < today
const risks = computed(() => [...props.records].sort((a,b) => Number(overdue(b)) - Number(overdue(a)) || String(a.data?.dueDate || 'z').localeCompare(String(b.data?.dueDate || 'z'))))
function riskMetrics(rows: RecordRow[]) {
  const open = rows.filter(row => row.status !== 'CLOSED')
  const closed = rows.length - open.length
  return props.report ? { 存量未关闭: open.length, 已关闭: closed, 关闭率: rate(closed, rows.length), 逾期: open.filter(overdue).length }
    : { 重大: count(open, 'CRITICAL'), 高风险: count(open, 'HIGH'), 中风险: count(open, 'MEDIUM'), 低风险: count(open, 'LOW'), 逾期: open.filter(overdue).length }
}
function count(rows: RecordRow[], key: string) { return rows.filter(row => row.data?.severity === key).length }
function riskChart(rows: RecordRow[]): EChartsOption {
  const counts = new Map<string, number>()
  for (const row of rows) {
    const key = dimension.value === 'riskType' ? riskType(row) : dimension.value === 'domain' ? label(asset(row)?.domain) : label(row.data?.[dimension.value])
    counts.set(key, (counts.get(key) || 0) + 1)
  }
  return { tooltip: { trigger: 'item' }, toolbox: { feature: { saveAsImage: {} } }, series: [{ type: 'pie', radius: ['35%', '70%'], data: Array.from(counts, ([name, value]) => ({ name, value })) }] }
}
const rate = (n: number, total: number) => total ? `${(100*n/total).toFixed(1)}%` : '—'
const years = computed(() => [...new Set(props.records.flatMap(row => [row.data?.plannedStart, row.data?.plannedEnd]).filter(Boolean).map(date => String(date).slice(0, 4)))].sort())
const projects = computed(() => props.records.map(row => {
  const start = String(row.data?.plannedStart || ''), end = String(row.data?.plannedEnd || '')
  const linked = props.changes.filter(change => sameId(change.projectId, row.id))
  const late = !!end && end < today && !['CLOSED', 'TERMINATED'].includes(String(row.status))
  return { ...row, start, end, late, released: rate(linked.filter(change => change.status === 'RELEASED').length, linked.length) }
}).filter(row => {
  if (!year.value) return true
  const month = quarter.value ? (Number(quarter.value) - 1) * 3 : 0
  const first = `${year.value}-${String(month+1).padStart(2,'0')}-01`
  const last = `${year.value}-${String(quarter.value ? month+3 : 12).padStart(2,'0')}-31`
  return (row.start || row.end) <= last && (row.end || row.start) >= first
}).sort((a,b) => Number(b.late)-Number(a.late) || a.start.localeCompare(b.start)))
type Project = typeof projects.value[number]
function projectMetrics(rows: Project[]) {
  const closed = rows.filter(row => row.status === 'CLOSED').length
  return { 项目数: rows.length, 已竣工: closed, 竣工率: rate(closed, rows.filter(row => row.status !== 'TERMINATED').length), 逾期未竣工: rows.filter(row => row.late).length }
}
function schedule(rows: Project[]): EChartsOption {
  const dated = rows.filter(row => row.start && row.end)
  const first = dated.reduce((min, row) => Math.min(min, Date.parse(row.start)), Infinity)
  const day = 86400000
  return { grid: { left: 130, right: 48, bottom: 40, top: 20 }, toolbox: { feature: { saveAsImage: {} } }, tooltip: { formatter: params => { const row = dated[(Array.isArray(params) ? params[0] : params).dataIndex]; return `${row.start} — ${row.end}` } },
    xAxis: { type: 'value', minInterval: day, axisLabel: { formatter: value => new Date(first + value).toISOString().slice(0,10), hideOverlap: true } },
    yAxis: { type: 'category', inverse: true, axisLabel: { width: 118, overflow: 'truncate' }, data: dated.map(row => row.name || String(row.id)) },
    series: [{ type: 'bar', stack: 'plan', silent: true, itemStyle: { color: 'transparent' }, data: dated.map(row => Date.parse(row.start)-first) },
      { type: 'bar', stack: 'plan', barMaxWidth: 16, data: dated.map(row => ({ value: Date.parse(row.end)-Date.parse(row.start)+day, itemStyle: { color: row.late ? '#ce4039' : '#c00000' } })) }] }
}
function domains(rows: Project[]) {
  const groups = new Map<string, Project[]>()
  for (const row of rows) {
    const key = String(row.data?.businessDomain || '未填写')
    if (!groups.has(key)) groups.set(key, [])
    groups.get(key)!.push(row)
  }
  return Array.from(groups, ([name, items]) => ({ name, ...projectMetrics(items) }))
}
</script>

<template>
  <template v-if="mode === 'risks'">
    <p v-if="created" role="status">已创建整改工单 {{ created }}。<RouterLink class="link" to="/governance?tab=remediations">查看整改台账</RouterLink></p>
    <FilteredLedger :title="report ? '风险分布与处置情况' : '风险预警台账'" :rows="risks" :columns="['风险','等级','类型','架构域','关联资产','责任人','截止日期','时限','状态','说明']" :filters="['等级','类型','架构域','状态','时限']" date="截止日期"
      :cells="row => [row.name, label(row.data?.severity), riskType(row), label(asset(row)?.domain), asset(row)?.name || row.data?.assetId, row.data?.owner, row.data?.dueDate, overdue(row) ? '逾期' : row.status === 'CLOSED' ? '已关闭' : row.data?.dueDate ? '未逾期' : '未设置', row.status === 'MITIGATING' ? '处置中' : label(row.status), row.description]">
      <template #default="{ filtered }">
        <div class="metrics"><div v-for="(value, key) in riskMetrics(filtered)" :key="key" class="metric"><span>{{ key }}</span><strong>{{ value }}</strong></div></div>
        <template v-if="report"><div class="card-head"><p>按截止日期筛选。台账未提供创建时间，无法统计当日新增。</p><select v-model="dimension" aria-label="风险分布维度"><option value="severity">等级</option><option value="riskType">类型</option><option value="domain">架构域</option><option value="owner">责任人</option></select></div><Chart v-if="filtered.length" :option="riskChart(filtered)" label="风险分布" /></template>
      </template>
      <template #cell="{ row, column, value }">
        <span v-if="column === '等级'" class="chip" :class="['CRITICAL','HIGH'].includes(String(row.data?.severity)) ? 'chip-danger' : row.data?.severity === 'MEDIUM' ? 'chip-warning' : 'chip-info'">{{ value }}</span>
        <RouterLink v-else-if="column === '关联资产' && asset(row)" class="link" :to="{path: asset(row)?.domain === 'BUSINESS' ? '/business' : '/it', query: {asset: asset(row)?.id, domain: asset(row)?.domain}}">{{ value }}</RouterLink>
        <strong v-else-if="value === '逾期'" class="inline-error">逾期</strong><template v-else>{{ value }}</template>
      </template>
      <template #action="{ row }"><button v-if="row.status !== 'CLOSED' && ['ADMIN','DESIGNER'].includes(user?.role || '')" class="link" @click="createTask(row)">发起整改</button><RouterLink v-else class="link" to="/governance?tab=risks">风险台账</RouterLink></template>
    </FilteredLedger>
    <el-dialog v-model="showTask" title="发起整改工单" :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving">
      <form class="task-form" @submit.prevent="submitTask">
        <p>关联风险编号 {{ task.riskId }}</p>
        <label>工单编码<input v-model.trim="task.code" required></label><label>工单名称<input v-model.trim="task.name" required></label>
        <label>责任人<input v-model.trim="task.owner" required></label><label>截止日期<input v-model="task.dueDate" type="date" required></label>
        <label>整改措施<textarea v-model.trim="task.correctiveAction" required /></label>
        <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
        <div class="dialog-actions"><button class="button" type="button" :disabled="saving" @click="showTask = false">取消</button><button class="button primary" :disabled="saving">提交整改</button></div>
      </form>
    </el-dialog>
  </template>
  <template v-else>
    <div class="button-row"><select v-model="year" aria-label="计划年份" @change="quarter = ''"><option value="">全部年份</option><option v-for="item in years" :key="item">{{ item }}</option></select><select v-model="quarter" :disabled="!year" aria-label="计划季度"><option value="">全年</option><option v-for="q in 4" :key="q" :value="String(q)">第 {{ q }} 季度</option></select></div>
    <FilteredLedger :title="report ? '建设项目进度分析' : '建设计划与逾期跟踪'" :rows="projects" :columns="['项目','业务域','阶段','计划开始','计划完成','进度提示','关联变更发布率']" :filters="['业务域','阶段','进度提示']" date="计划完成" :cells="row => [row.name,row.data?.businessDomain,label(row.status),row.start,row.end,row.late ? '逾期未竣工' : '—',row.released]">
      <template #default="{ filtered }">
        <div class="metrics"><div v-for="(value,key) in projectMetrics(filtered)" :key="key" class="metric"><span>{{ key }}</span><strong>{{ value }}</strong></div></div>
        <p class="padded muted">竣工率排除已终止项目。甘特图仅展示起止日期齐全的计划，红色表示逾期未竣工。暂无任务实际完成比例。</p>
        <Chart v-if="filtered.some(row => row.start && row.end)" :height="`${Math.max(190, filtered.length * 28 + 60)}px`" :option="schedule(filtered)" label="项目计划甘特图" />
        <div v-for="item in domains(filtered)" :key="item.name" class="todo-row"><strong>{{ item.name }}</strong><span class="grow">共 {{ item.项目数 }} 项 · 竣工 {{ item.已竣工 }} · 逾期 {{ item.逾期未竣工 }}</span><progress v-if="item.竣工率 !== '—'" max="100" :value="parseFloat(item.竣工率)" />{{ item.竣工率 }}</div>
      </template>
      <template #action="{ row }"><RouterLink class="link" :to="{path:'/projects',query:{project:row.id}}">项目详情</RouterLink></template>
    </FilteredLedger>
  </template>
</template>

<style scoped>
.task-form, .task-form label { display: grid; gap: 10px; }
.task-form textarea { min-height: 90px; }
</style>
