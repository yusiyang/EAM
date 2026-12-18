export const CPC_FONT = "-apple-system, BlinkMacSystemFont, 'Segoe UI', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', 'Helvetica Neue', Arial, sans-serif"
export const MARKET_LEVEL_NAMES = ['根节点', '一级分类', '二级分类', '三级分类']

export function parseMarketLevel(value: unknown): number | null {
  if (value == null) return null
  const raw = String(value).trim()
  if (!raw) return null
  if (/^\d+$/.test(raw)) return Number(raw)
  const ascii = raw.match(/^l\s*(\d+)$/i)
  if (ascii) return Number(ascii[1])
  const cn = '零一二三四五六七八九'
  const zh = raw.match(/^([零一二三四五六七八九])\s*级/)
  if (zh) return cn.indexOf(zh[1])
  if (raw[0] === '根') return 0
  return null
}

export function marketLevelName(level: number | null | undefined): string {
  if (level == null) return '未分级'
  return MARKET_LEVEL_NAMES[level] || `${level}级分类`
}

let measureContext: CanvasRenderingContext2D | null | undefined
function textContext(): CanvasRenderingContext2D | null {
  if (measureContext === undefined) {
    try {
      measureContext = typeof document === 'undefined' ? null : document.createElement('canvas').getContext('2d')
    } catch {
      measureContext = null
    }
  }
  return measureContext
}

export function measureText(text: string, size: number, weight = 500): number {
  const value = String(text ?? '')
  if (!value) return 0
  const ctx = textContext()
  if (ctx) {
    ctx.font = `${weight} ${size}px ${CPC_FONT}`
    return ctx.measureText(value).width
  }
  let width = 0
  for (const ch of value) width += ch.charCodeAt(0) > 0xff ? size : size * 0.56
  return width
}

function ellipsizeText(line: string, maxWidth: number, size: number, weight: number): string {
  const chars = Array.from(line)
  const tail = '…'
  if (measureText(line + tail, size, weight) <= maxWidth) return line + tail
  while (chars.length && measureText(chars.join('') + tail, size, weight) > maxWidth) chars.pop()
  return chars.join('') + tail
}

export function wrapText(raw: string, maxWidth: number, size: number, weight: number, maxLines: number): string[] {
  const text = String(raw ?? '').replace(/\s+/g, ' ').trim()
  if (!text) return []
  const limit = Math.max(1, Math.floor(maxLines))
  const fits = (value: string) => measureText(value, size, weight) <= maxWidth
  const tokens = text.match(/[A-Za-z0-9_.\-/@]+|\s|[^\sA-Za-z0-9_.\-/@]/g) || []
  const lines: string[] = []
  let line = ''
  const flush = () => {
    const trimmed = line.trim()
    if (trimmed) lines.push(trimmed)
    line = ''
  }
  for (const token of tokens) {
    if (/\s/.test(token)) {
      if (line && fits(line + ' ')) line += ' '
      else flush()
      continue
    }
    if (fits(line + token)) {
      line += token
      continue
    }
    if (line.trim()) flush()
    if (fits(token)) {
      line = token
      continue
    }
    for (const ch of token) {
      if (line && !fits(line + ch)) flush()
      line += ch
    }
  }
  flush()
  if (lines.length <= limit) return lines
  const kept = lines.slice(0, limit)
  kept[limit - 1] = ellipsizeText(kept[limit - 1], maxWidth, size, weight)
  return kept
}

/* ---------------- 模型 ---------------- */

export interface CpcNodeInput {
  key: string
  name: string
  code: string
  level: number | null
  definition?: string
}

export interface CpcInput {
  category: string
  nodes: CpcNodeInput[]
  parents: Record<string, string | undefined>
}

export type CpcMode = 'tree' | 'forest' | 'none'
export type CpcBoxKind = 'root' | 'group' | 'item' | 'leaf'

export interface CpcNode {
  key: string
  code: string
  name: string
  definition: string
  level: number | null
  depth: number
  children: CpcNode[]
}

export interface CpcGroup {
  root: CpcNode | null
  columns: CpcNode[]
}

export interface CpcLegendSpec {
  kind: CpcBoxKind
  label: string
}

export interface CpcModel {
  mode: CpcMode
  category: string
  title: string
  subtitle: string
  description: string
  groups: CpcGroup[]
  legend: CpcLegendSpec[]
  nodeCount: number
}

function displayName(node: { name?: string; code?: string }): string {
  return String(node.name || node.code || '未命名').trim() || '未命名'
}

/* ---------------- 画布度量（对齐首版 demo 的 org-chart 尺寸） ---------------- */

