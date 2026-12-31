import type { Data, Domain } from './api'

export interface Field { key: string; label: string; kind?: 'textarea' | 'number' | 'date' | 'choice' | 'list' | 'datetime-local' | 'boolean'; options?: string[]; optionLabels?: Record<string, string>; required?: boolean; min?: number; max?: number; step?: number; placeholder?: string; readonly?: boolean }
const f = (key: string, label: string, kind?: Field['kind'], options?: string[]): Field => ({ key, label, kind, options })
const choice = (key: string, label: string, options: string[]): Field => f(key, label, 'choice', options)
const level = choice('level', '层级', ['L1', 'L2', 'L3', 'L4'])
const owner = f('owner', '责任人')
const system = f('system', '关联系统')
const classification = choice('classification', '密级', ['公开', '内部', '敏感', '核心涉密'])
const protocol = choice('protocol', '协议', ['HTTP', 'HTTPS', 'REST', 'SOAP', 'MQ', 'SFTP', '数据库同步', 'gRPC', '其他'])
const productDefinitionFields: Field[] = [
  f('purpose', '业务目的', 'textarea'), f('definition', '业务定义', 'textarea'), f('scope', '适用范围', 'textarea'),
  f('mandatory', '强制协商'), f('negotiation', '协商层级'), f('matrix', '矩阵标识'), f('role', '条件前提'), f('multi', '复选方式'),
  f('valueType', '条件类型'), f('unit', '度量单位'), f('rule', '业务规则', 'textarea'), f('defaultValue', '默认值'),
  f('customUnit', '自定义单位'), f('min', '起始值'), f('step', '步长'), f('max', '结束值'), f('enumeration', '取值列举', 'textarea'),
  f('remarks', '备注', 'textarea'), f('dataSource', '数据来源'), f('tableName', '表名'), f('fieldName', '字段名称'),
  f('fieldCode', '字段代码'), f('destination', '数据去向'),
]
export const domainTypes: Record<Domain, string[]> = {
  BUSINESS: ['TOPIC', 'DOMAIN', 'PROCESS', 'CAPABILITY', 'HIGH_REQUIREMENT', 'STAKEHOLDER', 'BUSINESS_ROLE', 'BUSINESS_EVENT', 'BUSINESS_OBJECT', 'ENTITY', 'PRODUCT', 'LEGACY_PRODUCT', 'MARKET', 'BUSINESS_COMPONENT', 'PRODUCT_CATEGORY', 'PRODUCT_COMPONENT', 'PRODUCT_CONDITION', 'PRODUCT_INFO'],
  APPLICATION: ['SYSTEM', 'SERVICE', 'COMPONENT', 'REQUIREMENT'],
  DATA: ['CONCEPT', 'LOGICAL_MODEL', 'TABLE', 'SCHEMA', 'FIELD', 'VIEW', 'DATASET', 'METRIC'],
  TECHNOLOGY: ['COMPONENT', 'SERVER', 'MIDDLEWARE', 'NETWORK', 'STORAGE', 'DATABASE', 'RACK'],
  INTEGRATION: ['INTERFACE', 'MESSAGE', 'INTEGRATION_FLOW'],
}
const domainFields: Record<Domain, Field[]> = {
  BUSINESS: [],
  APPLICATION: [owner, classification, choice('category', '系统分类', ['自研', '外购', '外包', 'SaaS', '外部系统']), f('vendor', '厂商'), f('goLiveDate', '投产日期', 'date'), choice('adaptation', '信创状态', ['待评估', '待迁移', '迁移中', '已适配'])],
  DATA: [owner, classification, system, f('source', '数据来源'), f('standardVersion', '引用标准版本')],
  TECHNOLOGY: [owner, f('vendor', '厂商'), f('productVersion', '组件版本'), f('environment', '部署环境'), f('location', '机房／机柜'), f('supportEnd', '维保到期', 'date')],
  INTEGRATION: [owner, classification, protocol, f('provider', '提供方'), f('consumer', '调用方'), f('messageVersion', '报文版本'), f('timeout', '超时（毫秒）', 'number')],
}
const marketFields = (attributes?: Data): Field[] => {
  const cls = String(attributes?.marketClass || '')
  const parentLabel = cls === '渠道' ? '渠道细分（上级）' : cls === '合作方' ? '合作方分类（上级）' : cls === '客户' ? '客户细分（上级）' : '上级分类'
  return [
    f('parentName', parentLabel),
    f('parentCode', '上级分类编码'),
    f('marketLevel', '所在层级'),
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围', 'textarea'), required: true },
    { ...choice('marketClass', '市场分类', ['客户', '渠道', '合作方']), required: true },
  ]
}
const processFields = (attributes?: Data): Field[] => {
  const kind = String(attributes?.processKind || attributes?.level || '')
  if (kind === 'VALUE_STREAM' || kind === 'L2') {
    return [
      { ...f('orderNo', '价值流序号'), required: true },
      { ...choice('streamClass', '价值流分类', ['计划', '执行', '监督']), required: true },
      { ...f('purpose', '价值流目的', 'textarea'), required: true },
      { ...f('definition', '价值流定义', 'textarea'), required: true },
      { ...f('scope', '价值流范围-描述', 'textarea'), required: true },
      f('scopeStart', '价值流范围-起点'),
      f('scopeEnd', '价值流范围-结束'),
      f('activitiesText', '对应活动名单', 'textarea'),
      { ...f('domainName', '业务领域'), required: true },
      f('topic', '场景主题'),
    ]
  }
  if (kind === 'ACTIVITY' || kind === 'L3') {
    return [
      { ...f('orderNo', '序号'), required: true },
      f('eventName', '业务事件'),
      f('verbClass', '动词类'),
      f('verb', '动词'),
      { ...f('purpose', '活动目的', 'textarea'), required: true },
      { ...f('definition', '活动定义', 'textarea'), required: true },
      { ...f('scope', '活动范围-描述', 'textarea'), required: true },
      f('scopeStart', '活动范围-起点'),
      f('scopeEnd', '活动范围-结束'),
      f('scopeInclude', '活动范围-包括', 'textarea'),
      f('scopeExclude', '活动范围-不包括', 'textarea'),
      f('inputInfo', '输入业务信息', 'textarea'),
      f('inputEntities', '输入实体'),
      f('outputInfo', '输出业务信息', 'textarea'),
      f('outputEntities', '输出实体'),
      f('subdomain', '子领域'),
      f('customers', '客户（C）'),
      f('products', '产品（P）'),
      f('channels', '渠道（C）'),
      f('partners', '合作方（P）'),
      f('domainName', '业务领域'),
      f('valueStreamName', '所属价值流'),
      f('valueStreamCode', '价值流编码'),
      f('topic', '场景主题'),
    ]
  }
  if (kind === 'TASK' || kind === 'L4') {
    return [
      f('flowName', '流程名称'),
      { ...f('orderNo', '序号'), required: true },
      { ...f('pds', '目的', 'textarea'), required: true },
      { ...f('definition', '定义', 'textarea'), required: true },
      { ...f('scope', '范围-描述', 'textarea'), required: true },
      f('scopeInclude', '范围-包括', 'textarea'),
      f('scopeExclude', '范围-不包括', 'textarea'),
      { ...f('inputInfo', '输入信息', 'textarea'), required: true },
      { ...f('outputInfo', '输出信息', 'textarea'), required: true },
      f('entities', '实体', 'textarea'),
      f('primaryEntity', '主要责任实体'),
      f('businessComponent', '业务组件'),
      f('customers', '客户'),
      f('products', '基础产品'),
      f('channels', '渠道'),
      f('partners', '合作方'),
      { ...f('businessRole', '角色'), required: true },
      f('operationMode', '操作类型'),
      f('topic', '场景主题'),
      f('domainName', '业务领域'),
    ]
  }
  return [
    { ...choice('processKind', '流程层级', ['VALUE_STREAM', 'ACTIVITY', 'TASK']), optionLabels: { VALUE_STREAM: '价值流 L2', ACTIVITY: '活动 L3', TASK: '任务 L4' }, required: true },
    { ...choice('level', '层级', ['L2', 'L3', 'L4']), required: true },
    { ...f('topic', '场景主题'), required: true },
    f('orderNo', '序号'),
  ]
}
const perType: Record<string, Field[]> = {
  TOPIC: [f('topic', '业务专题')],
  DOMAIN: [
    { ...f('domainLevelName', '业务领域层级名称'), required: true },
    f('serviceClass', '产品服务分类'),
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围-描述', 'textarea'), required: true },
    f('scopeInclude', '范围-包括', 'textarea'),
    f('scopeExclude', '范围-不包括', 'textarea'),
    f('capabilityText', '能力描述', 'textarea'),
    f('executiveRole', '执行角色'),
    f('systems', '关联系统'),
    f('departments', '相关部门'),
    f('topic', '场景主题'),
  ],
  ENTITY: [
    { ...f('businessObject', '业务对象名称'), required: true },
    { ...f('isCore', '是否核心实体', 'boolean'), required: true },
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围', 'textarea'), required: true },
    f('implementationMode', '操作类型'),
    f('sourceAction', '操作'),
    f('description', '补充说明', 'textarea'),
  ],
  BUSINESS_OBJECT: [
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围', 'textarea'), required: true },
    { ...f('subject', '主题'), required: true },
    f('objectOwner', '业务对象负责人'),
    f('architect', '专项架构师-业务架构方向'),
    f('sourceAction', '操作'),
  ],
  PRODUCT: [
    f('productLine', '产品线'),
    f('productGroup', '产品组'),
    f('legacyProductText', '对应客户现状表三级产品'),
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围（包括/不包括）', 'textarea'), required: true },
    f('remarks', '备注', 'textarea'),
    { ...choice('productTier', '产品层级', ['产品线', '产品组', '基础产品']), required: true },
    f('parentName', '上级产品名称'),
  ],
  PRODUCT_CATEGORY: [
    f('productLine', '产品线'),
    f('productGroup', '产品组'),
    f('purpose', '目的', 'textarea'),
    f('definition', '定义', 'textarea'),
    f('scope', '范围（包括/不包括）', 'textarea'),
    f('remarks', '备注', 'textarea'),
    choice('productTier', '产品层级', ['产品线', '产品组']),
  ],
  PRODUCT_COMPONENT: [f('purpose', '业务目的', 'textarea'), f('definition', '业务定义', 'textarea'), f('scope', '适用范围', 'textarea'), f('remarks', '备注', 'textarea')],
  PRODUCT_CONDITION: productDefinitionFields,
  PRODUCT_INFO: [choice('infoType', '信息类型', ['产品属性', '关系信息']), ...productDefinitionFields],
  LEGACY_PRODUCT: [],
  MARKET: [
    f('parentName', '上级分类'),
    f('parentCode', '上级分类编码'),
    f('marketLevel', '所在层级'),
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围', 'textarea'), required: true },
    { ...choice('marketClass', '市场分类', ['客户', '渠道', '合作方']), required: true },
  ],
  CAPABILITY: [
    { ...f('level1Name', '一级业务能力'), required: true },
    { ...f('level2Name', '二级业务能力'), required: true },
    choice('implementationStatus', '是否实现', ['已实现', '未实现']),
    f('topicText', '对应专题'),
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围', 'textarea'), required: true },
    f('ownerDepartment', '主责部门'),
    f('sourceBasis', '来源'),
    f('responsibleComponentText', '责任组件'),
    f('responsibleActivityText', '责任活动'),
    { ...f('domainName', '所属领域'), required: true },
    { ...level, required: true },
  ],
  HIGH_REQUIREMENT: [
    f('requirementNo', '需求编号'),
    { ...f('description', '需求描述', 'textarea'), required: true },
    { ...f('domainName', '业务领域'), required: true },
    f('relatedCapabilities', '关联能力', 'textarea'),
    choice('priority', '优先级', ['高', '中', '低']),
    f('painPoint', '现状痛点', 'textarea'),
    f('proposingDepartment', '提出部门'),
    f('expectedOutcome', '期望目标', 'textarea'),
    f('digitalDirection', '数智化方向'),
  ],
  STAKEHOLDER: [
    f('domainName', '业务领域'),
    { ...f('relationType', '关系类型'), required: true },
    f('purpose', '干系人目的'),
    f('definition', '干系人定义'),
    f('scope', '干系人范围'),
    f('actualDepartment', '对应实际部门/岗位（来源：流程梳理）'),
  ],
  BUSINESS_ROLE: [
    { ...f('domainName', '业务领域'), required: true },
    { ...f('purpose', '目的', 'textarea'), required: true },
    { ...f('definition', '定义', 'textarea'), required: true },
    { ...f('scope', '范围-描述', 'textarea'), required: true },
    f('scopeInclude', '范围-包括', 'textarea'),
    f('scopeExclude', '范围-不包括', 'textarea'),
  ],
  BUSINESS_EVENT: [
    f('domainName', '业务领域'),
    f('externalStakeholder', '外部干系人'),
    f('eventType', '事件类型'),
    f('trigger', '触发'),
    f('purpose', '事件目的'),
    f('definition', '事件定义'),
    f('scope', '事件范围'),
    f('dailyFrequency', '日发生频率'),
    f('annualGrowthRate', '年增长率'),
  ],
  BUSINESS_COMPONENT: [
    f('seq', '序号', 'number'),
    f('category', '一级分类'),
    f('group', '二级分组'),
    f('description', '财务公司视角说明', 'textarea'),
  ],
  TABLE: [f('schema', 'Schema'), f('tableName', '物理表名'), f('columns', '字段定义', 'textarea')],
  FIELD: [f('columnName', '列名'), f('dataType', '数据类型')],
  RACK: [f('capacityU', '容量（U）', 'number'), f('rackCode', '机柜编号')],
  INTERFACE: [f('endpoint', '服务地址'), f('method', '调用方式')],
  INTEGRATION_FLOW: [f('retryPolicy', '重试策略', 'textarea'), f('exceptionPolicy', '异常策略', 'textarea')],
}
function dedupeFields(fields: Field[]): Field[] {
  const seen = new Set<string>()
  return fields.filter((field) => (seen.has(field.key) ? false : (seen.add(field.key), true)))
}
export const assetFields = (domain: Domain, type: string, attributes?: Data): Field[] => {
  const typeFields = domain === 'BUSINESS' && type === 'PROCESS'
    ? processFields(attributes)
    : domain === 'BUSINESS' && type === 'MARKET'
      ? marketFields(attributes)
      : (perType[type] || [])
  const base = [...domainFields[domain], ...typeFields]
  if (domain !== 'BUSINESS' && !base.some((field) => field.key === 'description')) base.push(f('description', '说明', 'textarea'))
  return dedupeFields(base)
}
export const fieldLabels = (fields: Field[]) => Object.fromEntries(fields.map(field => [field.key, field.label]))

