<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ChevronDown, ChevronRight, Download, FileImage, Layers3, ListTree, Network, Pencil, Plus, Printer, Search, Trash2, Upload, X } from 'lucide-vue-next'
import { api, download, errorText, type Asset, type GraphData } from './api'
import BusinessMap from './BusinessMap.vue'
import DirectoryTree, { type DirMeta, type DirRow } from './DirectoryTree.vue'
import EntityErSource from './EntityErSource.vue'
import { domainErTarget, domainForErTopic } from './domainEr'
import ModelBar from './ModelBar.vue'
import ModelAddDrawer, { type ModelAddOption } from './ModelAddDrawer.vue'
import ModelImportDrawer from './ModelImportDrawer.vue'
import ModelEditDrawer from './ModelEditDrawer.vue'
import ModelPdsList, { type PdsListRow } from './ModelPdsList.vue'
import ModelSelect from './ModelSelect.vue'
import ModelSearchWindow from './ModelSearchWindow.vue'
import ModelRowPreview from './ModelRowPreview.vue'
import ModelStandbyDrawer from './ModelStandbyDrawer.vue'
import { PDS_SEARCH_FIELDS, matchesModelSearch, type SearchCondition } from './modelSearch'
import Pagination from './Pagination.vue'
import { saveJson } from './businessModel'
import { label } from './ui'
import {
  clearEntityModelCache, fetchEntityDomainDirectory, fetchEntityRelations, fetchEntityWorkspace,
  type EntityDomainDirectory, type EntityObjectRef, type EntityRelationEdge, type EntityWorkspace,
} from './entityModel'

const props = withDefaults(defineProps<{
  view?: 'ledger' | 'relations'
  types: string[]
  editor: boolean
  historical: boolean
  baseline?: string
  refreshKey?: number
}>(), {
  view: 'ledger',
  baseline: '',
  refreshKey: 0,
})

const route = useRoute()
const router = useRouter()
const UNASSIGNED_OBJECT = '未归属业务对象'
const UNASSIGNED_SUBJECT = '未归属'
const manualOpen = ref(false)
const manualAsset = shallowRef<Asset>()
const standbyOpen = ref(false)
const addOpen = ref(false)
const importOpen = ref(false)
const UNASSIGNED_DOMAIN_KEY = '__unassigned_entity_domain__'
type EntityDirectoryMode = 'data' | 'business'
const SUBJECT_COLORS: Record<string, string> = {
  事件: '#b4612c', 资源项: '#287c6d', 业务方向: '#37679f', 协议: '#7057a6', 参与人: '#a44f6b',
  产品: '#9b761f', 账户: '#267b96', 介质: '#5d6d82', 渠道: '#906237',
}

function subjectColor(name: string): string {
  return SUBJECT_COLORS[name] || '#748398'
}

const entities = shallowRef<Asset[]>([])
const objects = shallowRef<EntityObjectRef[]>([])
const relations = shallowRef<EntityRelationEdge[]>([])
const details = shallowRef<Record<string, Asset>>({})
const loading = ref(true)
const error = ref('')
const detailLoading = ref(false)
const detailError = ref('')
const relationsLoading = ref(false)
const relationsError = ref('')
const query = ref('')
const searchConditions = ref<SearchCondition[]>([])
const previewRow = ref<PdsListRow | null>(null)
const entityObjectFilter = ref('')
const entityCoreFilter = ref('')
const page = ref(1)
const pageSize = ref(24)
const selectedId = ref('')
const expandedSubjects = ref<string[]>([])
const expandedObjects = ref<string[]>([])
const directoryMode = ref<EntityDirectoryMode>('data')
const expandedDomains = ref<string[]>([])
const selectedDirectoryLeafId = ref('')
const erSourceOccurrences = ref<Array<{ diagramId: string; topic?: string; pageNo: number }>>([])
const domainDirectory = shallowRef<EntityDomainDirectory | null>(null)
const domainDirectoryBusy = ref(false)
const domainDirectoryError = ref('')
const toolsRef = ref<InstanceType<typeof BusinessMap> | null>(null)
const entityTree = ref<InstanceType<typeof DirectoryTree> | null>(null)
const diagram = ref<SVGSVGElement | null>(null)

let loadSequence = 0
let relationSequence = 0
let loadAbort: AbortController | undefined
let relationAbort: AbortController | undefined
let detailSequence = 0
let detailAbort: AbortController | undefined
let domainDirectorySequence = 0
let domainDirectoryAbort: AbortController | undefined
const CACHE_TTL = 60_000
let workspaceCache: { key: string; data: EntityWorkspace; savedAt: number } | null = null
let relationCache: { key: string; data: EntityRelationEdge[]; savedAt: number } | null = null

function attr(asset: Asset | null | undefined, key: string): string {
  const value = asset?.attributes?.[key]
  return value == null ? '' : String(value).trim()
}

function isCoreEntity(entity: Asset | null | undefined): boolean {
  return entity?.attributes?.isCore === true
}

function entityMode(entity: Asset | null | undefined): string {
  return attr(entity, 'implementationMode') || (entity?.attributes?.source === 'ER_IMPORT' ? 'ER 图纸导入' : '—')
}

function entityAction(entity: Asset | null | undefined): string {
  return attr(entity, 'sourceAction') || (entity?.attributes?.source === 'ER_IMPORT' ? 'ER 导入' : '—')
}

function entityPurpose(entity: Asset | null | undefined): string {
  return attr(entity, 'purpose') || attr(entity, 'description') || '—'
}

const canEdit = computed(() => props.editor && !props.historical)
const objectByName = computed(() => new Map(objects.value.map((item) => [item.name, item])))
const entityById = computed(() => new Map(entities.value.map((item) => [String(item.id), item])))

interface ObjectGroup {
  key: string
  name: string
  subject: string
  code: string
  entities: Asset[]
  coreCount: number
}

const objectGroups = computed<ObjectGroup[]>(() => {
  const grouped = new Map<string, Asset[]>()
  for (const entity of entities.value) {
    const name = attr(entity, 'businessObject') || UNASSIGNED_OBJECT
    const list = grouped.get(name)
    if (list) list.push(entity)
    else grouped.set(name, [entity])
  }
  return [...grouped.entries()].map(([name, list]) => {
    const ref = objectByName.value.get(name)
    return {
      key: name,
      name,
      subject: ref?.subject || UNASSIGNED_SUBJECT,
      code: ref?.code || '',
      entities: [...list].sort((a, b) => String(a.name).localeCompare(String(b.name), 'zh-CN') || String(a.code).localeCompare(String(b.code))),
      coreCount: list.filter(isCoreEntity).length,
    }
  }).sort((a, b) => a.subject.localeCompare(b.subject, 'zh-CN') || a.name.localeCompare(b.name, 'zh-CN'))
})

const subjectGroups = computed(() => {
  const grouped = new Map<string, ObjectGroup[]>()
  for (const group of objectGroups.value) {
    const list = grouped.get(group.subject)
    if (list) list.push(group)
    else grouped.set(group.subject, [group])
  }
  return [...grouped.entries()].map(([name, groups]) => ({
    name,
    groups,
    count: groups.reduce((sum, group) => sum + group.entities.length, 0),
    coreCount: groups.reduce((sum, group) => sum + group.coreCount, 0),
  })).sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))
})

interface DomainEntityGroup {
  key: string
  name: string
  level: string
  entities: Asset[]
  count: number
  coreCount: number
}

function entityDomainNames(entity: Asset | null | undefined): string[] {
  if (!entity) return []
  return domainDirectory.value?.byEntityName[entity.name] || []
}

const domainEntityGroups = computed<DomainEntityGroup[]>(() => {
  const data = domainDirectory.value
  if (!data) return []
  const byDomain = new Map<string, Asset[]>()
  for (const domain of data.domains) byDomain.set(domain.name, [])
  const unlinked: Asset[] = []
  for (const entity of entities.value) {
    const domains = data.byEntityName[entity.name] || []
    let linked = false
    for (const name of domains) {
      const list = byDomain.get(name)
      if (!list) continue
      list.push(entity)
      linked = true
    }
    if (!linked) unlinked.push(entity)
  }
  const sorted = (list: Asset[]) => [...list].sort((a, b) =>
    String(a.name).localeCompare(String(b.name), 'zh-CN') || String(a.code).localeCompare(String(b.code)))
  const groups = data.domains
    .map((domain) => {
      const list = sorted(byDomain.get(domain.name) || [])
      return {
        key: domain.name,
        name: domain.name,
        level: domain.domainLevelName || '',
        entities: list,
        count: list.length,
        coreCount: list.filter(isCoreEntity).length,
      }
    })
    .filter((group) => group.count > 0)
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'))
  if (unlinked.length) {
    const list = sorted(unlinked)
    groups.push({
      key: UNASSIGNED_DOMAIN_KEY,
      name: '未归属业务领域',
      level: '',
      entities: list,
      count: list.length,
      coreCount: list.filter(isCoreEntity).length,
    })
  }
  return groups
})

function entityDirectorySyntheticAsset(
  id: string,
  name: string,
  kind: 'subject' | 'object' | 'domain',
  count: number,
  extra: Record<string, unknown> = {},
): Asset {
  return {
    id, code: '', name, domain: 'BUSINESS', type: 'ENTITY_DIRECTORY', status: 'ACTIVE',
    version: 0, orgId: '', attributes: { synthetic: true, directoryKind: kind, directoryCount: count, ...extra },
  }
}