const PAD_X = 28
const PAD_TOP = 16
const PAD_BOTTOM = 28
const COL_GAP = 22
const GROUP_GAP = 44
const ROOT_GAP = 38
const BUS_DROP = 18
const ITEMS_MARGIN = 10
const ITEM_GAP = 8
const KIDS_MARGIN = 6
const KID_GAP = 5
const KID_INDENT = 14
const INDENT_L2 = 22
const INDENT_L3 = 22
const TRUNK_HEAD = 14
const TRUNK_ITEM = 12
const TRUNK_KID = 10

interface BoxSpec {
  size: number
  weight: number
  padX: number
  padY: number
  minH: number
  lineHeight: number
  radius: number
}

const BOX_SPEC: Record<CpcBoxKind, BoxSpec> = {
  root: { size: 17, weight: 700, padX: 38, padY: 11, minH: 46, lineHeight: 1.35, radius: 12 },
  group: { size: 15, weight: 700, padX: 14, padY: 7, minH: 40, lineHeight: 1.35, radius: 10 },
  item: { size: 12.5, weight: 600, padX: 12, padY: 6, minH: 32, lineHeight: 1.35, radius: 8 },
  leaf: { size: 12, weight: 500, padX: 10, padY: 4, minH: 26, lineHeight: 1.35, radius: 6 },
}

export function cpcColumnWidth(cols: number): number {
  if (cols >= 5) return 228
  if (cols === 4) return 256
  if (cols === 3) return 292
  return 340
}

export interface CpcBox {
  key: string
  nodeKey: string
  kind: CpcBoxKind
  depth: number
  x: number
  y: number
  w: number
  h: number
  lines: string[]
  label: string
  tooltip: string
  /** 自定义填充色，仅用于前端布局覆盖，不写入模型数据 */
  fill?: string
}

export interface CpcText {
  x: number
  y: number
  text: string
  size: number
  weight: number
  fill: string
  anchor: 'start' | 'middle' | 'end'
}

export interface CpcLegendItem {
  x: number
  y: number
  kind: CpcBoxKind
  label: string
  textX: number
  textY: number
}

export interface CpcDecor {
  kind: 'rule' | 'sep'
  x: number
  y: number
  w: number
  h: number
}

export const CPC_ROOTS_KEY = '#roots'

/** 单节点布局覆盖：纯展示调整，不参与模型数据 */
export interface CpcNodeLayoutOverride {
  dx?: number
  dy?: number
  w?: number
  h?: number
  fill?: string
}

export type CpcEditMode = 'free' | 'structured'

export interface CpcLayoutSpacing {
  /** 行间距百分比（50–200，缺省 100） */
  row?: number
  /** 列间距百分比（50–200，缺省 100） */
  col?: number
}

export interface CpcLayoutOverrides {
  /** 父节点 key（根级用 CPC_ROOTS_KEY）→ 子节点 key 顺序 */
  order?: Record<string, string[]>
  nodes?: Record<string, CpcNodeLayoutOverride>
  spacing?: CpcLayoutSpacing
  /** 布局编辑方式：structured 下仅保留顺序/颜色/间距，忽略单节点偏移与尺寸 */
  mode?: CpcEditMode
}

export interface CpcLayoutOptions {
  header?: boolean
  note?: string
  exportTime?: string
  overrides?: CpcLayoutOverrides
}

export function orderChildren<T>(
  items: T[],
  keyOf: (item: T) => string,
  parentKey: string,
  order?: Record<string, string[]>,
): T[] {
  const list = order?.[parentKey]
  if (!list || !list.length || items.length < 2) return items
  const pos = new Map<string, number>()
  for (let i = 0; i < list.length; i += 1) pos.set(list[i], i)
  return items
    .map((item, index) => ({ item, index, p: pos.has(keyOf(item)) ? pos.get(keyOf(item))! : Number.MAX_SAFE_INTEGER }))
    .sort((a, b) => a.p - b.p || a.index - b.index)
    .map((x) => x.item)
}

export interface CpcLayout {
  width: number
  height: number
  boxes: CpcBox[]
  paths: { root: string; tree: string }
  texts: CpcText[]
  decor: CpcDecor[]
  legend: CpcLegendItem[]
}

function r1(n: number): number {
  return Math.round(n * 10) / 10
}

function kindOfDepth(depth: number): CpcBoxKind {
  if (depth <= 0) return 'root'
  if (depth === 1) return 'group'
  if (depth === 2) return 'item'
  return 'leaf'
}

export interface CpcBoxPaint {
  fill: string
  stroke: string
  strokeWidth: number
  text: string
  radius: number
}

