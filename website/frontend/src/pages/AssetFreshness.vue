<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, errorText, segment, user, type Asset } from '../api'
import { domainLabels, matches, time, useResource } from '../ui'
interface Warning { assetId:string; version:number; created:string; state:string; assignedName?:string }
const tasks=useResource<{tasks:Warning[];days:number}>({tasks:[],days:90})
const warnings=computed(()=>new Map(tasks.data.value.tasks.filter((t:Warning & {kind?:string})=>t.kind==='STALE' && t.state!=='DONE').map(t=>[String(t.assetId),t])))
const busy=ref(false), error=ref('')
async function refresh() {await tasks.load(()=>api('/governance/monitor/tasks'))}
onMounted(async()=>{await refresh();period.value=tasks.data.value.days})
async function dispatch(asset:Asset) {
  busy.value=true; error.value=''
  try {await api('/governance/monitor/stale/'+segment(asset.id),{method:'POST'});await refresh()}
  catch(e){error.value=errorText(e)} finally{busy.value=false}
}

const props = defineProps<{ assets: Asset[] }>()
defineEmits<{ locate: [asset: Asset]; refresh: [] }>()
const period = ref(90), owner = ref(''), domain = ref(''), state = ref('due'), search = ref('')
const today = ref(Date.now())
const day = 86400000
function localDay(timestamp: number) {
  const date = new Date(timestamp)
  return Date.UTC(date.getFullYear(), date.getMonth(), date.getDate())
}
const format = (timestamp: number) => new Date(timestamp).toISOString().slice(0, 10)
const responsible = (asset: Asset) => String(asset.attributes?.owner ?? '').trim() || '未指定'
const owners = computed(() => [...new Set(props.assets.map(responsible))].sort())
const rows = computed(() => {
  const now = localDay(today.value)
  return props.assets.filter(a => (!owner.value || responsible(a) === owner.value) && (!domain.value || a.domain === domain.value) && matches([a.name,a.code],search.value)).map(asset => {
    const timestamp = Date.parse(String(asset.updatedAt ?? ''))
    const date = Number.isFinite(timestamp) ? localDay(timestamp) : null
    const due = date == null ? null : date + period.value * day
    const status = due == null ? 'unknown' : due <= now ? 'due' : 'current'
    return { asset, date, due, status, overdue: due == null ? 0 : (now - due) / day }
  }).sort((a,b) => (a.due ?? Infinity) - (b.due ?? Infinity))
})
const visible = computed(() => rows.value.filter(r => !state.value || state.value === r.status))
</script>

<template>
  <div class="panel-heading">
    <div><h2>资产保鲜</h2><p>从当前生效版本创建日计算，满 {{ period }} 天进入待复核。维护后需发布新版本。</p></div>
    <button class="button" @click="today = Date.now(); refresh(); $emit('refresh')">刷新版本日期</button>
  </div>
  <div class="filter">
    <input v-model="search" placeholder="搜索资产名称或编码" aria-label="搜索保鲜资产">
    <select v-model="domain" aria-label="架构域"><option value="">全部架构域</option><option v-for="(name, id) in domainLabels" :key="id" :value="id">{{ name }}</option></select>
    <select v-model="owner" aria-label="责任人"><option value="">全部责任人</option><option v-for="name in owners" :key="name">{{ name }}</option></select>
    <label>试算周期（自动预警 {{ tasks.data.value.days }} 天）<select v-model="period" aria-label="复核周期"><option v-for="n in Array.from(new Set([30,60,90,180,365,tasks.data.value.days])).sort((a,b)=>a-b)" :key="n" :value="n">{{ n }} 天</option></select></label>
    <select v-model="state" aria-label="复核状态">
      <option value="due">待复核 ({{ rows.filter(r => r.status === 'due').length }})</option>
      <option value="current">周期内</option><option value="unknown">日期未知</option><option value="">全部状态</option>
    </select>
  </div>
  <p v-if="rows.some(r => r.date == null)" class="hint" role="status">{{ rows.filter(r => r.date == null).length }} 项缺少当前版本日期或读取失败，未计入待复核。可筛选“日期未知”或刷新重试。</p>
  <p v-if="error || tasks.error.value" class="feedback danger" role="alert">{{ error || tasks.error.value }}</p>
  <div class="table-scroll"><table><thead><tr><th>资产 / 编码</th><th>架构域</th><th>责任人</th><th>预警时间 / 整改</th><th>版本日期</th><th>复核日期</th><th>状态</th><th>操作</th></tr></thead>
    <tbody><tr v-for="row in visible" :key="row.asset.id">
      <td>{{ row.asset.name }}<small>{{ row.asset.code }}</small></td><td>{{ domainLabels[row.asset.domain] }}</td><td>{{ responsible(row.asset) }}</td>
      <td><RouterLink v-if="warnings.has(String(row.asset.id))" class="link" to="/governance?tab=remediations">{{ time(warnings.get(String(row.asset.id))?.created) }}<small>{{ warnings.get(String(row.asset.id))?.assignedName || '待分派' }}</small></RouterLink>
        <button v-else-if="['ADMIN','REVIEWER'].includes(user?.role || '') && Date.parse(String(row.asset.updatedAt))+tasks.data.value.days*day<=today" class="link" :disabled="busy || tasks.busy.value || !!tasks.error.value" @click="dispatch(row.asset)">派发整改</button><span v-else>—</span></td>
      <td>{{ row.date == null ? '—' : format(row.date) }}<small>v{{ row.asset.version }}</small></td><td>{{ row.due == null ? '—' : format(row.due) }}</td>
      <td><span class="chip" :class="{ 'chip-warning': row.status === 'due' }">{{ row.date === undefined ? '读取中' : row.date === null ? '日期未知' : row.overdue > 0 ? `逾期 ${row.overdue} 天` : row.overdue === 0 ? '今日到期' : '周期内' }}</span></td>
      <td><div class="button-row"><button class="link" @click="$emit('locate', row.asset)">定位拓扑</button><RouterLink v-if="user?.role === 'ADMIN' || user?.role === 'DESIGNER'" class="link" :to="{ query: { new: '1', asset: row.asset.id } }">发起维护</RouterLink></div></td>
    </tr></tbody>
  </table></div>
  <p v-if="!visible.length" class="hint">没有符合条件的资产</p>
</template>

<style scoped>
.hint { padding: 0 16px 12px; color: var(--muted); }
</style>
