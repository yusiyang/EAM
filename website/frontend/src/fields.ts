import type { Domain } from './api'

export interface Field { key: string; label: string; kind?: 'textarea' | 'number' | 'date' | 'choice' | 'list' | 'datetime-local' | 'boolean'; options?: string[]; required?: boolean; min?: number; max?: number; step?: number; placeholder?: string; readonly?: boolean }
const f = (key: string, label: string, kind?: Field['kind'], options?: string[]): Field => ({ key, label, kind, options })
const choice = (key: string, label: string, options: string[]): Field => f(key, label, 'choice', options)
const level = choice('level', '层级', ['L1', 'L2', 'L3', 'L4'])
const owner = f('owner', '责任人')
const scope = f('scope', '适用范围')
const system = f('system', '关联系统')
const assetId = f('assetId', '资产标识')
const projectId = f('projectId', '项目标识')
const evidence = f('evidence', '证据引用', 'textarea')
const ruleVersion = f('ruleVersion', '规则版本')
const version = f('version', '版本')
const baseline = f('baselineId', '基线标识')
const due = f('dueDate', '截止日期', 'date')
const severity = choice('severity', '风险级别', ['高', '中', '低'])
const classification = choice('classification', '密级', ['公开', '内部', '敏感', '核心涉密'])
const protocol = choice('protocol', '协议', ['HTTP', 'HTTPS', 'REST', 'SOAP', 'MQ', 'SFTP', '数据库同步', 'gRPC', '其他'])
export const domainTypes: Record<Domain, string[]> = {
  BUSINESS: ['DOMAIN', 'PROCESS', 'ENTITY', 'PRODUCT', 'MARKET', 'CAPABILITY'],
  APPLICATION: ['SYSTEM', 'SERVICE', 'COMPONENT', 'REQUIREMENT'],
  DATA: ['CONCEPT', 'LOGICAL_MODEL', 'TABLE', 'SCHEMA', 'FIELD', 'VIEW', 'DATASET', 'METRIC'],
  TECHNOLOGY: ['COMPONENT', 'SERVER', 'MIDDLEWARE', 'NETWORK', 'STORAGE', 'DATABASE', 'RACK'],
  INTEGRATION: ['INTERFACE', 'MESSAGE', 'INTEGRATION_FLOW'],
}
const domainFields: Record<Domain, Field[]> = {
  BUSINESS: [owner, f('purpose', '业务目的', 'textarea'), scope],
  APPLICATION: [owner, classification, choice('category', '系统分类', ['自研', '外购', '外包', 'SaaS', '外部系统']), f('vendor', '厂商'), f('goLiveDate', '投产日期', 'date'), choice('adaptation', '信创状态', ['待评估', '待迁移', '迁移中', '已适配'])],
  DATA: [owner, classification, system, f('source', '数据来源'), f('standardVersion', '引用标准版本')],
  TECHNOLOGY: [owner, f('vendor', '厂商'), f('productVersion', '组件版本'), f('environment', '部署环境'), f('location', '机房／机柜'), f('supportEnd', '维保到期', 'date')],
  INTEGRATION: [owner, classification, protocol, f('provider', '提供方'), f('consumer', '调用方'), f('messageVersion', '报文版本'), f('timeout', '超时（毫秒）', 'number')],
}
const perType: Record<string, Field[]> = {
  DOMAIN: [f('parentCode', '上级领域'), f('department', '责任部门'), choice('cycle', '业务闭环', ['计划', '执行', '监督'])],
  PROCESS: [level, f('parentCode', '上级流程编码'), f('businessRole', '参与角色'), f('trigger', '触发事件'), f('inputs', '输入实体'), f('outputs', '输出实体'), system],
  ENTITY: [f('businessObject', '业务对象'), f('primaryKey', '主键'), f('foreignKey', '外键'), choice('cardinality', '基数', ['一对一', '一对多', '多对多'])],
  PRODUCT: [choice('productTier', '产品层级', ['产品线', '产品组', '基础产品']), f('parentCode', '上级产品编码'), f('component', '复用组件'), f('limit', '限额'), f('conditions', '适用条件', 'textarea')],
  MARKET: [choice('marketClass', '市场分类', ['客户', '渠道', '合作方']), f('parentCode', '上级分类编码'), f('segment', '细分对象')],
  CAPABILITY: [level, f('parentCode', '上级能力编码'), f('responsibleComponent', '责任组件'), f('activity', '业务活动')],
  TABLE: [f('schema', 'Schema'), f('tableName', '物理表名'), f('columns', '字段定义', 'textarea')],
  FIELD: [f('columnName', '列名'), f('dataType', '数据类型')],
  RACK: [f('capacityU', '容量（U）', 'number'), f('rackCode', '机柜编号')],
  INTERFACE: [f('endpoint', '服务地址'), f('method', '调用方式')],
  INTEGRATION_FLOW: [f('retryPolicy', '重试策略', 'textarea'), f('exceptionPolicy', '异常策略', 'textarea')],
}
export const assetFields = (domain: Domain, type: string) => [...domainFields[domain], ...(perType[type] || []), f('description', '说明', 'textarea')]
export const fieldLabels = (fields: Field[]) => Object.fromEntries(fields.map(field => [field.key, field.label]))

