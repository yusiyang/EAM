import type { Asset, GraphData } from './api'

export interface ObjectActionCount {
  name: string
  count: number
}

export interface BusinessObjectTopic {
  name: string
  objects: Asset[]
  objectsByName: Asset[]
  entityCount: number
  actionCounts: ObjectActionCount[]
}

export interface BusinessObjectAtlas {
  objects: Asset[]
  topics: BusinessObjectTopic[]
  entityCount: number
  linkedEntityCount: number
  entitiesByObject: Map<string, Asset[]>
  topicByObjectId: Map<string, string>
  actionTotals: ObjectActionCount[]
}

export const OBJECT_SUBJECT_FALLBACK = '未分类'

export function objectSubject(object: Asset): string {
  const subject = object.attributes?.subject
  return subject == null || String(subject).trim() === '' ? OBJECT_SUBJECT_FALLBACK : String(subject).trim()
}

export function objectAction(object: Asset): string {
  const action = object.attributes?.sourceAction
  return action == null || String(action).trim() === '' ? '未标注' : String(action).trim()
}

export function entityCountOf(atlas: BusinessObjectAtlas, objectId: unknown): number {
  return atlas.entitiesByObject.get(String(objectId))?.length || 0
}

function pushUniqueEntity(map: Map<string, Asset[]>, objectId: string, entity: Asset) {
  const list = map.get(objectId) || []
  if (!list.some((item) => String(item.id) === String(entity.id))) list.push(entity)
  map.set(objectId, list)
}

/**
 * 业务对象源清单只有「主题」分类，没有对象之间的显式关系；最可靠的派生关系是
 * 实体 → 业务对象（BELONGS_TO_OBJECT）。这里从图谱中整理出主题、对象与实体关联。
 */
export function buildBusinessObjectAtlas(graph: GraphData): BusinessObjectAtlas {
  const objects = graph.nodes.filter((node) => node.type === 'BUSINESS_OBJECT')
  const entities = graph.nodes.filter((node) => node.type === 'ENTITY')
  const objectById = new Map(objects.map((item) => [String(item.id), item]))
  const entityById = new Map(entities.map((item) => [String(item.id), item]))
  const entitiesByObject = new Map<string, Asset[]>()
  for (const object of objects) entitiesByObject.set(String(object.id), [])

  for (const edge of graph.edges || []) {
    if (edge.type !== 'BELONGS_TO_OBJECT') continue
    const sourceEntity = entityById.get(String(edge.sourceId))
    const targetObject = objectById.get(String(edge.targetId))
    if (sourceEntity && targetObject) {
      pushUniqueEntity(entitiesByObject, String(targetObject.id), sourceEntity)
      continue
    }
    // 兼容反向边方向：对象 → 实体。
    const sourceObject = objectById.get(String(edge.sourceId))
    const targetEntity = entityById.get(String(edge.targetId))
    if (sourceObject && targetEntity) pushUniqueEntity(entitiesByObject, String(sourceObject.id), targetEntity)
  }

  // 个别基线/增量数据可能缺少 BELONGS_TO_OBJECT 边；按实体的 businessObject 名称补全。
  const objectsByName = new Map<string, Asset[]>()
  for (const object of objects) {
    const key = String(object.name || '').trim()
    if (!key) continue
    objectsByName.set(key, [...(objectsByName.get(key) || []), object])
  }
  for (const entity of entities) {
    const name = String(entity.attributes?.businessObject || '').trim()
    if (!name) continue
    const matches = objectsByName.get(name) || []
    if (matches.length !== 1) continue
    if (entitiesByObject.get(String(matches[0].id))?.some((item) => String(item.id) === String(entity.id))) continue
    pushUniqueEntity(entitiesByObject, String(matches[0].id), entity)
  }

  const linkedIds = new Set<string>()
  for (const list of entitiesByObject.values()) for (const entity of list) linkedIds.add(String(entity.id))

  const grouped = new Map<string, Asset[]>()
  for (const object of objects) {
    const subject = objectSubject(object)
    grouped.set(subject, [...(grouped.get(subject) || []), object])
  }
  const topics: BusinessObjectTopic[] = [...grouped.entries()].map(([name, list]) => {
    const actionMap = new Map<string, number>()
    for (const object of list) {
      const action = objectAction(object)
      actionMap.set(action, (actionMap.get(action) || 0) + 1)
    }
    const actionCounts = [...actionMap.entries()]
      .map(([actionName, count]) => ({ name: actionName, count }))
      .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))
    return {
      name,
      objects: list,
      objectsByName: [...list].sort((a, b) => String(a.name || '').localeCompare(String(b.name || ''), 'zh-CN')),
      entityCount: list.reduce((sum, object) => sum + (entitiesByObject.get(String(object.id))?.length || 0), 0),
      actionCounts,
    }
  }).sort((a, b) => b.objects.length - a.objects.length || a.name.localeCompare(b.name, 'zh-CN'))

  const topicByObjectId = new Map<string, string>()
  for (const topic of topics) for (const object of topic.objects) topicByObjectId.set(String(object.id), topic.name)

  const actionTotalsMap = new Map<string, number>()
  for (const object of objects) {
    const action = objectAction(object)
    actionTotalsMap.set(action, (actionTotalsMap.get(action) || 0) + 1)
  }
  const actionTotals = [...actionTotalsMap.entries()]
    .map(([name, count]) => ({ name, count }))
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))

  return {
    objects,
    topics,
    entityCount: entities.length,
    linkedEntityCount: linkedIds.size,
    entitiesByObject,
    topicByObjectId,
    actionTotals,
  }
}