export const operations = {
  'projects': { title: '项目台账' },
  'business-templates': { title: '业务模板' },
  'business-scenarios': { title: '场景架构包' },
  'business-assessments': { title: '成熟度评估' },
  'app-migrations': { title: '应用迁移' },
  'app-assessments': { title: '应用评级' },
  'data-standards': { title: '数据标准' },
  'data-quality': { title: '质量问题' },
  'tech-compatibility': { title: '兼容预检' },
  'tech-costs': { title: '成本台账' },
  'tech-roadmaps': { title: '技术路线' },
  'interface-incidents': { title: '接口异常' },
  'integration-templates': { title: '集成模板' },
  'cross-border': { title: '跨区域治理' },
  'report-schedules': { title: '报表计划' },
  'report-dashboards': { title: '报表看板' },
  'admin-config': { title: '平台配置' },
  'admin-notifications': { title: '消息运营' },
  'project-gates': { title: '项目门禁记录' },
  'project-closeouts': { title: '竣工归档记录' },
  'metamodels': { title: '元模型' },
  'simulation-cases': { title: '仿真案例' },
  'compliance-runs': { title: '合规巡检' },
  'risks': { title: '风险预警' },
  'remediations': { title: '整改督办' },
  'retirements': { title: '资产处置' },
}
export type Collection = keyof typeof operations

