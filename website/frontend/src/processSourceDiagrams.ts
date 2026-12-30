import { api, segment, uploadAttachment, type Data } from './api'
import { laneHeight } from './bpmnLayout'
import type { FlowDoc } from './processModel'
import type { SourceSupplement } from './sourceSupplements'

/** 服务端合并结果中的流程源图；导入源图与人工源图共用此结构。 */
export interface ProcessSourceDocument {
  id: string
  title?: string
  topic?: string | null
  sourceFileId?: string
  sourceFileName?: string
  relativePath?: string
  slideNo?: number
  pageKind?: string
  width?: number | null
  height?: number | null
  updatedAt?: string
  assetId?: string
  origin?: 'IMPORTED' | 'UPLOAD' | 'DRAW' | string
  managed?: boolean
  version?: number
  effective?: boolean
  replacesImportId?: string | null
  replacedById?: string | null
  contentKind?: 'IMAGE' | 'FLOW' | string
  attachmentId?: string | null
  fileName?: string | null
  mediaType?: string | null
  changeNote?: string | null
  createdBy?: string
  createdAt?: string
  legacyLocalId?: string | null
  status?: string
  flow?: FlowDoc | null
  bpmn?: Data | null
}

export interface ProcessSourceVersion {
  version: number
  contentKind: 'IMAGE' | 'FLOW' | string
  attachmentId?: string | null
  fileName?: string | null
  mediaType?: string | null
  width?: number | null
  height?: number | null
  flow?: FlowDoc | null
  bpmn?: Data | null
  changeNote?: string | null
  createdBy?: string
  createdAt?: string
}

export interface DiagramLedgerRow {
  assetId: string
  assetCode: string
  assetName: string
  topic: string
  orderNo: string
  importedCount: number
  manualCount: number
  sourceCount: number
  replacedCount: number
  hasModelDiagram: boolean
  sourceStatus: string
}

export type DiagramLedgerStatus = '' | 'MISSING' | 'COVERED' | 'MANUAL' | 'REPLACED' | 'MODEL'

/** 新建/新增版本时提交给服务端的内容。 */
export interface SourceDiagramPayload {
  title?: string
  mode: 'upload' | 'draw'
  kind: 'image' | 'flow'
  attachmentId?: string
  fileName?: string
  width?: number
  height?: number
  flow?: FlowDoc | Data
  changeNote?: string
  replacesImportId?: string
  legacyLocalId?: string
}

export function fetchProcessSourceDiagrams(assetId: string, signal?: AbortSignal): Promise<ProcessSourceDocument[]> {
  return api<ProcessSourceDocument[]>(`/modeling/assets/${segment(assetId)}/process-diagrams`, { signal })
}

export function createProcessSourceDiagram(assetId: string, payload: SourceDiagramPayload): Promise<ProcessSourceDocument> {
  return api<ProcessSourceDocument>(`/modeling/assets/${segment(assetId)}/source-diagrams`, { method: 'POST', body: payload })
}

export function addProcessSourceVersion(id: string, payload: SourceDiagramPayload): Promise<ProcessSourceDocument> {
  return api<ProcessSourceDocument>(`/modeling/source-diagrams/${segment(id)}/versions`, { method: 'POST', body: payload })
}

export function renameProcessSourceDiagram(id: string, title: string): Promise<ProcessSourceDocument> {
  return api<ProcessSourceDocument>(`/modeling/source-diagrams/${segment(id)}`, { method: 'PATCH', body: { title } })
}

export function retireProcessSourceDiagram(id: string): Promise<ProcessSourceDocument> {
  return api<ProcessSourceDocument>(`/modeling/source-diagrams/${segment(id)}`, { method: 'DELETE' })
}

export function fetchProcessSourceVersions(id: string): Promise<ProcessSourceVersion[]> {
  return api<ProcessSourceVersion[]>(`/modeling/source-diagrams/${segment(id)}/versions`, { timeout: 60000 })
}

export function fetchDiagramLedger(keyword: string, status: DiagramLedgerStatus): Promise<DiagramLedgerRow[]> {
  const params = new URLSearchParams()
  if (keyword.trim()) params.set('keyword', keyword.trim())
  if (status) params.set('status', status)
  const query = params.toString()
  return api<DiagramLedgerRow[]>(`/modeling/process/diagram-summary${query ? `?${query}` : ''}`, { timeout: 60000 })
}