export interface TreemapItem {
  name: string
  value: number
}

export interface TreemapCell extends TreemapItem {
  x: number
  y: number
  w: number
  h: number
}

/**
 * 轻量 squarified 矩形树图：面积与权重严格成正比，同时尽量让每个主题接近方形，
 * 避免小主题被压成难以点击/阅读的细条。不引入图表库，直接用原生按钮渲染。
 */
export function layoutTreemap(items: TreemapItem[], width = 1000, height = 540): TreemapCell[] {
  const ordered = items.filter((item) => Number.isFinite(item.value) && item.value > 0).sort((a, b) => b.value - a.value || a.name.localeCompare(b.name, 'zh-CN'))
  const total = ordered.reduce((sum, item) => sum + item.value, 0)
  if (!ordered.length || !total || width <= 0 || height <= 0) return []
  const scale = (width * height) / total
  const remaining = ordered.map((item) => ({ ...item, area: item.value * scale }))
  const result: TreemapCell[] = []
  let rect = { x: 0, y: 0, w: width, h: height }
  const worstAspect = (row: { area: number }[], side: number): number => {
    const sum = row.reduce((acc, item) => acc + item.area, 0)
    const largest = Math.max(...row.map((item) => item.area))
    const smallest = Math.min(...row.map((item) => item.area))
    return Math.max((side * side * largest) / (sum * sum), (sum * sum) / (side * side * smallest))
  }
  while (remaining.length) {
    const side = Math.min(rect.w, rect.h)
    const row: typeof remaining = []
    let rowArea = 0
    while (remaining.length) {
      const next = remaining[0]
      if (!row.length) {
        row.push(next)
        rowArea += next.area
        remaining.shift()
      } else if (worstAspect([...row, next], side) <= worstAspect(row, side)) {
        row.push(next)
        rowArea += next.area
        remaining.shift()
      } else {
        break
      }
    }
    if (rect.w >= rect.h) {
      const stripW = rowArea / rect.h
      let y = rect.y
      for (const item of row) {
        const h = item.area / stripW
        result.push({ name: item.name, value: item.value, x: rect.x, y, w: stripW, h })
        y += h
      }
      rect = { x: rect.x + stripW, y: rect.y, w: rect.w - stripW, h: rect.h }
    } else {
      const stripH = rowArea / rect.w
      let x = rect.x
      for (const item of row) {
        const w = item.area / stripH
        result.push({ name: item.name, value: item.value, x, y: rect.y, w, h: stripH })
        x += w
      }
      rect = { x: rect.x, y: rect.y + stripH, w: rect.w, h: rect.h - stripH }
    }
  }
  return result
}
