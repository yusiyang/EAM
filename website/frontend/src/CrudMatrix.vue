<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch, type CSSProperties } from 'vue'
import { Download, Search } from 'lucide-vue-next'
import ResourceState from './ResourceState.vue'
import ModelBar from './ModelBar.vue'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
import { matches } from './ui'
import { api, errorText, isData, user, type Asset } from './api'
import { draft } from './businessModel'
import { fetchEntityCrudWorkspace } from './entityModel'
import { useRouter } from 'vue-router'
const router=useRouter()
const props = withDefaults(defineProps<{ baseline?: string; historical?: boolean; refreshKey?: number }>(), {
  baseline: '',
  historical: false,
  refreshKey: 0,
})
const editTask=ref(''),editEntity=ref(''),editOps=ref<string[]>([]),saving=ref(false),saveError=ref('')
const editable=computed(()=>!props.historical&&['ADMIN','DESIGNER'].includes(user.value?.role||''))
const editorOpen=ref(false)
watch([editTask,editEntity],()=>{editOps.value=[...(fixture.value?.cells.find(c=>c.entity===editEntity.value&&c.task===editTask.value)?.ops||'')]})
async function saveCell(){
  if(!editable.value||!editTask.value||!editEntity.value||saving.value)return
  saving.value=true;saveError.value=''
  try{
    const task=await api<Asset>(`/modeling/assets/${editTask.value}`)
    const prev=task.attributes.entityCrud
    if(prev!=null&&!isData(prev))throw new Error('已有 CRU 数据格式不兼容，已保留原数据。')
    const normalizeOps=(value:unknown)=>typeof value==='string'?ops.filter(o=>value.includes(o.code)).map(o=>o.code).join(''):value
    const entityCrud=Object.fromEntries(Object.entries(isData(prev)?prev:{}).map(([id,value])=>[id,normalizeOps(value)]))
    entityCrud[editEntity.value]=normalizeOps(ops.filter(o=>editOps.value.includes(o.code)).map(o=>o.code).join(''))
    const d=await draft(task.type,task.code,task.name,{...task.attributes,entityCrud},task)
    await router.push({path:'/modeling',query:{draft:String(d.id)}})
  }catch(e){saveError.value=errorText(e)}finally{saving.value=false}
}

interface CrudEntity { id: string; code: string; name: string; object: string; core: boolean }
interface CrudTask { key: string; id: string; code: string; name: string; orderNo: string; activity: string; domain: string; role: string; mode: string }
interface CrudCell { entity: string; task: string; ops: string }
interface CrudStats { sourcePairs: number; matchedPairs: number; unmatchedPairs: number; unmatchedEntities: string[]; opCounts: Record<string, number> }
interface CrudFixture { generatedAt: string; baseline: string; source: string; stats: CrudStats; entities: CrudEntity[]; tasks: CrudTask[]; cells: CrudCell[] }
interface OpMeta { code: string; name: string; meaning: string }

const ops: OpMeta[] = [
  { code: 'C', name: '创建', meaning: '创建（新增实体记录）' },
  { code: 'R', name: '读取', meaning: '读取（查询或引用实体数据）' },
  { code: 'U', name: '更新', meaning: '更新（变更实体记录）' },
]
const opMeta = Object.fromEntries(ops.map(op => [op.code, op])) as Record<string, OpMeta>

const fixture = shallowRef<CrudFixture | null>(null)
const busy = ref(true), error = ref('')
const crudMetrics = computed(() => fixture.value ? [
  { value: fixture.value.entities.length, label: '实体' },
  { value: fixture.value.tasks.length, label: '任务' },
  { value: fixture.value.cells.length, label: '对接标记' },
] : [
  { value: '…', label: '实体' },
  { value: '…', label: '任务' },
  { value: '…', label: '对接标记' },
])
const domain = ref(''), activity = ref(''), entityQuery = ref(''), taskQuery = ref('')
const allowed = ref<string[]>(['C', 'R', 'U'])
const hideEmpty = ref(true)
const detail = ref<{ entity: CrudEntity; task: CrudTask; ops: string[] }>()

const entityById = computed(() => new Map((fixture.value?.entities ?? []).map(item => [item.id, item])))
const taskByKey = computed(() => new Map((fixture.value?.tasks ?? []).map(item => [item.key, item])))
const domains = computed(() => {
  const stats = new Map<string, { name: string; tasks: number; marks: number; entities: Set<string> }>()
  for (const task of fixture.value?.tasks ?? []) {
    const stat = stats.get(task.domain) ?? { name: task.domain, tasks: 0, marks: 0, entities: new Set<string>() }
    stat.tasks++
    stats.set(task.domain, stat)
  }
  for (const cell of fixture.value?.cells ?? []) {
    const stat = stats.get(taskByKey.value.get(cell.task)?.domain ?? '')
    if (stat) { stat.marks += cell.ops.length; stat.entities.add(cell.entity) }
  }
  return [...stats.values()].map(stat => ({ name: stat.name, tasks: stat.tasks, marks: stat.marks, rows: stat.entities.size }))
    .sort((a, b) => b.marks - a.marks || b.tasks - a.tasks || a.name.localeCompare(b.name, 'zh'))
})
const suggestedDomain = computed(() => {
  const list = domains.value
  if (!list.length) return ''
  const compact = list.filter(item => item.marks > 0 && item.tasks <= 60 && item.rows > 0 && item.rows <= 20)
  const withMarks = list.filter(item => item.marks > 0)
  const pool = compact.length ? compact : withMarks.length ? withMarks : list
  return pool.reduce((best, item) => item.marks > best.marks || (item.marks === best.marks && item.tasks < best.tasks) ? item : best).name
})