/** 将浏览器 data URL 还原为可上传的文件。 */
export function dataUrlToFile(dataUrl: string, fallbackName: string): { file: File; width?: number; height?: number } {
  const match = /^data:([^;,]+)?(;base64)?,(.*)$/i.exec(dataUrl)
  if (!match) throw new Error('图片数据格式无效。')
  const mime = (match[1] || 'image/png').toLowerCase()
  const payload = match[3] || ''
  let bytes: Uint8Array
  if (match[2]) {
    const binary = atob(payload)
    bytes = new Uint8Array(binary.length)
    for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i)
  } else {
    bytes = new TextEncoder().encode(decodeURIComponent(payload))
  }
  const extension = mime === 'image/jpeg' ? '.jpg' : mime === 'image/png' ? '.png' : mime === 'image/webp' ? '.webp' : mime === 'image/svg+xml' ? '.svg' : ''
  const rawName = fallbackName || '源泳道图'
  const name = /\.[a-z0-9]+$/i.test(rawName) ? rawName.replace(/\.[a-z0-9]+$/i, extension) : rawName + extension
  const buffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer
  return { file: new File([buffer], name, { type: mime }) }
}

async function loadImage(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image()
    img.onload = () => resolve(img)
    img.onerror = () => reject(new Error('无法解析该图片文件。'))
    img.src = src
  })
}

/**
 * 附件接口只接收 PNG/JPG/JPEG。上传前把 WebP/SVG 等旧本机记录转成 PNG，
 * 保证历史 localStorage 数据可以迁移。
 */
export async function imageFileForServer(dataUrl: string, fallbackName: string): Promise<{ file: File; width?: number; height?: number }> {
  const original = dataUrlToFile(dataUrl, fallbackName)
  const dimensions = async (): Promise<{ width?: number; height?: number }> => {
    try {
      const img = await loadImage(dataUrl)
      return { width: img.width || undefined, height: img.height || undefined }
    } catch {
      return {}
    }
  }
  if (original.file.type === 'image/png' || original.file.type === 'image/jpeg') {
    return { ...original, ...(await dimensions()) }
  }
  const img = await loadImage(dataUrl)
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, img.width)
  canvas.height = Math.max(1, img.height)
  const context = canvas.getContext('2d')
  if (!context) throw new Error('当前浏览器无法转换该图片，请另存为 PNG 或 JPG 后重试。')
  context.fillStyle = '#ffffff'
  context.fillRect(0, 0, canvas.width, canvas.height)
  context.drawImage(img, 0, 0)
  const blob = await new Promise<Blob>((resolve, reject) => {
    canvas.toBlob((value) => (value ? resolve(value) : reject(new Error('图片转换失败。'))), 'image/png')
  })
  const baseName = (fallbackName || '源泳道图').replace(/\.[a-z0-9]+$/i, '')
  return {
    file: new File([blob], `${baseName}.png`, { type: 'image/png' }),
    width: img.width || undefined,
    height: img.height || undefined,
  }
}

/** 上传图片附件并返回附件 ID 与尺寸。 */
export async function uploadSourceImage(dataUrl: string, fileName: string) {
  const prepared = await imageFileForServer(dataUrl, fileName)
  const uploaded = await uploadAttachment(prepared.file)
  return { attachmentId: String(uploaded.id || ''), fileName: prepared.file.name, width: prepared.width, height: prepared.height }
}

/** 一次性把一条旧 localStorage 记录迁移为服务端人工源图。 */
export async function migrateLocalSourceSupplement(record: SourceSupplement): Promise<ProcessSourceDocument> {
  const base = {
    title: record.title,
    mode: record.mode,
    kind: record.kind,
    changeNote: '从浏览器本地记录迁移',
    replacesImportId: record.replacesDiagramId || undefined,
    legacyLocalId: record.id,
  } as SourceDiagramPayload
  if (record.kind === 'image') {
    if (!record.dataUrl) throw new Error('本地源图记录缺少图片内容。')
    const uploaded = await uploadSourceImage(record.dataUrl, record.fileName || '源泳道图.png')
    return createProcessSourceDiagram(record.activityId, {
      ...base,
      kind: 'image',
      mode: 'upload',
      attachmentId: uploaded.attachmentId,
      fileName: uploaded.fileName,
      width: uploaded.width,
      height: uploaded.height,
    })
  }
  return createProcessSourceDiagram(record.activityId, {
    ...base,
    kind: 'flow',
    flow: record.flow,
    fileName: record.fileName || (record.mode === 'draw' ? '直接绘制' : '上传源泳道图.json'),
  })
}