export function cpcTextOn(fill: string): string {
  const m = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(fill.trim())
  if (!m) return '#ffffff'
  const hex = m[1].length === 3 ? m[1].replace(/./g, (c) => c + c) : m[1]
  const r = parseInt(hex.slice(0, 2), 16) / 255
  const g = parseInt(hex.slice(2, 4), 16) / 255
  const b = parseInt(hex.slice(4, 6), 16) / 255
  const lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
  return lum > 0.6 ? '#1f2329' : '#ffffff'
}

export function boxPaint(box: Pick<CpcBox, 'kind'> & { fill?: string }, state: { selected?: boolean; matched?: boolean } = {}): CpcBoxPaint {
  const spec = BOX_SPEC[box.kind]
  const custom = typeof box.fill === 'string' && box.fill ? box.fill : undefined
  const tint = custom ? cpcTextOn(custom) : undefined
  if (box.kind === 'root' || box.kind === 'group') {
    return {
      fill: custom || (box.kind === 'root' ? 'url(#cpcRoot)' : 'url(#cpcGroup)'),
      stroke: 'none',
      strokeWidth: 0,
      text: tint || '#ffffff',
      radius: spec.radius,
    }
  }
  if (state.selected) {
    return { fill: custom || '#fff3f3', stroke: '#c00000', strokeWidth: 2, text: tint || '#a30000', radius: spec.radius }
  }
  if (state.matched) {
    return { fill: custom || '#fff9ec', stroke: '#e8a020', strokeWidth: 1.5, text: tint || '#7a4a00', radius: spec.radius }
  }
  if (box.kind === 'item') return { fill: custom || 'url(#cpcItem)', stroke: '#efcaca', strokeWidth: 1, text: tint || '#8a1d1d', radius: spec.radius }
  return { fill: custom || '#fffbfb', stroke: '#f0dada', strokeWidth: 1, text: tint || '#6f3a3a', radius: spec.radius }
}

export interface CpcBoxRing {
  x: number
  y: number
  w: number
  h: number
  rx: number
  stroke: string
  sw: number
}

export interface CpcBoxView {
  box: CpcBox
  paint: CpcBoxPaint
  sel: boolean
  matched: boolean
  dim: boolean
  white: boolean
  ring: CpcBoxRing | null
  texts: { x: number; y: number; text: string; size: number; weight: number; fill: string }[]
}

export function boxLinePositions(box: Pick<CpcBox, 'kind' | 'h' | 'lines'>): { text: string; y: number }[] {
  const spec = BOX_SPEC[box.kind]
  const lineH = spec.size * spec.lineHeight
  const total = box.lines.length * lineH
  const top = box.h / 2 - total / 2
  return box.lines.map((text, i) => ({ text, y: r1(top + (i + 0.5) * lineH + spec.size * 0.35) }))
}

export function boxTextItems(box: CpcBox, state: { selected?: boolean; matched?: boolean } = {}): CpcText[] {
  const spec = BOX_SPEC[box.kind]
  const paint = boxPaint(box, state)
  return boxLinePositions(box).map((line) => ({
    x: r1(box.x + box.w / 2),
    y: r1(box.y + line.y),
    text: line.text,
    size: spec.size,
    weight: spec.weight,
    fill: paint.text,
    anchor: 'middle' as const,
  }))
}

/* ---------------- 建树 ---------------- */

