import { api, download, isData, segment, type Asset, type Data, type Draft, type GraphData } from './api'

import { connector, importedFlow } from './bpmnLayout'

export const businessTabs: Record<string, string> = {
  BUSINESS_OBJECT: 'object', DOMAIN: 'process', PROCESS: 'process', ENTITY: 'entity',
  PRODUCT: 'product', MARKET: 'market', CAPABILITY: 'capability', HIGH_REQUIREMENT: 'requirements',
  STAKEHOLDER: 'stakeholders', BUSINESS_ROLE: 'stakeholders', BUSINESS_EVENT: 'stakeholders',
  BUSINESS_COMPONENT: 'stakeholders', TOPIC: 'stakeholders',
}
export function businessTarget(asset: Pick<Asset, 'type' | 'id'>) {
  return { path: '/business', query: {
    tab: businessTabs[asset.type], asset: asset.id, view: asset.type === 'DOMAIN' ? 'domain' : undefined,
  } }
}
export const tiers = ['产品线', '产品组', '基础产品']
export const markets = ['客户', '渠道', '合作方']
export const marketKeys = ['customers', 'channels', 'partners']
export function indexGraph(graph: GraphData) {
  const codes = new Map(graph.nodes.map((a) => [a.code.toUpperCase(), a]))
  const ids = new Map(graph.nodes.map((a) => [String(a.id), a]))
  const names = new Map<string, Asset | null>()
  const children = new Map<Asset, Asset[]>(),
    parent = new Map<Asset, Asset>(),
    links = new Map<Asset, Set<Asset>>()
  function link(a: Asset, b: Asset) {
    links.get(a)?.add(b)
    links.get(b)?.add(a)
  }
  for (const a of graph.nodes) {
    links.set(a, new Set())
    children.set(a, [])
    const key = a.type + ':' + a.name
    names.set(key, names.has(key) ? null : a)
  }
  const importedParent = new Map<Asset, Asset>()
  const streams = new Map<string, Asset | null>()
  function streamKey(asset: Asset, value: unknown) {
    return `${asset.attributes.topic || asset.attributes.domainName || ''}:${String(value).trim().toUpperCase()}`
  }
  for (const a of graph.nodes) {
    if (a.type !== 'PROCESS' || a.attributes.level !== 'L2') continue
    for (const value of [a.attributes.streamCode, a.attributes.sourceCode, a.code]) {
      if (!value) continue
      const key = streamKey(a, value)
      streams.set(key, streams.has(key) && streams.get(key) !== a ? null : a)
    }
  }
  const contained = new Map<Asset, Asset | null>()
  for (const e of graph.edges) {
    const a = ids.get(String(e.sourceId)),
      b = ids.get(String(e.targetId))
    if (!a || !b) continue
    link(a, b)
    if (e.type === 'PART_OF' && a.type === 'PROCESS' && b.type === 'PROCESS' &&
      a.attributes.level === 'L2' && b.attributes.level === 'L3' &&
      (!a.attributes.topic || !b.attributes.topic || a.attributes.topic === b.attributes.topic)) {
      contained.set(b, contained.has(b) && contained.get(b) !== a ? null : a)
    }
    if (
      e.type === 'TREE_PARENT' || e.type === 'BELONGS_TO_OBJECT' ||
      (e.type === 'PART_OF' &&
        a.type === b.type &&
        (a.type !== 'PROCESS' || String(a.attributes.level) > String(b.attributes.level)))
    )
      importedParent.set(a, b)
    if (e.type === 'PART_OF' && a.type === 'PROCESS' && b.type === 'DOMAIN' && !importedParent.has(a))
      importedParent.set(a, b)
  }
  for (const a of graph.nodes) {
    const v = a.attributes
    const lookup = (type: string, value: unknown) => {
      const code = codes.get(String(value || '').toUpperCase())
      return code?.type === type ? code : names.get(type + ':' + value)
    }
    const domain = lookup('DOMAIN', v.domainCode || v.domainName || v.businessDomain)
    if (domain) link(a, domain)
    const imported = importedParent.get(a)
    const activity = a.type === 'PROCESS' && v.level === 'L3'
    const stream = activity && (streams.get(streamKey(a, String(v.sourceCode || a.code).trim().replace(/-\d+$/, ''))) || contained.get(a))
    const p =
      codes.get(
        String(v.parentCode || '')
          .trim()
          .toUpperCase(),
      ) ||
      (v.parentCode === '' && a.type !== 'ENTITY'
        ? undefined
        : (imported?.type === 'PROCESS' ? imported : stream || imported) ||
          (a.type === 'ENTITY'
            ? lookup('BUSINESS_OBJECT', v.businessObject)
            : lookup(a.type, v.parentName) || (a.type === 'PROCESS' ? domain : undefined)))
    if (p && p !== a) {
      parent.set(a, p)
      children.get(p)?.push(a)
      link(a, p)
    }
    for (const [key, type] of [
      ...marketKeys.map((k) => [k, 'MARKET']),
      ['capability', 'CAPABILITY'],
      ['capabilities', 'CAPABILITY'],
      ['inputEntities', 'ENTITY'],
      ['outputEntities', 'ENTITY'],
      ['businessObject', 'BUSINESS_OBJECT'],
    ]) {
      if (!v[key] || (key === 'businessObject' && a.type !== 'PROCESS')) continue
      for (const val of String(v[key] || '')
        .split(/[,，、;；\n]/)
        .filter(Boolean)) {
        const other = lookup(type, val.trim())
        if (other) link(a, other)
      }
    }
  }
  return { codes, ids, parent, children, links }
}
export async function draft(type: string, code: string, name: string, attributes: Data, base?: Asset) {
  if (base) {
    const latest = await api<Asset>(`/modeling/assets/${segment(base.id)}`)
    if (String(latest.version) !== String(base.version)) throw new Error('生效版本已变化，请刷新后重新编辑。')
  }
  return api<Draft>('/modeling/drafts', {
    method: 'POST',
    body: { domain: 'BUSINESS', assetId: base?.id, type, code, name, attributes },
  })
}
export function hasFlow(value: unknown) {
  return isData(value) && Array.isArray(value.nodes) && value.nodes.length > 0 && Array.isArray(value.edges)
}
export async function processModel(a: Asset, historical: boolean, signal?: AbortSignal) {
  if (historical || hasFlow(a.attributes.flow)) return a.attributes
  const rows = await api<Data[]>(`/modeling/assets/${segment(a.id)}/process-diagrams`, { signal })
  const flow = importedFlow(rows)
  return flow ? { ...a.attributes, flow } : a.attributes
}
export function saveJson(name: string, value: unknown) {
  download(new Blob([JSON.stringify(value, null, 2)], { type: 'application/json' }), name + '.json')
}
export function escapeHtml(value: unknown) {
  return String(value ?? '')
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
}
export function saveReport(name: string, body: string) {
  download(
    new Blob(
      [
        `<!doctype html><meta charset="utf-8"><title>${escapeHtml(name)}</title><style>body{font:14px/1.6 sans-serif;margin:30px;color:#302626}h1,h2{color:#a00000}pre{white-space:pre-wrap;overflow-wrap:anywhere}svg{max-width:100%;height:auto}article{break-inside:avoid;border-top:1px solid #ccc}</style><h1>${escapeHtml(name)}</h1>${body}`,
      ],
      { type: 'text/html;charset=utf-8' },
    ),
    name + '.html',
  )
}
export function flowSvg(data: Data, hot: string[] = []) {
  const flow = data.flow
  if (!isData(flow) || !Array.isArray(flow.nodes) || !Array.isArray(flow.edges) || !flow.nodes.length) return ''
  const nodes = flow.nodes.filter(isData).map(n => ({ ...n, x: Number(n.x), y: Number(n.y) } as Data & { x: number; y: number })),
    byId = new Map(nodes.map((n) => [n.id, n]))
  const w = Math.max(...nodes.map((n) => Number(n.x) + 160)),
    h = Math.max(...nodes.map((n) => Number(n.y) + 80))
  const lines = flow.edges
    .filter(isData)
    .map((e) => {
      const a = byId.get(e.from),
        b = byId.get(e.to)
      if (!a || !b) return ''
      const { path, x, y } = connector(a, b, nodes)
      return `<path d="${path}" fill="none" stroke="${hot.includes(String(e.id)) ? 'red' : '#965454'}" stroke-width="2" marker-end="url(#arrow)"/><text x="${x}" y="${y - 5}">${escapeHtml(e.label)}</text>`
    })
    .join('')
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}" font-size="12" text-anchor="middle"><defs><marker id="arrow" refX="8" refY="4" markerWidth="8" markerHeight="8" orient="auto"><path d="M0 0L8 4L0 8" fill="#a00000"/></marker></defs>${lines}${nodes.map((n) => `<g transform="translate(${Number(n.x)},${Number(n.y)})"><g stroke="${hot.includes(String(n.id)) ? 'red' : '#944'}" stroke-width="2" fill="#fff6f6">${n.type === 'gateway' ? '<polygon points="62,0 124,22 62,44 0,22"/>' : `<rect width="124" height="44" rx="${n.type === 'task' ? 5 : 22}"/>`}</g><text x="62" y="26">${escapeHtml(n.gatewayType === 'parallel' ? '+ ' : n.type === 'gateway' ? '× ' : '')}${escapeHtml(n.name)}</text></g>`).join('')}</svg>`
}