const entityDirRows = computed<DirRow[]>(() => {
  const rows: DirRow[] = []
  if (directoryMode.value === 'business') {
    for (const group of domainEntityGroups.value) {
      const start = rows.length
      rows.push({
        a: entityDirectorySyntheticAsset(
          `em-dir:domain:${group.key}`, group.name, 'domain', group.count, { directoryLevel: group.level },
        ),
        depth: 0,
        count: group.entities.length,
        end: 0,
      })
      for (const entity of group.entities) {
        rows.push({
          a: {
            ...entity,
            id: `em-dir:entity:${group.key}:${entity.id}`,
            attributes: {
              ...entity.attributes,
              directoryEntityId: String(entity.id),
              directoryDomainKey: group.key,
            },
          },
          depth: 1,
          count: 0,
          end: 0,
        })
      }
      rows[start].end = rows.length
    }
    return rows
  }
  for (const subject of subjectGroups.value) {
    const start = rows.length
    rows.push({
      a: entityDirectorySyntheticAsset(
        `em-dir:subject:${subject.name}`, subject.name, 'subject', subject.count,
        { directoryCount2: subject.groups.length },
      ),
      depth: 0,
      count: subject.groups.length,
      end: 0,
    })
    for (const group of subject.groups) {
      const objectStart = rows.length
      rows.push({
        a: entityDirectorySyntheticAsset(
          `em-dir:object:${subject.name}:${group.key}`, group.name, 'object', group.entities.length,
        ),
        depth: 1,
        count: group.entities.length,
        end: 0,
      })
      for (const entity of group.entities) rows.push({ a: entity, depth: 2, count: 0, end: 0 })
      rows[objectStart].end = rows.length
    }
    rows[start].end = rows.length
  }
  return rows
})

function entityDirectoryAssetKind(asset: Asset): string {
  return String(asset.attributes?.directoryKind || '')
}

function entityDirectoryMeta(asset: Asset): DirMeta {
  const kind = entityDirectoryAssetKind(asset)
  if (kind === 'subject') return { extra: `${asset.attributes?.directoryCount || 0} 个实体 · ${asset.attributes?.directoryCount2 || 0} 个业务对象` }
  if (kind === 'object') return { extra: `${asset.attributes?.directoryCount || 0} 个实体` }
  if (kind === 'domain') return { extra: `${asset.attributes?.directoryCount || 0} 个实体` }
  const originalId = String(asset.attributes?.directoryEntityId || asset.id)
  const entity = entityById.value.get(originalId) || asset
  return {
    tag: isCoreEntity(entity) ? '核心实体' : undefined,
    code: asset.code || entity.code,
  }
}

function entityDirectorySearchText(asset: Asset): string {
  if (entityDirectoryAssetKind(asset)) return asset.name
  const originalId = String(asset.attributes?.directoryEntityId || asset.id)
  const entity = entityById.value.get(originalId) || asset
  const values = [entity.name, entity.code, attr(entity, 'businessObject')]
  if (directoryMode.value === 'business') values.push(...entityDomainNames(entity))
  return values.filter(Boolean).join(' ')
}

function entityDirectoryExpandOnly(asset: Asset): boolean {
  return Boolean(entityDirectoryAssetKind(asset))
}

const entityDirectorySelectedId = computed(() => {
  if (directoryMode.value !== 'business' || !selectedId.value) return selectedId.value
  if (selectedDirectoryLeafId.value) return selectedDirectoryLeafId.value
  const leaf = entityDirRows.value.find((row) => row.a.attributes?.directoryEntityId === selectedId.value)
  return leaf ? String(leaf.a.id) : selectedId.value
})

function onEntityDirectorySelect(asset: Asset) {
  const originalId = String(asset.attributes?.directoryEntityId || asset.id)
  const entity = entityById.value.get(originalId)
  if (!entity) return
  selectedDirectoryLeafId.value = asset.attributes?.directoryEntityId ? String(asset.id) : ''
  selectedId.value = originalId
  const nextQuery = clearErContext({ ...route.query, asset: originalId })
  void router.replace({ query: nextQuery })
}

const groupByKey = computed(() => new Map(objectGroups.value.map((group) => [group.key, group])))
function entityGroup(entity: Asset | null | undefined): ObjectGroup | undefined {
  if (!entity) return undefined
  return groupByKey.value.get(attr(entity, 'businessObject') || UNASSIGNED_OBJECT)
}
function entitySubjectColor(entity: Asset | null | undefined): string {
  return subjectColor(entityGroup(entity)?.subject || UNASSIGNED_SUBJECT)
}

const normalizedQuery = computed(() => query.value.trim().toLowerCase())
const directorySearchPlaceholder = computed(() => directoryMode.value === 'business'
  ? '搜实体或领域'
  : '搜实体或对象')
const listSearchPlaceholder = computed(() => directoryMode.value === 'business'
  ? '搜编号、名称或领域'
  : '搜编号、名称或对象')
const entityObjectOptions = computed(() => [...new Set(entities.value
  .map((entity) => attr(entity, 'businessObject') || UNASSIGNED_OBJECT))]
  .sort((a, b) => String(a).localeCompare(String(b), 'zh-CN')))
const entityObjectFilterOptions = computed(() => [
  { value: '', label: '全部业务对象' },
  ...entityObjectOptions.value.map((name) => ({ value: name, label: name })),
])
const entityCoreFilterOptions = [
  { value: '', label: '全部实体' },
  { value: 'core', label: '核心实体' },
  { value: 'normal', label: '非核心实体' },
]
const fieldFilteredEntities = computed(() => entities.value.filter((entity) =>
  (!entityObjectFilter.value || (attr(entity, 'businessObject') || UNASSIGNED_OBJECT) === entityObjectFilter.value)
  && (!entityCoreFilter.value
    || (entityCoreFilter.value === 'core' ? isCoreEntity(entity) : !isCoreEntity(entity)))))
const searchResults = computed(() => {
  const keyword = normalizedQuery.value
  if (!keyword) return []
  return fieldFilteredEntities.value.filter((entity) => {
    const values = [entity.name, entity.code, attr(entity, 'businessObject')]
    if (directoryMode.value === 'business') values.push(...entityDomainNames(entity))
    return values.some((value) => String(value || '').toLowerCase().includes(keyword))
  }).sort((a, b) => String(a.name).localeCompare(String(b.name), 'zh-CN') || String(a.code).localeCompare(String(b.code)))
})
const searchResultsShown = computed(() => searchResults.value.slice(0, 60))

function entitySearchValues(entity: Asset) {
  return {
    ...entity.attributes, code: entity.code, name: entity.name, purpose: entityPurpose(entity),
    definition: attr(entity, 'definition') || attr(entity, 'description') || '', scope: attr(entity, 'scope') || '', levelLabel: '实体',
    entityDomains: directoryMode.value === 'business' ? entityDomainNames(entity).join(' ') : '',
  }
}
const searchedEntities = computed(() => fieldFilteredEntities.value.filter((entity) =>
  matchesModelSearch(entitySearchValues(entity), query.value, searchConditions.value)))
const sortedEntities = computed(() =>
  [...searchedEntities.value]
    .sort((a, b) => String(a.name).localeCompare(String(b.name), 'zh-CN') || String(a.code).localeCompare(String(b.code))),
)
const pagedEntities = computed(() =>
  sortedEntities.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value),
)
const entityListRows = computed<PdsListRow[]>(() => pagedEntities.value.map((entity) => ({
  id: String(entity.id), code: entity.code, name: entity.name, level: '实体', purpose: entityPurpose(entity),
  definition: attr(entity, 'definition') || attr(entity, 'description') || '',
  scope: attr(entity, 'scope') || '',
})))
function selectEntityRow(row: PdsListRow) {
  previewRow.value = row
}
function goEntityPreview() {
  const row = previewRow.value
  if (!row) return
  previewRow.value = null
  const entity = entities.value.find((item) => String(item.id) === row.id)
  if (entity) selectEntity(entity)
}
const coreCount = computed(() => entities.value.filter(isCoreEntity).length)

watch([normalizedQuery, pageSize, entityObjectFilter, entityCoreFilter, searchConditions], () => { page.value = 1 })
watch(() => sortedEntities.value.length, (total) => {
  if (page.value > Math.max(1, Math.ceil(total / pageSize.value))) page.value = Math.max(1, Math.ceil(total / pageSize.value))
})

function isSubjectExpanded(name: string): boolean {
  return expandedSubjects.value.includes(name)
}
function isObjectExpanded(key: string): boolean {
  return expandedObjects.value.includes(key)
}
function toggleSubject(name: string) {
  if (isSubjectExpanded(name)) expandedSubjects.value = expandedSubjects.value.filter((item) => item !== name)
  else expandedSubjects.value = [...expandedSubjects.value, name]
}
function toggleObject(key: string) {
  if (isObjectExpanded(key)) expandedObjects.value = expandedObjects.value.filter((item) => item !== key)
  else expandedObjects.value = [...expandedObjects.value, key]
}
function isDomainExpanded(key: string): boolean {
  return expandedDomains.value.includes(key)
}
function toggleDomain(key: string) {
  if (isDomainExpanded(key)) expandedDomains.value = expandedDomains.value.filter((item) => item !== key)
  else expandedDomains.value = [...expandedDomains.value, key]
}
function expandAll() {
  if (directoryMode.value === 'business') {
    expandedDomains.value = domainEntityGroups.value.map((group) => group.key)
    return
  }
  expandedSubjects.value = subjectGroups.value.map((group) => group.name)
  expandedObjects.value = objectGroups.value.map((group) => group.key)
}
function collapseAll() {
  if (directoryMode.value === 'business') {
    expandedDomains.value = []
    return
  }
  expandedSubjects.value = []
  expandedObjects.value = []
}
const hasExpandableDirectory = computed(() => directoryMode.value === 'business'
  ? domainEntityGroups.value.some((group) => group.entities.length > 0)
  : subjectGroups.value.some((group) => group.groups.length > 0)
    || objectGroups.value.some((group) => group.entities.length > 0))