export function buildCpc(input: CpcInput): CpcModel {
  const { category, nodes, parents } = input
  const dim = category === '未分类' ? '未分类' : category
  const title = `${dim}分层分类视图`
  const legend: CpcLegendSpec[] = [
    { kind: 'root', label: '根节点 L0' },
    { kind: 'group', label: '一级分类 L1' },
    { kind: 'item', label: '二级分类 L2' },
    { kind: 'leaf', label: '三级分类 L3' },
  ]
  const nodeCount = nodes.length
  const byKey = new Map<string, CpcNode>()
  for (const n of nodes) {
    if (!n || n.key == null || byKey.has(n.key)) continue
    byKey.set(n.key, {
      key: n.key,
      code: String(n.code ?? ''),
      name: displayName(n),
      definition: String(n.definition ?? '').trim(),
      level: n.level,
      depth: 0,
      children: [],
    })
  }
  const all = [...byKey.values()]
  const cmp = (a: CpcNode, b: CpcNode): number => {
    const la = a.level ?? 99
    const lb = b.level ?? 99
    if (la !== lb) return la - lb
    const c = a.code.localeCompare(b.code, 'zh', { numeric: true })
    if (c) return c
    const n = a.name.localeCompare(b.name, 'zh')
    return n || a.key.localeCompare(b.key)
  }

  const parentKey = new Map<string, string>()
  for (const n of all) {
    const pkey = parents[n.key]
    if (pkey && pkey !== n.key && byKey.has(pkey)) parentKey.set(n.key, pkey)
  }
  // 防环：沿上级链回溯，遇到环时断开环入口节点的上级关系
  for (const n of all) {
    const seen = new Set<string>()
    let cur: string | undefined = n.key
    while (cur !== undefined) {
      if (seen.has(cur)) {
        parentKey.delete(cur)
        break
      }
      seen.add(cur)
      cur = parentKey.get(cur)
    }
  }

  const rootNodes: CpcNode[] = []
  for (const n of all) {
    const pkey = parentKey.get(n.key)
    if (pkey) byKey.get(pkey)!.children.push(n)
    else rootNodes.push(n)
  }
  rootNodes.sort(cmp)
  for (const n of all) n.children.sort(cmp)

  const counts: number[] = []
  const walk = (n: CpcNode, depth: number) => {
    n.depth = depth
    counts[depth] = (counts[depth] || 0) + 1
    for (const c of n.children) walk(c, depth + 1)
  }
  for (const r of rootNodes) walk(r, 0)

  if (!all.length || !parentKey.size) {
    const levelCounts = new Map<number, number>()
    for (const n of all) {
      if (n.level == null) continue
      levelCounts.set(n.level, (levelCounts.get(n.level) || 0) + 1)
    }
    const lvParts = [...levelCounts.entries()].sort((a, b) => a[0] - b[0]).map(([lv, c]) => `L${lv} ${c}`)
    const subtitle = `共 ${nodeCount} 个分类节点${lvParts.length ? `（${lvParts.join(' · ')}）` : ''} · 暂无上下级归属关系`
    const byLevel = [...all].sort((a, b) => (a.level ?? 99) - (b.level ?? 99) || cmp(a, b))
    return {
      mode: 'none',
      category,
      title,
      subtitle,
      description: byLevel[0]?.definition || '',
      groups: [],
      legend,
      nodeCount,
    }
  }

  const mode: CpcMode = rootNodes.length === 1 ? 'tree' : 'forest'
  const parts: string[] = []
  let maxDepth = 0
  counts.forEach((c, d) => {
    if (!c) return
    maxDepth = Math.max(maxDepth, d)
    parts.push(d === 0 ? `${c} 个根节点` : `${c} 个${marketLevelName(d)}`)
  })
  const chain: string[] = []
  for (let d = 1; d <= maxDepth; d += 1) if (counts[d]) chain.push(`L${d}`)
  const subtitle = parts.join(' · ') + (chain.length > 1 ? `（${chain.join(' → ')}）` : '')
  const groups: CpcGroup[] = rootNodes.map((r) => ({ root: r, columns: r.children }))
  const descNode = (mode === 'tree' ? rootNodes[0] : [...all].sort((a, b) => (a.level ?? 99) - (b.level ?? 99) || cmp(a, b))[0]) as CpcNode | undefined
  return {
    mode,
    category,
    title,
    subtitle,
    description: descNode?.definition || '',
    groups,
    legend,
    nodeCount,
  }
}

/* ---------------- 布局 ---------------- */

function measureRootBox(name: string, ov?: CpcNodeLayoutOverride): { lines: string[]; w: number; h: number } {
  const spec = BOX_SPEC.root
  let lines: string[]
  let w: number
  if (ov?.w) {
    w = Math.max(48, Math.round(ov.w))
    const wrapped = wrapText(name, Math.max(16, w - spec.padX * 2), spec.size, spec.weight, 2)
    lines = wrapped.length ? wrapped : [name]
  } else {
    const wrapped = wrapText(name, 320, spec.size, spec.weight, 2)
    lines = wrapped.length ? wrapped : [name]
    const lineW = Math.max(0, ...lines.map((l) => measureText(l, spec.size, spec.weight)))
    w = Math.max(150, Math.ceil(lineW + spec.padX * 2))
  }
  let h = Math.max(spec.minH, Math.ceil(spec.padY * 2 + lines.length * spec.size * spec.lineHeight))
  if (ov?.h) h = Math.max(h, Math.round(ov.h))
  return { lines, w, h }
}

