import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';

const base = process.env.EAM_TEST_URL || `http://127.0.0.1:${process.env.EAM_WEB_PORT || '18080'}`;
const demoPassword = process.env.EAM_DEMO_PASSWORD;
assert.ok(demoPassword, 'Set EAM_DEMO_PASSWORD for a demo-enabled instance');
const marker = randomUUID().slice(0, 8).toUpperCase();

async function request(method, path, { token, body, status, headers } = {}) {
  const form = body instanceof FormData;
  const response = await fetch(`${base}/api/v1${path}`, {
    method,
    headers: {
      ...(body === undefined || form ? {} : { 'Content-Type': 'application/json' }),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...headers,
    },
    body: body === undefined || form ? body : JSON.stringify(body),
    signal: AbortSignal.timeout(12000),
  });
  const raw = await response.text();
  const allowed = status ?? [200, 201, 202, 204];
  assert.ok((Array.isArray(allowed) ? allowed : [allowed]).includes(response.status),
    `${method} ${path}: expected ${allowed}, received ${response.status} ${raw.slice(0, 360)}`);
  return raw && response.headers.get('content-type')?.includes('json') ? JSON.parse(raw) : raw;
}

async function login(username, password = demoPassword) {
  const response = await request('POST', '/session/login', { body: { username, password } });
  assert.ok(response.token && response.user?.id, `Login token and user for ${username}`);
  return response.token;
}

function records(response) {
  const list = Array.isArray(response) ? response : response.items;
  assert.ok(Array.isArray(list), 'Expected list or items response');
  return list;
}

await request('GET', '/modeling/assets', { status: 401 });
const designer = await login('designer');
const reviewer = await login('reviewer');
const admin = await login('admin', process.env.EAM_ADMIN_PASSWORD || demoPassword);
const viewer = await login('viewer');
await request('GET', '/session/me', { token: designer });
await request('GET', '/admin/users', { token: viewer, status: 403 });
await request('POST', '/modeling/drafts', {
  token: viewer,
  body: { domain: 'BUSINESS', type: 'DOMAIN', name: 'Blocked', code: `NO-${marker}` },
  status: 403,
});

const draft = await request('POST', '/modeling/drafts', {
  token: designer,
  body: { domain: 'BUSINESS', type: 'DOMAIN', name: '治理联调域', code: `QA-${marker}`, attributes: {} },
});
assert.ok(draft.id && Number.isInteger(draft.revision), 'Draft saved with revision');
const updated = await request('PATCH', `/modeling/drafts/${draft.id}`, {
  token: designer,
  body: { revision: draft.revision, name: '治理联调域（已保存）', attributes: { description: '测试资产' } },
});
await request('PATCH', `/modeling/drafts/${draft.id}`, {
  token: designer,
  body: { revision: draft.revision, name: '过期修改', attributes: {} },
  status: [409, 412],
});
const change = await request('POST', '/governance/changes', {
  token: designer,
  body: { draftId: draft.id, draftRevision: updated.revision, reason: '自动验收建模、评审与基线发布' },
  headers: { 'Idempotency-Key': `submit-${marker}` },
});
assert.ok(change.id, 'Change exists');
await request('POST', `/governance/changes/${change.id}/decisions`, {
  token: designer,
  body: { decision: 'APPROVE', comment: '申请人审批应被阻止' },
  status: 403,
});
await request('POST', `/governance/changes/${change.id}/decisions`, {
  token: reviewer,
  body: { decision: 'APPROVE', comment: '样例审批完成' },
});
let released;
for (let attempt = 0; attempt < 30; attempt++) {
  released = await request('GET', `/governance/changes/${change.id}`, { token: reviewer });
  if (released.baselineId) break;
  assert.ok(!['RELEASE_FAILED', 'RESUBMISSION_REQUIRED'].includes(released.status),
    `Unexpected release state ${released.status}`);
  await new Promise(resolve => setTimeout(resolve, 250));
}
assert.ok(released?.baselineId, 'Approved change published a baseline');
await request('GET', `/governance/baselines/${released.baselineId}`, { token: viewer });
const assets = records(await request('GET', '/modeling/assets?domain=BUSINESS', { token: viewer }));
const published = assets.find(asset => asset.code === `QA-${marker}`);
assert.ok(published?.id, 'Authorized user can view the published asset');
assert.ok(published.name.includes('已保存'), 'Published version is the reviewed snapshot');

const graph = await request('GET', '/modeling/graph', { token: viewer });
assert.ok(Array.isArray(graph.nodes) && Array.isArray(graph.edges), 'Graph shape');
for (const domain of ['APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION']) {
  records(await request('GET', `/modeling/assets?domain=${domain}`, { token: viewer }));
}
const run = await request('POST', '/simulation/runs', {
  token: designer,
  body: { assetId: published.id, maxDepth: 3, scenario: '验收影响分析' },
});
assert.ok(run.id || run.runId, 'Simulation run created');
await request('GET', `/simulation/runs/${run.id || run.runId}`, { token: designer });

const dashboard = await request('GET', '/workbench/overview', { token: viewer });
assert.ok(dashboard.assetCount >= 1, 'Dashboard includes active assets');
await request('GET', '/reporting/summary', { token: admin });
await request('GET', '/reporting/exports?kind=assets', { token: admin });
await request('GET', '/operations/catalog', { token: admin });
records(await request('GET', '/operations/risks', { token: admin }));
const project = await request('POST', '/projects', {
  token: admin,
  body: { code: `PJ-${marker}`, name: '架构验收项目', description: '本地联调' },
});
assert.ok(project.id, 'Project is persisted');
await request('GET', `/projects/${project.id}`, { token: admin });
await request('GET', '/admin/audit', { token: admin });

const attachment = new FormData();
attachment.append('file', new Blob(['EAM smoke approval evidence'], { type: 'text/plain' }), 'evidence.txt');
const uploaded = await request('POST', '/attachments', { token: designer, body: attachment });
assert.equal(uploaded.fileName, 'evidence.txt');
await request('GET', `/attachments/${uploaded.id}/download`, { token: viewer, status: 404 });
assert.equal(await request('GET', `/attachments/${uploaded.id}/download`, { token: designer }), 'EAM smoke approval evidence');
await request('POST', '/session/logout', { token: viewer });
await request('GET', '/session/me', { token: viewer, status: 401 });

console.log('EAM smoke passed: authentication, access control, revision conflicts, review, baseline release, all architecture domains, simulation, reporting, projects, audit and attachments.');
