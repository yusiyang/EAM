import type { FlowDoc, ProcessDiagram } from './processModel'

export type SourceSupplementMode = 'upload' | 'draw'
export type SourceSupplementKind = 'image' | 'flow'

/** 用户在流程模型页主动补充的源泳道图输入。 */
export interface SourceSupplementInput {
  mode: SourceSupplementMode
  kind: SourceSupplementKind
  title: string
  fileName?: string
  mimeType?: string
  dataUrl?: string
  flow?: FlowDoc
  /** 保存时显式忽略建议层提示所对应的内容指纹。 */
  acknowledgedHash?: string
  /** 忽略时建议项数量，仅用于管理界面说明。 */
  acknowledgedWarningCount?: number
}

/** 本机保存的补充记录：一条记录对应一个 L3 活动。 */
export interface SourceSupplement extends SourceSupplementInput {
  id: string
  activityId: string
  activityCode: string
  activityName: string
  topic: string
  createdAt: string
  /** 修改既有源图时，被替换的原图 ID；新增补齐时为空。 */
  replacesDiagramId?: string
  /** 是否给活动新增了覆盖（补齐为 true；修改既有源图不增加覆盖）。 */
  addsCoverage?: boolean
}

export const SOURCE_SUPPLEMENT_STORAGE_KEY = 'eam.source-supplements.v1'
export const SOURCE_SUPPLEMENT_FORMAT = 'eam-source-swimlane'

function storageAvailable(): boolean {
  return typeof window !== 'undefined' && typeof window.localStorage !== 'undefined'
}

export function loadSourceSupplements(): SourceSupplement[] {
  if (!storageAvailable()) return []
  try {
    const raw = window.localStorage.getItem(SOURCE_SUPPLEMENT_STORAGE_KEY)
    if (!raw) return []
    const value: unknown = JSON.parse(raw)
    if (!Array.isArray(value)) return []
    return value.filter((row): row is SourceSupplement => {
      if (!row || typeof row !== 'object') return false
      const r = row as Partial<SourceSupplement>
      if (!r.id || !r.activityId || !r.title) return false
      if (r.kind === 'image') return typeof r.dataUrl === 'string' && r.dataUrl.startsWith('data:image/')
      if (r.kind === 'flow') return !!r.flow && Array.isArray(r.flow.nodes) && Array.isArray(r.flow.lanes)
      return false
    })
  } catch {
    return []
  }
}

export function persistSourceSupplements(records: SourceSupplement[]): void {
  if (!storageAvailable()) throw new Error('当前浏览器不支持本机保存。')
  try {
    window.localStorage.setItem(SOURCE_SUPPLEMENT_STORAGE_KEY, JSON.stringify(records))
  } catch {
    throw new Error('本机浏览器存储空间不足，请压缩图片后重试，或改用「直接绘制」。')
  }
}

export function newSourceSupplementId(): string {
  try {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') return crypto.randomUUID()
  } catch {
    // Fall through to the timestamp fallback.
  }
  return `supp-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 9)}`
}

export function supplementToDiagram(record: SourceSupplement): ProcessDiagram | null {
  if (record.kind !== 'flow' || !record.flow) return null
  return {
    id: `local-supplement:${record.id}`,
    title: record.title || record.flow.title || record.activityName,
    topic: record.topic,
    sourceFileName: record.fileName || (record.mode === 'draw' ? '直接绘制' : '本机上传源图'),
    pageKind: record.mode === 'draw' ? 'MANUAL_DRAW' : 'UPLOADED_FLOW',
    updatedAt: record.createdAt,
    flow: record.flow,
  }
}

/** 返回空字符串表示通过；否则返回面向用户的校验提示。 */
export function validateSourceFlow(flow: FlowDoc | null | undefined): string {
  if (!flow || !Array.isArray(flow.nodes) || !Array.isArray(flow.lanes) || !Array.isArray(flow.edges)) {
    return '未识别到有效的泳道图数据（需要包含 lanes / nodes / edges）。'
  }
  if (!flow.lanes.length) return '至少需要 1 条泳道。'
  if (flow.nodes.length < 2) return '源泳道图至少需要 2 个步骤节点。'
  if (flow.edges.length < 1) return '源泳道图至少需要 1 条连线。'
  if (flow.nodes.some((node) => !String(node?.name ?? '').trim())) return '步骤名称不能为空。'
  if (flow.lanes.some((lane) => !String(lane?.name ?? '').trim())) return '泳道名称不能为空。'
  const nodeIds = new Set(flow.nodes.map((node) => String(node.id)))
  if (nodeIds.size !== flow.nodes.length) return '步骤节点 ID 不能重复。'
  if (flow.edges.some((edge) => !nodeIds.has(String(edge.from)) || !nodeIds.has(String(edge.to)))) {
    return '连线引用了不存在的步骤节点。'
  }
  return ''
}
