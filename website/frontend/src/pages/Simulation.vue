<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { RefreshCw } from 'lucide-vue-next'
import { api, download, errorText, getList, segment, user, type Asset, type Edge, type RecordRow } from '../api'
import { domainLabels, label, matches, time, useResource } from '../ui'
import { titles } from '../navigation'
import ArchitectureGraph from '../ArchitectureGraph.vue'
import Chart from '../Chart.vue'
import type { EChartsOption } from 'echarts'
import ResourceState from '../ResourceState.vue'
import Operations from '../Operations.vue'
import SimulationFindings, { grades, type Finding } from './SimulationFindings.vue'

interface Impact {
  assetId: string
  name: string
  domain: Asset['domain']
  depth: number
  path: { type: string; from: string; to: string; direction: string }[]
}
interface Plan {
  requirement: string
  targets: { assetId: string; type: string; detail: string }[]
  start: string
  end: string
  downtime: number | null
  priority: string
  projectId: string | null
  effort: number | null
  pressure: string
}
interface Run {
  id: string
  assetId: string
  assetName: string
  baselineId: string
  scenario: string
  maxDepth: number
  riskLevel: string
  affectedCount: number
  createdAt: string
  notes: string
  emergencyPlan: string
  conclusion: string
  caseId: string
  revision: number
  result: {
    impactedAssets: Impact[]
    directCount: number
    indirectCount: number
    truncated: boolean
    algorithmVersion: string
    assessment?: { plan: Plan; findings: Finding[]; edges: Edge[]; rule: string }
  }
}
interface Binding {
  runId: string
  changeId: string
  status: string
  round: number
}
const route = useRoute(),
  router = useRouter()
const tab = computed(() =>
  ['cases', 'simulation-cases'].includes(String(route.query.tab))
    ? 852
    : ([825, 832, 837, 842, 847, 852].find((t) => String(t) === route.query.tab) ?? 832),
)
const types = [
  '应用版本升级',
  '数据表字段调整',
  '接口协议更换',
  '停用老旧系统',
  '服务器硬件更换',
  '数据库迁移',
  '业务流程重构',
  '信创迁移',
  '其他',
]
const canRun = computed(() => ['ADMIN', 'DESIGNER', 'REVIEWER'].includes(user.value?.role || ''))
const editor = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const runs = useResource<Run[]>([]),
  assets = ref<Asset[]>([]),
  projects = ref<RecordRow[]>([]),
  changes = ref<RecordRow[]>([]),
  bindings = ref<Binding[]>([])
const focus = ref(''),
  search = ref(''),
  kind = ref(''),
  risk = ref(''),
  casesOnly = ref(false),
  revision = ref(0)
const error = ref(''),
  message = ref(''),
  busy = ref(false)
const target = () => ({ assetId: '', type: '', detail: '' })
function blank(): Plan {
  return {
    requirement: '',
    targets: [target()],
    start: '',
    end: '',
    downtime: null,
    priority: '',
    projectId: null,
    effort: null,
    pressure: '',
  }
}
const requirement = ref(''),
  depth = ref(0),
  drafts = ref([{ scenario: '', plan: blank() }])
const planOf = (r: Run) => r.result.assessment?.plan
const finding = (r: Run, id: string) => r.result.assessment?.findings.find((f) => f.assetId === id)
const nameOf = (r: Run, id: string) =>
  finding(r, id)?.name || (id === r.assetId ? r.assetName : r.result.impactedAssets.find((i) => i.assetId === id)?.name) || id
const targetsOf = (r: Run) =>
  planOf(r)
    ?.targets.map((t) => nameOf(r, t.assetId))
    .join('、') || r.assetName
const grade = (r: Run) =>
  planOf(r)
    ? grades[r.riskLevel]
    : `旧版 · ${{ HIGH: '高风险', MEDIUM: '中风险', LOW: '低风险', NONE: '无风险' }[r.riskLevel] || r.riskLevel}`
