import { api, type Asset, type Data } from './api'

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

/** 实体模型列表/关系画布的专用轻量数据：只返回实体、业务对象引用和实体关系。 */
export async function fetchEntityWorkspace(signal: AbortSignal, baselineId = ''): Promise<EntityWorkspace> {
  const query = baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''
  const result = await api<EntityWorkspace>(`/modeling/entities/workspace${query}`, { signal, timeout: 60000 })
  return {
    baselineId: result?.baselineId,
    entities: Array.isArray(result?.entities) ? result.entities : [],
    objects: Array.isArray(result?.objects) ? result.objects : [],
  }
}

export async function fetchEntityRelations(signal: AbortSignal, baselineId = ''): Promise<EntityRelationEdge[]> {
  const query = baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''
  const result = await api<EntityRelationEdge[]>(`/modeling/entities/relations${query}`, { signal, timeout: 60000 })
  return Array.isArray(result) ? result : []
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
