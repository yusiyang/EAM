import { api, segment, type Data } from './api'
import { registerRelationTypeLabels } from './ui'

export type RelationCategory = 'HIERARCHY' | 'DEPENDENCY' | 'ASSOCIATION' | 'STRUCTURE' | 'OTHER'
export type RelationImpactMode = 'NONE' | 'FORWARD' | 'REVERSE' | 'BOTH'

export interface RelationTypeDefinition {
  code: string
  name: string
  category: RelationCategory
  directed: boolean
  inverseCode?: string | null
  sourceTypes: string[]
  targetTypes: string[]
  impactMode: RelationImpactMode
  defaultStrength: number
  sortNo: number
  color: string
  dashStyle: string
  active: boolean
  description?: string | null
}

export interface RelationRecord {
  id: string
  sourceId: string
  sourceCode: string
  sourceName: string
  sourceType: string
  targetId: string
  targetCode: string
  targetName: string
  targetType: string
  type: string
  typeName: string
  category: RelationCategory
  directed: boolean
  impactMode: RelationImpactMode
  relationKey: string
  sourceRelationId?: string | null
  name?: string | null
  rawType?: string | null
  metadata?: Data | null
  direction?: 'IN' | 'OUT' | null
}

export interface RelationQueryResult {
  items: RelationRecord[]
  total: number
  page: number
  pageSize: number
  baselineId: string | null
}

export interface RelationCandidate {
  id: string
  code: string
  name: string
  type: string
  domain: string
  status: string
  version: number
}

export interface RelationChangeInput {
  operation: 'ADD' | 'UPDATE' | 'REMOVE'
  sourceId: string
  targetId?: string
  type?: string
  relationKey?: string
  sourceRelationId?: string | null
  name?: string | null
  rawType?: string | null
  metadataJson?: string | null
  previousTargetId?: string
  previousType?: string
  previousRelationKey?: string
}

export interface RelationChangeResult {
  draftId: string
  revision: number
  created: boolean
  sourceAssetId: string
  action: 'ADD' | 'UPDATE' | 'REMOVE'
}

let catalogPromise: Promise<RelationTypeDefinition[]> | undefined

export async function loadRelationTypes(force = false) {
  if (force) catalogPromise = undefined
  if (!catalogPromise) {
    catalogPromise = api<RelationTypeDefinition[]>('/modeling/relation-types', { timeout: 60000 })
      .then((rows) => {
        registerRelationTypeLabels(rows)
        return rows
      })
      .catch((error) => {
        catalogPromise = undefined
        throw error
      })
  }
  return await catalogPromise
}

export async function queryRelations(params: {
  assetId?: string
  baselineId?: string
  direction?: 'BOTH' | 'IN' | 'OUT'
  type?: string
  page?: number
  pageSize?: number
}) {
  const search = new URLSearchParams()
  if (params.assetId) search.set('assetId', params.assetId)
  if (params.baselineId) search.set('baselineId', params.baselineId)
  if (params.direction) search.set('direction', params.direction)
  if (params.type) search.set('type', params.type)
  if (params.page) search.set('page', String(params.page))
  if (params.pageSize) search.set('pageSize', String(params.pageSize))
  return await api<RelationQueryResult>(`/modeling/relations/query?${search.toString()}`, { timeout: 60000 })
}

export async function searchRelationCandidates(params: {
  assetId: string
  type: string
  side: 'SOURCE' | 'TARGET'
  keyword?: string
  limit?: number
}) {
  const search = new URLSearchParams({
    sourceId: params.assetId,
    type: params.type,
    side: params.side,
  })
  if (params.keyword) search.set('keyword', params.keyword)
  if (params.limit) search.set('limit', String(params.limit))
  return await api<RelationCandidate[]>(`/modeling/relation-candidates?${search.toString()}`, { timeout: 60000 })
}

export async function changeRelation(input: RelationChangeInput) {
  return await api<RelationChangeResult>('/modeling/relations/changes', {
    method: 'POST',
    body: input,
    timeout: 60000,
  })
}

export async function workingDraft(assetId: string) {
  return await api<{ draft: { id: string; revision: number; [key: string]: unknown }; created: boolean }>(
    `/modeling/assets/${segment(assetId)}/working-draft`,
    { method: 'POST', body: {}, timeout: 60000 },
  )
}

export function allowedRelationTypes(
  catalog: RelationTypeDefinition[],
  sourceType: string,
  targetType: string,
) {
  return catalog.filter((item) => item.active
    && (!item.sourceTypes.length || item.sourceTypes.includes(sourceType))
    && (!item.targetTypes.length || item.targetTypes.includes(targetType)))
}

export function defaultRelationKey(type: string) {
  return type.toLowerCase()
}
