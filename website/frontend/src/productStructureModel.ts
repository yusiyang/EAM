import { ref, shallowRef } from 'vue'
import { api, errorText, type Asset, type Data } from './api'
import { label } from './ui'
import type {
  ProductComponent,
  ProductCondition,
  ProductConditionConfig,
  ProductGroupInfo,
  ProductInfoDefinition,
  ProductLineInfo,
  ProductStructureCatalog,
} from './productStructureTypes'

export interface ProductFieldBinding {
  label: string
  value: string
  source: string
  derived?: boolean
  hint?: string
}

export interface InstantiationConditionLink {
  token: string
  condition?: ProductCondition
  configuration?: ProductConditionConfig
}

export interface ProductStructureExtension {
  productCode: string
  componentIds: string[]
  components: ProductComponent[]
  componentConditions: ProductCondition[]
  instantiationConditions: InstantiationConditionLink[]
  infos: ProductInfoDefinition[]
}

export type ProductStructureDetailKind = 'component' | 'condition' | 'info'

export interface ProductStructureSelection {
  kind: ProductStructureDetailKind
  id: string
  productCode?: string
}

export interface ProductStructureModel {
  catalog: ProductStructureCatalog
  products: Asset[]
  productByCode: Map<string, Asset>
  extensionsByCode: Map<string, ProductStructureExtension>
  componentProducts: Map<string, Asset[]>
  infoProducts: Map<string, Asset[]>
  conditionReferences: Map<string, Asset[]>
}

interface BackendRelation {
  id: string
  sourceId: string
  sourceCode: string
  sourceName: string
  targetId: string
  targetCode: string
  targetName: string
  type: string
  relationKey: string
  metadata?: ProductConditionConfig | null
}

interface BackendProductStructure {
  baselineId: string | null
  categories: Asset[]
  components: Asset[]
  conditions: Asset[]
  infos: Asset[]
  productComponents: BackendRelation[]
  componentConditions: BackendRelation[]
  productInfos: BackendRelation[]
  conditionConfigurations: BackendRelation[]
  productOrder: string[]
}

export const productStructureCatalog = shallowRef<ProductStructureCatalog>(emptyCatalog())
export const productStructureLoading = ref(false)
export const productStructureError = ref('')
export const productStructureBaselineId = ref<string | null>(null)

let inflight: Promise<ProductStructureCatalog> | null = null
let inflightKey = ''
let requestTicket = 0

function emptyCatalog(): ProductStructureCatalog {
  return {
    baselineId: null,
    lines: [],
    groups: [],
    components: [],
    conditions: [],
    infos: [],
    productOrder: [],
    productComponents: {},
    componentConditions: {},
    productInfos: {},
    componentProducts: {},
    infoProducts: {},
    configurations: {},
  }
}

function text(value: unknown): string {
  return value == null ? '' : String(value)
}

function append(map: Record<string, string[]>, key: string, value: string) {
  if (!key || !value) return
  const list = (map[key] ||= [])
  if (!list.includes(value)) list.push(value)
}

