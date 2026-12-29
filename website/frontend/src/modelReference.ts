import { api, type Asset } from './api'
import { businessTabs, businessTarget } from './businessModel'

export type ReferenceType =
  | 'PROCESS'
  | 'ENTITY'
  | 'MARKET'
  | 'PRODUCT'
  | 'BUSINESS_ROLE'
  | 'STAKEHOLDER'
  | 'BUSINESS_EVENT'
  | 'CAPABILITY'
  | 'BUSINESS_OBJECT'
  | 'DOMAIN'
  | 'SYSTEM'
  | 'COMPONENT'

export interface ReferenceTarget {
  type: ReferenceType
  domain?: 'BUSINESS' | 'APPLICATION' | 'DATA' | 'TECHNOLOGY' | 'INTEGRATION'
  level?: string
  marketClass?: string
  processContext?: boolean
  fallback?: 'business-stakeholders' | 'it-applications'
}

const TARGETS: Record<string, ReferenceTarget> = {
  businessRole: { type: 'BUSINESS_ROLE', processContext: true },
  externalStakeholder: { type: 'STAKEHOLDER' },
  eventName: { type: 'BUSINESS_EVENT' },
  inputEntities: { type: 'ENTITY' },
  outputEntities: { type: 'ENTITY' },
  entities: { type: 'ENTITY' },
  primaryEntity: { type: 'ENTITY' },
  businessObject: { type: 'BUSINESS_OBJECT' },
  customers: { type: 'MARKET', marketClass: '客户' },
  channels: { type: 'MARKET', marketClass: '渠道' },
  partners: { type: 'MARKET', marketClass: '合作方' },
  products: { type: 'PRODUCT' },
  capabilities: { type: 'CAPABILITY' },
  capability: { type: 'CAPABILITY' },
  relatedCapabilities: { type: 'CAPABILITY' },
  businessComponent: { type: 'COMPONENT' },
  responsibleComponentText: { type: 'COMPONENT' },
  responsibleActivityText: { type: 'PROCESS', level: 'L3' },
  domainName: { type: 'DOMAIN' },
  departments: { type: 'STAKEHOLDER', fallback: 'business-stakeholders' },
  systems: { type: 'SYSTEM', domain: 'APPLICATION', fallback: 'it-applications' },
}

const TARGET_LABELS: Record<ReferenceType, string> = {
  PROCESS: '流程',
  ENTITY: '实体',
  MARKET: '市场分类',
  PRODUCT: '产品',
  BUSINESS_ROLE: '业务角色',
  STAKEHOLDER: '利益干系人',
  BUSINESS_EVENT: '业务事件',
  CAPABILITY: '业务能力',
  BUSINESS_OBJECT: '业务对象',
  DOMAIN: '业务领域',
  SYSTEM: '应用系统',
  COMPONENT: '业务组件',
}

export interface ReferencePart {
  kind: 'separator' | 'token'
  text: string
}

export interface ReferenceLookupOptions {
  topic?: string
  baseline?: string
}

const NON_ASSET_VALUES = new Set(['无', '/', '\\', '-', '—', '--', '不适用', '暂无', '未指定', 'n/a', 'na'])
const SEARCH_CACHE = new Map<string, Asset[]>()
const MAX_PAGES = 3

export function referenceTarget(key: string): ReferenceTarget | undefined {
  return TARGETS[key]
}

export function referenceTargetLabel(target: ReferenceTarget): string {
  return TARGET_LABELS[target.type] || target.type
}

export function referenceValueUsable(value: string): boolean {
  const text = value.trim()
  if (!text) return false
  if (text.length > 500) return false
  if (/取自|填写|模型中的|若无|清单中|待补充|未提供|示例[:：]/u.test(text)) return false
  return true
}

export function referenceTokenLooksValid(token: string): boolean {
  const text = token.trim()
  return Boolean(text) && !NON_ASSET_VALUES.has(text.toLowerCase()) && referenceValueUsable(text)
}

export function splitReferenceParts(value: string): ReferencePart[] {
  return value
    .split(/([、,，;；\n]+)/u)
    .filter(Boolean)
    .flatMap<ReferencePart>((piece) => {
      if (/^[、,，;；\n]+$/u.test(piece)) return [{ kind: 'separator', text: piece }]
      const text = piece.trim()
      return text ? [{ kind: 'token', text }] : []
    })
}

function normalize(value: unknown): string {
  return String(value ?? '')
    .trim()
    .toLowerCase()
    .replace(/\s+/g, '')
    .replace(/（/g, '(')
    .replace(/）/g, ')')
}