export interface BpmnFlowDoc {
  nodes: Data[]
  edges: Data[]
  lanes: Data[]
}

function isObject(value: unknown): value is Data {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

function cloneData<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T
}

function nodeId(raw: Data, index: number): string {
  return String(raw.id ?? `node-${index + 1}`)
}

/**
 * 把源图/结构图转换得到的数据规范成模型图（attributes.flow）可接受的结构：
 * 只保留 start/end/task/gateway 类型，补开始/结束节点与连线，清理重复/悬空边。
 */
export function normalizeModelBpmn(raw: unknown): BpmnFlowDoc | null {
  if (!isObject(raw) || !Array.isArray(raw.nodes) || !raw.nodes.length) return null
  const cloned = cloneData(raw) as Data
  const rawNodes = (cloned.nodes as unknown[]).filter(isObject)
  const rawEdges = Array.isArray(cloned.edges) ? (cloned.edges as unknown[]).filter(isObject) : []
  const lanesRaw = Array.isArray(cloned.lanes) ? (cloned.lanes as unknown[]).filter(isObject) : []
  const lanes: Data[] = lanesRaw.map((lane, index) => ({
    id: String(lane.id ?? `lane-${index + 1}`),
    name: String(lane.name ?? `泳道${index + 1}`) || `泳道${index + 1}`,
  }))
  if (!lanes.length) lanes.push({ id: 'lane-1', name: '主责角色' })

  const nodes: Data[] = rawNodes.map((node, index) => {
    const id = nodeId(node, index)
    return {
      ...node,
      id,
      name: String(node.name ?? '').trim() || `节点${index + 1}`,
      type: ['start', 'end', 'task', 'gateway'].includes(String(node.type)) ? String(node.type) : 'task',
      x: Number.isFinite(Number(node.x)) ? Number(node.x) : 120 + index * 180,
      y: Number.isFinite(Number(node.y)) ? Number(node.y) : 56,
      laneId: lanes.some((lane) => lane.id === node.laneId) ? node.laneId : lanes[0].id,
    }
  })

  const incoming = new Map<string, string[]>()
  const outgoing = new Map<string, string[]>()
  for (const node of nodes) {
    incoming.set(String(node.id), [])
    outgoing.set(String(node.id), [])
  }
  const seenEdges = new Set<string>()
  const edges: Data[] = []
  let edgeNo = 0
  for (const rawEdge of rawEdges) {
    const from = String(rawEdge.from ?? '')
    const to = String(rawEdge.to ?? '')
    if (!incoming.has(from) || !incoming.has(to) || from === to) continue
    if (seenEdges.has(`${from}->${to}`)) continue
    seenEdges.add(`${from}->${to}`)
    edgeNo += 1
    edges.push({ ...rawEdge, id: String(rawEdge.id ?? `edge-${edgeNo}`), from, to })
    outgoing.get(from)!.push(to)
    incoming.get(to)!.push(from)
  }

  // 导入源图中的 event 节点按出入度归为开始/结束/任务。
  for (const node of nodes) {
    if (node.type !== 'task' && node.type !== 'gateway' && node.type !== 'start' && node.type !== 'end') {
      node.type = 'task'
    }
    if (node.type === 'task' || node.type === 'gateway') {
      const name = String(node.name || '')
      const noIn = (incoming.get(String(node.id)) || []).length === 0
      const noOut = (outgoing.get(String(node.id)) || []).length === 0
      if (noIn && /开始|起点|start/i.test(name)) node.type = 'start'
      else if (noOut && /结束|终点|end/i.test(name)) node.type = 'end'
    }
  }

  let start = nodes.find((node) => node.type === 'start')
  const end = nodes.find((node) => node.type === 'end')
  const maxX = Math.max(...nodes.map((node) => Number(node.x) || 0))
  if (!start) {
    start = {
      id: 'model-start',
      type: 'start',
      name: '开始',
      x: 20,
      y: Number(nodes[0].y) || 56,
      laneId: nodes[0].laneId,
    }
    nodes.unshift(start)
    incoming.set('model-start', [])
    outgoing.set('model-start', [])
    const entries = nodes.filter((node) => node.id !== start!.id && (incoming.get(String(node.id)) || []).length === 0)
    for (const entry of entries.length ? entries : [nodes[1]]) {
      if (!entry || entry.id === start.id) continue
      edgeNo += 1
      edges.push({ id: `model-start-edge-${edgeNo}`, from: start.id, to: entry.id })
      outgoing.get(String(start.id))!.push(String(entry.id))
      incoming.get(String(entry.id))!.push(String(start.id))
    }
  }
  if (!end) {
    const endNode: Data = {
      id: 'model-end',
      type: 'end',
      name: '结束',
      x: maxX + 220,
      y: Number(nodes[nodes.length - 1]?.y) || 56,
      laneId: nodes[nodes.length - 1]?.laneId || lanes[0].id,
    }
    nodes.push(endNode)
    incoming.set('model-end', [])
    outgoing.set('model-end', [])
    const exits = nodes.filter((node) => node.id !== endNode.id && (outgoing.get(String(node.id)) || []).length === 0)
    for (const exit of exits.length ? exits : [nodes[nodes.length - 2]]) {
      if (!exit || exit.id === endNode.id) continue
      edgeNo += 1
      edges.push({ id: `model-end-edge-${edgeNo}`, from: exit.id, to: endNode.id })
      outgoing.get(String(exit.id))!.push(String(endNode.id))
      incoming.get(String(endNode.id))!.push(String(exit.id))
    }
  }

  // 删除由结束节点出发或指向开始节点的非法边。
  const startIds = new Set(nodes.filter((node) => node.type === 'start').map((node) => String(node.id)))
  const endIds = new Set(nodes.filter((node) => node.type === 'end').map((node) => String(node.id)))
  const cleanEdges = edges.filter((edge) => !endIds.has(String(edge.from)) && !startIds.has(String(edge.to)))
  return { nodes, edges: cleanEdges, lanes }
}

