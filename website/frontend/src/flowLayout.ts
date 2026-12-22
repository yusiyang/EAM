import type { FlowAnnotation, FlowDoc, FlowEdge, FlowLane, FlowNode } from './processModel'

/* ------------------------------------------------------------------ */
/* 泳道图布局规则总览                                                   */
/*                                                                     */
/* computeFlowScene 是一条确定性流水线：输入 FlowDoc（+ 可选的展示层手动  */
/* 覆盖 FlowManual），输出可直接渲染的 FlowScene。仅依赖文字测量与几何，   */
/* 不含随机数/时间，同一输入必有同一输出。                                */
/*                                                                     */
/*   1) 泳道表头：表头文字换行/缩字号，表头列宽取最宽表头（4 的倍数）      */
/*   2) 节点测量：任务框自适应文字；网关全图统一菱形尺寸；事件圆 + 名称     */
/*   3) 拓扑校验：丢弃无效/自环边，输出连通性告警（不影响布局）            */
/*   4) 分层布局：拓扑序贪心按列摆放，同泳道同列不可冲突；终点统一右对齐   */
/*   5) 列与泳道几何：两阶段（先核心尺寸，再按起止节点名称的碰撞体积       */
/*      计算列宽与左右留白），相邻列碰撞体积净距恒为 COL_GAP；             */
/*      事件名称优先居中贴靠节点（上下左右四向评分），正下方直落的起点例外  */
/*   6) 端口与槽位：软性优先级（少弯折/少交叉/均匀分布/避免单侧混入异向），  */
/*      每侧锚点居中对称等距（16px 步进）自动均分；单端口对中心时微调对齐  */
/*   7) 正交路由：4px 网格 A*（拐弯/交叉/贴边/贴障碍代价）+ 外环通道 +     */
/*      端部微阶梯吸附 + 短折吸收                                       */
/*   8) 交叉检测 + 跨线弧（hop）+ 圆角路径生成                            */
/*   9) 备注面板（未归属的源注释）+ 图例                                   */
/*  10) 视图对象：泳道/节点/连线/胶囊                                    */
/*  11) 终态边界：全元素并集 bbox + 四周等距留白                          */
/*  12) 渲染期断言与指标（diagnostics）                                   */
/*                                                                     */
/* 手动编辑（ProcessFlowViewer）只写展示层覆盖 FlowManual，不改源数据：    */
/*  - 节点：任意圆心（自由编辑）/ 标签方位或相对圆心的偏移（事件名称拖拽）  */
/*  - 连线：端口方位 + 端口位置（自由编辑钉住；结构化仅钉方位，位置仍由     */
/*    锚点自动均分）/ 手工折线（拖动非端口段后接管整条路径，端点脱离端口时  */
/*    自动失效回退自动走线）                                             */
/* ------------------------------------------------------------------ */

/* ------------------------------------------------------------------ */
/* Design tokens                                                       */
/* ------------------------------------------------------------------ */

export const FLOW_FONT_STACK = "'Microsoft YaHei','PingFang SC','Noto Sans SC','Hiragino Sans GB','Segoe UI',sans-serif"

export const FLOW_TOKENS = {
  laneFill: ['#ffffff', '#f1f5fa'] as [string, string],
  laneLine: '#d3dae4',
  tableStroke: '#b9c4d2',
  tableStrokeWidth: 1.5,
  tableRadius: 8,
  headerFill: '#e8edf4',
  headerLine: '#c9d3df',
  headerText: '#2f3d52',
  taskFill: '#eef4fb',
  taskStroke: '#9cb8d8',
  taskStrokeWidth: 1.6,
  taskRadius: 8,
  taskText: '#22344c',
  gatewayFill: '#fbf4e7',
  gatewayStroke: '#c9a45f',
  gatewayStrokeWidth: 1.6,
  gatewayText: '#4a4132',
  eventFill: '#ffffff',
  startStroke: '#2e9d6c',
  // 起点/终点（含普通事件）圆圈描边粗细统一
  startStrokeWidth: 2.2,
  endStroke: '#c9493f',
  endStrokeWidth: 2.2,
  eventText: '#27374d',
  edge: '#5b6470',
  edgeWidth: 1.6,
  pillFill: '#f2f5f9',
  pillStroke: '#c3cddb',
  pillText: '#31405a',
  noteFill: '#f8fafc',
  noteStroke: '#dde4ed',
  noteText: '#4c5b70',
  noteTitle: '#324156',
  legendText: '#5c6879',
  accent: '#b03a3a',
  dimOpacity: 0.15,
} as const

export const FLOW_SIZES = {
  headerMax: 20,
  headerMin: 14,
  headerMaxTextW: 168,
  headerPadX: 14,
  headerPadY: 14,
  headerLineHeight: 1.38,
  nodeFont: 16,
  nodeMinFont: 14,
  nodeLineHeight: 1.4,
  nodeMaxTextW: 164,
  nodePadX: 16,
  nodePadY: 12,
  nodeMinW: 136,
  nodeMaxW: 196,
  nodeMinH: 52,
  nodeMaxLines: 3,
  eventFont: 16,
  eventLineHeight: 22,
  eventMaxTextW: 168,
  eventMaxLines: 2,
  eventRadius: 20,
  gatewayFont: 14,
  gatewayMinFont: 12,
  gatewayLineHeight: 19,
  gatewayMaxTextW: 112,
  gatewayMaxLines: 3,
  gatewayMinW: 96,
  gatewayMinH: 60,
  gatewayMaxW: 232,
  gatewayMaxH: 136,
  gatewayAspect: 1.7,
  gatewayTextRatio: 0.8,
  pillFont: 14,
  pillLineHeight: 19,
  pillPadX: 8,
  pillPadY: 4,
  pillMaxTextW: 140,
  noteFont: 12.5,
  noteLineHeight: 18,
  legendFont: 12.5,
} as const

/* 布局常量 */
const PAD = 28 // 画布四周留白
const PAD_LEFT = 32 // 泳道表头列左侧内容留白
const PAD_RIGHT = 52 // 表格右缘留白（容纳末端箭头/名称伸出）
const COL_GAP = 56 // 相邻列碰撞体积的横向净距，全图恒定
const LANE_MIN_H = 104
const PORT_CLEAR = 36 // inner pad 16 + port stub 20
const LABEL_LANE_GAP = 10 // 起止节点名称距泳道边界的最小距离

/* 路由常量 */
const CELL = 4 // A* 网格步长（列宽/槽位取 8 的倍数，端口与中心落在网格上）
const STUB = 20 // 端口引出/汇入短桩长度
const TURN_COST = 7 // 每次拐弯代价（格）
const CROSS_COST = 10 // 与他线交叉代价（格）
const NODE_HALO = 12 // 节点外扩禁行半径
const TEXT_HALO = 4 // 文字外扩禁行半径
const LANE_KEEPOUT = 10 // 横线距泳道边界的禁行带
const FRAME_KEEPOUT = 16 // 横线距表格右缘的禁行带
const OUTER_CHANNEL = 24 // 表格外侧外环通道宽度
const HOP_RADIUS = 5 // 跨线弧半径
const HOP_MARGIN = 13 // 跨线弧距线段端点的最小距离

export type LabelSide = 'top' | 'bottom' | 'left' | 'right'
export type Side = LabelSide
export type NodeKind = 'start' | 'end' | 'event' | 'gateway' | 'task'

export interface Pt { x: number; y: number }
export interface Box { x: number; y: number; w: number; h: number }

/* 展示层手动覆盖（键：节点 id / 连线 key） */
export interface FlowNodeManual {
  /** 结构化编辑时由“向左侧插入节点”造成的列覆盖（列号）；缺省沿用自动分层。 */
  col?: number
  /** 节点圆心（自由编辑摆放）；缺省沿用自动布局 */
  cx?: number
  cy?: number
  /** 事件名称吸附到标准方位（上下左右），与 labelDx/labelDy 互斥且优先级更低 */
  labelSide?: LabelSide
  /** 事件名称文字框中心相对圆心的偏移（自由摆放，引擎按实际文字框尺寸居中） */
  labelDx?: number
  labelDy?: number
}

export interface FlowEdgeManual {
  fromSide?: Side
  toSide?: Side
  /** 端口在边上的坐标（绝对 perp；自由编辑/手工路径钉住端口位置） */
  fromPerp?: number
  toPerp?: number
  /** 手工折线（表格坐标系，含首尾端口点）；端点脱离当前端口时视为失效 */
  points?: Pt[]
}

export interface FlowManual {
  nodes?: Record<string, FlowNodeManual>
  edges?: Record<string, FlowEdgeManual>
}

/* ------------------------------------------------------------------ */
/* Text measurement                                                    */
/* ------------------------------------------------------------------ */

export type FlowMeasureFn = (text: string, fontSize: number, weight: number) => number

let customMeasure: FlowMeasureFn | null = null
let canvasCtx: CanvasRenderingContext2D | null = null
let canvasTried = false
const measureCache = new Map<string, number>()

export function setFlowMeasure(fn: FlowMeasureFn | null): void {
  customMeasure = fn
  measureCache.clear()
}

function fallbackCharWidth(char: string, fontSize: number): number {
  const code = char.codePointAt(0) || 0
  if (code > 0x2e80) return fontSize
  if (/[A-Z0-9]/.test(char)) return fontSize * 0.62
  if (/[a-z]/.test(char)) return fontSize * 0.52
  if (/\s/.test(char)) return fontSize * 0.32
  return fontSize * 0.5
}

export function measureFlowText(text: string, fontSize: number, weight = 500): number {
  if (!text) return 0
  const key = `${weight}|${fontSize}|${text}`
  const cached = measureCache.get(key)
  if (cached !== undefined) return cached
  let width = 0
  if (customMeasure) {
    width = customMeasure(text, fontSize, weight)
  } else {
    if (!canvasTried) {
      canvasTried = true
      try {
        if (typeof document !== 'undefined') {
          const canvas = document.createElement('canvas')
          canvasCtx = canvas.getContext('2d')
        }
      } catch {
        canvasCtx = null
      }
    }
    if (canvasCtx) {
      canvasCtx.font = `${weight} ${fontSize}px ${FLOW_FONT_STACK}`
      width = canvasCtx.measureText(text).width
    } else {
      for (const ch of Array.from(text)) width += fallbackCharWidth(ch, fontSize)
    }
  }
  measureCache.set(key, width)
  return width
}

/* ------------------------------------------------------------------ */
/* Balanced text wrapping                                              */
/* ------------------------------------------------------------------ */

const NO_LINE_START = new Set(Array.from('）)】]》”」』，。、；：！？,.!?;:'))
const NO_LINE_END = new Set(Array.from('（(【[《“「『'))
const BREAK_AFTER_BONUS = new Set(Array.from('，。、；：,.;:）)】]》”」』'))
const BREAK_BEFORE_SOFT = new Set(Array.from('和并及与或而但且'))
const SINGLE_OK = new Set(Array.from('的和并及与或而但且在为了对向由按至等是否中后前内外时'))
const PAREN_OPEN = new Set(Array.from('（(【[《「『“'))
const PAREN_CLOSE = new Set(Array.from('）)】]》」』”'))

// 业务术语保护表：防止 DP 把“代客/询价/账务/委存户”等词拆到两行。
const PROTECTED_TERMS: string[] = [
  '一日一价', '国家金融监督管理总局', '党委会', '董事会', '总经理办公会', '风险管理部', '法律合规部', '财务会计部',
  '国际业务部', '成员单位', '尽职调查', '管理办法', '实施细则', '放款通知单', '外汇交易', '即期代客', '代客交易',
  '账务处理', '资金交割', '会计核算', '会计凭证', '资金清算', '系统自动处理', '财务部', '结算部', '客户经理',
  '部门经理', '分管领导', '公司领导', '委托贷款', '结售汇', '结汇', '售汇', '付汇', '收汇', '询价', '报价',
  '成交', '即期', '远期', '掉期', '期权', '账务', '会计', '凭证', '复核', '审核', '审批', '核算', '稽核',
  '交割', '资金', '利率', '汇率', '委存户', '委托人', '借款人', '通知单', '呈批件', '审批表', '申请书',
  '授信', '评级', '抵押', '质押', '担保', '保证金', '头寸', '敞口', '平盘', '报文', '回单', '预算', '额度',
  '差异化', '放款', '提款', '还款', '贷款', '存款', '开户', '销户', '对账', '对账', '转账', '入账', '出账',
  '审计', '归档', '备案', '合规', '风险', '法律', '系统', '自动', '处理', '申请', '交易', '管理', '客户',
  '部门', '公司', '业务', '价格', '确认', '登记', '检查', '监督', '评价', '报告', '意见', '签批', '签字',
  '盖章', '公章', '转讫章', '印鉴', '资料', '材料', '信息', '数据', '账户', '变更', '注销', '发放', '收回',
  '执行', '定价', '需求', '测试', '上线', '验收', '培训', '宣传', '宣贯', '起草', '修订', '印发', '制定',
  '审议', '表决', '足额', '首次', '调整', '落实', '整改', '受理', '审查', '办理', '提交', '接收', '出具',
  '采购', '招标', '合同', '协议', '计划', '方案', '制度', '流程', '项目', '产品', '服务', '质量', '安全',
]

export interface WrapTextOptions {
  maxWidth: number
  fontSize: number
  weight?: number
  maxLines?: number
  relaxOrphan?: boolean
  keepParens?: boolean
}

export interface WrapTextResult {
  lines: string[]
  widths: number[]
  overflow: boolean
  relaxed?: boolean
}

export function normalizeInline(raw: unknown): string {
  return String(raw ?? '')
    .replace(/\r/g, '')
    .replace(/[ \t\u00a0]+/g, ' ')
    .replace(/ +（/g, '（')
    .replace(/ +([，。；：、）】》])/g, '$1')
    .trim()
}

const SEGMENTER: Intl.Segmenter | null = typeof Intl !== 'undefined' && typeof Intl.Segmenter === 'function'
  ? new Intl.Segmenter('zh-CN', { granularity: 'word' })
  : null

interface ParagraphResult {
  lines: string[]
  widths: number[]
  overflow: boolean
}

function wrapParagraph(
  par: string,
  maxW: number,
  fs: number,
  weight: number,
  maxLines: number,
  relaxProtected: boolean,
  relaxOrphan: boolean,
  keepParens: boolean,
): ParagraphResult {
  const chars = Array.from(par)
  const N = chars.length
  const measure = (s: string) => measureFlowText(s, fs, weight)
  if (!N) return { lines: [], widths: [], overflow: false }
  if (maxLines < 1) return { lines: [par], widths: [measure(par)], overflow: true }

  const segStart = new Uint8Array(N + 1)
  const segSingle = new Uint8Array(N)
  segStart[0] = 1
  segStart[N] = 1
  if (SEGMENTER) {
    let idx = 0
    for (const seg of SEGMENTER.segment(par)) {
      const len = Array.from(seg.segment).length
      if (len === 1) segSingle[Math.min(N - 1, idx)] = 1
      idx += len
      if (idx <= N) segStart[idx] = 1
    }
  } else {
    for (let i = 0; i <= N; i++) segStart[i] = 1
  }

  const protectedInner = new Uint8Array(N + 1)
  if (!relaxProtected) {
    for (const term of PROTECTED_TERMS) {
      const tc = Array.from(term)
      const tl = tc.length
      if (tl < 2 || tl > N) continue
      for (let i = 0; i + tl <= N; i++) {
        let ok = true
        for (let k = 0; k < tl; k++) {
          if (chars[i + k] !== tc[k]) { ok = false; break }
        }
        if (ok) for (let b = i + 1; b < i + tl; b++) protectedInner[b] = 1
      }
    }
  }

  const bp = new Float64Array(N + 1)
  let parenDepth = 0
  for (let i = 1; i <= N; i++) {
    const prev = chars[i - 1]
    if (PAREN_OPEN.has(prev)) parenDepth++
    else if (PAREN_CLOSE.has(prev)) parenDepth = Math.max(0, parenDepth - 1)
    if (i >= N) break
    const next = chars[i]
    if (keepParens && parenDepth > 0) { bp[i] = Infinity; continue }
    if (next === ' ' || NO_LINE_START.has(next) || NO_LINE_END.has(prev)) { bp[i] = Infinity; continue }
    let p = segStart[i] ? 0 : 22
    if (protectedInner[i]) p += 400
    if (prev === ' ') p = Math.min(p, 1.5)
    if (BREAK_AFTER_BONUS.has(prev)) p -= 3.5
    if (next === '（' || next === '(' || next === '《' || next === '“' || next === '「') p -= 4.5
    if (BREAK_BEFORE_SOFT.has(next)) p -= 2.5
    if (prev === '/' || prev === '／') p -= 2
    if (segSingle[i - 1] && segSingle[i] && !SINGLE_OK.has(prev) && !SINGLE_OK.has(next)) p += 2
    bp[i] = p
  }

  const widthCache = new Map<number, number>()
  const widthOf = (i: number, j: number): number => {
    const key = i * 1024 + j
    let w = widthCache.get(key)
    if (w === undefined) {
      w = measure(par.slice(i, j).trim())
      widthCache.set(key, w)
    }
    return w
  }
  const INF = 1e15
  const K = Math.min(maxLines, N)
  const dp: Float64Array[] = []
  const prevIdx: Int32Array[] = []
  for (let k = 0; k <= K; k++) {
    dp.push(new Float64Array(N + 1).fill(INF))
    prevIdx.push(new Int32Array(N + 1).fill(-1))
  }
  const lineCost = (w: number) => {
    const slack = Math.max(0, maxW - w)
    return 100 * (slack / maxW) * (slack / maxW)
  }
  const charCount = (i: number, j: number) => {
    let c = 0
    for (let t = i; t < j; t++) if (chars[t] !== ' ') c++
    return c
  }
  const endCost = (k: number, i: number, j: number, w: number): number => {
    if (w > maxW + 0.9) return INF
    if (!relaxOrphan && k > 1 && charCount(i, j) <= 2) return INF
    return lineCost(w)
  }
  for (let j = 1; j <= N; j++) {
    if (j < N && !Number.isFinite(bp[j])) continue
    const w = widthOf(0, j)
    if (j < N) {
      if (w <= maxW + 0.9) dp[1][j] = lineCost(w)
    } else {
      dp[1][j] = endCost(1, 0, j, w)
    }
  }
  for (let k = 2; k <= K; k++) {
    for (let j = k; j <= N; j++) {
      if (j < N && !Number.isFinite(bp[j])) continue
      let best = INF
      let bestI = -1
      for (let i = k - 1; i < j; i++) {
        const base = dp[k - 1][i]
        if (base >= INF) continue
        if (!Number.isFinite(bp[i])) continue
        const w = widthOf(i, j)
        if (w > maxW + 0.9) continue
        const term = j === N ? endCost(k, i, j, w) : lineCost(w)
        if (term >= INF) continue
        const c = base + bp[i] * 1.5 + term
        if (c < best - 1e-9) { best = c; bestI = i }
      }
      dp[k][j] = best
      prevIdx[k][j] = bestI
    }
  }
  let bestK = -1
  let bestCost = INF
  for (let k = 1; k <= K; k++) {
    const c = dp[k][N]
    if (c < bestCost - 1e-9) { bestCost = c; bestK = k }
  }
  if (bestK < 0 || bestCost >= INF) return { lines: [par], widths: [measure(par)], overflow: true }
  const lines: string[] = []
  let j = N
  for (let k = bestK; k >= 1; k--) {
    const i = k === 1 ? 0 : prevIdx[k][j]
    lines.push(par.slice(i, j).trim())
    j = i
  }
  lines.reverse()
  return { lines, widths: lines.map((l) => measure(l)), overflow: false }
}

function greedyWrap(par: string, maxW: number, fs: number, weight: number): ParagraphResult {
  const chars = Array.from(par)
  const lines: string[] = []
  let line = ''
  for (const ch of chars) {
    const next = line + ch
    if (line && measureFlowText(next, fs, weight) > maxW) {
      lines.push(line.trim())
      line = ch === ' ' ? '' : ch
    } else {
      line = next
    }
  }
  if (line.trim()) lines.push(line.trim())
  return { lines, widths: lines.map((l) => measureFlowText(l, fs, weight)), overflow: false }
}

