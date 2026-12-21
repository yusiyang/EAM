import { ApiError, api, list, segment, type Asset, type Data } from './api'
import {
  compareOrderNo,
  type ProcessDiagram,
  type ProcessScenarioDetail,
  type ProcessScenarioSummary,
  type ProcessScenariosPayload,
} from './processModel'

const ORDER = /^\d+(?:-\d+)*$/
const L2_ORDER = /^\d+$/
const L3_ORDER = /^\d+(?:-\d+){2,}$/
const L4_ORDER = /^\d+(?:-\d+){3,}$/
const FOLDER_PREFIX = /^(\d+)[-_]/
const LEVEL_LABEL = /^[\u4e00-\u9fa5A-Za-z]{2,8}领域$/
const INSTRUCTION_STARTS = ['填写', '说明', '示例', '采用', '动宾结构', '依据：', '按“', '按"', '当前已确认', '释义']
const INSTRUCTION_CONTAINS = ['必填', '命名，须', '《价值流清单》', '业务动作']
const INSTRUCTION_NUMBERED = /^\d+[.、）)].*(必填|示例|说明|格式|选择).*$/
const L4_SLIM_KEYS = ['level', 'topic', 'processKind', 'orderNo', 'rawOrderNo', 'flowName', 'pds', 'businessRole', 'operationMode', 'primaryEntity']
const ROLE_SLIM_KEYS = ['topic', 'domainName', 'purpose', 'definition']

interface GraphNode {
  id?: unknown
  code?: unknown
  name?: unknown
  domain?: unknown
  type?: unknown
  status?: unknown
  version?: unknown
  orgId?: unknown
  updatedAt?: unknown
  attributes?: unknown
}

interface GraphEdge {
  sourceId?: unknown
  targetId?: unknown
  type?: unknown
}

interface GraphResponse {
  nodes?: GraphNode[]
  edges?: GraphEdge[]
}

interface ScenarioBucket {
  valueStreams: number
  activities: number
  tasks: number
  roles: number
}

type LegacyAsset = Asset & { id: string }

interface LegacyIndex {
  nodes: LegacyAsset[]
  byId: Map<string, LegacyAsset>
  partOf: Map<string, string[]>
  orders: Map<string, number>
}

export interface LegacyScenarioResult {
  detail: ProcessScenarioDetail
  diagramsByActivity: Map<string, ProcessDiagram[]>
}

const indexCache = new Map<string, Promise<LegacyIndex>>()

function abortError(): DOMException {
  return new DOMException('Aborted', 'AbortError')
}

function isAbort(error: unknown): boolean {
  return (error instanceof DOMException && error.name === 'AbortError')
    || (error instanceof Error && error.name === 'AbortError')
}

function throwIfAborted(signal?: AbortSignal) {
  if (signal?.aborted) throw abortError()
}

function text(attrs: Data | undefined, key: string): string {
  const value = attrs?.[key]
  return value == null ? '' : String(value)
}

function instruction(value: string): boolean {
  const safe = value.trim()
  if (!safe) return true
  if (INSTRUCTION_STARTS.some((start) => safe.startsWith(start))) return true
  if (INSTRUCTION_CONTAINS.some((part) => safe.includes(part))) return true
  return INSTRUCTION_NUMBERED.test(safe)
}

function cleanProcess(asset: Asset): boolean {
  const attrs = asset.attributes || {}
  const name = String(asset.name || '').trim()
  const topic = text(attrs, 'topic').trim()
  if (!topic || !name || instruction(name) || instruction(topic)) return false
  const kind = text(attrs, 'processKind').trim()
  const order = text(attrs, 'orderNo').trim()
  if (!ORDER.test(order)) return false
  const level = text(attrs, 'level').trim()
  if (level === 'L2') return kind === 'VALUE_STREAM' && L2_ORDER.test(order)
  if (level === 'L3') {
    return kind === 'ACTIVITY' && L3_ORDER.test(order)
      && !(text(attrs, 'valueStreamCode').trim() === '' && text(attrs, 'valueStreamName').trim() === '')
  }
  if (level === 'L4') return kind === 'TASK' && L4_ORDER.test(order)
  return false
}