/** 结构泳道图（FlowDoc）转模型图 BPMN；复用 buildStructuralFlow 的结果。 */
export function structuralFlowToBpmn(flow: FlowDoc | null | undefined): BpmnFlowDoc | null {
  if (!flow || !Array.isArray(flow.nodes) || !flow.nodes.length) return null
  const lanes = (flow.lanes || []).map((lane, index) => ({ id: String(lane.id || `lane-${index + 1}`), name: String(lane.name || `泳道${index + 1}`) }))
  const laneIndex = new Map(lanes.map((lane, index) => [lane.id, index]))
  const nodes = flow.nodes.map((node, index) => ({
    id: String(node.id),
    name: String(node.name || `任务${index + 1}`),
    type: node.type === 'gateway' ? 'gateway' : 'task',
    x: 140 + index * 210,
    y: (laneIndex.get(String(node.laneId)) ?? 0) * laneHeight + 56,
    laneId: lanes.some((lane) => lane.id === node.laneId) ? node.laneId : lanes[0]?.id || 'lane-1',
  }))
  const edges = (flow.edges || []).map((edge, index) => ({ id: String(edge.id || `edge-${index + 1}`), from: String(edge.from), to: String(edge.to), ...(edge.label ? { label: edge.label } : {}) }))
  return normalizeModelBpmn({ lanes: lanes.length ? lanes : [{ id: 'lane-1', name: '主责角色' }], nodes, edges })
}

/** 空白模型图：一条泳道、无节点。 */
export function blankModelBpmn(): BpmnFlowDoc {
  return { lanes: [{ id: 'lane-1', name: '主责角色' }], nodes: [], edges: [] }
}

export function cloneBpmnFlow(flow: unknown): Data | null {
  if (!isObject(flow) || !Array.isArray(flow.nodes)) return null
  return cloneData({ nodes: flow.nodes, edges: Array.isArray(flow.edges) ? flow.edges : [], lanes: Array.isArray(flow.lanes) ? flow.lanes : [{ id: 'lane-1', name: '主责角色' }] })
}
