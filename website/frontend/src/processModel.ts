import type { Asset, Data } from './api'

export interface FlowLane {
  id: string
  name: string
  x: number
  y: number
  w: number
  h: number
  labelX?: number
  labelW?: number
  fill?: string | null
  stroke?: string | null
}

export interface FlowNode {
  id: string
  rawId?: string
  type: string
  name: string
  x: number
  y: number
  w: number
  h: number
  shape?: string
  fill?: string | null
  stroke?: string | null
  fontSize?: number
  bold?: boolean
  laneId?: string
}

export interface FlowEdge {
  id: string
  from: string
  to: string
  fromSide?: string
  toSide?: string
  arrowStart?: boolean
  arrowEnd?: boolean
  type?: string
  label?: string
}

export interface FlowAnnotation {
  id: string
  text: string
  x: number
  y: number
  w: number
  h: number
  fontSize?: number
  bold?: boolean
}

export interface FlowDoc {
  title?: string
  width: number
  height: number
  lanes?: FlowLane[]
  nodes?: FlowNode[]
  edges?: FlowEdge[]
  annotations?: FlowAnnotation[]
}

export interface ProcessDiagram {
  id: string
  title?: string
  topic?: string
  sourceFileId?: string
  sourceFileName?: string
  relativePath?: string
  slideNo?: number
  pageKind?: string
  width?: number
  height?: number
  updatedAt?: string
  flow: FlowDoc
}

export interface ProcessScenarioSummary {
  topic: string
  order: string | null
  valueStreams: number
  activities: number
  tasks: number
  roles: number
  diagrams: number | null
  coveredActivities: number | null
  missingDiagramActivities: number | null
}

export interface ProcessTotals {
  scenarios: number
  valueStreams: number
  activities: number
  tasks: number
  roles: number
  diagrams: number | null
  coveredActivities: number | null
}

export interface ProcessScenariosPayload {
  baselineId: string | null
  current: boolean
  historical: boolean
  totals: ProcessTotals
  scenarios: ProcessScenarioSummary[]
}

export interface ProcessDiagramStat {
  available: boolean
  total: number | null
  coveredActivities: number | null
  missingActivities: number | null
}

export interface ProcessScenarioDetail {
  baselineId: string | null
  current: boolean
  historical: boolean
  topic: string
  order: string | null
  domain: Asset | null
  valueStreams: Asset[]
  activities: Asset[]
  tasks: Asset[]
  roles: Asset[]
  diagram: ProcessDiagramStat
}

export interface AttrRow {
  key: string
  label: string
  value: string
}

export interface StructuralResult {
  flow: FlowDoc
  taskByNodeId: Record<string, Asset>
}

export const PROCESS_LEVEL_LABELS: Record<string, string> = {
  L2: '价值流',
  L3: '活动',
  L4: '任务',
  ROLE: '业务角色',
  DOMAIN: '业务领域',
}

export const FLOW_NODE_TYPE_LABELS: Record<string, string> = {
  start: '开始事件',
  end: '结束事件',
  event: '事件',
  gateway: '网关',
  task: '任务',
}

export const PROCESS_FIELD_LABELS: Record<string, string> = {
  pds: '任务目的',
  verbClass: '动词分类',
  verb: '业务动作',
  eventName: '业务事件',
  streamClass: '价值流分类',
  activitiesText: '对应活动',
  purpose: '目的',
  definition: '定义',
  scope: '适用范围',
  scopeStart: '范围起点',
  scopeEnd: '范围终点',
  scopeInclude: '范围内',
  scopeExclude: '范围外',
  inputInfo: '输入信息',
  outputInfo: '输出信息',
  inputEntities: '输入实体',
  outputEntities: '输出实体',
  entities: '关联实体',
  subdomain: '子领域',
  customers: '客户',
  products: '产品',
  channels: '渠道',
  partners: '合作方',
  domainName: '业务领域',
  valueStreamName: '所属价值流',
  orderNo: '顺序号',
  standardCode: '标准编码',
  sourceCode: '来源编码',
  streamCode: '价值流编码',
  flowName: '任务名称',
  businessRole: '参与角色',
  operationMode: '操作方式',
  primaryEntity: '主责实体',
  businessComponent: '业务组件',
  modelVersion: '模型版本',
  domainLevelName: '领域层级',
  department: '责任部门',
  departments: '相关部门',
  executiveRole: '执行角色',
  systems: '关联系统',
  serviceClass: '服务分类',
  capabilityText: '能力描述',
  cycle: '周期',
  owner: '责任人',
  description: '说明',
  system: '关联系统',
  trigger: '触发事件',
  inputs: '输入实体',
  outputs: '输出实体',
  startBoundary: '起点',
  endBoundary: '终点',
}

