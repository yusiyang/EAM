import { ref } from 'vue'

export type Data = Record<string, unknown>
export type Id = string | number
export type Domain = 'BUSINESS' | 'APPLICATION' | 'DATA' | 'TECHNOLOGY' | 'INTEGRATION'
export interface User { id: Id; username: string; displayName: string; role: string; orgId: Id; permissions?: string[] }
export interface Asset extends Data { id: Id; code: string; name: string; domain: Domain; type: string; status: string; version: Id; orgId: Id; attributes: Data }
export interface Edge { id: Id; sourceId: Id; targetId: Id; type: string }
export interface GraphData { nodes: Asset[]; edges: Edge[]; baselineId?: string }
const graphCache = new Map<string, GraphData>()
export async function loadGraph(query: string, options: { refresh?: boolean; signal?: AbortSignal } = {}) {
  const session = token
  const key = JSON.stringify([user.value?.orgId, user.value?.id, query])
  const previous = options.refresh ? undefined : graphCache.get(key)
  const params = new URLSearchParams(query)
  params.set('compact', 'true')
  if (previous?.baselineId) params.set('knownBaselineId', previous.baselineId)
  const response = await api<GraphData | undefined>(`/modeling/graph?${params}`, { signal: options.signal, timeout: 90000 })
  const graph = response ?? previous!
  if (session === token && graph.baselineId && !options.signal?.aborted) {
    graphCache.delete(key)
    graphCache.set(key, graph)
    if (graphCache.size > 6) graphCache.delete(graphCache.keys().next().value!)
  }
  return graph
}
export interface DraftRelation extends Edge { relationKey?: string | null; sourceRelationId?: string | null; name?: string | null; rawType?: string | null; metadataJson?: string | null }
export interface Draft extends Data { id: Id; assetId?: Id; revision: number; domain: Domain; type: string; code: string; name: string; attributes: Data; status: string; baseVersion?: number | null; relations?: DraftRelation[] }
export interface RecordRow extends Data { id: Id; code?: string; name?: string; status?: string; description?: string; data?: Data; revision?: number; updatedAt?: string }
export interface Overview { assetCount: number; pendingCount: number; baselineCount: number; riskCount: number; counts?: Data; recent?: RecordRow[]; asOf?: string }

export function newId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  return Array.from(bytes, (byte, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + byte.toString(16).padStart(2, '0')).join('')
}

export const user = ref<User | null>(null)
let token = sessionStorage.getItem('eam.session') || ''
let expired: (() => void) | undefined
export function onSessionExpired(callback: () => void) { expired = callback }
export function clearSession() {
  graphCache.clear()
  token = ''
  user.value = null
  sessionStorage.removeItem('eam.session')
}

