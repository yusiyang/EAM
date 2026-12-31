import { api, type Asset } from './api'

/** ER 源图专题名与当前 51 个业务领域名称不一致时的显式归并。 */
export const ER_TOPIC_DOMAIN_ALIASES: Record<string, string> = {
  资产负债: '资金统筹管理',
  流动性风险: '资金统筹管理',
  战略风险: '战略管理',
  现金实物管理: '办公综合',
  声誉风险管理: '声誉风险',
  同业存单投资: '同业存单',
}

export function domainForErTopic(topic?: string | null): string {
  const value = String(topic || '').trim()
  return ER_TOPIC_DOMAIN_ALIASES[value] || value
}

export interface ErDiagramSummary {
  id: string
  name: string
  topic: string
  version: number
  sourceFileName?: string
  payload?: Record<string, unknown>
}

export interface ErField {
  name: string
  ordinal?: number
  pk?: boolean
  fk?: boolean
  type?: string | null
  definition?: string | null
}

export interface ErCard {
  key: string
  title: string
  core?: boolean
  entityId?: string | null
  fields?: ErField[]
  bbox?: { x?: number; y?: number; w?: number; h?: number }
}

export interface ErNode {
  id: string
  label?: string
  style?: string
  x?: number
  y?: number
  w?: number
  h?: number
}

export interface ErEdge {
  id: string
  source?: string
  target?: string
  label?: string
  cardinality?: string
}

export interface ErPage {
  pageNo: number
  name: string
  topic?: string
  cards?: ErCard[]
  nodes?: ErNode[]
  edges?: ErEdge[]
  objects?: string[]
}

export interface ErObjectRef {
  name: string
  targetId?: string
  matched?: boolean
}

export interface ErDiagramDetail extends ErDiagramSummary {
  baselineId?: string
  pages: ErPage[]
  payload?: {
    topic?: string
    sourceFileName?: string
    objectRefs?: ErObjectRef[]
    [key: string]: unknown
  }
}

export interface ErObjectOccurrence {
  diagramId: string
  diagramName: string
  topic: string
  domain: string
  pageNo: number
  nodeId: string
  objectName: string
}

export interface DomainErRouteOptions {
  diagramId?: string
  entityId?: string
  objectId?: string
  pageNo?: number | string
}

export function domainErTarget(domain: string, options: DomainErRouteOptions = {}) {
  const query: Record<string, string> = { tab: 'process', domain: domain.trim(), page: 'er' }
  if (options.diagramId) query.erDiagram = options.diagramId
  if (options.entityId) query.erEntity = options.entityId
  if (options.objectId) query.erObject = options.objectId
  if (options.pageNo) query.erPage = String(options.pageNo)
  return { path: '/business', query }
}

export function erDetailContext(domain: string, diagramId: string, pageNo?: number | string) {
  const query: Record<string, string> = {
    from: 'er',
    erDomain: domain.trim(),
    erDiagram: diagramId,
  }
  if (pageNo) query.erPage = String(pageNo)
  return query
}

export function normalizeErObjectName(value: unknown): string {
  return String(value || '').trim().replace(/^@+/, '').replace(/\s+/g, '')
}

export function erObjectCanonicalName(nodeId: string): string {
  return normalizeErObjectName(nodeId.replace(/^bo_/, ''))
}

export function erObjectLabelParts(node: ErNode | undefined, fallbackName: string): { title: string; description: string } {
  const lines = String(node?.label || '')
    .split(/\r?\n+/)
    .map((line) => line.trim())
    .filter(Boolean)
  const title = fallbackName || lines[0]?.replace(/^[①-⑳\d\s]+/, '').trim() || '业务对象'
  const description = lines.length > 1 ? lines.slice(1).join('\n') : lines[0] && lines[0] !== title ? lines[0] : ''
  return { title, description }
}

