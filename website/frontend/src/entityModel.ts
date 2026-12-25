import { api, type Asset, type Data } from './api'
import { fetchDomainWorkspace, type DomainRecord } from './domainModel'

export interface EntityObjectRef {
  id: string
  code: string
  name: string
  subject: string
}

export interface EntitySummary {
  id: string
  code: string
  name: string
  version: number
  object: string
  core: boolean
  purpose: string
  description: string
  mode: string
  action: string
  source: string
}

export interface EntityWorkspace {
  baselineId?: string
  entities: EntitySummary[]
  objects: EntityObjectRef[]
}

export interface EntityRelationEdge {
  id: string
  sourceId: string
  targetId: string
  type: string
  key?: string
  name?: string
  rawType?: string
}

export interface EntityDomainDirectory {
  domains: DomainRecord[]
  byEntityName: Record<string, string[]>
}

// 实体列表、关系画布与 CRUD 共用同一份工作区数据；跨页签复用短暂缓存，避免切换时重复等待。
const ENTITY_CACHE_TTL = 60_000
const workspaceCache = new Map<string, { data: EntityWorkspace; savedAt: number }>()
const relationCache = new Map<string, { data: EntityRelationEdge[]; savedAt: number }>()
const domainDirectoryCache = new Map<string, { data: EntityDomainDirectory; savedAt: number }>()
const DOMAIN_DIRECTORY_STORAGE_PREFIX = 'eam.entity-domain-directory.v1:'
const DOMAIN_DIRECTORY_STORAGE_TTL = 5 * 60_000
function fresh<T>(cache: Map<string, { data: T; savedAt: number }>, key: string): T | undefined {
  const hit = cache.get(key)
  if (!hit || Date.now() - hit.savedAt >= ENTITY_CACHE_TTL) return undefined
  return hit.data
}
export function clearEntityModelCache() {
  workspaceCache.clear()
  relationCache.clear()
  domainDirectoryCache.clear()
  try {
    for (let index = sessionStorage.length - 1; index >= 0; index--) {
      const key = sessionStorage.key(index)
      if (key?.startsWith(DOMAIN_DIRECTORY_STORAGE_PREFIX)) sessionStorage.removeItem(key)
    }
  } catch {
    /* sessionStorage 不可用时仅清内存缓存 */
  }
}

function readDomainDirectoryStorage(key: string): EntityDomainDirectory | undefined {
  try {
    const raw = sessionStorage.getItem(DOMAIN_DIRECTORY_STORAGE_PREFIX + key)
    if (!raw) return undefined
    const value = JSON.parse(raw) as { savedAt: number; data: EntityDomainDirectory }
    if (!value?.data || Date.now() - value.savedAt >= DOMAIN_DIRECTORY_STORAGE_TTL) return undefined
    domainDirectoryCache.set(key, value)
    return value.data
  } catch {
    return undefined
  }
}

function writeDomainDirectoryStorage(key: string, data: EntityDomainDirectory) {
  try {
    sessionStorage.setItem(DOMAIN_DIRECTORY_STORAGE_PREFIX + key, JSON.stringify({ savedAt: Date.now(), data }))
  } catch {
    /* 存储空间不足时继续使用内存缓存 */
  }
}

/** 实体模型列表/关系画布的专用轻量数据：只返回实体、业务对象引用和实体关系。 */
export async function fetchEntityWorkspace(signal: AbortSignal, baselineId = '', force = false): Promise<EntityWorkspace> {
  if (!force) {
    const cached = fresh(workspaceCache, baselineId)
    if (cached) return cached
  }
  const query = baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''
  const result = await api<EntityWorkspace>(`/modeling/entities/workspace${query}`, { signal, timeout: 60000 })
  const data: EntityWorkspace = {
    baselineId: result?.baselineId,
    entities: Array.isArray(result?.entities) ? result.entities : [],
    objects: Array.isArray(result?.objects) ? result.objects : [],
  }
  workspaceCache.set(baselineId, { data, savedAt: Date.now() })
  return data
}

export async function fetchEntityRelations(signal: AbortSignal, baselineId = '', force = false): Promise<EntityRelationEdge[]> {
  if (!force) {
    const cached = fresh(relationCache, baselineId)
    if (cached) return cached
  }
  const query = baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''
  const result = await api<EntityRelationEdge[]>(`/modeling/entities/relations${query}`, { signal, timeout: 60000 })
  const data = Array.isArray(result) ? result : []
  relationCache.set(baselineId, { data, savedAt: Date.now() })
  return data
}

type ErDiagramSummary = { id: string; topic?: string }
type ErDiagramDetail = {
  topic?: string
  payload?: { topic?: string; pages?: ErPage[] }
  pages?: ErPage[]
}
type ErPage = { topic?: string; cards?: { title?: string; key?: string }[] }