function cleanDomain(asset: Asset): boolean {
  const attrs = asset.attributes || {}
  const topic = text(attrs, 'topic').trim()
  const name = String(asset.name || '').trim()
  const level = text(attrs, 'domainLevelName').trim()
  return Boolean(topic) && name === topic && !instruction(name) && Boolean(level) && LEVEL_LABEL.test(level)
}

function cleanRole(asset: Asset): boolean {
  const attrs = asset.attributes || {}
  const name = String(asset.name || '').trim()
  const topic = text(attrs, 'topic').trim()
  const domain = text(attrs, 'domainName').trim()
  return Boolean(name) && Boolean(topic) && topic === domain && !instruction(name) && !instruction(topic)
}

function formatOrder(order: number): string {
  return order >= 100 ? String(order) : String(order).padStart(2, '0')
}

function pathOrder(relativePath: string): number | null {
  const segments = relativePath.replace(/\\/g, '/').split('/')
  for (let i = segments.length - 2; i >= 0; i -= 1) {
    const matcher = FOLDER_PREFIX.exec(segments[i].trim())
    if (matcher) {
      const value = Number.parseInt(matcher[1], 10)
      return Number.isFinite(value) ? value : null
    }
  }
  return null
}

function normalizeNode(node: GraphNode): LegacyAsset {
  const rawAttrs = node.attributes
  const attributes: Data = rawAttrs && typeof rawAttrs === 'object' && !Array.isArray(rawAttrs)
    ? { ...(rawAttrs as Data) }
    : {}
  const normalized: LegacyAsset = {
    id: String(node.id ?? ''),
    code: String(node.code ?? ''),
    name: String(node.name ?? ''),
    domain: (typeof node.domain === 'string' ? node.domain : 'BUSINESS') as Asset['domain'],
    type: String(node.type ?? ''),
    status: String(node.status ?? 'ACTIVE'),
    version: typeof node.version === 'number' || typeof node.version === 'string' ? node.version : 1,
    orgId: String(node.orgId ?? ''),
    attributes,
  }
  if (typeof node.updatedAt === 'string') normalized.updatedAt = node.updatedAt
  return normalized
}

async function fetchScenarioOrders(baseline: string): Promise<Map<string, number>> {
  const orders = new Map<string, number>()
  try {
    const batches = list(await api<Data[] | { items: Data[] }>('/imports?limit=100', { timeout: 8000 }))
    const sorted = [...batches].sort((left, right) => String(right.createdAt || '').localeCompare(String(left.createdAt || '')))
    const batch = baseline
      ? sorted.find((item) => String(item.publishedBaselineId || '') === baseline)
      : sorted.find((item) => String(item.state || '') === 'PUBLISHED') || sorted.find((item) => Boolean(item.publishedBaselineId))
    if (!batch || batch.id == null) return orders
    const files = list(await api<Data[] | { items: Data[] }>(`/imports/${segment(String(batch.id))}/files`, { timeout: 15000 }))
    for (const file of files) {
      const topic = typeof file.topic === 'string' ? file.topic.trim() : ''
      const relativePath = typeof file.relativePath === 'string' ? file.relativePath : ''
      if (!topic || !relativePath) continue
      const order = pathOrder(relativePath)
      if (order == null) continue
      const previous = orders.get(topic)
      if (previous == null || order < previous) orders.set(topic, order)
    }
  } catch {
    // 目录序号属于增强信息，读取失败时降级为无序号，不阻塞场景加载。
  }
  return orders
}

function getLegacyIndex(baseline: string): Promise<LegacyIndex> {
  const cached = indexCache.get(baseline)
  if (cached) return cached
  const promise = (async () => {
    const query = `businessView=process&processTree=true${baseline ? `&baselineId=${encodeURIComponent(baseline)}` : ''}`
    const [graph, orders] = await Promise.all([
      api<GraphResponse>(`/modeling/graph?${query}`, { timeout: 90000 }),
      fetchScenarioOrders(baseline),
    ])
    const types = new Set(['PROCESS', 'DOMAIN', 'BUSINESS_ROLE'])
    const nodes = (Array.isArray(graph?.nodes) ? graph.nodes : [])
      .filter((node) => types.has(String(node.type || '')))
      .map(normalizeNode)
    const byId = new Map(nodes.map((node) => [node.id, node]))
    const partOf = new Map<string, string[]>()
    for (const edge of Array.isArray(graph?.edges) ? graph.edges : []) {
      if (String(edge.type || '') !== 'PART_OF') continue
      const source = String(edge.sourceId ?? '')
      const target = String(edge.targetId ?? '')
      if (!source || !target) continue
      const targets = partOf.get(source)
      if (targets) targets.push(target)
      else partOf.set(source, [target])
    }
    return { nodes, byId, partOf, orders }
  })()
  indexCache.set(baseline, promise)
  promise.catch(() => {
    if (indexCache.get(baseline) === promise) indexCache.delete(baseline)
  })
  return promise
}

