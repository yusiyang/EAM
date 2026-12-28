import type { Asset } from './api'
import { label } from './ui'
import {
  PRODUCT_STRUCTURE_SEED,
  type ProductComponent,
  type ProductCondition,
  type ProductGroupInfo,
  type ProductInfoDefinition,
  type ProductLineInfo,
} from './data/productStructureSeed'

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
  seed: typeof PRODUCT_STRUCTURE_SEED
  products: Asset[]
  productByCode: Map<string, Asset>
  extensionsByCode: Map<string, ProductStructureExtension>
  componentProducts: Map<string, Asset[]>
  infoProducts: Map<string, Asset[]>
  conditionReferences: Map<string, Asset[]>
}

export const COMPONENT_BY_ID = new Map(PRODUCT_STRUCTURE_SEED.components.map((item) => [item.id, item]))
export const COMPONENT_BY_NAME = new Map(PRODUCT_STRUCTURE_SEED.components.map((item) => [item.name, item]))
export const CONDITION_BY_ID = new Map(PRODUCT_STRUCTURE_SEED.conditions.map((item) => [item.id, item]))
export const CONDITION_BY_NAME = new Map(PRODUCT_STRUCTURE_SEED.conditions.map((item) => [item.name, item]))
export const INFO_BY_ID = new Map(PRODUCT_STRUCTURE_SEED.infos.map((item) => [item.id, item]))
export const INFO_BY_NAME = new Map(PRODUCT_STRUCTURE_SEED.infos.map((item) => [item.name, item]))

export function productLineInfo(name: string): ProductLineInfo | undefined {
  return PRODUCT_STRUCTURE_SEED.lines.find((item) => item.name === name)
}

export function productGroupInfo(name: string): ProductGroupInfo | undefined {
  return PRODUCT_STRUCTURE_SEED.groups.find((item) => item.name === name)
}

const REMARK_TOKENS = /[「『【]([^」』】]+)[」』】]/g

/**
 * 现有产品备注中引用的条件是产品实例化层的既有表达；
 * 这里把它们映射到产品组件条件清单中的正式定义。
 */
const INSTANTIATION_ALIASES: Record<string, string> = {
  币种: '产品支持币种',
  用途: '贷款用途',
  是否循环贷款: '是否循环',
  是否符合绿色产业标准: '环保标识',
}

export function remarkConditionTokens(remarks: unknown): string[] {
  const raw = String(remarks ?? '')
  if (!raw.trim()) return []
  return [...new Set((raw.match(REMARK_TOKENS) || []).map((item) => item.replace(/[「」『』【】\s]/g, '')).filter(Boolean))]
}

export function instantiationConditionForToken(token: string): ProductCondition | undefined {
  const needle = token.trim()
  if (!needle) return undefined
  return CONDITION_BY_NAME.get(INSTANTIATION_ALIASES[needle] || needle)
}

function infoFieldBinding(
  infoName: string,
  asset: Asset,
): ProductFieldBinding[] {
  const status = String(asset.status || '')
  const statusLabel = label(status)
  const active = status === 'ACTIVE'
  switch (infoName) {
    case '产品码（产品ID）':
      return [{ label: '产品编码', value: asset.code || '—', source: '产品资产.code' }]
    case '产品名称':
      return [{ label: '产品名称', value: asset.name || '—', source: '产品资产.name' }]
    case '产品描述':
      return [
        {
          label: '业务定义',
          value: String(asset.attributes?.definition || '—'),
          source: '产品资产.definition',
        },
      ]
    case '产品生命周期阶段':
      return [
        {
          label: '生命周期阶段',
          value: active ? '运行' : status === 'RETIRED' ? '退市' : statusLabel,
          source: `产品资产状态：${statusLabel}`,
          derived: true,
          hint: '由现有产品资产状态映射',
        },
      ]
    case '产品使用状态':
      return [
        {
          label: '使用状态',
          value: active ? '可使用' : '不可使用',
          source: `产品资产状态：${statusLabel}`,
          derived: true,
          hint: '由现有产品资产状态映射',
        },
      ]
    case '产品销售状态':
      return [
        {
          label: '销售状态',
          value: active ? '可销售' : '不可销售',
          source: `产品资产状态：${statusLabel}`,
          derived: true,
          hint: '由现有产品资产状态映射',
        },
      ]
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
  const componentIds = PRODUCT_STRUCTURE_SEED.productComponents[asset.code] || []
  const components = componentIds
    .map((id) => COMPONENT_BY_ID.get(id))
    .filter((item): item is ProductComponent => !!item)
  const componentConditionIds = [
    ...new Set(components.flatMap((component) => PRODUCT_STRUCTURE_SEED.componentConditions[component.id] || [])),
  ]
  const componentConditions = componentConditionIds
    .map((id) => CONDITION_BY_ID.get(id))
    .filter((item): item is ProductCondition => !!item)
  const infoIds = PRODUCT_STRUCTURE_SEED.productInfos[asset.code] || []
  const infos = infoIds
    .map((id) => INFO_BY_ID.get(id))
    .filter((item): item is ProductInfoDefinition => !!item)
  const instantiationConditions: InstantiationConditionLink[] = remarkConditionTokens(asset.attributes?.remarks).map(
    (token) => ({ token, condition: instantiationConditionForToken(token) }),
  )
  return {
    productCode: asset.code,
    componentIds,
    components,
    componentConditions,
    instantiationConditions,
    infos,
  }
}

/**
 * 把源表中的产品组件、条件和属性关系定义为 EAM 产品资产的扩展模型。
 * 所有产品集合、产品名称、层级和产品关联都以当前 EAM 资产为入口。
 */
export function buildProductStructureModel(products: Asset[]): ProductStructureModel {
  const actual = products.filter((asset) => asset.type === 'PRODUCT')
  const productByCode = new Map(actual.map((asset) => [asset.code, asset]))
  const orderedCodes = PRODUCT_STRUCTURE_SEED.productOrder.filter((code) => productByCode.has(code))
  for (const asset of actual) {
    if (!orderedCodes.includes(asset.code)) orderedCodes.push(asset.code)
  }
  const orderedProducts = orderedCodes
    .map((code) => productByCode.get(code))
    .filter((asset): asset is Asset => !!asset)

  const extensionsByCode = new Map(orderedProducts.map((asset) => [asset.code, productStructureExtension(asset)]))
  const componentProducts = new Map<string, Asset[]>()
  for (const component of PRODUCT_STRUCTURE_SEED.components) {
    const attached = (PRODUCT_STRUCTURE_SEED.componentProducts[component.id] || [])
      .map((code) => productByCode.get(code))
      .filter((asset): asset is Asset => !!asset)
    componentProducts.set(component.id, attached)
  }
  const infoProducts = new Map<string, Asset[]>()
  for (const info of PRODUCT_STRUCTURE_SEED.infos) {
    const attached = (PRODUCT_STRUCTURE_SEED.infoProducts[info.id] || [])
      .map((code) => productByCode.get(code))
      .filter((asset): asset is Asset => !!asset)
    infoProducts.set(info.id, attached)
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
  return {
    seed: PRODUCT_STRUCTURE_SEED,
    products: orderedProducts,
    productByCode,
    extensionsByCode,
    componentProducts,
    infoProducts,
    conditionReferences,
  }
}
