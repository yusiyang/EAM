import type { Field } from './fields'
import type { Asset, Data, Draft } from './api'

export type ManualModel =
  | 'CAPABILITY'
  | 'PROCESS'
  | 'DOMAIN'
  | 'BUSINESS_ROLE'
  | 'BUSINESS_OBJECT'
  | 'ENTITY'
  | 'PRODUCT'
  | 'MARKET'

export type ProcessVariant = 'VALUE_STREAM' | 'ACTIVITY' | 'TASK'

export interface ManualField extends Field {
  help?: string
}

export interface ManualSection {
  title: string
  hint?: string
  fields: ManualField[]
}

export interface ManualContext {
  domains?: { id?: string; code?: string; name: string }[]
  valueStreams?: { id?: string; code?: string; name: string; orderNo?: string }[]
  activities?: { id?: string; code?: string; name: string; orderNo?: string }[]
  productLines?: string[]
  productGroups?: string[]
  objects?: { name: string; code?: string }[]
}

const txt = (key: string, label: string, required = false, help?: string): ManualField => ({ key, label, kind: 'textarea', required, help })
const line = (key: string, label: string, required = false, placeholder?: string, help?: string): ManualField => ({ key, label, required, placeholder, help })
const choose = (key: string, label: string, options: string[], required = false, help?: string): ManualField => ({ key, label, kind: 'choice', options, required, help })
const bool = (key: string, label: string, required = false, help?: string): ManualField => ({ key, label, kind: 'boolean', required, help })

const commonPds = (): ManualField[] => [
  txt('purpose', '业务目的（P）', true, '说明该模型要素存在和管理的业务目的。'),
  txt('definition', '业务定义（D）', true, '说明该模型要素是什么、边界和关键约束。'),
  txt('scope', '适用范围（S）', true, '说明该模型要素包含和不包含的范围。'),
]

export const MANUAL_MODEL_LABELS: Record<ManualModel, string> = {
  CAPABILITY: '业务能力',
  PROCESS: '流程节点',
  DOMAIN: '业务领域',
  BUSINESS_ROLE: '业务角色',
  BUSINESS_OBJECT: '业务对象',
  ENTITY: '实体',
  PRODUCT: '基础产品',
  MARKET: '市场分类',
}

export function manualTypeLabel(model: ManualModel, variant?: ProcessVariant | string, processKind?: string): string {
  if (model === 'PROCESS') {
    const value = processVariant(variant || processKind)
    return value === 'VALUE_STREAM' ? '价值流（L2）' : value === 'ACTIVITY' ? '活动（L3）' : '任务（L4）'
  }
  if (model === 'DOMAIN') return '业务领域'
  if (model === 'BUSINESS_ROLE') return '业务角色'
  return MANUAL_MODEL_LABELS[model]
}

export function processVariant(value?: string | null): ProcessVariant {
  if (value === 'VALUE_STREAM' || value === 'L2' || value === '价值流') return 'VALUE_STREAM'
  if (value === 'TASK' || value === 'L4' || value === '任务') return 'TASK'
  return 'ACTIVITY'
}

export function variantOfAsset(asset: Pick<Asset | Draft, 'attributes'> | null | undefined, fallback?: ProcessVariant): ProcessVariant {
  if (!asset) return fallback || 'ACTIVITY'
  const attrs = asset.attributes || {}
  const kind = String(attrs.processKind || '')
  if (kind === 'VALUE_STREAM' || kind === 'ACTIVITY' || kind === 'TASK') return kind
  const level = String(attrs.level || '')
  if (level === 'L2') return 'VALUE_STREAM'
  if (level === 'L4') return 'TASK'
  if (level === 'L3') return 'ACTIVITY'
  return fallback || 'ACTIVITY'
}