const CACHE_TTL = 5 * 60_000
type CacheEntry<T> = { data: T; savedAt: number }
const diagramListCache = new Map<string, CacheEntry<ErDiagramSummary[]>>()
const diagramDetailCache = new Map<string, CacheEntry<ErDiagramDetail>>()
let objectCatalogCache: CacheEntry<Asset[]> | null = null

function fresh<T>(entry: CacheEntry<T> | null | undefined): T | undefined {
  return entry && Date.now() - entry.savedAt < CACHE_TTL ? entry.data : undefined
}

export function clearDomainErCache() {
  diagramListCache.clear()
  diagramDetailCache.clear()
  objectCatalogCache = null
  objectIndexTask = null
}

export async function fetchErDiagramList(
  baselineId = '', signal?: AbortSignal, force = false,
): Promise<ErDiagramSummary[]> {
  if (!force) {
    const cached = fresh(diagramListCache.get(baselineId))
    if (cached) return cached
  }
  const query = `?page=1&pageSize=100${baselineId ? `&baselineId=${encodeURIComponent(baselineId)}` : ''}`
  const result = await api<{ items?: ErDiagramSummary[]; total?: number }>(`/er/diagrams${query}`, {
    signal, timeout: 60000,
  })
  const items = Array.isArray(result.items) ? result.items : []
  diagramListCache.set(baselineId, { data: items, savedAt: Date.now() })
  return items
}

export async function fetchDomainErDiagrams(
  domainName: string, baselineId = '', signal?: AbortSignal, force = false,
): Promise<ErDiagramSummary[]> {
  const items = await fetchErDiagramList(baselineId, signal, force)
  return items.filter((item) => domainForErTopic(item.topic) === domainName.trim())
}

export async function fetchErDiagramDetail(
  id: string, baselineId = '', signal?: AbortSignal, force = false,
): Promise<ErDiagramDetail> {
  const key = `${baselineId}|${id}`
  if (!force) {
    const cached = fresh(diagramDetailCache.get(key))
    if (cached) return cached
  }
  const query = baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''
  const result = await api<ErDiagramDetail>(`/er/diagrams/${encodeURIComponent(id)}${query}`, {
    signal, timeout: 120000,
  })
  const data: ErDiagramDetail = {
    ...result,
    pages: Array.isArray(result.pages) ? result.pages : [],
  }
  diagramDetailCache.set(key, { data, savedAt: Date.now() })
  return data
}

export async function fetchBusinessObjectCatalog(
  signal?: AbortSignal, force = false,
): Promise<Asset[]> {
  if (!force) {
    const cached = fresh(objectCatalogCache)
    if (cached) return cached
  }
  const all: Asset[] = []
  for (let page = 1; page <= 10; page++) {
    const result = await api<{ items?: Asset[]; total?: number }>(
      `/modeling/assets?domain=BUSINESS&types=BUSINESS_OBJECT&page=${page}&pageSize=200`,
      { signal, timeout: 60000 },
    )
    const items = Array.isArray(result.items) ? result.items : []
    all.push(...items)
    const total = Number(result.total || all.length)
    if (!items.length || all.length >= total) break
  }
  const data = all.filter((item) => item.type === 'BUSINESS_OBJECT')
  objectCatalogCache = { data, savedAt: Date.now() }
  return data
}

export function resolveErObjectAsset(
  nodeId: string,
  catalog: Asset[],
  objectRefs: ErObjectRef[] = [],
): Asset | undefined {
  const canonical = erObjectCanonicalName(nodeId)
  const exact = catalog.find((item) => normalizeErObjectName(item.name) === canonical)
  if (exact) return exact
  const ref = objectRefs.find((item) =>
    item.targetId && normalizeErObjectName(item.name) === canonical)
  if (ref?.targetId) return catalog.find((item) => String(item.id) === String(ref.targetId))
  return undefined
}