function convert(view: BackendProductStructure): ProductStructureCatalog {
  const catalog = emptyCatalog()
  catalog.baselineId = view.baselineId
  catalog.productOrder = view.productOrder || []
  catalog.lines = (view.categories || [])
    .filter((asset) => text(asset.attributes?.productTier) === '产品线')
    .map((asset) => ({
      name: asset.name,
      purpose: text(asset.attributes?.purpose),
      definition: text(asset.attributes?.definition),
      scope: text(asset.attributes?.scope),
      remarks: text(asset.attributes?.remarks),
    }))
  catalog.groups = (view.categories || [])
    .filter((asset) => text(asset.attributes?.productTier) === '产品组')
    .map((asset) => ({
      name: asset.name,
      line: text(asset.attributes?.productLine),
      purpose: text(asset.attributes?.purpose),
      definition: text(asset.attributes?.definition),
      scope: text(asset.attributes?.scope),
      remarks: text(asset.attributes?.remarks),
    }))
  catalog.components = (view.components || []).map((asset) => ({
    id: String(asset.id),
    code: asset.code,
    status: asset.status,
    version: Number(asset.version),
    seedId: text(asset.attributes?.seedId),
    name: asset.name,
    purpose: text(asset.attributes?.purpose),
    definition: text(asset.attributes?.definition),
    scope: text(asset.attributes?.scope),
    remarks: text(asset.attributes?.remarks),
  }))
  catalog.infos = (view.infos || []).map((asset) => ({
    id: String(asset.id),
    code: asset.code,
    status: asset.status,
    version: Number(asset.version),
    seedId: text(asset.attributes?.seedId),
    type: text(asset.attributes?.infoType) === '关系信息' ? '关系信息' : '产品属性',
    name: asset.name,
    purpose: text(asset.attributes?.purpose),
    definition: text(asset.attributes?.definition),
    scope: text(asset.attributes?.scope),
    mandatory: text(asset.attributes?.mandatory),
    negotiation: text(asset.attributes?.negotiation),
    matrix: text(asset.attributes?.matrix),
    role: text(asset.attributes?.role),
    multi: text(asset.attributes?.multi),
    valueType: text(asset.attributes?.valueType),
    unit: text(asset.attributes?.unit),
    rule: text(asset.attributes?.rule),
    defaultValue: text(asset.attributes?.defaultValue),
    customUnit: text(asset.attributes?.customUnit),
    min: text(asset.attributes?.min),
    step: text(asset.attributes?.step),
    max: text(asset.attributes?.max),
    enumeration: text(asset.attributes?.enumeration),
    remarks: text(asset.attributes?.remarks),
    dataSource: text(asset.attributes?.dataSource),
    tableName: text(asset.attributes?.tableName),
    fieldName: text(asset.attributes?.fieldName),
    fieldCode: text(asset.attributes?.fieldCode),
    destination: text(asset.attributes?.destination),
  }))
  const owner = new Map<string, BackendRelation>()
  for (const relation of view.componentConditions || []) {
    if (!owner.has(relation.targetId)) owner.set(relation.targetId, relation)
  }
  catalog.conditions = (view.conditions || []).map((asset) => {
    const relation = owner.get(String(asset.id))
    return {
      id: String(asset.id),
      code: asset.code,
      status: asset.status,
      version: Number(asset.version),
      seedId: text(asset.attributes?.seedId),
      componentId: relation?.sourceId || '',
      component: relation?.sourceName || '',
      name: asset.name,
      purpose: text(asset.attributes?.purpose),
      definition: text(asset.attributes?.definition),
      scope: text(asset.attributes?.scope),
      mandatory: text(asset.attributes?.mandatory),
      negotiation: text(asset.attributes?.negotiation),
      matrix: text(asset.attributes?.matrix),
      role: text(asset.attributes?.role),
      multi: text(asset.attributes?.multi),
      valueType: text(asset.attributes?.valueType),
      unit: text(asset.attributes?.unit),
      rule: text(asset.attributes?.rule),
      defaultValue: text(asset.attributes?.defaultValue),
      customUnit: text(asset.attributes?.customUnit),
      min: text(asset.attributes?.min),
      step: text(asset.attributes?.step),
      max: text(asset.attributes?.max),
      enumeration: text(asset.attributes?.enumeration),
      remarks: text(asset.attributes?.remarks),
      dataSource: text(asset.attributes?.dataSource),
      tableName: text(asset.attributes?.tableName),
      fieldName: text(asset.attributes?.fieldName),
      fieldCode: text(asset.attributes?.fieldCode),
      destination: text(asset.attributes?.destination),
    }
  })
  for (const relation of view.productComponents || []) {
    append(catalog.productComponents, relation.sourceCode, relation.targetId)
    append(catalog.componentProducts, relation.targetId, relation.sourceCode)
  }
  for (const relation of view.componentConditions || []) {
    append(catalog.componentConditions, relation.sourceId, relation.targetId)
  }
  for (const relation of view.productInfos || []) {
    append(catalog.productInfos, relation.sourceCode, relation.targetId)
    append(catalog.infoProducts, relation.targetId, relation.sourceCode)
  }
  for (const relation of view.conditionConfigurations || []) {
    const configs = (catalog.configurations[relation.sourceCode] ||= {})
    configs[relation.targetId] = isData(relation.metadata) ? relation.metadata : {}
  }
  return catalog
}

