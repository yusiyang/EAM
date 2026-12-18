<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import type { EChartsOption } from 'echarts'
import { api, errorText, sameId, segment, user, type Asset, type RecordRow, type GraphData, type Edge } from '../api'
import { label, time } from '../ui'
import Chart from '../Chart.vue'
import FilteredLedger from './FilteredLedger.vue'
import { allRows, feed } from './riskFeed'

const props = defineProps<{ records: RecordRow[]; assets: Asset[]; report?: boolean }>()
const emit = defineEmits<{ changed: [] }>()
const edit = computed(() => ['ADMIN','DESIGNER'].includes(user.value?.role || ''))
const review = computed(() => ['ADMIN','REVIEWER'].includes(user.value?.role || ''))
const rows = ref<RecordRow[]>([]), selected = ref<string[]>([]), dimension = ref('等级')
watch(() => props.records, value => { rows.value = [...value] }, { immediate: true })
watch(feed, value => {
  if (!value || props.report || saving.value) return
  const current = new Map(rows.value.map(r => [String(r.id),r]))
  rows.value = value.map(r => {
    const local = current.get(String(r.id))
    return local && (local.revision ?? 0) > (r.revision ?? 0) ? local : r
  })
})
const assets = computed(() => new Map(props.assets.map(a => [String(a.id), a])))
const projects = ref<RecordRow[]>([]), projectError = ref('')
if (props.records.some(r => r.data?.projectId)) allRows('/projects').then(v => { projects.value = v }).catch(e => { projectError.value = errorText(e) })
const guidance: Record<string, [string,string]> = {
  SECURITY: ['安全','核查涉密分级与授权清单，撤销超范围权限，复核访问日志并留存核验凭证。'],
  COMPLIANCE: ['合规','对照现行架构规范和数据标准定位冲突，修订模型或字段映射，重新执行合规检查。'],
  REDUNDANCY: ['冗余','比对应用能力与使用范围，确认保留系统，迁移依赖和数据后申请下线重复应用。'],
  OBSOLESCENCE: ['老旧','核对软硬件版本与停服日期，制定替换和回退计划，完成兼容性及回归验证。'],
  AVAILABILITY: ['可用性','核对接口调用链、错误日志和超时配置，修复异常后验证上下游可用性。'],
  OTHER: ['其他','确认影响范围和责任人，记录根因、整改措施及复测结果，提交核验。'],
}
function enrich(row: RecordRow) {
  const d = row.data || {}, asset = assets.value.get(String(d.assetId))
  const department = asset?.attributes?.ownerDepartment || asset?.attributes?.department || projects.value.find(p => sameId(p.id,d.projectId))?.data?.department
  const [kind, advice] = guidance[String(d.riskType)] || [label(d.riskType), guidance.OTHER[1]]
  const due = String(d.dueDate || ''), closed = row.status === 'CLOSED'
  const days = (Date.parse(due) - Date.parse(new Date().toLocaleDateString('sv-SE'))) / 86400000
  const late = !closed && days < 0
  const remaining = closed ? '已关闭' : !due ? '未设置' : late ? `逾期 ${-days} 天` : days ? `剩余 ${days} 天` : '今日到期'
  const level = ['CRITICAL','HIGH'].includes(String(d.severity)) ? '高' : d.severity === 'MEDIUM' ? '中' : d.severity === 'LOW' ? '低' : '未分级'
  return { ...row, key: String(row.id), asset, department, kind, advice, due, closed, late, remaining, level,
    deadline: closed ? '已关闭' : late ? '逾期' : due ? '未逾期' : '未设置', domain: label(asset?.domain) }
}
type Risk = ReturnType<typeof enrich>
const risks = computed(() => rows.value.map(enrich).sort((a,b) => Number(b.late)-Number(a.late) || (a.due || 'z').localeCompare(b.due || 'z')))
const columns = ['风险','等级','类型','架构域','关联资产','责任部门','责任人','截止日期','剩余时限','状态','时限','编码','说明','整改建议']
const cells = (r: Risk) => [r.name,r.level,r.kind,r.domain,r.asset?.name || r.data?.assetId,r.department,r.data?.owner,r.due,r.remaining,r.status === 'MITIGATING' ? '处置中' : label(r.status),r.deadline,r.code,r.description,r.advice]
function metrics(items: Risk[]) {
  const open = items.filter(r => !r.closed), closed = items.length - open.length
  const count = (level: string) => open.filter(r => r.level === level).length
  return { 风险总量: items.length, '高风险（含重大）': count('高'), 中风险: count('中'), 低风险: count('低'), 超期未整改: open.filter(r => r.late).length,
    ...(props.report ? { 存量未关闭: open.length, 已关闭: closed, 关闭率: items.length ? `${(closed*100/items.length).toFixed(1)}%` : '—' } : {}) }
}
function distribution(items: Risk[]): EChartsOption {
  const counts = new Map<string,number>()
  for (const item of items) {
    const name = String(cells(item)[columns.indexOf(dimension.value)] || '未填写')
    counts.set(name, (counts.get(name) || 0)+1)
  }
  return { tooltip: { renderMode: 'richText' }, toolbox: { feature: { saveAsImage: {} } }, series: [{ type: 'pie', radius: ['35%','70%'], data: Array.from(counts, ([name,value]) => ({ name,value })) }] }
}
const picked = (items: Risk[]) => items.filter(r => !r.closed && selected.value.includes(r.key))
const dialog = ref(false), closing = ref(false), saving = ref(false), results = ref<string[]>([])
const form = ref({ owner:'', due:'', action:'', code:'', name:'', proof:'', comment:'' })
const batch = ref<Risk[]>([])
function begin(items: Risk[], close = false) {
  if (!items.length) return
  batch.value = items
  closing.value = close
  const first = items[0], single = items.length === 1
  form.value = { owner: single ? String(first.data?.owner || '') : '', due: single ? first.due : '', action: single ? first.advice : '', code:'', name: single ? `${first.name || first.code}整改` : '', proof:'', comment:'' }
  dialog.value = true
}
async function transition(r: Risk, action: 'mitigate'|'close', comment: string) {
  const revision = r.revision
  if (revision == null) throw new Error('缺少修订号，请刷新台账。')
  const evidence = action === 'close' ? { verificationRef: form.value.proof } : {}
  const updated = await api<RecordRow>(`/operations/risks/${segment(r.id)}/actions`, { method:'POST', revision, body:{ revision, action, comment, evidence } })
  rows.value = rows.value.map(item => sameId(item.id,r.id) ? updated : item)
}
async function submit() {
  if (saving.value) return
  saving.value = true
  results.value = []
  const f = { ...form.value }, failed: string[] = []
  let changed = false
  try {
    for (const [i,r] of batch.value.entries()) {
      let created = ''
      try {
        if (closing.value) await transition(r,'close',f.comment)
        else {
          const code = batch.value.length === 1 ? f.code : `${f.code}-${i+1}`
          const name = f.name || `${r.name || r.code}整改`
          const data = { riskId:r.key, owner:f.owner, dueDate:f.due, correctiveAction:f.action || r.advice }
          const task = await api<RecordRow>('/operations/remediations',{ method:'POST', body:{ code,name,description:'',data } })
          created = task.code || code
          changed = true
          if (r.status === 'OPEN') await transition(r,'mitigate',`已下发整改工单 ${created}`)
        }
        changed = true
        results.value.push(`${r.code} · ${created ? `已创建工单 ${created}` : '已销项'}`)
      } catch (e) {
        if (!created) failed.push(r.key)
        results.value.push(`${r.code} · ${created ? `工单 ${created} 已创建，风险状态更新失败，请勿重复下发` : '提交失败'} · ${errorText(e)}`)
      }
    }
  } finally {
    selected.value = failed
    saving.value = false
    dialog.value = false
    if (changed) emit('changed')
  }
}
const detail = ref<Risk>(), showDetail = ref(false), loading = ref(false), errors = ref<string[]>([])
const history = ref<RecordRow[]>([]), tasks = ref<RecordRow[]>([]), links = ref<string[]>([])
function impact(graph: GraphData, root: string) {
  const names = new Map(graph.nodes.map(n => [String(n.id), n.name]))
  const adjacent = new Map<string,Edge[]>()
  for (const edge of graph.edges) for (const id of [edge.sourceId,edge.targetId].map(String)) {
    if (!adjacent.has(id)) adjacent.set(id,[])
    adjacent.get(id)!.push(edge)
  }
  const queue = [root], visited = new Set(queue), seen = new Set<string>(), lines: string[] = []
  for (const key of queue) for (const edge of adjacent.get(key) || []) {
    if (seen.has(String(edge.id))) continue
    seen.add(String(edge.id))
    const from = String(edge.sourceId), to = String(edge.targetId), next = key === from ? to : from
    lines.push(`${names.get(from) || from} — ${label(edge.type)} → ${names.get(to) || to}`)
    if (!visited.has(next)) { visited.add(next); queue.push(next) }
  }
  return lines
}
let ticket = 0
async function inspect(r: Risk) {
  const current = ++ticket
  detail.value = r; showDetail.value = true; loading.value = true
  links.value = []; tasks.value = []; history.value = []; errors.value = []
  const events: RecordRow[] = []
  async function audit(path: string, item: RecordRow) {
    const log = await allRows(`/operations/${path}/${segment(item.id)}/audit`)
    events.push(...log.map(entry => ({...entry, code:item.code})))
  }
  const jobs = await Promise.allSettled([
    audit('risks',r),
    allRows('/operations/remediations').then(async list => {
      const linked = list.filter(t => sameId(t.data?.riskId,r.id))
      if (current === ticket) tasks.value = linked
      for (const t of linked) await audit('remediations',t)
    }),
    r.data?.assetId ? api<GraphData>('/modeling/graph?compact=true').then(graph => { if (current === ticket) links.value = impact(graph,String(r.data?.assetId)) }) : undefined,
  ])
  if (current !== ticket) return
  history.value = events.sort((a,b) => Date.parse(String(a.occurredAt))-Date.parse(String(b.occurredAt)))
  jobs.forEach((job,i) => { if (job.status === 'rejected') errors.value.push(`${['风险记录','工单记录','影响链路'][i]}加载失败 · ${errorText(job.reason)}`) })
  loading.value = false
}
const route = useRoute()
watch(() => route.query.risk, id => {
  const selectedRisk = risks.value.find(r => r.key === id)
  if (selectedRisk) void inspect(selectedRisk)
}, { immediate:true })
</script>