export interface CatalogField {
  name: string
  type: 'TEXT' | 'REFERENCE' | 'ID' | 'ID_LIST' | 'REFERENCES' | 'TEXT_LIST' | 'CHOICE' | 'INTEGER' | 'DECIMAL' | 'DATE' | 'INSTANT' | 'CRON' | 'ZONE' | 'CURRENCY'
  required: boolean
  values: string[]
  min?: number | null
  max?: number | null
}
export interface Definition {
  collection: Collection
  writeRoles: string[]
  editableStatuses: string[]
  fields: CatalogField[]
  actions: { action: string; from: string[]; roles: string[]; evidence: CatalogField[] }[]
}
const names: Record<string, string> = {
  sourceSystem: '来源系统', sourceId: '来源标识', department: '责任部门', businessDomain: '业务域', objective: '建设目标', plannedStart: '计划开始', plannedEnd: '计划完成',
  templateType: '模板对象', version: '版本', modelRef: '模型引用', tags: '标签', templateId: '业务模板', processAssetId: '流程资产', participants: '参与方', targetAssetId: '评估资产', assessmentType: '评估类型', criteria: '评估标准',
  applicationId: '应用资产', targetEnvironment: '目标环境', strategy: '迁移策略', plannedDate: '计划日期', replacementAssetId: '替代资产', projectId: '关联项目', businessScore: '业务得分', securityScore: '安全得分', operationsScore: '运维得分', coverageScore: '覆盖得分',
  standardVersion: '标准版本', businessDefinition: '业务定义', dataType: '数据类型', allowedValues: '允许值', dataAssetId: '数据资产', dimension: '质量维度', ruleRef: '规则引用', thresholdPercent: '阈值（%）',
  componentAssetId: '组件资产', targetPlatform: '目标平台', componentVersion: '组件版本', testPlanRef: '测试计划引用', amount: '金额', currency: '币种', costType: '费用类型', periodStart: '期间开始', periodEnd: '期间结束', milestone: '里程碑', targetDate: '目标日期', targetVersion: '目标版本',
  interfaceId: '接口资产', severity: '风险级别', detectedAt: '发现时间', symptom: '异常现象', incidentRef: '事件引用', protocol: '协议', schemaRef: '结构引用', classification: '密级', sourceRegion: '源区域', destinationRegion: '目标区域', filingRef: '备案引用', encryptionEvidenceRef: '加密证据引用', expiresAt: '到期时间',
  reportType: '报表类型', cron: 'Cron 表达式', timeZone: '时区', format: '格式', title: '看板标题', metricCodes: '指标编码', layout: '布局', refreshMinutes: '刷新间隔（分钟）',
  settingKey: '配置项', value: '配置值', effectiveAt: '生效时间', channel: '渠道', audience: '接收范围', message: '消息正文',
  gateType: '门禁类型', planVersionId: '方案版本标识', attachmentVersionIds: '附件版本标识', baselineIds: '基线标识', deploymentScope: '部署范围', architectureDiagramId: '架构图标识', designDocumentId: '设计文档标识', operationsManualId: '运维手册标识',
  topologyId: '拓扑图标识', interfaceDocumentId: '接口文档标识', implementationPlanId: '实施方案标识', assetVersionIds: '交付资产版本',
  modelVersion: '模型版本', assetTypes: '资产类型', relationshipTypes: '关系类型', impactPreviewRef: '影响预览引用', scenarioRef: '场景引用', algorithmVersion: '算法版本', assumptions: '仿真假设', ruleSetVersion: '规则集版本', scope: '适用范围', domain: '架构域',
  riskType: '风险类型', owner: '责任人', assetId: '关联资产', sourceRef: '来源引用', dueDate: '截止日期', riskId: '关联风险', correctiveAction: '整改措施', disposition: '处置类型', reason: '原因', effectiveDate: '生效日期',
  resolutionRef: '处理结果引用', verificationRef: '复核凭证引用', approvalRef: '审批凭证引用', acceptanceRef: '验收凭证引用', resultRef: '执行结果引用', dispatchKey: '派发幂等键', dependencyReviewRef: '依赖审查引用', executionRef: '执行凭证引用',
}
const choices: Record<string, string> = {
  reviewReminderDays: '评审提醒天数', reportRetentionDays: '报表保留天数', notificationBatchSize: '消息批次大小', IN_APP: '站内', EMAIL: '邮件', DESIGNERS: '架构建模人', REVIEWERS: '评审人', ALL_ORG: '全机构',
  PRE_REVIEW: '立项预审', GO_LIVE: '上线预检', LICENSE: '授权', SUPPORT: '维保', INFRASTRUCTURE: '基础设施', OPERATIONS: '运维',
  PROJECT: '项目', ORGANIZATION: '机构', MATURITY: '成熟度', GAP: '差距', PERFORMANCE: '性能', HEALTH: '健康度', REDUNDANCY: '冗余', MODERNIZATION: '现代化',
  REHOST: '重新托管', REPLATFORM: '更换平台', REFACTOR: '重构', REPLACE: '替换', RETIRE: '退役', COMPLETENESS: '完整性', ACCURACY: '准确性', CONSISTENCY: '一致性', TIMELINESS: '及时性', UNIQUENESS: '唯一性', VALIDITY: '有效性',
  ASSET_INVENTORY: '资产存量', CHANGE_SUMMARY: '变更汇总', RISK_REGISTER: '风险台账', PROJECT_STATUS: '项目状态', INTERFACE_HEALTH: '接口健康', SUMMARY: '汇总', GRID: '网格', TREND: '趋势',
}
export const actionLabels: Record<string, string> = {
  submit: '提交', approve: '通过', return: '退回', publish: '发布', archive: '归档', queue: '加入队列', start: '开始', complete: '完成', fail: '标记失败', retry: '重试', cancel: '取消', investigate: '调查', resolve: '处理完成', close: '关闭', reopen: '重开', revoke: '撤销', expire: '标记过期', enable: '启用', pause: '暂停', retire: '退役', dispatch: '立即派发', mitigate: '开始处置', submit_verification: '提交复核', confirm_execution: '确认执行',
}
export const needsComment = (action: string) => /^(return|reopen)/.test(action) || ['cancel', 'terminate', 'revoke', 'fail'].includes(action)
const kinds: Partial<Record<CatalogField['type'], Field['kind']>> = { ID_LIST: 'list', REFERENCES: 'list', TEXT_LIST: 'list', CHOICE: 'choice', INTEGER: 'number', DECIMAL: 'number', DATE: 'date', INSTANT: 'datetime-local' }
const hints: Record<string, string> = { cron: '0 0 9 * * *', timeZone: 'Asia/Shanghai', currency: '三位币种代码，如 CNY', assetVersionIds: '每行一个基线中的资产 UUID:版本号', baselineIds: '每行一个基线 UUID', dispatchKey: '同一次派发重试时使用相同的键' }
export const gateMaterials = (type: unknown) => type === 'PRE_REVIEW' ? ['planVersionId', 'attachmentVersionIds'] : type === 'GO_LIVE' ? ['baselineIds', 'deploymentScope', 'architectureDiagramId', 'designDocumentId', 'operationsManualId'] : []
export function catalogFields(schema: CatalogField[], data: Record<string, unknown> = {}, editing = false): Field[] {
  return schema.map(({ name: key, type, values, required, min, max }) => {
    if (key === 'value') max = data.settingKey === 'reviewReminderDays' ? 365 : data.settingKey === 'notificationBatchSize' ? 1000 : 3650
    const multiline = ['message', 'objective', 'symptom', 'businessDefinition', 'correctiveAction', 'reason'].includes(key)
    return {
      key, label: (names[key] || key) + (gateMaterials(data.gateType).includes(key) ? '（提交时必填）' : ''), kind: multiline ? 'textarea' : kinds[type], options: values, optionLabels: choices,
      required: required || key === 'dispatchKey' || (key === 'domain' && data.scope === 'DOMAIN') || (key === 'projectId' && data.scope === 'PROJECT'),
      readonly: editing && ['projectId', 'riskId', 'gateType'].includes(key), min: min ?? undefined, max: max ?? undefined, step: type === 'INTEGER' ? 1 : undefined,
      placeholder: hints[key] || (type === 'ID' ? 'UUID' : type === 'REFERENCE' ? '以字母或数字开头的引用标识' : type === 'INTEGER' ? `${min} 至 ${max} 的整数` : undefined),
    }
  })
}
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i
const reference = /^[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,127}$/
export function payload(schema: CatalogField[], values: Record<string, unknown>, before?: Record<string, unknown>) {
  const data: Record<string, unknown> = {}
  for (const { name, type, required } of schema) {
    const raw = values[name]
    const value = typeof raw === 'string' ? raw.trim() : raw
    const title = names[name] || name
    if (value == null || value === '' || (Array.isArray(value) && !value.length)) {
      if (required || name === 'dispatchKey') throw new Error(`请填写${title}。`)
      if (before?.[name] != null) data[name] = null
      continue
    }
    if (Array.isArray(value) && (value.length > 100 || new Set(value).size !== value.length)) throw new Error(`${title}最多填写 100 项，不能重复。`)
    for (const item of Array.isArray(value) ? value : [value]) {
      if (['ID', 'ID_LIST'].includes(type) && !uuid.test(item)) throw new Error(`${title}需使用 UUID。`)
      if (['REFERENCE', 'REFERENCES'].includes(type) && !reference.test(item)) throw new Error(`${title}需以英文字母或数字开头，只允许字母、数字和 ._:/@-，最多 128 个字符。`)
      if ((type === 'TEXT_LIST' && item.length > 200) || (type === 'TEXT' && item.length > 2000)) throw new Error(`${title}超出长度限制。`)
      if (name === 'assetVersionIds') {
        const [id, version, extra] = item.split(':')
        if (!uuid.test(id) || !/^[1-9]\d{0,9}$/.test(version) || Number(version) > 2147483647 || extra !== undefined) throw new Error('交付资产版本需使用“资产 UUID:正整数版本号”。')
      }
    }
    data[name] = value
  }
  return data
}
export const domainOperations: Record<Domain, Collection[]> = { BUSINESS: ['business-templates', 'business-scenarios', 'business-assessments'], APPLICATION: ['app-migrations', 'app-assessments'], DATA: ['data-standards', 'data-quality'], TECHNOLOGY: ['tech-compatibility', 'tech-costs', 'tech-roadmaps'], INTEGRATION: ['integration-templates', 'interface-incidents', 'cross-border'] }
