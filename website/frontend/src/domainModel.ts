import { api, loadGraph, segment, type Asset, type GraphData } from './api'

export interface DomainRecord {
  id: string
  code: string
  name: string
  version: number
  domainLevelName: string
  serviceClass: string
  purpose: string
  definition: string
  scope: string
  scopeInclude: string
  scopeExclude: string
  capabilityText: string
  executiveRole: string
  systems: string
  departments: string
  standardCode?: string
  sourceCode?: string
}

export interface DomainWorkspace {
  baselineId?: string | null
  domains: DomainRecord[]
}

export function isPlaceholderDomainName(name?: string): boolean {
  const value = String(name || '').trim()
  return !value || value.startsWith('当前已确认的业务领域名称') || value.startsWith('依据：') || value.startsWith('业务领域编码M19沿用')
}

export function fetchDomainWorkspace(signal?: AbortSignal, baselineId = '') {
  const query = baselineId ? `?baselineId=${segment(baselineId)}` : ''
  return api<DomainWorkspace>(`/modeling/domains/workspace${query}`, { signal, timeout: 60000 })
}

const text = (asset: Asset, key: string) => String(asset.attributes?.[key] ?? '').trim()
function fromAssets(nodes: Asset[], baselineId?: string): DomainWorkspace {
  const domains = nodes.filter((asset) => asset.type === 'DOMAIN' && !isPlaceholderDomainName(asset.name)).map((asset): DomainRecord => ({
    id: String(asset.id), code: asset.code, name: asset.name, version: Number(asset.version) || 0,
    domainLevelName: text(asset, 'domainLevelName'), serviceClass: text(asset, 'serviceClass'),
    purpose: text(asset, 'purpose'), definition: text(asset, 'definition'), scope: text(asset, 'scope'),
    scopeInclude: text(asset, 'scopeInclude'), scopeExclude: text(asset, 'scopeExclude'),
    capabilityText: text(asset, 'capabilityText'), executiveRole: text(asset, 'executiveRole'),
    systems: text(asset, 'systems'), departments: text(asset, 'departments'),
    standardCode: text(asset, 'standardCode'), sourceCode: text(asset, 'sourceCode'),
  }))
  return { baselineId, domains }
}

export function domainWorkspaceFromGraph(graph: GraphData): DomainWorkspace {
  return fromAssets(graph.nodes, graph.baselineId)
}

/** 新接口部署前的兼容读取：只读取 DOMAIN 并剔除模板占位行。 */
export async function fetchDomainWorkspaceFallback(signal?: AbortSignal, baselineId = '', refresh = false): Promise<DomainWorkspace> {
  if (baselineId) {
    const graph = await loadGraph(`baselineId=${segment(baselineId)}`, { signal, refresh })
    return domainWorkspaceFromGraph(graph)
  }
  const items: Asset[] = []
  let resolvedBaseline: string | undefined
  for (let page = 1; ; page += 1) {
    const result = await api<{ items: Asset[]; total: number; baselineId?: string }>(
      `/modeling/assets?domain=BUSINESS&types=DOMAIN&page=${page}&pageSize=200`, { signal, timeout: 60000 })
    items.push(...result.items)
    resolvedBaseline = result.baselineId
    if (!result.items.length || items.length >= result.total) break
  }
  return fromAssets(items, resolvedBaseline)
}