export function clearLegacyProcessCache(baseline = '') {
  if (!baseline) {
    indexCache.clear()
    return
  }
  indexCache.delete(baseline)
}

export function isMissingEndpoint(error: unknown): boolean {
  if (!(error instanceof ApiError) || error.status !== 404) return false
  const payload = error.payload || {}
  if (typeof payload.message === 'string') return false
  const detail = typeof payload.detail === 'string' ? payload.detail : ''
  if (detail.includes('No static resource')) return true
  return payload.type === 'about:blank' && payload.title === 'Not Found'
}

function buildScenariosPayload(index: LegacyIndex, baseline: string): ProcessScenariosPayload {
  const buckets = new Map<string, ScenarioBucket>()
  const bucketOf = (topic: string) => {
    let bucket = buckets.get(topic)
    if (!bucket) {
      bucket = { valueStreams: 0, activities: 0, tasks: 0, roles: 0 }
      buckets.set(topic, bucket)
    }
    return bucket
  }
  for (const node of index.nodes) {
    if (node.type === 'PROCESS') {
      if (!cleanProcess(node)) continue
      const attrs = node.attributes || {}
      const topic = text(attrs, 'topic').trim()
      const level = text(attrs, 'level').trim()
      const bucket = bucketOf(topic)
      if (level === 'L2') bucket.valueStreams += 1
      else if (level === 'L3') bucket.activities += 1
      else if (level === 'L4') bucket.tasks += 1
    } else if (node.type === 'BUSINESS_ROLE') {
      if (!cleanRole(node)) continue
      bucketOf(text(node.attributes || {}, 'topic').trim()).roles += 1
    }
  }
  const scenarios: ProcessScenarioSummary[] = [...buckets.entries()].map(([topic, bucket]) => {
    const explicit = index.orders.get(topic)
    return {
      topic,
      order: explicit != null ? formatOrder(explicit) : null,
      valueStreams: bucket.valueStreams,
      activities: bucket.activities,
      tasks: bucket.tasks,
      roles: bucket.roles,
      diagrams: null,
      coveredActivities: null,
      missingDiagramActivities: null,
    }
  })
  scenarios.sort((left, right) => {
    const lo = index.orders.get(left.topic)
    const ro = index.orders.get(right.topic)
    if (lo != null || ro != null) {
      if (lo == null) return 1
      if (ro == null) return -1
      if (lo !== ro) return lo - ro
    }
    return left.topic < right.topic ? -1 : left.topic > right.topic ? 1 : 0
  })
  const totals = {
    scenarios: scenarios.length,
    valueStreams: scenarios.reduce((sum, item) => sum + item.valueStreams, 0),
    activities: scenarios.reduce((sum, item) => sum + item.activities, 0),
    tasks: scenarios.reduce((sum, item) => sum + item.tasks, 0),
    roles: scenarios.reduce((sum, item) => sum + item.roles, 0),
    diagrams: null,
    coveredActivities: null,
  }
  return {
    baselineId: baseline || null,
    current: !baseline,
    historical: Boolean(baseline),
    totals,
    scenarios,
  }
}

export async function legacyScenarios(baseline: string): Promise<ProcessScenariosPayload> {
  const index = await getLegacyIndex(baseline)
  return buildScenariosPayload(index, baseline)
}

function copyScalars(attrs: Data, keys?: string[]): Data {
  const out: Data = {}
  if (keys) {
    for (const key of keys) {
      const value = attrs[key]
      if (value !== undefined && value !== null) out[key] = value
    }
    return out
  }
  for (const [key, value] of Object.entries(attrs)) {
    if (key === 'flow' || value === undefined || value === null) continue
    out[key] = value
  }
  return out
}