export function wrapFlowText(raw: unknown, options: WrapTextOptions): WrapTextResult {
  const text = String(raw ?? '').replace(/\r/g, '')
  const maxLines = Math.max(1, options.maxLines ?? 4)
  const weight = options.weight ?? 500
  const maxW = Math.max(12, options.maxWidth)
  const parts = text.split('\n').map((s) => normalizeInline(s)).filter((s) => s.length > 0)
  if (!parts.length) return { lines: [], widths: [], overflow: false }
  const run = (relaxProtected: boolean, relaxOrphan: boolean, keepParens: boolean): WrapTextResult => {
    const lines: string[] = []
    const widths: number[] = []
    let remaining = maxLines
    let overflow = false
    for (const par of parts) {
      const res = wrapParagraph(par, maxW, options.fontSize, weight, remaining, relaxProtected, relaxOrphan, keepParens)
      lines.push(...res.lines)
      widths.push(...res.widths)
      remaining -= res.lines.length
      if (res.overflow) { overflow = true; break }
    }
    return { lines, widths, overflow }
  }
  const keepP = Boolean(options.keepParens)
  if (keepP) {
    const strict = run(false, Boolean(options.relaxOrphan), true)
    if (!strict.overflow) return strict
  }
  const first = run(false, Boolean(options.relaxOrphan), false)
  if (!first.overflow) return keepP ? { ...first, relaxed: true } : first
  const second = run(true, true, false)
  if (!second.overflow) return { ...second, relaxed: true }
  const lines: string[] = []
  const widths: number[] = []
  for (const par of parts) {
    const res = greedyWrap(par, maxW, options.fontSize, weight)
    lines.push(...res.lines)
    widths.push(...res.widths)
  }
  return { lines, widths, overflow: lines.length > maxLines, relaxed: true }
}

/* ------------------------------------------------------------------ */
/* Scene model                                                         */
/* ------------------------------------------------------------------ */

export interface FlowLaneView {
  id: string
  name: string
  order: number
  x: number
  y: number
  w: number
  h: number
  fill: string
  lines: string[]
  lineWidths: number[]
  fontSize: number
  lineHeight: number
  textX: number
  firstLineY: number
  headerW: number
  rawLane: FlowLane
}

export interface FlowNodeView {
  id: string
  rawId?: string
  type: string
  kind: NodeKind
  kindShape: 'gateway' | 'ellipse' | 'rect'
  name: string
  displayName: string
  x: number
  y: number
  w: number
  h: number
  cx: number
  cy: number
  radius: number
  rounded: boolean
  shapePoints: string
  col: number
  laneIndex: number
  laneId: string
  lines: string[]
  lineWidths: number[]
  fontSize: number
  fontWeight: number
  lineHeight: number
  textX: number
  textFirstY: number
  labelSide: LabelSide | 'inside' | 'none'
  labelBox: Box | null
  fill: string
  stroke: string
  strokeWidth: number
  textFill: string
  dotRadius: number
  resolvedLane: FlowLane | null
  rawNode: FlowNode
}

export interface BranchLabelView {
  edgeId: string
  text: string
  source: 'edge' | 'annotation'
  x: number
  y: number
  w: number
  h: number
  cx: number
  cy: number
  lines: string[]
  fontSize: number
  lineHeight: number
  firstLineY: number
}

export interface FlowEdgeView {
  id: string
  from: string
  to: string
  points: Pt[]
  d: string
  fromSide: Side
  toSide: Side
  arrowStart: boolean
  arrowEnd: boolean
  bends: number
  label: BranchLabelView | null
  fromPort: Pt
  toPort: Pt
}

export interface FlowNoteView {
  id: string
  text: string
  x: number
  y: number
  w: number
  h: number
  lines: string[]
  fontSize: number
  lineHeight: number
  firstLineY: number
  textX: number
}

export interface FlowLegendItem {
  key: 'start' | 'end' | 'task' | 'gateway' | 'edge'
  label: string
  x: number
  textX: number
  textW: number
}

export interface FlowLegendView {
  x: number
  y: number
  h: number
  items: FlowLegendItem[]
  width: number
}

export interface FlowDiagnostics {
  title: string
  nodeCount: number
  edgeCount: number
  laneCount: number
  routedEdgeCount: number
  failedEdges: string[]
  topologyWarnings: string[]
  layoutWarnings: string[]
  routeWarnings: string[]
  metrics: {
    viewWidth: number
    viewHeight: number
    aspect: number
    tableWidth: number
    tableHeight: number
    laneHeights: number[]
    laneRatio: number
    totalBends: number
    maxBends: number
    bendsByEdge: Record<string, number>
    straightEdges: number
    crossings: number
    hoppedCrossings: number
    collinearOverlapPairs: string[]
    shortSegments: string[]
    minSegmentLength: number
    edgeTextHits: string[]
    textOverlaps: string[]
    nodeOverlaps: string[]
    minEdgeLaneDistance: number
    laneLineViolations: string[]
    outsideFrame: string[]
    orphanLines: string[]
    headerOverflow: string[]
    padding: { left: number; top: number; right: number; bottom: number }
    monotonic: boolean
  }
  pass: boolean
}

export interface FlowColumnView {
  index: number
  x: number
  w: number
  cx: number
}

export interface FlowSceneMeta {
  title?: string
  /** 展示层手动编辑覆盖（本地存储）；不传则完全按规则自动布局 */
  manual?: FlowManual | null
}

export interface FlowScene {
  title: string
  table: Box & { headerW: number }
  laneLines: number[]
  lanes: FlowLaneView[]
  columns: FlowColumnView[]
  nodes: FlowNodeView[]
  edges: FlowEdgeView[]
  pills: BranchLabelView[]
  notes: FlowNoteView[]
  notesBox: Box | null
  notesTitle: { x: number; y: number; text: string } | null
  legend: FlowLegendView
  bounds: Box
  padding: number
  width: number
  height: number
  offsetX: number
  offsetY: number
  sceneOffset: string
  rawAnnotationCount: number
  diagnostics: FlowDiagnostics
}

/* ------------------------------------------------------------------ */
/* Small geometry helpers                                              */
/* ------------------------------------------------------------------ */

function clamp(v: number, lo: number, hi: number): number {
  return Math.max(lo, Math.min(hi, v))
}

function ceilTo(v: number, step: number): number {
  return Math.ceil(v / step - 1e-9) * step
}

function isHorizontalSide(side: Side): boolean {
  return side === 'left' || side === 'right'
}

/** 泳道高度数组 → 累计 y 起点 / 中心 / 总高 */
function cumulative(heights: number[]) {
  const ys: number[] = []
  const cys: number[] = []
  let y = 0
  for (const h of heights) {
    ys.push(y)
    cys.push(y + h / 2)
    y += h
  }
  return { ys, cys, total: y }
}

/** 正交折线清理：去重、去共线中间点、坐标取两位小数 */
export function simplifyOrtho(raw: Pt[]): Pt[] {
  const clean: Pt[] = []
  for (const p of raw) {
    const last = clean[clean.length - 1]
    if (last && Math.abs(last.x - p.x) < 0.01 && Math.abs(last.y - p.y) < 0.01) continue
    clean.push({ x: round2(p.x), y: round2(p.y) })
  }
  if (clean.length <= 2) return clean
  const out: Pt[] = [clean[0]]
  for (let i = 1; i < clean.length - 1; i++) {
    const a = out[out.length - 1]
    const b = clean[i]
    const c = clean[i + 1]
    const colX = Math.abs(a.x - b.x) < 0.01 && Math.abs(b.x - c.x) < 0.01
    const colY = Math.abs(a.y - b.y) < 0.01 && Math.abs(b.y - c.y) < 0.01
    if (colX || colY) continue
    out.push(b)
  }
  out.push(clean[clean.length - 1])
  return out
}

function round2(v: number): number {
  return Math.round(v * 100) / 100
}

/** 正交折线 → SVG 路径（圆角拐点 + 跨线弧） */
export function buildEdgePathD(pts: Pt[], hopsBySeg: { x: number; y: number }[][]): string {
  const n = pts.length
  if (n < 2) return ''
  const R = 6
  const segLen: number[] = []
  for (let i = 0; i < n - 1; i++) segLen.push(Math.abs(pts[i + 1].x - pts[i].x) + Math.abs(pts[i + 1].y - pts[i].y))
  const cornerR: number[] = new Array(n).fill(0)
  for (let i = 1; i < n - 1; i++) cornerR[i] = Math.max(0, Math.min(R, segLen[i - 1] / 2 - 0.5, segLen[i] / 2 - 0.5))
  const f = (v: number) => round2(v)
  const out: string[] = [`M ${f(pts[0].x)} ${f(pts[0].y)}`]
  for (let k = 0; k < n - 1; k++) {
    const a = pts[k]
    const b = pts[k + 1]
    const len = segLen[k]
    if (len < 0.01) continue
    const dx = (b.x - a.x) / len
    const dy = (b.y - a.y) / len
    const s: Pt = { x: a.x + dx * cornerR[k], y: a.y + dy * cornerR[k] }
    const e: Pt = { x: b.x - dx * cornerR[k + 1], y: b.y - dy * cornerR[k + 1] }
    let cur = s
    const hops = (hopsBySeg[k] || []).slice().sort((h1, h2) => (h1.x - h2.x) * dx + (h1.y - h2.y) * dy)
    for (const h of hops) {
      const hr = HOP_RADIUS
      const hb: Pt = { x: h.x - dx * hr, y: h.y - dy * hr }
      const ha: Pt = { x: h.x + dx * hr, y: h.y + dy * hr }
      if ((hb.x - cur.x) * dx + (hb.y - cur.y) * dy < 0.5) continue
      if ((e.x - ha.x) * dx + (e.y - ha.y) * dy < 0.5) continue
      out.push(`L ${f(hb.x)} ${f(hb.y)}`)
      const sweep = dx !== 0 ? (dx > 0 ? 1 : 0) : dy > 0 ? 1 : 0
      out.push(`A ${hr} ${hr} 0 0 ${sweep} ${f(ha.x)} ${f(ha.y)}`)
      cur = ha
    }
    out.push(`L ${f(e.x)} ${f(e.y)}`)
    if (k < n - 2) {
      const next = pts[k + 2]
      const nLen = segLen[k + 1]
      const ndx = (next.x - b.x) / nLen
      const ndy = (next.y - b.y) / nLen
      const ex: Pt = { x: b.x + ndx * cornerR[k + 1], y: b.y + ndy * cornerR[k + 1] }
      out.push(`Q ${f(b.x)} ${f(b.y)} ${f(ex.x)} ${f(ex.y)}`)
    }
  }
  return out.join(' ')
}

function boxesOverlap(a: Box, b: Box, gap = 0): boolean {
  return a.x < b.x + b.w + gap && a.x + a.w + gap > b.x && a.y < b.y + b.h + gap && a.y + a.h + gap > b.y
}

function inflateBox(b: Box, d: number): Box {
  return { x: b.x - d, y: b.y - d, w: b.w + d * 2, h: b.h + d * 2 }
}

function segRectHit(a: Pt, b: Pt, r: Box, inflate = 0): boolean {
  const x1 = r.x - inflate
  const y1 = r.y - inflate
  const x2 = r.x + r.w + inflate
  const y2 = r.y + r.h + inflate
  if (Math.abs(a.y - b.y) < 0.01) {
    const y = a.y
    const lo = Math.min(a.x, b.x)
    const hi = Math.max(a.x, b.x)
    return y >= y1 && y <= y2 && hi >= x1 && lo <= x2
  }
  if (Math.abs(a.x - b.x) < 0.01) {
    const x = a.x
    const lo = Math.min(a.y, b.y)
    const hi = Math.max(a.y, b.y)
    return x >= x1 && x <= x2 && hi >= y1 && lo <= y2
  }
  return false
}

function collinearOverlapLen(a1: Pt, a2: Pt, b1: Pt, b2: Pt): number {
  if (Math.abs(a1.y - a2.y) < 0.01 && Math.abs(b1.y - b2.y) < 0.01 && Math.abs(a1.y - b1.y) < 0.9) {
    return Math.max(0, Math.min(Math.max(a1.x, a2.x), Math.max(b1.x, b2.x)) - Math.max(Math.min(a1.x, a2.x), Math.min(b1.x, b2.x)))
  }
  if (Math.abs(a1.x - a2.x) < 0.01 && Math.abs(b1.x - b2.x) < 0.01 && Math.abs(a1.x - b1.x) < 0.9) {
    return Math.max(0, Math.min(Math.max(a1.y, a2.y), Math.max(b1.y, b2.y)) - Math.max(Math.min(a1.y, a2.y), Math.min(b1.y, b2.y)))
  }
  return 0
}

function segCrossPoint(a1: Pt, a2: Pt, b1: Pt, b2: Pt): Pt | null {
  const aH = Math.abs(a1.y - a2.y) < 0.01
  const bH = Math.abs(b1.y - b2.y) < 0.01
  if (aH === bH) return null
  const h1 = aH ? a1 : b1
  const h2 = aH ? a2 : b2
  const v1 = aH ? b1 : a1
  const v2 = aH ? b2 : a2
  const hy = h1.y
  const vx = v1.x
  const hx1 = Math.min(h1.x, h2.x)
  const hx2 = Math.max(h1.x, h2.x)
  const vy1 = Math.min(v1.y, v2.y)
  const vy2 = Math.max(v1.y, v2.y)
  if (vx > hx1 + 0.6 && vx < hx2 - 0.6 && hy > vy1 + 0.6 && hy < vy2 - 0.6) return { x: vx, y: hy }
  return null
}

function pointToAxisSegDist(px: number, py: number, a: Pt, b: Pt): number {
  const dx = Math.abs(a.x - b.x) < 0.01 ? 0 : 1
  if (dx) {
    const cx = clamp(px, Math.min(a.x, b.x), Math.max(a.x, b.x))
    return Math.hypot(px - cx, py - a.y)
  }
  const cy = clamp(py, Math.min(a.y, b.y), Math.max(a.y, b.y))
  return Math.hypot(px - a.x, py - cy)
}

function sideFromRaw(side: unknown): Side | null {
  if (side == null) return null
  const raw = String(side).trim().toLowerCase()
  if (raw === '0' || raw === 'top' || raw === 't' || raw === 'up') return 'top'
  if (raw === '1' || raw === 'left' || raw === 'l') return 'left'
  if (raw === '2' || raw === 'bottom' || raw === 'b' || raw === 'down') return 'bottom'
  if (raw === '3' || raw === 'right' || raw === 'r') return 'right'
  return null
}

/* ------------------------------------------------------------------ */
/* Node preparation helpers                                            */
/* ------------------------------------------------------------------ */

interface NodePrep {
  raw: FlowNode
  index: number
  id: string
  type: string
  kind: NodeKind
  name: string
  displayName: string
  laneIndex: number
  laneId: string
  col: number
  used: boolean
  lines: string[]
  lineWidths: number[]
  fontSize: number
  fontWeight: number
  lineHeight: number
  taskW: number
  labelSide: LabelSide | 'inside' | 'none'
  labelBlocked: Side | null
  labelLines: string[]
  labelLineWidths: number[]
  labelFontSize: number
  labelLineHeight: number
  labelBox: Box | null
  x: number
  y: number
  w: number
  h: number
  cx: number
  cy: number
  radius: number
  rounded: boolean
}

function nodeKindOf(raw: FlowNode): NodeKind {
  const t = String(raw?.type || 'task').toLowerCase()
  if (t === 'start') return 'start'
  if (t === 'end') return 'end'
  if (t === 'event') return 'event'
  if (t === 'gateway' || t === 'decision') return 'gateway'
  return 'task'
}

const GENERIC_END = /^(事件终点|终点事件|终点|结束|结束事件|流程结束|流程终点|end|end\s*event)[:：\s]*$/i

function deriveEndName(title: string): string {
  let t = normalizeInline(title).replace(/[（(][^（）()]*[）)]/g, '').trim()
  t = t
    .replace(/^(?:办理|开展|进行|执行|完成|组织|实施|发放|制定|起草|修订|印发|编制|审批|审核|受理|处理|签订|签署|申请|提交|录入|维护|管理|召开|举行)/, '')
    .replace(/^[／/、·\s]+/, '')
    .trim()
  if (!t) return '流程完成'
  return `${t}完成`
}

function slimEventName(name: string): string {
  const full = normalizeInline(name)
  const base = full.replace(/\s*[（(][^（）()]*[）)]\s*/g, '').trim()
  const baseLen = Array.from(base).length
  const fullLen = Array.from(full).length
  if (baseLen >= 6 && baseLen < fullLen) return base
  return full
}

function sizeEventLabel(name: string, weight: number) {
  let res = wrapFlowText(name, { maxWidth: FLOW_SIZES.eventMaxTextW, fontSize: FLOW_SIZES.eventFont, weight, maxLines: FLOW_SIZES.eventMaxLines })
  if (res.overflow) {
    res = wrapFlowText(name, { maxWidth: FLOW_SIZES.eventMaxTextW, fontSize: FLOW_SIZES.eventFont, weight, maxLines: 3 })
  }
  return { lines: res.lines, widths: res.widths, fontSize: FLOW_SIZES.eventFont, lineHeight: FLOW_SIZES.eventLineHeight }
}

function sizeGatewayText(name: string) {
  for (const fs of [FLOW_SIZES.gatewayFont, 13, FLOW_SIZES.gatewayMinFont]) {
    const lh = Math.round(fs * 1.36)
    const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.gatewayMaxTextW, fontSize: fs, weight: 600, maxLines: FLOW_SIZES.gatewayMaxLines })
    if (!res.overflow) return { lines: res.lines, widths: res.widths, fontSize: fs, lineHeight: lh }
  }
  const fs = FLOW_SIZES.gatewayMinFont
  const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.gatewayMaxTextW, fontSize: fs, weight: 600, maxLines: 4, relaxOrphan: true })
  return { lines: res.lines, widths: res.widths, fontSize: fs, lineHeight: Math.round(fs * 1.36) }
}

// 菱形内接矩形约束：wT/W + hT/H ≤ s，按固定宽高比 r 求解最小菱形
function gatewayDiamondSize(wT: number, hT: number) {
  const r = FLOW_SIZES.gatewayAspect
  const s = FLOW_SIZES.gatewayTextRatio
  let H = Math.max(FLOW_SIZES.gatewayMinH, (wT / r + hT) / s)
  let W = Math.max(FLOW_SIZES.gatewayMinW, r * H)
  W = Math.min(FLOW_SIZES.gatewayMaxW, Math.ceil(W / 4) * 4)
  H = Math.min(FLOW_SIZES.gatewayMaxH, Math.ceil(H / 4) * 4)
  while (wT / W + hT / H > s && (W < FLOW_SIZES.gatewayMaxW || H < FLOW_SIZES.gatewayMaxH)) {
    if (W < FLOW_SIZES.gatewayMaxW) W = Math.min(FLOW_SIZES.gatewayMaxW, W + 4)
    if (H < FLOW_SIZES.gatewayMaxH) H = Math.min(FLOW_SIZES.gatewayMaxH, H + 4)
  }
  return { w: W, h: H }
}

function sizeTask(name: string) {
  for (const fs of [FLOW_SIZES.nodeFont, 15, FLOW_SIZES.nodeMinFont]) {
    const lh = Math.round(fs * FLOW_SIZES.nodeLineHeight)
    const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.nodeMaxTextW, fontSize: fs, weight: 600, maxLines: FLOW_SIZES.nodeMaxLines })
    if (!res.overflow) {
      const maxLineW = res.widths.length ? Math.max(...res.widths) : 0
      const w = clamp(Math.ceil(maxLineW + FLOW_SIZES.nodePadX * 2), FLOW_SIZES.nodeMinW, FLOW_SIZES.nodeMaxW)
      const h = ceil8(Math.max(FLOW_SIZES.nodeMinH, res.lines.length * lh + FLOW_SIZES.nodePadY * 2))
      return { lines: res.lines, widths: res.widths, fontSize: fs, lineHeight: lh, taskW: w, h }
    }
  }
  const fs = FLOW_SIZES.nodeMinFont
  const lh = Math.round(fs * FLOW_SIZES.nodeLineHeight)
  const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.nodeMaxTextW, fontSize: fs, weight: 600, maxLines: 4, relaxOrphan: true })
  const maxLineW = res.widths.length ? Math.max(...res.widths) : 0
  const w = clamp(Math.ceil(maxLineW + FLOW_SIZES.nodePadX * 2), FLOW_SIZES.nodeMinW, FLOW_SIZES.nodeMaxW)
  const h = ceil8(Math.max(FLOW_SIZES.nodeMinH, res.lines.length * lh + FLOW_SIZES.nodePadY * 2))
  return { lines: res.lines, widths: res.widths, fontSize: fs, lineHeight: lh, taskW: w, h }
}

const ceil8 = (v: number): number => Math.ceil(v / 8) * 8