export class ApiError extends Error {
  constructor(public status: number, public payload: Data, message: string) { super(message) }
}
const errorMessages: Record<number, string> = {
  400: '请求参数有误，请检查输入。', 401: '登录状态已失效，请重新登录。', 403: '当前账号没有执行此操作的权限。',
  404: '记录不存在或当前账号无法访问。', 409: '记录状态或版本已变化，请刷新后重试。',
  412: '草稿修订已变化，请查看服务端最新版本。', 422: '校验未通过，请检查提交内容。', 429: '请求过于频繁，请稍后重试。',
}
export const BASE = '/api/v1'
export const apiBusy = ref(0)
export async function api<T>(path: string, options: { method?: string; body?: unknown; revision?: number; idempotencyKey?: string; file?: boolean; timeout?: number; signal?: AbortSignal } = {}): Promise<T> {
  const timeout = AbortSignal.timeout(options.timeout ?? 20000)
  apiBusy.value++
  try {
    const headers = new Headers({ Accept: options.file ? '*/*' : 'application/json' })
    const tab = new URLSearchParams(location.search).get('tab')
    headers.set('X-EAM-Page', location.pathname + (tab && /^[\w-]+$/.test(tab) ? `?tab=${tab}` : ''))
    if (token) headers.set('Authorization', `Bearer ${token}`)
    if (options.body !== undefined) headers.set('Content-Type', 'application/json')
    if (options.revision !== undefined) headers.set('If-Match', `"${options.revision}"`)
    if (options.idempotencyKey) headers.set('Idempotency-Key', options.idempotencyKey)
    const requestToken = token
    const signal = options.signal ? AbortSignal.any([options.signal, timeout]) : timeout
    const response = await fetch(`${BASE}${path}`, { method: options.method, headers, body: options.body === undefined ? undefined : JSON.stringify(options.body), signal })
    if (!response.ok) {
      const payload = await response.json().catch(() => ({})) as Data
      if (response.status === 401 && path !== '/session/login' && requestToken === token) { clearSession(); expired?.() }
      const fallback = path === '/session/login' && response.status === 401 ? '用户名或密码错误。' : errorMessages[response.status]
      throw new ApiError(response.status, payload, typeof payload.message === 'string' && response.status !== 403 && response.status !== 404 ? payload.message : fallback || `服务请求失败（${response.status}），请稍后重试。`)
    }
    if (response.status === 204) return undefined as T
    if (options.file) return { blob: await response.blob(), disposition: response.headers.get('content-disposition') } as T
    if (!response.headers.get('content-type')?.includes('json')) throw new Error('服务返回了无法读取的响应，请检查 API 连接。')
    return await response.json() as T
  } catch (error) {
    if (timeout.aborted) {
      throw new Error('请求超时，请重试或刷新确认服务端状态。')
    }
    if (error instanceof TypeError) throw new Error('无法连接服务，请检查网络后重试。')
    throw error
  } finally {
    apiBusy.value = Math.max(0, apiBusy.value - 1)
  }
}
export const segment = (value: Id) => encodeURIComponent(String(value))
export const sameId = (a: unknown, b: unknown) => a != null && b != null && String(a) === String(b)
export function list<T>(value: T[] | { items: T[] } | undefined): T[] { return Array.isArray(value) ? value : value?.items ?? [] }
export async function getList<T>(path: string) { return list(await api<T[] | { items: T[] }>(path)) }
export function isData(value: unknown): value is Data { return !!value && typeof value === 'object' && !Array.isArray(value) }
export function errorText(error: unknown) {
  if (error instanceof ApiError) {
    const details = Array.isArray(error.payload.details) ? error.payload.details : []
    const notes = details.map(detail => isData(detail) ? [detail.fieldPath, detail.message ?? detail.reason].filter(Boolean).join(' · ') : String(detail)).filter(Boolean)
    return [error.message, ...notes, error.payload.traceId ? `追踪号 ${error.payload.traceId}` : ''].filter(Boolean).join('；')
  }
  return error instanceof Error ? error.message : '操作失败，请重试。'
}
let restoreRequest: Promise<void> | undefined
export async function restoreSession() {
  if (!token || user.value) return
  const current = token
  restoreRequest ??= api<User | { user: User }>('/session/me').then(result => {
    if (current === token) user.value = 'user' in result ? result.user : result
  }).finally(() => { restoreRequest = undefined })
  await restoreRequest
}
export async function login(username: string, password: string) {
  const result = await api<{ token: string; user: User }>('/session/login', { method: 'POST', body: { username, password } })
  graphCache.clear()
  token = result.token
  user.value = result.user
  sessionStorage.setItem('eam.session', token)
}
export async function logout() { try { await api('/session/logout', { method: 'POST' }) } finally { clearSession() } }
export async function exportReport(kind: string) {
  const { blob, disposition } = await api<{ blob: Blob; disposition: string | null }>(`/reporting/exports?kind=${segment(kind)}`, { file: true })
  if (blob.type.includes('json')) {
    const result: unknown = JSON.parse(await blob.text())
    if (isData(result) && result.status && (result.jobId || result.id) && !result.items) return `导出任务 ${result.jobId ?? result.id} · ${result.status}`
  }
  const encoded = disposition?.match(/filename\*=UTF-8''([^;]+)/i)?.[1]
  const plain = disposition?.match(/filename="?([^";]+)"?/i)?.[1]
  download(blob, encoded ? decodeURIComponent(encoded) : plain || `eam-${kind}.${blob.type.includes('json') ? 'json' : 'csv'}`)
  return '文件已下载。'
}
export async function uploadErImport(files: File[], fields: Record<string, string> = {}) {
  const form = new FormData()
  for (const [key, value] of Object.entries(fields)) if (value) form.set(key, value)
  for (const file of files) form.append('files', file, file.name)
  const headers = new Headers({ Accept: 'application/json' })
  if (token) headers.set('Authorization', `Bearer ${token}`)
  let response: Response
  try {
    response = await fetch(`${BASE}/er/imports`, { method: 'POST', headers, body: form, signal: AbortSignal.timeout(600000) })
  } catch {
    throw new Error('上传或解析超时，请在 ER 导入批次中刷新查看。')
  }
  if (!response.ok) {
    const payload = await response.json().catch(() => ({})) as Data
    const message = typeof payload.message === 'string' ? payload.message : `上传失败（${response.status}）`
    throw new ApiError(response.status, payload, message)
  }
  return await response.json() as Data
}

