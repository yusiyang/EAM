import { api, loadGraph, segment, type Asset, type GraphData } from './api'
import { capabilityTaxonomy } from './capabilityTaxonomy'

export interface CapabilityRecord {
  id: string
  code: string
  name: string
  version: number
  implementationStatus: string
  level: string
  domain: string
  topicText?: string
  sourceBasis: string
  ownerDepartment: string
  responsibleComponentText: string
  responsibleActivityText?: string
  purpose: string
  definition: string
  scope: string
  standardCode?: string
  /** 后台源表回填字段；旧接口或尚未完成迁移时由 capabilityTaxonomy 兜底。 */
  level1Name?: string
  level2Name?: string
  sourceOrder?: number
  /** 以下层级来自源表 2.1业务能力清单：当前业务资产只落了 L3，一级/二级由源表清单恢复。 */
  l1: string
  l2: string
  order: number
}

export interface CapabilityRequirement {
  id: string
  code: string
  name: string
  version: number
  number: string
  domain: string
  priority: string
  relatedCapabilities: string
  description?: string
  painPoint?: string
  expectedOutcome?: string
  digitalDirection?: string
  proposingDepartment?: string
}

export interface CapabilityDomainRef { id: string; code: string; name: string }

export interface CapabilityWorkspace {
  baselineId?: string | null
  capabilities: CapabilityRecord[]
  requirements: CapabilityRequirement[]
  domains: CapabilityDomainRef[]
}

const text = (attrs: Record<string, unknown> | undefined, key: string) => String(attrs?.[key] ?? '').trim()

export async function fetchCapabilityWorkspace(signal?: AbortSignal, baselineId = '') {
  const query = baselineId ? `?baselineId=${segment(baselineId)}` : ''
  return enrichCapabilityWorkspace(await api<CapabilityWorkspace>(`/modeling/capabilities/workspace${query}`, { signal, timeout: 60000 }))
}

/**
 * 新后端接口上线前的兼容读取：从旧业务图谱中提取与专用接口相同的能力/需求字段。
 * 只作为 404/405 的降级路径，正常加载应走轻量 workspace 接口。
 */
export function capabilityWorkspaceFromGraph(graph: GraphData): CapabilityWorkspace {
  return capabilityWorkspaceFromAssets(graph.nodes, graph.baselineId)
}

function capabilityWorkspaceFromAssets(nodes: Asset[], baselineId?: string): CapabilityWorkspace {
  const capabilities = nodes.filter((asset) => asset.type === 'CAPABILITY').map((asset): CapabilityRecord => {
    const taxonomy = capabilityTaxonomy[asset.name]
    const sourceOrder = Number(asset.attributes?.sourceOrder)
    return {
      id: String(asset.id), code: asset.code, name: asset.name, version: Number(asset.version) || 0,
      implementationStatus: text(asset.attributes, 'implementationStatus'), level: text(asset.attributes, 'level'),
      domain: text(asset.attributes, 'domainName'), topicText: text(asset.attributes, 'topicText'),
      sourceBasis: text(asset.attributes, 'sourceBasis'), ownerDepartment: text(asset.attributes, 'ownerDepartment'),
      responsibleComponentText: text(asset.attributes, 'responsibleComponentText'),
      responsibleActivityText: text(asset.attributes, 'responsibleActivityText'), purpose: text(asset.attributes, 'purpose'),
      definition: text(asset.attributes, 'definition'), scope: text(asset.attributes, 'scope'),
      standardCode: text(asset.attributes, 'standardCode'),
      level1Name: text(asset.attributes, 'level1Name'), level2Name: text(asset.attributes, 'level2Name'),
      sourceOrder: Number.isFinite(sourceOrder) && sourceOrder > 0 ? sourceOrder : undefined,
      l1: text(asset.attributes, 'level1Name') || taxonomy?.l1 || '未归类',
      l2: text(asset.attributes, 'level2Name') || taxonomy?.l2 || '未归类',
      order: Number.isFinite(sourceOrder) && sourceOrder > 0 ? sourceOrder : taxonomy?.order ?? 9999,
    }
  })
  const requirements = nodes.filter((asset) => asset.type === 'HIGH_REQUIREMENT').map((asset): CapabilityRequirement => ({
    id: String(asset.id), code: asset.code, name: asset.name, version: Number(asset.version) || 0,
    number: text(asset.attributes, 'requirementNo'), domain: text(asset.attributes, 'domainName'),
    priority: text(asset.attributes, 'priority'), relatedCapabilities: text(asset.attributes, 'relatedCapabilities'),
    description: text(asset.attributes, 'description'), painPoint: text(asset.attributes, 'painPoint'),
    expectedOutcome: text(asset.attributes, 'expectedOutcome'), digitalDirection: text(asset.attributes, 'digitalDirection'),
    proposingDepartment: text(asset.attributes, 'proposingDepartment'),
  }))
  const domains = nodes.filter((asset) => asset.type === 'DOMAIN').map((asset) => ({
    id: String(asset.id), code: asset.code, name: asset.name,
  }))
  return { baselineId, capabilities, requirements, domains }
}