const HIDDEN_ATTRS = new Set([
  'flow',
  'valueStreamId',
  'valueStreamCode',
  'parentId',
  'synthetic',
  'hasModelDiagram',
  'diagramCount',
  'topic',
  'level',
  'processKind',
  'rawOrderNo',
])

const EXTRA_ORDER = [
  'domainName',
  'valueStreamName',
  'valueStreamCode',
  'streamCode',
  'standardCode',
  'sourceCode',
  'orderNo',
  'modelVersion',
  'domainLevelName',
  'serviceClass',
  'executiveRole',
  'departments',
  'department',
  'systems',
  'system',
  'capabilityText',
  'cycle',
  'owner',
  'description',
  'trigger',
]

function padNumber(value: number): string {
  return value < 10 ? `0${value}` : String(value)
}

export function compareOrderNo(a: unknown, b: unknown): number {
  const left = String(a ?? '').trim()
  const right = String(b ?? '').trim()
  if (!left && !right) return 0
  if (!left) return 1
  if (!right) return -1
  const leftParts = left.split('-')
  const rightParts = right.split('-')
  const length = Math.min(leftParts.length, rightParts.length)
  for (let index = 0; index < length; index += 1) {
    const lp = leftParts[index]
    const rp = rightParts[index]
    const ln = Number(lp)
    const rn = Number(rp)
    if (Number.isFinite(ln) && Number.isFinite(rn) && ln !== rn) return ln - rn
    const compared = lp.localeCompare(rp, 'zh-CN', { numeric: true })
    if (compared !== 0) return compared
  }
  return leftParts.length - rightParts.length
    || left.localeCompare(right, 'zh-CN', { numeric: true })
}

export function naturalSortAssets<T extends Asset>(list: T[], orderKey = 'orderNo'): T[] {
  return [...list].sort((a, b) => {
    const byOrder = compareOrderNo(a.attributes?.[orderKey], b.attributes?.[orderKey])
    if (byOrder !== 0) return byOrder
    const byName = String(a.name || '').localeCompare(String(b.name || ''), 'zh-CN')
    if (byName !== 0) return byName
    return String(a.code || '').localeCompare(String(b.code || ''), 'zh-CN')
  })
}

export function displayValue(value: unknown): string {
  if (value == null) return ''
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (Array.isArray(value)) {
    return value.map((item) => displayValue(item)).filter((item) => item !== '').join('、')
  }
  if (typeof value === 'object') return ''
  const text = String(value).trim()
  if (!text || text === '/' || text === '-' || text === '—') return ''
  return text
}

export function firstText(...values: unknown[]): string {
  for (const value of values) {
    const text = displayValue(value)
    if (text) return text
  }
  return ''
}

export function buildAttrRows(asset: Asset | null | undefined, primaryKeys?: string[] | null): AttrRow[] {
  const attrs = (asset?.attributes || {}) as Data
  if (primaryKeys) {
    const rows: AttrRow[] = []
    for (const key of primaryKeys) {
      const value = displayValue(attrs[key])
      if (!value) continue
      rows.push({ key, label: PROCESS_FIELD_LABELS[key] || key, value })
    }
    return rows
  }
  const rows: AttrRow[] = []
  const seen = new Set<string>()
  const push = (key: string) => {
    if (seen.has(key) || HIDDEN_ATTRS.has(key)) return
    const value = displayValue(attrs[key])
    if (!value) return
    seen.add(key)
    rows.push({ key, label: PROCESS_FIELD_LABELS[key] || key, value })
  }
  for (const key of EXTRA_ORDER) push(key)
  for (const key of Object.keys(attrs)) push(key)
  return rows
}