export function layoutCpc(model: CpcModel, options: CpcLayoutOptions = {}): CpcLayout {
  const boxes: CpcBox[] = []
  const texts: CpcText[] = []
  const legend: CpcLegendItem[] = []
  const decor: CpcDecor[] = []
  const rootLinks: { root: CpcBox; head: CpcBox }[] = []
  const trunkLinks: { parent: CpcBox; kids: CpcBox[]; dx: number }[] = []
  const withHeader = !!options.header && model.mode !== 'none'
  const order = options.overrides?.order
  const nodeOv = (key: string): CpcNodeLayoutOverride | undefined => options.overrides?.nodes?.[key]
  const spacing = options.overrides?.spacing
  const spacingK = (v: number | undefined) => Math.min(2, Math.max(0.5, (typeof v === 'number' && Number.isFinite(v) ? v : 100) / 100))
  const rowK = spacingK(spacing?.row)
  const colK = spacingK(spacing?.col)
  const rootGap = Math.round(ROOT_GAP * rowK)
  const itemsMargin = Math.round(ITEMS_MARGIN * rowK)
  const itemGap = Math.round(ITEM_GAP * rowK)
  const kidsMargin = Math.round(KIDS_MARGIN * rowK)
  const kidGap = Math.round(KID_GAP * rowK)
  const colGap = Math.round(COL_GAP * colK)
  const groupGap = Math.round(GROUP_GAP * colK)

  if (model.mode === 'none' || !model.groups.length) {
    return { width: 320, height: 200, boxes, paths: { root: '', tree: '' }, texts, decor, legend }
  }

  const groups = orderChildren(model.groups, (g) => g.root?.key ?? '', CPC_ROOTS_KEY, order)
  const maxCols = Math.max(1, ...groups.map((g) => Math.max(1, g.columns.length)))
  const colW = cpcColumnWidth(maxCols)

  const plans = groups.map((g) => {
    const columns = g.root ? orderChildren(g.columns, (c) => c.key, g.root.key, order) : g.columns
    const innerW = columns.length ? columns.length * colW + (columns.length - 1) * colGap : 0
    const rootSize = g.root ? measureRootBox(g.root.name, nodeOv(g.root.key)) : { lines: [], w: 0, h: 0 }
    return { root: g.root, columns, innerW, rootSize, width: Math.max(innerW, rootSize.w) }
  })
  const groupsW = plans.reduce((s, p) => s + p.width, 0) + Math.max(0, plans.length - 1) * groupGap
  const contentW = groupsW + PAD_X * 2
  let width = Math.max(withHeader ? 720 : 0, contentW, 320)
  let cursorX = Math.round((width - groupsW) / 2)
  const planX = plans.map((p) => {
    const x = cursorX
    cursorX += p.width + groupGap
    return x
  })

  let y = PAD_TOP
  if (withHeader) {
    const hx = PAD_X
    const hw = width - PAD_X * 2
    texts.push({ x: hx, y: y + 24, text: model.title, size: 23, weight: 800, fill: '#a80000', anchor: 'start' })
    texts.push({ x: hx, y: y + 24 + 20, text: model.subtitle, size: 13, weight: 400, fill: '#626e80', anchor: 'start' })
    const ruleY = y + 24 + 20 + 10
    decor.push({ kind: 'rule', x: hx, y: ruleY, w: hw, h: 3 })
    const defText = model.description ? `分类定义：${model.description}` : '分类结构：根节点 → 一级分类 → 二级分类 → 三级分类。'
    const defLines = wrapText(defText, hw, 13, 400, 3)
    let dy = ruleY + 3 + 22
    for (const line of defLines) {
      texts.push({ x: hx, y: dy, text: line, size: 13, weight: 400, fill: '#5a6473', anchor: 'start' })
      dy += 13 * 1.8
    }
    y = dy - 13 * 1.8 + 6
  }

  const chartTop = Math.round(y)
  const boxOf = new Map<string, CpcBox>()
  const nodeParent = new Map<string, string>()

  const placeBox = (node: CpcNode, kind: CpcBoxKind, x: number, top: number, w: number, preset?: { lines: string[]; h: number }): CpcBox => {
    const spec = BOX_SPEC[kind]
    const ov = nodeOv(node.key)
    if (ov?.w) w = Math.max(48, Math.round(ov.w))
    let lines: string[]
    let h: number
    if (preset && ov?.w == null) {
      lines = preset.lines
      h = preset.h
    } else {
      const wrapped = wrapText(node.name, Math.max(16, w - spec.padX * 2), spec.size, spec.weight, 3)
      lines = wrapped.length ? wrapped : [node.name]
      h = Math.max(spec.minH, Math.ceil(spec.padY * 2 + lines.length * spec.size * spec.lineHeight))
    }
    if (ov?.h) h = Math.max(h, Math.round(ov.h))
    const box: CpcBox = {
      key: `b${boxes.length}`,
      nodeKey: node.key,
      kind,
      depth: node.depth,
      x: Math.round(x),
      y: Math.round(top),
      w: Math.round(w),
      h,
      lines,
      label: node.name,
      tooltip: node.code ? `${node.code} ${node.name}` : node.name,
      fill: ov?.fill || undefined,
    }
    boxes.push(box)
    boxOf.set(node.key, box)
    return box
  }

  const placeKids = (nodes: CpcNode[], parentKey: string, x: number, top: number, w: number): { boxes: CpcBox[]; bottom: number } => {
    const placed: CpcBox[] = []
    let cursor = top
    for (const n of orderChildren(nodes, (c) => c.key, parentKey, order)) {
      const box = placeBox(n, 'leaf', x, cursor, w)
      nodeParent.set(n.key, parentKey)
      placed.push(box)
      cursor = box.y + box.h
      if (n.children.length) {
        cursor += kidsMargin
        const res = placeKids(n.children, n.key, box.x + KID_INDENT, cursor, box.w - KID_INDENT)
        if (res.boxes.length) trunkLinks.push({ parent: box, kids: res.boxes, dx: TRUNK_KID })
        cursor = res.bottom
      }
      cursor += kidGap
    }
    return { boxes: placed, bottom: Math.max(top, cursor - kidGap) }
  }

  const rootBoxes = new Map<string, CpcBox>()
  let maxRootBottom = chartTop
  for (let i = 0; i < plans.length; i += 1) {
    const p = plans[i]
    if (!p.root) continue
    const rx = planX[i] + p.width / 2 - p.rootSize.w / 2
    const box = placeBox(p.root, 'root', rx, chartTop, p.rootSize.w, { lines: p.rootSize.lines, h: p.rootSize.h })
    rootBoxes.set(p.root.key, box)
    maxRootBottom = Math.max(maxRootBottom, box.y + box.h)
  }
  const colsTop = maxRootBottom + rootGap
  let contentBottom = maxRootBottom

  for (let i = 0; i < plans.length; i += 1) {
    const p = plans[i]
    let colX = planX[i] + (p.width - p.innerW) / 2
    const rootBox = p.root ? rootBoxes.get(p.root.key) : undefined
    for (const colNode of p.columns) {
      const head = placeBox(colNode, 'group', colX, colsTop, colW)
      if (p.root) nodeParent.set(colNode.key, p.root.key)
      if (rootBox) rootLinks.push({ root: rootBox, head })
      const items = orderChildren(colNode.children, (c) => c.key, colNode.key, order)
      const placedItems: CpcBox[] = []
      let cursor = colsTop + head.h + itemsMargin
      for (const itemNode of items) {
        const itemBox = placeBox(itemNode, 'item', colX + INDENT_L2, cursor, colW - INDENT_L2)
        nodeParent.set(itemNode.key, colNode.key)
        placedItems.push(itemBox)
        cursor = itemBox.y + itemBox.h
        if (itemNode.children.length) {
          cursor += kidsMargin
          const res = placeKids(itemNode.children, itemNode.key, itemBox.x + INDENT_L3, cursor, itemBox.w - INDENT_L3)
          if (res.boxes.length) trunkLinks.push({ parent: itemBox, kids: res.boxes, dx: TRUNK_ITEM })
          cursor = res.bottom
        }
        cursor += itemGap
      }
      if (placedItems.length) {
        trunkLinks.push({ parent: head, kids: placedItems, dx: TRUNK_HEAD })
        contentBottom = Math.max(contentBottom, cursor - itemGap)
      } else {
        const phY = colsTop + head.h + 24
        texts.push({ x: colX + colW / 2, y: phY, text: '暂无下级分类', size: 12, weight: 400, fill: '#9aa3b2', anchor: 'middle' })
        contentBottom = Math.max(contentBottom, phY + 4)
      }
      contentBottom = Math.max(contentBottom, colsTop + head.h)
      colX += colW + colGap
    }
    contentBottom = Math.max(contentBottom, colsTop)
  }

  // 布局覆盖：沿父子链累计手动位移（拖拽上级节点时全部下级随动），再基于最终位置回算连线
  const eff = new Map<string, { dx: number; dy: number }>()
  let maxRight = 0
  let maxBottom = 0
  for (const b of boxes) {
    const pkey = nodeParent.get(b.nodeKey)
    const pe = pkey ? eff.get(pkey) : undefined
    const ov = nodeOv(b.nodeKey)
    let dx = (pe?.dx || 0) + (ov?.dx ?? 0)
    let dy = (pe?.dy || 0) + (ov?.dy ?? 0)
    dx = Math.max(4 - b.x, dx)
    dy = Math.max(4 - b.y, dy)
    eff.set(b.nodeKey, { dx, dy })
    if (dx || dy) {
      b.x = Math.round(b.x + dx)
      b.y = Math.round(b.y + dy)
    }
    maxRight = Math.max(maxRight, b.x + b.w)
    maxBottom = Math.max(maxBottom, b.y + b.h)
  }

  const trunk = (parent: CpcBox, kids: CpcBox[], dx: number): string => {
    if (!kids.length) return ''
    const tx = r1(parent.x + dx)
    const lastY = Math.max(...kids.map((k) => k.y + k.h / 2))
    let d = `M ${tx} ${r1(parent.y + parent.h)} V ${r1(lastY)}`
    for (const k of kids) d += ` M ${tx} ${r1(k.y + k.h / 2)} H ${r1(k.x)}`
    return d
  }
  const rootPath: string[] = []
  const treePath: string[] = []
  for (const l of rootLinks) {
    const busY = l.root.y + l.root.h + BUS_DROP
    rootPath.push(`M ${r1(l.root.x + l.root.w / 2)} ${r1(l.root.y + l.root.h)} V ${r1(busY)} H ${r1(l.head.x + l.head.w / 2)} V ${r1(l.head.y)}`)
  }
  for (const t of trunkLinks) treePath.push(trunk(t.parent, t.kids, t.dx))

  // 画布随拖拽/尺寸调整扩展，保证被移动或放大的节点仍完整可见
  const grownW = Math.max(width, Math.ceil(maxRight + PAD_X))
  if (grownW !== width) {
    width = grownW
    for (const d of decor) if (d.kind === 'rule') d.w = width - PAD_X * 2
  }
  contentBottom = Math.max(contentBottom, maxBottom)

  let height: number
  if (withHeader) {
    const sepY = Math.round(contentBottom + 16)
    decor.push({ kind: 'sep', x: PAD_X, y: sepY, w: width - PAD_X * 2, h: 1 })
    const rowY = sepY + 16
    const baseline = rowY + 8
    const dim = model.category === '未分类' ? '未分类' : `${model.category}分类`
    const note = [`数据来源：市场模型 · ${dim}（共 ${model.nodeCount} 个分类节点）`, options.note || '', options.exportTime ? `导出时间 ${options.exportTime}` : '']
      .filter(Boolean)
      .join(' · ')
    const items = model.legend.map((l) => ({ ...l, w: 12 + 5 + measureText(l.label, 11.5, 500) }))
    const legendW = items.reduce((s, it) => s + it.w, 0) + Math.max(0, items.length - 1) * 14
    let lx = width - PAD_X - legendW
    for (const it of items) {
      legend.push({ x: Math.round(lx), y: rowY, kind: it.kind, label: it.label, textX: Math.round(lx + 17), textY: baseline })
      lx += it.w + 14
    }
    texts.push({ x: PAD_X, y: baseline, text: note, size: 11.5, weight: 400, fill: '#8a94a4', anchor: 'start' })
    height = rowY + 14 + PAD_BOTTOM
  } else {
    height = contentBottom + PAD_BOTTOM
  }

  return {
    width: Math.ceil(width),
    height: Math.ceil(height),
    boxes,
    paths: { root: rootPath.join(' '), tree: treePath.join(' ') },
    texts,
    decor,
    legend,
  }
}