function sizeHeader(name: string) {
  if (!name) return { lines: [] as string[], widths: [] as number[], fontSize: FLOW_SIZES.headerMax, lineHeight: 28 }
  for (let fs = FLOW_SIZES.headerMax; fs >= FLOW_SIZES.headerMin; fs--) {
    const lh = Math.round(fs * FLOW_SIZES.headerLineHeight)
    const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.headerMaxTextW, fontSize: fs, weight: 700, maxLines: 2, keepParens: true })
    if (!res.overflow && !res.relaxed && res.lines.length <= 2) return { lines: res.lines, widths: res.widths, fontSize: fs, lineHeight: lh }
  }
  for (let fs = 18; fs >= FLOW_SIZES.headerMin; fs--) {
    const lh = Math.round(fs * FLOW_SIZES.headerLineHeight)
    const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.headerMaxTextW, fontSize: fs, weight: 700, maxLines: 3, keepParens: true })
    if (!res.overflow && !res.relaxed) return { lines: res.lines, widths: res.widths, fontSize: fs, lineHeight: lh }
  }
  const res = wrapFlowText(name, { maxWidth: FLOW_SIZES.headerMaxTextW, fontSize: FLOW_SIZES.headerMin, weight: 700, maxLines: 4 })
  return { lines: res.lines, widths: res.widths, fontSize: FLOW_SIZES.headerMin, lineHeight: 19 }
}

const SIDE_ORDER: Side[] = ['right', 'left', 'bottom', 'top']
const SIDE_NORMAL: Record<Side, Pt> = {
  top: { x: 0, y: -1 },
  bottom: { x: 0, y: 1 },
  left: { x: -1, y: 0 },
  right: { x: 1, y: 0 },
}

// 期望方向向量 (ax, ay) 指向对端中心；返回该侧作为出/入口的代价。
function edgeSideScore(side: Side, ax: number, ay: number): number {
  const EPS = 2
  const zeroX = Math.abs(ax) <= EPS
  const zeroY = Math.abs(ay) <= EPS
  if (zeroX && zeroY) return side === 'right' ? 0 : side === 'left' ? 12 : 22
  const sx = Math.sign(ax)
  const sy = Math.sign(ay)
  if (Math.abs(ax) >= Math.abs(ay)) {
    if (side === 'right') return zeroX ? 20 : sx > 0 ? 0 : 110
    if (side === 'left') return zeroX ? 24 : sx < 0 ? 0 : 110
    if (side === 'bottom') return sy > 0 ? 14 : sy < 0 ? 110 : 22
    return sy < 0 ? 14 : sy > 0 ? 110 : 22
  }
  if (side === 'bottom') return zeroY ? 20 : sy > 0 ? 0 : 110
  if (side === 'top') return zeroY ? 24 : sy < 0 ? 0 : 110
  if (side === 'right') return sx > 0 ? 14 : sx < 0 ? 110 : 22
  return sx < 0 ? 14 : sx > 0 ? 110 : 22
}

// 事件节点名称一律居中于节点下方（或上方），首末列向外伸出量由左右留白自动补足
function eventLabelBox(side: LabelSide, cx: number, cy: number, lw: number, lh: number): Box {
  const r = FLOW_SIZES.eventRadius
  if (side === 'bottom' || side === 'top') {
    const x = cx - lw / 2
    const y = side === 'bottom' ? cy + r + 6 : cy - r - 6 - lh
    return { x, y, w: lw, h: lh }
  }
  if (side === 'right') return { x: cx + r + 8, y: cy - lh / 2, w: lw, h: lh }
  return { x: cx - r - 8 - lw, y: cy - lh / 2, w: lw, h: lh }
}

export function emptyFlowScene(title = '流程图'): FlowScene {
  return {
    title,
    table: { x: 0, y: 0, w: 0, h: 0, headerW: 0 },
    laneLines: [],
    lanes: [],
    columns: [],
    nodes: [],
    edges: [],
    pills: [],
    notes: [],
    notesBox: null,
    notesTitle: null,
    legend: { x: 0, y: 0, h: 0, items: [], width: 0 },
    bounds: { x: 0, y: 0, w: 0, h: 0 },
    padding: PAD,
    width: 1,
    height: 1,
    offsetX: 0,
    offsetY: 0,
    sceneOffset: '',
    rawAnnotationCount: 0,
    diagnostics: {
      title,
      nodeCount: 0,
      edgeCount: 0,
      laneCount: 0,
      routedEdgeCount: 0,
      failedEdges: [],
      topologyWarnings: [],
      layoutWarnings: [],
      routeWarnings: [],
      metrics: {
        viewWidth: 1,
        viewHeight: 1,
        aspect: 1,
        tableWidth: 0,
        tableHeight: 0,
        laneHeights: [],
        laneRatio: 0,
        totalBends: 0,
        maxBends: 0,
        bendsByEdge: {},
        straightEdges: 0,
        crossings: 0,
        hoppedCrossings: 0,
        collinearOverlapPairs: [],
        shortSegments: [],
        minSegmentLength: 0,
        edgeTextHits: [],
        textOverlaps: [],
        nodeOverlaps: [],
        minEdgeLaneDistance: 0,
        laneLineViolations: [],
        outsideFrame: [],
        orphanLines: [],
        headerOverflow: [],
        padding: { left: 0, top: 0, right: 0, bottom: 0 },
        monotonic: true,
      },
      pass: true,
    },
  }
}

export interface FlowSlotProbe {
  side: Side
  /** 新增锚点在“现有锚点 + 1”自动均分后的位置 */
  perp: number
  point: Pt
  /** 该侧含新增锚点在内的预测槽位（edgeId 为 null 表示新增） */
  slots: { edgeId: string | null; perp: number; point: Pt }[]
}

/** 节点某一边上坐标 perp 对应的边界点（任务=矩形边，网关=菱形斜边，事件=边中点） */
export function flowPortPoint(
  node: Pick<FlowNodeView, 'kind' | 'x' | 'y' | 'w' | 'h' | 'cx' | 'cy'>,
  side: Side,
  perp: number,
): Pt {
  const hx = node.w / 2
  const hy = node.h / 2
  if (node.kind === 'task') {
    if (side === 'left') return { x: node.x, y: perp }
    if (side === 'right') return { x: node.x + node.w, y: perp }
    if (side === 'top') return { x: perp, y: node.y }
    return { x: perp, y: node.y + node.h }
  }
  if (node.kind === 'gateway') {
    const d = clamp((perp - node.cy) / hy, -1, 1)
    const q = clamp((perp - node.cx) / hx, -1, 1)
    if (side === 'left') return { x: node.cx - hx * (1 - Math.abs(d)), y: perp }
    if (side === 'right') return { x: node.cx + hx * (1 - Math.abs(d)), y: perp }
    if (side === 'top') return { x: perp, y: node.cy - hy * (1 - Math.abs(q)) }
    return { x: perp, y: node.cy + hy * (1 - Math.abs(q)) }
  }
  if (side === 'left') return { x: node.cx - hx, y: node.cy }
  if (side === 'right') return { x: node.cx + hx, y: node.cy }
  if (side === 'top') return { x: node.cx, y: node.cy - hy }
  return { x: node.cx, y: node.cy + hy }
}

/**
 * 模拟“该侧现有锚点 + 1 个新锚点”自动均分后的槽位：
 * 新锚点按与现有锚点相同的排序/步进/居中规则分槽，返回新锚点位置及全部预测槽位。
 * counterpart 为鼠标指向的对端节点中心（决定新锚点在扇面中的排序）。
 */
export function probeFlowEdgeAnchor(
  scene: FlowScene,
  nodeId: string,
  side: Side,
  counterpart: { x: number; y: number },
): FlowSlotProbe | null {
  const node = scene.nodes.find((n) => n.id === nodeId)
  if (!node) return null
  const horizontalSide = isHorizontalSide(side)
  const center = horizontalSide ? node.cy : node.cx
  const anchors: { edgeId: string | null; index: number; a: number; b: number }[] = []
  scene.edges.forEach((e, i) => {
    let otherId = ''
    if (e.from === nodeId && e.fromSide === side) otherId = e.to
    else if (e.to === nodeId && e.toSide === side) otherId = e.from
    else return
    const o = scene.nodes.find((n) => n.id === otherId)
    if (!o) return
    anchors.push({ edgeId: e.id, index: i, a: horizontalSide ? o.cy : o.cx, b: horizontalSide ? o.cx : o.cy })
  })
  anchors.push({
    edgeId: null,
    index: Number.MAX_SAFE_INTEGER,
    a: horizontalSide ? counterpart.y : counterpart.x,
    b: horizontalSide ? counterpart.x : counterpart.y,
  })
  const n = anchors.length
  if (node.kind !== 'task' && node.kind !== 'gateway') {
    const point = flowPortPoint(node, side, center)
    return {
      side,
      perp: center,
      point,
      slots: anchors.map((an) => ({ edgeId: an.edgeId, perp: center, point })),
    }
  }
  const span = horizontalSide ? node.h : node.w
  const lim = Math.max(0, span / 2 - 12)
  let step = 16
  if (n > 1 && (n - 1) * step > lim * 2) step = Math.max(8, Math.floor((lim * 2) / ((n - 1) * 8)) * 8)
  const centerB = horizontalSide ? node.cx : node.cy
  const centerA = horizontalSide ? node.cy : node.cx
  const spanA = horizontalSide ? node.h : node.w
  const allNeg = anchors.every((it) => it.a < centerA - spanA / 2)
  const allPos = anchors.every((it) => it.a > centerA + spanA / 2)
  const ordered = anchors.slice().sort((x, y) => {
    if (Math.abs(x.a - y.a) >= 1) return x.a - y.a
    if (allNeg || allPos) {
      const dx = Math.abs(x.b - centerB)
      const dy = Math.abs(y.b - centerB)
      if (Math.abs(dx - dy) >= 1) return allNeg ? dx - dy : dy - dx
    }
    return x.b - y.b || x.index - y.index
  })
  const slotOf = (i: number) => Math.round((center + (i - (n - 1) / 2) * step) * 10) / 10
  const slots = ordered.map((an, i) => {
    const perp = n === 1 ? center : slotOf(i)
    return { edgeId: an.edgeId, perp, point: flowPortPoint(node, side, perp) }
  })
  const mi = ordered.findIndex((an) => an.edgeId === null)
  const mine = slots[mi >= 0 ? mi : 0]
  return { side, perp: mine.perp, point: mine.point, slots }
}

interface ValidEdge {
  raw: FlowEdge
  key: string
  index: number
  from: NodePrep
  to: NodePrep
}

const maxOf = (arr: number[]): number => (arr.length ? Math.max(...arr) : 0)

function isGenericEnd(name: string): boolean {
  return GENERIC_END.test(normalizeInline(name))
}

function seedReadable(name: string): string {
  return normalizeInline(name) || '未命名节点'
}