function lookupVariants(token: string): string[] {
  const variants: string[] = []
  const push = (value: string) => {
    const text = value.trim()
    if (text && !variants.includes(text)) variants.push(text)
  }
  push(token)
  push(token.replace(/\s+/g, ' '))
  push(token.replace(/（/g, '(').replace(/）/g, ')'))
  push(token.replace(/\s*[（(]\s*[A-Za-z]\s*[）)]\s*$/u, ''))
  push(token.replace(/\s*[（(][^（）()]*[）)]\s*$/u, ''))
  push(token.replace(/[（(]\s*[UCDR]\s*[）)]\s*$/iu, ''))
  return variants
}

function matchesTarget(asset: Asset, target: ReferenceTarget, token: string): boolean {
  if (asset.type !== target.type) return false
  if (target.level && String(asset.attributes?.level || '') !== target.level) return false
  if (target.marketClass && String(asset.attributes?.marketClass || '') !== target.marketClass) return false
  const wanted = normalize(token)
  return normalize(asset.name) === wanted || normalize(asset.code) === wanted
}

async function searchAssets(type: ReferenceType, keyword: string, baseline?: string, domain = 'BUSINESS'): Promise<Asset[]> {
  const key = [domain, type, baseline || '', keyword].join('|')
  const cached = SEARCH_CACHE.get(key)
  if (cached) return cached
  const items: Asset[] = []
  for (let page = 1; page <= MAX_PAGES; page += 1) {
    const params = new URLSearchParams({
      domain,
      types: type,
      keyword,
      page: String(page),
      pageSize: '200',
    })
    if (baseline) params.set('baselineId', baseline)
    const result = await api<{ items?: Asset[]; total?: number }>(`/modeling/assets?${params}`, { timeout: 30000 })
    const pageItems = Array.isArray(result.items) ? result.items : []
    items.push(...pageItems)
    if (!pageItems.length || items.length >= Number(result.total ?? items.length)) break
  }
  SEARCH_CACHE.set(key, items)
  return items
}

function chooseMatch(matches: Asset[], target: ReferenceTarget, topic?: string): Asset | null {
  if (!matches.length) return null
  if ((target.type === 'PROCESS' || target.type === 'BUSINESS_ROLE') && topic) {
    const wanted = normalize(topic)
    const scoped = matches.filter((asset) =>
      normalize(asset.attributes?.topic) === wanted || normalize(asset.attributes?.domainName) === wanted,
    )
    if (scoped.length) return scoped[0]
    if (matches.length > 1) return null
  }
  return matches[0] || null
}

/**
 * 业务模型里的引用字段大多保存名称文本。这里按名称/编码回查已发布资产，
 * 并对同名角色等按当前领域消歧，避免跳到随机领域下的同名资产。
 */
export async function resolveReferenceAsset(
  token: string,
  target: ReferenceTarget,
  options: ReferenceLookupOptions = {},
): Promise<Asset | null> {
  if (target.type === 'COMPONENT' || !referenceTokenLooksValid(token)) return null
  for (const variant of lookupVariants(token)) {
    const items = await searchAssets(target.type, variant, options.baseline, target.domain || 'BUSINESS')
    const matches = items.filter((asset) => matchesTarget(asset, target, variant))
    if (!matches.length) continue
    const selected = chooseMatch(matches, target, options.topic)
    if (selected) return selected
  }
  return null
}

export function referenceRoute(asset: Asset, target: ReferenceTarget) {
  if (target.type === 'DOMAIN') return domainRoute(asset.name)
  if (target.type === 'BUSINESS_ROLE' && target.processContext) {
    return { path: '/business', query: { tab: 'process', asset: String(asset.id) } }
  }
  return assetDetailRoute(asset)
}

export function referenceFallbackRoute(target: ReferenceTarget, token: string) {
  if (target.fallback === 'business-stakeholders') {
    return { path: '/business', query: { tab: 'stakeholders', keyword: token } }
  }
  if (target.fallback === 'it-applications') {
    return { path: '/it', query: { domain: 'APPLICATION', tab: '415', keyword: token } }
  }
  return null
}

export function domainRoute(name: string) {
  return { path: '/business', query: { tab: 'process', domain: name } }
}

export function componentRoute(name: string) {
  return { path: '/business', query: { tab: 'capability', dimension: 'component', component: name } }
}

export function assetDetailRoute(asset: { id: unknown; domain?: unknown; type?: unknown }) {
  const id = String(asset.id)
  if (asset.domain === 'BUSINESS') {
    const type = typeof asset.type === 'string' ? asset.type : ''
    if (type && businessTabs[type]) return businessTarget({ type, id })
    return { path: '/business', query: { asset: id } }
  }
  if (asset.domain) return { path: '/it', query: { domain: String(asset.domain), asset: id } }
  return { path: '/modeling', query: { asset: id } }
}