async function allDiagramDetails(baselineId = '', signal?: AbortSignal): Promise<ErDiagramDetail[]> {
  const summaries = await fetchErDiagramList(baselineId, signal)
  const details: Array<ErDiagramDetail | null> = new Array(summaries.length).fill(null)
  let next = 0
  async function worker() {
    for (;;) {
      if (signal?.aborted) throw new DOMException('Aborted', 'AbortError')
      const index = next++
      if (index >= summaries.length) return
      details[index] = await fetchErDiagramDetail(summaries[index].id, baselineId, signal)
    }
  }
  await Promise.all(Array.from({ length: Math.min(6, Math.max(1, summaries.length)) }, () => worker()))
  return details.filter((item): item is ErDiagramDetail => Boolean(item))
}

/** 业务对象本身没有 ER occurrence 接口；通过 39 张图纸的 bo_ 节点反向定位所属图纸。 */
export async function findBusinessObjectErOccurrences(
  object: Pick<Asset, 'id' | 'name'>,
  baselineId = '', signal?: AbortSignal,
): Promise<ErObjectOccurrence[]> {
  const targetNames = new Set([normalizeErObjectName(object.name)])
  const details = await allDiagramDetails(baselineId, signal)
  const hits: ErObjectOccurrence[] = []
  const seen = new Set<string>()
  for (const diagram of details) {
    const refs = diagram.payload?.objectRefs || []
    for (const ref of refs) {
      if (ref.targetId && String(ref.targetId) === String(object.id)) {
        targetNames.add(normalizeErObjectName(ref.name))
      }
    }
    for (const page of diagram.pages || []) {
      for (const node of page.nodes || []) {
        if (!node.id.startsWith('bo_')) continue
        if (!targetNames.has(erObjectCanonicalName(node.id))) continue
        const key = `${diagram.id}|${page.pageNo}|${node.id}`
        if (seen.has(key)) continue
        seen.add(key)
        const topic = String(diagram.topic || page.topic || '')
        hits.push({
          diagramId: String(diagram.id),
          diagramName: diagram.name,
          topic,
          domain: domainForErTopic(topic),
          pageNo: Number(page.pageNo || 1),
          nodeId: node.id,
          objectName: object.name,
        })
      }
    }
  }
  return hits
}

interface ErObjectIndexEntry {
  topic: string
  nodeId: string
}

interface ErObjectIndexFile {
  objects?: Record<string, ErObjectIndexEntry[]>
}

interface ErIndexCandidateGroup {
  summary: ErDiagramSummary
  nodeIds: Set<string>
}

let objectIndexTask: Promise<Record<string, ErObjectIndexEntry[]>> | null = null

async function fetchErObjectIndex(): Promise<Record<string, ErObjectIndexEntry[]>> {
  if (!objectIndexTask) {
    objectIndexTask = fetch(`${import.meta.env.BASE_URL}er-object-index.json`)
      .then(async (response) => {
        if (!response.ok) throw new Error(`未找到业务对象ER图索引（${response.status}）`)
        const data = await response.json() as ErObjectIndexFile
        return data.objects && typeof data.objects === 'object' ? data.objects : {}
      })
      .catch((failure) => {
        objectIndexTask = null
        throw failure
      })
  }
  return objectIndexTask
}

async function resolveErObjectIndexCandidates(
  object: Pick<Asset, 'name'>,
  baselineId: string,
  signal?: AbortSignal,
): Promise<ErIndexCandidateGroup[] | null> {
  const [index, summaries] = await Promise.all([
    fetchErObjectIndex(),
    fetchErDiagramList(baselineId, signal),
  ])
  const entries = index[normalizeErObjectName(object.name)]
  if (!entries?.length) return null
  const byTopic = new Map<string, ErDiagramSummary[]>()
  for (const summary of summaries) {
    const list = byTopic.get(summary.topic) || []
    list.push(summary)
    byTopic.set(summary.topic, list)
  }
  const groups = new Map<string, ErIndexCandidateGroup>()
  for (const entry of entries) {
    for (const summary of byTopic.get(entry.topic) || []) {
      const key = String(summary.id)
      const group = groups.get(key) || { summary, nodeIds: new Set<string>() }
      group.nodeIds.add(entry.nodeId)
      groups.set(key, group)
    }
  }
  return groups.size ? [...groups.values()] : null
}

