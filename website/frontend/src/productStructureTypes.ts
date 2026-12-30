export type AssemblyTabKey = 'components' | 'conditions' | 'infos'

export interface ProductLineInfo {
  name: string
  purpose: string
  definition: string
  scope: string
  remarks: string
}

export interface ProductGroupInfo extends ProductLineInfo {
  line: string
}

export interface ProductStructureAssetFields {
  code?: string
  status?: string
  version?: number
  seedId?: string
}

export interface ProductComponent extends ProductStructureAssetFields {
  id: string
  name: string
  purpose: string
  definition: string
  scope: string
  remarks: string
}

export interface ProductCondition extends ProductStructureAssetFields {
  id: string
  componentId: string
  component: string
  name: string
  purpose: string
  definition: string
  scope: string
  mandatory: string
  negotiation: string
  matrix: string
  role: string
  multi: string
  valueType: string
  unit: string
  rule: string
  defaultValue: string
  customUnit: string
  min: string
  step: string
  max: string
  enumeration: string
  remarks: string
  dataSource: string
  tableName: string
  fieldName: string
  fieldCode: string
  destination: string
}

export interface ProductInfoDefinition
  extends Omit<ProductCondition, 'componentId' | 'component'> {
  type: '产品属性' | '关系信息'
}

export interface ProductConditionConfig {
  value?: string
  override?: boolean
  required?: boolean
  source?: string
  remark?: string
  [key: string]: unknown
}

export interface ProductStructureCatalog {
  baselineId: string | null
  lines: ProductLineInfo[]
  groups: ProductGroupInfo[]
  components: ProductComponent[]
  conditions: ProductCondition[]
  infos: ProductInfoDefinition[]
  productOrder: string[]
  productComponents: Record<string, string[]>
  componentConditions: Record<string, string[]>
  productInfos: Record<string, string[]>
  componentProducts: Record<string, string[]>
  infoProducts: Record<string, string[]>
  configurations: Record<string, Record<string, ProductConditionConfig>>
}