export function manualSections(model: ManualModel, variant: ProcessVariant | undefined, context: ManualContext = {}): ManualSection[] {
  switch (model) {
    case 'CAPABILITY':
      return [
        {
          title: '业务能力属性',
          fields: [
            line('level1Name', '一级业务能力', true, '一级分组'),
            line('level2Name', '二级业务能力', true, '二级分组'),
            choose('implementationStatus', '是否实现', ['已实现', '未实现'], false, '页面统计按此字段准确值计算。'),
            line('topicText', '对应专题', false, '可选专题'),
            txt('purpose', '目的', true, '说明该业务能力存在和管理的业务目的。'),
            txt('definition', '定义', true, '说明该业务能力是什么、边界和关键约束。'),
            txt('scope', '范围', true, '说明该业务能力包含和不包含的范围。'),
            line('ownerDepartment', '主责部门', false, '多个部门用顿号分隔'),
            line('sourceBasis', '来源', false, '如 监管要求'),
            line('responsibleComponentText', '责任组件', false, '多个组件用顿号分隔'),
            line('responsibleActivityText', '责任活动', false, '流程活动名称'),
            line('domainName', '所属领域', true, '如 外汇交易'),
          ],
        },
        {
          title: '平台属性',
          fields: [choose('level', '能力层级', ['L1', 'L2', 'L3', 'L4'], true, '三级业务能力通常为 L3。')],
        },
      ]
    case 'PROCESS': {
      const kind = processVariant(variant)
      if (kind === 'VALUE_STREAM') {
        return [
          {
            title: '价值流属性',
            fields: [
              line('orderNo', '价值流序号', true, '如 6'),
              choose('streamClass', '价值流分类', ['计划', '执行', '监督'], true, '决定价值流图的分组列。'),
              txt('purpose', '价值流目的', true, '说明价值流期望实现的业务结果和价值。'),
              txt('definition', '价值流定义', true, '用一句话说明价值流从起点到终点的端到端过程。'),
              txt('scope', '价值流范围-描述', true, '说明价值流覆盖的主要业务内容、产品或管理环节。'),
              txt('scopeStart', '价值流范围-起点'),
              txt('scopeEnd', '价值流范围-结束'),
              txt('activitiesText', '对应活动名单', false, '按业务先后列出价值流下属活动名称。'),
            ],
          },
        ]
      }
      if (kind === 'ACTIVITY') {
        return [
          {
            title: '活动属性',
            fields: [
              line('orderNo', '序号', true, '如 1-1-1'),
              line('eventName', '业务事件'),
              line('verbClass', '动词类'),
              line('verb', '动词'),
              txt('purpose', '活动目的', true),
              txt('definition', '活动定义', true),
              txt('scope', '活动范围-描述', true),
              txt('scopeStart', '活动范围-起点'),
              txt('scopeEnd', '活动范围-结束'),
              txt('scopeInclude', '活动范围-包括'),
              txt('scopeExclude', '活动范围-不包括'),
              txt('inputInfo', '输入业务信息'),
              line('inputEntities', '输入实体'),
              txt('outputInfo', '输出业务信息'),
              line('outputEntities', '输出实体'),
              line('subdomain', '子领域'),
              line('customers', '客户（C）'),
              line('products', '产品（P）'),
              line('channels', '渠道（C）'),
              line('partners', '合作方（P）'),
            ],
          },
        ]
      }
      return [
        {
          title: '任务属性',
          fields: [
            line('flowName', '流程名称', false, '默认同名称'),
            line('orderNo', '序号', true, '如 1-1-1-1'),
            txt('pds', '目的', true),
            txt('definition', '定义', true),
            txt('scope', '范围-描述', true),
            txt('scopeInclude', '范围-包括'),
            txt('scopeExclude', '范围-不包括'),
            txt('inputInfo', '输入信息'),
            txt('outputInfo', '输出信息'),
            line('entities', '实体'),
            line('primaryEntity', '主要责任实体'),
            line('businessComponent', '业务组件'),
            line('customers', '客户'),
            line('products', '基础产品'),
            line('channels', '渠道'),
            line('partners', '合作方'),
            line('businessRole', '角色', true, '多个角色用顿号分隔'),
            line('operationMode', '操作类型'),
          ],
        },
      ]
    }
    case 'DOMAIN':
      return [
        {
          title: '业务领域属性',
          fields: [
            line('domainLevelName', '业务领域层级名称', true, '如 业务领域'),
            line('serviceClass', '产品服务分类'),
            txt('purpose', '目的', true, '说明该领域存在和管理的业务目的。'),
            txt('definition', '定义', true, '说明该业务领域是什么、边界和关键约束。'),
            txt('scope', '范围-描述', true, '说明业务领域覆盖的主要业务内容。'),
            txt('scopeInclude', '范围-包括'),
            txt('scopeExclude', '范围-不包括'),
            txt('capabilityText', '能力描述'),
            line('executiveRole', '执行角色', false, '多个角色用顿号分隔'),
            line('systems', '关联系统', false, '多个系统用顿号分隔'),
            line('departments', '相关部门', false, '多个部门用顿号分隔'),
          ],
        },
      ]
    case 'BUSINESS_ROLE':
      return [
        {
          title: '业务角色属性',
          fields: [
            line('domainName', '业务领域', true, '领域名称'),
            txt('purpose', '目的', true, '说明该角色需要实现的责任结果。'),
            txt('definition', '定义', true, '说明角色是什么以及承担的核心职责。'),
            txt('scope', '范围-描述', true, '岗位涉及的主要任务名称。'),
            txt('scopeInclude', '范围-包括'),
            txt('scopeExclude', '范围-不包括'),
          ],
        },
      ]
    case 'BUSINESS_OBJECT':
      return [
        {
          title: '业务对象属性',
          fields: [
            txt('purpose', '目的', true, '说明该业务对象存在和管理的业务目的。'),
            txt('definition', '定义', true, '说明该业务对象是什么、边界和关键约束。'),
            txt('scope', '范围', true, '说明该业务对象包含和不包含的范围。'),
            line('subject', '主题', true, '如 事件'),
            line('objectOwner', '业务对象负责人', false, '负责人姓名'),
            line('architect', '专项架构师-业务架构方向', false, '架构师姓名'),
            line('sourceAction', '操作', false, '如 新增'),
          ],
        },
      ]
    case 'ENTITY':
      return [
        {
          title: '实体属性',
          fields: [
            txt('purpose', '目的', true, '说明该实体存在和管理的业务目的。'),
            txt('definition', '定义', true, '说明该实体是什么、边界和关键约束。'),
            txt('scope', '范围', true, '说明该实体包含和不包含的范围。'),
            line('implementationMode', '操作类型'),
            line('sourceAction', '操作', false, '如 新增'),
            txt('description', '补充说明', false, '源表或 ER 导入的原始说明，可选。'),
          ],
        },
      ]
    case 'PRODUCT': {
      return [
        {
          title: '产品属性',
          hint: '基础产品归属于已有产品线和产品组；产品线/产品组来源于现有产品目录，属于只读层级。',
          fields: [
            line('productLine', '产品线', true, '选择或输入产品线'),
            line('productGroup', '产品组', true, '选择或输入产品组'),
            line('legacyProductText', '对应客户现状表三级产品', false, '对应客户现状表中的三级产品名称'),
            txt('purpose', '目的', true, '说明该基础产品存在和管理的业务目的。'),
            txt('definition', '定义', true, '说明该基础产品是什么、边界和关键约束。'),
            txt('scope', '范围（包括/不包括）', true, '说明该基础产品包含和不包含的范围。'),
            txt('remarks', '备注', false, '备注中「」内的词会作为实例化条件引用。'),
          ],
        },
      ]
    }
    case 'MARKET':
      return [
        {
          title: '市场分类属性',
          fields: [
            txt('purpose', '目的', true, '说明该类市场分类的经营意图与价值。'),
            txt('definition', '定义', true, '说明该类市场分类的业务含义与判定标准。'),
            txt('scope', '范围', true, '说明覆盖与不覆盖的业务边界。'),
            choose('marketClass', '市场分类', ['客户', '渠道', '合作方'], true),
          ],
        },
      ]
  }
}