const binding = (r: Run) => bindings.value.find((b) => b.runId === r.id)
const visible = computed(() =>
  runs.data.value.filter((r) => {
    const p = planOf(r)
    return (
      (!casesOnly.value || !!r.caseId) &&
      (!kind.value || p?.targets.some((t) => t.type === kind.value)) &&
      matches(
        [
          targetsOf(r),
          r.assetId,
          r.id,
          r.scenario,
          r.baselineId,
          p?.requirement || '',
          ...(p?.targets.map((t) => t.type) || []),
          ...r.result.impactedAssets.map((i) => i.name),
        ],
        search.value,
      )
    )
  }),
)
const current = computed(() => visible.value.find((r) => r.id === focus.value) || visible.value[0])
const layers = computed(() =>
  ['一级直接影响', '二级间接影响', '深层隐性依赖'].map((name, i) => ({
    name,
    rows: current.value?.result.impactedAssets.filter((a) => Math.min(a.depth, 3) === i + 1) || [],
  })),
)
function pathText(r: Run, i: Impact) {
  return i.path
    .map((s) => `${nameOf(r, s.from)} ${s.direction === 'INBOUND' ? '←' : '→'} ${label(s.type)} · ${nameOf(r, s.to)}`)
    .join(' / ')
}
const checked = ref<string[]>([]),
  choice = ref(''),
  ticket = ref(''),
  reason = ref('')