/* ---------------- SVG 导出 ---------------- */

function escXml(value: unknown): string {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

export function cpcDefs(): string {
  return [
    '<defs>',
    '<linearGradient id="cpcRoot" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#d9241f"/><stop offset="0.55" stop-color="#b40000"/><stop offset="1" stop-color="#940000"/></linearGradient>',
    '<linearGradient id="cpcGroup" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#cf1f1a"/><stop offset="0.6" stop-color="#b10000"/><stop offset="1" stop-color="#980000"/></linearGradient>',
    '<linearGradient id="cpcItem" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fdf4f4"/><stop offset="1" stop-color="#f9e7e7"/></linearGradient>',
    '<linearGradient id="cpcRule" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="#a80000"/><stop offset="0.52" stop-color="#c81c1c"/><stop offset="1" stop-color="#eab3b3"/></linearGradient>',
    '</defs>',
  ].join('')
}

function svgTextTag(t: CpcText): string {
  const weight = t.weight && t.weight !== 400 ? ` font-weight="${t.weight}"` : ''
  const anchor = t.anchor !== 'start' ? ` text-anchor="${t.anchor}"` : ''
  return `<text x="${r1(t.x)}" y="${r1(t.y)}" font-size="${t.size}"${weight} fill="${t.fill}"${anchor}>${escXml(t.text)}</text>`
}

export interface CpcSvgOptions {
  note?: string
  exportTime?: string
  overrides?: CpcLayoutOverrides
}

export function cpcSvg(model: CpcModel, options: CpcSvgOptions = {}): { svg: string; width: number; height: number } {
  if (model.mode === 'none') throw new Error('当前分类暂无层级结构，无法导出 CPC 树形图。')
  const layout = layoutCpc(model, { header: true, note: options.note, exportTime: options.exportTime, overrides: options.overrides })
  const out: string[] = []
  out.push(`<svg xmlns="http://www.w3.org/2000/svg" width="${layout.width}" height="${layout.height}" viewBox="0 0 ${layout.width} ${layout.height}" font-family="${escXml(CPC_FONT)}">`)
  out.push(`<title>${escXml(`${model.category} · ${model.title}`)}</title>`)
  out.push(cpcDefs())
  out.push(`<rect x="0" y="0" width="${layout.width}" height="${layout.height}" fill="#ffffff"/>`)
  for (const d of layout.decor) {
    if (d.kind === 'rule') out.push(`<rect x="${r1(d.x)}" y="${r1(d.y)}" width="${r1(d.w)}" height="${r1(d.h)}" rx="${r1(d.h / 2)}" fill="url(#cpcRule)"/>`)
    else out.push(`<rect x="${r1(d.x)}" y="${r1(d.y)}" width="${r1(d.w)}" height="${r1(d.h)}" fill="#ebedf2"/>`)
  }
  for (const t of layout.texts) out.push(svgTextTag(t))
  if (layout.paths.root) out.push(`<path d="${layout.paths.root}" fill="none" stroke="#c23c3c" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>`)
  if (layout.paths.tree) out.push(`<path d="${layout.paths.tree}" fill="none" stroke="#d2a1a1" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round"/>`)
  for (const box of layout.boxes) {
    const paint = boxPaint(box)
    const spec = BOX_SPEC[box.kind]
    const stroke = paint.stroke !== 'none' ? ` stroke="${paint.stroke}" stroke-width="${paint.strokeWidth}"` : ''
    out.push(`<g transform="translate(${box.x} ${box.y})"><title>${escXml(box.tooltip)}</title>`)
    out.push(`<rect x="0" y="0" width="${box.w}" height="${box.h}" rx="${paint.radius}" fill="${paint.fill}"${stroke}/>`)
    for (const line of boxLinePositions(box)) {
      out.push(svgTextTag({ x: r1(box.w / 2), y: line.y, text: line.text, size: spec.size, weight: spec.weight, fill: paint.text, anchor: 'middle' }))
    }
    out.push('</g>')
  }
  for (const item of layout.legend) {
    const paint = boxPaint({ kind: item.kind })
    const stroke = paint.stroke !== 'none' ? ` stroke="${paint.stroke}" stroke-width="1"` : ''
    out.push(`<g><rect x="${r1(item.x)}" y="${r1(item.y)}" width="12" height="12" rx="3" fill="${paint.fill}"${stroke}/><text x="${r1(item.textX)}" y="${r1(item.textY)}" font-size="11.5" font-weight="500" fill="#626e80">${escXml(item.label)}</text></g>`)
  }
  out.push('</svg>')
  return { svg: out.join(''), width: layout.width, height: layout.height }
}

export function svgToPng(svg: string, width: number, height: number, scale = 2): Promise<Blob> {
  return new Promise((resolve, reject) => {
    if (typeof document === 'undefined' || typeof Image === 'undefined') {
      reject(new Error('当前环境不支持图片导出。'))
      return
    }
    const ratio = Math.min(scale, 8192 / Math.max(width, height))
    const url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml;charset=utf-8' }))
    const image = new Image()
    const cleanup = () => URL.revokeObjectURL(url)
    image.onload = () => {
      try {
        const canvas = document.createElement('canvas')
        canvas.width = Math.max(1, Math.round(width * ratio))
        canvas.height = Math.max(1, Math.round(height * ratio))
        const ctx = canvas.getContext('2d')
        if (!ctx) throw new Error('当前浏览器不支持画布。')
        ctx.fillStyle = '#ffffff'
        ctx.fillRect(0, 0, canvas.width, canvas.height)
        ctx.drawImage(image, 0, 0, canvas.width, canvas.height)
        cleanup()
        canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('PNG 生成失败。'))), 'image/png')
      } catch (error) {
        cleanup()
        reject(error instanceof Error ? error : new Error('PNG 生成失败。'))
      }
    }
    image.onerror = () => {
      cleanup()
      reject(new Error('SVG 渲染失败，无法导出 PNG。'))
    }
    image.src = url
  })
}