function isData(value: unknown): value is ProductConditionConfig {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}

export async function loadProductStructure(baselineId?: string, force = false) {
  const key = baselineId || 'current'
  if (!force && inflight && inflightKey === key) return await inflight
  const ticket = ++requestTicket
  productStructureLoading.value = true
  productStructureError.value = ''
  const request = api<BackendProductStructure>(
    `/modeling/product-structure${baselineId ? `?baselineId=${encodeURIComponent(baselineId)}` : ''}`,
    { timeout: 60000 },
  )
    .then((view) => {
      const catalog = convert(view)
      if (ticket === requestTicket) {
        productStructureCatalog.value = catalog
        productStructureBaselineId.value = catalog.baselineId
      }
      return catalog
    })
    .catch((failure) => {
      if (ticket === requestTicket) {
        productStructureError.value = errorText(failure)
        productStructureCatalog.value = emptyCatalog()
      }
      throw failure
    })
    .finally(() => {
      if (ticket === requestTicket) {
        productStructureLoading.value = false
        inflight = null
        inflightKey = ''
      }
    })
  inflight = request
  inflightKey = key
  return await request
}

export function componentById(id: string): ProductComponent | undefined {
  return productStructureCatalog.value.components.find((item) => item.id === id)
}

export function componentByName(name: string): ProductComponent | undefined {
  return productStructureCatalog.value.components.find((item) => item.name === name)
}

export function conditionById(id: string): ProductCondition | undefined {
  return productStructureCatalog.value.conditions.find((item) => item.id === id)
}

export function conditionByName(name: string): ProductCondition | undefined {
  return productStructureCatalog.value.conditions.find((item) => item.name === name)
}

export function infoById(id: string): ProductInfoDefinition | undefined {
  return productStructureCatalog.value.infos.find((item) => item.id === id)
}

export function infoByName(name: string): ProductInfoDefinition | undefined {
  return productStructureCatalog.value.infos.find((item) => item.name === name)
}

export function productLineInfo(name: string): ProductLineInfo | undefined {
  return productStructureCatalog.value.lines.find((item) => item.name === name)
}

export function productGroupInfo(name: string): ProductGroupInfo | undefined {
  return productStructureCatalog.value.groups.find((item) => item.name === name)
}

function infoFieldBinding(infoName: string, asset: Asset): ProductFieldBinding[] {
  const status = String(asset.status || '')
  const statusLabel = label(status)
  const active = status === 'ACTIVE'
  switch (infoName) {
    case '产品码（产品ID）':
      return [{ label: '产品编码', value: asset.code || '—', source: '产品资产.code' }]
    case '产品名称':
      return [{ label: '产品名称', value: asset.name || '—', source: '产品资产.name' }]
    case '产品描述':
      return [{ label: '业务定义', value: String(asset.attributes?.definition || '—'), source: '产品资产.definition' }]
    case '产品生命周期阶段':
      return [{ label: '生命周期阶段', value: active ? '运行' : status === 'RETIRED' ? '退市' : statusLabel,
        source: `产品资产状态：${statusLabel}`, derived: true, hint: '由现有产品资产状态映射' }]
    case '产品使用状态':
      return [{ label: '使用状态', value: active ? '可使用' : '不可使用',
        source: `产品资产状态：${statusLabel}`, derived: true, hint: '由现有产品资产状态映射' }]
    case '产品销售状态':
      return [{ label: '销售状态', value: active ? '可销售' : '不可销售',
        source: `产品资产状态：${statusLabel}`, derived: true, hint: '由现有产品资产状态映射' }]
    default:
      return []
  }
}

const INFO_FIELD_LABELS: Record<string, string[]> = {
  '产品码（产品ID）': ['产品编码'],
  产品名称: ['产品名称'],
  产品描述: ['业务定义'],
  产品生命周期阶段: ['生命周期阶段'],
  产品使用状态: ['使用状态'],
  产品销售状态: ['销售状态'],
}