export function validateManualSections(sections: ManualSection[], attributes: Data): string[] {
  const errors: string[] = []
  for (const section of sections) {
    for (const field of section.fields) {
      if (!field.required || field.readonly) continue
      const value = attributes[field.key]
      const empty = value == null || (typeof value === 'string' && !value.trim()) || (Array.isArray(value) && !value.length)
      if (empty) errors.push(`请填写“${field.label}”。`)
    }
  }
  return errors
}

export function missingRequiredFields(sections: ManualSection[], attributes: Data): ManualField[] {
  const missing: ManualField[] = []
  for (const section of sections) {
    for (const field of section.fields) {
      if (!field.required || field.readonly) continue
      const value = attributes[field.key]
      const empty = value == null || (typeof value === 'string' && !value.trim()) || (Array.isArray(value) && !value.length)
      if (empty) missing.push(field)
    }
  }
  return missing
}

export const CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/

export function validateIdentity(code: string, name: string): string[] {
  const errors: string[] = []
  if (!name.trim()) errors.push('请填写名称。')
  if (name.trim().length > 200) errors.push('名称不能超过 200 个字符。')
  if (!code.trim()) errors.push('请填写编号（可自动生成 UUID）。')
  else if (!CODE_PATTERN.test(code.trim())) errors.push('编号最多 64 位，须以字母或数字开头，只能包含字母、数字、点、横线和下划线。')
  return errors
}

