import { ref, shallowRef } from 'vue'
import { errorText, isData, type Data } from './api'

export const domainLabels = { BUSINESS: '业务架构', APPLICATION: '应用架构', DATA: '数据架构', TECHNOLOGY: '技术架构', INTEGRATION: '集成架构' }
export const typeLabels: Record<string, string> = {
  DOMAIN: '领域', PROCESS: '流程', ENTITY: '实体', PRODUCT: '产品', MARKET: '市场', CAPABILITY: '能力',
  PRODUCT_CATEGORY: '产品分类', PRODUCT_COMPONENT: '产品组件', PRODUCT_CONDITION: '产品条件', PRODUCT_INFO: '产品信息',
  TOPIC: '业务专题', HIGH_REQUIREMENT: '高阶需求', STAKEHOLDER: '利益干系人', BUSINESS_ROLE: '业务角色', BUSINESS_EVENT: '业务事件',
  BUSINESS_OBJECT: '业务对象', LEGACY_PRODUCT: '现状产品', BUSINESS_COMPONENT: '业务组件',
  IN_TOPIC: '所属专题', IN_DOMAIN: '所属领域', REQUIRES: '关联能力', REALIZED_BY: '实现能力', BELONGS_TO_OBJECT: '归属业务对象', CORRESPONDS_TO: '产品映射', OPERATES: '操作', TRIGGERS: '触发', PRIMARY_ENTITY: '主要责任实体', INPUT_ENTITY: '输入实体', OUTPUT_ENTITY: '输出实体',
  SYSTEM: '应用系统', APPLICATION: '应用系统', SERVICE: '微服务', COMPONENT: '组件', REQUIREMENT: '需求',
  CONCEPT: '业务概念', LOGICAL_MODEL: '逻辑模型', TABLE: '物理表', SCHEMA: '模式', FIELD: '字段', VIEW: '视图', DATASET: '数据集', METRIC: '指标',
  SERVER: '服务器', MIDDLEWARE: '中间件', NETWORK: '网络', STORAGE: '存储', DATABASE: '数据库', RACK: '机柜',
  INTERFACE: '接口', MESSAGE: '报文', INTEGRATION_FLOW: '集成流程', API: '接口', CHANGE: '变更工单', USER: '用户', ASSET: '资产', SIMULATION: '仿真', PROJECT: '项目',
  CALLS: '调用', PROVIDES: '提供', WRITES: '写入', READS: '读取', SUPPORTS: '支撑', DEPENDS_ON: '依赖', HOSTS: '承载', RELATES_TO: '关联', PART_OF: '隶属', CONTAINS: '包含', TREE_PARENT: '目录上级', FLOWS_TO: '流向', MAPS_TO: '映射', SEQUENCE: '顺序流', PARALLEL: '并行流', EXCLUSIVE: '排他流',
}
const statuses: Record<string, string> = {
  ACTIVE: '有效', INACTIVE: '停用', DRAFT: '草稿', EDITABLE: '可编辑', SUBMITTED: '已提交', FROZEN: '已冻结', VALIDATING: '校验中', PENDING_REVIEW: '待评审', IN_REVIEW: '评审中', PENDING: '待处理', RETURNED: '已退回', WITHDRAWN: '已撤回', PENDING_RELEASE: '待发布', RELEASING: '发布中', RELEASED: '已发布', PUBLISHED: '已发布', RELEASE_FAILED: '发布失败', RESUBMISSION_REQUIRED: '需重新提交', REBASE_REQUIRED: '需重新提交', PRE_REVIEW: '立项预审中', PRE_REVIEW_APPROVED: '预审通过', IMPLEMENTING: '实施中', GO_LIVE_REVIEW: '上线预审中', GO_LIVE_APPROVED: '上线预审通过', LIVE: '已上线', CLOSEOUT_REVIEW: '竣工审核中', CURRENT: '当前生效', SUPERSEDED: '历史', HISTORICAL: '历史', HISTORY: '历史', ARCHIVED: '已归档', RETIRED: '已退役', QUEUED: '排队中', RUNNING: '运行中', SUCCEEDED: '成功', SUCCESS: '成功', COMPLETED: '已完成', FAILED: '失败', PARTIAL_FAILED: '部分失败', OPEN: '待处理', IN_PROGRESS: '进行中', PAUSED: '已暂停', CLOSED: '已关闭', CANCELED: '已取消', CANCELLED: '已取消', TERMINATED: '已终止', APPROVED: '已通过', REJECTED: '未通过', ENABLED: '已启用', DISABLED: '已停用', HIGH: '高', MEDIUM: '中', LOW: '低', CRITICAL: '重大', MAJOR: '较大', NORMAL: '一般', PENDING_REMEDIATION: '待整改', REMEDIATING: '整改中', PENDING_VERIFICATION: '待复核', VERIFIED: '已销项', PASS: '通过', WARNING: '警告', BLOCKED: '阻断', APPROVE: '通过', RETURN: '退回',
  READY: '就绪', UNCHANGED: '无变化', SKIPPED: '已跳过', RESOLVED: '已处理', UPLOADED: '已上传', PARSING: '解析中', NEEDS_ACTION: '待处理问题', NO_CHANGE: '无变化', CONFLICT: '基线冲突', PROCESSING: '解析中', NEEDS_DECISION: '待人工裁决', PARSED: '已解析', ACCEPTED: '已确认', REUSE: '复用已有', CREATE: '新增', UPDATE: '更新', ACCEPT: '确认', SKIP: '跳过', BIND: '绑定', SUGGESTED: '待确认', CONFIRMED: '已确认', UNCONFIRMED: '未确认', ER_INCREMENTAL: 'ER图增量导入', MANUAL: '人工维护', ADDED: '修改新增', REMOVED_FROM_DISPLAY: '本图移除',
}
export const relationTypeLabels = shallowRef<Record<string, string>>({})
export function registerRelationTypeLabels(rows: { code: string; name: string }[]) {
  relationTypeLabels.value = Object.fromEntries(rows.filter((row) => row.code && row.name).map((row) => [row.code.toUpperCase(), row.name]))
}
export const label = (value: unknown) => value == null || value === '' ? '—'
  : relationTypeLabels.value[String(value).toUpperCase()] || statuses[String(value)] || typeLabels[String(value)]
    || domainLabels[String(value) as keyof typeof domainLabels] || String(value)