export async function uploadImport(files: File[], fields: Record<string, string> = {}) {
  const form = new FormData()
  for (const [key, value] of Object.entries(fields)) if (value) form.set(key, value)
  for (const file of files) form.append('files', file, file.name)
  const headers = new Headers({ Accept: 'application/json' })
  if (token) headers.set('Authorization', `Bearer ${token}`)
  let response: Response
  try {
    response = await fetch(`${BASE}/imports`, { method: 'POST', headers, body: form, signal: AbortSignal.timeout(600000) })
  } catch {
    throw new Error('上传或解析超时，请稍后在导入批次中刷新查看。')
  }
  if (!response.ok) {
    const payload = await response.json().catch(() => ({})) as Data
    const message = typeof payload.message === 'string' ? payload.message : `导入失败（${response.status}）`
    throw new ApiError(response.status, payload, message)
  }
  return await response.json() as Data
}
export interface AttachmentInfo { id: string; fileName: string; mediaType: string; sizeBytes: number; sha256?: string; createdAt?: string }
/** 上传模型编辑所需的外部源图/附件（服务端限制 5MB，PNG/JPG/JPEG/PDF）。 */
export async function uploadAttachment(file: File, timeout = 120000) {
  const form = new FormData()
  form.append('file', file, file.name)
  const headers = new Headers({ Accept: 'application/json' })
  if (token) headers.set('Authorization', `Bearer ${token}`)
  let response: Response
  try {
    response = await fetch(`${BASE}/attachments`, { method: 'POST', headers, body: form, signal: AbortSignal.timeout(timeout) })
  } catch {
    throw new Error('附件上传超时或网络不可用，请重试。')
  }
  if (!response.ok) {
    const payload = await response.json().catch(() => ({})) as Data
    const message = typeof payload.message === 'string' ? payload.message : `附件上传失败（${response.status}）`
    throw new ApiError(response.status, payload, message)
  }
  return await response.json() as AttachmentInfo
}
export async function fetchAttachmentBlob(id: string, timeout = 60000) {
  const headers = new Headers({ Accept: '*/*' })
  if (token) headers.set('Authorization', `Bearer ${token}`)
  let response: Response
  try {
    response = await fetch(`${BASE}/attachments/${encodeURIComponent(id)}/download`, { headers, signal: AbortSignal.timeout(timeout) })
  } catch {
    throw new Error('附件读取超时或网络不可用，请重试。')
  }
  if (!response.ok) throw new Error(response.status === 404 ? '附件不存在或当前账号无权访问。' : `附件读取失败（${response.status}）。`)
  return await response.blob()
}
export async function downloadAuthorized(path: string, name: string) {
  const headers = new Headers({ Accept: '*/*' })
  if (token) headers.set('Authorization', `Bearer ${token}`)
  const response = await fetch(`${BASE}${path}`, { headers })
  if (!response.ok) throw new Error(`下载失败（${response.status}）`)
  const blob = await response.blob()
  download(blob, name)
}
export function download(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = name
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}