interface OperationSpec { title: string; fields: Field[] }
export const operations = {
  'projects': { title: '项目台账', fields: [f('domain', '业务域'), f('department', '责任部门'), owner, f('plannedAt', '计划日期', 'date'), f('budget', '预算', 'number'), f('objectives', '建设目标', 'textarea')] },
  'business-templates': { title: '业务模板', fields: [choice('assetType', '模板对象', ['领域', '流程', '实体', '产品', '市场', '能力']), scope, version, f('templateBody', '模板内容', 'textarea')] },
  'business-scenarios': { title: '场景架构包', fields: [f('domain', '业务领域'), projectId, version, f('assetVersions', '资产及版本清单', 'textarea'), f('mapping', '复用映射', 'textarea')] },
  'business-assessments': { title: '成熟度评估', fields: [f('domain', '评估领域'), ruleVersion, ...[['completeness', '领域完整性'], ['processCoverage', '流程覆盖'], ['entityStandardization', '实体标准化'], ['capabilityCoverage', '能力覆盖'], ['freshness', '更新时效']].map(([key, name]) => f(key, `${name}得分`, 'number')), evidence] },
  'app-migrations': { title: '应用迁移', fields: [assetId, f('replacement', '替代应用'), projectId, owner, due, f('migrationPlan', '数据与接口迁移方案', 'textarea'), evidence] },
  'app-assessments': { title: '应用评级', fields: [assetId, choice('tier', '系统分级', ['核心', '一般', '辅助', '外部外包']), ruleVersion, f('businessScore', '业务重要性得分', 'number'), f('securityScore', '安全得分', 'number'), f('operationsScore', '运维得分', 'number'), evidence] },
  'data-standards': { title: '数据标准', fields: [f('category', '分类'), f('fieldName', '标准字段'), f('dataType', '数据类型'), f('valueDomain', '值域定义', 'textarea'), version, owner] },
  'data-quality': { title: '质量问题', fields: [assetId, f('column', '表字段'), choice('defect', '缺陷类型', ['缺失值', '格式错误', '主键重复', '逻辑冲突', '冗余字段', '冷数据']), f('sourceBatch', '来源批次'), severity, owner, due, evidence] },
  'tech-compatibility': { title: '兼容预检', fields: [f('chip', '芯片'), f('operatingSystem', '操作系统及版本'), f('database', '数据库及版本'), f('component', '组件及版本'), f('environment', '测试环境'), choice('verdict', '兼容结论', ['待测', '兼容', '限制', '冲突', '未知']), evidence] },
  'tech-costs': { title: '成本台账', fields: [assetId, choice('costType', '费用类型', ['采购', '租赁', '授权', '维保', '云资源']), f('amount', '金额', 'number'), choice('currency', '币种', ['CNY', 'HKD', 'USD', 'EUR', '其他']), f('period', '计费期间'), f('supplier', '供应商'), f('contract', '合同编号'), f('allocation', '分摊方式')] },
  'tech-roadmaps': { title: '技术路线', fields: [assetId, projectId, f('department', '责任部门'), f('milestone', '里程碑'), f('plannedAt', '计划日期', 'date'), f('completedAt', '实际日期', 'date'), f('budget', '预算', 'number'), evidence] },
  'interface-incidents': { title: '接口异常', fields: [f('interfaceId', '接口标识'), f('environment', '环境'), severity, f('occurredAt', '发生日期', 'date'), f('sourceEvent', '来源事件'), f('rootCause', '根因', 'textarea'), f('resolution', '处置过程', 'textarea')] },
  'integration-templates': { title: '集成模板', fields: [protocol, version, f('messageSchema', '报文结构', 'textarea'), scope, owner] },
  'cross-border': { title: '跨区域治理', fields: [f('interfaceId', '接口标识'), f('sourceRegion', '源区域'), f('targetRegion', '目标区域'), protocol, classification, f('encryption', '加密方式'), f('filing', '备案编号'), evidence] },
  'report-schedules': { title: '报表计划', fields: [choice('kind', '报表类型', ['资产存量', '变更工单', '基线记录', '治理审计', '风险分布']), choice('cadence', '运行频率', ['每日', '每周', '每月', '每季', '每年']), f('timeZone', '时区'), f('schedule', '运行时间'), f('recipients', '接收名单', 'textarea'), scope] },
  'report-dashboards': { title: '报表看板', fields: [f('dataset', '数据集'), f('metric', '指标'), choice('visual', '展示方式', ['指标卡', '柱形图', '折线图', '明细表']), f('dimensions', '统计维度'), f('filters', '筛选条件', 'textarea'), scope] },
  'admin-config': { title: '平台配置', fields: [choice('category', '配置分类', ['组织', '角色授权', '业务字典', '流程策略', '运行参数', '文件策略', '备份计划']), f('key', '配置键'), f('value', '配置内容', 'textarea'), scope, f('effectiveDate', '生效日期', 'date')] },
  'admin-notifications': { title: '消息运营', fields: [choice('channel', '渠道', ['站内', '邮件']), choice('priority', '优先级', ['普通', '重要', '必达']), f('subject', '消息主题'), f('body', '模板正文', 'textarea'), f('variables', '变量'), f('recipients', '接收范围')] },
  'project-gates': { title: '项目门禁记录', fields: [projectId, choice('gateType', '门禁类型', ['立项预审', '上线预检']), baseline, f('planVersion', '方案版本'), ruleVersion, f('findings', '检查发现', 'textarea'), evidence] },
  'project-closeouts': { title: '竣工归档记录', fields: [projectId, baseline, f('assetVersions', '交付资产及版本', 'textarea'), f('materials', '归档材料清单', 'textarea'), f('receipt', '同步回执'), owner] },
  'metamodels': { title: '元模型', fields: [choice('domain', '架构域', ['BUSINESS', 'APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION']), f('assetType', '资产类型'), version, f('fieldRules', '字段和校验规则', 'textarea'), f('relationRules', '端点与关系规则', 'textarea')] },
  'simulation-cases': { title: '仿真案例', fields: [assetId, f('runId', '仿真运行标识'), baseline, f('scenario', '变更方案', 'textarea'), f('contingency', '应急预案', 'textarea'), evidence] },
  'compliance-runs': { title: '合规巡检', fields: [f('domain', '架构域'), f('assetType', '资产类型'), baseline, f('ruleGroup', '规则组'), ruleVersion, f('findings', '问题摘要', 'textarea')] },
  'risks': { title: '风险预警', fields: [assetId, severity, f('source', '来源'), f('riskType', '风险类型'), owner, due, f('mitigation', '处置建议', 'textarea'), evidence] },
  'remediations': { title: '整改督办', fields: [f('riskId', '风险标识'), assetId, owner, due, baseline, f('resolution', '整改措施', 'textarea'), evidence] },
  'retirements': { title: '资产处置', fields: [assetId, choice('disposal', '处置类型', ['闲置', '下线', '归档', '废止']), f('replacementId', '替代资产'), f('effectiveDate', '计划生效日期', 'date'), f('dependencyPlan', '依赖清理方案', 'textarea'), evidence] },
} satisfies Record<string, OperationSpec>
export type Collection = keyof typeof operations
export const domainOperations: Record<Domain, Collection[]> = { BUSINESS: ['business-templates', 'business-scenarios', 'business-assessments'], APPLICATION: ['app-migrations', 'app-assessments'], DATA: ['data-standards', 'data-quality'], TECHNOLOGY: ['tech-compatibility', 'tech-costs', 'tech-roadmaps'], INTEGRATION: ['integration-templates', 'interface-incidents', 'cross-border'] }