const orderCompare = (a: string, b: string) => a.localeCompare(b, 'zh', { numeric: true, sensitivity: 'base' })
const taskActivity = (task: Pick<CrudTask, 'activity'>) => task.activity || '未归属活动'
const domainTasks = computed(() => (fixture.value?.tasks ?? [])
  .filter(task => task.domain === domain.value)
  .sort((a, b) => orderCompare(a.orderNo, b.orderNo) || orderCompare(a.name, b.name) || a.key.localeCompare(b.key)))
const activities = computed(() => {
  const names: string[] = []
  for (const task of domainTasks.value) {
    const name = taskActivity(task)
    if (!names.includes(name)) names.push(name)
  }
  return names
})
const domainSelectOptions = computed<ModelSelectOption[]>(() =>
  domains.value.map((item) => ({ value: item.name, label: item.name })),
)
const activitySelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: domain.value ? '全部活动' : '请先选择业务领域', disabled: !domain.value },
  ...activities.value.map((name) => ({ value: name, label: name })),
])
const editTaskSelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '选择任务' },
  ...(fixture.value?.tasks ?? []).map((task) => ({
    value: task.key,
    label: `${task.domain} · ${task.name} · ${task.code}`,
  })),
])
const editEntitySelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '选择实体' },
  ...(fixture.value?.entities ?? []).map((entity) => ({ value: entity.id, label: `${entity.name} · ${entity.code}` })),
])

const opSet = computed(() => new Set(allowed.value))
const activityOrder = computed(() => new Map(activities.value.map((name, index) => [name, index])))
const scopeTasks = computed(() => {
  const list = domainTasks.value.filter(task => (!activity.value || taskActivity(task) === activity.value)
    && matches([task.name, task.code, task.orderNo, taskActivity(task), task.role], taskQuery.value))
  if (!activity.value) {
    const order = activityOrder.value
    list.sort((a, b) => (order.get(taskActivity(a)) ?? 0) - (order.get(taskActivity(b)) ?? 0))
  }
  return list
})
const scopeTaskKeys = computed(() => new Set(scopeTasks.value.map(task => task.key)))
const scopedCells = computed(() => {
  const cells: { entity: CrudEntity; task: CrudTask; ops: string[] }[] = []
  for (const cell of fixture.value?.cells ?? []) {
    if (!scopeTaskKeys.value.has(cell.task)) continue
    const list = [...cell.ops].filter(op => opSet.value.has(op))
    if (!list.length) continue
    const entity = entityById.value.get(cell.entity), task = taskByKey.value.get(cell.task)
    if (entity && task) cells.push({ entity, task, ops: list })
  }
  return cells
})
const allEntities = computed(() => (fixture.value?.entities ?? [])
  .filter(entity => matches([entity.name, entity.code, entity.object], entityQuery.value))
  .sort((a, b) => a.object.localeCompare(b.object, 'zh') || a.name.localeCompare(b.name, 'zh') || a.id.localeCompare(b.id)))
const scopedEntityIds = computed(() => new Set(scopedCells.value.map(cell => cell.entity.id)))
const rows = computed(() => hideEmpty.value
  ? allEntities.value.filter(entity => scopedEntityIds.value.has(entity.id))
  : allEntities.value)
const cols = computed(() => {
  const rowIds = new Set(rows.value.map(row => row.id))
  const used = new Set(scopedCells.value.filter(cell => rowIds.has(cell.entity.id)).map(cell => cell.task.key))
  return hideEmpty.value ? scopeTasks.value.filter(task => used.has(task.key)) : scopeTasks.value
})
const columnGroups = computed(() => {
  const groups: { key: string; name: string; tasks: CrudTask[] }[] = []
  for (const task of cols.value) {
    const name = taskActivity(task)
    const last = groups[groups.length - 1]
    if (last && last.name === name) last.tasks.push(task)
    else groups.push({ key: `${name}|${groups.length}`, name, tasks: [task] })
  }
  return groups
})
const groupStartKeys = computed(() => new Set(columnGroups.value.map(group => group.tasks[0].key)))
const showActivityRow = computed(() => !activity.value)
const markIndex = computed(() => {
  const map = new Map<string, string[]>()
  const rowIds = new Set(rows.value.map(row => row.id))
  const colKeys = new Set(cols.value.map(task => task.key))
  for (const cell of scopedCells.value) if (rowIds.has(cell.entity.id) && colKeys.has(cell.task.key)) map.set(`${cell.entity.id}\u0000${cell.task.key}`, cell.ops)
  return map
})
const visibleMarks = computed(() => [...markIndex.value.values()].reduce((sum, list) => sum + list.length, 0))
const emptyHint = computed(() => !allowed.value.length ? '请至少选择一种操作类型（C / R / U）。' : '当前筛选范围内没有 CRU 标记。')
const opsOf = (entityId: string, taskKey: string) => markIndex.value.get(`${entityId}\u0000${taskKey}`) ?? []
const opSummary = (list: string[]) => list.map(op => `${op} ${opMeta[op]?.name ?? ''}`).join('、')
const hoverCol = ref(''), hoverRow = ref('')
const hoverTask = computed(() => hoverCol.value ? taskByKey.value.get(hoverCol.value) : undefined)
const hoverEntity = computed(() => hoverRow.value ? entityById.value.get(hoverRow.value) : undefined)
function clearHover() { hoverCol.value = ''; hoverRow.value = '' }