export function buildTaskRoleLanes(tasks: Asset[]): { laneName: string; tasks: Asset[] }[] {
  const sorted = naturalSortAssets(tasks)
  const lanes = new Map<string, Asset[]>()
  for (const task of sorted) {
    const raw = String(task.attributes?.businessRole ?? '').trim()
    // 按参与角色原文整串分组，不拆分“/”复合角色：保证规则确定性，便于后续批量导入算法复用。
    const laneName = raw && raw !== '/' ? raw : '未指定角色'
    if (!lanes.has(laneName)) lanes.set(laneName, [])
    lanes.get(laneName)!.push(task)
  }
  return [...lanes.entries()].map(([laneName, list]) => ({ laneName, tasks: list }))
}

export function buildStructuralFlow(activity: Asset, tasks: Asset[]): StructuralResult {
  const sorted = naturalSortAssets(tasks)
  const groups = buildTaskRoleLanes(sorted)
  const nodeW = 156
  const nodeH = 54
  const nodeGap = 36
  const labelW = 128
  const left = labelW + 28
  const top = 14
  const laneH = 92
  const bottom = 18
  const columns = Math.max(1, sorted.length)
  const width = Math.max(920, left + columns * (nodeW + nodeGap) - nodeGap + 26)
  const height = top + Math.max(1, groups.length) * laneH + bottom
  const lanes: FlowLane[] = groups.map((group, index) => ({
    id: `lane-${index + 1}`,
    name: group.laneName,
    x: 0,
    y: top + index * laneH,
    w: width,
    h: laneH,
    labelX: 0,
    labelW,
  }))
  const laneIndexByName = new Map(groups.map((group, index) => [group.laneName, index]))
  const nodes: FlowNode[] = []
  const edges: FlowEdge[] = []
  const taskByNodeId: Record<string, Asset> = {}
  sorted.forEach((task, index) => {
    const rawRole = String(task.attributes?.businessRole ?? '').trim()
    const laneName = rawRole && rawRole !== '/' ? rawRole : '未指定角色'
    const laneIndex = laneIndexByName.get(laneName) ?? 0
    const nodeId = `task-${String(task.id)}`
    const flowName = firstText(task.attributes?.flowName, task.name) || '未命名任务'
    nodes.push({
      id: nodeId,
      rawId: String(task.id),
      type: 'task',
      name: flowName,
      x: left + index * (nodeW + nodeGap),
      y: top + laneIndex * laneH + (laneH - nodeH) / 2,
      w: nodeW,
      h: nodeH,
      shape: 'round',
      laneId: `lane-${laneIndex + 1}`,
    })
    taskByNodeId[nodeId] = task
    if (index > 0) {
      edges.push({
        id: `seq-${index}`,
        from: nodes[index - 1].id,
        to: nodeId,
        arrowEnd: true,
        type: 'sequence',
      })
    }
  })
  return {
    flow: {
      title: `${activity.name} · 结构泳道图`,
      width,
      height,
      lanes,
      nodes,
      edges,
      annotations: [],
    },
    taskByNodeId,
  }
}

export function flowNodeTypeLabel(type: string): string {
  return FLOW_NODE_TYPE_LABELS[type] || type || '节点'
}

export function levelOf(asset: Asset | null | undefined): string {
  const level = asset?.attributes?.level
  return typeof level === 'string' ? level : ''
}

export function sequenceSuffix(order: unknown): string {
  const raw = String(order ?? '').trim()
  if (!raw) return '—'
  const parts = raw.split('-')
  return padNumber(Number(parts[parts.length - 1]) || 0)
}

export function csvCell(value: unknown): string {
  const text = String(value ?? '')
  if (/[",\r\n]/.test(text)) return `"${text.replace(/"/g, '""')}"`
  return text
}

export function safeFileName(value: string): string {
  return (value || '流程清单').replace(/[\\/:*?"<>|\r\n]+/g, '_').replace(/\s+/g, ' ').trim().slice(0, 80) || '流程清单'
}