function hasModelDiagram(attrs: Data): boolean {
  const flow = attrs.flow
  if (!flow || typeof flow !== 'object' || Array.isArray(flow)) return false
  const doc = flow as Data
  return Array.isArray(doc.nodes) && doc.nodes.length > 0 && Array.isArray(doc.edges) && doc.edges.length > 0
}

function partOfTarget(index: LegacyIndex, sourceId: string, candidates: { has: (key: string) => boolean }): string | undefined {
  for (const target of index.partOf.get(sourceId) || []) {
    if (candidates.has(target)) return target
  }
  return undefined
}

function compareAssets(left: Asset, right: Asset): number {
  const ordered = compareOrderNo(text(left.attributes, 'orderNo'), text(right.attributes, 'orderNo'))
  if (ordered !== 0) return ordered
  if (left.name !== right.name) return left.name < right.name ? -1 : 1
  return left.code < right.code ? -1 : left.code > right.code ? 1 : 0
}

function preferDomain(candidate: Asset, current: Asset): boolean {
  const left = text(candidate.attributes, 'definition').trim() ? 1 : 0
  const right = text(current.attributes, 'definition').trim() ? 1 : 0
  if (left !== right) return left > right
  if (candidate.code !== current.code) return candidate.code < current.code
  return candidate.id < current.id
}

async function mapLimit<T>(items: T[], limit: number, worker: (item: T) => Promise<void>): Promise<void> {
  let cursor = 0
  const runners = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (true) {
      const index = cursor
      cursor += 1
      if (index >= items.length) return
      await worker(items[index])
    }
  })
  await Promise.all(runners)
}

function sortDiagrams(rows: ProcessDiagram[]): ProcessDiagram[] {
  return [...rows].sort((left, right) => {
    const pageDiff = Number(left.slideNo ?? 0) - Number(right.slideNo ?? 0)
    return pageDiff !== 0 ? pageDiff : String(left.id).localeCompare(String(right.id))
  })
}