const LABEL_ANGLE = 50 * Math.PI / 180
const FONT_MIN = 10, FONT_MAX = 14
let measureCtx: CanvasRenderingContext2D | null | undefined
let measureFamily = ''
function labelTextWidth(text: string, size: number) {
  if (measureCtx === undefined) {
    try { measureCtx = document.createElement('canvas').getContext('2d') } catch { measureCtx = null }
  }
  if (!measureCtx) return text.length * size
  if (!measureFamily) measureFamily = getComputedStyle(document.body).fontFamily || 'sans-serif'
  measureCtx.font = `500 ${size}px ${measureFamily}`
  return measureCtx.measureText(text).width
}
function layoutFor(size: number) {
  const colW = Math.round(size * 2.1)
  const rowH = Math.round(size * 2.2)
  const entityW = Math.round(size * 13.6)
  const labelMax = Math.round(size * 22.4)
  const activityH = showActivityRow.value ? Math.round(size * 2.3) : 0
  let longest = 0
  for (const task of cols.value) longest = Math.max(longest, labelTextWidth(task.name, size))
  const capped = Math.min(longest, labelMax)
  const headH = Math.max(Math.ceil(size * 5.6), Math.ceil(capped * Math.sin(LABEL_ANGLE) + size * Math.cos(LABEL_ANGLE) + 12))
  const tail = Math.max(0, capped * Math.cos(LABEL_ANGLE) - colW / 2 + 2)
  const width = entityW + cols.value.length * colW
  return { size, colW, rowH, entityW, labelMax, headH, activityH, width, totalW: width + tail, height: activityH + headH + rows.value.length * rowH }
}
const scrollRef = ref<HTMLElement | null>(null)
const availableWidth = ref(0), availableHeight = ref(0)
let viewportObserver: ResizeObserver | undefined
function measureViewport() {
  const el = scrollRef.value
  if (!el) return
  const scrollbar = Math.max(0, window.innerWidth - document.documentElement.clientWidth)
  availableWidth.value = el.clientWidth + scrollbar
  availableHeight.value = window.innerHeight - (el.getBoundingClientRect().top + window.scrollY) - 16
}
watch(scrollRef, el => {
  viewportObserver?.disconnect()
  if (!el) return
  measureViewport()
  viewportObserver = new ResizeObserver(measureViewport)
  viewportObserver.observe(el)
})
watch([rows, cols], () => { clearHover(); void nextTick(measureViewport) })
const fontSize = computed(() => {
  if (!cols.value.length || !rows.value.length || availableWidth.value <= 0) return FONT_MIN
  for (let size = FONT_MAX; size > FONT_MIN; size--) {
    const layout = layoutFor(size)
    if (layout.totalW <= availableWidth.value && layout.height <= availableHeight.value) return size
  }
  return FONT_MIN
})
const tableLayout = computed(() => layoutFor(fontSize.value))
const tableStyle = computed<CSSProperties>(() => {
  const layout = tableLayout.value
  return {
    '--crud-fs': `${layout.size}px`,
    '--crud-col-w': `${layout.colW}px`,
    '--crud-row-h': `${layout.rowH}px`,
    '--crud-entity-w': `${layout.entityW}px`,
    '--crud-label-max': `${layout.labelMax}px`,
    '--crud-head-h': `${layout.headH}px`,
    '--crud-activity-h': `${layout.activityH}px`,
  }
})

function toggleOp(code: string) {
  allowed.value = allowed.value.includes(code) ? allowed.value.filter(item => item !== code) : [...allowed.value, code]
}
function reset() {
  domain.value = suggestedDomain.value
  activity.value = ''; entityQuery.value = ''; taskQuery.value = ''; allowed.value = ['C', 'R', 'U']; hideEmpty.value = true; detail.value = undefined
}
watch(domain, () => { activity.value = ''; detail.value = undefined; clearHover() })

