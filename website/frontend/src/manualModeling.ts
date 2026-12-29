import { api, getList, segment, type Asset, type Data, type Draft } from './api'

export interface RelationItem {
  sourceId?: string | null
  targetId: string
  type: string
  relationKey?: string | null
  sourceRelationId?: string | null
  name?: string | null
  rawType?: string | null
  metadataJson?: string | null
}

export interface EntitySummaryRow {
  id: string
  code: string
  name: string
  object: string
  core: boolean
  purpose?: string
  description?: string
  version?: number
}

export interface EntityWorkspacePayload {
  baselineId: string | null
  entities: EntitySummaryRow[]
  objects: { id: string; code: string; name: string; subject: string }[]
}

export interface DomainRow {
  id: string
  code: string
  name: string
  domainLevelName?: string
  purpose?: string
  definition?: string
  scope?: string
}

export interface ProcessScenarioDetailLite {
  topic: string
  domain: Asset | null
  valueStreams: Asset[]
  activities: Asset[]
  tasks: Asset[]
  roles: Asset[]
}

export interface SaveManualDraftParams {
  draft?: Draft | null
  asset?: Asset | null
  type: string
  code: string
  name: string
  attributes: Data
  relations?: RelationItem[]
  domain?: string
}

export function myDrafts(): Promise<Draft[]> {
  return getList<Draft>('/modeling/drafts')
}

export async function entityWorkspace(): Promise<EntityWorkspacePayload> {
  return api<EntityWorkspacePayload>('/modeling/entities/workspace', { timeout: 90000 })
}

export async function domainWorkspace(): Promise<DomainRow[]> {
  const result = await api<{ domains?: DomainRow[] }>('/modeling/domains/workspace', { timeout: 60000 })
  return Array.isArray(result?.domains) ? result.domains : []
}

export async function scenarioDetail(topic: string): Promise<ProcessScenarioDetailLite> {
  return api<ProcessScenarioDetailLite>(`/modeling/process/scenarios/${segment(topic)}`, { timeout: 90000 })
}

export async function assetsOfType(type: string): Promise<Asset[]> {
  const items: Asset[] = []
  for (let page = 1; page < 100; page += 1) {
    const result = await api<{ items?: Asset[]; total?: number }>(
      `/modeling/assets?domain=BUSINESS&types=${encodeURIComponent(type)}&page=${page}&pageSize=200`,
      { timeout: 90000 },
    )
    const batch = Array.isArray(result?.items) ? result.items : []
    items.push(...batch)
    if (!batch.length || items.length >= Number(result?.total || 0)) break
  }
  return items
}

export async function outgoingRelations(asset: Asset): Promise<RelationItem[]> {
  const version = await api<{ relations?: RelationItem[] }>(
    `/modeling/assets/${segment(asset.id)}/versions/${segment(String(asset.version))}`,
    { timeout: 60000 },
  )
  return (version.relations || []).map((item) => ({
    sourceId: item.sourceId == null ? null : String(item.sourceId),
    targetId: String(item.targetId),
    type: item.type,
    relationKey: item.relationKey ?? null,
    sourceRelationId: item.sourceRelationId ?? null,
    name: item.name ?? null,
    rawType: item.rawType ?? null,
    metadataJson: item.metadataJson ?? null,
  }))
}

export function draftRelations(draft: Draft | null | undefined): RelationItem[] {
  return (draft?.relations || []).map((item) => ({
    sourceId: item.sourceId == null ? null : String(item.sourceId),
    targetId: String(item.targetId),
    type: item.type,
    relationKey: item.relationKey ?? null,
    sourceRelationId: item.sourceRelationId ?? null,
    name: item.name ?? null,
    rawType: item.rawType ?? null,
    metadataJson: item.metadataJson ?? null,
  }))
}

/** 保存备用：已有草稿走 PATCH；已发布资产创建变更草稿；新记录创建带业务类型编号的草稿。 */
export async function saveManualDraft(params: SaveManualDraftParams): Promise<Draft> {
  const relations = params.relations
  if (params.draft) {
    return api<Draft>(`/modeling/drafts/${segment(params.draft.id)}`, {
      method: 'PATCH',
      revision: params.draft.revision,
      body: {
        revision: params.draft.revision,
        name: params.name.trim(),
        attributes: params.attributes,
        ...(relations !== undefined ? { relations } : {}),
      },
    })
  }
  if (params.asset) {
    return api<Draft>('/modeling/workspace/drafts', {
      method: 'POST',
      body: {
        baseVersion: params.asset.version,
        draft: { assetId: params.asset.id, name: params.name.trim(), attributes: params.attributes },
        ...(relations !== undefined ? { relations } : {}),
      },
    })
  }
  return api<Draft>('/modeling/workspace/drafts', {
    method: 'POST',
    body: {
      draft: {
        domain: params.domain || 'BUSINESS',
        type: params.type,
        code: params.code.trim(),
        name: params.name.trim(),
        attributes: params.attributes,
      },
      ...(relations !== undefined ? { relations } : {}),
    },
  })
}

export async function validateDraft(draft: Pick<Draft, 'id' | 'revision'>) {
  return api<{ status?: string; policyVersion?: string; checks?: string[] }>(
    `/modeling/workspace/${segment(draft.id)}/validate?revision=${encodeURIComponent(String(draft.revision))}`,
    { timeout: 60000 },
  )
}

export interface SubmitResult {
  changeId: string
  created: boolean
}

/** 提交发布评审；服务端仍会校验并在评审人通过后正式发布到新基线。 */
export async function submitDraftForRelease(draft: Pick<Draft, 'id' | 'revision' | 'status'>, reason: string): Promise<SubmitResult> {
  const changes = await getList<Record<string, unknown>>('/governance/changes')
  const existing = changes.find((row) => String(row.draftId) === String(draft.id))
  if (existing) {
    const status = String(existing.status || '')
    const changeId = String(existing.id)
    if (['PENDING_REVIEW', 'PENDING_RELEASE', 'RELEASED'].includes(status)) return { changeId, created: false }
    if (['RETURNED', 'RESUBMISSION_REQUIRED'].includes(status)) {
      const result = await api<Record<string, unknown>>(`/governance/changes/${segment(changeId)}/submissions`, {
        method: 'POST',
        body: { draftId: draft.id, draftRevision: draft.revision, reason },
      })
      return { changeId: String(result?.id ?? changeId), created: false }
    }
    if (status === 'RELEASE_FAILED') {
      const result = await api<Record<string, unknown>>(`/governance/changes/${segment(changeId)}/retry`, { method: 'POST' })
      return { changeId: String(result?.id ?? changeId), created: false }
    }
  }
  if (draft.status === 'SUBMITTED') {
    throw new Error('该草稿已提交评审，请在治理中心查看进度；如已退回，请先保存后重新提交。')
  }
  const result = await api<Record<string, unknown>>('/governance/changes', {
    method: 'POST',
    body: { draftId: draft.id, draftRevision: draft.revision, reason },
  })
  return { changeId: String(result?.id ?? result?.changeId ?? ''), created: true }
}

export function isPublishedAsset(asset: Asset | null | undefined): boolean {
  return !!asset && String(asset.status || '').toUpperCase() === 'ACTIVE'
}