function erOccurrencesInDiagram(
  diagram: ErDiagramDetail,
  group: ErIndexCandidateGroup,
  objectName: string,
): ErObjectOccurrence[] {
  const topic = String(diagram.topic || diagram.payload?.topic || group.summary.topic || '')
  const hits: ErObjectOccurrence[] = []
  const seen = new Set<string>()
  for (const page of diagram.pages || []) {
    for (const node of page.nodes || []) {
      if (!group.nodeIds.has(node.id)) continue
      const key = `${diagram.id}|${page.pageNo}|${node.id}`
      if (seen.has(key)) continue
      seen.add(key)
      hits.push({
        diagramId: String(diagram.id),
        diagramName: diagram.name || group.summary.name,
        topic,
        domain: domainForErTopic(topic),
        pageNo: Number(page.pageNo || 1),
        nodeId: node.id,
        objectName,
      })
    }
  }
  return hits
}

/**
 * 先用静态索引定位候选图纸，只加载第一张命中的图纸详情，保证 ER 页签尽快出现。
 * 没有索引命中或索引过期时返回 null，调用方继续走全量扫描兜底。
 */
export async function findBusinessObjectErFirstOccurrences(
  object: Pick<Asset, 'name'>,
  baselineId = '',
  signal?: AbortSignal,
  preferredDiagramId = '',
): Promise<ErObjectOccurrence[] | null> {
  let groups: ErIndexCandidateGroup[] | null
  try {
    groups = await resolveErObjectIndexCandidates(object, baselineId, signal)
  } catch (failure) {
    if (signal?.aborted) throw failure
    return null
  }
  if (!groups?.length) return null
  if (preferredDiagramId) {
    const index = groups.findIndex((group) => String(group.summary.id) === String(preferredDiagramId))
    if (index > 0) groups.unshift(...groups.splice(index, 1))
  }
  for (const group of groups) {
    if (signal?.aborted) throw new DOMException('Aborted', 'AbortError')
    try {
      const detail = await fetchErDiagramDetail(String(group.summary.id), baselineId, signal)
      const hits = erOccurrencesInDiagram(detail, group, object.name)
      if (hits.length) return hits
    } catch (failure) {
      if (signal?.aborted) throw failure
    }
  }
  return null
}

/** 在后台补齐同一对象在其它候选领域ER图中的出现位置。 */
export async function findBusinessObjectErOccurrencesFromIndex(
  object: Pick<Asset, 'name'>,
  baselineId = '',
  signal?: AbortSignal,
): Promise<ErObjectOccurrence[] | null> {
  let groups: ErIndexCandidateGroup[] | null
  try {
    groups = await resolveErObjectIndexCandidates(object, baselineId, signal)
  } catch (failure) {
    if (signal?.aborted) throw failure
    return null
  }
  if (!groups?.length) return null
  const list = groups
  const hits: ErObjectOccurrence[] = []
  let next = 0
  async function worker() {
    for (;;) {
      const index = next++
      if (index >= list.length) return
      if (signal?.aborted) throw new DOMException('Aborted', 'AbortError')
      const group = list[index]
      try {
        const detail = await fetchErDiagramDetail(String(group.summary.id), baselineId, signal)
        hits.push(...erOccurrencesInDiagram(detail, group, object.name))
      } catch (failure) {
        if (signal?.aborted) throw failure
      }
    }
  }
  await Promise.all(Array.from({ length: Math.min(6, Math.max(1, list.length)) }, () => worker()))
  return hits
}