let loadSequence = 0
let loadAbort: AbortController | undefined
async function load() {
  const sequence = ++loadSequence
  loadAbort?.abort()
  const controller = new AbortController()
  loadAbort = controller
  busy.value = true; error.value = ''
  try {
    const [response, workspace] = await Promise.all([
      fetch(`${import.meta.env.BASE_URL}crud-matrix.json`, { cache: 'no-cache', signal: controller.signal }),
      fetchEntityCrudWorkspace(controller.signal, props.baseline),
    ])
    if (sequence !== loadSequence) return
    if (!response.ok) throw new Error(`加载 CRU 矩阵数据失败（${response.status}）`)
    const data = await response.json() as CrudFixture
    if (!Array.isArray(data.entities) || !Array.isArray(data.tasks) || !Array.isArray(data.cells)) throw new Error('CRU 矩阵数据格式不正确')
    const entities=workspace.entities.map(e=>({id:String(e.id),code:e.code,name:e.name,object:String(e.object||''),core:e.core===true}))
    const tasks=workspace.tasks.map(t=>({...t,id:String(t.id),key:String(t.key||t.id)}))
    const taskIds=new Set(tasks.map(t=>t.id)),entityIds=new Set(entities.map(e=>e.id))
    const taskCodeById=new Map(tasks.map(t=>[t.id,t.code]))
    const entityCodeById=new Map(entities.map(e=>[e.id,e.code]))
    const taskSource=new Map(data.tasks.filter(t=>taskCodeById.get(String(t.id))===t.code).map(t=>[t.key,String(t.id)]))
    const entitySource=new Set(data.entities.filter(e=>entityCodeById.get(String(e.id))===e.code).map(e=>String(e.id)))
    const actual=new Map<string,CrudCell>()
    function set(task:string,entity:string,value:string){
      const key=task+'|'+entity,marks=ops.filter(o=>value.includes(o.code)).map(o=>o.code).join('')
      if(marks)actual.set(key,{task,entity,ops:marks});else actual.delete(key)
    }
    for(const c of data.cells){const id=taskSource.get(c.task);if(id&&entitySource.has(c.entity))set(id,c.entity,c.ops)}
    for(const t of tasks){const mapping=t.crud;if(isData(mapping))for(const [id,value] of Object.entries(mapping))if(entityIds.has(id)&&typeof value==='string')set(t.id,id,value)}
    const cells=[...actual.values()],opCounts=Object.fromEntries(ops.map(o=>[o.code,cells.filter(c=>c.ops.includes(o.code)).length]))
    fixture.value={...data,tasks,entities,cells,stats:{...data.stats,opCounts}}
    if (!tasks.some(task => task.domain === domain.value)) domain.value = suggestedDomain.value
    detail.value = undefined
  } catch (failure) {
    if (sequence !== loadSequence || controller.signal.aborted) return
    error.value = failure instanceof TypeError ? '无法加载 CRU 矩阵数据文件，请检查网络后重试。' : failure instanceof Error ? failure.message : '加载 CRU 矩阵数据失败'
  } finally { if (sequence === loadSequence) busy.value = false }
}
onMounted(() => { window.addEventListener('resize', measureViewport); void load() })
watch(() => props.baseline, () => {
  domain.value = ''
  detail.value = undefined
  void load()
})
watch(() => props.refreshKey, () => { void load() })
onBeforeUnmount(() => {
  loadSequence++
  loadAbort?.abort()
  window.removeEventListener('resize', measureViewport)
  viewportObserver?.disconnect()
})