const hasCollapsedDirectory = computed(() => directoryMode.value === 'business'
  ? domainEntityGroups.value.some((group) => group.entities.length > 0 && !expandedDomains.value.includes(group.key))
  : subjectGroups.value.some((group) => group.groups.length > 0 && !expandedSubjects.value.includes(group.name))
    || objectGroups.value.some((group) => group.entities.length > 0 && !expandedObjects.value.includes(group.key)))
const allDirectoryToggleLabel = computed(() => (hasCollapsedDirectory.value ? '全部展开' : '全部折叠'))
function toggleAllDirectory() {
  if (hasCollapsedDirectory.value) expandAll()
  else collapseAll()
}
function expandPath(entity: Asset) {
  if (directoryMode.value === 'business' && !domainDirectory.value) return
  const target = directoryMode.value === 'business'
    ? entityDirRows.value.find((row) => row.a.attributes?.directoryEntityId === String(entity.id))?.a || entity
    : entity
  void nextTick(() => entityTree.value?.reveal(target))
}
function clearQuery() {
  query.value = ''
  page.value = 1
}

const selectedEntity = computed(() => entityById.value.get(selectedId.value) || null)
const entityMainStateKey = computed(() => {
  if (props.view === 'relations') return selectedEntity.value ? `relations:${selectedEntity.value.id}` : 'relations-empty'
  return selectedEntity.value ? `ledger-detail:${selectedEntity.value.id}` : 'ledger-list'
})
const selectedDetail = computed(() => details.value[selectedId.value] || null)
const selectedRecord = computed(() => selectedDetail.value || selectedEntity.value)
const selectedGroup = computed(() => entityGroup(selectedEntity.value))
const selectedBusinessObject = computed(() => attr(selectedEntity.value, 'businessObject') || UNASSIGNED_OBJECT)
const selectedObjectRef = computed(() => selectedBusinessObject.value === UNASSIGNED_OBJECT
  ? null
  : objectByName.value.get(selectedBusinessObject.value) || null)
const selectedSubjectName = computed(() => objectByName.value.get(selectedBusinessObject.value)?.subject || selectedGroup.value?.subject || '')
const selectedPurpose = computed(() => entityPurpose(selectedEntity.value || {} as Asset))
const selectedDefinition = computed(() => attr(selectedRecord.value, 'definition') || attr(selectedRecord.value, 'description') || '')
const selectedScope = computed(() => attr(selectedRecord.value, 'scope') || '')

interface RelationRow {
  key: string
  edge: EntityRelationEdge
  other: Asset
  outgoing: boolean
  relationLabel: string
  relationName: string
}

const relationRows = computed<RelationRow[]>(() => {
  const self = selectedEntity.value
  if (!self) return []
  const id = String(self.id)
  const rows: RelationRow[] = []
  for (const edge of relations.value) {
    if (edge.sourceId !== id && edge.targetId !== id) continue
    const otherId = edge.sourceId === id ? edge.targetId : edge.sourceId
    const other = entityById.value.get(String(otherId))
    if (!other) continue
    rows.push({
      key: String(edge.id),
      edge,
      other,
      outgoing: edge.sourceId === id,
      relationLabel: label(edge.type),
      relationName: String(edge.name || edge.rawType || '').trim(),
    })
  }
  return rows.sort((a, b) => String(a.other.name).localeCompare(String(b.other.name), 'zh-CN') || a.relationLabel.localeCompare(b.relationLabel, 'zh-CN'))
})

const relationTypeFilter = ref<'ALL' | 'RELATES_TO' | 'DEPENDS_ON'>('ALL')
const relationQuery = ref('')
const showAllRelations = ref(false)
const relationTypeCounts = computed(() => {
  let relates = 0
  let depends = 0
  for (const row of relationRows.value) {
    if (row.edge.type === 'DEPENDS_ON') depends += 1
    else relates += 1
  }
  return { relates, depends }
})
const filteredRelationRows = computed(() => {
  const keyword = relationQuery.value.trim().toLowerCase()
  return relationRows.value.filter((row) => {
    if (relationTypeFilter.value !== 'ALL' && row.edge.type !== relationTypeFilter.value) return false
    if (!keyword) return true
    return [row.other.name, row.other.code, row.relationName, row.relationLabel]
      .some((value) => String(value || '').toLowerCase().includes(keyword))
  })
})
const visibleRelationRows = computed(() =>
  showAllRelations.value ? filteredRelationRows.value : filteredRelationRows.value.slice(0, 8),
)
watch(selectedId, () => {
  relationQuery.value = ''
  relationTypeFilter.value = 'ALL'
  showAllRelations.value = false
  erSourceOccurrences.value = []
})
watch([relationTypeFilter, relationQuery], () => { showAllRelations.value = false })

const relationCount = computed(() => relations.value.length)
const topRelationCount = computed(() => relationsLoading.value ? '…' : relationsError.value ? '—' : String(relationCount.value))
const entityMetrics = computed(() => [
  { value: loading.value ? '…' : entities.value.length, label: '实体' },
  { value: loading.value ? '…' : coreCount.value, label: '核心实体' },
  { value: loading.value ? '…' : objects.value.length, label: '业务对象' },
  { value: topRelationCount.value, label: '实体关系' },
])

function cacheKey(): string {
  return props.baseline || 'current'
}

function selectEntity(entity: Asset) {
  selectedDirectoryLeafId.value = ''
  selectedId.value = String(entity.id)
  expandPath(entity)
  const nextQuery = clearErContext({ ...route.query, asset: String(entity.id) })
  void router.replace({ query: nextQuery })
}

function clearErContext(query: Record<string, any>) {
  const next = { ...query }
  if (next.from === 'er') delete next.from
  delete next.erDomain
  delete next.erDiagram
  delete next.erPage
  return next
}

const entityErRoute = computed(() => {
  if (!selectedEntity.value) return null
  const contextDomain = typeof route.query.erDomain === 'string' ? route.query.erDomain : ''
  const contextDiagram = typeof route.query.erDiagram === 'string' ? route.query.erDiagram : ''
  if (route.query.from === 'er' && contextDomain && contextDiagram) {
    const pageNo = Number(route.query.erPage || 0)
    return domainErTarget(contextDomain, {
      diagramId: contextDiagram,
      entityId: selectedId.value,
      pageNo: Number.isFinite(pageNo) && pageNo > 0 ? pageNo : undefined,
    })
  }
  const occurrence = erSourceOccurrences.value.find((item) => Boolean(domainForErTopic(item.topic)))
  if (!occurrence) return null
  return domainErTarget(domainForErTopic(occurrence.topic), {
    diagramId: occurrence.diagramId,
    entityId: selectedId.value,
    pageNo: occurrence.pageNo,
  })
})

function autoSelectRelationEntity() {
  if (props.view !== 'relations' || selectedEntity.value || !sortedEntities.value.length) return
  const first = sortedEntities.value[0]
  selectedId.value = String(first.id)
  expandPath(first)
}

function backToList() {
  selectedId.value = ''
  const next = { ...route.query }
  delete next.asset
  void router.replace({ query: next })
}

function showAllEntities() {
  clearQuery()
  searchConditions.value = []
  entityObjectFilter.value = ''
  entityCoreFilter.value = ''
  if (props.view === 'ledger') {
    backToList()
  } else {
    const next: Record<string, any> = { ...route.query, view: 'ledger' }
    delete next.asset
    void router.replace({ query: next })
  }
}

function goRelations() {
  if (!selectedEntity.value) return
  const next = { ...route.query, tab: 'entity', view: 'relations', asset: String(selectedEntity.value.id) }
  void router.replace({ query: next })
}

function syncSelectionFromRoute() {
  const assetId = typeof route.query.asset === 'string' ? route.query.asset : ''
  const target = assetId ? entityById.value.get(assetId) : undefined
  if (target) {
    selectedId.value = assetId
    expandPath(target)
  }
}

function applyWorkspace(data: EntityWorkspace) {
  entities.value = data.entities.map((item) => ({
    id: item.id,
    code: item.code,
    name: item.name,
    domain: 'BUSINESS',
    type: 'ENTITY',
    status: 'ACTIVE',
    version: Number(item.version) || 1,
    orgId: '',
    attributes: {
      businessObject: item.object || '',
      isCore: item.core === true,
      purpose: item.purpose || '',
      description: item.description || '',
      implementationMode: item.mode || '',
      sourceAction: item.action || '',
      source: item.source || '',
    },
  }))
  objects.value = data.objects
  if (selectedId.value && !entityById.value.has(selectedId.value)) selectedId.value = ''
}

async function loadDetail(id: string, force = false): Promise<Asset | null> {
  if (!id) return null
  const cached = details.value[id]
  if (cached && !force) return cached
  const sequence = ++detailSequence
  detailAbort?.abort()
  const controller = new AbortController()
  detailAbort = controller
  detailLoading.value = true
  detailError.value = ''
  try {
    const summary = entityById.value.get(id)
    const version = summary?.version ? `?version=${encodeURIComponent(String(summary.version))}` : ''
    const asset = await api<Asset>(`/modeling/assets/${encodeURIComponent(id)}${version}`, { signal: controller.signal })
    if (sequence !== detailSequence) return null
    details.value = { ...details.value, [id]: asset }
    detailLoading.value = false
    return asset
  } catch (failure) {
    if (sequence !== detailSequence || controller.signal.aborted) return null
    detailError.value = errorText(failure)
    detailLoading.value = false
    return null
  }
}

