import assert from 'node:assert/strict';

const BASE = process.env.EAM_BASE || 'http://eam.ycoda.cn/api/v1';
const ADMIN_PASSWORD = process.env.EAM_ADMIN_PASSWORD;
const SEED_PASSWORD = process.env.EAM_SEED_PASSWORD;
const SEED_PREFIX = process.env.EAM_SEED_PREFIX || 'demo';
assert.ok(ADMIN_PASSWORD, 'EAM_ADMIN_PASSWORD is required');
assert.ok(SEED_PASSWORD && SEED_PASSWORD.length >= 12, 'EAM_SEED_PASSWORD (12+ chars) is required');

let token = '';
async function api(path, { method = 'GET', body, auth = token, status = [200, 201, 202, 204], headers = {} } = {}) {
  const response = await fetch(BASE + path, {
    method,
    headers: {
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...(auth ? { Authorization: `Bearer ${auth}` } : {}),
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(30000),
  });
  const raw = await response.text();
  const allowed = Array.isArray(status) ? status : [status];
  if (!allowed.includes(response.status)) {
    throw new Error(`${method} ${path} -> ${response.status} ${raw.slice(0, 300)}`);
  }
  return raw && response.headers.get('content-type')?.includes('json') ? JSON.parse(raw) : raw;
}
const list = value => (Array.isArray(value) ? value : value?.items ?? []);
const sameId = (a, b) => a != null && b != null && String(a) === String(b);
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

async function login(username, password) {
  const result = await api('/session/login', { method: 'POST', body: { username, password }, auth: '' });
  assert.ok(result.token, `login failed for ${username}`);
  return result.token;
}

const admin = await login('admin', ADMIN_PASSWORD);
token = admin;
for (const [username, displayName, role] of [
  [`${SEED_PREFIX}.designer`, '演示数据设计员', 'DESIGNER'],
  [`${SEED_PREFIX}.reviewer`, '演示数据评审员', 'REVIEWER'],
]) {
  try {
    await api('/admin/users', { method: 'POST', body: { username, displayName, role, password: SEED_PASSWORD } });
    console.log('created account', username);
  } catch (error) {
    if (!String(error.message).includes('409')) throw error;
  }
}
const designer = await login(`${SEED_PREFIX}.designer`, SEED_PASSWORD);
const reviewer = await login(`${SEED_PREFIX}.reviewer`, SEED_PASSWORD);

let secondReviewer;
async function reviewChange(change, comment) {
  const decide = auth => api(`/governance/changes/${change.id}/decisions`, {
    method: 'POST', auth, body: { decision: 'APPROVE', comment, round: change.round },
  });
  const result = await decide(reviewer);
  if (result.status !== 'PENDING_REVIEW') return result;
  const { EAM_SECOND_REVIEWER, EAM_SECOND_REVIEWER_PASSWORD } = process.env;
  assert.ok(EAM_SECOND_REVIEWER && EAM_SECOND_REVIEWER_PASSWORD,
    '当前工单等待下一位评审人，请使用 EAM_SECOND_REVIEWER 与 EAM_SECOND_REVIEWER_PASSWORD 配置独立测试账号');
  secondReviewer ??= await login(EAM_SECOND_REVIEWER, EAM_SECOND_REVIEWER_PASSWORD);
  return decide(secondReviewer);
}

const assetCache = new Map();
async function loadAssets() {
  for (const domain of ['BUSINESS', 'APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION']) {
    for (const asset of list(await api(`/modeling/assets?domain=${domain}`))) assetCache.set(asset.code, asset);
  }
}

function canonical(value) {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`;
  if (value && typeof value === 'object') return `{${Object.keys(value).sort().map(key => `${JSON.stringify(key)}:${canonical(value[key])}`).join(',')}}`;
  return JSON.stringify(value);
}

async function publishAsset(spec, existing) {
  const draft = await api('/modeling/drafts', {
    method: 'POST', auth: designer,
    body: existing
      ? { assetId: existing.id, name: spec.name, attributes: spec.attributes ?? {} }
      : { domain: spec.domain, type: spec.type, code: spec.code, name: spec.name, attributes: spec.attributes ?? {} },
  });
  const relations = (spec.relations ?? []).map(([code, type]) => {
    const target = assetCache.get(code);
    assert.ok(target, `relation target ${code} must be published before ${spec.code}`);
    return { targetId: target.id, type };
  });
  const edited = await api(`/modeling/drafts/${draft.id}`, {
    method: 'PATCH', auth: designer,
    body: { revision: draft.revision, name: spec.name, attributes: spec.attributes ?? {}, relations },
  });
  const change = await api('/governance/changes', {
    method: 'POST', auth: designer,
    body: { draftId: draft.id, draftRevision: edited.revision, reason: `演示数据：${spec.name}` },
  });
  let decided = await reviewChange(change, '演示数据初始化审批通过');
  for (let attempt = 0; attempt < 20 && !decided.baselineId; attempt++) {
    if (decided.status === 'RELEASE_FAILED') {
      decided = await api(`/governance/changes/${change.id}/retry`, { method: 'POST', auth: reviewer });
    }
    if (decided.baselineId) break;
    await sleep(400);
    decided = await api(`/governance/changes/${change.id}`, { auth: reviewer });
  }
  assert.ok(decided.baselineId, `release did not complete for ${spec.code} (status ${decided.status})`);
  const assets = list(await api(`/modeling/assets?domain=${spec.domain}`));
  const published = assets.find(asset => asset.code === spec.code);
  assert.ok(published, `published asset not visible for ${spec.code}`);
  assetCache.set(spec.code, published);
  return published;
}

const synced = new Set();
async function ensureAsset(spec) {
  const existing = assetCache.get(spec.code);
  if (existing) {
    if (!spec.sync || canonical(existing.attributes) === canonical(spec.attributes ?? {})) return existing.id;
    synced.add(spec.code);
    return (await publishAsset(spec, existing)).id;
  }
  return (await publishAsset(spec)).id;
}

const assets = [
  { code: 'BD-RETAIL-LOAN', domain: 'BUSINESS', type: 'DOMAIN', name: '零售信贷', attributes: { owner: '零售信贷部', level: 'L1', description: '个人与小微企业信贷业务领域' } },
  { code: 'BD-TREASURY', domain: 'BUSINESS', type: 'DOMAIN', name: '资金与清算', attributes: { owner: '资金运营部', level: 'L1', description: '资金头寸与日终清算领域' } },
  { code: 'BC-CREDIT-APPROVAL', domain: 'BUSINESS', type: 'CAPABILITY', name: '授信审批能力', attributes: { owner: '风险管理部', level: 'L2' }, relations: [['BD-RETAIL-LOAN', 'PART_OF']] },
  { code: 'BC-SETTLEMENT', domain: 'BUSINESS', type: 'CAPABILITY', name: '资金清算能力', attributes: { owner: '资金运营部', level: 'L2' }, relations: [['BD-TREASURY', 'PART_OF']] },
  { code: 'BP-LOAN-APPLY', domain: 'BUSINESS', type: 'PROCESS', name: '个人贷款申请流程', attributes: { owner: '零售信贷部', level: 'L3', sla: 'T+1' }, relations: [['BC-CREDIT-APPROVAL', 'SUPPORTS'], ['BD-RETAIL-LOAN', 'PART_OF']] },
  { code: 'BP-EOD-SETTLE', domain: 'BUSINESS', type: 'PROCESS', name: '日终资金清算流程', attributes: { owner: '资金运营部', level: 'L3', window: '23:00-01:00' }, relations: [['BC-SETTLEMENT', 'SUPPORTS']] },
  { code: 'BE-CUSTOMER', domain: 'BUSINESS', type: 'ENTITY', name: '客户', attributes: { owner: '数据管理部', core: true }, relations: [['BP-LOAN-APPLY', 'READS']] },
  { code: 'BE-LOAN-CONTRACT', domain: 'BUSINESS', type: 'ENTITY', name: '贷款合同', attributes: { owner: '零售信贷部', core: true }, relations: [['BP-LOAN-APPLY', 'WRITES']] },
  { code: 'BPL-RETAIL-LOAN', domain: 'BUSINESS', type: 'PRODUCT', name: '零售信贷产品线', attributes: { owner: '产品管理部', productTier: '产品线' }, relations: [['BD-RETAIL-LOAN', 'PART_OF']] },
  { code: 'BPG-CONSUMER-LOAN', domain: 'BUSINESS', type: 'PRODUCT', name: '消费信贷产品组', attributes: { owner: '产品管理部', productTier: '产品组', parentCode: 'BPL-RETAIL-LOAN' }, relations: [['BD-RETAIL-LOAN', 'PART_OF']] },
  { code: 'BPR-CONSUMER-LOAN', domain: 'BUSINESS', type: 'PRODUCT', name: '个人消费贷', sync: true, attributes: { owner: '产品管理部', productTier: '基础产品', parentCode: 'BPG-CONSUMER-LOAN', rate: '3.45%', limit: '30万元', conditions: '年龄22-60周岁，征信良好' }, relations: [['BD-RETAIL-LOAN', 'PART_OF']] },
  { code: 'BM-RETAIL', domain: 'BUSINESS', type: 'MARKET', name: '零售客户群', attributes: { owner: '渠道管理部', marketClass: '客户', segment: '个人客户与小微客户' }, relations: [['BD-RETAIL-LOAN', 'PART_OF']] },
  { code: 'BM-MOBILE-CHANNEL', domain: 'BUSINESS', type: 'MARKET', name: '手机银行渠道', sync: true, attributes: { owner: '渠道管理部', marketClass: '渠道', parentCode: 'BM-RETAIL', channel: 'MOBILE' }, relations: [['BPR-CONSUMER-LOAN', 'SUPPORTS']] },
  { code: 'APP-CREDIT-CORE', domain: 'APPLICATION', type: 'SYSTEM', name: '信贷核心系统', attributes: { owner: '科技部', criticality: 'CORE', vendor: '自研' }, relations: [['BC-CREDIT-APPROVAL', 'SUPPORTS'], ['BP-LOAN-APPLY', 'SUPPORTS']] },
  { code: 'APP-SETTLEMENT', domain: 'APPLICATION', type: 'SYSTEM', name: '资金清算系统', attributes: { owner: '科技部', criticality: 'CORE', vendor: '自研' }, relations: [['BC-SETTLEMENT', 'SUPPORTS'], ['BP-EOD-SETTLE', 'SUPPORTS']] },
  { code: 'APP-CREDIT-SERVICE', domain: 'APPLICATION', type: 'SERVICE', name: '授信审批服务', attributes: { owner: '科技部', runtime: 'Java 17' }, relations: [['APP-CREDIT-CORE', 'PART_OF']] },
  { code: 'APP-CUSTOMER-CENTER', domain: 'APPLICATION', type: 'SYSTEM', name: '客户中心', attributes: { owner: '科技部', criticality: 'IMPORTANT' }, relations: [['BE-CUSTOMER', 'SUPPORTS']] },
  { code: 'DA-CUSTOMER-MASTER', domain: 'DATA', type: 'CONCEPT', name: '客户主数据', attributes: { owner: '数据管理部', securityLevel: '敏感' }, relations: [['BE-CUSTOMER', 'MAPS_TO']] },
  { code: 'DA-LOAN-LOGICAL', domain: 'DATA', type: 'LOGICAL_MODEL', name: '贷款合同逻辑模型', attributes: { owner: '数据管理部', version: 'v1.2' }, relations: [['DA-CUSTOMER-MASTER', 'DEPENDS_ON']] },
  { code: 'DA-T-LOAN-CONTRACT', domain: 'DATA', type: 'TABLE', name: '贷款合同表', attributes: { owner: '数据管理部', database: 'PG-CORE', rows: '1200万' }, relations: [['DA-LOAN-LOGICAL', 'PART_OF'], ['APP-CREDIT-CORE', 'READS']] },
  { code: 'DA-T-CUSTOMER', domain: 'DATA', type: 'TABLE', name: '客户信息表', attributes: { owner: '数据管理部', database: 'PG-CORE', rows: '860万' }, relations: [['DA-CUSTOMER-MASTER', 'PART_OF'], ['APP-CUSTOMER-CENTER', 'READS']] },
  { code: 'DA-NPL-RATIO', domain: 'DATA', type: 'METRIC', name: '不良贷款率', attributes: { owner: '风险管理部', formula: '不良余额/贷款余额' }, relations: [['DA-T-LOAN-CONTRACT', 'DEPENDS_ON']] },
  { code: 'TE-SRV-APP01', domain: 'TECHNOLOGY', type: 'SERVER', name: '生产应用服务器-01', attributes: { ip: '10.20.1.11', os: 'Alibaba Cloud Linux 3', cpu: '8C', memory: '32G' }, relations: [['APP-CREDIT-CORE', 'HOSTS']] },
  { code: 'TE-MQ-KAFKA', domain: 'TECHNOLOGY', type: 'MIDDLEWARE', name: 'Kafka 消息集群', attributes: { version: '3.7.2', nodes: 3, owner: '中间件团队' }, relations: [['APP-CREDIT-CORE', 'SUPPORTS'], ['APP-SETTLEMENT', 'SUPPORTS']] },
  { code: 'TE-DB-PG', domain: 'TECHNOLOGY', type: 'DATABASE', name: 'PostgreSQL 主库', attributes: { version: '13', mode: '主备', owner: 'DBA 团队' }, relations: [['APP-CREDIT-CORE', 'SUPPORTS']] },
  { code: 'TE-RACK-A01', domain: 'TECHNOLOGY', type: 'RACK', name: 'A01 机柜', attributes: { room: '北京亦庄机房', capacity: '42U' }, relations: [['TE-SRV-APP01', 'HOSTS']] },
  { code: 'IN-CREDIT-QUERY', domain: 'INTEGRATION', type: 'INTERFACE', name: '授信查询接口', attributes: { protocol: 'HTTP', provider: '客户中心', consumer: '信贷核心', sla: '200ms' }, relations: [['APP-CREDIT-CORE', 'CALLS'], ['APP-CUSTOMER-CENTER', 'PROVIDES']] },
  { code: 'IN-SETTLE-MSG', domain: 'INTEGRATION', type: 'INTERFACE', name: '清算报文接口', attributes: { protocol: 'MQ', topic: 'settlement.eod', consumer: '清算系统' }, relations: [['APP-SETTLEMENT', 'CALLS'], ['TE-MQ-KAFKA', 'DEPENDS_ON']] },
  { code: 'IN-FLOW-EOD', domain: 'INTEGRATION', type: 'INTEGRATION_FLOW', name: '日终清算集成流程', attributes: { trigger: '定时 23:30', steps: 5 }, relations: [['IN-SETTLE-MSG', 'PART_OF'], ['BP-EOD-SETTLE', 'SUPPORTS']] },
];

await loadAssets();
let created = 0;
for (const spec of assets) {
  const existed = assetCache.has(spec.code);
  await ensureAsset(spec);
  if (!existed) created++;
  console.log('asset', spec.code, existed ? (synced.has(spec.code) ? 'synced' : 'existing') : 'published');
}
console.log(`assets ready: ${assets.length} (new ${created})`);

const baselines = list(await api('/governance/baselines', { auth: reviewer }));
const baselineId = baselines[0]?.id;
assert.ok(baselineId, 'at least one baseline is required');
const id = code => assetCache.get(code).id;

const catalog = list(await api('/operations/catalog', { auth: admin }));
const definitions = new Map(catalog.map(definition => [definition.collection, definition]));
const reviewActions = new Set(['approve', 'publish', 'close', 'return', 'revoke', 'expire', 'confirm_execution']);
const adminOnly = new Set(['admin-config', 'metamodels', 'admin-notifications']);
function canAct(collection, item, action) {
  const rule = definitions.get(collection)?.actions?.find(candidate => candidate.action === action);
  return rule ? rule.from.includes(item.status) : false;
}
async function ops(collection, code, name, description, data, steps = []) {
  let item = list(await api(`/operations/${collection}`, { auth: admin })).find(row => row.code === code);
  if (!item) {
    item = await api(`/operations/${collection}`, { method: 'POST', auth: admin, body: { code, name, description, data } });
  }
  for (const [action, evidence, comment] of steps) {
    if (!canAct(collection, item, action)) continue;
    const auth = !adminOnly.has(collection) && reviewActions.has(action) ? reviewer : admin;
    try {
      item = await api(`/operations/${collection}/${item.id}/actions`, {
        method: 'POST', auth,
        body: { action, comment: comment ?? `演示数据：${action}`, evidence, revision: item.revision },
        headers: action === 'dispatch' ? { 'Idempotency-Key': `demo-dispatch-${code}-${Date.now()}` } : {},
      });
    } catch (error) {
      if (String(error.message).includes('409')) { console.log('skip', collection, action, 'business conflict'); break; }
      throw error;
    }
  }
  return item;
}

const template = await ops('business-templates', 'DEMO-BT-001', '零售信贷流程模板', '标准化的个人贷款流程模板',
  { templateType: 'PROCESS', version: 'v1.0', modelRef: 'TPL-LOAN-V1', tags: ['信贷', '零售'] },
  [['submit'], ['approve'], ['publish']]);
const scenario = await ops('business-scenarios', 'DEMO-BS-001', '个人消费贷线上化场景', '手机银行端到端消费贷场景',
  { businessDomain: '零售信贷', objective: '线上化率提升至 85%', templateId: template.id, processAssetId: id('BP-LOAN-APPLY'), participants: ['零售信贷部', '科技部'] },
  [['submit'], ['approve'], ['publish']]);
await ops('business-assessments', 'DEMO-BA-001', '零售信贷成熟度评估', '2026 年度业务架构成熟度评估',
  { targetAssetId: id('BD-RETAIL-LOAN'), assessmentType: 'MATURITY', criteria: ['流程覆盖率', '能力完整性'], periodEnd: '2026-12-31' },
  [['queue'], ['start'], ['complete', 'ASSESS-RESULT-001']]);
await ops('app-migrations', 'DEMO-AM-001', '客户中心上云迁移', '客户中心迁移至信创云平台',
  { applicationId: id('APP-CUSTOMER-CENTER'), targetEnvironment: '信创云生产区', strategy: 'REPLATFORM', plannedDate: '2027-03-31' },
  [['submit'], ['approve'], ['start']]);
await ops('app-assessments', 'DEMO-AA-001', '信贷核心健康度评估', '应用健康度年度评估',
  { applicationId: id('APP-CREDIT-CORE'), assessmentType: 'HEALTH', criteria: ['可用性', '技术债', '变更频率'] },
  [['queue'], ['start'], ['complete', 'APP-HEALTH-2026']]);
await ops('data-standards', 'DEMO-DS-001', '客户统一识别号标准', '客户主数据唯一标识标准',
  { standardVersion: 'v1.0', businessDefinition: '客户唯一识别号', dataType: 'STRING', allowedValues: ['18位证件号', '统一社会信用代码'] },
  [['submit'], ['approve'], ['publish']]);
await ops('data-quality', 'DEMO-DQ-001', '客户信息完整性问题', '客户信息表缺失值专项',
  { dataAssetId: id('DA-T-CUSTOMER'), dimension: 'COMPLETENESS', ruleRef: 'DQ-CUST-001', thresholdPercent: 98 },
  [['queue'], ['start'], ['complete', 'DQ-RESULT-001']]);
await ops('tech-compatibility', 'DEMO-TC-001', 'Kafka 信创兼容性验证', 'Kafka 在麒麟与达梦环境下的兼容验证',
  { componentAssetId: id('TE-MQ-KAFKA'), targetPlatform: '麒麟 V10 + 达梦 8', componentVersion: '3.7.2', testPlanRef: 'TC-2026-01' },
  [['queue'], ['start'], ['complete', 'TC-RESULT-001']]);
await ops('tech-costs', 'DEMO-TCOST-001', 'Kafka 集群年度授权', 'Kafka 商业支持年度费用',
  { componentAssetId: id('TE-MQ-KAFKA'), amount: 120000, currency: 'CNY', costType: 'SUPPORT', periodStart: '2026-01-01', periodEnd: '2026-12-31' },
  [['submit'], ['approve'], ['publish']]);
await ops('tech-roadmaps', 'DEMO-TR-001', '中间件统一升级路线', '2027 年中间件统一升级',
  { componentAssetId: id('TE-MQ-KAFKA'), milestone: '中间件统一升级', targetDate: '2027-06-30', targetVersion: '4.0' },
  [['submit'], ['approve']]);
await ops('interface-incidents', 'DEMO-INC-001', '授信查询接口批量超时', '高峰期接口超时告警',
  { interfaceId: id('IN-CREDIT-QUERY'), severity: 'HIGH', detectedAt: '2026-12-08T10:30:00Z', symptom: '批量超时，成功率降至 92%', incidentRef: 'INC-2026-001' },
  [['investigate'], ['resolve', 'RCA-INC-2026-001']]);
await ops('integration-templates', 'DEMO-IT-001', '授信查询标准报文', '授信查询 HTTP 标准报文',
  { protocol: 'HTTP', schemaRef: 'SCHEMA-CREDIT-REQ', version: 'v1.0', classification: 'CONFIDENTIAL' },
  [['submit'], ['approve'], ['publish']]);
await ops('cross-border', 'DEMO-CB-001', '京港客户信息同步链路', '跨境客户信息同步合规备案',
  { interfaceId: id('IN-CREDIT-QUERY'), sourceRegion: '北京', destinationRegion: '香港', filingRef: 'CB-2026-01', encryptionEvidenceRef: 'ENC-TLS13', expiresAt: '2027-12-31T00:00:00Z' },
  [['submit'], ['approve', 'CB-APPROVAL-2026']]);
await ops('report-schedules', 'DEMO-RS-001', '资产存量日报', '每日 02:00 生成资产存量报表',
  { reportType: 'ASSET_INVENTORY', cron: '0 0 2 * * *', timeZone: 'Asia/Shanghai', format: 'CSV' },
  [['enable'], ['dispatch']]);
await ops('report-dashboards', 'DEMO-RD-001', '架构治理总览看板', '管理层架构治理指标看板',
  { title: '架构治理总览', metricCodes: ['assetCount', 'riskCount', 'baselineCount'], layout: 'SUMMARY', refreshMinutes: 60 },
  [['submit'], ['approve'], ['publish']]);
await ops('admin-config', 'DEMO-AC-001', '评审提醒天数', '评审待办提醒周期',
  { settingKey: 'reviewReminderDays', value: 3, effectiveAt: '2026-12-10T00:00:00Z' },
  [['submit'], ['approve'], ['publish']]);
await ops('admin-notifications', 'DEMO-AN-001', '架构评审周提醒', '每周一推送评审待办提醒',
  { channel: 'IN_APP', audience: 'ALL_ORG', message: '您有架构评审待办，请及时处理。', expiresAt: '2027-06-30T00:00:00Z' },
  [['queue']]);
await ops('metamodels', 'DEMO-MM-001', 'GRAMM 企业元模型 v1.2', '业务与 IT 架构统一元模型',
  { modelVersion: 'GRAMM-v1.2', assetTypes: ['DOMAIN', 'PROCESS', 'CAPABILITY', 'SYSTEM'], relationshipTypes: ['SUPPORTS', 'PART_OF', 'CALLS'], schemaRef: 'META-SCHEMA-1', impactPreviewRef: 'IMPACT-1' },
  [['submit'], ['approve'], ['publish']]);
await ops('compliance-runs', 'DEMO-CR-001', '全域架构合规巡检', '2026 年第四季度合规巡检',
  { baselineIds: [baselineId], ruleSetVersion: 'RULE-2026.4', scope: 'ORGANIZATION' },
  [['queue'], ['start'], ['complete', 'COMPLIANCE-2026Q4']]);
await ops('simulation-cases', 'DEMO-SC-001', '信贷核心升级影响推演', '信贷核心版本升级影响分析案例',
  { baselineIds: [baselineId], scenarioRef: 'SC-2026-01', algorithmVersion: 'v1', assumptions: ['周末窗口', '无停机'] },
  [['queue'], ['start'], ['complete', 'SIM-CASE-001']]);
await ops('retirements', 'DEMO-RT-001', '旧客户中心归档', '客户中心旧版本归档处置（存在依赖，演示拦截）',
  { assetId: id('APP-CUSTOMER-CENTER'), disposition: 'ARCHIVE', reason: '新版本上线后归档旧版本', effectiveDate: '2027-01-31' },
  [['submit', 'DEP-REVIEW-001']]);
await ops('retirements', 'DEMO-RT-002', '手机银行渠道归档', '手机银行旧渠道归档处置',
  { assetId: id('BM-MOBILE-CHANNEL'), disposition: 'ARCHIVE', reason: '渠道整合后归档', effectiveDate: '2027-01-31', replacementAssetId: id('BPR-CONSUMER-LOAN') },
  [['submit', 'DEP-REVIEW-002']]);

const riskHigh = await ops('risks', 'DEMO-RISK-001', 'Kafka 版本停止维护风险', 'Kafka 3.7 将于 2027 年停止社区支持',
  { severity: 'HIGH', riskType: 'OBSOLESCENCE', owner: '中间件团队', assetId: id('TE-MQ-KAFKA'), sourceRef: 'SCAN-2026-12', dueDate: '2027-06-30' },
  [['mitigate']]);
await ops('remediations', 'DEMO-REM-001', 'Kafka 升级整改', '制定并执行 Kafka 4.0 升级方案',
  { riskId: riskHigh.id, owner: '中间件团队', correctiveAction: '完成兼容性验证并灰度升级', dueDate: '2027-05-31' },
  [['start'], ['submit_verification', 'REM-EVIDENCE-001']]);
const riskClosed = await ops('risks', 'DEMO-RISK-002', '客户信息表字段缺失', '客户信息表 3 个字段缺失率超标',
  { severity: 'MEDIUM', riskType: 'COMPLIANCE', owner: '数据管理部', assetId: id('DA-T-CUSTOMER'), dueDate: '2026-11-30' },
  [['mitigate'], ['close', 'VERIFY-2026-11']]);
await ops('risks', 'DEMO-RISK-003', '跨境链路备案到期', '跨境同步备案将于 2027 年到期',
  { severity: 'MEDIUM', riskType: 'COMPLIANCE', owner: '合规部', assetId: id('IN-CREDIT-QUERY'), dueDate: '2027-11-30' });
await ops('risks', 'DEMO-RISK-004', '清算窗口性能瓶颈', '日终清算窗口存在性能瓶颈',
  { severity: 'HIGH', riskType: 'AVAILABILITY', owner: '资金运营部', assetId: id('APP-SETTLEMENT'), dueDate: '2027-03-31' });

const projectTransitions = { submit_pre_review: 'DRAFT', approve_pre_review: 'PRE_REVIEW', start_implementation: 'PRE_REVIEW_APPROVED', submit_go_live: 'IMPLEMENTING', approve_go_live: 'GO_LIVE_REVIEW', go_live: 'GO_LIVE_APPROVED', submit_closeout: 'LIVE', closeout: 'CLOSEOUT_REVIEW' };
const project = async (code, name, description, data, steps) => {
  let item = list(await api('/projects', { auth: admin })).find(row => row.code === code);
  if (!item) item = await api('/projects', { method: 'POST', auth: admin, body: { code, name, description, data } });
  for (const [action, evidence] of steps) {
    if (projectTransitions[action] && item.status !== projectTransitions[action]) continue;
    const auth = ['approve_pre_review', 'approve_go_live', 'go_live', 'closeout'].includes(action) ? reviewer : admin;
    try {
      item = await api(`/projects/${item.id}/actions`, {
        method: 'POST', auth,
        body: { action, comment: `演示数据：${action}`, evidence, revision: item.revision },
      });
    } catch (error) {
      if (String(error.message).includes('409')) { console.log('skip project', action, 'business conflict'); break; }
      throw error;
    }
  }
  return item;
};

const pj1 = await project('DEMO-PJ-001', '新核心信贷系统建设', '信贷核心系统重构项目',
  { department: '科技部', businessDomain: '零售信贷', objective: '重构信贷核心' }, []);
const pj2 = await project('DEMO-PJ-002', '资金清算系统升级', '清算系统性能与信创升级',
  { department: '科技部', businessDomain: '资金与清算', objective: '清算性能提升 3 倍' }, []);
const projectChangeExists = list(await api('/governance/changes', { auth: reviewer }))
  .some(change => sameId(change.projectId, pj1.id) && String(change.reason || '').includes('接口治理'));
if (!projectChangeExists) {
  const core = assetCache.get('APP-CREDIT-CORE');
  const draft = await api('/modeling/drafts', {
    method: 'POST', auth: designer,
    body: { assetId: core.id, name: '信贷核心系统（接口治理调整）', attributes: { ...core.attributes, description: '项目实施变更：接口治理与限流调整' } },
  });
  const change = await api('/governance/changes', {
    method: 'POST', auth: designer,
    body: { draftId: draft.id, draftRevision: draft.revision, reason: '项目实施变更：信贷核心接口治理与限流调整', projectId: pj1.id },
  });
  await reviewChange(change, '项目变更评审通过');
}

const gate1 = await ops('project-gates', 'DEMO-GATE-003', '核心信贷立项预审门禁', '核心信贷项目立项架构预审',
  { projectId: pj1.id, gateType: 'PRE_REVIEW', expiresAt: '2027-06-30T00:00:00Z', planVersionId: 'PLAN-DEMO-001', attachmentVersionIds: ['ATT-DEMO-001'], baselineIds: [baselineId], deploymentScope: '生产' },
  [['submit'], ['approve', 'GATE-APPROVAL-003']]);
const gate2 = await ops('project-gates', 'DEMO-GATE-004', '清算升级立项预审门禁', '清算系统升级立项架构预审',
  { projectId: pj2.id, gateType: 'PRE_REVIEW', expiresAt: '2027-06-30T00:00:00Z', planVersionId: 'PLAN-DEMO-001', attachmentVersionIds: ['ATT-DEMO-001'], baselineIds: [baselineId], deploymentScope: '生产' },
  [['submit'], ['approve', 'GATE-APPROVAL-004']]);
await project('DEMO-PJ-001', '新核心信贷系统建设', '信贷核心系统重构项目',
  { department: '科技部', businessDomain: '零售信贷', objective: '重构信贷核心' },
  [['submit_pre_review'], ['approve_pre_review', gate1.id]]);
await project('DEMO-PJ-002', '资金清算系统升级', '清算系统性能与信创升级',
  { department: '科技部', businessDomain: '资金与清算', objective: '清算性能提升 3 倍' },
  [['submit_pre_review'], ['approve_pre_review', gate2.id], ['start_implementation']]);
await project('DEMO-PJ-003', '数据治理专项', '主数据与数据标准治理',
  { department: '数据管理部', businessDomain: '零售信贷', objective: '主数据统一率 95%' },
  [['submit_pre_review']]);
await ops('project-closeouts', 'DEMO-CL-001', '核心信贷一期竣工归档', '一期交付资产与材料归档',
  { projectId: (list(await api('/projects', { auth: admin })).find(row => row.code === 'DEMO-PJ-001')).id,
    topologyId: 'TOPOLOGY-CORE-1', interfaceDocumentId: 'DOC-IF-1', implementationPlanId: 'PLAN-CORE-1',
    assetVersionIds: [`${id('APP-CREDIT-CORE')}:1`, `${id('IN-CREDIT-QUERY')}:1`], baselineIds: [baselineId] },
  []);

// Leave one pending review and one returned change for the workbench demo.
async function pendingChange(code, name, domain, type, decision) {
  const draft = await api('/modeling/drafts', {
    method: 'POST', auth: designer,
    body: { domain, type, code, name, attributes: { owner: '零售信贷部', demo: true } },
  });
  const change = await api('/governance/changes', {
    method: 'POST', auth: designer,
    body: { draftId: draft.id, draftRevision: draft.revision, reason: `演示待处理：${name}` },
  });
  if (decision === 'RETURN') {
    await api(`/governance/changes/${change.id}/decisions`, {
      method: 'POST', auth: reviewer,
      body: { decision: 'RETURN', comment: '请补充流程边界与承载系统说明后重新提交。', round: change.round },
    });
  }
  return change;
}
const existingCodes = new Set([...assetCache.keys()]);
if (!existingCodes.has('BP-CROSS-BORDER')) await pendingChange('BP-CROSS-BORDER', '跨境汇款流程', 'BUSINESS', 'PROCESS', 'PENDING');
if (!existingCodes.has('BE-GUARANTEE')) await pendingChange('BE-GUARANTEE', '担保物', 'BUSINESS', 'ENTITY', 'RETURN');

await api('/simulation/runs', {
  method: 'POST', auth: designer,
  body: { assetId: id('APP-CREDIT-CORE'), maxDepth: 3, scenario: '信贷核心版本升级影响分析' },
});
await api('/simulation/runs', {
  method: 'POST', auth: designer,
  body: { assetId: id('IN-CREDIT-QUERY'), maxDepth: 2, scenario: '授信接口协议调整影响分析' },
});

const summary = await api('/workbench/overview', { auth: admin });
console.log(JSON.stringify({
  assets: summary.assetCount,
  pending: summary.pendingCount,
  baselines: summary.baselineCount,
  risks: summary.riskCount,
  byDomain: summary.counts?.assetsByDomain,
}, null, 2));
console.log('demo seed completed');