const compared = computed(() => runs.data.value.filter((r) => checked.value.includes(r.id)))
const comparisonChart = computed<EChartsOption>(() => ({
  tooltip: { trigger: 'axis' },
  legend: { top: 0, right: 0 },
  grid: { left: 42, right: 16, top: 36, bottom: 38 },
  xAxis: { type: 'category', data: compared.value.map((r) => r.scenario) },
  yAxis: { type: 'value', minInterval: 1 },
  series: [
    {
      name: '直接影响',
      type: 'bar',
      stack: 'assets',
      barMaxWidth: 36,
      data: compared.value.map((r) => r.result.directCount),
      itemStyle: { color: '#c00000' },
    },
    {
      name: '间接影响',
      type: 'bar',
      stack: 'assets',
      data: compared.value.map((r) => r.result.indirectCount),
      itemStyle: { color: '#de9820' },
    },
  ],
}))
const chosen = computed(() => compared.value.find((r) => r.id === choice.value))
const compatible = computed(
  () =>
    new Set(compared.value.map((r) => JSON.stringify([r.baselineId, r.maxDepth, planOf(r)?.requirement, r.result.algorithmVersion])))
      .size === 1,
)
const bindable = computed(() => compatible.value && compared.value.every((r) => planOf(r) && !r.result.truncated))
const tickets = computed(() =>
  changes.value.filter(
    (c) =>
      c.status === 'PENDING_REVIEW' &&
      chosen.value &&
      (c.projectId ?? null) === (planOf(chosen.value)?.projectId ?? null) &&
      planOf(chosen.value)?.targets.some((t) => t.assetId === c.assetId),
  ),
)
watch(choice, () => {
  ticket.value = ''
  reason.value = ''
})
const metrics = ['方案', '直接 / 间接', '风险 / 最高分', '业务域', '停机（分）', '工作量（人时）', '运维压力']
function cells(r: Run) {
  const p = planOf(r),
    a = r.result.assessment
  return [
    r.scenario,
    `${r.result.directCount} / ${r.result.indirectCount}`,
    `${grade(r)} ${a?.findings[0]?.score ?? ''}`,
    [...new Set(a?.findings.map((f) => f.business) || [])].join('、') || '—',
    String(p?.downtime ?? '—'),
    String(p?.effort ?? '—'),
    p?.pressure || '—',
  ]
}
function conclusion(list: Run[]) {
  if (list.length < 2 || list.some((r) => !planOf(r) || r.result.truncated)) return '暂无完整的同需求方案可比。'
  const best = (value: (r: Run) => number) => {
    const min = Math.min(...list.map(value))
    return (
      list
        .filter((r) => value(r) === min)
        .map((r) => r.scenario)
        .join('、') + `（${min}）`
    )
  }
  return `最高风险分最低：${best((r) => r.result.assessment!.findings[0].score)}。影响项最少：${best((r) => r.affectedCount)}。停机分钟最少：${best((r) => planOf(r)!.downtime!)}。`
}
function screenshot() {
  const rows = [metrics, ...compared.value.map(cells)],
    canvas = document.createElement('canvas'),
    ctx = canvas.getContext('2d')!
  const widths = [270, 130, 160, 300, 120, 140, 110],
    width = widths.reduce((a, b) => a + b)
  ctx.font = '15px sans-serif'
  const lines = rows.map((row) =>
    row.map((s, i) => {
      const result = ['']
      for (const c of s) {
        if (ctx.measureText(result.at(-1) + c).width > widths[i] - 24) result.push('')
        result[result.length - 1] += c
      }
      return result
    }),
  )
  const heights = lines.map((row) => 20 + 22 * Math.max(...row.map((v) => v.length)))
  canvas.width = width * 2
  canvas.height = heights.reduce((a, b) => a + b) * 2
  ctx.scale(2, 2)
  ctx.font = '15px sans-serif'
  let y = 0
  lines.forEach((row, i) => {
    ctx.fillStyle = i === 0 ? '#962021' : i % 2 ? 'white' : '#f6f7fa'
    ctx.fillRect(0, y, width, heights[i])
    ctx.fillStyle = i ? '#253449' : 'white'
    let x = 12
    row.forEach((values, j) => {
      values.forEach((v, k) => ctx.fillText(v, x, y + 25 + k * 22))
      x += widths[j]
    })
    y += heights[i]
  })
  canvas.toBlob((b) => {
    if (b) download(b, '仿真对比.png')
    else error.value = '截图过大，请减少方案数量'
  })
}
async function refresh() {
  const version = ++revision.value
  if (tab.value === 825) return
  await runs.load(async () => {
    const [list, links] = await Promise.all([getList<Run>('/simulation/runs'), getList<Binding>('/simulation/bindings')])
    if (version === revision.value) bindings.value = links
    return list
  })
  try {
    if (tab.value === 832 && canRun.value)
      [assets.value, projects.value] = await Promise.all([getList<Asset>('/modeling/assets?projection=labels'), getList<RecordRow>('/projects')])
    if ([832, 837, 842, 847, 852].includes(tab.value) && editor.value) changes.value = await getList('/governance/changes')
  } catch (e) {
    error.value = errorText(e)
  }
}
async function act(work: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    await work()
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
function reuse(r: Run) {
  const p = planOf(r) || { ...blank(), targets: [{ ...target(), assetId: r.assetId }] }
  requirement.value = p.requirement
  depth.value = r.maxDepth
  drafts.value = [{ scenario: r.scenario, plan: JSON.parse(JSON.stringify(p)) }]
  report.value = null
  void router.push({ query: { tab: 832 } })
  window.scrollTo(0, 0)
}
function start() {
  return act(async () => {
    const body = drafts.value.map((d) => ({
      scenario: d.scenario,
      assetId: d.plan.targets[0].assetId,
      maxDepth: depth.value,
      plan: { ...d.plan, requirement: requirement.value.trim() },
    }))
    const results = await api<Run[]>('/simulation/batch', { method: 'POST', body, timeout: 120000 })
    focus.value = results[0].id
    checked.value = results.map((r) => r.id)
    choice.value = ''
    search.value = ''
    kind.value = ''
    await refresh()
    message.value = `已生成 ${results.length} 张独立推演工单`
  })
}
function bind() {
  return act(async () => {
    await api(`/simulation/runs/${segment(choice.value)}/select`, {
      method: 'POST',
      body: { runs: checked.value, changeId: ticket.value, reason: reason.value },
    })
    await refresh()
    message.value = '已保存优选结论并绑定当前工单轮次'
  })
}
const report = ref<Run | null>(null),
  notes = ref(''),
  emergency = ref(''),
  evidence = ref('')
const acceptance = ref('')
const released = computed(() =>
  changes.value.filter((c) => {
    const r = report.value
    if (!r || c.status !== 'RELEASED' || bindings.value.some((b) => b.changeId === c.id)) return false
    const p = planOf(r)
    return p ? (c.projectId ?? null) === p.projectId && p.targets.some((t) => t.assetId === c.assetId) : r.assetId === c.assetId
  }),
)
function open(r: Run) {
  acceptance.value = ''
  report.value = r
  notes.value = r.notes || ''
  emergency.value = r.emergencyPlan || ''
  evidence.value = ''
  error.value = ''
  message.value = ''
}
watch(
  tab,
  () => {
    search.value = ''
    kind.value = ''
    risk.value = ''
    casesOnly.value = false
    report.value = null
    error.value = ''
    message.value = ''
    void refresh()
  },
  { immediate: true },
)
function save(archive = false) {
  return act(async () => {
    const r = report.value!
    const updated = await api<Run>(`/simulation/runs/${segment(r.id)}/${archive ? 'archive' : 'report'}`, {
      method: 'POST',
      body: archive
        ? { evidence: evidence.value, changeId: acceptance.value || null }
        : { notes: notes.value, emergencyPlan: emergency.value, revision: r.revision },
    })
    if (report.value?.id === r.id) open(updated)
    await refresh()
    message.value = archive ? '已归档为已完成案例' : '报告已保存'
  })
}
function reportText(r: Run) {
  const a = r.result.assessment,
    p = a?.plan,
    link = binding(r)
  const peers = runs.data.value.filter(
    (other) =>
      p &&
      r.baselineId === other.baselineId &&
      r.maxDepth === other.maxDepth &&
      p.requirement === planOf(other)?.requirement &&
      !other.result.truncated,
  )
  return [
    r.scenario,
    `推演工单 ${r.id} · ${time(r.createdAt)} · 基线 ${r.baselineId} · ${r.result.algorithmVersion}`,
    `目标 ${targetsOf(r)} · 深度 ${r.maxDepth || '全部'} · 直接 ${r.result.directCount} · 间接 ${r.result.indirectCount} · ${grade(r)} ${r.result.truncated ? '（节点上限截断）' : ''}`,
    ...(p
      ? [
          `需求 ${p.requirement} · 项目 ${p.projectId || '未关联'} · 优先级 ${p.priority}`,
          `${p.start} 至 ${p.end} · 停机 ${p.downtime} 分钟 · ${p.effort} 人时 · 运维压力 ${p.pressure}`,
          ...p.targets.map((t) => `${nameOf(r, t.assetId)} · ${t.type} · ${t.detail}`),
        ]
      : ['历史记录未保存改造参数和逐项风险']),
    `关联工单 ${link ? `${link.changeId} 第${link.round}轮 ${label(link.status)}` : '暂无可见绑定'} · 案例 ${r.caseId || '未归档'}`,
    '\n依赖拓扑（源 → 目标）',
    ...(a
      ? a.edges.map((e) => `${nameOf(r, String(e.sourceId))} → ${nameOf(r, String(e.targetId))} · ${label(e.type)}`)
      : ['旧版仅保留下列路径']),
    '\n受影响资产',
    ...r.result.impactedAssets.map((i) => `${i.depth}级 · ${domainLabels[i.domain]} · ${i.name} · ${pathText(r, i)}`),
    '\n风险与建议',
    a?.rule || '',
    ...(a?.findings.map(
      (f) =>
        `${f.name} · ${f.business} · ${f.work} · ${grades[f.level]} ${f.score}分\n${f.basis.join('，')}\n${f.hazards.join('；')}\n建议 ${f.advice.join('；')}`,
    ) || []),
    '\n对比结论',
    r.conclusion || (r.result.truncated ? '结果截断，不参与优选' : `当前同需求、同基线、同深度试算 · ${conclusion(peers)}`),
    '\n评估备注',
    notes.value,
    '\n应急处置方案',
    emergency.value,
  ].join('\n')
}
// Layout uses the recorded edges and levels, never the current published graph.
const diagram = computed(() => {
  const r = report.value,
    a = r?.result.assessment
  if (!r || !a) return ''
  const depths = new Map(r.result.impactedAssets.map((i) => [i.assetId, Math.min(i.depth, 3)]))
  const counts = [0, 0, 0, 0]
  const nodes = new Map(
    a.findings.map((f) => {
      const col = depths.get(f.assetId) ?? 0
      return [f.assetId, { x: 20 + col * 232, y: 48 + counts[col]++ * 74, name: f.name, col }]
    }),
  )
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg')
  svg.setAttribute('xmlns', 'http://www.w3.org/2000/svg')
  svg.setAttribute('width', '940')
  svg.setAttribute('height', String(60 + Math.max(...counts) * 74))
  function add(tag: string, attrs: Record<string, string | number>, text = '') {
    const el = document.createElementNS(svg.namespaceURI, tag)
    for (const [key, v] of Object.entries(attrs)) el.setAttribute(key, String(v))
    el.textContent = text
    svg.appendChild(el)
  }
  ;['变更目标', '一级影响', '二级影响', '深层依赖'].forEach((s, i) => add('text', { x: 20 + i * 232, y: 26, fill: '#374151' }, s))
  for (const e of a.edges) {
    const from = nodes.get(String(e.sourceId)),
      to = nodes.get(String(e.targetId))
    if (!from || !to) continue
    const side = from.col === to.col,
      sign = from.col < to.col ? 1 : -1
    const x1 = from.x + (side || sign === 1 ? 174 : 0),
      x2 = to.x + (sign === 1 ? 0 : 174),
      y1 = from.y + 20,
      y2 = to.y + 20
    const mid = side ? x2 + 48 : (x1 + x2) / 2
    add('path', {
      d: `M${x1} ${y1} C${mid} ${y1},${mid} ${y2},${x2} ${y2} m${-sign * 7} -4 l${sign * 7} 4 l${-sign * 7} 4`,
      stroke: '#78879a',
      fill: 'none',
    })
  }
  for (const n of nodes.values()) {
    add('rect', {
      x: n.x,
      y: n.y,
      width: 174,
      height: 40,
      rx: 6,
      stroke: n.col ? '#abb6c6' : '#bc2424',
      fill: n.col ? 'white' : '#fff6f6',
    })
    add('text', { x: n.x + 8, y: n.y + 25, 'font-size': 13, fill: '#222' }, n.name.length > 11 ? n.name.slice(0, 11) + '…' : n.name)
  }
  return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg.outerHTML)
})
function exportReport(r: Run) {
  const doc = document.implementation.createHTMLDocument('仿真推演报告')
  const meta = doc.createElement('meta')
  meta.setAttribute('charset', 'utf-8')
  doc.head.prepend(meta)
  const style = doc.createElement('style')
  style.textContent =
    'body{max-width:1050px;margin:30px auto;font:15px/1.7 sans-serif;color:#253449}pre{white-space:pre-wrap;overflow-wrap:anywhere;font:inherit}img{max-width:100%}'
  doc.head.append(style)
  const title = doc.createElement('h1')
  title.textContent = r.scenario
  doc.body.append(title)
  if (diagram.value) {
    const image = doc.createElement('img')
    image.src = diagram.value
    image.alt = '基线依赖拓扑'
    doc.body.append(image)
  }
  const text = doc.createElement('pre')
  text.textContent = reportText(r)
  doc.body.append(text)
  download(new Blob(['<!doctype html>', doc.documentElement.outerHTML], { type: 'text/html;charset=utf-8' }), `推演报告-${r.id}.html`)
}
function exportSnapshot(r: Run) {
  download(
    new Blob([JSON.stringify({ ...r, notes: notes.value, emergencyPlan: emergency.value, binding: binding(r) }, null, 2)], {
      type: 'application/json',
    }),
    `eam-simulation-${r.id}.json`,
  )
}
</script>

