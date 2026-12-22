import { computeFlowScene } from './flowLayout'
import type { FlowDoc } from './processModel'
import { validateSourceFlow, type SourceSupplementInput } from './sourceSupplements'

export type ValidationCategory = '格式' | '拓扑' | '布局' | '走线' | '提示'

export interface ValidationIssue {
  category: ValidationCategory | string
  message: string
}

export interface DiagramValidationResult {
  fingerprint: string
  ok: boolean
  hardErrors: ValidationIssue[]
  warnings: ValidationIssue[]
  nodeCount: number
  edgeCount: number
  laneCount: number
}

export interface DiagramValidationRecord {
  diagramId: string
  activityId: string
  topic: string
  fingerprint: string
  hardCount: number
  warningCount: number
  ignoredFingerprint?: string
  validatedAt: string
}

export const SOURCE_VALIDATION_STORAGE_KEY = 'eam.source-diagram-validation.v1'

export function fingerprintText(value: string): string {
  let hash = 2166136261
  for (let i = 0; i < value.length; i += 1) {
    hash ^= value.charCodeAt(i)
    hash = Math.imul(hash, 16777619)
  }
  return `${(hash >>> 0).toString(16).padStart(8, '0')}-${value.length}`
}

export function fingerprintFlow(flow: FlowDoc | null | undefined): string {
  if (!flow) return 'none'
  try {
    return fingerprintText(JSON.stringify(flow))
  } catch {
    return 'invalid'
  }
}

/**
 * 一次完整校验：
 * 1. 硬校验（物理/格式层）：字段、数量、ID、引用、名称，失败不可保存/不可忽略。
 * 2. 建议层：复用布局引擎的拓扑 / 布局 / 走线诊断，外加稀疏度提示。
 */
export function validateSourceDiagramFlow(flow: FlowDoc | null | undefined): DiagramValidationResult {
  const fingerprint = fingerprintFlow(flow)
  const hardErrors: ValidationIssue[] = []
  const warnings: ValidationIssue[] = []
  if (!flow) {
    return {
      fingerprint,
      ok: false,
      hardErrors: [{ category: '格式', message: '缺少泳道图数据。' }],
      warnings,
      nodeCount: 0,
      edgeCount: 0,
      laneCount: 0,
    }
  }
  const basic = validateSourceFlow(flow)
  if (basic) hardErrors.push({ category: '格式', message: basic })
  if (!Array.isArray(flow.edges) || flow.edges.some((edge) => !String(edge?.id ?? '').trim())) {
    hardErrors.push({ category: '格式', message: '连线 ID 缺失。' })
  }
  if (Array.isArray(flow.edges) && new Set(flow.edges.map((edge) => String(edge.id))).size !== flow.edges.length) {
    hardErrors.push({ category: '格式', message: '连线 ID 不能重复。' })
  }
  const laneIds = new Set((Array.isArray(flow.lanes) ? flow.lanes : []).map((lane) => String(lane.id)))
  const invalidLaneNodes = (Array.isArray(flow.nodes) ? flow.nodes : [])
    .filter((node) => node && !laneIds.has(String(node.laneId)))
    .map((node) => String(node.name || node.id || '未命名节点'))
  if (invalidLaneNodes.length) {
    warnings.push({
      category: '格式',
      message: `节点未归属有效泳道：${invalidLaneNodes.slice(0, 5).join('、')}${invalidLaneNodes.length > 5 ? ' 等' : ''}（渲染时会自动归入默认泳道）。`,
    })
  }
  if (!hardErrors.length) {
    try {
      const diagnostics = computeFlowScene(flow).diagnostics
      for (const message of diagnostics.topologyWarnings) warnings.push({ category: '拓扑', message })
      for (const message of diagnostics.layoutWarnings) warnings.push({ category: '布局', message })
      for (const message of diagnostics.routeWarnings) warnings.push({ category: '走线', message })
      const nodes = diagnostics.nodeCount
      const edges = diagnostics.edgeCount
      if (nodes < 4 || (nodes < 8 && edges === 0)) {
        warnings.push({
          category: '提示',
          message: `图形较稀疏（${nodes} 个节点 / ${edges} 条连线），可能为简化示意页，建议结合流程属性与任务清单核对完整性。`,
        })
      }
    } catch (error) {
      hardErrors.push({ category: '格式', message: `泳道图数据无法解析：${error instanceof Error ? error.message : String(error)}` })
    }
  }
  const nodeCount = Array.isArray(flow.nodes) ? flow.nodes.length : 0
  const edgeCount = Array.isArray(flow.edges) ? flow.edges.length : 0
  const laneCount = Array.isArray(flow.lanes) ? flow.lanes.length : 0
  return { fingerprint, ok: !hardErrors.length, hardErrors, warnings, nodeCount, edgeCount, laneCount }
}

/** 上传/直接绘制的候选内容校验；图片类只能做物理格式校验。 */
export function validateSupplementCandidate(input: Pick<SourceSupplementInput, 'kind' | 'flow' | 'dataUrl'>): DiagramValidationResult {
  if (input.kind === 'flow') return validateSourceDiagramFlow(input.flow)
  const dataUrl = String(input.dataUrl || '')
  const hardErrors: ValidationIssue[] = []
  if (!/^data:image\/(png|jpeg|jpg|webp|svg\+xml)[;,]/i.test(dataUrl)) {
    hardErrors.push({ category: '格式', message: '图片数据格式无效，请重新选择 PNG / JPG / WebP / SVG 文件。' })
  }
  const warnings: ValidationIssue[] = hardErrors.length
    ? []
    : [{
        category: '提示',
        message: '图片型源图只能校验文件格式与可读性，无法自动检查拓扑、布局与走线，请人工确认图面完整清晰。',
      }]
  return {
    fingerprint: fingerprintText(dataUrl),
    ok: !hardErrors.length,
    hardErrors,
    warnings,
    nodeCount: 0,
    edgeCount: 0,
    laneCount: 0,
  }
}

export function loadValidationRecords(): DiagramValidationRecord[] {
  if (typeof window === 'undefined' || !window.localStorage) return []
  try {
    const raw = window.localStorage.getItem(SOURCE_VALIDATION_STORAGE_KEY)
    if (!raw) return []
    const parsed: unknown = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed.filter((row): row is DiagramValidationRecord => {
      if (!row || typeof row !== 'object') return false
      const record = row as Partial<DiagramValidationRecord>
      return typeof record.diagramId === 'string' && typeof record.activityId === 'string'
        && typeof record.fingerprint === 'string' && typeof record.topic === 'string'
    })
  } catch {
    return []
  }
}

export function persistValidationRecords(records: DiagramValidationRecord[]): void {
  if (typeof window === 'undefined' || !window.localStorage) return
  try {
    window.localStorage.setItem(SOURCE_VALIDATION_STORAGE_KEY, JSON.stringify(records))
  } catch {
    // 校验缓存不是保存成功的前提；写入缓存失败不影响编辑结果。
  }
}

export function validationNeedsAttention(record: DiagramValidationRecord): boolean {
  if (record.hardCount > 0) return true
  return record.warningCount > 0 && record.ignoredFingerprint !== record.fingerprint
}