function csvCell(value: string) {
  const clean = String(value ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ')
  const safe = /^[\s\u200b-\u200f]*[=+@\-＝＋＠－]/u.test(clean) ? `'${clean}` : clean
  return `"${safe.replaceAll('"', '""')}"`
}
function exportCsv() {
  if (!rows.value.length || !cols.value.length) return
  const lines: string[] = []
  const add = (values: string[]) => lines.push(values.map(csvCell).join(','))
  add(['业务对象', '实体编码', '实体名称', '核心实体', '业务领域', '所属活动', '任务序号', '任务名称', '任务编码', '执行角色', '操作类型', '操作说明'])
  for (const row of rows.value) for (const task of cols.value) {
    const list = opsOf(row.id, task.key)
    if (!list.length) continue
    add([row.object, row.code, row.name, row.core ? '是' : '否', task.domain, task.activity, task.orderNo, task.name, task.code, task.role, list.join('/'), opSummary(list)])
  }
  const url = URL.createObjectURL(new Blob(['\ufeff', lines.join('\r\n')], { type: 'text/csv;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = url; link.download = `CRU矩阵-${domain.value}.csv`
  try { link.click() } finally { setTimeout(() => URL.revokeObjectURL(url), 1000) }
}
</script>

<template>
  <section class="feature-view">
    <ModelBar :metrics="crudMetrics" :readonly="historical">
      <template #actions>
        <button v-if="editable&&fixture" class="button" :disabled="busy" @click="editTask='';editEntity='';saveError='';editorOpen=true">维护任务权限草稿</button>
        <button class="button primary" :disabled="!rows.length || !cols.length" @click="exportCsv"><Download :size="14" />导出筛选 CSV</button>
      </template>
    </ModelBar>
    <slot name="subnav" />
    <ResourceState :busy="busy" :error="error" :empty="!fixture" message="暂无 CRU 矩阵数据" @retry="load">
      <template v-if="fixture">
        <section class="panel">
          <div class="filter crud-filters">
            <div class="crud-scope-filter" role="group" aria-label="先选择业务领域，再选择所属活动">
              <div class="crud-filter-field">
                <span class="crud-filter-label">业务领域</span>
                <span class="crud-filter-select is-domain">
                  <ModelSelect
                    variant="field"
                    :model-value="domain"
                    :options="domainSelectOptions"
                    placeholder="选择业务领域"
                    aria-label="业务领域"
                    @update:model-value="domain = String($event)"
                  />
                </span>
              </div>
              <span class="crud-filter-arrow" aria-hidden="true">›</span>
              <div class="crud-filter-field">
                <span class="crud-filter-label">所属活动</span>
                <span class="crud-filter-select is-activity">
                  <ModelSelect
                    variant="field"
                    :model-value="activity"
                    :options="activitySelectOptions"
                    :disabled="!domain"
                    aria-label="所属活动"
                    @update:model-value="activity = String($event)"
                  />
                </span>
              </div>
            </div>
            <div class="search"><Search :size="16" /><input v-model="entityQuery" type="search" aria-label="筛选业务实体" placeholder="搜索实体或业务对象"></div>
            <div class="search"><Search :size="16" /><input v-model="taskQuery" type="search" aria-label="筛选流程任务" placeholder="筛选任务或角色"></div>
            <div class="op-filter" role="group" aria-label="操作类型筛选">
              <button v-for="op in ops" :key="op.code" type="button" class="op-toggle" :aria-pressed="allowed.includes(op.code)" @click="toggleOp(op.code)">
                <span class="op" :class="`op-${op.code.toLowerCase()}`">{{ op.code }}</span>{{ op.name }}
              </button>
            </div>
            <button
              type="button"
              class="crud-empty-switch"
              role="switch"
              :aria-checked="hideEmpty"
              :title="hideEmpty ? '当前仅显示有 CRU 标记的行和列；点击显示全部行列' : '当前显示全部行列（含完全为空的行列）；点击仅显示有值的行列'"
              @click="hideEmpty = !hideEmpty"
            >
              <span class="crud-switch-track" aria-hidden="true"><span class="crud-switch-thumb" /></span>
              <span>隐藏空行 / 空列</span>
            </button>
            <button class="link" type="button" @click="reset">重置筛选</button>
          </div>
          <div class="crud-legend">
            <span v-for="op in ops" :key="op.code"><span class="legend-chip" :class="`fill-${op.code.toLowerCase()}`">{{ op.code }}</span>{{ op.name }}</span>
            <span v-if="hoverTask || hoverEntity" class="crud-hover" aria-live="polite">
              <span v-if="hoverTask" class="hover-pill"><b class="col">列</b><span class="hover-name">{{ hoverTask.name }}</span><small>{{ hoverTask.orderNo || '无序号' }} · {{ hoverTask.activity }}</small></span>
              <span v-if="hoverEntity" class="hover-pill"><b class="row">行</b><span class="hover-name">{{ hoverEntity.name }}</span><small>{{ hoverEntity.object }}{{ hoverEntity.core ? ' · 核心实体' : '' }}</small></span>
            </span>
            <span class="crud-sum">当前筛选：{{ rows.length }} 个实体 × {{ cols.length }} 个任务 · {{ visibleMarks }} 个标记</span>
          </div>
          <div v-if="rows.length && cols.length" ref="scrollRef" class="crud-scroll" :style="tableStyle">
            <table class="crud-table" @mouseleave="clearHover">
              <thead :class="{ 'has-hot': !!hoverCol }" @mouseenter="clearHover">
                <tr v-if="showActivityRow" class="activity-row">
                  <th class="activity-corner" scope="col">所属活动</th>
                  <th
                    v-for="group in columnGroups"
                    :key="group.key"
                    class="activity-head"
                    :colspan="group.tasks.length"
                    :title="group.name"
                    scope="colgroup"
                  ><span class="activity-label">{{ group.name }}</span></th>
                </tr>
                <tr>
                  <th class="entity-col corner-cell" scope="col">
                    <span class="corner-item corner-col">流程任务<small>{{ cols.length }} 个</small></span>
                    <span class="corner-item corner-row">业务实体<small>{{ rows.length }} 个</small></span>
                  </th>
                  <th v-for="task in cols" :key="task.key" class="task-head" :class="{ 'col-hot': hoverCol === task.key, 'group-start': showActivityRow && groupStartKeys.has(task.key) }" scope="col">
                    <span class="diag-label" :title="`${task.name}（${task.orderNo || '无序号'}）· ${task.activity}`">{{ task.name }}</span>
                  </th>
                </tr>
              </thead>
              <tbody :class="{ 'has-row-hot': !!hoverRow }">
                <tr v-for="row in rows" :key="row.id" :class="{ 'row-hot': hoverRow === row.id }">
                  <th scope="row" class="entity-col entity-cell" :title="`${row.name} · ${row.object}${row.core ? ' · 核心实体' : ''}`" @mouseenter="clearHover">
                    <span class="entity-name">{{ row.name }}</span>
                  </th>
                  <td v-for="task in cols" :key="task.key" class="crud-cell" :class="{ hit: opsOf(row.id, task.key).length, 'col-hot': hoverCol === task.key, 'group-start': showActivityRow && groupStartKeys.has(task.key) }" @mouseenter="hoverCol = task.key; hoverRow = row.id">
                    <button v-if="opsOf(row.id, task.key).length" type="button" class="cell-fill"
                      :aria-label="`${row.name} 在「${task.name}」中：${opSummary(opsOf(row.id, task.key))}`"
                      :title="`${row.name} × ${task.name}：${opSummary(opsOf(row.id, task.key))}`"
                      @click="detail = { entity: row, task, ops: opsOf(row.id, task.key) }">
                      <span v-for="op in opsOf(row.id, task.key)" :key="op" class="fill-seg" :class="`fill-${op.toLowerCase()}`">{{ op }}</span>
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else class="padded muted">{{ emptyHint }}</p>
        </section>
      </template>
    </ResourceState>
    <el-dialog v-model="editorOpen" title="维护任务与实体对接" class="workspace-dialog">
      <label class="field">流程任务<ModelSelect variant="field" :model-value="editTask" :options="editTaskSelectOptions" aria-label="流程任务" @update:model-value="editTask = String($event)" /></label>
      <label class="field">业务实体<ModelSelect variant="field" :model-value="editEntity" :options="editEntitySelectOptions" aria-label="业务实体" @update:model-value="editEntity = String($event)" /></label>
      <div class="button-row"><label v-for="o in ops" :key="o.code"><input v-model="editOps" type="checkbox" :value="o.code">{{o.name}}</label></div>
      <p class="muted">取消全部勾选会移除该任务对实体的标注，评审生效后更新矩阵。</p><p v-if="saveError" class="inline-error">{{saveError}}</p>
      <button class="button primary" :disabled="saving||!editTask||!editEntity" @click="saveCell">保存任务草稿并进入评审</button>
    </el-dialog>
    <el-dialog :model-value="!!detail" title="CRU 对接详情" class="workspace-dialog" @update:model-value="!$event && (detail = undefined)">
      <template v-if="detail">
        <dl class="crud-detail">
          <div><dt>流程任务</dt><dd><strong>{{ detail.task.name }}</strong><small>{{ detail.task.code }} · 序号 {{ detail.task.orderNo || '—' }}</small></dd></div>
          <div><dt>所属活动</dt><dd>{{ detail.task.activity }}<small>{{ detail.task.domain }} · {{ detail.task.mode || '未填写操作类型' }} · {{ detail.task.role || '未填写角色' }}</small></dd></div>
          <div><dt>业务实体</dt><dd><strong>{{ detail.entity.name }}</strong><small>{{ detail.entity.code }} · {{ detail.entity.object }}{{ detail.entity.core ? ' · 核心实体' : '' }}</small></dd></div>
          <div><dt>操作权限</dt><dd class="crud-detail-ops"><span v-for="op in detail.ops" :key="op" class="op" :class="`op-${op.toLowerCase()}`">{{ op }}</span><span>{{ detail.ops.map(op => opMeta[op]?.meaning || op).join('；') }}</span></dd></div>
        </dl>
        <div class="dialog-actions">
          <RouterLink class="button primary" :to="{ path: '/business', query: { tab: 'entity', view: 'ledger', asset: detail.entity.id } }" @click="detail = undefined">在实体模型中查看</RouterLink>
          <RouterLink class="button" :to="{ path: '/business', query: { tab: 'process', asset: detail.task.id } }" @click="detail = undefined">在流程模型中查看</RouterLink>
          <button class="button" type="button" @click="detail = undefined">关闭</button>
        </div>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.feature-view { display: grid; gap: 10px; }
.crud-topbar { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; min-height: 30px; }
.crud-stats { display: flex; align-items: center; flex-wrap: wrap; gap: 5px 9px; color: #6f8195; font-size: 12px; }
.crud-stats b { color: #21364d; font-size: 16px; font-variant-numeric: tabular-nums; margin-right: 2px; }
.crud-stats i { width: 1px; height: 11px; background: #dbe4ed; }
.crud-loading-label { color: #30475f; font-size: 14px; font-weight: 600; }
.crud-topbar .button-row { margin-left: auto; }
.crud-topbar .button { min-height: 31px; padding: 4px 10px; font-size: 12px; }
.crud-topbar .button svg { flex: none; }
.crud-filters { padding: 9px 14px; gap: 8px; }
.crud-filters .search { flex: 1 1 180px; max-width: 260px; }
.crud-scope-filter { display: inline-flex; align-items: center; gap: 6px; min-width: 0; padding: 2px 8px 2px 10px; border: 1px solid #e1e8f1; border-radius: 8px; background: #fbfcfe; }
.crud-filter-field { display: inline-flex; align-items: center; gap: 6px; min-width: 0; }
.crud-filter-label { color: #6b7d91; font-size: 11.5px; font-weight: 600; line-height: 1.4; white-space: nowrap; }
.crud-filter-arrow { flex: none; color: #b8c3d0; font-size: 14px; line-height: 1; }
.op-filter { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
.op-toggle { display: inline-flex; align-items: center; gap: 5px; border: 1px solid var(--line); background: var(--surface); border-radius: 999px; padding: 2px 9px 2px 4px; font-size: 12px; color: var(--muted); cursor: pointer; }
.op-toggle[aria-pressed='true'] { border-color: var(--action); color: var(--ink); background: var(--selected-surface); }
.op-toggle[aria-pressed='false'] { opacity: .55; }
.crud-empty-switch { display: inline-flex; align-items: center; gap: 6px; padding: 2px 9px 2px 4px; border: 1px solid var(--line); border-radius: 999px; background: var(--surface); color: var(--muted); font-size: 12px; white-space: nowrap; cursor: pointer; }
.crud-empty-switch:hover { border-color: #cbd8e6; color: var(--ink); }
.crud-empty-switch[aria-checked='true'] { color: var(--ink); }
.crud-switch-track { position: relative; flex: none; width: 28px; height: 16px; border-radius: 999px; background: #cdd7e3; transition: background-color .18s ease; }
.crud-switch-thumb { position: absolute; top: 2px; left: 2px; width: 12px; height: 12px; border-radius: 50%; background: #fff; box-shadow: 0 1px 2px rgba(20, 35, 55, .22); transition: transform .18s ease; }
.crud-empty-switch[aria-checked='true'] .crud-switch-track { background: var(--action); }
.crud-empty-switch[aria-checked='true'] .crud-switch-thumb { transform: translateX(12px); }
.crud-legend { display: flex; align-items: center; gap: 12px; flex-wrap: nowrap; height: 34px; padding: 0 14px; border-bottom: 1px solid var(--line); font-size: 12px; color: var(--ink); overflow: hidden; }
.crud-legend > span { display: inline-flex; align-items: center; gap: 5px; flex: 0 0 auto; white-space: nowrap; }
.crud-legend .crud-sum { margin-left: auto; color: var(--muted); }
.crud-legend > .crud-hint { display: block; flex: 1 1 240px; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.crud-legend > .crud-hover { display: flex; align-items: center; gap: 8px; flex: 1 1 240px; min-width: 0; overflow: hidden; }
.hover-pill { display: inline-flex; align-items: center; gap: 5px; height: 22px; min-width: 0; max-width: 100%; padding: 0 9px 0 3px; border-radius: 999px; background: #f2f4f7; font-size: 12px; line-height: 1; color: var(--ink); white-space: nowrap; }
.hover-pill b { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; border-radius: 999px; font-size: 10px; font-weight: 600; color: #fff; background: var(--action); flex: 0 0 auto; }
.hover-pill b.row { background: #5b6b82; }
.hover-pill .hover-name, .hover-pill small { overflow: hidden; text-overflow: ellipsis; flex: 0 1 auto; min-width: 0; }
.hover-pill small { color: var(--muted); }
.legend-chip { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; border-radius: 4px; font-size: 10px; font-weight: 700; line-height: 1; flex: 0 0 auto; }
.op { display: inline-flex; align-items: center; justify-content: center; width: 20px; height: 20px; border-radius: 5px; font-size: 11px; font-weight: 700; line-height: 1; flex: 0 0 auto; }
.op-c { background: var(--success-soft); color: var(--success); }
.op-r { background: var(--info-soft); color: var(--info); }
.op-u { background: var(--warning-soft); color: var(--warning); }
.crud-scroll { overflow-x: auto; overflow-y: hidden; }
.crud-table { width: max-content; border-collapse: separate; border-spacing: 0; font-size: calc(var(--crud-fs, 10px) + 1px); }
.crud-table th, .crud-table td { box-sizing: border-box; }
.crud-table thead th { padding: 0; vertical-align: bottom; background: var(--surface); border-bottom: 1px solid var(--line); position: relative; }
.crud-table thead th.task-head { height: var(--crud-head-h, 176px); }
.crud-table thead th.activity-head { height: var(--crud-activity-h, 26px); overflow: hidden; vertical-align: middle; background: #f7f9fc; border-bottom-color: #e4ebf3; }
.crud-table thead th.activity-head + th.activity-head { border-left: 1px solid #dfe7f0; }
.crud-table thead th.activity-corner { position: sticky; left: 0; z-index: 6; width: var(--crud-entity-w, 136px); min-width: var(--crud-entity-w, 136px); max-width: var(--crud-entity-w, 136px); height: var(--crud-activity-h, 26px); padding: 0 8px; background: #fafbfc; color: var(--muted); font-size: calc(var(--crud-fs, 10px) + 1px); font-weight: 600; text-align: left; vertical-align: middle; white-space: nowrap; box-shadow: 1px 0 0 var(--line); }
.activity-label { position: absolute; top: 50%; left: 6px; right: 6px; transform: translateY(-50%); display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #71849a; font-size: calc(var(--crud-fs, 10px) + 1px); font-weight: 600; line-height: 1.3; text-align: left; }
.crud-table thead th.entity-col { position: sticky; left: 0; z-index: 6; padding: 0 8px 7px; background: #fafbfc; text-align: left; vertical-align: bottom; color: var(--muted); font-size: 12px; font-weight: 600; white-space: nowrap; box-shadow: 1px 0 0 var(--line); }
.crud-table thead th.corner-cell { height: var(--crud-head-h, 176px); padding: 0; vertical-align: top; white-space: normal; background: linear-gradient(to top right, transparent calc(50% - .6px), #d5dbe3 calc(50% - .6px), #d5dbe3 calc(50% + .6px), transparent calc(50% + .6px)) 0 0 / 100% 100% no-repeat, #fafbfc; }
.crud-table thead th.corner-cell .corner-item { position: absolute; font-size: calc(var(--crud-fs, 10px) + 1px); font-weight: 600; line-height: 1.25; color: var(--ink); }
.crud-table thead th.corner-cell .corner-col { top: 9px; right: 10px; text-align: right; }
.crud-table thead th.corner-cell .corner-row { left: 9px; bottom: 8px; text-align: left; }
.crud-table thead th.corner-cell small { display: block; margin-top: 1px; font-size: var(--crud-fs, 10px); font-weight: 400; color: var(--muted); }
.entity-col { width: var(--crud-entity-w, 136px); min-width: var(--crud-entity-w, 136px); max-width: var(--crud-entity-w, 136px); }
.task-head { width: var(--crud-col-w, 21px); min-width: var(--crud-col-w, 21px); max-width: var(--crud-col-w, 21px); }
.crud-table thead th.task-head.group-start { border-left: 1px solid #e0e8f1; }
.diag-label { position: absolute; left: 50%; bottom: 4px; z-index: 5; display: block; max-width: var(--crud-label-max, 224px); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; transform-origin: left bottom; transform: rotate(-50deg); font-size: var(--crud-fs, 10px); font-weight: 500; line-height: 1; color: var(--ink); text-align: left; }
.crud-table thead th.task-head.col-hot::after { content: ''; position: absolute; left: 0; right: 0; bottom: -1px; height: 2px; background: var(--action); z-index: 4; }
.crud-table thead.has-hot .diag-label { opacity: .32; }
.crud-table thead.has-hot .task-head.col-hot .diag-label { opacity: 1; z-index: 7; background: #ffe8e8; box-shadow: 0 0 0 2px #ffe8e8; }
.crud-table tbody th.entity-cell { position: sticky; left: 0; z-index: 2; height: var(--crud-row-h, 22px); padding: 0 8px; background: var(--surface); border-bottom: 1px solid #f1f3f6; box-shadow: 1px 0 0 var(--line); text-align: left; font-weight: 500; white-space: nowrap; vertical-align: middle; }
.entity-name { display: block; overflow: hidden; text-overflow: ellipsis; font-size: calc(var(--crud-fs, 10px) + 1px); line-height: calc(var(--crud-row-h, 22px) - 1px); color: var(--ink); }
.crud-cell { width: var(--crud-col-w, 21px); min-width: var(--crud-col-w, 21px); max-width: var(--crud-col-w, 21px); height: var(--crud-row-h, 22px); padding: 0; border-right: 1px solid #f4f6f8; border-bottom: 1px solid #f1f3f6; text-align: center; vertical-align: middle; background: #fff; }
.cell-fill { display: flex; width: 100%; height: calc(var(--crud-row-h, 22px) - 1px); margin: 0; padding: 0; border: 0; background: transparent; color: #fff; font-size: calc(var(--crud-fs, 10px) + 1px); font-weight: 700; line-height: 1; cursor: pointer; }
.fill-seg { flex: 1 1 0; display: inline-flex; align-items: center; justify-content: center; min-width: 0; }
.fill-c { background: var(--success); }
.fill-r { background: var(--info); }
.fill-u { background: var(--warning); }
.cell-fill:hover, .cell-fill:focus-visible { box-shadow: inset 0 0 0 2px rgba(255, 255, 255, .7); filter: brightness(.92); }
.crud-table tbody tr.row-hot th.entity-cell { background: #dce8f5; box-shadow: 2px 0 0 #2f5fa8; }
.crud-table tbody.has-row-hot .entity-cell .entity-name { opacity: .32; }
.crud-table tbody tr.row-hot .entity-cell .entity-name { opacity: 1; }
.crud-table tbody tr.row-hot td:not(.hit) { background: #f1f5fb; }
.crud-table tbody td.crud-cell.col-hot:not(.hit) { background: #ffe8e8; }
.crud-table tbody td.crud-cell.group-start { border-left: 1px solid #e7edf4; }
.crud-notes { padding: 10px 14px; }
.crud-notes h3 { font-size: 12px; margin-bottom: 4px; }
.crud-notes ul { margin: 0; padding-left: 18px; display: grid; gap: 2px; color: var(--muted); font-size: 11.5px; line-height: 1.55; }
.crud-detail { display: grid; gap: 12px; margin: 0; }
.crud-detail > div { display: grid; grid-template-columns: 76px minmax(0, 1fr); gap: 10px; align-items: start; }
.crud-detail dt { color: var(--muted); font-size: 12px; padding-top: 2px; }
.crud-detail dd { margin: 0; font-size: 13px; line-height: 1.55; overflow-wrap: anywhere; }
.crud-detail dd small { display: block; color: var(--muted); font-size: 12px; margin-top: 2px; }
.crud-detail-ops { display: flex; align-items: flex-start; gap: 8px; flex-wrap: wrap; }
.crud-filter-select { display: inline-flex; max-width: 100%; }
.crud-filter-select.is-domain { width: 170px; }
.crud-filter-select.is-activity { width: 220px; }
</style>