function enrichCapabilityWorkspace(data: CapabilityWorkspace): CapabilityWorkspace {
  return {
    ...data,
    capabilities: (data.capabilities || []).map((cap) => {
      const taxonomy = capabilityTaxonomy[cap.name]
      return {
        ...cap,
        l1: cap.level1Name || taxonomy?.l1 || '未归类',
        l2: cap.level2Name || taxonomy?.l2 || '未归类',
        order: cap.sourceOrder && cap.sourceOrder > 0 ? cap.sourceOrder : taxonomy?.order ?? 9999,
      }
    }),
  }
}

/** 新接口部署前的兼容读取：现行业务资产接口本身已能按类型返回完整属性。 */
export async function fetchCapabilityWorkspaceFallback(signal?: AbortSignal, baselineId = '', refresh = false): Promise<CapabilityWorkspace> {
  if (baselineId) {
    const graph = await loadGraph(`baselineId=${segment(baselineId)}`, { signal, refresh })
    return capabilityWorkspaceFromGraph(graph)
  }
  const nodes: Asset[] = []
  let resolvedBaseline: string | undefined
  for (let page = 1; ; page += 1) {
    const result = await api<{ items: Asset[]; total: number; baselineId?: string }>(
      `/modeling/assets?domain=BUSINESS&types=${encodeURIComponent('CAPABILITY,HIGH_REQUIREMENT,DOMAIN')}&page=${page}&pageSize=200`,
      { signal, timeout: 60000 },
    )
    nodes.push(...result.items)
    resolvedBaseline = result.baselineId
    if (!result.items.length || nodes.length >= result.total) break
  }
  return capabilityWorkspaceFromAssets(nodes, resolvedBaseline)
}

function capabilityAsset(cap: CapabilityRecord): Asset {
  return {
    id: cap.id, code: cap.code, name: cap.name, domain: 'BUSINESS', type: 'CAPABILITY', status: 'ACTIVE',
    version: cap.version, orgId: '', updatedAt: '',
    attributes: {
      level: cap.level, level1Name: cap.level1Name || cap.l1, level2Name: cap.level2Name || cap.l2,
      sourceOrder: cap.sourceOrder || cap.order, implementationStatus: cap.implementationStatus, domainName: cap.domain,
      topicText: cap.topicText || '', sourceBasis: cap.sourceBasis, ownerDepartment: cap.ownerDepartment,
      responsibleComponentText: cap.responsibleComponentText, responsibleActivityText: cap.responsibleActivityText || '',
      purpose: cap.purpose, definition: cap.definition, scope: cap.scope, standardCode: cap.standardCode || '',
    },
  }
}

function domainAsset(domain: CapabilityDomainRef): Asset {
  return {
    id: domain.id, code: domain.code, name: domain.name, domain: 'BUSINESS', type: 'DOMAIN', status: 'ACTIVE',
    version: 0, orgId: '', updatedAt: '', attributes: {},
  }
}

export function capabilityToolGraph(workspace: CapabilityWorkspace): GraphData {
  return { nodes: [...workspace.capabilities.map(capabilityAsset), ...workspace.domains.map(domainAsset)], edges: [] }
}