export const tone = (value: unknown) => {
  const status = String(value)
  if (/FAIL|REJECT|HIGH|CRITICAL|BLOCKED|RESUBMISSION|REBASE/.test(status)) return 'danger'
  if (/RETURN|PAUSE|MEDIUM|WARNING|PENDING/.test(status)) return 'warning'
  if (/ACTIVE|SUCCESS|SUCCEEDED|RELEASED|PUBLISHED|CURRENT|APPROVED|COMPLETED|PASS|VERIFIED/.test(status) && status !== 'INACTIVE') return 'success'
  if (/RUNNING|IN_REVIEW|VALIDATING|RELEASING|IN_PROGRESS/.test(status)) return 'info'
  return 'neutral'
}
export const roleLabel = (role: string) => ({ ADMIN: '系统管理员', DESIGNER: '架构建模人', MODELER: '架构建模人', AUTHOR: '建模申请人', REVIEWER: '评审人', APPROVER: '审批人', AUDITOR: '审计人员', GOVERNANCE: '架构管理员', VIEWER: '查看者' })[role.toUpperCase()] || role
export const time = (value: unknown) => {
  if (value == null || value === '') return '—'
  const date = new Date(String(value))
  return Number.isNaN(+date) ? String(value) : new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short', hourCycle: 'h23' }).format(date)
}
export const text = (value: unknown): string => {
  if (value == null || value === '') return '—'
  if (Array.isArray(value)) return value.length ? value.map(text).join('、') : '—'
  if (isData(value)) return Object.entries(value).map(([key, item]) => `${key}：${text(item)}`).join('\n') || '—'
  if (typeof value === 'boolean') return value ? '是' : '否'
  return String(value)
}
export const matches = (values: unknown[], query: string) => !query.trim() || values.some(value => text(value).toLocaleLowerCase().includes(query.trim().toLocaleLowerCase()))
export function useResource<T>(initial: T) {
  const data = shallowRef<T>(initial)
  const busy = ref(false)
  const error = ref('')
  let generation = 0
  async function load(fetcher: () => Promise<T>) {
    const attempt = ++generation
    busy.value = true
    error.value = ''
    try {
      const result = await fetcher()
      if (attempt === generation && typeof requestAnimationFrame === 'function') await new Promise<void>(resolve => requestAnimationFrame(() => resolve()))
      if (attempt === generation) data.value = result
    }
    catch (failure) { if (attempt === generation) error.value = errorText(failure) }
    finally { if (attempt === generation) busy.value = false }
  }
  function clear() { generation++; data.value = initial; error.value = ''; busy.value = false }
  return { data, busy, error, load, clear }
}
export function differences(before: Data, after: Data) {
  return [...new Set([...Object.keys(before), ...Object.keys(after)])].filter(key => canonical(before[key]) !== canonical(after[key])).map(key => ({ key, before: before[key], after: after[key] }))
}
function canonical(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`
  if (isData(value)) return `{${Object.keys(value).sort().map(key => `${JSON.stringify(key)}:${canonical(value[key])}`).join(',')}}`
  return JSON.stringify(value) ?? ''
}