export function productInfoFieldBindings(info: ProductInfoDefinition, asset: Asset): ProductFieldBinding[] {
  return infoFieldBinding(info.name, asset)
}

export function productInfoFieldLabels(info: ProductInfoDefinition): string[] {
  return INFO_FIELD_LABELS[info.name] || []
}

const RELATION_TARGET_HINTS: Record<string, string> = {
  支持的办理渠道: '市场模型 · 渠道',
  关联合作方: '市场模型 · 合作方',
  关联核算科目: '业务架构 · 会计科目',
  支持的服务区域: '暂未在现有模型中建模',
  关联协议合同: '业务架构 · 协议类对象',
  关联申请材料: '业务架构 · 申请材料类对象',
  可办理机构范围: '业务架构 · 机构类对象',
}

export function productInfoTargetHint(info: ProductInfoDefinition): string {
  return info.type === '关系信息' ? RELATION_TARGET_HINTS[info.name] || '' : ''
}

export function productStructureExtension(asset: Asset): ProductStructureExtension {
  const catalog = productStructureCatalog.value
  const componentIds = catalog.productComponents[asset.code] || []
  const components = componentIds
    .map((id) => componentById(id))
    .filter((item): item is ProductComponent => !!item)
  const conditionIds = [...new Set(components.flatMap((component) => catalog.componentConditions[component.id] || []))]
  const componentConditions = conditionIds
    .map((id) => conditionById(id))
    .filter((item): item is ProductCondition => !!item)
  const infoIds = catalog.productInfos[asset.code] || []
  const infos = infoIds
    .map((id) => infoById(id))
    .filter((item): item is ProductInfoDefinition => !!item)
  const instantiationConditions: InstantiationConditionLink[] = Object.entries(catalog.configurations[asset.code] || {})
    .map(([conditionId, configuration]) => {
      const condition = conditionById(conditionId)
      return {
        token: String(configuration?.remark || condition?.name || conditionId),
        condition,
        configuration,
      }
    })
  return {
    productCode: asset.code,
    componentIds,
    components,
    componentConditions,
    instantiationConditions,
    infos,
  }
}

export function buildProductStructureModel(products: Asset[]): ProductStructureModel {
  const catalog = productStructureCatalog.value
  const actual = products.filter((asset) => asset.type === 'PRODUCT')
  const productByCode = new Map(actual.map((asset) => [asset.code, asset]))
  const orderedCodes = catalog.productOrder.filter((code) => productByCode.has(code))
  for (const asset of actual) if (!orderedCodes.includes(asset.code)) orderedCodes.push(asset.code)
  const orderedProducts = orderedCodes
    .map((code) => productByCode.get(code))
    .filter((asset): asset is Asset => !!asset)
  const extensionsByCode = new Map(orderedProducts.map((asset) => [asset.code, productStructureExtension(asset)]))
  const componentProducts = new Map<string, Asset[]>()
  for (const component of catalog.components) {
    componentProducts.set(component.id, (catalog.componentProducts[component.id] || [])
      .map((code) => productByCode.get(code))
      .filter((asset): asset is Asset => !!asset))
  }
  const infoProducts = new Map<string, Asset[]>()
  for (const info of catalog.infos) {
    infoProducts.set(info.id, (catalog.infoProducts[info.id] || [])
      .map((code) => productByCode.get(code))
      .filter((asset): asset is Asset => !!asset))
  }
  const conditionReferences = new Map<string, Asset[]>()
  for (const product of orderedProducts) {
    const extension = extensionsByCode.get(product.code)
    if (!extension) continue
    for (const link of extension.instantiationConditions) {
      if (!link.condition) continue
      const list = conditionReferences.get(link.condition.id) || []
      if (!list.includes(product)) list.push(product)
      conditionReferences.set(link.condition.id, list)
    }
  }
  return { catalog, products: orderedProducts, productByCode, extensionsByCode,
    componentProducts, infoProducts, conditionReferences }
}