async function loadWorkspace(force = false) {
  const sequence = ++loadSequence
  loadAbort?.abort()
  if (force) {
    detailSequence += 1
    detailAbort?.abort()
    details.value = {}
    detailLoading.value = false
    detailError.value = ''
  }
  const controller = new AbortController()
  loadAbort = controller
  const key = cacheKey()
  const cached = !force && workspaceCache?.key === key && Date.now() - workspaceCache.savedAt < CACHE_TTL
  if (cached && workspaceCache) {
    applyWorkspace(workspaceCache.data)
    loading.value = false
    error.value = ''
    syncSelectionFromRoute()
    if (!selectedEntity.value) autoSelectRelationEntity()
    return
  }
  loading.value = true
  error.value = ''
  try {
    const data = await fetchEntityWorkspace(controller.signal, props.baseline, force)
    if (sequence !== loadSequence) return
    applyWorkspace(data)
    workspaceCache = { key, data, savedAt: Date.now() }
    loading.value = false
    syncSelectionFromRoute()
    if (!selectedEntity.value) autoSelectRelationEntity()
    if (force) void loadRelations(true)
  } catch (failure) {
    if (sequence !== loadSequence || controller.signal.aborted) return
    error.value = errorText(failure)
    loading.value = false
    relationsLoading.value = false
  }
}

async function loadRelations(force = false) {
  const key = cacheKey()
  const cached = !force && relationCache?.key === key && Date.now() - relationCache.savedAt < CACHE_TTL
  if (cached && relationCache) {
    relations.value = relationCache.data
    relationsLoading.value = false
    relationsError.value = ''
    return
  }
  const sequence = ++relationSequence
  relationAbort?.abort()
  const controller = new AbortController()
  relationAbort = controller
  relationsLoading.value = true
  relationsError.value = ''
  try {
    const list = await fetchEntityRelations(controller.signal, props.baseline, force)
    if (sequence !== relationSequence) return
    relations.value = list
    relationCache = { key, data: list, savedAt: Date.now() }
    relationsLoading.value = false
  } catch (failure) {
    if (sequence !== relationSequence || controller.signal.aborted) return
    relationsError.value = errorText(failure)
    relationsLoading.value = false
  }
}

async function loadDomainDirectory(force = false) {
  const sequence = ++domainDirectorySequence
  domainDirectoryAbort?.abort()
  const controller = new AbortController()
  domainDirectoryAbort = controller
  domainDirectoryBusy.value = true
  domainDirectoryError.value = ''
  try {
    const data = await fetchEntityDomainDirectory(controller.signal, props.baseline, force)
    if (sequence !== domainDirectorySequence) return
    domainDirectory.value = data
  } catch (failure) {
    if (sequence !== domainDirectorySequence || controller.signal.aborted) return
    domainDirectoryError.value = errorText(failure)
  } finally {
    if (sequence === domainDirectorySequence) domainDirectoryBusy.value = false
  }
}

function setDirectoryMode(mode: EntityDirectoryMode) {
  if (directoryMode.value === mode) return
  directoryMode.value = mode
  selectedDirectoryLeafId.value = ''
  if (mode === 'business') {
    if (!domainDirectory.value && !domainDirectoryBusy.value) void loadDomainDirectory()
  }
  if (selectedEntity.value) expandPath(selectedEntity.value)
}

function retryLoad() {
  workspaceCache = null
  relationCache = null
  clearEntityModelCache()
  domainDirectory.value = null
  void loadDomainDirectory(true)
  void loadWorkspace(true)
}

async function waitForTools(): Promise<InstanceType<typeof BusinessMap> | null> {
  for (let attempt = 0; attempt < 30 && !toolsRef.value; attempt += 1) {
    await nextTick()
    if (!toolsRef.value) await new Promise((resolve) => window.setTimeout(resolve, 25))
  }
  return toolsRef.value
}

async function runTools(action: (tools: InstanceType<typeof BusinessMap>) => void) {
  if (!canEdit.value) return
  workspaceCache = null
  relationCache = null
  clearEntityModelCache()
  const tools = await waitForTools()
  if (tools) action(tools)
}

function createEntity() {
  if (!canEdit.value) return
  manualAsset.value = undefined
  manualOpen.value = true
}
function createEntityFromTemplate() {
  void runTools((tools) => tools.openTemplates())
}

const createOptions = computed<ModelAddOption[]>(() => [
  { key: 'blank', title: '新增实体', description: '新建实体备用记录，再配置属性与关系', icon: Plus },
  {
    key: 'template',
    title: '从模板新建',
    description: loading.value ? '正在读取实体数据，请稍候' : entities.value.length ? '选择已发布模板快速创建' : '暂无可用于模板新建的实体',
    icon: ListTree,
    disabled: loading.value || !entities.value.length,
  },
])

async function chooseCreate(key: string) {
  addOpen.value = false
  await nextTick()
  if (key === 'template') createEntityFromTemplate()
  else createEntity()
}
async function editSelectedEntity() {
  if (!canEdit.value || !selectedId.value) return
  const entity = await loadDetail(selectedId.value)
  if (entity) {
    manualAsset.value = entity
    manualOpen.value = true
  }
}
async function retireSelectedEntity() {
  if (!canEdit.value || !selectedId.value) return
  const entity = await loadDetail(selectedId.value)
  if (entity) await runTools((tools) => tools.retireBusinessObject(entity))
}
function exportEntities() {
  saveJson('实体清单', sortedEntities.value)
}

const objectAssets = computed<Asset[]>(() => objects.value.map((object) => ({
  id: object.id,
  code: object.code,
  name: object.name,
  domain: 'BUSINESS',
  type: 'BUSINESS_OBJECT',
  status: 'ACTIVE',
  version: 1,
  orgId: '',
  attributes: { subject: object.subject },
})))

const toolGraph = computed<GraphData>(() => ({
  nodes: [...objectAssets.value, ...entities.value.map((entity) => details.value[String(entity.id)] || entity)],
  edges: relations.value.map((relation) => ({
    id: relation.id, sourceId: relation.sourceId, targetId: relation.targetId, type: relation.type,
  })),
}))

const diagramHeight = computed(() => Math.max(196, visibleRelationRows.value.length * 64 + 56))
function diagramNodeY(index: number): number {
  const count = visibleRelationRows.value.length || 1
  return diagramHeight.value / 2 + (index - (count - 1) / 2) * 64
}
function diagramLabelY(index: number): number {
  return (diagramHeight.value / 2 + diagramNodeY(index)) / 2
}
function diagramPath(row: RelationRow, index: number): string {
  const centerY = diagramHeight.value / 2
  const targetY = diagramNodeY(index)
  return row.outgoing
    ? `M234 ${centerY} C 330 ${centerY}, 400 ${targetY}, 510 ${targetY}`
    : `M510 ${targetY} C 400 ${targetY}, 330 ${centerY}, 234 ${centerY}`
}
function relationColor(row: RelationRow): string {
  return row.edge.type === 'DEPENDS_ON' ? '#aa7339' : '#447daf'
}
function relationMarker(row: RelationRow): string {
  return row.edge.type === 'DEPENDS_ON' ? 'url(#em-arrow-depends)' : 'url(#em-arrow-relates)'
}
function truncate(value: string, max: number): string {
  return value.length > max ? `${value.slice(0, max - 1)}…` : value
}

function exportDiagram(pdf: boolean) {
  if (!diagram.value) return
  const svg = diagram.value.cloneNode(true) as SVGSVGElement
  svg.setAttribute('xmlns', 'http://www.w3.org/2000/svg')
  svg.setAttribute('width', '760')
  if (!pdf) {
    download(new Blob([svg.outerHTML], { type: 'image/svg+xml;charset=utf-8' }), `${selectedEntity.value?.name || '实体'}关系.svg`)
    return
  }
  const win = window.open('', '_blank')
  if (!win) {
    window.alert('请允许弹窗后再打印')
    return
  }
  win.document.body.append(svg)
  win.print()
}

watch(() => props.baseline, () => {
  expandedSubjects.value = []
  expandedObjects.value = []
  expandedDomains.value = []
  domainDirectory.value = null
  domainDirectoryError.value = ''
  domainDirectoryBusy.value = false
  domainDirectoryAbort?.abort()
  void loadDomainDirectory()
  void loadWorkspace(true)
})
watch(() => props.refreshKey, () => {
  domainDirectory.value = null
  domainDirectoryError.value = ''
  domainDirectoryAbort?.abort()
  domainDirectoryBusy.value = false
  void loadDomainDirectory(true)
  void loadWorkspace(true)
})
watch(entityTree, async (tree) => {
  if (!tree) return
  await nextTick()
  tree.collapseAll()
})
watch(domainDirectory, async (data) => {
  if (!data || directoryMode.value !== 'business') return
  await nextTick()
  entityTree.value?.collapseAll()
  if (selectedEntity.value) expandPath(selectedEntity.value)
})
watch(() => props.view, (view) => {
  if (view === 'relations') {
    if (!selectedEntity.value) autoSelectRelationEntity()
  } else if (typeof route.query.asset !== 'string') {
    selectedId.value = ''
  }
})
watch(() => route.query.asset, (assetId) => {
  if (typeof assetId !== 'string' || !assetId) return
  const target = entityById.value.get(assetId)
  if (target) {
    selectedId.value = assetId
    expandPath(target)
  }
})
watch(
  [selectedId, () => props.view, () => (details.value[selectedId.value] ? selectedId.value : '')],
  ([id, view, loaded]) => {
    if (view === 'ledger' && id && !loaded && entityById.value.has(id)) void loadDetail(id)
  },
)

onMounted(() => {
  void loadWorkspace(false)
  void loadRelations(false)
  // 后台预取领域映射，切到业务逻辑构造时无需等待整批 ER 图纸。
  void loadDomainDirectory(false)
})
onBeforeUnmount(() => {
  loadSequence += 1
  relationSequence += 1
  detailSequence += 1
  domainDirectorySequence += 1
  loadAbort?.abort()
  relationAbort?.abort()
  detailAbort?.abort()
  domainDirectoryAbort?.abort()
})
</script>