/** 为缺失编号的数据生成 UUID 编号；保留与现有编码相同的 64 位格式约束。 */
export function generatedCode(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  return Array.from(bytes, (byte, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + byte.toString(16).padStart(2, '0')).join('')
}

export function nextOrderNo(level: 'L2' | 'L3' | 'L4', existing: string[], parentOrder = ''): string {
  const used = new Set(existing.map((item) => item.trim()).filter(Boolean))
  if (level === 'L2') {
    let max = 0
    for (const value of used) {
      if (/^\d+$/.test(value)) max = Math.max(max, Number(value))
    }
    return String(max + 1)
  }
  const base = parentOrder.trim() || '1'
  for (let i = 1; i < 10000; i += 1) {
    const candidate = level === 'L3' ? `${base}-${i}-1` : `${base}-${i}`
    if (!used.has(candidate)) return candidate
  }
  return level === 'L3' ? `${base}-${Date.now()}-1` : `${base}-${Date.now()}`
}

export function draftStandby(draft: Pick<Draft, 'status' | 'baseVersion'>): boolean {
  return draft.status === 'DRAFT' && (draft.baseVersion == null || Number(draft.baseVersion) === 0)
}

export type ManualStatusTone = 'standby' | 'editing' | 'review' | 'released' | 'failed'

export function draftStatus(draft: Pick<Draft, 'status' | 'baseVersion'>): { label: string; tone: ManualStatusTone } {
  if (draft.status === 'RELEASED') return { label: '已发布', tone: 'released' }
  if (draft.status === 'SUBMITTED' || draft.status === 'PENDING_REVIEW') return { label: '评审中', tone: 'review' }
  if (draft.status === 'RELEASE_FAILED') return { label: '发布失败', tone: 'failed' }
  if (draftStandby(draft)) return { label: '备用', tone: 'standby' }
  return { label: '变更中', tone: 'editing' }
}

export function isCoreEntity(entity: { attributes?: Data } | null | undefined): boolean {
  const value = entity?.attributes?.isCore
  return value === true || value === 'true'
}

export function normalizeAssetAttributes(value: Data | undefined): Data {
  const next: Data = { ...(value || {}) }
  return next
}

export function changedAttributes(before: Data | undefined, after: Data): boolean {
  return JSON.stringify(before || {}) !== JSON.stringify(after)
}
