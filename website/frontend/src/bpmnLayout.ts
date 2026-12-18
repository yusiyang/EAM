import { isData, type Data } from './api'

type Point = { x: number; y: number }
export const nodeWidth = 124, nodeHeight = 44, laneHeight = 174

export function importedFlow(rows: Data[]) {
  const row = rows.find(({ bpmn }) => isData(bpmn) && Array.isArray(bpmn.nodes) && bpmn.nodes.length && Array.isArray(bpmn.edges))
  if (!row) return null
  const flow = row.bpmn as { nodes: Data[]; edges: Data[]; lanes?: Data[] }
  const original = isData(row.flow) && Array.isArray(row.flow.nodes) ? row.flow.nodes.filter(isData) : []
  const source = new Map(original.map(n => [n.id, n]))
  const lanes = new Map(flow.lanes?.map((lane, i) => [lane.id, i]))
  const byId = new Map(flow.nodes.map(n => [n.id, n]))
  const pending = new Set(byId.keys())
  const predecessors = new Map(flow.nodes.map(n => [n.id, [] as unknown[]]))
  for (const edge of flow.edges) predecessors.get(edge.to)?.push(edge.from)
  const col = new Map<unknown, number>(), occupied = new Set<string>()
  const x = (n: Data) => Number(source.get(n.id)?.x ?? n.x)
  const sorted = [...flow.nodes].sort((a,b) => Number(b.type === 'start') - Number(a.type === 'start') || x(a) - x(b) || Number(a.y) - Number(b.y))
  const positions = new Map<unknown, Point>()
  while (pending.size) {
    // 回路没有入度为零的节点时按源图顺序排版，保留原始边方向。
    const next = sorted.find(n => pending.has(n.id) && predecessors.get(n.id)!.every(id => !pending.has(id)))
      ?? sorted.find(n => pending.has(n.id))!
    const lane = lanes.get(next.laneId) ?? Math.max(0, Math.floor(Number(next.y) / laneHeight))
    let column = 0
    for (const id of predecessors.get(next.id)!) {
      const prev = positions.get(id)
      if (!prev) continue
      const vertical = prev.y < lane * laneHeight && Math.abs(x(next) - x(byId.get(id)!)) < 36
      column = Math.max(column, col.get(id)! + (vertical ? 0 : 1))
    }
    while (occupied.has(`${lane}:${column}`)) column++
    occupied.add(`${lane}:${column}`)
    col.set(next.id, column)
    positions.set(next.id, { x: 42 + column * 204, y: lane * laneHeight + 72 })
    pending.delete(next.id)
  }
  return { ...flow, nodes: flow.nodes.map(n => ({ ...n, ...positions.get(n.id) })) }
}

export function connector(a: Point, b: Point, nodes: Point[]) {
  const right = a.x + nodeWidth, left = b.x, y = a.y + 22, v = b.y + 22
  const center = a.x + 62
  function clear(points: Point[]) {
    return points.slice(1).every((q, i) => {
      const p = points[i]
      return !nodes.some(n => Math.max(p.x,q.x) > n.x && Math.min(p.x,q.x) < n.x + nodeWidth &&
        Math.max(p.y,q.y) > n.y && Math.min(p.y,q.y) < n.y + nodeHeight)
    })
  }
  function path(points: Point[]) {
    let d = `M${points[0].x} ${points[0].y}`, longest = -1, x = 0, labelY = 0
    for (let i = 1; i < points.length; i++) {
      const p = points[i-1], q = points[i]
      if (p.x === q.x && p.y === q.y) continue
      d += p.x === q.x ? ` V${q.y}` : ` H${q.x}`
      const length = Math.abs(q.x-p.x) + Math.abs(q.y-p.y)
      if (length > longest) {
        x = (p.x+q.x)/2
        labelY = (p.y+q.y)/2
        longest = length
      }
    }
    return { path: d, x, y: labelY }
  }
  if (a.x === b.x && a.y + nodeHeight < b.y) {
    const down = [{ x: center, y: a.y + nodeHeight }, { x: center, y: b.y }]
    if (clear(down)) return path(down)
  }
  const start = { x: right, y }, end = { x: left, y: v }
  if (left > right) {
    for (const x of [(right+left)/2, right+18, left-18]) {
      if (x <= right || x >= left) continue
      const points = [start, { x, y }, { x, y: v }, end]
      if (clear(points)) return path(points)
    }
  }
  const out = right + 18, into = Math.max(2, left - 18)
  const detour = (track: number) => [start, { x: out, y }, { x: out, y: track }, { x: into, y: track }, { x: into, y: v }, end]
  const tracks = [(y+v)/2, y+42, y-42, v-42, v+42, ...nodes.map(n => n.y+nodeHeight+14)]
  for (const track of tracks) {
    if (track < 4 || track === y || track === v) continue
    const points = detour(track)
    if (clear(points)) return path(points)
  }
  return path(detour(y+42))
}