export async function legacyScenario(topic: string, baseline: string, signal?: AbortSignal): Promise<LegacyScenarioResult> {
  const index = await getLegacyIndex(baseline)
  throwIfAborted(signal)
  const current = !baseline
  const valueStreams: LegacyAsset[] = []
  const activities: LegacyAsset[] = []
  const tasks: LegacyAsset[] = []
  const roles: LegacyAsset[] = []
  let domain: Asset | null = null
  for (const node of index.nodes) {
    const attrs = node.attributes || {}
    if (text(attrs, 'topic').trim() !== topic) continue
    if (node.type === 'PROCESS') {
      if (!cleanProcess(node)) continue
      const level = text(attrs, 'level').trim()
      if (level === 'L2') valueStreams.push(node)
      else if (level === 'L3') activities.push(node)
      else if (level === 'L4') tasks.push(node)
    } else if (node.type === 'DOMAIN') {
      if (!cleanDomain(node)) continue
      if (!domain || preferDomain(node, domain)) domain = node
    } else if (node.type === 'BUSINESS_ROLE') {
      if (cleanRole(node)) roles.push(node)
    }
  }
  valueStreams.sort(compareAssets)
  activities.sort(compareAssets)
  tasks.sort(compareAssets)
  roles.sort((left, right) => {
    if (left.name !== right.name) return left.name < right.name ? -1 : 1
    return left.code < right.code ? -1 : left.code > right.code ? 1 : 0
  })

  const valueStreamIds = new Map<string, string>()
  const valueStreamNames = new Map<string, string>()
  const put = (map: Map<string, string>, key: string, value: string) => {
    if (key && !map.has(key)) map.set(key, value)
  }
  for (const stream of valueStreams) {
    const attrs = stream.attributes || {}
    put(valueStreamIds, stream.code, stream.id)
    put(valueStreamIds, stream.id, stream.id)
    put(valueStreamIds, text(attrs, 'standardCode').trim(), stream.id)
    const streamCode = text(attrs, 'streamCode').trim()
    if (streamCode && streamCode !== '/') put(valueStreamIds, streamCode, stream.id)
    put(valueStreamNames, stream.name.trim(), stream.id)
  }
  const activityIds = new Set(activities.map((activity) => activity.id))
  const activityOrders = new Map<string, string>()
  for (const activity of activities) {
    const order = text(activity.attributes || {}, 'orderNo')
    if (order && !activityOrders.has(order)) activityOrders.set(order, activity.id)
  }

  const diagramsByActivity = new Map<string, ProcessDiagram[]>()
  const counts = new Map<string, number>()
  if (current) {
    await mapLimit(activities, 6, async (activity) => {
      throwIfAborted(signal)
      let rows: ProcessDiagram[] = []
      try {
        const fetched = await api<ProcessDiagram[]>(`/modeling/assets/${segment(activity.id)}/process-diagrams`, {
          signal,
          timeout: 30000,
        })
        rows = Array.isArray(fetched) ? sortDiagrams(fetched) : []
      } catch (error) {
        if (isAbort(error) || signal?.aborted) throw isAbort(error) ? error : abortError()
        rows = []
      }
      diagramsByActivity.set(String(activity.id), rows)
      counts.set(String(activity.id), rows.length)
    })
  }
  throwIfAborted(signal)

  const valueStreamView = valueStreams.map((stream) => ({
    ...stream,
    attributes: copyScalars(stream.attributes || {}),
  }))
  let activityDiagrams = 0
  let activityCovered = 0
  const activityView = activities.map((activity) => {
    const attrs = activity.attributes || {}
    const out = copyScalars(attrs) as Data
    out.hasModelDiagram = hasModelDiagram(attrs)
    const streamCode = text(attrs, 'valueStreamCode').trim()
    const streamName = text(attrs, 'valueStreamName').trim()
    let parentId: string | undefined
    if (streamCode && streamCode !== '/') parentId = valueStreamIds.get(streamCode)
    if (!parentId && streamName) parentId = valueStreamNames.get(streamName)
    if (!parentId) parentId = partOfTarget(index, activity.id, valueStreamIds)
    if (parentId) out.valueStreamId = parentId
    if (current) {
      const count = counts.get(String(activity.id)) || 0
      out.diagramCount = count
      activityDiagrams += count
      if (count > 0) activityCovered += 1
    }
    return { ...activity, attributes: out }
  })
  const taskView = tasks.map((task) => {
    const attrs = task.attributes || {}
    const out = copyScalars(attrs, L4_SLIM_KEYS) as Data
    const order = text(attrs, 'orderNo')
    const split = order.lastIndexOf('-')
    let parentId = split > 0 ? activityOrders.get(order.slice(0, split)) : undefined
    if (!parentId) parentId = partOfTarget(index, task.id, activityIds)
    if (parentId) out.parentId = parentId
    return { ...task, attributes: out }
  })
  const roleView = roles.map((role) => ({
    ...role,
    attributes: copyScalars(role.attributes || {}, ROLE_SLIM_KEYS),
  }))
  const domainView = domain
    ? { ...domain, attributes: copyScalars(domain.attributes || {}) }
    : null
  const order = index.orders.get(topic)
  const detail: ProcessScenarioDetail = {
    baselineId: baseline || null,
    current,
    historical: !current,
    topic,
    order: order != null ? formatOrder(order) : null,
    domain: domainView,
    valueStreams: valueStreamView,
    activities: activityView,
    tasks: taskView,
    roles: roleView,
    diagram: current
      ? {
          available: true,
          total: activityDiagrams,
          coveredActivities: activityCovered,
          missingActivities: activities.length - activityCovered,
        }
      : { available: false, total: null, coveredActivities: null, missingActivities: null },
  }
  return { detail, diagramsByActivity }
}

export async function legacyAsset(baseline: string, id: string, signal?: AbortSignal): Promise<Asset> {
  const key = String(id)
  if (!baseline) {
    try {
      const current = await api<Asset>(`/modeling/assets/${segment(key)}`, { signal, timeout: 30000 })
      throwIfAborted(signal)
      if (current && current.id != null) return current
    } catch (error) {
      if (isAbort(error) || signal?.aborted) throw isAbort(error) ? error : abortError()
    }
  }
  const index = await getLegacyIndex(baseline)
  throwIfAborted(signal)
  const found = index.byId.get(key)
  if (!found) throw new Error('当前基线中未找到该流程资产，可能尚未纳入流程模型。')
  return found
}