<template>
  <div class="em-model">
    <ModelBar :metrics="entityMetrics" :readonly="historical">
      <template #actions>
      <div class="em-actions" role="group" aria-label="实体维护">
        <button type="button" class="button primary em-action-create" :disabled="!canEdit" @click="addOpen = true">
          <Plus :size="14" aria-hidden="true" />新增
        </button>
        <button v-if="canEdit" type="button" class="button" @click="standbyOpen = true">备用与待发布</button>
        <button v-if="canEdit" type="button" class="button" @click="importOpen = true"><Upload :size="14" aria-hidden="true" />导入清单</button>
        <button v-else type="button" class="button" disabled><Upload :size="14" aria-hidden="true" />导入清单</button>
        <button type="button" class="button" @click="exportEntities">
          <Download :size="14" aria-hidden="true" />导出清单
        </button>
      </div>
      </template>
    </ModelBar>
    <slot name="subnav" />

    <div v-if="loading" class="em-loading" role="status" aria-live="polite">
      <div class="em-loading-title"><span class="em-spinner" aria-hidden="true"></span>正在读取实体清单…</div>
      <div class="em-loading-grid" aria-hidden="true"><i v-for="n in 4" :key="n"></i></div>
    </div>
    <div v-else-if="error && !entities.length" class="em-load-error inline-error" role="alert">
      实体加载失败：{{ error }}
      <button type="button" class="link" @click="retryLoad">重试</button>
    </div>
    <div v-else class="em-layout">
      <DirectoryTree
        ref="entityTree"
        class="em-tree-panel"
        title="实体目录"
        :rows="entityDirRows"
        :total="entities.length"
        :selected-id="entityDirectorySelectedId"
        :meta="entityDirectoryMeta"
        :search-text="entityDirectorySearchText"
        :expand-only="entityDirectoryExpandOnly"
        :swap-key="`${directoryMode}:${domainDirectory ? 'ready' : 'loading'}:${baseline || 'current'}`"
        :context-menu="false"
        :search-placeholder="directorySearchPlaceholder"
        :empty-text="directoryMode === 'business' ? (domainDirectoryBusy ? '' : '当前暂无领域关联实体。') : '当前暂无实体数据。'"
        @select="onEntityDirectorySelect"
      >
        <template #after-head>
          <div class="em-directory-mode-wrap">
            <div class="segmented em-directory-modes" role="group" aria-label="实体目录构建方式">
              <button type="button" :aria-pressed="directoryMode === 'data'" @click="setDirectoryMode('data')">数据逻辑</button>
              <button type="button" :aria-pressed="directoryMode === 'business'" @click="setDirectoryMode('business')">业务逻辑</button>
            </div>
          </div>
        </template>
        <template #notice>
          <div v-if="directoryMode === 'business' && domainDirectoryBusy" class="em-dir-domain-state" role="status">
            <span class="em-spinner" aria-hidden="true"></span>正在构建业务领域目录…
          </div>
          <div v-else-if="directoryMode === 'business' && domainDirectoryError" class="em-dir-domain-state is-error" role="alert">
            <span>业务领域目录加载失败：{{ domainDirectoryError }}</span>
            <button type="button" class="link" @click="loadDomainDirectory(true)">重试</button>
          </div>
        </template>
      </DirectoryTree>

      <main class="em-main">
        <Transition name="model-view-swap" mode="out-in">
          <div :key="entityMainStateKey" class="em-main-state">
        <section v-if="view === 'relations'" class="em-rel-panel panel" aria-label="实体关系画布">
          <template v-if="selectedEntity">
            <header class="em-rel-head">
              <div class="em-rel-title">
                <RouterLink
                  v-if="selectedObjectRef"
                  class="em-object-chip is-link"
                  :style="{ '--em-dot': subjectColor(selectedSubjectName) }"
                  :to="{ path: '/business', query: { tab: 'object', asset: String(selectedObjectRef.id) } }"
                  :title="`查看业务对象：${selectedBusinessObject}`"
                >
                  <i></i>{{ selectedBusinessObject }}
                </RouterLink>
                <span v-else class="em-object-chip" :style="{ '--em-dot': subjectColor(selectedSubjectName) }">
                  <i></i>{{ selectedBusinessObject }}
                </span>
                <span v-if="isCoreEntity(selectedEntity)" class="em-core-badge">核心实体</span>
                <code>{{ selectedEntity.code }}</code>
                <h2>{{ selectedEntity.name }}</h2>
              </div>
              <div class="em-rel-actions">
                <button type="button" class="button" :disabled="!relationRows.length" @click="exportDiagram(false)">
                  <Download :size="14" aria-hidden="true" />导出 SVG
                </button>
                <button type="button" class="button" :disabled="!relationRows.length" @click="exportDiagram(true)">
                  <Printer :size="14" aria-hidden="true" />打印 / PDF
                </button>
              </div>
            </header>
            <div v-if="relationsError" class="em-rel-error inline-error" role="alert">
              关系加载失败：{{ relationsError }}
              <button type="button" class="link" @click="loadRelations(true)">重试</button>
            </div>
            <div v-else-if="relationsLoading && !relations.length" class="em-rel-loading" role="status" aria-live="polite">
              <span class="em-spinner" aria-hidden="true"></span>正在加载实体关系…
            </div>
            <template v-else-if="relationRows.length">
              <div v-if="relationRows.length > 4" class="em-rel-toolbar">
                <div class="em-rel-filters" role="group" aria-label="关系类型筛选">
                  <button type="button" :aria-pressed="relationTypeFilter === 'ALL'" @click="relationTypeFilter = 'ALL'">全部 <b>{{ relationRows.length }}</b></button>
                  <button type="button" :aria-pressed="relationTypeFilter === 'RELATES_TO'" @click="relationTypeFilter = 'RELATES_TO'"><i class="em-type-dot is-relates" aria-hidden="true"></i>关联 <b>{{ relationTypeCounts.relates }}</b></button>
                  <button type="button" :aria-pressed="relationTypeFilter === 'DEPENDS_ON'" @click="relationTypeFilter = 'DEPENDS_ON'"><i class="em-type-dot is-depends" aria-hidden="true"></i>依赖 <b>{{ relationTypeCounts.depends }}</b></button>
                </div>
                <label class="em-rel-search">
                  <Search :size="13" aria-hidden="true" />
                  <input v-model="relationQuery" type="search" placeholder="筛选实体或关系" aria-label="筛选关联实体或关系" />
                  <button v-if="relationQuery" type="button" aria-label="清空关系筛选" @click="relationQuery = ''"><X :size="12" aria-hidden="true" /></button>
                </label>
              </div>
              <div v-if="filteredRelationRows.length" class="em-diagram-scroll">
                <svg ref="diagram" class="em-diagram" :viewBox="`0 0 760 ${diagramHeight}`" role="img" :aria-label="`${selectedEntity.name} 的直接关系`">
                  <defs>
                    <marker id="em-arrow-depends" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
                      <path d="M0 0 L10 5 L0 10 Z" fill="#aa7339" />
                    </marker>
                    <marker id="em-arrow-relates" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
                      <path d="M0 0 L10 5 L0 10 Z" fill="#447daf" />
                    </marker>
                  </defs>
                  <g v-for="(row, index) in visibleRelationRows" :key="row.key">
                    <path :d="diagramPath(row, index)" fill="none" :stroke="relationColor(row)" stroke-width="2.1" stroke-linecap="round" :marker-end="relationMarker(row)" />
                    <g>
                      <rect x="347" :y="diagramLabelY(index) - 10" width="46" height="20" rx="10" fill="#ffffff" :stroke="relationColor(row)" stroke-opacity="0.38" />
                      <text x="370" :y="diagramLabelY(index) + 3.5" text-anchor="middle" :fill="relationColor(row)" font-size="10.5" font-weight="700">{{ row.relationLabel }}</text>
                    </g>
                    <g class="em-diagram-node" role="button" tabindex="0" cursor="pointer" @click="selectEntity(row.other)" @keydown.enter="selectEntity(row.other)">
                      <title>{{ row.other.name }} · {{ row.other.code }} · {{ row.relationName || row.relationLabel }}</title>
                      <rect x="510" :y="diagramNodeY(index) - 25" width="232" height="50" rx="11" fill="#fff" stroke="#d4dfeb" stroke-width="1.2" />
                      <text x="626" :y="diagramNodeY(index) - 1" text-anchor="middle" fill="#24384e" font-size="13.5" font-weight="600">{{ truncate(row.other.name, 16) }}</text>
                      <text x="626" :y="diagramNodeY(index) + 17" text-anchor="middle" fill="#8797a8" font-size="10.5">{{ row.other.code }}</text>
                    </g>
                  </g>
                  <g>
                    <rect x="18" :y="diagramHeight / 2 - 36" width="216" height="72" rx="14" fill="#fff6f1" stroke="#d08b68" stroke-width="1.5" />
                    <rect x="18" :y="diagramHeight / 2 - 19" width="3.5" height="38" rx="1.75" fill="#b75b36" />
                    <text x="130" :y="diagramHeight / 2 - 1" text-anchor="middle" fill="#7c3c22" font-size="15" font-weight="700">{{ truncate(selectedEntity.name, 13) }}</text>
                    <text x="130" :y="diagramHeight / 2 + 20" text-anchor="middle" fill="#a87761" font-size="10.5">{{ selectedEntity.code }}</text>
                  </g>
                </svg>
              </div>
              <p v-else class="em-empty">没有符合筛选的关系</p>
              <div v-if="filteredRelationRows.length > 8" class="em-rel-foot">
                <span>显示 {{ visibleRelationRows.length }} / {{ filteredRelationRows.length }} 条</span>
                <button type="button" class="link" @click="showAllRelations = !showAllRelations">{{ showAllRelations ? '收起' : `展开全部 ${filteredRelationRows.length} 条` }}</button>
              </div>
            </template>
            <p v-else class="em-empty">暂无直接关系</p>
          </template>
          <p v-else class="em-empty">未选择实体</p>
        </section>

        <template v-else-if="selectedEntity">
          <div class="em-backrow">
            <button type="button" class="em-back" @click="showAllEntities">
              <ArrowLeft :size="14" aria-hidden="true" />返回列表
            </button>
          </div>
          <article class="em-detail panel">
            <header class="em-detail-head">
              <div class="em-detail-topline">
                <div class="em-tags">
                  <RouterLink
                    v-if="selectedObjectRef"
                    class="em-object-chip is-link"
                    :style="{ '--em-dot': subjectColor(selectedGroup?.subject || '') }"
                    :to="{ path: '/business', query: { tab: 'object', asset: String(selectedObjectRef.id) } }"
                    :title="`查看业务对象：${selectedBusinessObject}`"
                  ><i></i>{{ selectedBusinessObject }}</RouterLink>
                  <span v-else class="em-object-chip" :style="{ '--em-dot': subjectColor(selectedGroup?.subject || '') }"><i></i>{{ selectedBusinessObject }}</span>
                  <span v-if="isCoreEntity(selectedEntity)" class="em-core-badge">核心实体</span>
                  <code>{{ selectedEntity.code }}</code>
                </div>
                <div class="em-detail-actions">
                  <button type="button" class="button" @click="goRelations"><Network :size="14" aria-hidden="true" />关系画布</button>
                  <RouterLink v-if="entityErRoute" class="button" :to="entityErRoute">
                    <FileImage :size="14" aria-hidden="true" />跳转到ER图
                  </RouterLink>
                  <button type="button" class="button em-edit-btn" :disabled="!canEdit" @click="editSelectedEntity">
                    <Pencil :size="14" aria-hidden="true" />编辑实体
                  </button>
                  <button type="button" class="button em-retire-btn" :disabled="!canEdit" @click="retireSelectedEntity">
                    <Trash2 :size="14" aria-hidden="true" />申请退役
                  </button>
                </div>
              </div>
              <h2>{{ selectedEntity.name }}</h2>
              <div class="em-purpose"><span>目的</span><p>{{ selectedPurpose }}</p></div>
            </header>
            <dl class="em-facts">
              <div>
                <dt>所属业务对象</dt>
                <dd>
                  <RouterLink
                    v-if="selectedObjectRef"
                    class="em-object-fact-link"
                    :to="{ path: '/business', query: { tab: 'object', asset: String(selectedObjectRef.id) } }"
                    :title="`查看业务对象：${selectedBusinessObject}`"
                  >{{ selectedBusinessObject }}</RouterLink>
                  <template v-else>{{ selectedBusinessObject }}</template>
                </dd>
              </div>
              <div><dt>实施方式</dt><dd>{{ entityMode(selectedEntity) }}</dd></div>
              <div><dt>来源标记</dt><dd>{{ entityAction(selectedEntity) }}</dd></div>
              <div><dt>直接关系</dt><dd>{{ relationsLoading ? '…' : relationRows.length }} 个</dd></div>
            </dl>
            <div v-if="detailError && !selectedDetail" class="em-detail-load-error inline-error" role="alert">
              详情加载失败：{{ detailError }}
              <button type="button" class="link" @click="loadDetail(selectedId, true)">重试</button>
            </div>
            <div v-else-if="detailLoading && !selectedDetail" class="em-detail-loading" role="status" aria-live="polite">
              <span class="em-spinner" aria-hidden="true"></span>正在读取实体属性…
            </div>
            <div v-else class="em-detail-body">
              <section class="em-prose">
                <h3><span class="em-mark" aria-hidden="true"></span>定义</h3>
                <p>{{ selectedDefinition || '—' }}</p>
              </section>
              <section class="em-prose">
                <h3><span class="em-mark is-warm" aria-hidden="true"></span>范围</h3>
                <p>{{ selectedScope || '—' }}</p>
              </section>
            </div>
            <EntityErSource :asset-id="selectedId" :baseline-id="baseline || ''" @loaded="erSourceOccurrences = $event" />
            <section class="em-related">
              <header class="em-related-head">
                <h3>关联实体 <small>{{ relationsLoading ? '加载中…' : `${relationRows.length} 个` }}</small></h3>
                <button v-if="relationRows.length" type="button" class="link" @click="goRelations">在关系画布中查看 →</button>
              </header>
              <div v-if="relationsError" class="em-rel-error inline-error" role="alert">
                关系加载失败：{{ relationsError }}
                <button type="button" class="link" @click="loadRelations(true)">重试</button>
              </div>
              <div v-else-if="relationsLoading && !relations.length" class="em-rel-loading" role="status"><span class="em-spinner" aria-hidden="true"></span>正在加载关系…</div>
              <div v-else-if="relationRows.length" class="em-related-list">
                <button v-for="row in relationRows" :key="row.key" type="button" class="em-related-row" @click="selectEntity(row.other)">
                  <span class="em-related-dir" aria-hidden="true">{{ row.outgoing ? '→' : '←' }}</span>
                  <span class="em-related-name">{{ row.other.name }}</span>
                  <span class="em-related-type">{{ row.relationLabel }}</span>
                </button>
              </div>
              <p v-else class="em-empty">暂无直接关系</p>
            </section>
          </article>
        </template>

        <template v-else>
          <section class="em-list panel" aria-label="实体列表">
            <header class="em-list-head">
              <div>
                <h2>{{ normalizedQuery ? '搜索结果' : '实体列表' }}</h2>
                <span class="em-list-count">{{ sortedEntities.length }} 个实体</span>
              </div>
              <span v-if="normalizedQuery" class="em-query-tag">
                “{{ query.trim() }}”
                <button type="button" aria-label="清空搜索" @click="clearQuery"><X :size="12" aria-hidden="true" /></button>
              </span>
            </header>
            <ModelSearchWindow v-model="query" v-model:conditions="searchConditions" :fields="PDS_SEARCH_FIELDS" :placeholder="listSearchPlaceholder" />
            <div class="filter em-list-filters">
              <ModelSelect v-model="entityObjectFilter" class="model-filter-select" :options="entityObjectFilterOptions" aria-label="按业务对象筛选" />
              <ModelSelect v-model="entityCoreFilter" class="model-filter-select" :options="entityCoreFilterOptions" aria-label="按核心实体筛选" />
              <span class="em-list-count">{{ sortedEntities.length }} 个实体</span>
            </div>
            <div class="simple-list-scroll">
              <ModelPdsList :rows="entityListRows" empty-text="未找到匹配的实体" @select="selectEntityRow" />
            </div>
            <div v-if="sortedEntities.length > pageSize" class="em-pagination">
              <Pagination v-model:page="page" v-model:page-size="pageSize" :total="sortedEntities.length" :sizes="[12, 24, 36, 48]" />
            </div>
          </section>
        </template>
          </div>
        </Transition>
      </main>
    </div>

    <BusinessMap
      v-if="entities.length"
      ref="toolsRef"
      :graph="toolGraph"
      :types="props.types.length ? props.types : ['ENTITY']"
      :editor="editor"
      :historical="historical"
      :relations="true"
      tools-only
    />
    <ModelRowPreview v-if="previewRow" :row="previewRow" @close="previewRow = null" @go="goEntityPreview" />
    <ModelAddDrawer v-model="addOpen" :options="createOptions" @select="chooseCreate" />
    <ModelImportDrawer v-model="importOpen" model-label="实体" model-type="ENTITY" />
    <ModelEditDrawer v-model="manualOpen" model="ENTITY" :asset="manualAsset" :historical="historical" />
    <ModelStandbyDrawer v-model="standbyOpen" title="实体模型 · 备用与待发布" :types="['ENTITY']" :editor="editor" />
  </div>