export function computeFlowScene(flow: FlowDoc, meta: FlowSceneMeta = {}): FlowScene {
  const safeFlow = flow && typeof flow === 'object' ? flow : { title: '', width: 0, height: 0 }
  const title = normalizeInline(meta.title || safeFlow.title || '') || '流程图'
  const rawNodes = Array.isArray(safeFlow.nodes) ? safeFlow.nodes.filter((n) => n && typeof n === 'object') : []
  const rawEdges = Array.isArray(safeFlow.edges) ? safeFlow.edges.filter((e) => e && typeof e === 'object') : []
  const rawLanes = Array.isArray(safeFlow.lanes) ? safeFlow.lanes.filter((l) => l && typeof l === 'object') : []
  const rawAnnos = (Array.isArray(safeFlow.annotations) ? safeFlow.annotations : []).filter((a) => a && String(a.text ?? '').trim() !== '')
  if (!rawNodes.length) {
    const empty = emptyFlowScene(title)
    empty.rawAnnotationCount = rawAnnos.length
    return empty
  }

  const manual = meta.manual && typeof meta.manual === 'object' ? meta.manual : null
  const manualNodes = manual && manual.nodes && typeof manual.nodes === 'object' ? manual.nodes : null
  const manualEdges = manual && manual.edges && typeof manual.edges === 'object' ? manual.edges : null
  const nodeManualOf = (id: string): FlowNodeManual | null => {
    const m = manualNodes ? manualNodes[id] : null
    return m && typeof m === 'object' ? m : null
  }
  const edgeManualOf = (e: ValidEdge): FlowEdgeManual | null => {
    const m = manualEdges ? manualEdges[e.key] : null
    return m && typeof m === 'object' ? m : null
  }
  const isNum = (v: unknown): v is number => typeof v === 'number' && isFinite(v)

  /* ---------- 1) 泳道表头 ---------- */
  interface LanePrep {
    raw: FlowLane
    id: string
    name: string
    order: number
    fill: string
    lines: string[]
    lineWidths: number[]
    fontSize: number
    lineHeight: number
    y: number
    h: number
    cy: number
  }
  const lanePreps: LanePrep[] = rawLanes.map((lane, i) => {
    const name = normalizeInline(lane?.name || '') || `泳道${i + 1}`
    const header = sizeHeader(name)
    return {
      raw: lane,
      id: String(lane?.id ?? `lane-${i}`),
      name,
      order: i,
      fill: FLOW_TOKENS.laneFill[i % 2],
      lines: header.lines,
      lineWidths: header.widths,
      fontSize: header.fontSize,
      lineHeight: header.lineHeight,
      y: 0,
      h: 0,
      cy: 0,
    }
  })
  if (!lanePreps.length) {
    lanePreps.push({
      raw: { id: '__lane__', name: '', x: 0, y: 0, w: 0, h: 0 },
      id: '__lane__',
      name: '',
      order: 0,
      fill: FLOW_TOKENS.laneFill[0],
      lines: [],
      lineWidths: [],
      fontSize: FLOW_SIZES.headerMin,
      lineHeight: 19,
      y: 0,
      h: 0,
      cy: 0,
    })
  }
  let headerColW = 0
  for (const lane of lanePreps) {
    if (!lane.lines.length) continue
    headerColW = Math.max(headerColW, ceilTo(maxOf(lane.lineWidths) + FLOW_SIZES.headerPadX * 2, 4))
  }

  /* ---------- 2) 节点文字测量与尺寸 ---------- */
  const laneIndexById = new Map<string, number>()
  lanePreps.forEach((l, i) => {
    if (!laneIndexById.has(l.id)) laneIndexById.set(l.id, i)
  })
  const rawLaneBands = rawLanes.map((l) => {
    const y = Number(l?.y) || 0
    const h = Math.max(24, Number(l?.h) || 60)
    return { y, h, cy: y + h / 2 }
  })

  const nodePreps: NodePrep[] = rawNodes.map((raw, index) => {
    const id = String(raw?.id ?? `node-${index}`)
    const kind = nodeKindOf(raw)
    let laneIndex = -1
    if (raw?.laneId != null && laneIndexById.has(String(raw.laneId))) {
      laneIndex = laneIndexById.get(String(raw.laneId))!
    } else if (rawLaneBands.length) {
      const cyRaw = (Number(raw?.y) || 0) + (Number(raw?.h) || 0) / 2
      let found = rawLaneBands.findIndex((b) => cyRaw >= b.y && cyRaw <= b.y + b.h)
      if (found < 0) {
        let bestD = Infinity
        rawLaneBands.forEach((b, i) => {
          const d = Math.abs(b.cy - cyRaw)
          if (d < bestD) {
            bestD = d
            found = i
          }
        })
      }
      laneIndex = found >= 0 ? found : 0
    } else {
      laneIndex = 0
    }
    const rawName = seedReadable(raw?.name || '')
    let name = rawName
    let displayName = rawName
    const prep: NodePrep = {
      raw,
      index,
      id,
      type: String(raw?.type || 'task'),
      kind,
      name,
      displayName,
      laneIndex,
      laneId: lanePreps[laneIndex].id,
      col: 0,
      used: false,
      lines: [],
      lineWidths: [],
      fontSize: FLOW_SIZES.nodeFont,
      fontWeight: 600,
      lineHeight: 22,
      taskW: FLOW_SIZES.nodeMinW,
      labelSide: 'none',
      labelBlocked: null,
      labelLines: [],
      labelLineWidths: [],
      labelFontSize: FLOW_SIZES.eventFont,
      labelLineHeight: FLOW_SIZES.eventLineHeight,
      labelBox: null,
      x: 0,
      y: 0,
      w: FLOW_SIZES.nodeMinW,
      h: FLOW_SIZES.nodeMinH,
      cx: 0,
      cy: 0,
      radius: 0,
      rounded: false,
    }
    if (kind === 'task') {
      const sz = sizeTask(name)
      prep.lines = sz.lines
      prep.lineWidths = sz.widths
      prep.fontSize = sz.fontSize
      prep.lineHeight = sz.lineHeight
      prep.taskW = sz.taskW
      prep.h = sz.h
      prep.w = sz.taskW
      prep.fontWeight = 600
    } else if (kind === 'gateway') {
      const sz = sizeGatewayText(name)
      prep.labelLines = sz.lines
      prep.labelLineWidths = sz.widths
      prep.labelFontSize = sz.fontSize
      prep.labelLineHeight = sz.lineHeight
      prep.labelSide = 'inside'
      prep.w = FLOW_SIZES.gatewayMinW
      prep.h = FLOW_SIZES.gatewayMinH
      prep.fontWeight = 600
    } else {
      if (kind === 'end' && isGenericEnd(rawName)) {
        displayName = deriveEndName(title)
      } else {
        displayName = slimEventName(rawName)
      }
      name = displayName
      prep.displayName = displayName
      const sz = sizeEventLabel(displayName, 600)
      prep.labelLines = sz.lines
      prep.labelLineWidths = sz.widths
      prep.labelFontSize = sz.fontSize
      prep.labelLineHeight = sz.lineHeight
      prep.labelSide = 'bottom'
      prep.radius = FLOW_SIZES.eventRadius
      prep.w = FLOW_SIZES.eventRadius * 2
      prep.h = FLOW_SIZES.eventRadius * 2
    }
    return prep
  })
  // 同图网关统一尺寸：取所有网关所需菱形的最大值，文字全部内置居中
  const gatewayPreps = nodePreps.filter((n) => n.kind === 'gateway')
  if (gatewayPreps.length) {
    let gwW = 0
    let gwH = 0
    for (const g of gatewayPreps) {
      const sz = gatewayDiamondSize(maxOf(g.labelLineWidths), g.labelLines.length * g.labelLineHeight)
      gwW = Math.max(gwW, sz.w)
      gwH = Math.max(gwH, sz.h)
    }
    gwW = ceilTo(gwW, 8) // 取 8 的倍数：菱形宽=列带宽，列间净距全图恒为 COL_GAP（不因取整多出 2px）
    for (const g of gatewayPreps) {
      g.w = gwW
      g.h = gwH
      g.labelSide = 'inside'
      g.labelBox = null
    }
  }
  const nodeByIdx = new Map<number, NodePrep>(nodePreps.map((n) => [n.index, n]))
  const nodeById = new Map<string, NodePrep>()
  for (const n of nodePreps) if (!nodeById.has(n.id)) nodeById.set(n.id, n)

  /* ---------- 3) 拓扑校验与有效边 ---------- */
  const topologyWarnings: string[] = []
  const usedEdgeKeys = new Map<string, number>()
  const validEdges: ValidEdge[] = []
  rawEdges.forEach((raw, i) => {
    const fromId = String(raw?.from ?? '')
    const toId = String(raw?.to ?? '')
    const from = nodeById.get(fromId)
    const to = nodeById.get(toId)
    const baseId = String(raw?.id ?? `edge-${i}`)
    if (!from || !to) {
      topologyWarnings.push(`连线 ${baseId} 引用了不存在的节点（${!from ? fromId : toId}），已忽略`)
      return
    }
    if (from === to) {
      topologyWarnings.push(`节点「${from.name}」存在自环连线 ${baseId}，已忽略`)
      return
    }
    const dup = (usedEdgeKeys.get(baseId) || 0) + 1
    usedEdgeKeys.set(baseId, dup)
    validEdges.push({ raw, key: dup > 1 ? `${baseId}~${dup}` : baseId, index: i, from, to })
  })
  const outEdges = new Map<number, ValidEdge[]>()
  const inEdges = new Map<number, ValidEdge[]>()
  for (const n of nodePreps) {
    outEdges.set(n.index, [])
    inEdges.set(n.index, [])
  }
  for (const e of validEdges) {
    outEdges.get(e.from.index)!.push(e)
    inEdges.get(e.to.index)!.push(e)
  }
  for (const n of nodePreps) {
    const out = outEdges.get(n.index)!.length
    const inc = inEdges.get(n.index)!.length
    if (n.kind !== 'end' && out === 0) topologyWarnings.push(`节点「${n.name}」缺少后续流向（出度为 0）`)
    if (n.kind !== 'start' && inc === 0) topologyWarnings.push(`节点「${n.name}」缺少上游流向（入度为 0）`)
  }
  const starts = nodePreps.filter((n) => n.kind === 'start')
  if (starts.length) {
    const seen = new Set<number>()
    const stack = starts.map((n) => n.index)
    stack.forEach((s) => seen.add(s))
    while (stack.length) {
      const cur = stack.pop()!
      for (const e of outEdges.get(cur) || []) {
        if (!seen.has(e.to.index)) {
          seen.add(e.to.index)
          stack.push(e.to.index)
        }
      }
    }
    for (const n of nodePreps) {
      if (!seen.has(n.index) && n.kind !== 'start') topologyWarnings.push(`节点「${n.name}」无法从起点到达`)
    }
  }
  const ends = nodePreps.filter((n) => n.kind === 'end')
  if (ends.length) {
    const seen = new Set<number>()
    const stack = ends.map((n) => n.index)
    stack.forEach((s) => seen.add(s))
    while (stack.length) {
      const cur = stack.pop()!
      for (const e of inEdges.get(cur) || []) {
        if (!seen.has(e.from.index)) {
          seen.add(e.from.index)
          stack.push(e.from.index)
        }
      }
    }
    for (const n of nodePreps) {
      if (!seen.has(n.index) && n.kind !== 'end') topologyWarnings.push(`节点「${n.name}」无法到达终点`)
    }
  }

  /* ---------- 4) 分层 + 列压缩 ---------- */
  const indegCount = new Map<number, number>()
  for (const n of nodePreps) indegCount.set(n.index, (inEdges.get(n.index) || []).length)
  const ready: number[] = []
  for (const n of nodePreps) if (indegCount.get(n.index) === 0) ready.push(n.index)
  const topoOrder: number[] = []
  while (ready.length) {
    ready.sort((a, b) => a - b)
    const cur = ready.shift()!
    topoOrder.push(cur)
    for (const e of outEdges.get(cur) || []) {
      const left = (indegCount.get(e.to.index) || 0) - 1
      indegCount.set(e.to.index, left)
      if (left === 0) ready.push(e.to.index)
    }
  }
  for (const n of nodePreps) if (!topoOrder.includes(n.index)) topoOrder.push(n.index)

  const colCells = new Map<number, Map<number, NodePrep>>()
  const colSpans = new Map<number, { a: number; b: number }[]>()
  const strictBetween = (x: number, a: number, b: number): boolean => {
    const lo = Math.min(a, b)
    const hi = Math.max(a, b)
    return x > lo && x < hi
  }
  const openSpansOverlap = (a1: number, b1: number, a2: number, b2: number): boolean => {
    const lo1 = Math.min(a1, b1)
    const hi1 = Math.max(a1, b1)
    const lo2 = Math.min(a2, b2)
    const hi2 = Math.max(a2, b2)
    return Math.min(hi1, hi2) > Math.max(lo1, lo2)
  }
  const tryPlace = (v: NodePrep, c: number, placedPreds: NodePrep[]): boolean => {
    const cells = colCells.get(c)
    if (cells && cells.has(v.laneIndex)) return false
    for (const p of placedPreds) if (p.col > c) return false
    const sameCol = placedPreds.filter((p) => p.col === c)
    if (sameCol.length > 1) return false
    const spans = colSpans.get(c) || []
    for (const sp of spans) {
      if (strictBetween(v.laneIndex, sp.a, sp.b)) return false
    }
    if (sameCol.length === 1) {
      const p = sameCol[0]
      if (p.laneIndex === v.laneIndex) return false
      if (cells) {
        for (const other of cells.values()) {
          if (strictBetween(other.laneIndex, p.laneIndex, v.laneIndex)) return false
        }
      }
      for (const sp of spans) {
        if (openSpansOverlap(p.laneIndex, v.laneIndex, sp.a, sp.b)) return false
      }
    }
    return true
  }
  for (const idx of topoOrder) {
    const v = nodeByIdx.get(idx)!
    const placedPreds = (inEdges.get(idx) || []).map((e) => e.from).filter((p) => p.used)
    let lb = 0
    for (const p of placedPreds) lb = Math.max(lb, p.col + (p.laneIndex === v.laneIndex ? 1 : 0))
    let c = lb
    while (!tryPlace(v, c, placedPreds)) c++
    v.col = c
    v.used = true
    if (!colCells.has(c)) colCells.set(c, new Map())
    colCells.get(c)!.set(v.laneIndex, v)
    const sameCol = placedPreds.filter((p) => p.col === c)
    if (sameCol.length === 1) {
      if (!colSpans.has(c)) colSpans.set(c, [])
      colSpans.get(c)!.push({ a: sameCol[0].laneIndex, b: v.laneIndex })
    }
  }
  // 终点对齐：出度为 0 的终点事件统一右对齐到最末终点列
  const isTerminalEnd = (n: NodePrep) => n.kind === 'end' && !(outEdges.get(n.index) || []).length
  const terminalEnds = nodePreps.filter(isTerminalEnd)
  if (terminalEnds.length) {
    let lastCol = -1
    for (const n of nodePreps) if (!isTerminalEnd(n)) lastCol = Math.max(lastCol, n.col)
    const termCol = lastCol + 1
    for (const n of terminalEnds) {
      const old = colCells.get(n.col)
      if (old) old.delete(n.laneIndex)
    }
    for (const n of terminalEnds.slice().sort((a, b) => a.laneIndex - b.laneIndex || a.index - b.index)) {
      let c = termCol
      while (colCells.get(c)?.has(n.laneIndex)) c++
      n.col = c
      if (!colCells.has(c)) colCells.set(c, new Map())
      colCells.get(c)!.set(n.laneIndex, n)
    }
  }
  // 结构化编辑插入列：在列宽/列位置计算前应用列号覆盖，让所有右侧节点真正让出新的一列。
  if (manualNodes) {
    for (const n of nodePreps) {
      const mn = manualNodes[n.id]
      if (mn && typeof mn === 'object' && isNum(mn.col)) {
        n.col = Math.max(0, Math.round(mn.col as number))
      }
    }
  }
  let colCount = 0
  for (const n of nodePreps) colCount = Math.max(colCount, n.col + 1)
  const laneCount = lanePreps.length

  /* ---------- 5) 列宽/列位置/泳道高度（两阶段：先核心，后含标签） ---------- */
  const contentLeft = headerColW + PAD_LEFT
  const applyPositions = (colXArr: number[], colWArr: number[], laneCyArr: number[]) => {
    for (const n of nodePreps) {
      n.cx = colXArr[n.col] + colWArr[n.col] / 2
      n.cy = laneCyArr[n.laneIndex]
      if (n.kind === 'task') {
        n.x = colXArr[n.col]
        n.w = colWArr[n.col]
        n.y = n.cy - n.h / 2
      } else if (n.kind === 'gateway') {
        n.x = n.cx - n.w / 2
        n.y = n.cy - n.h / 2
      } else {
        n.w = FLOW_SIZES.eventRadius * 2
        n.h = FLOW_SIZES.eventRadius * 2
        n.x = n.cx - n.w / 2
        n.y = n.cy - n.h / 2
      }
      if (n.kind === 'gateway') {
        n.labelBox = null
        n.labelBlocked = null
      } else if (n.labelLines.length) {
        const lw = maxOf(n.labelLineWidths)
        const lh = n.labelLines.length * n.labelLineHeight
        const side = n.labelSide === 'top' || n.labelSide === 'left' || n.labelSide === 'right' ? n.labelSide : 'bottom'
        n.labelBox = eventLabelBox(side, n.cx, n.cy, lw, lh)
        n.labelBlocked = side
      } else {
        n.labelBox = null
        n.labelBlocked = null
      }
    }
  }
  const computeLaneHeights = (includeLabels: boolean): number[] => {
    const heights: number[] = []
    for (let li = 0; li < laneCount; li++) {
      const lane = lanePreps[li]
      let topReq = PORT_CLEAR
      let botReq = PORT_CLEAR
      if (lane.lines.length) {
        const half = (lane.lines.length * lane.lineHeight) / 2 + FLOW_SIZES.headerPadY
        topReq = Math.max(topReq, half)
        botReq = Math.max(botReq, half)
      }
      for (const n of nodePreps) {
        if (n.laneIndex !== li) continue
        const half = n.h / 2
        let tReq = half + PORT_CLEAR
        let bReq = half + PORT_CLEAR
        if (includeLabels && n.labelBox) {
          const up = n.cy - n.labelBox.y
          const down = n.labelBox.y + n.labelBox.h - n.cy
          if (up > half) tReq = Math.max(half + PORT_CLEAR, up + LABEL_LANE_GAP)
          if (down > half) bReq = Math.max(half + PORT_CLEAR, down + LABEL_LANE_GAP)
        }
        topReq = Math.max(topReq, tReq)
        botReq = Math.max(botReq, bReq)
      }
      heights.push(ceilTo(Math.max(LANE_MIN_H, topReq * 2, botReq * 2), 8))
    }
    return heights
  }

  /* 5a) 暂定几何：核心尺寸 + 标签默认朝下 */
  const colW0: number[] = new Array(colCount).fill(40)
  for (const n of nodePreps) {
    let f = 40
    if (n.kind === 'task') f = n.taskW
    else if (n.kind === 'gateway') f = n.w
    else f = 40
    colW0[n.col] = Math.max(colW0[n.col], f)
  }
  // 列宽取 8 的倍数：列位与节点中心落在路由网格上，端口短桩不产生 2px 微阶梯
  for (let c = 0; c < colCount; c++) colW0[c] = ceilTo(colW0[c], 8)
  const colX0: number[] = []
  {
    let cursor = contentLeft
    for (let c = 0; c < colCount; c++) {
      colX0.push(cursor)
      cursor += colW0[c] + COL_GAP
    }
  }
  const laneGeo0 = cumulative(computeLaneHeights(false))
  lanePreps.forEach((lane, i) => {
    lane.y = laneGeo0.ys[i]
    lane.h = laneGeo0.ys[i] !== undefined ? (i + 1 < laneCount ? laneGeo0.ys[i + 1] : laneGeo0.total) - laneGeo0.ys[i] : 0
    lane.cy = laneGeo0.cys[i]
  })
  applyPositions(colX0, colW0, laneGeo0.cys)

  /* 5b) 事件标签方位评分（上/下/左/右） */
  // 起点仅有一个目标且正在其正下方时，垂直落下 0 弯是最优几何：标签置上、底部直出；
  // 其余起点一律与终点同款：标签在下、右侧出发
  const startDirectDrop = (n: NodePrep): boolean => {
    if (n.kind !== 'start') return false
    const outs = outEdges.get(n.index) || []
    return outs.length === 1 && Math.abs(outs[0].to.cx - n.cx) <= 24 && outs[0].to.cy > n.cy
  }
  const eventNodes = nodePreps.filter((n) => (n.kind === 'start' || n.kind === 'end' || n.kind === 'event') && n.labelLines.length)
  const chosenLabels: Box[] = []
  for (const n of eventNodes) {
    const lw = maxOf(n.labelLineWidths)
    const lh = n.labelLines.length * n.labelLineHeight
    const half = FLOW_SIZES.eventRadius
    const lane = lanePreps[n.laneIndex]
    // 起点标签固定在节点下方（正下方直落的除外，见 startDirectDrop）
    const candidates: LabelSide[] = n.kind === 'start' && !startDirectDrop(n) ? ['bottom'] : ['bottom', 'top', 'right', 'left']
    const baseScore: Record<LabelSide, number> = { bottom: 0, top: 8, right: 20, left: 28 }
    let bestSide: LabelSide = 'bottom'
    let bestPenalty = Infinity
    for (const side of candidates) {
      const box = eventLabelBox(side, n.cx, n.cy, lw, lh)
      let penalty = baseScore[side]
      const probe = inflateBox(box, 4)
      for (const other of nodePreps) {
        if (other === n) continue
        if (other.kind === 'task') {
          const ob: Box = { x: colX0[other.col], y: other.cy - other.h / 2, w: colW0[other.col], h: other.h }
          if (boxesOverlap(probe, ob, 0)) penalty += 500
        } else {
          const ob: Box = { x: other.cx - other.w / 2, y: other.cy - other.h / 2, w: other.w, h: other.h }
          if (boxesOverlap(probe, ob, 0)) penalty += 500
        }
      }
      for (const cl of chosenLabels) if (boxesOverlap(probe, cl, 0)) penalty += 500
      const vertical = side === 'bottom' || side === 'top'
      const needed = vertical ? Math.max(half * 2, lw) : Math.max(half * 2, 2 * (half + 8 + lw))
      const growth = Math.max(0, needed - colW0[n.col])
      penalty += growth * (vertical ? 0.6 : 0.9)
      const laneTop = lane.y
      const laneBot = lane.y + lane.h
      if (box.y < laneTop - 0.5) penalty += (laneTop - box.y) * 3
      if (box.y + box.h > laneBot + 0.5) penalty += (box.y + box.h - laneBot) * 3
      for (const e of outEdges.get(n.index) || []) {
        const dx = e.to.cx - n.cx
        const dy = e.to.cy - n.cy
        let bestS = Infinity
        let bestSideOut: Side = 'right'
        for (const s of SIDE_ORDER) {
          const sc = edgeSideScore(s, dx, dy)
          if (sc < bestS) {
            bestS = sc
            bestSideOut = s
          }
        }
        if (side === bestSideOut && bestS <= 16) penalty += 45
      }
      for (const e of inEdges.get(n.index) || []) {
        const dx = e.from.cx - n.cx
        const dy = e.from.cy - n.cy
        let bestS = Infinity
        let bestSideIn: Side = 'left'
        for (const s of SIDE_ORDER) {
          const sc = edgeSideScore(s, dx, dy)
          if (sc < bestS) {
            bestS = sc
            bestSideIn = s
          }
        }
        if (side === bestSideIn && bestS <= 16) penalty += 4
      }
      if (penalty < bestPenalty) {
        bestPenalty = penalty
        bestSide = side
      }
    }
    n.labelSide = bestSide
    const finalBox = eventLabelBox(bestSide, n.cx, n.cy, lw, lh)
    n.labelBox = finalBox
    chosenLabels.push(finalBox)
  }

  /* 5c) 最终列位/泳道高度/节点坐标 */
  // 横向节奏（整体布局规则，与连线和所属泳道无关）：列宽 = 该列节点碰撞体积宽
  // （任务=框宽、网关=菱形宽、事件=圆与名称文字作为整体的外包宽），列间净距恒为 COL_GAP
  const colW: number[] = colW0.slice()
  for (const n of nodePreps) {
    if (n.kind === 'task' || n.kind === 'gateway') continue
    let vol = FLOW_SIZES.eventRadius * 2
    if (n.labelLines.length) {
      const lw = maxOf(n.labelLineWidths)
      vol = n.labelSide === 'left' || n.labelSide === 'right' ? FLOW_SIZES.eventRadius * 2 + 8 + lw : Math.max(FLOW_SIZES.eventRadius * 2, lw)
    }
    colW[n.col] = Math.max(colW[n.col], ceilTo(vol, 8))
  }
  // 左侧留白：按实际向左伸出量自动补足，保证首列标签不进入泳道头列
  let minLeft = Infinity
  for (const n of nodePreps) {
    const cx0 = colX0[n.col] + colW[n.col] / 2
    if (n.kind === 'task' || n.kind === 'gateway') minLeft = Math.min(minLeft, cx0 - n.w / 2)
    else if (n.labelLines.length && n.labelSide === 'left') minLeft = Math.min(minLeft, cx0 - FLOW_SIZES.eventRadius - 8 - maxOf(n.labelLineWidths))
    else minLeft = Math.min(minLeft, cx0 - FLOW_SIZES.eventRadius)
  }
  const leftShift = Math.max(0, ceilTo(headerColW + 6 - minLeft, 4))
  const colX: number[] = []
  {
    let cursor = contentLeft + leftShift
    for (let c = 0; c < colCount; c++) {
      colX.push(cursor)
      cursor += colW[c] + COL_GAP
    }
  }
  const laneHeights = computeLaneHeights(true)
  const laneGeo = cumulative(laneHeights)
  lanePreps.forEach((lane, i) => {
    lane.y = laneGeo.ys[i]
    lane.h = laneHeights[i]
    lane.cy = laneGeo.cys[i]
  })
  applyPositions(colX, colW, laneGeo.cys)
  const columnViews: FlowColumnView[] = colX.map((x, i) => ({ index: i, x: round2(x), w: round2(colW[i]), cx: round2(x + colW[i] / 2) }))
  // 手动覆盖：节点圆心与事件名称（自由编辑可任意摆放；缺省字段沿用自动布局结果）
  for (const n of nodePreps) {
    const mn = nodeManualOf(n.id)
    if (!mn) continue
    const moveX = isNum(mn.cx)
    const moveY = isNum(mn.cy)
    if (moveX) n.cx = mn.cx as number
    if (moveY) n.cy = mn.cy as number
    if (moveX || moveY) {
      n.x = n.cx - n.w / 2
      n.y = n.cy - n.h / 2
    }
    if (n.kind === 'gateway' || !n.labelLines.length) continue
    const lw = maxOf(n.labelLineWidths)
    const lh = n.labelLines.length * n.labelLineHeight
    if (isNum(mn.labelDx) && isNum(mn.labelDy)) {
      // 自由摆放：文字框中心相对圆心的偏移
      n.labelBox = { x: n.cx + mn.labelDx - lw / 2, y: n.cy + mn.labelDy - lh / 2, w: lw, h: lh }
      n.labelBlocked = null
    } else if (mn.labelSide === 'top' || mn.labelSide === 'bottom' || mn.labelSide === 'left' || mn.labelSide === 'right') {
      n.labelSide = mn.labelSide
      n.labelBox = eventLabelBox(mn.labelSide, n.cx, n.cy, lw, lh)
      n.labelBlocked = mn.labelSide
    } else if (moveX || moveY) {
      const side = n.labelSide === 'top' || n.labelSide === 'left' || n.labelSide === 'right' ? n.labelSide : 'bottom'
      n.labelBox = eventLabelBox(side, n.cx, n.cy, lw, lh)
      n.labelBlocked = side
    }
  }
  // 右侧留白：表格右缘同时容纳末列向右伸展的标签
  let maxRight = colX[colCount - 1] + colW[colCount - 1]
  for (const n of nodePreps) {
    maxRight = Math.max(maxRight, n.x + n.w)
    if (n.labelBox) maxRight = Math.max(maxRight, n.labelBox.x + n.labelBox.w)
  }
  const tableW = maxRight + PAD_RIGHT
  const tableH = laneGeo.total
  const table = { x: 0, y: 0, w: tableW, h: tableH, headerW: headerColW }

  /* ---------- 6) 端口方位分配 + 槽位 ---------- */
  interface EdgeRoute {
    edge: ValidEdge
    fromSide: Side
    toSide: Side
    fromPerp: number
    toPerp: number
    fromPort: Pt
    toPort: Pt
    fromStub: Pt
    toStub: Pt
    pts: Pt[]
    hopsBySeg: { x: number; y: number }[][]
    bends: number
    routed: boolean
    order: number
    manhattan: number
    labelText: string
    labelSource: 'edge' | 'annotation' | null
    pill: BranchLabelView | null
  }
  const coreBoxOf = (n: NodePrep): Box => ({ x: n.x, y: n.y, w: n.w, h: n.h })
  const portCenter = (n: NodePrep, side: Side): Pt => {
    if (n.kind === 'task') {
      if (side === 'left') return { x: n.x, y: n.cy }
      if (side === 'right') return { x: n.x + n.w, y: n.cy }
      if (side === 'top') return { x: n.cx, y: n.y }
      return { x: n.cx, y: n.y + n.h }
    }
    const hx = n.w / 2
    const hy = n.h / 2
    if (side === 'left') return { x: n.cx - hx, y: n.cy }
    if (side === 'right') return { x: n.cx + hx, y: n.cy }
    if (side === 'top') return { x: n.cx, y: n.cy - hy }
    return { x: n.cx, y: n.cy + hy }
  }
  const portPoint = (n: NodePrep, side: Side, perp: number): Pt => {
    if (n.kind === 'task') {
      if (side === 'left') return { x: n.x, y: perp }
      if (side === 'right') return { x: n.x + n.w, y: perp }
      if (side === 'top') return { x: perp, y: n.y }
      return { x: perp, y: n.y + n.h }
    }
    if (n.kind === 'gateway') {
      // 菱形斜边上的槽位端口：按菱形边界方程精确落在斜边上
      const hx = n.w / 2
      const hy = n.h / 2
      const d = Math.max(-1, Math.min(1, (perp - n.cy) / hy))
      const q = Math.max(-1, Math.min(1, (perp - n.cx) / hx))
      if (side === 'left') return { x: n.cx - hx * (1 - Math.abs(d)), y: perp }
      if (side === 'right') return { x: n.cx + hx * (1 - Math.abs(d)), y: perp }
      if (side === 'top') return { x: perp, y: n.cy - hy * (1 - Math.abs(q)) }
      return { x: perp, y: n.cy + hy * (1 - Math.abs(q)) }
    }
    return portCenter(n, side)
  }
  const blockedSide = (n: NodePrep, side: Side): boolean => n.labelBlocked === side
  // 手动端口坐标：仅任务/网关可指定边上位置，钳制在边范围内；事件圆恒取中心
  const clampManualPerp = (n: NodePrep, side: Side, perp: number): number => {
    if (n.kind !== 'task' && n.kind !== 'gateway') return isHorizontalSide(side) ? n.cy : n.cx
    const center = isHorizontalSide(side) ? n.cy : n.cx
    const span = isHorizontalSide(side) ? n.h : n.w
    const lim = Math.max(0, span / 2 - 6)
    return clamp(perp, center - lim, center + lim)
  }
  const sideCap = (n: NodePrep, side: Side): number => {
    if (n.kind !== 'task' && n.kind !== 'gateway') return 1
    const span = side === 'left' || side === 'right' ? n.h : n.w
    if (n.kind === 'gateway') return clamp(Math.floor((span - 24) / 16) + 1, 1, 3)
    return clamp(Math.floor((span - 24) / 16) + 1, 1, 5)
  }
  const sideRayPenalty = (n: NodePrep, side: Side, counter: NodePrep): number => {
    const c0 = portCenter(n, side)
    const nrm = SIDE_NORMAL[side]
    // 竖直侧探测更长：同列上下堆叠的兄弟节点会截断上下出线，尽量把进出口留给左右侧
    const rayLen = nrm.y === 0 ? 46 : 86
    const a = { x: c0.x + nrm.x * 2, y: c0.y + nrm.y * 2 }
    const b = { x: c0.x + nrm.x * rayLen, y: c0.y + nrm.y * rayLen }
    let pen = 0
    for (const o of nodePreps) {
      if (o === n || o === counter) continue
      if (segRectHit(a, b, inflateBox(coreBoxOf(o), 6), 0)) pen += 45
    }
    return pen
  }
  // 同列平行来源（如上下堆叠的起始事件）汇聚同一目标：统一从面向来源堆叠的一侧进入（1:N 扇面的镜像），
  // 与对称等距槽位配合形成不交叉的阶梯扇入，而不是被拆到不同入口侧
  const gatherFaceOf = new Map<number, Side>()
  {
    const inByTarget = new Map<number, ValidEdge[]>()
    for (const e of validEdges) {
      if (!inByTarget.has(e.to.index)) inByTarget.set(e.to.index, [])
      inByTarget.get(e.to.index)!.push(e)
    }
    for (const [, list] of inByTarget) {
      if (list.length < 2) continue
      const byCol = new Map<number, ValidEdge[]>()
      for (const e of list) {
        if (!byCol.has(e.from.col)) byCol.set(e.from.col, [])
        byCol.get(e.from.col)!.push(e)
      }
      for (const [, grp] of byCol) {
        if (grp.length < 2) continue
        const t = grp[0].to
        let minX = Infinity
        let maxX = -Infinity
        let minY = Infinity
        let maxY = -Infinity
        for (const e of grp) {
          minX = Math.min(minX, e.from.cx)
          maxX = Math.max(maxX, e.from.cx)
          minY = Math.min(minY, e.from.cy)
          maxY = Math.max(maxY, e.from.cy)
        }
        let face: Side | null = null
        // 同列堆叠只认上下方向的“面向堆叠”面：堆叠整体在目标上方 → 顶面，整体在下方 → 底面；
        // 与目标同行交错（如并行分支一近一远汇入）不属于平行扇入，不强扭
        if (maxY <= t.y - 12) face = 'top'
        else if (minY >= t.y + t.h + 12) face = 'bottom'
        if (face) gatherFaceOf.set(t.index, face)
      }
    }
  }
  const combosFor = (e: ValidEdge) => {
    const me = edgeManualOf(e)
    const list: { fs: Side; ts: Side; score: number }[] = []
    const dx = e.to.cx - e.from.cx
    const dy = e.to.cy - e.from.cy
    // 方位只是软偏好：向上跨泳道时右侧出发仅作平手时的优先项，不压过更少弯折/更短路径的方案
    const upwardLane = e.to.laneIndex < e.from.laneIndex
    // 起点标签固定在节点下方，连线一律从右侧出发（正下方直落的除外）
    let fromSides: Side[] = e.from.kind === 'start' && !startDirectDrop(e.from) ? ['right'] : SIDE_ORDER
    let toSides: Side[] = SIDE_ORDER
    // 手动指定了端口方位则强制使用（不再受默认出发侧/标签遮挡惩罚约束）
    const pinnedFrom = me && me.fromSide ? me.fromSide : null
    const pinnedTo = me && me.toSide ? me.toSide : null
    if (pinnedFrom) fromSides = [pinnedFrom]
    if (pinnedTo) toSides = [pinnedTo]
    for (const fs of fromSides) {
      for (const ts of toSides) {
        let sc = 0
        sc += edgeSideScore(fs, dx, dy)
        sc += edgeSideScore(ts, -dx, -dy)
        if (!pinnedFrom && blockedSide(e.from, fs)) sc += 10000
        if (!pinnedTo && blockedSide(e.to, ts)) sc += 10000
        if (upwardLane && fs !== 'right') sc += 4
        // 同列平行来源扇入：集中到面向来源堆叠的同一侧
        if (gatherFaceOf.get(e.to.index) === ts) sc -= 26
        // 同侧进出（如 上→上）意味着必须绕行掉头，重罚
        if (fs === ts && Math.abs(dx) + Math.abs(dy) > 40) sc += 28
        sc += sideRayPenalty(e.from, fs, e.to)
        sc += sideRayPenalty(e.to, ts, e.from)
        list.push({ fs, ts, score: sc })
      }
    }
    list.sort(
      (a, b) =>
        a.score - b.score ||
        SIDE_ORDER.indexOf(a.fs) - SIDE_ORDER.indexOf(b.fs) ||
        SIDE_ORDER.indexOf(a.ts) - SIDE_ORDER.indexOf(b.ts),
    )
    return list
  }
  const routes: EdgeRoute[] = validEdges.map((edge, i) => ({
    edge,
    fromSide: 'right',
    toSide: 'left',
    fromPerp: 0,
    toPerp: 0,
    fromPort: { x: 0, y: 0 },
    toPort: { x: 0, y: 0 },
    fromStub: { x: 0, y: 0 },
    toStub: { x: 0, y: 0 },
    pts: [],
    hopsBySeg: [],
    bends: 0,
    routed: false,
    order: i,
    manhattan: 0,
    labelText: '',
    labelSource: null,
    pill: null,
  }))
  if (routes.length) {
    const comboList = validEdges.map((e) => combosFor(e))
    const sideUse = new Map<string, { count: number; from: number; to: number }>()
    const capKey = (n: NodePrep, s: Side) => `${n.index}:${s}`
    const sideMarginal = (key: string, role: 'from' | 'to'): number => {
      const u = sideUse.get(key)
      if (!u || u.count === 0) return 0
      const opp = role === 'from' ? u.to : u.from
      // 同一侧混入方向相反的进出箭头（非并列）：重罚，优先分散到不同侧；同向并列（1:N 扇面）保持同侧成扇
      return opp > 0 ? 90 : 0
    }
    const done: boolean[] = new Array(routes.length).fill(false)
    let remaining = routes.length
    while (remaining > 0) {
      let pick = -1
      let pickIdx = -1
      let pickRegret = -1
      let pickScore = Infinity
      for (let i = 0; i < routes.length; i++) {
        if (done[i]) continue
        const e = validEdges[i]
        const list = comboList[i]
        let first = -1
        let second = -1
        let firstScore = Infinity
        let secondScore = Infinity
        let firstOpen = -1
        for (let k = 0; k < list.length; k++) {
          const c = list[k]
          if (c.score < 10000 && firstOpen < 0) firstOpen = k
          const okS = (sideUse.get(capKey(e.from, c.fs))?.count || 0) < sideCap(e.from, c.fs)
          const okT = (sideUse.get(capKey(e.to, c.ts))?.count || 0) < sideCap(e.to, c.ts)
          if (!okS || !okT) continue
          const dyn =
            c.score +
            sideMarginal(capKey(e.from, c.fs), 'from') +
            sideMarginal(capKey(e.to, c.ts), 'to')
          if (first < 0 || dyn < firstScore) {
            second = first
            secondScore = firstScore
            first = k
            firstScore = dyn
          } else if (second < 0 || dyn < secondScore) {
            second = k
            secondScore = dyn
          }
        }
        if (first < 0) {
          first = firstOpen >= 0 ? firstOpen : 0
          const c = list[first]
          firstScore =
            c.score +
            sideMarginal(capKey(e.from, c.fs), 'from') +
            sideMarginal(capKey(e.to, c.ts), 'to')
        }
        const regret = second >= 0 ? secondScore - firstScore : 1e6
        if (regret > pickRegret || (regret === pickRegret && firstScore < pickScore)) {
          pickRegret = regret
          pick = i
          pickIdx = first
          pickScore = firstScore
        }
      }
      if (pick < 0) break
      const e = validEdges[pick]
      const c = comboList[pick][pickIdx]
      routes[pick].fromSide = c.fs
      routes[pick].toSide = c.ts
      const bump = (key: string, role: 'from' | 'to') => {
        const u = sideUse.get(key) || { count: 0, from: 0, to: 0 }
        u.count++
        if (role === 'from') u.from++
        else u.to++
        sideUse.set(key, u)
      }
      bump(capKey(e.from, c.fs), 'from')
      bump(capKey(e.to, c.ts), 'to')
      done[pick] = true
      remaining--
    }
    /* 槽位分布 */
    const groups = new Map<string, { route: EdgeRoute; role: 'from' | 'to' }[]>()
    const pushGroup = (key: string, item: { route: EdgeRoute; role: 'from' | 'to' }) => {
      if (!groups.has(key)) groups.set(key, [])
      groups.get(key)!.push(item)
    }
    for (const r of routes) {
      pushGroup(`${r.edge.from.index}:${r.fromSide}`, { route: r, role: 'from' })
      pushGroup(`${r.edge.to.index}:${r.toSide}`, { route: r, role: 'to' })
    }
    const setPerp = (r: EdgeRoute, role: 'from' | 'to', v: number) => {
      if (role === 'from') r.fromPerp = v
      else r.toPerp = v
    }
    const groupLen = (n: NodePrep, s: Side) => groups.get(`${n.index}:${s}`)?.length || 0
    const slotMeta: {
      ordered: { it: { route: EdgeRoute; role: 'from' | 'to' }; a: number; b: number }[]
      slotOf: (i: number) => number
      step: number
      lim: number
      center: number
      n: number
      side: Side
    }[] = []
    for (const [key, list] of groups) {
      const sep = key.indexOf(':')
      const node = nodeByIdx.get(Number(key.slice(0, sep)))!
      const side = key.slice(sep + 1) as Side
      const horizontalSide = side === 'left' || side === 'right'
      const center = horizontalSide ? node.cy : node.cx
      const span = horizontalSide ? node.h : node.w
      const n = list.length
      if (node.kind !== 'task' && node.kind !== 'gateway') {
        for (const it of list) setPerp(it.route, it.role, center)
        continue
      }
      if (n === 1) {
        setPerp(list[0].route, list[0].role, center)
        continue
      }
      // 居中对称等距槽位：按对端位置排序后均匀展开，槽位顺序与目标顺序一致（平面扇形不交叉）
      const lim = Math.max(0, span / 2 - 12)
      // 槽距保持 16（8 的倍数保证偶数组的半槽距仍落在 4px 网格上），极端不足时按 8 的倍数收缩
      let step = 16
      if ((n - 1) * step > lim * 2) step = Math.max(8, Math.floor((lim * 2) / ((n - 1) * 8)) * 8)
      const centerB = horizontalSide ? node.cx : node.cy
      const centerA = horizontalSide ? node.cy : node.cx
      const spanA = horizontalSide ? node.h : node.w
      const aOf = (it: { route: EdgeRoute; role: 'from' | 'to' }): number => {
        const c = it.role === 'from' ? it.route.edge.to : it.route.edge.from
        return horizontalSide ? c.cy : c.cx
      }
      // 对端全部位于受入侧端面之外（从上方/下方/左侧/右侧整体扑向该侧）的扇面，才按距离排内外层
      const allNeg = list.every((it) => aOf(it) < centerA - spanA / 2)
      const allPos = list.every((it) => aOf(it) > centerA + spanA / 2)
      const ordered = list
        .map((it) => {
          const counter = it.role === 'from' ? it.route.edge.to : it.route.edge.from
          return { it, a: horizontalSide ? counter.cy : counter.cx, b: horizontalSide ? counter.cx : counter.cy }
        })
        .sort((x, y) => {
          if (Math.abs(x.a - y.a) >= 1) return x.a - y.a
          if (allNeg || allPos) {
            // 同行/同列出发的阶梯扇面：离目标更近者先占靠源侧槽位，远者绕外包络，互不穿越
            const dx = Math.abs(x.b - centerB)
            const dy = Math.abs(y.b - centerB)
            if (Math.abs(dx - dy) >= 1) return allNeg ? dx - dy : dy - dx
          }
          return x.b - y.b || x.it.route.edge.index - y.it.route.edge.index
        })
      const slotOf = (i: number) => Math.round((center + (i - (n - 1) / 2) * step) * 10) / 10
      ordered.forEach(({ it }, i) => {
        setPerp(it.route, it.role, slotOf(i))
      })
      slotMeta.push({ ordered, slotOf, step, lim, center, n, side })
    }
    // 全部默认槽位落定后再对齐：单端口对端正对节点中心（同轴、|Δ|≤16）却没落在默认槽上时，
    // 该边直接占对端坐标所在槽位（通常就是中心），其余成员在 16px 步进格上按原顺序让位错开，
    // 让正对中心的单端口边零弯折，不产生 8px 小折
    for (const { ordered, slotOf, step, lim, center, n, side } of slotMeta) {
      if (n < 2 || step < 16) continue
      const pinfo = ordered.map(({ it }) => {
        const counter = it.role === 'from' ? it.route.edge.to : it.route.edge.from
        const cs = it.role === 'from' ? it.route.toSide : it.route.fromSide
        const p = it.role === 'from' ? it.route.toPerp : it.route.fromPerp
        return { single: groupLen(counter, cs) === 1 && isHorizontalSide(cs) === isHorizontalSide(side), p }
      })
      const cand = pinfo
        .map((x, i) => (x.single && Math.abs(x.p - center) <= 16 && Math.abs(x.p - slotOf(i)) > 0.5 ? i : -1))
        .filter((i) => i >= 0)
      if (cand.length !== 1) continue
      const si = cand[0]
      const snapped = Math.round(pinfo[si].p * 10) / 10
      const res: number[] = new Array(n)
      res[si] = snapped
      const ks = [-1, 1, -2, 2, -3, 3, -4, 4]
      ordered.forEach(({ it, a }, i) => {
        if (i === si) return
        const orderK = a < center ? ks : ks.map((k) => -k)
        let pick = NaN
        for (const k of orderK) {
          const v = center + k * step
          if (Math.abs(v - center) > lim) continue
          if (Math.abs(v - snapped) < step - 0.01) continue
          if (res.some((x) => x !== undefined && Math.abs(x - v) < 0.01)) continue
          pick = v
          break
        }
        res[i] = Number.isNaN(pick) ? slotOf(i) : pick
      })
      ordered.forEach(({ it }, i) => {
        setPerp(it.route, it.role, res[i])
      })
    }
    // 单端口一侧跟随对端扇面槽位（偏移 ≤16 且落在可用范围内时）：端口前直线入位，消除 8px 小折
    const canShiftSide = (n: NodePrep): boolean => n.kind === 'task' || n.kind === 'gateway'
    for (const r of routes) {
      const fs = groupLen(r.edge.from, r.fromSide)
      const ts = groupLen(r.edge.to, r.toSide)
      if (isHorizontalSide(r.toSide) !== isHorizontalSide(r.fromSide)) continue
      if (ts === 1 && fs > 1 && canShiftSide(r.edge.to)) {
        const hs = r.toSide === 'left' || r.toSide === 'right'
        const c = hs ? r.edge.to.cy : r.edge.to.cx
        const sp = hs ? r.edge.to.h : r.edge.to.w
        if (Math.abs(r.fromPerp - r.toPerp) <= 16 && Math.abs(r.fromPerp - c) <= sp / 2 - 12) r.toPerp = r.fromPerp
      } else if (fs === 1 && ts > 1 && canShiftSide(r.edge.from)) {
        const hs = r.fromSide === 'left' || r.fromSide === 'right'
        const c = hs ? r.edge.from.cy : r.edge.from.cx
        const sp = hs ? r.edge.from.h : r.edge.from.w
        if (Math.abs(r.toPerp - r.fromPerp) <= 16 && Math.abs(r.toPerp - c) <= sp / 2 - 12) r.fromPerp = r.toPerp
      }
    }
    // 手动端口位置：覆盖槽位计算/跟随对齐结果，再做端口与引出段计算
    for (const r of routes) {
      const me = edgeManualOf(r.edge)
      if (!me) continue
      if (isNum(me.fromPerp)) r.fromPerp = clampManualPerp(r.edge.from, r.fromSide, me.fromPerp)
      if (isNum(me.toPerp)) r.toPerp = clampManualPerp(r.edge.to, r.toSide, me.toPerp)
    }
    const stubDistOf = (n: NodePrep, side: Side, perp: number): number => {
      if (n.kind !== 'gateway') return STUB
      // 菱形斜边端口：补足到外接矩形边缘的距离，使引出点落在 bbox 外围
      if (side === 'left' || side === 'right') return STUB + (n.w / n.h) * Math.abs(perp - n.cy)
      return STUB + (n.h / n.w) * Math.abs(perp - n.cx)
    }
    for (const r of routes) {
      r.fromPort = portPoint(r.edge.from, r.fromSide, r.fromPerp)
      r.toPort = portPoint(r.edge.to, r.toSide, r.toPerp)
      const nf = SIDE_NORMAL[r.fromSide]
      const nt = SIDE_NORMAL[r.toSide]
      const df = stubDistOf(r.edge.from, r.fromSide, r.fromPerp)
      const dt = stubDistOf(r.edge.to, r.toSide, r.toPerp)
      r.fromStub = { x: r.fromPort.x + nf.x * df, y: r.fromPort.y + nf.y * df }
      r.toStub = { x: r.toPort.x + nt.x * dt, y: r.toPort.y + nt.y * dt }
      r.manhattan = Math.abs(r.toPort.x - r.fromPort.x) + Math.abs(r.toPort.y - r.fromPort.y)
    }
    const orderIdx = routes.map((_, i) => i)
    // 短边先行：近端口的小步连线先落位，长边随后绕行已有短线，减少长线被迫穿越已成扇面的概率
    orderIdx.sort((a, b) => routes[a].manhattan - routes[b].manhattan || routes[a].edge.index - routes[b].edge.index)
    orderIdx.forEach((ri, rank) => {
      routes[ri].order = rank
    })
  }

  /* ---------- 6b) 注释 → 分支标签 + 胶囊预放置（先于路由：胶囊占位成为他线障碍） ---------- */
  for (const rt of routes) {
    const txt = normalizeInline(String(rt.edge.raw.label ?? ''))
    if (txt && !rt.labelText) {
      rt.labelText = txt
      rt.labelSource = 'edge'
    }
  }
  const gateways = nodePreps.filter((n) => n.kind === 'gateway')
  interface RawBox {
    x: number
    y: number
    w: number
    h: number
  }
  const rawBoxOf = (raw: { x?: number; y?: number; w?: number; h?: number } | null | undefined): RawBox => ({
    x: Number(raw?.x) || 0,
    y: Number(raw?.y) || 0,
    w: Math.max(8, Number(raw?.w) || 24),
    h: Math.max(8, Number(raw?.h) || 24),
  })
  const distToBox = (px: number, py: number, b: RawBox): number => {
    const dx = Math.max(b.x - px, 0, px - (b.x + b.w))
    const dy = Math.max(b.y - py, 0, py - (b.y + b.h))
    return Math.hypot(dx, dy)
  }
  const isShortBranchText = (t: string): boolean => {
    const cps = Array.from(t)
    if (!cps.length || cps.length > 6) return false
    if (/[。；;，,、]/.test(t)) return false
    return true
  }
  const estSideOf = (r: EdgeRoute): Side => {
    const g = r.edge.from
    const t = r.edge.to
    let best = Infinity
    let bs: Side = 'right'
    for (const s of SIDE_ORDER) {
      const sc = edgeSideScore(s, t.cx - g.cx, t.cy - g.cy)
      if (sc < best) {
        best = sc
        bs = s
      }
    }
    return bs
  }
  const pendingNotes: { id: string; text: string }[] = []
  for (let ai = 0; ai < rawAnnos.length; ai++) {
    const a = rawAnnos[ai]
    const text = normalizeInline(String(a?.text ?? ''))
    if (!text) continue
    let attached = false
    if (isShortBranchText(text) && gateways.length) {
      const ab = rawBoxOf(a)
      const acx = ab.x + ab.w / 2
      const acy = ab.y + ab.h / 2
      const cands = gateways
        .map((g) => {
          const gb = rawBoxOf(g.raw)
          const d = distToBox(acx, acy, gb)
          const thresh = Math.max(140, 1.35 * Math.max(gb.w, gb.h))
          return { g, gb, d, ok: d <= thresh }
        })
        .filter((c) => c.ok)
        .sort((p, q) => p.d - q.d)
      for (const cand of cands) {
        const g = cand.g
        const outs = routes.filter((r) => r.edge.from === g && !r.labelText)
        if (!outs.length) continue
        const gcx = cand.gb.x + cand.gb.w / 2
        const gcy = cand.gb.y + cand.gb.h / 2
        const dx = acx - gcx
        const dy = acy - gcy
        const quadSide: Side = Math.abs(dx) >= Math.abs(dy) ? (dx >= 0 ? 'right' : 'left') : dy >= 0 ? 'bottom' : 'top'
        const dl = Math.abs(acx - cand.gb.x)
        const dr = Math.abs(cand.gb.x + cand.gb.w - acx)
        const dt = Math.abs(acy - cand.gb.y)
        const dbt = Math.abs(cand.gb.y + cand.gb.h - acy)
        const minD = Math.min(dl, dr, dt, dbt)
        const nearSide: Side = minD === dl ? 'left' : minD === dr ? 'right' : minD === dt ? 'top' : 'bottom'
        let target: EdgeRoute | null = null
        target = outs.find((r) => sideFromRaw(r.edge.raw.fromSide) === quadSide) || null
        if (!target) target = outs.find((r) => sideFromRaw(r.edge.raw.fromSide) === nearSide) || null
        if (!target) target = outs.find((r) => !sideFromRaw(r.edge.raw.fromSide) && estSideOf(r) === quadSide) || null
        if (!target) target = outs.find((r) => estSideOf(r) === quadSide) || null
        if (!target) target = outs[0]
        target.labelText = text
        target.labelSource = 'annotation'
        attached = true
        break
      }
    }
    if (!attached) pendingNotes.push({ id: String(a?.id ?? `anno-${ai}`), text })
  }
  const pillBoxes: Box[] = []
  const pillViews: BranchLabelView[] = []
  const pillNodeBoxes = nodePreps.map((n) => ({ n, nb: coreBoxOf(n) }))
  // 菱形网关按真实轮廓判定相交：胶囊可贴近斜边外侧，避免把网关旁通道整体封死
  const diamondHit = (b: Box, bb: Box): boolean => {
    const hx = bb.w / 2
    const hy = bb.h / 2
    const cx = bb.x + hx
    const cy = bb.y + hy
    const dx = b.x > cx ? b.x - cx : b.x + b.w < cx ? cx - (b.x + b.w) : 0
    const dy = b.y > cy ? b.y - cy : b.y + b.h < cy ? cy - (b.y + b.h) : 0
    return dx / hx + dy / hy < 1
  }
  const pillLabelBoxes = nodePreps.filter((n) => n.labelBox).map((n) => n.labelBox as Box)
  const sibMap = new Map<string, EdgeRoute[]>()
  for (const rt of routes) {
    const k = `${rt.edge.from.index}|${rt.fromSide}`
    const arr = sibMap.get(k)
    if (arr) arr.push(rt)
    else sibMap.set(k, [rt])
  }
  for (const rt of routes) {
    if (!rt.labelText) continue
    const res = wrapFlowText(rt.labelText, {
      maxWidth: FLOW_SIZES.pillMaxTextW,
      fontSize: FLOW_SIZES.pillFont,
      weight: 700,
      maxLines: 3,
      relaxOrphan: true,
    })
    const lw = Math.max(16, maxOf(res.widths))
    const pw = lw + FLOW_SIZES.pillPadX * 2
    const ph = res.lines.length * FLOW_SIZES.pillLineHeight + FLOW_SIZES.pillPadY * 2
    const port = rt.fromPort
    const nrm = SIDE_NORMAL[rt.fromSide]
    const gcx = rt.edge.from.cx
    const gcy = rt.edge.from.cy
    const tcx = rt.edge.to.cx
    const tcy = rt.edge.to.cy
    const cands: { x: number; y: number }[] = []
    // 胶囊贴在出口直线的侧旁：同网关同侧多条出线时，最外侧的线胶囊朝外（避免压在相邻平行线上）；
    // 单线时优先选折线转向的反侧。先沿首选侧由近及远采样，再试另一侧。
    let preferNeg: boolean
    const sibs = sibMap.get(`${rt.edge.from.index}|${rt.fromSide}`) || [rt]
    if (sibs.length > 1) {
      const latOf = (r: EdgeRoute) => (nrm.y === 0 ? r.fromPort.y : r.fromPort.x)
      const vals = sibs.map(latOf)
      const mn = Math.min(...vals)
      const mx = Math.max(...vals)
      const my = latOf(rt)
      if (mx > mn && Math.abs(my - mn) < 0.01) preferNeg = true
      else if (mx > mn && Math.abs(my - mx) < 0.01) preferNeg = false
      else preferNeg = nrm.y === 0 ? tcy >= gcy : tcx >= gcx
    } else {
      preferNeg = nrm.y === 0 ? tcy >= gcy : tcx >= gcx
    }
    const negCands: { x: number; y: number }[] = []
    const posCands: { x: number; y: number }[] = []
    for (const d of [10, 22, 38, 58, 82]) {
      if (nrm.y === 0) {
        const ax = port.x + nrm.x * d
        const x = nrm.x > 0 ? ax : ax - pw
        negCands.push({ x, y: port.y - 4 - ph })
        posCands.push({ x, y: port.y + 4 })
      } else {
        const ay = port.y + nrm.y * d
        const y = nrm.y > 0 ? ay : ay - ph
        negCands.push({ x: port.x - 4 - pw, y })
        posCands.push({ x: port.x + 4, y })
      }
    }
    cands.push(...(preferNeg ? negCands : posCands), ...(preferNeg ? posCands : negCands))
    const foreignPts: Pt[] = []
    for (const r2 of routes) {
      if (r2 === rt) continue
      foreignPts.push(r2.fromPort, r2.toPort, r2.fromStub, r2.toStub)
    }
    let best = { ...cands[0], score: Infinity }
    for (let ci = 0; ci < cands.length; ci++) {
      const box: Box = { x: cands[ci].x, y: cands[ci].y, w: pw, h: ph }
      let score = ci * 40
      const probe = inflateBox(box, 1)
      for (const { n, nb } of pillNodeBoxes) {
        if (n.kind === 'gateway' ? diamondHit(probe, nb) : boxesOverlap(probe, nb, 0)) score += 1000
      }
      for (const lb of pillLabelBoxes) if (boxesOverlap(probe, lb, 0)) score += 1000
      for (const pb of pillBoxes) if (boxesOverlap(probe, pb, 0)) score += 1000
      // 胶囊不得压住其他连线的端口/引出桩位（否则会堵住他线进出该侧的通道）
      for (const fp of foreignPts) {
        if (fp.x > box.x - 6 && fp.x < box.x + box.w + 6 && fp.y > box.y - 6 && fp.y < box.y + box.h + 6) {
          score += 600
          break
        }
      }
      // 胶囊不得盖住自身箭头的落点桩/目标端口（否则会封死自己的汇入通道）
      for (const own of [rt.toStub, rt.toPort]) {
        if (own.x > box.x - 6 && own.x < box.x + box.w + 6 && own.y > box.y - 6 && own.y < box.y + box.h + 6) {
          score += 800
          break
        }
      }
      if (box.x < headerColW + 4) score += 5000
      if (box.x + box.w > tableW - 6) score += 5000
      if (box.y < 4) score += 5000
      if (box.y + box.h > tableH - 4) score += 5000
      if (score < best.score) best = { ...cands[ci], score }
    }
    const px = round2(best.x)
    const py = round2(best.y)
    const box: Box = { x: px, y: py, w: pw, h: ph }
    pillBoxes.push(box)
    const cx = px + pw / 2
    const cy = py + ph / 2
    const view: BranchLabelView = {
      edgeId: rt.edge.key,
      text: rt.labelText,
      source: rt.labelSource || 'annotation',
      x: px,
      y: py,
      w: pw,
      h: ph,
      cx,
      cy,
      lines: res.lines,
      fontSize: FLOW_SIZES.pillFont,
      lineHeight: FLOW_SIZES.pillLineHeight,
      firstLineY: round2(cy - ((res.lines.length - 1) * FLOW_SIZES.pillLineHeight) / 2 + FLOW_SIZES.pillFont * 0.35),
    }
    pillViews.push(view)
    rt.pill = view
  }

  /* ---------- 7) 正交网格 A* 路由（端口/通道分离/交叉代价/外环通道） ---------- */
  const laneBorders: number[] = []
  for (let i = 1; i < laneCount; i++) laneBorders.push(lanePreps[i].y)
  const rx0 = Math.max(0, Math.ceil((headerColW + LANE_KEEPOUT + 2) / CELL) * CELL)
  const rx1 = tableW - FRAME_KEEPOUT
  const ry0 = FRAME_KEEPOUT
  const ry1 = tableH - FRAME_KEEPOUT
  const gxMax = tableW + OUTER_CHANNEL
  const gyMin = -OUTER_CHANNEL
  const cols = Math.floor(gxMax / CELL) + 1
  const rows = Math.floor((ry1 - gyMin) / CELL) + 1
  const staticBlocked = new Uint8Array(cols * rows)
  for (let r = 0; r < rows; r++) {
    const y = gyMin + r * CELL
    for (let c = 0; c < cols; c++) {
      const x = c * CELL
      const allowed = x >= rx0 && x <= gxMax && y >= gyMin && y <= ry1
      if (!allowed) staticBlocked[r * cols + c] = 1
    }
  }
  const markStaticBox = (box: Box, inflate: number) => {
    const b = inflateBox(box, inflate)
    const c0 = Math.max(0, Math.ceil(b.x / CELL))
    const c1 = Math.min(cols - 1, Math.floor((b.x + b.w) / CELL))
    const r0 = Math.max(0, Math.ceil((b.y - gyMin) / CELL))
    const r1 = Math.min(rows - 1, Math.floor((b.y + b.h - gyMin) / CELL))
    for (let r = r0; r <= r1; r++) for (let c = c0; c <= c1; c++) staticBlocked[r * cols + c] = 1
  }
  for (const n of nodePreps) {
    markStaticBox(coreBoxOf(n), NODE_HALO)
    if (n.labelBox) markStaticBox(n.labelBox, TEXT_HALO)
  }
  const HBlocked = new Uint8Array(rows)
  for (let r = 0; r < rows; r++) {
    const y = gyMin + r * CELL
    if (y > gyMin && y < ry0) {
      HBlocked[r] = 1
      continue
    }
    for (const border of laneBorders) {
      if (Math.abs(y - border) < LANE_KEEPOUT) {
        HBlocked[r] = 1
        break
      }
    }
  }
  const VBlocked = new Uint8Array(cols)
  for (let c = 0; c < cols; c++) {
    const x = c * CELL
    if (x > rx1 && x < gxMax) VBlocked[c] = 1
  }
  const occH = new Uint8Array(cols * rows)
  const occV = new Uint8Array(cols * rows)
  // 各连线的端口引出/汇入短桩格位：其他连线不得占用（避免后路由连线截断先路由连线的端口通道）
  const stubReserved = new Int32Array(cols * rows).fill(-1)
  routes.forEach((r) => {
    const stubs: { p: Pt; side: Side; dist: number }[] = [
      { p: r.fromStub, side: r.fromSide, dist: Math.abs(r.fromStub.x - r.fromPort.x) + Math.abs(r.fromStub.y - r.fromPort.y) },
      { p: r.toStub, side: r.toSide, dist: Math.abs(r.toStub.x - r.toPort.x) + Math.abs(r.toStub.y - r.toPort.y) },
    ]
    for (const { p, side, dist } of stubs) {
      const nrm = SIDE_NORMAL[side]
      const back = Math.max(1, Math.round(dist / CELL))
      // 端口→桩位段及其外侧 2 格均属专属出入通道：任何他线穿越都会与端口段相交，提前预留
      for (let k = -back; k <= 2; k++) {
        const cc = Math.round((p.x + nrm.x * CELL * k) / CELL)
        const rr = Math.round((p.y + nrm.y * CELL * k - gyMin) / CELL)
        if (cc < 0 || cc >= cols || rr < 0 || rr >= rows) continue
        const idx = rr * cols + cc
        stubReserved[idx] = stubReserved[idx] === -1 || stubReserved[idx] === r.order ? r.order : -2
      }
    }
  })
  // 分支标签胶囊占位：keepout 区（文字外扩 TEXT_HALO）对非所属连线生效，核心区连所属连线也不得穿越
  const pillBlocked = new Int32Array(cols * rows).fill(-1)
  const pillCore = new Uint8Array(cols * rows)
  for (const rt of routes) {
    if (!rt.pill) continue
    const pb: Box = { x: rt.pill.x, y: rt.pill.y, w: rt.pill.w, h: rt.pill.h }
    const keep = inflateBox(pb, TEXT_HALO)
    const kc0 = Math.max(0, Math.ceil(keep.x / CELL))
    const kc1 = Math.min(cols - 1, Math.floor((keep.x + keep.w) / CELL))
    const kr0 = Math.max(0, Math.ceil((keep.y - gyMin) / CELL))
    const kr1 = Math.min(rows - 1, Math.floor((keep.y + keep.h - gyMin) / CELL))
    for (let r = kr0; r <= kr1; r++) {
      for (let c = kc0; c <= kc1; c++) {
        const idx = r * cols + c
        if (pillBlocked[idx] === -1) pillBlocked[idx] = rt.order
      }
    }
    const core = inflateBox(pb, 1)
    const cc0 = Math.max(0, Math.ceil(core.x / CELL))
    const cc1 = Math.min(cols - 1, Math.floor((core.x + core.w) / CELL))
    const cr0 = Math.max(0, Math.ceil((core.y - gyMin) / CELL))
    const cr1 = Math.min(rows - 1, Math.floor((core.y + core.h - gyMin) / CELL))
    for (let r = cr0; r <= cr1; r++) {
      for (let c = cc0; c <= cc1; c++) pillCore[r * cols + c] = 1
    }
  }
  const dirsDx = [1, 0, -1, 0]
  const dirsDy = [0, 1, 0, -1]
  const dirOfSide = (side: Side): number => (side === 'right' ? 0 : side === 'bottom' ? 1 : side === 'left' ? 2 : 3)
  // 净空代价场：节点/标签等静态障碍、泳道边界禁行带附近逐格加价，
  // 让等长等弯的候选路径里优先选远离障碍与泳道线的通道，避免擦着下一个节点或贴着泳道边界拐弯
  const CLEAR_R = 3
  const CLEAR_P = 400
  // 泳道边界只在禁行带外再让 1~2 行轻微加价（保持端口桩位所在行可自由横移）
  const BR_R = 3
  const BR_P = 200
  const clearDist = new Uint8Array(cols * rows).fill(99)
  {
    const q: number[] = []
    for (let idx = 0; idx < cols * rows; idx++) {
      if (staticBlocked[idx]) {
        clearDist[idx] = 0
        q.push(idx)
      }
    }
    for (let qi = 0; qi < q.length; qi++) {
      const idx = q[qi]
      const d = clearDist[idx]
      if (d >= CLEAR_R) continue
      const c = idx % cols
      const r = (idx - c) / cols
      for (let k = 0; k < 4; k++) {
        const nc = c + dirsDx[k]
        const nr = r + dirsDy[k]
        if (nc < 0 || nc >= cols || nr < 0 || nr >= rows) continue
        const nIdx = nr * cols + nc
        if (clearDist[nIdx] > d + 1) {
          clearDist[nIdx] = d + 1
          q.push(nIdx)
        }
      }
    }
  }
  // 每个网格行到最近“禁横移行”（泳道边界/上外环带）的行距，用于约束横线段远离泳道线
  const borderClear = new Uint8Array(rows).fill(99)
  for (let r = 0; r < rows; r++) {
    if (HBlocked[r]) borderClear[r] = 0
    else if (r > 0) borderClear[r] = Math.min(borderClear[r], borderClear[r - 1] + 1)
  }
  for (let r = rows - 2; r >= 0; r--) borderClear[r] = Math.min(borderClear[r], borderClear[r + 1] + 1)
  const nStates = cols * rows * 4
  const gScore = new Float64Array(nStates)
  const parent = new Int32Array(nStates)
  const INF = 1e9
  const heapF: number[] = []
  const heapH: number[] = []
  const heapS: number[] = []
  // 同 f 时优先扩展 h 更大（更靠近起点）的状态：等长路径中贴着起点侧选最内侧通道，1:N 扇面自然嵌套不交叉
  const heapLess = (i: number, j: number): boolean => heapF[i] < heapF[j] || (heapF[i] === heapF[j] && heapH[i] > heapH[j])
  const heapPush = (f: number, h: number, s: number) => {
    let i = heapF.length
    heapF.push(f)
    heapH.push(h)
    heapS.push(s)
    while (i > 0) {
      const p = (i - 1) >> 1
      if (!heapLess(i, p)) break
      let tf = heapF[p]; heapF[p] = heapF[i]; heapF[i] = tf
      let th = heapH[p]; heapH[p] = heapH[i]; heapH[i] = th
      let ts = heapS[p]; heapS[p] = heapS[i]; heapS[i] = ts
      i = p
    }
  }
  const heapPop = (): number => {
    const top = heapS[0]
    const lastF = heapF.pop()!
    const lastH = heapH.pop()!
    const lastS = heapS.pop()!
    if (heapF.length) {
      heapF[0] = lastF
      heapH[0] = lastH
      heapS[0] = lastS
      let i = 0
      const n = heapF.length
      for (;;) {
        const l = i * 2 + 1
        const rr = l + 1
        let m = i
        if (l < n && heapLess(l, m)) m = l
        if (rr < n && heapLess(rr, m)) m = rr
        if (m === i) break
        let tf = heapF[m]; heapF[m] = heapF[i]; heapF[i] = tf
        let th = heapH[m]; heapH[m] = heapH[i]; heapH[i] = th
        let ts = heapS[m]; heapS[m] = heapS[i]; heapS[i] = ts
        i = m
      }
    }
    return top
  }
  const routeGrid = (rt: EdgeRoute, allowReserved: boolean): Pt[] | null => {
    const COST_CELL = 1000
    const ownIdx = rt.order
    const sC = Math.round(rt.fromStub.x / CELL)
    const sR = Math.round((rt.fromStub.y - gyMin) / CELL)
    const tC = Math.round(rt.toStub.x / CELL)
    const tR = Math.round((rt.toStub.y - gyMin) / CELL)
    if (sC < 0 || sC >= cols || sR < 0 || sR >= rows || tC < 0 || tC >= cols || tR < 0 || tR >= rows) return null
    const sIdx = sR * cols + sC
    const tIdx = tR * cols + tC
    if (staticBlocked[sIdx] || staticBlocked[tIdx]) return null
    const depart = dirOfSide(rt.fromSide)
    const arrive = (dirOfSide(rt.toSide) + 2) & 3
    gScore.fill(INF)
    heapF.length = 0
    heapH.length = 0
    heapS.length = 0
    const startState = sIdx * 4 + depart
    gScore[startState] = 0
    parent[startState] = -1
    const startH = (Math.abs(sC - tC) + Math.abs(sR - tR)) * COST_CELL
    heapPush(startH, startH, startState)
    let bestGoal = INF
    let bestState = -1
    let pops = 0
    while (heapF.length) {
      const f = heapF[0]
      const state = heapPop()
      if (f >= bestGoal) break
      pops++
      if (pops > 800000) return null
      const g = gScore[state]
      const cell = state >> 2
      const dir = state & 3
      if (cell === tIdx) {
        if (dir !== ((arrive + 2) & 3)) {
          const total = g + (dir === arrive ? 0 : TURN_COST * COST_CELL)
          if (total < bestGoal) {
            bestGoal = total
            bestState = state
          }
        }
        continue
      }
      const c = cell % cols
      const r = (cell - c) / cols
      for (let nd = 0; nd < 4; nd++) {
        if (nd === ((dir + 2) & 3)) continue
        const nc = c + dirsDx[nd]
        const nr = r + dirsDy[nd]
        if (nc < 0 || nc >= cols || nr < 0 || nr >= rows) continue
        const nIdx = nr * cols + nc
        if (staticBlocked[nIdx]) continue
        let resvCost = 0
        const exempt = nIdx === tIdx || nIdx === sIdx
        const resv = stubReserved[nIdx]
        if (resv !== -1 && resv !== ownIdx && !exempt) {
          if (!allowReserved) continue
          resvCost += 90 * COST_CELL
        }
        const pOwner = pillBlocked[nIdx]
        if (pOwner !== -1 && pOwner !== ownIdx && !exempt) {
          if (!allowReserved) continue
          resvCost += 80 * COST_CELL
        }
        if (pillCore[nIdx] && pOwner === ownIdx && !exempt) continue
        let cost = COST_CELL + resvCost
        if (nd !== dir) cost += TURN_COST * COST_CELL
        const cd = clearDist[nIdx]
        if (cd < CLEAR_R) cost += (CLEAR_R - cd) * CLEAR_P
        if (dirsDx[nd] !== 0) {
          const bd = borderClear[nr]
          if (bd < BR_R) cost += (BR_R - bd) * BR_P
          if (HBlocked[r]) continue
          if (occH[nIdx]) continue
          if (occV[nIdx]) cost += CROSS_COST * COST_CELL
        } else {
          if (VBlocked[c]) continue
          if (occV[nIdx]) continue
          if (occH[nIdx]) cost += CROSS_COST * COST_CELL
          // 竖线段优先贴出发点所在列（偏移越小越省）：1:N 扇面中最长边先占最内侧通道，兄弟边依次外扩，天然嵌套不交叉
          cost += Math.min(Math.abs(nc - sC), 6)
        }
        const ng = g + cost
        const nState = nIdx * 4 + nd
        if (ng < gScore[nState]) {
          gScore[nState] = ng
          parent[nState] = state
          const nh = (Math.abs(nc - tC) + Math.abs(nr - tR)) * COST_CELL
          heapPush(ng + nh, nh, nState)
        }
      }
    }
    if (bestState < 0) return null
    const cellsPath: number[] = []
    let st = bestState
    while (st >= 0) {
      cellsPath.push(st >> 2)
      st = parent[st]
    }
    cellsPath.reverse()
    const raw: Pt[] = [{ x: rt.fromPort.x, y: rt.fromPort.y }]
    for (const idx of cellsPath) {
      const cc = idx % cols
      const rr = (idx - cc) / cols
      raw.push({ x: cc * CELL, y: gyMin + rr * CELL })
    }
    raw.push({ x: rt.toPort.x, y: rt.toPort.y })
    return simplifyOrtho(raw)
  }
  const fallbackPolyline = (rt: EdgeRoute): Pt[] => {
    const s = rt.fromStub
    const t = rt.toStub
    return simplifyOrtho([rt.fromPort, s, { x: s.x, y: t.y }, t, rt.toPort])
  }
  const markOcc = (pts: Pt[]) => {
    for (let i = 0; i < pts.length - 1; i++) {
      const a = pts[i]
      const b = pts[i + 1]
      if (Math.abs(a.y - b.y) < 0.01) {
        const r = Math.round((a.y - gyMin) / CELL)
        const ca = Math.round(a.x / CELL)
        const cb = Math.round(b.x / CELL)
        const c0 = Math.min(ca, cb)
        const c1 = Math.max(ca, cb)
        for (let rr2 = r - 1; rr2 <= r + 1; rr2++) {
          if (rr2 < 0 || rr2 >= rows) continue
          for (let c = Math.max(0, c0); c <= Math.min(cols - 1, c1); c++) occH[rr2 * cols + c] = 1
        }
      } else {
        const c = Math.round(a.x / CELL)
        const ra = Math.round((a.y - gyMin) / CELL)
        const rb = Math.round((b.y - gyMin) / CELL)
        const r0 = Math.min(ra, rb)
        const r1 = Math.max(ra, rb)
        for (let cc2 = c - 1; cc2 <= c + 1; cc2++) {
          if (cc2 < 0 || cc2 >= cols) continue
          for (let r = Math.max(0, r0); r <= Math.min(rows - 1, r1); r++) occV[r * cols + cc2] = 1
        }
      }
    }
  }
  const sortedRoutes = routes.slice().sort((a, b) => a.order - b.order)
  for (const rt of sortedRoutes) {
    let pts: Pt[] | null = null
    try {
      pts = routeGrid(rt, false)
      if (!pts) pts = routeGrid(rt, true)
    } catch {
      pts = null
    }
    if (pts && pts.length >= 2) {
      rt.pts = pts
      rt.routed = true
      markOcc(pts)
    } else {
      rt.pts = fallbackPolyline(rt)
      rt.routed = false
    }
    rt.bends = Math.max(0, rt.pts.length - 2)
    rt.hopsBySeg = rt.pts.slice(0, -1).map(() => [])
  }

  /* ---------- 7a) 端部微阶梯吸附：端口/桩位对齐到导线通道，消除端口前 8px 小折 ---------- */
  const sideUseCount = new Map<string, number>()
  for (const r of routes) {
    for (const k of [`${r.edge.from.index}:${r.fromSide}`, `${r.edge.to.index}:${r.toSide}`]) {
      sideUseCount.set(k, (sideUseCount.get(k) || 0) + 1)
    }
  }
  const segsInterfere = (a: Pt, b: Pt, c: Pt, d: Pt): boolean => {
    const ha = Math.abs(a.y - b.y) < 0.01
    const hc = Math.abs(c.y - d.y) < 0.01
    if (ha === hc) {
      if (ha) {
        if (Math.abs(a.y - c.y) > 0.5) return false
        return Math.min(Math.max(a.x, b.x), Math.max(c.x, d.x)) >= Math.max(Math.min(a.x, b.x), Math.min(c.x, d.x)) - 0.5
      }
      if (Math.abs(a.x - c.x) > 0.5) return false
      return Math.min(Math.max(a.y, b.y), Math.max(c.y, d.y)) >= Math.max(Math.min(a.y, b.y), Math.min(c.y, d.y)) - 0.5
    }
    const h = ha ? [a, b] : [c, d]
    const v = ha ? [c, d] : [a, b]
    const hx0 = Math.min(h[0].x, h[1].x)
    const hx1 = Math.max(h[0].x, h[1].x)
    const vy0 = Math.min(v[0].y, v[1].y)
    const vy1 = Math.max(v[0].y, v[1].y)
    return v[0].x >= hx0 - 0.5 && v[0].x <= hx1 + 0.5 && h[0].y >= vy0 - 0.5 && h[0].y <= vy1 + 0.5
  }
  const snapSegFree = (rt: EdgeRoute, a: Pt, b: Pt, selfNode: NodePrep): boolean => {
    for (const n of nodePreps) {
      if (n === selfNode) continue
      if (segRectHit(a, b, inflateBox(coreBoxOf(n), NODE_HALO - 2), 0)) return false
      if (n.labelBox && segRectHit(a, b, inflateBox(n.labelBox, TEXT_HALO - 2), 0)) return false
    }
    for (const pv of pillViews) {
      if (segRectHit(a, b, { x: pv.x, y: pv.y, w: pv.w, h: pv.h }, TEXT_HALO - 2)) return false
    }
    for (const other of routes) {
      if (other === rt) continue
      for (let si = 0; si < other.pts.length - 1; si++) {
        if (segsInterfere(a, b, other.pts[si], other.pts[si + 1])) return false
      }
    }
    if (Math.abs(a.y - b.y) < 0.01) {
      for (const border of laneBorders) if (Math.abs(a.y - border) < LANE_KEEPOUT - 0.5) return false
    }
    return true
  }
  const snapEnd = (rt: EdgeRoute, end: 'from' | 'to') => {
    if (!rt.routed) return
    const node = end === 'from' ? rt.edge.from : rt.edge.to
    const side = end === 'from' ? rt.fromSide : rt.toSide
    if ((sideUseCount.get(`${node.index}:${side}`) || 0) !== 1) return
    const pts = rt.pts
    const n = pts.length
    if (n < 4) return
    const nrm = SIDE_NORMAL[side]
    const port = end === 'from' ? pts[0] : pts[n - 1]
    const p1 = end === 'from' ? pts[1] : pts[n - 2]
    const p2 = end === 'from' ? pts[2] : pts[n - 3]
    const v1x = p1.x - port.x
    const v1y = p1.y - port.y
    const v2x = p2.x - p1.x
    const v2y = p2.y - p1.y
    // 第 1 段须沿法向引出/汇入，第 2 段为垂直于法向的短折（<12px）
    if (Math.abs(v1x * nrm.x + v1y * nrm.y) < 0.01) return
    if (Math.abs(v1x * nrm.y - v1y * nrm.x) > 0.01) return
    if (Math.abs(v2x * nrm.x + v2y * nrm.y) > 0.01) return
    if (Math.abs(v2x * nrm.y - v2y * nrm.x) < 0.01) return
    const shortLen = Math.abs(v2x) + Math.abs(v2y)
    if (shortLen < 0.5 || shortLen >= 12) return
    const horizontalSide = side === 'left' || side === 'right'
    const center = horizontalSide ? node.cy : node.cx
    const span = horizontalSide ? node.h : node.w
    const newPort: Pt = horizontalSide ? { x: port.x, y: p2.y } : { x: p2.x, y: port.y }
    const newPerp = horizontalSide ? newPort.y : newPort.x
    if (Math.abs(newPerp - center) > span / 2 - 12 + 0.01) return
    const anchor = p2
    if (!snapSegFree(rt, newPort, anchor, node)) return
    const np: Pt[] = end === 'from' ? [newPort, ...pts.slice(2)] : [...pts.slice(0, n - 2), newPort]
    rt.pts = simplifyOrtho(np)
    rt.bends = Math.max(0, rt.pts.length - 2)
    rt.hopsBySeg = rt.pts.slice(0, -1).map(() => [])
    if (end === 'from') {
      rt.fromPerp = newPerp
      rt.fromPort = newPort
      rt.fromStub = { x: newPort.x + nrm.x * STUB, y: newPort.y + nrm.y * STUB }
    } else {
      rt.toPerp = newPerp
      rt.toPort = newPort
      rt.toStub = { x: newPort.x + nrm.x * STUB, y: newPort.y + nrm.y * STUB }
    }
  }
  for (const rt of sortedRoutes) {
    snapEnd(rt, 'to')
    snapEnd(rt, 'from')
  }

  /* ---------- 7b) 短折吸收：消除端口前两段连续 <12px 的 1 格微阶梯 ---------- */
  const segHitsSeg = (a: Pt, b: Pt, c: Pt, d: Pt): boolean => {
    const ha = Math.abs(a.y - b.y) < 0.01
    const hc = Math.abs(c.y - d.y) < 0.01
    if (ha !== hc) return false
    if (ha) {
      if (Math.abs(a.y - c.y) > 0.5) return false
      const lo = Math.max(Math.min(a.x, b.x), Math.min(c.x, d.x))
      const hi = Math.min(Math.max(a.x, b.x), Math.max(c.x, d.x))
      return hi - lo > 0.5
    }
    if (Math.abs(a.x - c.x) > 0.5) return false
    const lo = Math.max(Math.min(a.y, b.y), Math.min(c.y, d.y))
    const hi = Math.min(Math.max(a.y, b.y), Math.max(c.y, d.y))
    return hi - lo > 0.5
  }
  const jogSegFree = (rt: EdgeRoute, a: Pt, b: Pt): boolean => {
    const atTo = (p: Pt) => Math.abs(p.x - rt.toPort.x) < 0.01 && Math.abs(p.y - rt.toPort.y) < 0.01
    const atFrom = (p: Pt) => Math.abs(p.x - rt.fromPort.x) < 0.01 && Math.abs(p.y - rt.fromPort.y) < 0.01
    const toEnd = atTo(b) || atTo(a)
    const fromEnd = atFrom(b) || atFrom(a)
    for (const n of nodePreps) {
      if (toEnd && n === rt.edge.to) continue
      if (fromEnd && n === rt.edge.from) continue
      if (segRectHit(a, b, inflateBox(coreBoxOf(n), NODE_HALO - 2), 0)) return false
      if (n.labelBox && segRectHit(a, b, inflateBox(n.labelBox, TEXT_HALO - 2), 0)) return false
    }
    for (const pv of pillViews) {
      if (segRectHit(a, b, { x: pv.x, y: pv.y, w: pv.w, h: pv.h }, TEXT_HALO - 2)) return false
    }
    if (Math.abs(a.y - b.y) < 0.01) {
      for (const border of laneBorders) if (Math.abs(a.y - border) < LANE_KEEPOUT - 0.5) return false
    }
    for (const other of routes) {
      if (other === rt) continue
      for (let si = 0; si < other.pts.length - 1; si++) {
        const c = other.pts[si]
        const d = other.pts[si + 1]
        if (segHitsSeg(a, b, c, d)) return false
        // 平行贴近同样不允许（≥8px 间距）
        const hb = Math.abs(a.y - b.y) < 0.01
        const hd = Math.abs(c.y - d.y) < 0.01
        if (hb === hd) {
          if (hb && Math.abs(a.y - c.y) < 8) {
            const lo = Math.max(Math.min(a.x, b.x), Math.min(c.x, d.x))
            const hi = Math.min(Math.max(a.x, b.x), Math.max(c.x, d.x))
            if (hi - lo > 0.5) return false
          } else if (!hb && Math.abs(a.x - c.x) < 8) {
            const lo = Math.max(Math.min(a.y, b.y), Math.min(c.y, d.y))
            const hi = Math.min(Math.max(a.y, b.y), Math.max(c.y, d.y))
            if (hi - lo > 0.5) return false
          }
        }
      }
    }
    return true
  }
  for (const rt of routes) {
    if (!rt.routed) continue
    let guard = 0
    let changed = true
    while (changed && guard++ < 8) {
      changed = false
      const pts = rt.pts
      for (let i = 1; i < pts.length - 3; i++) {
        const prev = pts[i - 1]
        const a = pts[i]
        const b = pts[i + 1]
        const c = pts[i + 2]
        const next = pts[i + 3]
        const l1 = Math.abs(b.x - a.x) + Math.abs(b.y - a.y)
        const l2 = Math.abs(c.x - b.x) + Math.abs(c.y - b.y)
        if (l1 < 0.01 || l2 < 0.01 || l1 >= 12 || l2 >= 12) continue
        const inH = Math.abs(prev.y - a.y) < 0.01
        const outH = Math.abs(next.y - c.y) < 0.01
        if (inH === outH) continue
        const corner: Pt = inH ? { x: c.x, y: a.y } : { x: a.x, y: c.y }
        if (!jogSegFree(rt, a, corner) || !jogSegFree(rt, corner, next)) continue
        const np: Pt[] = []
        for (let k = 0; k < i; k++) np.push(pts[k])
        np.push(corner, next)
        for (let k = i + 4; k < pts.length; k++) np.push(pts[k])
        rt.pts = simplifyOrtho(np)
        rt.bends = Math.max(0, rt.pts.length - 2)
        changed = true
        break
      }
    }
    rt.hopsBySeg = rt.pts.slice(0, -1).map(() => [])
  }

  // 手动路径：自由/结构化编辑中拖拉折线段得到的正交折线，直接替换自动走线结果
  for (const rt of routes) {
    const me = edgeManualOf(rt.edge)
    if (!me || !Array.isArray(me.points) || me.points.length < 2) continue
    const rawPts = me.points.filter((p) => p && isNum(p.x) && isNum(p.y))
    if (rawPts.length < 2) continue
    const pts = simplifyOrtho(rawPts.map((p) => ({ x: p.x, y: p.y })))
    const dEnd = (a: Pt, b: Pt) => Math.hypot(a.x - b.x, a.y - b.y)
    // 节点移动导致端点脱离端口 → 放弃手工路径，回退自动走线
    if (dEnd(pts[0], rt.fromPort) > 1.5 || dEnd(pts[pts.length - 1], rt.toPort) > 1.5) continue
    rt.pts = pts
    rt.fromPort = pts[0]
    rt.toPort = pts[pts.length - 1]
    rt.bends = Math.max(0, pts.length - 2)
    rt.hopsBySeg = pts.slice(0, -1).map(() => [])
    rt.routed = true
  }

  /* ---------- 8) 交叉检测 + 跨线弧（hop）+ 路径绘制 ---------- */
  interface Crossing {
    x: number
    y: number
    hEdge: number
    hSeg: number
    vEdge: number
    vSeg: number
  }
  const crossings: Crossing[] = []
  for (let i = 0; i < routes.length; i++) {
    const ri = routes[i]
    for (let j = i + 1; j < routes.length; j++) {
      const rj = routes[j]
      for (let si = 0; si < ri.pts.length - 1; si++) {
        const a1 = ri.pts[si]
        const b1 = ri.pts[si + 1]
        const hi = Math.abs(a1.y - b1.y) < 0.01
        for (let sj = 0; sj < rj.pts.length - 1; sj++) {
          const a2 = rj.pts[sj]
          const b2 = rj.pts[sj + 1]
          const hj = Math.abs(a2.y - b2.y) < 0.01
          if (hi === hj) continue
          const hA = hi ? a1 : a2
          const hB = hi ? b1 : b2
          const vA = hi ? a2 : a1
          const vB = hi ? b2 : b1
          const x = vA.x
          const y = hA.y
          const hx0 = Math.min(hA.x, hB.x)
          const hx1 = Math.max(hA.x, hB.x)
          const vy0 = Math.min(vA.y, vB.y)
          const vy1 = Math.max(vA.y, vB.y)
          if (x > hx0 + 0.6 && x < hx1 - 0.6 && y > vy0 + 0.6 && y < vy1 - 0.6) {
            crossings.push({ x, y, hEdge: hi ? i : j, hSeg: hi ? si : sj, vEdge: hi ? j : i, vSeg: hi ? sj : si })
          }
        }
      }
    }
  }
  let hoppedCrossings = 0
  const tryHop = (eIdx: number, sIdx: number, cx: number, cy: number): boolean => {
    const rt = routes[eIdx]
    const a = rt.pts[sIdx]
    const b = rt.pts[sIdx + 1]
    if (!a || !b) return false
    const horizontal = Math.abs(a.y - b.y) < 0.01
    const along = horizontal ? Math.abs(b.x - a.x) : Math.abs(b.y - a.y)
    const t = horizontal ? Math.abs(cx - a.x) : Math.abs(cy - a.y)
    if (t >= HOP_MARGIN && t <= along - HOP_MARGIN) {
      rt.hopsBySeg[sIdx].push({ x: cx, y: cy })
      return true
    }
    return false
  }
  for (const cx of crossings) {
    const hR = routes[cx.hEdge]
    const vR = routes[cx.vEdge]
    const laterH = hR.order > vR.order
    const first = laterH ? [cx.hEdge, cx.hSeg] : [cx.vEdge, cx.vSeg]
    const second = laterH ? [cx.vEdge, cx.vSeg] : [cx.hEdge, cx.hSeg]
    if (tryHop(first[0], first[1], cx.x, cx.y) || tryHop(second[0], second[1], cx.x, cx.y)) hoppedCrossings++
  }

  /* ---------- 9) 备注面板（原图注释）+ 图例 ---------- */
  const noteViews: FlowNoteView[] = []
  let notesBox: Box | null = null
  let notesTitle: { x: number; y: number; text: string } | null = null
  if (pendingNotes.length) {
    const panelX = Math.max(0, contentLeft - 10)
    const panelW = Math.max(280, tableW - panelX - 10)
    const panelY = tableH + 14
    const chipX = panelX + 10
    const chipW = panelW - 20
    let y = panelY + 30
    notesTitle = { x: panelX + 12, y: panelY + 20, text: '原图注释' }
    for (const n of pendingNotes) {
      const res = wrapFlowText(n.text, {
        maxWidth: chipW - 24,
        fontSize: FLOW_SIZES.noteFont,
        weight: 400,
        maxLines: 6,
        relaxOrphan: true,
      })
      const lh = FLOW_SIZES.noteLineHeight
      const h = res.lines.length * lh + 14
      noteViews.push({
        id: n.id,
        text: n.text,
        x: chipX,
        y,
        w: chipW,
        h,
        lines: res.lines,
        fontSize: FLOW_SIZES.noteFont,
        lineHeight: lh,
        firstLineY: round2(y + 7 + lh / 2 + FLOW_SIZES.noteFont * 0.35),
        textX: chipX + 12,
      })
      y += h + 6
    }
    notesBox = { x: panelX, y: panelY, w: panelW, h: y - 6 + 8 - panelY }
  }
  const kindsPresent = new Set(nodePreps.map((n) => n.kind))
  const legendDefs: { key: FlowLegendItem['key']; label: string; show: boolean }[] = [
    { key: 'start', label: '起点事件', show: kindsPresent.has('start') },
    { key: 'end', label: '终点事件', show: kindsPresent.has('end') },
    { key: 'task', label: '任务活动', show: kindsPresent.has('task') },
    { key: 'gateway', label: '判断网关', show: kindsPresent.has('gateway') },
    { key: 'edge', label: '流程流向', show: routes.length > 0 },
  ]
  const legendY = notesBox ? notesBox.y + notesBox.h + 18 : tableH + 22
  const legendH = 22
  const legendItems: FlowLegendItem[] = []
  let legendCursor = contentLeft
  for (const def of legendDefs) {
    if (!def.show) continue
    const tw = measureFlowText(def.label, FLOW_SIZES.legendFont, 500)
    legendItems.push({ key: def.key, label: def.label, x: legendCursor, textX: legendCursor + 32, textW: tw })
    legendCursor += 32 + tw + 20
  }
  const legend: FlowLegendView = {
    x: contentLeft,
    y: legendY,
    h: legendH,
    items: legendItems,
    width: Math.max(0, legendCursor - 20 - contentLeft),
  }
  /* ---------- 10) 视图对象 ---------- */
  const laneViews: FlowLaneView[] = lanePreps.map((l, i) => ({
    id: l.id,
    name: l.name,
    order: i,
    x: 0,
    y: l.y,
    w: tableW,
    h: l.h,
    fill: l.fill,
    lines: l.lines,
    lineWidths: l.lineWidths,
    fontSize: l.fontSize,
    lineHeight: l.lineHeight,
    textX: headerColW / 2,
    firstLineY: round2(l.cy - ((l.lines.length - 1) * l.lineHeight) / 2 + l.fontSize * 0.35),
    headerW: headerColW,
    rawLane: l.raw,
  }))
  const nodeViews: FlowNodeView[] = nodePreps.map((n) => {
    const isEvent = n.kind === 'start' || n.kind === 'end' || n.kind === 'event'
    let fill: string = FLOW_TOKENS.taskFill
    let stroke: string = FLOW_TOKENS.taskStroke
    let strokeWidth: number = FLOW_TOKENS.taskStrokeWidth
    let textFill: string = FLOW_TOKENS.taskText
    if (n.kind === 'gateway') {
      fill = FLOW_TOKENS.gatewayFill
      stroke = FLOW_TOKENS.gatewayStroke
      strokeWidth = FLOW_TOKENS.gatewayStrokeWidth
      textFill = FLOW_TOKENS.gatewayText
    } else if (isEvent) {
      fill = FLOW_TOKENS.eventFill
      if (n.kind === 'end') {
        stroke = FLOW_TOKENS.endStroke
        strokeWidth = FLOW_TOKENS.endStrokeWidth
      } else {
        stroke = FLOW_TOKENS.startStroke
        strokeWidth = FLOW_TOKENS.startStrokeWidth
      }
      textFill = FLOW_TOKENS.eventText
    }
    const lines = n.kind === 'task' ? n.lines : n.labelLines
    const lineWidths = n.kind === 'task' ? n.lineWidths : n.labelLineWidths
    const fontSize = n.kind === 'task' ? n.fontSize : n.labelFontSize
    const lineHeight = n.kind === 'task' ? n.lineHeight : n.labelLineHeight
    let textX = n.cx
    let textFirstY = n.cy
    if (n.kind === 'task' || n.kind === 'gateway') {
      textFirstY = lines.length ? n.cy - ((lines.length - 1) * lineHeight) / 2 + fontSize * 0.35 : n.cy
      textX = n.cx
    } else if (n.labelBox) {
      textX = n.labelBox.x + n.labelBox.w / 2
      textFirstY = lines.length
        ? n.labelBox.y + n.labelBox.h / 2 - ((lines.length - 1) * lineHeight) / 2 + fontSize * 0.35
        : n.labelBox.y + n.labelBox.h / 2
    }
    const hx = n.w / 2
    const hy = n.h / 2
    const shapePoints =
      n.kind === 'gateway'
        ? `${round2(n.cx)},${round2(n.cy - hy)} ${round2(n.cx + hx)},${round2(n.cy)} ${round2(n.cx)},${round2(n.cy + hy)} ${round2(n.cx - hx)},${round2(n.cy)}`
        : ''
    return {
      id: n.id,
      rawId: n.raw?.rawId != null ? String(n.raw.rawId) : n.raw?.id != null ? String(n.raw.id) : undefined,
      type: n.type,
      kind: n.kind,
      kindShape: n.kind === 'gateway' ? 'gateway' : isEvent ? 'ellipse' : 'rect',
      name: n.raw?.name != null ? String(n.raw.name) : n.name,
      displayName: n.name,
      x: round2(n.x),
      y: round2(n.y),
      w: round2(n.w),
      h: round2(n.h),
      cx: round2(n.cx),
      cy: round2(n.cy),
      radius: isEvent ? round2(Math.min(n.w, n.h) / 2) : FLOW_TOKENS.taskRadius,
      rounded: n.kind === 'task',
      shapePoints,
      col: n.col,
      laneIndex: n.laneIndex,
      laneId: n.laneId,
      lines,
      lineWidths,
      fontSize,
      fontWeight: 600,
      lineHeight,
      textX: round2(textX),
      textFirstY: round2(textFirstY),
      labelSide: n.kind === 'task' ? 'inside' : n.labelLines.length ? n.labelSide : 'none',
      labelBox: n.labelBox
        ? { x: round2(n.labelBox.x), y: round2(n.labelBox.y), w: round2(n.labelBox.w), h: round2(n.labelBox.h) }
        : null,
      fill,
      stroke,
      strokeWidth,
      textFill,
      dotRadius: 0,
      resolvedLane: rawLanes.length ? lanePreps[n.laneIndex].raw : null,
      rawNode: n.raw,
    }
  })
  const edgeViews: FlowEdgeView[] = routes.map((rt) => ({
    id: rt.edge.key,
    from: rt.edge.from.id,
    to: rt.edge.to.id,
    points: rt.pts,
    d: buildEdgePathD(rt.pts, rt.hopsBySeg),
    fromSide: rt.fromSide,
    toSide: rt.toSide,
    arrowStart: rt.edge.raw.arrowStart === true,
    arrowEnd: rt.edge.raw.arrowEnd !== false,
    bends: rt.bends,
    label: rt.pill,
    fromPort: rt.fromPort,
    toPort: rt.toPort,
  }))

  /* ---------- 11) 终态边界（全元素并集 bbox + 四周等距留白） ---------- */
  let minX = -0.75
  let minY = -0.75
  let maxX = tableW + 0.75
  let maxY = tableH + 0.75
  const acc = (x0: number, y0: number, x1: number, y1: number) => {
    if (x0 < minX) minX = x0
    if (y0 < minY) minY = y0
    if (x1 > maxX) maxX = x1
    if (y1 > maxY) maxY = y1
  }
  for (const n of nodeViews) {
    const sw = n.strokeWidth / 2
    acc(n.x - sw, n.y - sw, n.x + n.w + sw, n.y + n.h + sw)
    if (n.labelBox) acc(n.labelBox.x - 1, n.labelBox.y - 1, n.labelBox.x + n.labelBox.w + 1, n.labelBox.y + n.labelBox.h + 1)
  }
  for (const e of edgeViews) {
    for (const p of e.points) acc(p.x - 7, p.y - 7, p.x + 7, p.y + 7)
  }
  for (const p of pillViews) acc(p.x - 1, p.y - 1, p.x + p.w + 1, p.y + p.h + 1)
  if (notesBox) acc(notesBox.x, notesBox.y, notesBox.x + notesBox.w, notesBox.y + notesBox.h)
  if (legend.items.length) acc(legend.x, legend.y, legend.x + Math.max(legend.width, 1), legend.y + legend.h)
  const offsetX = PAD - minX
  const offsetY = PAD - minY
  const viewW = Math.ceil(maxX - minX + PAD * 2)
  const viewH = Math.ceil(maxY - minY + PAD * 2)
  const sceneOffset = `translate(${round2(offsetX)} ${round2(offsetY)})`

  /* ---------- 12) 渲染期断言与指标 ---------- */
  const layoutWarnings: string[] = []
  const routeWarnings: string[] = []
  const failedEdges: string[] = []
  for (const rt of routes) {
    if (!rt.routed) failedEdges.push(`${rt.edge.key}:${rt.edge.from.name}→${rt.edge.to.name}`)
  }
  if (failedEdges.length) routeWarnings.push(`路由失败已回退：${failedEdges.join('、')}`)
  const laneHeightsAll = laneHeights.slice()
  const sortedLaneH = laneHeightsAll.slice().sort((a, b) => a - b)
  const medianLaneH = sortedLaneH[Math.floor(sortedLaneH.length / 2)] || 0
  const laneRatio = medianLaneH > 0 ? Math.max(...laneHeightsAll) / medianLaneH : 0
  if (laneRatio > 1.6 + 1e-6) layoutWarnings.push(`泳道高度比 ${laneRatio.toFixed(2)} 超过 1.6`)
  const aspect = viewW / viewH
  if (aspect > 1.7 + 1e-6) layoutWarnings.push(`宽高比 ${aspect.toFixed(2)} 超过 1.7`)

  const nodeOverlaps: string[] = []
  for (let i = 0; i < nodeViews.length; i++) {
    for (let j = i + 1; j < nodeViews.length; j++) {
      const a = nodeViews[i]
      const b = nodeViews[j]
      if (boxesOverlap({ x: a.x, y: a.y, w: a.w, h: a.h }, { x: b.x, y: b.y, w: b.w, h: b.h }, -0.5)) {
        nodeOverlaps.push(`${a.id}×${b.id}`)
      }
    }
  }
  const textBoxes: { label: string; box: Box }[] = []
  for (const n of nodeViews) if (n.labelBox) textBoxes.push({ label: `label:${n.id}`, box: n.labelBox })
  for (const p of pillViews) textBoxes.push({ label: `pill:${p.edgeId}`, box: { x: p.x, y: p.y, w: p.w, h: p.h } })
  const textOverlaps: string[] = []
  for (let i = 0; i < textBoxes.length; i++) {
    const tb = textBoxes[i]
    for (const n of nodeViews) {
      if (tb.label === `label:${n.id}`) continue
      const nbox = { x: n.x, y: n.y, w: n.w, h: n.h }
      const hit = n.kind === 'gateway' ? diamondHit(tb.box, nbox) : boxesOverlap(tb.box, nbox, -0.5)
      if (hit) textOverlaps.push(`${tb.label}×node:${n.id}`)
    }
    for (let j = i + 1; j < textBoxes.length; j++) {
      if (boxesOverlap(tb.box, textBoxes[j].box, -0.5)) textOverlaps.push(`${tb.label}×${textBoxes[j].label}`)
    }
  }
  const orphanLines: string[] = []
  const checkOrphan = (id: string, lines: string[]) => {
    if (lines.length <= 1) return
    const last = lines[lines.length - 1].trim()
    const cps = Array.from(last.replace(/\s+/g, '')).length
    if (cps > 0 && cps <= 2) orphanLines.push(`${id}:${last}`)
  }
  for (const n of nodeViews) checkOrphan(n.id, n.lines)
  for (const l of laneViews) checkOrphan(`lane:${l.id}`, l.lines)
  for (const p of pillViews) checkOrphan(`pill:${p.edgeId}`, p.lines)
  const headerOverflow: string[] = []
  for (const l of laneViews) {
    if (!l.lines.length) continue
    const maxW = maxOf(l.lineWidths)
    const totalH = l.lines.length * l.lineHeight
    if (maxW + FLOW_SIZES.headerPadX * 2 > headerColW + 0.01) headerOverflow.push(`${l.id}:宽度`)
    if (totalH + FLOW_SIZES.headerPadY * 2 > l.h + 0.01) headerOverflow.push(`${l.id}:高度`)
    if (l.textX - maxW / 2 < -0.01 || l.textX + maxW / 2 > headerColW + 0.01) headerOverflow.push(`${l.id}:越界`)
  }
  const gatewayOverflow: string[] = []
  for (const n of nodeViews) {
    if (n.kind !== 'gateway') continue
    const maxW = maxOf(n.lineWidths)
    const textH = n.lines.length * n.lineHeight
    // 菱形内置文字：文字矩形需内接于菱形（wT/W + hT/H ≤ 1）
    if (n.w < maxW || n.h < textH || maxW / n.w + textH / n.h > 1) gatewayOverflow.push(`${n.id}:${round2(maxW / n.w + textH / n.h)}`)
  }
  const collinearOverlapPairs: string[] = []
  const shortSegments: string[] = []
  let minSegmentLength = Infinity
  for (let i = 0; i < edgeViews.length; i++) {
    const ei = edgeViews[i]
    for (let si = 0; si < ei.points.length - 1; si++) {
      const a = ei.points[si]
      const b = ei.points[si + 1]
      const len = Math.abs(b.x - a.x) + Math.abs(b.y - a.y)
      if (len > 0.01 && len < 12) shortSegments.push(`${ei.id}:${round2(len)}`)
      if (len < minSegmentLength) minSegmentLength = len
      const hi = Math.abs(a.y - b.y) < 0.01
      for (let j = i + 1; j < edgeViews.length; j++) {
        const ej = edgeViews[j]
        for (let sj = 0; sj < ej.points.length - 1; sj++) {
          const c = ej.points[sj]
          const d = ej.points[sj + 1]
          const hj = Math.abs(c.y - d.y) < 0.01
          if (hi !== hj) continue
          if (hi) {
            if (Math.abs(a.y - c.y) > 0.5) continue
            const ov = Math.min(Math.max(a.x, b.x), Math.max(c.x, d.x)) - Math.max(Math.min(a.x, b.x), Math.min(c.x, d.x))
            if (ov > 0.5) collinearOverlapPairs.push(`${ei.id}#${si}×${ej.id}#${sj}`)
          } else {
            if (Math.abs(a.x - c.x) > 0.5) continue
            const ov = Math.min(Math.max(a.y, b.y), Math.max(c.y, d.y)) - Math.max(Math.min(a.y, b.y), Math.min(c.y, d.y))
            if (ov > 0.5) collinearOverlapPairs.push(`${ei.id}#${si}×${ej.id}#${sj}`)
          }
        }
      }
    }
  }
  if (!isFinite(minSegmentLength)) minSegmentLength = 0
  const edgeTextHits: string[] = []
  for (const e of edgeViews) {
    for (let si = 0; si < e.points.length - 1; si++) {
      const a = e.points[si]
      const b = e.points[si + 1]
      for (const n of nodeViews) {
        if (n.labelBox && segRectHit(a, b, inflateBox(n.labelBox, 1), 0)) edgeTextHits.push(`${e.id}#${si}×${n.id}.label`)
      }
      for (const p of pillViews) {
        if (segRectHit(a, b, { x: p.x, y: p.y, w: p.w, h: p.h }, 0.5)) edgeTextHits.push(`${e.id}#${si}×pill:${p.edgeId}`)
      }
    }
  }
  const laneLineViolations: string[] = []
  let minEdgeLaneDistance = Infinity
  for (const e of edgeViews) {
    for (let si = 0; si < e.points.length - 1; si++) {
      const a = e.points[si]
      const b = e.points[si + 1]
      if (Math.abs(a.y - b.y) > 0.01) continue
      for (const border of laneBorders) {
        const dist = Math.abs(a.y - border)
        if (dist < minEdgeLaneDistance) minEdgeLaneDistance = dist
        if (dist < LANE_KEEPOUT - 0.5) laneLineViolations.push(`${e.id}#${si}@y=${round2(a.y)}`)
      }
    }
  }
  if (!isFinite(minEdgeLaneDistance)) minEdgeLaneDistance = tableH
  const outsideFrame: string[] = []
  for (const n of nodeViews) {
    if (n.x < -0.01 || n.y < -0.01 || n.x + n.w > tableW + 0.01 || n.y + n.h > tableH + 0.01) outsideFrame.push(`node:${n.id}`)
    if (
      n.labelBox &&
      (n.labelBox.x < -0.01 ||
        n.labelBox.y < -0.01 ||
        n.labelBox.x + n.labelBox.w > tableW + 0.01 ||
        n.labelBox.y + n.labelBox.h > tableH + 0.01)
    ) {
      outsideFrame.push(`label:${n.id}`)
    }
  }
  for (const e of edgeViews) {
    for (const p of e.points) {
      if (
        p.x < -OUTER_CHANNEL - 0.01 ||
        p.x > tableW + OUTER_CHANNEL + 0.01 ||
        p.y < -OUTER_CHANNEL - 0.01 ||
        p.y > tableH + OUTER_CHANNEL + 0.01
      ) {
        outsideFrame.push(`edge:${e.id}`)
        break
      }
    }
  }
  const padding = {
    left: round2(minX + offsetX),
    top: round2(minY + offsetY),
    right: round2(viewW - (maxX + offsetX)),
    bottom: round2(viewH - (maxY + offsetY)),
  }
  const monotonic = validEdges.every((e) => e.to.cx >= e.from.cx - 0.5)
  const bendsByEdge: Record<string, number> = {}
  let totalBends = 0
  let maxBends = 0
  let straightEdges = 0
  for (const rt of routes) {
    bendsByEdge[rt.edge.key] = rt.bends
    totalBends += rt.bends
    if (rt.bends > maxBends) maxBends = rt.bends
    if (rt.bends === 0) straightEdges++
  }
  if (nodeOverlaps.length) layoutWarnings.push(`节点重叠：${nodeOverlaps.join('、')}`)
  if (textOverlaps.length) layoutWarnings.push(`文本重叠：${textOverlaps.join('、')}`)
  if (orphanLines.length) layoutWarnings.push(`孤字行：${orphanLines.join('、')}`)
  if (headerOverflow.length) layoutWarnings.push(`泳道表头溢出：${headerOverflow.join('、')}`)
  if (gatewayOverflow.length) layoutWarnings.push(`网关文字超出菱形：${gatewayOverflow.join('、')}`)
  if (collinearOverlapPairs.length) routeWarnings.push(`连线共线重叠：${collinearOverlapPairs.join('、')}`)
  if (shortSegments.length) routeWarnings.push(`过短线段：${shortSegments.join('、')}`)
  if (edgeTextHits.length) routeWarnings.push(`连线穿越文字：${edgeTextHits.join('、')}`)
  if (laneLineViolations.length) routeWarnings.push(`连线贴近泳道线：${laneLineViolations.join('、')}`)
  if (outsideFrame.length) routeWarnings.push(`元素越出内容区：${outsideFrame.join('、')}`)
  // pass 只反映渲染期断言（布局/路由/文字）；拓扑告警属于源数据缺陷，单独在 topologyWarnings 中报告
  const pass =
    failedEdges.length === 0 &&
    collinearOverlapPairs.length === 0 &&
    edgeTextHits.length === 0 &&
    textOverlaps.length === 0 &&
    nodeOverlaps.length === 0 &&
    orphanLines.length === 0 &&
    headerOverflow.length === 0 &&
    outsideFrame.length === 0 &&
    laneLineViolations.length === 0 &&
    shortSegments.length === 0

  return {
    title,
    table,
    laneLines: laneBorders,
    lanes: laneViews,
    columns: columnViews,
    nodes: nodeViews,
    edges: edgeViews,
    pills: pillViews,
    notes: noteViews,
    notesBox,
    notesTitle,
    legend,
    bounds: { x: round2(minX), y: round2(minY), w: round2(maxX - minX), h: round2(maxY - minY) },
    padding: PAD,
    width: viewW,
    height: viewH,
    offsetX: round2(offsetX),
    offsetY: round2(offsetY),
    sceneOffset,
    rawAnnotationCount: rawAnnos.length,
    diagnostics: {
      title,
      nodeCount: nodePreps.length,
      edgeCount: routes.length,
      laneCount: laneViews.length,
      routedEdgeCount: routes.filter((r) => r.routed).length,
      failedEdges,
      topologyWarnings,
      layoutWarnings,
      routeWarnings,
      metrics: {
        viewWidth: viewW,
        viewHeight: viewH,
        aspect: round2(aspect),
        tableWidth: tableW,
        tableHeight: tableH,
        laneHeights: laneHeightsAll,
        laneRatio: round2(laneRatio),
        totalBends,
        maxBends,
        bendsByEdge,
        straightEdges,
        crossings: crossings.length,
        hoppedCrossings,
        collinearOverlapPairs,
        shortSegments,
        minSegmentLength: round2(minSegmentLength),
        edgeTextHits,
        textOverlaps,
        nodeOverlaps,
        minEdgeLaneDistance: round2(minEdgeLaneDistance),
        laneLineViolations,
        outsideFrame,
        orphanLines,
        headerOverflow,
        padding,
        monotonic,
      },
      pass,
    },
  }
}