<template>
  <header class="page-heading">
    <div>
      <h1>{{ titles[tab] }}</h1>
      <p>按生效基线双向遍历，记录每项资产的最短影响路径。历史结果使用原始基线。</p>
    </div>
    <button class="button" @click="refresh"><RefreshCw :size="16" />刷新</button>
  </header>
  <ArchitectureGraph v-if="tab === 825" simulation :refresh="revision" />
  <template v-else>
    <section v-if="tab === 832" class="panel">
      <div class="panel-heading">
        <div>
          <h2>新建推演</h2>
          <p>同一需求可并行录入 10 套方案，每套最多 100 项资产。时段按资产高峰记录的当地时间填写。</p>
        </div>
      </div>
      <form v-if="canRun" class="padded form-grid" @submit.prevent="start">
        <label class="field"
          >改造需求<input v-model="requirement" required maxlength="120" placeholder="同一需求使用相同名称或编号"
        /></label>
        <label class="field"
          >遍历深度（0 为全部，最多 1000 项影响）<input v-model.number="depth" required type="number" min="0" max="10"
        /></label>
        <fieldset v-for="(d, i) in drafts" :key="i" class="span-all form-grid">
          <legend>方案 {{ i + 1 }}</legend>
          <label class="field">方案名称<input v-model="d.scenario" required maxlength="200" /></label>
          <label class="field"
            >配套项目<select v-model="d.plan.projectId">
              <option :value="null">不关联</option>
              <option v-for="p in projects" :key="p.id" :value="p.id">{{ p.name }} · {{ p.code }}</option>
            </select></label
          >
          <div v-for="(t, j) in d.plan.targets" :key="j" class="target span-all">
            <label class="field"
              >目标资产 {{ j + 1
              }}<select v-model="t.assetId" required>
                <option value="">已发布资产</option>
                <option
                  v-for="a in assets"
                  :key="a.id"
                  :value="a.id"
                  :disabled="d.plan.targets.some((o) => o !== t && o.assetId === a.id)"
                >
                  {{ a.code }} · {{ a.name }}
                </option>
              </select></label
            >
            <label class="field"
              >改造类型<select v-model="t.type" required>
                <option value="">选择类型</option>
                <option v-for="v in types" :key="v">{{ v }}</option>
              </select></label
            >
            <label class="field"
              >改造内容<input v-model="t.detail" required maxlength="500" placeholder="如版本、字段或协议变化"
            /></label>
            <button type="button" class="link" :disabled="d.plan.targets.length === 1" @click="d.plan.targets.splice(j, 1)">移除</button>
          </div>
          <div class="span-all">
            <button type="button" class="link" :disabled="d.plan.targets.length >= 100" @click="d.plan.targets.push(target())">
              ＋ 添加改动资产
            </button>
          </div>
          <label class="field">执行开始<input v-model="d.plan.start" required type="datetime-local" /></label
          ><label class="field">执行结束<input v-model="d.plan.end" required type="datetime-local" :min="d.plan.start" /></label>
          <label class="field">预计停机（分钟）<input v-model.number="d.plan.downtime" type="number" required min="0" /></label>
          <label class="field"
            >改动优先级<select v-model="d.plan.priority" required>
              <option value="">请选择</option>
              <option>高</option>
              <option>中</option>
              <option>低</option>
            </select></label
          >
          <label class="field">预计工作量（人时）<input v-model.number="d.plan.effort" type="number" required min="0" /></label>
          <label class="field"
            >预计运维压力<select v-model="d.plan.pressure" required>
              <option value="">请选择</option>
              <option>高</option>
              <option>中</option>
              <option>低</option>
            </select></label
          >
          <div class="dialog-actions span-all">
            <button type="button" class="link" :disabled="drafts.length === 1" @click="drafts.splice(i, 1)">移除方案</button
            ><button
              type="button"
              class="link"
              :disabled="drafts.length >= 10"
              @click="drafts.push({ scenario: '', plan: JSON.parse(JSON.stringify(d.plan)) })"
            >
              复制为新方案
            </button>
          </div>
        </fieldset>
        <div class="dialog-actions span-all">
          <button type="button" class="button" :disabled="drafts.length >= 10" @click="drafts.push({ scenario: '', plan: blank() })">
            添加空白方案</button
          ><button class="button primary" :disabled="busy">{{ busy ? '计算中…' : `推演并保存 ${drafts.length} 套方案` }}</button>
        </div>
      </form>
      <p v-else class="padded">当前角色仅可查看记录。</p>
    </section>
    <p v-if="error || message" :class="{ 'inline-error': error }" role="status">{{ error || message }}</p>
    <div v-if="tab === 832 && message" class="controls">
      <RouterLink class="link" to="/simulation?tab=837">查看影响</RouterLink
      ><RouterLink class="link" to="/simulation?tab=847">进入比较</RouterLink>
    </div>
    <section class="panel">
      <div class="panel-heading">
        <h2>{{ tab === 832 ? '参数历史' : tab === 847 ? '选择同一需求的方案' : '推演台账' }} · {{ visible.length }}</h2>
      </div>
      <div class="controls">
        <input v-model="search" type="search" aria-label="检索推演" placeholder="资产、需求、方案、工单或基线" />
        <select v-model="kind" aria-label="改造类型">
          <option value="">全部改造类型</option>
          <option v-for="v in types" :key="v">{{ v }}</option>
        </select>
        <label v-if="tab === 852"><input type="checkbox" v-model="casesOnly" /> 仅已归档案例</label>
      </div>
      <ResourceState
        :busy="runs.busy.value"
        :error="runs.error.value"
        :empty="!visible.length"
        message="暂无符合条件的仿真记录"
        @retry="refresh"
      >
        <template v-if="[837, 842].includes(tab) && current">
          <div class="controls">
            <select :value="current.id" aria-label="推演记录" @change="focus = ($event.target as HTMLSelectElement).value">
              <option v-for="r in visible" :key="r.id" :value="r.id">
                {{ r.scenario }} · {{ targetsOf(r) }} · {{ time(r.createdAt) }}
              </option></select
            ><button class="link" @click="open(current)">生成报告</button>
          </div>
          <div class="padded">
            <p>
              基线 {{ current.baselineId }} · 深度 {{ current.maxDepth || '全部' }} · 影响 {{ current.affectedCount }} 项 ·
              {{ grade(current) }}
            </p>
            <p v-if="current.result.truncated" class="inline-error">已达到节点上限，结果不完整，无法绑定。</p>
            <template v-if="tab === 837">
              <div v-for="layer in layers" :key="layer.name">
                <h3>{{ layer.name }} · {{ layer.rows.length }}</h3>
                <div v-if="layer.rows.length" class="table-scroll">
                  <table>
                    <thead>
                      <tr>
                        <th>资产 / 架构域</th>
                        <th>业务重要度</th>
                        <th>业务域 / 工作</th>
                        <th>影响类型</th>
                        <th>路径</th>
                      </tr>
                    </thead>
                    <tbody>
                      <tr v-for="item in layer.rows" :key="item.assetId">
                        <td>{{ item.name }} · {{ domainLabels[item.domain] }}</td>
                        <td
                          :class="{
                            core: /^(核心|高|重要|重大|一级|HIGH|CRITICAL)$/i.test(finding(current, item.assetId)?.importance || ''),
                          }"
                        >
                          {{ finding(current, item.assetId)?.importance || '未提供' }}
                        </td>
                        <td>{{ finding(current, item.assetId)?.business || '—' }} / {{ finding(current, item.assetId)?.work || '—' }}</td>
                        <td>{{ finding(current, item.assetId)?.dependency || '—' }}</td>
                        <td>{{ item.depth }} 级 · {{ pathText(current, item) }}</td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              </div>
            </template>
            <template v-else-if="current.result.assessment">
              <p class="muted">{{ current.result.assessment.rule }}</p>
              <div class="controls">
                <button class="button" @click="risk = ''">全部风险</button
                ><button
                  v-for="(name, key) in grades"
                  :key="key"
                  class="button"
                  :class="{ primary: risk === key }"
                  @click="risk = String(key)"
                >
                  {{ name }} · {{ current.result.assessment.findings.filter((f) => f.level === key).length }}
                </button>
              </div>
              <SimulationFindings
                :run-id="current.id"
                :rows="current.result.assessment.findings.filter((f) => !risk || f.level === risk)"
                editable
              />
            </template>
            <p v-else>旧版按影响数量评级，未保存逐项依据。请复用参数重新推演。</p>
          </div>
        </template>
        <div v-else class="table-scroll">
          <table>
            <thead>
              <tr>
                <th v-if="tab === 847">比较</th>
                <th>方案 / 目标</th>
                <th>改造类型</th>
                <th>深度 / 影响</th>
                <th>风险</th>
                <th>计算时间</th>
                <th>关联记录</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in visible" :key="r.id">
                <td v-if="tab === 847">
                  <input
                    v-model="checked"
                    type="checkbox"
                    :aria-label="`比较 ${r.scenario}`"
                    :value="r.id"
                    :disabled="checked.length >= 20 && !checked.includes(r.id)"
                  />
                </td>
                <td>
                  <button class="link" @click="open(r)">{{ r.scenario }}</button
                  ><small>{{ planOf(r)?.requirement }} · {{ targetsOf(r) }}</small>
                </td>
                <td>
                  {{
                    planOf(r)
                      ?.targets.map((t) => t.type)
                      .join('、') || '—'
                  }}
                </td>
                <td>{{ r.maxDepth || '全部' }} / {{ r.affectedCount }} {{ r.result.truncated ? '（截断）' : '' }}</td>
                <td>{{ grade(r) }}</td>
                <td>{{ time(r.createdAt) }}</td>
                <td>{{ r.caseId ? '已归档 · ' : '' }}{{ binding(r)?.changeId || '—' }}</td>
                <td>
                  <button class="link" @click="open(r)">推演报告</button>
                  <button v-if="canRun" class="link" @click="reuse(r)">复用参数</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </ResourceState>
    </section>
    <section v-if="tab === 847" class="panel padded">
      <div class="panel-heading">
        <h2>方案对比 · 已选 {{ compared.length }}</h2>
        <button
          class="link"
          @click="
            checked = [];
            choice = ''
          "
        >
          清空选择
        </button>
      </div>
      <p v-if="compared.length < 2">选择 2 至 20 个方案，按风险与业务干扰评估。</p>
      <p v-else-if="!compatible" class="inline-error">请使用相同需求、基线、深度与算法版本。可复用参数重新推演。</p>
      <template v-else>
        <Chart :option="comparisonChart" height="220px" label="方案影响对比" />
        <p v-if="bindable">{{ conclusion(compared) }}</p>
        <p>停机、工作量及运维压力取自方案估算。未知指标不参与计分，请结合评分依据复核。</p>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th v-for="m in metrics" :key="m">{{ m }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in compared" :key="r.id">
                <td v-for="(v, i) in cells(r)" :key="i">{{ v }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <button class="button" @click="screenshot">保存对比截图</button>
        <form v-if="editor && bindable" class="form-grid padded" @submit.prevent="bind">
          <label class="field"
            >优选方案<select v-model="choice" required>
              <option value="">选择待绑定方案</option>
              <option v-for="r in compared" :key="r.id" :value="r.id" :disabled="!!binding(r)">
                {{ r.scenario }} · {{ time(r.createdAt) }}
              </option>
            </select></label
          >
          <label class="field"
            >变更工单<select v-model="ticket" required>
              <option value="">同项目、目标匹配的待审工单</option>
              <option v-for="c in tickets" :key="c.id" :value="c.id">{{ c.name }} · {{ c.reason }} · {{ c.id }}</option>
            </select></label
          >
          <label class="field span-all"
            >对比结论<textarea v-model="reason" required maxlength="500" placeholder="说明风险和业务干扰的取舍" />
          </label>
          <div class="dialog-actions span-all">
            <button class="button primary" :disabled="busy || !chosen || !tickets.length">保存结论并绑定工单</button>
          </div>
        </form>
        <p v-else-if="!bindable">旧版或截断结果仅供对比。</p>
      </template>
    </section>
    <Operations v-if="tab === 852" :key="revision" collection="simulation-cases" />
    <el-dialog :model-value="!!report" title="仿真推演报告" class="workspace-dialog" @update:model-value="!$event && (report = null)">
      <template v-if="report">
        <details v-if="diagram">
          <summary>展开推演时的依赖拓扑</summary>
          <div style="overflow: auto; max-height: 36vh"><img :src="diagram" alt="目标与一级、二级、深层影响拓扑" /></div>
        </details>
        <pre>{{ reportText(report) }}</pre>
        <label class="field">评估备注<textarea v-model="notes" :disabled="!canRun || !!report.caseId" maxlength="4000" rows="2" /></label>
        <label class="field"
          >应急处置方案<textarea v-model="emergency" :disabled="!canRun || !!report.caseId" maxlength="4000" rows="2" />
        </label>
        <div class="dialog-actions">
          <button v-if="canRun && !report.caseId" class="button" :disabled="busy" @click="save()">保存报告</button
          ><button class="button" @click="exportSnapshot(report)">导出 JSON</button
          ><button class="button primary" @click="exportReport(report)">导出完整报告</button>
        </div>
        <label v-if="editor && !report.caseId && !binding(report)" class="field"
          >单方案实施工单<select v-model="acceptance">
            <option value="">选择与原始基线匹配的已发布工单</option>
            <option v-for="c in released" :key="c.id" :value="c.id">{{ c.name }} · {{ c.id }}</option>
          </select></label
        >
        <template v-if="editor && !report.caseId && (acceptance || binding(report)?.status === 'RELEASED')">
          <label class="field"
            >实施凭据及复盘<textarea v-model="evidence" maxlength="1500" placeholder="确认全部目标已实施，填写验收记录引用和处置经验" />
          </label>
          <button
            class="button"
            :disabled="busy || !evidence.trim() || notes !== (report.notes || '') || emergency !== (report.emergencyPlan || '')"
            @click="save(true)"
          >
            确认已实施并归档已保存报告
          </button>
        </template>
        <p v-else-if="editor && !report.caseId" class="muted">优选方案绑定的变更工单发布后，可填写实施凭据归档。</p>
        <p role="status" :class="{ 'inline-error': error }">{{ error || message }}</p>
      </template>
    </el-dialog>
  </template>
</template>
<style scoped>
fieldset {
  border: 1px solid #ddd;
  border-radius: 6px;
  min-width: 0;
  padding: 16px;
}
legend,
.core {
  color: #b50000;
  font-weight: 600;
}
.target {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 0.7fr) minmax(0, 1.2fr) auto;
  align-items: end;
  gap: 12px;
}
.target .link {
  min-height: 36px;
}
.target select,
.controls select {
  max-width: 100%;
}
pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font: inherit;
  line-height: 1.8;
  max-height: 42vh;
  overflow: auto;
  padding: 12px;
  background: #f7f8fa;
}
small {
  display: block;
}
h3 {
  margin: 14px 0;
}
td {
  max-width: 420px;
  white-space: normal;
  overflow-wrap: anywhere;
}
@media (max-width: 800px) {
  .target {
    grid-template-columns: 1fr;
  }
}
</style>