/**
 * 实体本身不存业务领域字段；直接关联来自 ER 图纸。
 * ER 单据的 topic（领域）与卡片标题（实体名）构成领域 → 实体关联。
 * 读取全部图纸单据后建立映射，旧实体与 ER 增量实体都按实体名称匹配。
 */
export async function fetchEntityDomainDirectory(
  signal: AbortSignal,
  baselineId = '',
  force = false,
): Promise<EntityDomainDirectory> {
  if (!force) {
    const cached = fresh(domainDirectoryCache, baselineId)
    if (cached) return cached
    const stored = readDomainDirectoryStorage(baselineId)
    if (stored) return stored
  }
  const [domainWorkspace, firstPage] = await Promise.all([
    fetchDomainWorkspace(signal, baselineId),
    api<{ items: ErDiagramSummary[]; total: number }>(
      `/er/diagrams?page=1&pageSize=100${baselineId ? `&baselineId=${encodeURIComponent(baselineId)}` : ''}`,
      { signal, timeout: 60000 },
    ),
  ])
  const summaries = [...(firstPage.items || [])]
  for (let page = 2; summaries.length < firstPage.total; page++) {
    const result = await api<{ items: ErDiagramSummary[]; total: number }>(
      `/er/diagrams?page=${page}&pageSize=100${baselineId ? `&baselineId=${encodeURIComponent(baselineId)}` : ''}`,
      { signal, timeout: 60000 },
    )
    if (!result.items?.length) break
    summaries.push(...result.items)
  }

  const domains = domainWorkspace.domains || []
  const domainNames = new Set(domains.map((domain) => domain.name))
  const aliases: Record<string, string> = {
    声誉风险管理: '声誉风险',
    同业存单投资: '同业存单',
  }
  const relevantSummaries = summaries.filter((summary) => {
    const topic = String(summary.topic || '').trim()
    return !topic || domainNames.has(aliases[topic] || topic)
  })
  const details: (ErDiagramDetail | null)[] = new Array(relevantSummaries.length).fill(null)
  let next = 0
  const worker = async () => {
    for (;;) {
      if (signal.aborted) throw new DOMException('Aborted', 'AbortError')
      const index = next++
      if (index >= relevantSummaries.length) return
      let lastError: unknown
      for (let attempt = 0; attempt < 3; attempt++) {
        try {
          details[index] = await api<ErDiagramDetail>(
            `/er/diagrams/${encodeURIComponent(relevantSummaries[index].id)}${baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''}`,
            { signal, timeout: 60000 },
          )
          lastError = undefined
          break
        } catch (failure) {
          if (signal.aborted) throw failure
          lastError = failure
        }
      }
      if (lastError) throw lastError
    }
  }
  await Promise.all(Array.from({ length: Math.min(8, Math.max(1, relevantSummaries.length)) }, () => worker()))

  const byEntityName: Record<string, string[]> = {}
  for (const detail of details) {
    if (!detail) continue
    const pages = detail.pages || detail.payload?.pages || []
    for (const page of pages) {
      const rawTopic = String(page.topic || detail.topic || detail.payload?.topic || '').trim()
      const topic = aliases[rawTopic] || rawTopic
      if (!domainNames.has(topic)) continue
      for (const card of page.cards || []) {
        const title = String(card.title || card.key || '').trim()
        if (!title) continue
        const list = byEntityName[title] || (byEntityName[title] = [])
        if (!list.includes(topic)) list.push(topic)
      }
    }
  }
  const data: EntityDomainDirectory = { domains, byEntityName }
  domainDirectoryCache.set(baselineId, { data, savedAt: Date.now() })
  writeDomainDirectoryStorage(baselineId, data)
  return data
}

export interface CrudEntityRef {
  id: string
  code: string
  name: string
  object: string
  core: boolean
}

export interface CrudTaskRef {
  id: string
  key: string
  code: string
  name: string
  orderNo: string
  activity: string
  domain: string
  role: string
  mode: string
  crud?: Data | null
}

export interface EntityCrudWorkspace {
  baselineId?: string
  entities: CrudEntityRef[]
  tasks: CrudTaskRef[]
}

/** CRUD 页签只需要实体摘要、流程任务字段和流程隶属边，不下载流程画布与全量业务架构。 */
export async function fetchEntityCrudWorkspace(signal: AbortSignal, baselineId = ''): Promise<EntityCrudWorkspace> {
  const query = baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''
  const result = await api<EntityCrudWorkspace>(`/modeling/entities/crud-workspace${query}`, { signal, timeout: 60000 })
  return {
    baselineId: result?.baselineId,
    entities: Array.isArray(result?.entities) ? result.entities : [],
    tasks: Array.isArray(result?.tasks) ? result.tasks : [],
  }
}