<template>
  <p v-if="projectError" role="alert">项目责任部门加载失败 · {{ projectError }}</p>
  <div v-if="results.length" class="padded feedback" role="status"><RouterLink class="link" to="/governance?tab=remediations">查看整改台账</RouterLink><p v-for="msg in results" :key="msg">{{ msg }}</p></div>
  <FilteredLedger class="risk-ledger" :title="report ? '风险分布与处置情况' : '风险预警台账'" :rows="risks" :columns="columns" :cells="cells" :filters="['等级','类型','架构域','责任部门','责任人','状态','时限']" date="截止日期">
    <template #default="{ filtered }">
      <div class="metrics"><div v-for="(value,key) in metrics(filtered)" :key="key" class="metric"><span>{{ key }}</span><strong>{{ value }}</strong></div></div>
      <div class="button-row padded"><span class="muted">等级统计仅计未关闭风险 · 按截止日期筛选</span>
        <template v-if="edit || review">
          <button class="button" @click="selected = filtered.filter(r => !r.closed).map(r => r.key)">全选筛选结果</button><button class="button" @click="selected = []">清空</button>已选 {{ picked(filtered).length }} 项
          <button v-if="edit" class="button primary" :disabled="!picked(filtered).length" @click="begin(picked(filtered))">批量整改</button>
          <button v-if="review" class="button" :disabled="!picked(filtered).length" @click="begin(picked(filtered),true)">批量销项</button>
        </template>
        <select v-if="report" v-model="dimension" aria-label="风险分布维度"><option v-for="d in ['等级','类型','架构域','责任人','责任部门']" :key="d">{{ d }}</option></select>
      </div>
      <Chart v-if="report && filtered.length" :option="distribution(filtered)" label="风险分布" />
    </template>
    <template #cell="{ row, column, value }">
      <template v-if="column === '风险'"><input v-if="!row.closed && (edit || review)" v-model="selected" type="checkbox" :value="row.key" :aria-label="`选择 ${row.name}`"><button class="link" :class="{ late:row.late }" @click="inspect(row)">{{ value }}</button></template>
      <span v-else-if="column === '等级'" class="chip" :class="row.level === '高' ? 'chip-danger' : row.level === '中' ? 'chip-warning' : 'chip-info'">{{ value }}{{ row.data?.severity === 'CRITICAL' ? '（重大）' : '' }}</span>
      <RouterLink v-else-if="column === '关联资产' && row.asset" class="link" :to="{path:row.asset.domain === 'BUSINESS' ? '/business':'/it', query:{asset:row.asset.id,domain:row.asset.domain}}">{{ value }}</RouterLink>
      <strong v-else-if="column === '剩余时限' && row.late" class="inline-error">{{ value }}</strong><template v-else>{{ value }}</template>
    </template>
    <template #action="{ row }"><button class="link" @click="inspect(row)">查看关联资产</button>
      <button v-if="edit && !row.closed" class="link" @click="begin([row])">发起整改工单</button>
      <button v-if="review && !row.closed" class="link" @click="begin([row],true)">销项</button>
      <RouterLink v-if="row.closed || !edit" class="link" to="/governance?tab=risks">风险台账</RouterLink>
    </template>
  </FilteredLedger>
  <el-dialog v-model="dialog" :title="`${closing ? '核验销项' : '发起整改工单'} · ${batch.length} 项`" :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving">
    <form @submit.prevent="submit"><fieldset :disabled="saving">
      <div class="feedback"><p v-for="(r,i) in batch" :key="r.key">{{ r.code }} · {{ r.name }} {{ !closing && batch.length > 1 ? `→ ${form.code}-${i+1}` : '' }}</p></div>
      <template v-if="closing"><p>关联整改工单须全部关闭。以下核验凭证和意见适用于所选全部风险。</p>
        <label>核验凭证编号<input v-model.trim="form.proof" required maxlength="128" pattern="[a-zA-Z0-9][a-zA-Z0-9._:/@\-]{0,127}"></label>
        <label>核验意见<textarea v-model.trim="form.comment" required maxlength="2000" /></label>
      </template>
      <template v-else>
        <label>{{ batch.length > 1 ? '工单编码前缀' : '工单编码' }}<input v-model.trim="form.code" required pattern="[A-Za-z0-9][A-Za-z0-9._\-]*" :maxlength="batch.length > 1 ? 63-String(batch.length).length : 64"></label>
        <label v-if="batch.length === 1">工单名称<input v-model.trim="form.name" required></label>
        <label>责任人<input v-model.trim="form.owner" required></label><label>截止日期<input v-model="form.due" required type="date"></label>
        <label>整改措施<textarea v-model.trim="form.action" :required="batch.length === 1" placeholder="留空按每条风险的建议分别下发" /></label>
      </template>
      <div class="dialog-actions"><button type="button" class="button" @click="dialog=false">取消</button><button class="button primary">{{ saving ? '提交中…' : closing ? '确认销项' : '提交整改' }}</button></div>
    </fieldset></form>
  </el-dialog>
  <el-dialog v-model="showDetail" :title="detail?.name || '风险详情'">
    <template v-if="detail">
      <RouterLink v-if="detail.asset" class="link" :to="{path:detail.asset.domain === 'BUSINESS' ? '/business':'/it',query:{asset:detail.asset.id,domain:detail.asset.domain}}">{{ detail.asset.name }}</RouterLink>
      <span v-else>{{ detail.data?.assetId || '未关联资产' }}</span> · {{ detail.department || '未登记部门' }} · {{ detail.data?.owner }} · {{ detail.remaining }}
      <p>{{ detail.description }} · 来源 {{ detail.data?.sourceRef || '未登记' }}</p><h3>整改建议</h3><p>{{ detail.advice }}</p>
      <button v-if="edit && !detail.closed" class="link" @click="showDetail=false; begin([detail])">发起整改工单</button>
      <p v-if="loading">正在加载关联记录…</p><p v-for="msg in errors" :key="msg" role="alert">{{ msg }}</p>
      <h3>潜在影响链路 · 双向追溯已登记关系</h3><div class="feedback"><p v-for="(line,i) in links" :key="i">{{ line }}</p><p v-if="!loading && !links.length && !errors.length">暂无关联链路</p></div>
      <RouterLink class="link" to="/governance?tab=remediations">整改工单 · {{ tasks.length }}</RouterLink><p v-for="t in tasks" :key="t.id">{{ t.code }} · {{ label(t.status) }} · {{ t.data?.owner }} · {{ t.data?.dueDate }} · {{ t.data?.correctiveAction }}</p>
      <h3>识别与处置记录</h3><p v-for="entry in history" :key="entry.id">{{ time(entry.occurredAt) }} · {{ entry.code }} · {{ entry.actorName }} · {{ label(entry.action) }} {{ entry.comment }} {{ entry.evidence }}</p>
    </template>
  </el-dialog>
</template>

<style scoped>
fieldset, fieldset label { display:grid; gap:10px; border:none; min-width:0 }
textarea { min-height:90px }
.feedback { max-height:230px; overflow:auto; overflow-wrap:anywhere }
.button-row { flex-wrap:wrap }
.risk-ledger :deep(tr:has(.late) td) { background:#fff1ed }
.risk-ledger :deep(td:last-child), .risk-ledger :deep(th:last-child) { position:sticky; right:0; background:white; min-width:115px }
.risk-ledger :deep(td:not(:last-child)) { min-width:95px }
.risk-ledger :deep(td:nth-last-child(2)) { min-width:220px }
.risk-ledger :deep(td:last-child .link) { display:block; margin:4px 0 }
</style>