</template>

<style scoped>
.em-model { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.em-model button { transition: background-color 0.18s ease, color 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease, transform 0.16s ease, filter 0.18s ease, opacity 0.18s ease; }
.em-model button:active:not(:disabled) { transform: scale(0.985); }
.em-model button:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 2px; }
.em-topbar { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; min-height: 30px; }
.em-stats { display: flex; align-items: center; flex-wrap: wrap; gap: 5px 9px; color: #6f8195; font-size: 12px; }
.em-stats b { color: #21364d; font-size: 16px; font-variant-numeric: tabular-nums; margin-right: 2px; }
.em-stats i { width: 1px; height: 11px; background: #dbe4ed; }
.em-history-tag { padding: 1px 7px; border-radius: 999px; background: #fff7e6; color: #9a6a1c; font-size: 11px; }
.em-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; margin-left: auto; }
.em-actions .button { min-height: 31px; padding: 4px 10px; font-size: 12px; }
.em-actions .button:disabled, .em-detail-actions .button:disabled { opacity: 0.55; cursor: not-allowed; }
.em-loading { display: grid; gap: 14px; padding: 18px 20px 22px; border: 1px solid #e4eaf1; border-radius: 12px; background: #fff; }
.em-loading-title { display: flex; align-items: center; gap: 8px; color: #3f5268; font-size: 13px; }
.em-spinner { display: inline-block; flex: none; width: 16px; height: 16px; border: 2px solid #d8e3ee; border-top-color: #4b7bb5; border-radius: 50%; animation: em-spin 0.8s linear infinite; }
.em-loading-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.em-loading-grid i { display: block; height: 108px; border-radius: 10px; background: linear-gradient(90deg, #eef2f7 25%, #f8fafc 37%, #eef2f7 63%); background-size: 400% 100%; animation: em-shimmer 1.5s ease infinite; }
.em-load-error { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.em-layout { display: grid; grid-template-columns: 280px minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.em-side { display: flex; flex-direction: column; position: sticky; top: 72px; max-height: calc(100vh - 86px); overflow: hidden; min-width: 0; }
.em-side-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 3px 8px; padding: 13px 14px 8px; }
.em-side-head strong { font-size: 13.5px; color: #27394d; }
.em-side-total { margin-left: 7px; color: #8997a8; font-size: 11.5px; }
.em-side-tools { display: inline-flex; align-items: center; gap: 8px; }
.em-side-tools .link { display: inline-flex; align-items: center; justify-content: center; min-height: 26px; padding: 0 5px; border-radius: 5px; color: #8c6c49; font-size: 12px; white-space: nowrap; }
.em-side-tools .link:hover { color: var(--action); background: #fbf6ef; }
.em-tree-panel { position: sticky; top: 72px; max-height: calc(100dvh - 86px); min-height: 0; }
.em-directory-mode-wrap { flex: 0 0 100%; padding: 5px 12px 2px; box-sizing: border-box; }
.em-directory-modes { display: flex; width: 100%; }
.em-directory-modes button { flex: 1 1 50%; min-width: 0; justify-content: center; padding: 6px 8px; font-size: 11.5px; white-space: nowrap; }
.em-dir-subject.is-domain .em-dir-dot { background: #b56e50; }
.em-dir-subject.is-domain.is-unassigned .em-dir-dot { background: #9aa7b5; }
.em-dir-domain-state { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin: 8px 4px; color: #7f8fa2; font-size: 12px; line-height: 1.65; }
.em-dir-domain-state.is-error { color: #9b4d45; }
.em-dir-domain-state .em-spinner { width: 13px; height: 13px; border-width: 1.5px; }
.em-search { display: flex; align-items: center; gap: 6px; margin: 0 10px 8px; padding: 0 8px; border: 1px solid #dce4ed; border-radius: 8px; background: #fff; transition: border-color 0.18s ease, box-shadow 0.18s ease; }
.em-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.em-search > svg { flex: none; color: #8d9aab; }
.em-search input { flex: 1; min-width: 0; height: 32px; border: 0; outline: 0; background: transparent; color: #2f4054; font-size: 12.5px; }
.em-search input::placeholder { color: #a0aab7; }
.em-search > button { display: inline-grid; place-items: center; width: 21px; height: 21px; padding: 0; border: 0; border-radius: 4px; background: none; color: #97a3b1; cursor: pointer; }
.em-search > button:hover { background: #f1f4f8; color: #526275; }
.em-side-scroll { flex: 1; min-height: 220px; overflow: auto; padding: 2px 8px 8px; display: grid; align-content: start; gap: 2px; }
.em-side-caption { display: flex; justify-content: space-between; padding: 3px 6px; color: #8997a7; font-size: 11.5px; }
.em-side-caption b { color: #5d6f83; font-weight: 600; }
.em-side-empty { margin: 8px 4px; color: #8a98a8; font-size: 12px; line-height: 1.75; }
.em-dir-root { display: flex; align-items: center; gap: 7px; width: 100%; min-height: 34px; padding: 5px 7px; border: 0; border-radius: 6px; background: none; color: #37485c; font: inherit; font-size: 12.5px; text-align: left; cursor: pointer; }
.em-dir-root > svg { flex: none; color: #8293a7; }
.em-dir-root > span { flex: 1; }
.em-dir-root b { color: #748398; font-size: 11.5px; font-variant-numeric: tabular-nums; }
.em-dir-root:hover { background: #f5f8fb; }
.em-dir-root.is-active { background: #eef5fc; color: #214c7b; font-weight: 600; }
.em-dir-root.is-active > svg, .em-dir-root.is-active b { color: #214c7b; }
.em-dir-subject-group { display: grid; gap: 1px; }
.em-dir-subject { display: flex; align-items: center; gap: 5px; width: 100%; min-height: 32px; padding: 4px 6px; border: 0; border-radius: 6px; background: none; color: #2e4155; font: inherit; font-size: 12.5px; font-weight: 600; text-align: left; cursor: pointer; }
.em-dir-subject:hover { background: #f5f8fb; }
.em-dir-subject > svg { flex: none; color: #9caab9; }
.em-dir-subject-name { flex: 1; min-width: 0; }
.em-dir-subject b { color: #7c8b9c; font-size: 11px; font-weight: 500; font-variant-numeric: tabular-nums; }
.em-dir-dot { flex: none; width: 9px; height: 9px; border-radius: 3px; }
.em-dir-sub-body { display: grid; gap: 1px; margin: 1px 0 3px 12px; padding-left: 4px; border-left: 1px dashed #dbe4ee; }
.em-dir-object { display: flex; align-items: center; gap: 4px; width: 100%; min-height: 29px; padding: 3px 5px; border: 0; border-radius: 5px; background: none; color: #4a5e74; font: inherit; font-size: 12px; text-align: left; cursor: pointer; }
.em-dir-object:hover { background: #f5f8fb; color: #2e435a; }
.em-dir-object > svg { flex: none; color: #a8b4c2; }
.em-dir-object-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.em-dir-object b { color: #8c99a9; font-size: 10.5px; font-weight: 500; font-variant-numeric: tabular-nums; }
.em-dir-object.is-active { color: #214c7b; }
.em-dir-children { display: grid; gap: 1px; margin: 1px 0 3px 13px; padding-left: 4px; border-left: 1px dashed #dbe4ee; animation: em-dir-in 0.2s cubic-bezier(0.22, 0.61, 0.36, 1) both; }
.em-dir-entity { display: flex; align-items: center; gap: 4px; width: 100%; min-height: 27px; padding: 3px 6px; border: 0; border-radius: 5px; background: none; color: #53687d; font: inherit; font-size: 11.5px; text-align: left; cursor: pointer; }
.em-dir-entity:hover { background: #f5f8fb; color: #2e435a; }
.em-dir-entity.is-selected { background: #eef5fc; color: #1f4f7d; font-weight: 600; }
.em-dir-entity-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.em-core-dot { flex: none; padding: 0 4px; border-radius: 4px; background: #fff1ea; color: #b1502e; font-size: 9px; line-height: 1.6; font-weight: 600; }
.em-search-item { display: grid; gap: 2px; width: 100%; padding: 6px 7px; border: 0; border-radius: 6px; background: none; color: #33475c; font: inherit; text-align: left; cursor: pointer; }
.em-search-item:hover { background: #f5f8fb; }
.em-search-item.is-selected { background: #eef5fc; color: #1f4f7d; }
.em-search-name { display: flex; align-items: center; gap: 4px; font-size: 12px; font-weight: 600; }
.em-search-item small { color: #8c99a9; font-size: 10.5px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.em-main { display: block; min-width: 0; }
.em-main-state { display: block; min-width: 0; }
.em-list { padding: 0; overflow: hidden; }
.em-list-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 15px 17px 11px; border-bottom: 1px solid #edf1f6; }
.em-list-head > div { display: flex; align-items: baseline; gap: 7px; }
.em-list-head h2 { margin: 0; color: #22384e; font-size: 16px; font-weight: 600; line-height: 1.4; }
.em-list-count { color: #8a97a8; font-size: 11.5px; }
.em-query-tag { display: inline-flex; align-items: center; gap: 4px; padding: 2px 7px; border-radius: 999px; background: #f1f6fb; color: #4c6680; font-size: 11px; }
.em-query-tag button { display: inline-grid; place-items: center; width: 17px; height: 17px; padding: 0; border: 0; border-radius: 50%; background: none; color: #72859b; cursor: pointer; }
.em-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; padding: 12px 14px 4px; }
.em-card { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; min-width: 0; padding: 12px 13px; border: 1px solid #e3eaf2; border-radius: 10px; background: #fff; color: #24384e; font: inherit; text-align: left; cursor: pointer; }
.em-card:hover { border-color: #b8cce0; box-shadow: 0 4px 14px rgba(31, 64, 102, 0.08); transform: translateY(-1px); }
.em-card-top { display: flex; align-items: center; justify-content: space-between; gap: 6px; width: 100%; }
.em-object-chip { display: inline-flex; align-items: center; gap: 5px; max-width: 100%; padding: 1px 7px; border-radius: 999px; background: #f3f6fa; color: #50677f; font-size: 10.5px; line-height: 1.7; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.em-object-chip i { flex: none; width: 6px; height: 6px; border-radius: 2px; background: var(--em-dot, #748398); }
.em-object-chip.is-link { text-decoration: none; cursor: pointer; transition: background-color 0.16s ease, color 0.16s ease; }
.em-object-chip.is-link:hover { background: #e8f1fa; color: #2c5a86; }
.em-object-chip.is-link:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; }
.em-object-fact-link { color: #2f5f88; text-decoration: none; border-bottom: 1px dashed #9bb6cf; transition: color 0.16s ease, border-color 0.16s ease; }
.em-object-fact-link:hover { color: #a33d30; border-bottom-color: #b44b3d; }
.em-object-fact-link:focus-visible { outline: 2px solid rgba(79, 123, 181, 0.45); outline-offset: 1px; border-radius: 2px; }
.em-card-core { flex: none; padding: 1px 6px; border-radius: 4px; background: #fff1ea; color: #ae4f2e; font-size: 10px; font-weight: 600; }
.em-card strong { font-size: 14px; line-height: 1.45; color: #20364c; }
.em-card p { margin: 0; color: #6c7f94; font-size: 11.5px; line-height: 1.7; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; min-height: 39px; }
.em-card-foot { display: flex; align-items: center; gap: 7px; width: 100%; margin-top: 2px; color: #8a98a9; font-size: 10.5px; }
.em-card-foot code { font-family: var(--font-mono); font-size: 10px; color: #94a2b2; }
.em-card-link { margin-left: auto; color: #8b6a45; font-weight: 600; }
.em-empty { margin: 0; padding: 26px 16px; text-align: center; color: #8c99a9; font-size: 12px; }
.em-pagination { margin: 4px 14px 0; }
.em-pagination :deep(.pagination-bar) { padding: 10px 2px 6px; gap: 8px; border-top: 1px solid #edf1f6; color: #8795a7; font-size: 11px; }
.em-pagination :deep(.pagination-actions) { gap: 5px; }
.em-pagination :deep(.pagination-actions .button) { min-height: 28px; padding: 2px 9px; }
.em-pagination :deep(.pagination-actions select) { min-height: 28px; font-size: 11.5px; }
.em-backrow { display: flex; padding: 0 2px; }
.em-back { display: inline-flex; align-items: center; gap: 4px; padding: 0; border: 0; background: none; color: #8a6a45; font: inherit; font-size: 12px; cursor: pointer; }
.em-back:hover { color: var(--action); }
.em-detail { overflow: hidden; }
.em-detail-head { padding: 16px 18px 14px; border-bottom: 1px solid #edf1f6; background: linear-gradient(120deg, #f7f9fc, #fff); }
.em-detail-topline { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px 12px; flex-wrap: wrap; }
.em-tags { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }
.em-tags code { color: #8191a4; font-family: var(--font-mono); font-size: 10.5px; }
.em-core-badge { padding: 1px 7px; border-radius: 999px; background: #fff1ea; color: #ab4f2f; font-size: 10.5px; font-weight: 600; line-height: 1.7; }
.em-detail-actions { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-left: auto; }
.em-detail-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; background: rgba(255, 255, 255, 0.75); }
.em-retire-btn { color: #a13b3b; }
.em-retire-btn:hover:not(:disabled) { border-color: #e4b7b7; background: #fff5f5; color: #a22323; }
.em-detail-head h2 { margin: 11px 0 8px; color: #20364c; font-size: 24px; line-height: 1.35; }
.em-purpose { display: flex; align-items: flex-start; gap: 8px; }
.em-purpose > span { flex: none; padding: 1px 7px; border-radius: 4px; background: #edf4fb; color: #3e6a98; font-size: 10.5px; font-weight: 600; line-height: 17px; }
.em-purpose p { margin: 0; color: #4e6278; font-size: 12.5px; line-height: 1.8; }
.em-facts { display: grid; grid-template-columns: 1.1fr 0.8fr 0.8fr 0.7fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.em-facts > div { padding: 11px 16px; border-right: 1px solid #edf1f6; min-width: 0; }
.em-facts > div:last-child { border-right: 0; }
.em-facts dt { color: #8b99aa; font-size: 10.5px; line-height: 1.5; }
.em-facts dd { margin: 4px 0 0; color: #2e445a; font-size: 12.5px; line-height: 1.6; overflow-wrap: anywhere; }
.em-detail-body { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); border-bottom: 1px solid #edf1f6; }
.em-prose { padding: 15px 17px 16px; min-width: 0; }
.em-prose + .em-prose { border-left: 1px solid #edf1f6; }
.em-prose h3 { display: flex; align-items: center; gap: 6px; margin: 0 0 7px; color: #273d54; font-size: 13px; }
.em-mark { width: 3px; height: 13px; border-radius: 2px; background: #b2543b; }
.em-mark.is-warm { background: #a47b4e; }
.em-prose p { margin: 0; color: #52677d; font-size: 12px; line-height: 1.85; white-space: pre-wrap; overflow-wrap: anywhere; }
.em-detail-loading, .em-detail-load-error { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; padding: 16px 17px; min-height: 62px; box-sizing: border-box; color: #8795a7; font-size: 12px; border-bottom: 1px solid #edf1f6; }
.em-related { padding: 14px 17px 16px; }
.em-related-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 9px; flex-wrap: wrap; }
.em-related-head h3 { margin: 0; color: #273d54; font-size: 13px; }
.em-related-head small { margin-left: 4px; color: #8c99aa; font-size: 10.5px; font-weight: 500; }
.em-related-list { display: flex; flex-wrap: wrap; gap: 6px; }
.em-related-row { display: inline-flex; align-items: center; gap: 5px; max-width: 100%; padding: 4px 8px; border: 1px solid #e1e8f0; border-radius: 7px; background: #f9fbfd; color: #40586f; font: inherit; font-size: 11.5px; cursor: pointer; }
.em-related-row:hover { border-color: #bdd0e2; background: #f2f8fd; color: #224f7c; }
.em-related-dir { color: #a16a49; font-size: 11px; }
.em-related-name { max-width: 190px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.em-related-type { color: #8d9aab; font-size: 10.5px; }
.em-rel-loading { display: flex; align-items: center; gap: 7px; padding: 8px 0; color: #8795a7; font-size: 11.5px; }
.em-rel-error { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 11.5px; }
.em-rel-panel { min-height: 300px; display: flex; flex-direction: column; overflow: hidden; }
.em-rel-head { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 10px; padding: 15px 17px 12px; border-bottom: 1px solid #edf1f6; background: linear-gradient(120deg, #f7fafc, #fff); }
.em-rel-title { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; min-width: 0; }
.em-rel-title code { color: #8796a7; font-family: var(--font-mono); font-size: 10.5px; }
.em-rel-title h2 { flex-basis: 100%; margin: 5px 0 0; color: #20364c; font-size: 22px; line-height: 1.35; }
.em-rel-actions { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-left: auto; }
.em-rel-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; }
.em-rel-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px; padding: 8px 15px; border-bottom: 1px solid #edf1f6; background: #fff; }
.em-rel-filters { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; }
.em-rel-filters button { display: inline-flex; align-items: center; gap: 5px; height: 27px; padding: 0 9px; border: 1px solid #e0e8f0; border-radius: 999px; background: #fff; color: #63788e; font: inherit; font-size: 11.5px; cursor: pointer; }
.em-rel-filters button b { color: #8a9aaa; font-size: 10.5px; font-weight: 600; font-variant-numeric: tabular-nums; }
.em-rel-filters button[aria-pressed='true'] { border-color: #9cbad5; background: #edf5fc; color: #24547e; }
.em-rel-filters button[aria-pressed='true'] b { color: #24547e; }
.em-type-dot { flex: none; width: 7px; height: 7px; border-radius: 50%; }
.em-type-dot.is-relates { background: #447daf; }
.em-type-dot.is-depends { background: #aa7339; }
.em-rel-search { display: flex; align-items: center; gap: 5px; margin-left: auto; padding: 0 8px; border: 1px solid #dde6ef; border-radius: 8px; background: #fff; transition: border-color 0.18s ease, box-shadow 0.18s ease; }
.em-rel-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.em-rel-search > svg { flex: none; color: #8d9aa9; }
.em-rel-search input { width: 172px; height: 27px; border: 0; outline: 0; background: transparent; color: #365169; font-size: 11.5px; }
.em-rel-search input::placeholder { color: #99a8b8; }
.em-rel-search > button { display: inline-grid; place-items: center; width: 18px; height: 18px; padding: 0; border: 0; border-radius: 50%; background: none; color: #8b9aad; cursor: pointer; }
.em-rel-search > button:hover { background: #eef4fa; color: #4e6b86; }
.em-diagram-scroll { flex: 1; max-height: min(64vh, 590px); overflow: auto; padding: 6px 4px 2px; background-color: #fbfcfe; background-image: radial-gradient(#dce6f0 1px, transparent 1px); background-size: 18px 18px; }
.em-diagram { display: block; width: 100%; height: auto; min-width: 560px; }
.em-diagram-node rect { transition: fill 0.18s ease, stroke 0.18s ease; }
.em-diagram-node:hover rect, .em-diagram-node:focus-visible rect { fill: #f2f8fe; stroke: #9bb8d3; }
.em-diagram-node:focus-visible { outline: none; }
.em-rel-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 7px 16px 8px; border-top: 1px solid #edf1f6; background: #fff; color: #8796a7; font-size: 11px; }
.em-rel-foot .link { color: #587fa2; font-size: 11.5px; }
.em-rel-panel > .em-rel-loading { padding: 16px 17px; }
.em-rel-panel .em-empty { flex: 1; display: flex; align-items: center; justify-content: center; min-height: 280px; }
@keyframes em-shimmer { 0% { background-position: 100% 0; } 100% { background-position: 0 0; } }
@keyframes em-spin { to { transform: rotate(360deg); } }
@keyframes em-dir-in { from { opacity: 0; transform: translateY(-4px); } to { opacity: 1; transform: translateY(0); } }
@media (max-width: 1180px) { .em-layout { grid-template-columns: 250px minmax(0, 1fr); } }
@media (max-width: 900px) {
  .em-layout { grid-template-columns: minmax(0, 1fr); }
  .em-side { position: static; max-height: 48vh; }
  .em-grid { grid-template-columns: minmax(0, 1fr); }
  .em-detail-body { grid-template-columns: minmax(0, 1fr); }
  .em-prose + .em-prose { border-left: 0; border-top: 1px solid #edf1f6; }
  .em-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .em-facts > div:nth-child(2) { border-right: 0; }
  .em-facts > div:nth-child(-n + 2) { border-bottom: 1px solid #edf1f6; }
}
@media (prefers-reduced-motion: reduce) {
  .em-model *, .em-model *::before, .em-model *::after { animation-duration: 0.01ms !important; animation-iteration-count: 1 !important; transition-duration: 0.01ms !important; }
}
</style>
