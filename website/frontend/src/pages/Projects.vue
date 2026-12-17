<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { RefreshCw, X } from 'lucide-vue-next'
import { api, errorText, getList, sameId, segment, user, type RecordRow } from '../api'
import { label, matches, time, useResource } from '../ui'
import { needsComment } from '../fields'
import { titles } from '../navigation'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'
import ProjectEditor from './ProjectEditor.vue'
import ProjectReview, { type Ledger } from './ProjectReview.vue'
import ProjectIndicators from './ProjectIndicators.vue'

const route = useRoute(),
  router = useRouter()
const tabs = [705, 710, 715, 720, 725, 730] as const
const active = computed(() =>
  route.query.tab === 'project-gates'
    ? 710
    : route.query.tab === 'project-closeouts'
      ? 725
      : (tabs.find((t) => String(t) === route.query.tab) ?? 705),
)
const gateType = computed(() => (active.value === 710 ? 'PRE_REVIEW' : active.value === 720 ? 'GO_LIVE' : undefined))
const selected = computed(() => (typeof route.query.project === 'string' ? route.query.project : ''))
const context = computed(() => ({
  ...(selected.value && { projectId: selected.value }),
  ...(gateType.value && { gateType: gateType.value }),
}))
const editor = ref<InstanceType<typeof ProjectEditor>>()
const types = ['新建', '升级改造', '系统迁移', '信创适配', '接口建设', '老旧系统下线']
const stages = [
  'DRAFT',
  'PRE_REVIEW',
  'PRE_REVIEW_APPROVED',
  'IMPLEMENTING',
  'GO_LIVE_REVIEW',
  'GO_LIVE_APPROVED',
  'LIVE',
  'CLOSEOUT_REVIEW',
  'CLOSED',
]
const search = ref(''),
  stage = ref(''),
  department = ref(''),
  domain = ref(''),
  sector = ref(''),
  type = ref('')
const projects = useResource<RecordRow[]>([]),
  gates = useResource<RecordRow[]>([]),
  changes = useResource<RecordRow[]>([])
const archives = useResource<RecordRow[]>([]),
  assets = useResource<RecordRow[]>([])
const ledger = useResource<Ledger>({ entries: [], decisions: [], events: [] })
const resources = [projects, gates, changes, archives, assets, ledger]
const loading = computed(() => resources.some((r) => r.busy.value))
const loadError = computed(() => resources.find((r) => r.error.value)?.error.value || '')
async function all(path: string) {
  const rows: RecordRow[] = []
  for (;;) {
    const page = await getList<RecordRow>(`${path}?limit=100&offset=${rows.length}`)
    rows.push(...page)
    if (page.length < 100) return rows
  }
}
async function reload() {
  await Promise.all([
    projects.load(() => all('/projects')),
    gates.load(() => all('/operations/project-gates')),
    archives.load(() => all('/operations/project-closeouts')),
    changes.load(() => getList('/governance/changes')),
    assets.load(() => getList('/modeling/assets')),
    ledger.load(() => api('/project-details')),
  ])
}
watch(active, reload, { immediate: true })
const current = computed(() => projects.data.value.find((p) => sameId(p.id, selected.value)))
const profiles = computed(
  () =>
    new Map(
      ledger.data.value.entries
        .filter((e) => e.kind === 'PROFILE')
        .reverse()
        .map((e) => [e.projectId, e.data]),
    ),
)
function profile(row: RecordRow) {
  return profiles.value.get(String(row.id))
}
function kind(row: RecordRow) {
  return String(profile(row)?.type || '未分类')
}
function options(field: string) {
  return [
    ...new Set(projects.data.value.map((p) => String((field === 'sector' ? profile(p) : p.data)?.[field] || '')).filter(Boolean)),
  ]
}
const filtered = computed(() =>
  projects.data.value.filter(
    (p) =>
      (!stage.value || p.status === stage.value) &&
      (!domain.value || p.data?.businessDomain === domain.value) &&
      (!department.value || p.data?.department === department.value) &&
      (!sector.value || profile(p)?.sector === sector.value) &&
      (!type.value || kind(p) === type.value) &&
      matches(
        [
          p.code,
          p.name,
          p.description,
          p.data,
          profile(p),
          ...ledger.data.value.entries.filter((e) => sameId(e.projectId, p.id) && e.kind === 'FILE').map((e) => e.data),
        ],
        search.value,
      ),
  ),
)
const linked = computed(() => ({
  entries: ledger.data.value.entries.filter((e) => sameId(e.projectId, selected.value)),
  decisions: ledger.data.value.decisions.filter((d) => sameId(d.projectId, selected.value)),
  gates: gates.data.value.filter((g) => sameId(g.data?.projectId, selected.value)),
  archives: archives.data.value.filter((a) => sameId(a.data?.projectId, selected.value)),
  changes: changes.data.value.filter((c) => sameId(c.projectId, selected.value)),
  assets: assets.data.value,
}))
const pending = computed(() =>
  projects.data.value.filter(
    (p) => p.status === (active.value === 710 ? 'PRE_REVIEW' : active.value === 720 ? 'GO_LIVE_REVIEW' : 'CLOSEOUT_REVIEW'),
  ),
)
const visibleChanges = computed(() => (selected.value ? linked.value.changes : changes.data.value.filter((c) => c.projectId)))
function open(id: unknown, tab: number = 705) {
  void router.replace({ query: { tab, project: id ? String(id) : undefined } })
}
const canWrite = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const canReview = computed(() => ['ADMIN', 'REVIEWER'].includes(user.value?.role || ''))
const busy = ref(false),
  failure = ref(''),
  message = ref(''),
  comment = ref(''),
  evidenceId = ref('')
const duplicate = ref('待核验'),
  roadmap = ref('待核验'),
  basis = ref('')
const candidates = computed(() => {
  const p = current.value,
    kind = p?.status === 'PRE_REVIEW' ? 'PRE_REVIEW' : 'GO_LIVE'
  const rows =
    p?.status === 'CLOSEOUT_REVIEW'
      ? linked.value.archives
      : linked.value.gates.filter((g) => g.data?.gateType === kind && Date.parse(String(g.data?.expiresAt)) > Date.now())
  return rows.filter((r) => r.status === 'APPROVED' && (!p?.data?.pendingEvidenceId || sameId(p.data.pendingEvidenceId, r.id)))
})
watch(candidates, (rows) => {
  if (!rows.some((r) => sameId(r.id, evidenceId.value))) evidenceId.value = rows.length === 1 ? String(rows[0].id) : ''
})
function clearForm() {
  comment.value = ''
  duplicate.value = '待核验'
  roadmap.value = '待核验'
  basis.value = ''
}
watch([selected, active], () => {
  clearForm()
  failure.value = ''
  message.value = ''
})
const actions = computed(() => {
  const s = String(current.value?.status || '')
  const rows: { key: string; title: string; needs?: string }[] = []
  function add(key: string, title: string, needs?: string) {
    rows.push({ key, title, needs })
  }
  if (canWrite.value) {
    if (s === 'DRAFT') add('submit_pre_review', '提交立项预审')
    if (s === 'PRE_REVIEW_APPROVED') {
      add('start_implementation', '开始实施')
      add('reopen_pre_review', '重开立项预审')
    }
    if (s === 'IMPLEMENTING') add('submit_go_live', '提交上线预检')
    if (s === 'GO_LIVE_APPROVED') add('reopen_go_live', '重开上线预检')
    if (s === 'LIVE') add('submit_closeout', '提交竣工归档')
    if (stages.includes(s) && s !== 'CLOSED') add('pause', '暂停项目')
    if (s === 'PAUSED') add('resume', '恢复项目')
  }
  if (canReview.value) {
    if (s === 'PRE_REVIEW') {
      add('approve_pre_review', '通过预审', 'gateId')
      add('return_pre_review', '退回预审')
    }
    if (s === 'GO_LIVE_REVIEW') {
      add('approve_go_live', '通过上线预检', 'gateId')
      add('return_go_live', '退回上线预检')
    }
    if (s === 'GO_LIVE_APPROVED') add('go_live', '确认上线')
    if (s === 'CLOSEOUT_REVIEW') {
      add('closeout', '确认竣工', 'closeoutId')
      add('return_closeout', '退回竣工归档')
    }
    if (s && !['CLOSED', 'TERMINATED'].includes(s)) add('terminate', '终止项目')
  }
  return rows
})
async function run(action: string, needs?: string) {
  const project = current.value
  if (!project || busy.value) return
  busy.value = true
  failure.value = ''
  message.value = ''
  try {
    if (needsComment(action) && !comment.value.trim()) throw new Error('请填写操作意见。')
    if (action === 'terminate' && !window.confirm('终止后项目无法恢复，确认终止？')) return
    if (needs && !candidates.value.some((r) => sameId(r.id, evidenceId.value))) throw new Error('请先选择本项目已审批的有效依据。')
    const evidence = needs ? { [needs]: evidenceId.value } : {}
    const assessment =
      action === 'approve_pre_review' && (basis.value || duplicate.value !== '待核验' || roadmap.value !== '待核验')
        ? { duplicate: duplicate.value, roadmap: roadmap.value, basis: basis.value }
        : undefined
    if (assessment && !basis.value) throw new Error('请补充重复建设及路线图判定依据。')
    await api(`/project-details/${segment(project.id)}/actions`, {
      method: 'POST',
      body: { action, comment: comment.value.trim(), revision: project.revision, evidence, assessment },
    })
    if (sameId(selected.value, project.id)) {
      clearForm()
      message.value = '项目阶段已更新。'
    }
    await reload()
  } catch (e) {
    failure.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <header class="page-heading">
    <h1>{{ titles[active] }}</h1>
    <button class="button" :disabled="loading" @click="reload"><RefreshCw :size="16" />刷新</button>
  </header>
  <div v-if="active === 705 || active === 730" class="controls">
    <input v-model="search" type="search" aria-label="检索项目" placeholder="名称、编码、负责人或资料" />
    <select v-model="stage" aria-label="建设阶段">
      <option value="">全部阶段</option>
      <option v-for="s in [...stages, 'PAUSED', 'TERMINATED']" :key="s" :value="s">{{ label(s) }}</option>
    </select>
    <select v-model="sector" aria-label="业务板块">
      <option value="">全部业务板块</option>
      <option v-for="v in options('sector')" :key="v">{{ v }}</option>
    </select>
    <select v-model="domain" aria-label="业务域">
      <option value="">全部业务域</option>
      <option v-for="v in options('businessDomain')" :key="v">{{ v }}</option>
    </select>
    <select v-model="department" aria-label="责任部门">
      <option value="">全部部门</option>
      <option v-for="v in options('department')" :key="v">{{ v }}</option>
    </select>
    <select v-if="active === 730" v-model="type" aria-label="项目类型">
      <option value="">全部类型</option>
      <option v-for="t in [...types, '未分类']" :key="t">{{ t }}</option>
    </select>
  </div>
  <div v-else class="controls">
    <select aria-label="筛选项目" :value="selected" @change="open(($event.target as HTMLSelectElement).value, active)">
      <option value="">全部项目</option>
      <option v-for="p in projects.data.value" :key="p.id" :value="p.id">{{ p.code }} · {{ p.name }}</option>
    </select>
    <button v-if="current" class="link" @click="open(selected)">返回项目台账</button>
  </div>
  <p v-if="loadError" class="inline-error" role="alert">关联资料可能不完整。{{ loadError }}</p>
  <ProjectIndicators
    v-if="active === 730 && !loadError"
    :projects="filtered"
    :changes="changes.data.value"
    :ledger="ledger.data.value"
    :loading="loading"
    @open="open"
  />
  <template v-else-if="active !== 730">
    <ProjectEditor
      v-if="canWrite"
      ref="editor"
      :types="types"
      @saved="
        (row) => {
          open(row.id)
          reload()
        }
      "
    />
    <section v-if="active === 705" class="ledger">
      <nav class="panel types" aria-label="项目类型">
        <h2>项目类型</h2>
        <button v-for="t in ['', ...types, '未分类']" :key="t" :aria-pressed="type === t" @click="type = t">
          {{ t || '全部项目' }} <span>{{ projects.data.value.filter((p) => !t || kind(p) === t).length }}</span>
        </button>
      </nav>
      <div class="panel ledger-body">
        <div class="panel-heading">
          <h2>信息化项目台账 · {{ filtered.length }}</h2>
          <button v-if="canWrite" class="button primary" @click="editor?.open()">新增项目</button>
        </div>
        <ResourceState
          :busy="projects.busy.value"
          :error="projects.error.value"
          :empty="!filtered.length"
          message="暂无符合条件的项目"
          @retry="reload"
        >
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>项目名称 / 编码</th>
                  <th>项目类型</th>
                  <th>阶段进度</th>
                  <th>业务域</th>
                  <th>责任部门</th>
                  <th>负责人</th>
                  <th>计划完成</th>
                  <th>更新时间</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="p in filtered"
                  :key="p.id"
                  class="clickable-row"
                  :class="{ selected: sameId(p.id, selected) }"
                  @click="open(p.id)"
                >
                  <td>
                    <button class="link" @click.stop="open(p.id)">{{ p.name }}</button><small>{{ p.code }}</small>
                  </td>
                  <td>{{ kind(p) }}</td>
                  <td>
                    <Status :value="p.status" /><progress
                      v-if="stages.includes(String(p.status))"
                      :value="stages.indexOf(String(p.status)) + 1"
                      :max="stages.length"
                      aria-label="当前阶段序号"
                    />
                  </td>
                  <td>{{ p.data?.businessDomain || '—' }}</td>
                  <td>{{ p.data?.department || '—' }}</td>
                  <td>{{ profile(p)?.manager || '—' }}</td>
                  <td>{{ p.data?.plannedEnd || '—' }}</td>
                  <td>{{ time(p.updatedAt) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </ResourceState>
      </div>
    </section>
    <section v-else-if="active !== 715" class="panel padded">
      <h2>{{ active === 710 ? '待立项预审' : active === 720 ? '待上线预检' : '待竣工归档' }} · {{ pending.length }}</h2>
      <div class="button-row">
        <button v-for="p in pending" :key="p.id" class="link" @click="open(p.id, active)">{{ p.code }} · {{ p.name }}</button>
        <p v-if="!pending.length && !loading && !loadError">暂无待审项目</p>
      </div>
    </section>
    <section v-if="current" class="panel padded detail">
      <div class="panel-heading">
        <h2>{{ current.code }} · {{ current.name }} <Status :value="current.status" /></h2>
        <button
          v-if="canWrite && current.status === 'DRAFT' && !ledger.error.value && !loading"
          class="button"
          @click="editor?.open(current, profile(current))"
        >
          编辑项目</button
        ><button class="icon-button" aria-label="关闭项目详情" @click="open('', active)"><X :size="18" /></button>
      </div>
      <div class="button-row">
        <button
          v-for="id in [705, 710, 715, 720, 725] as const"
          :key="id"
          class="button"
          :class="{ primary: active === id }"
          @click="open(selected, id)"
        >
          {{ titles[id] }}
        </button>
      </div>
      <p>
        {{ current.data?.department || '未指定部门' }} · {{ current.data?.businessDomain || '未指定业务域' }} · 计划工期
        {{ current.data?.plannedStart || '—' }} 至 {{ current.data?.plannedEnd || '—' }}
      </p>
      <p v-if="active === 705">建设目标　{{ current.data?.objective || '—' }}<br />建设方案　{{ current.description || '—' }}</p>
      <ProjectReview :key="`${selected}-${active}`" :project="current" :tab="active" v-bind="linked" @changed="reload" />
      <div v-if="actions.length && active !== 715" class="actions">
        <h3>阶段审批</h3>
        <label v-if="actions.some((a) => a.needs)" class="field"
          >审批依据<select v-model="evidenceId">
            <option value="">请选择已审批的有效记录</option>
            <option v-for="row in candidates" :key="row.id" :value="row.id">{{ row.code }} · {{ row.name }}</option>
          </select></label
        >
        <div v-if="canReview && current.status === 'PRE_REVIEW'" class="controls">
          <label
            >重复建设
            <select v-model="duplicate">
              <option>待核验</option>
              <option>是</option>
              <option>否</option>
            </select></label
          ><label
            >遵从路线图
            <select v-model="roadmap">
              <option>待核验</option>
              <option>是</option>
              <option>否</option>
            </select></label
          ><input v-model.trim="basis" maxlength="2000" placeholder="判定依据" aria-label="判定依据" />
        </div>
        <label class="field"
          >操作意见<textarea v-model="comment" rows="2" maxlength="2000" placeholder="退回、重开或终止时必填" />
        </label>
        <div class="button-row">
          <button
            v-for="a in actions"
            :key="a.key"
            class="button"
            :class="{ primary: !!a.needs || a.key.startsWith('submit') || a.key === 'go_live' }"
            :disabled="busy || loading"
            @click="run(a.key, a.needs)"
          >
            {{ a.title }}
          </button>
        </div>
      </div>
      <p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
      <p v-if="message" class="feedback success" role="status">{{ message }}</p>
    </section>
    <section v-if="active === 715 || (active === 705 && current)" class="panel">
      <div class="panel-heading">
        <h2>关联架构变更工单 · {{ visibleChanges.length }}</h2>
        <p>打开工单查看历次审批、风险分析、版本对比和整改意见。</p>
      </div>
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th>工单 / 资产</th>
              <th>项目</th>
              <th>审批进度</th>
              <th>轮次</th>
              <th>变更原因</th>
              <th>发起人</th>
              <th>创建时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in visibleChanges" :key="row.id">
              <td>
                <RouterLink class="link" :to="{ path: '/governance', query: { change: row.id } }">{{ row.name || row.id }}</RouterLink>
              </td>
              <td>
                <button class="link" @click="open(row.projectId, 715)">
                  {{ projects.data.value.find((p) => sameId(p.id, row.projectId))?.name || row.projectId }}
                </button>
              </td>
              <td><Status :value="row.status" /></td>
              <td>{{ row.round }}</td>
              <td>{{ row.reason }}</td>
              <td>{{ row.author }}</td>
              <td>{{ time(row.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
    <Operations
      v-if="active !== 705 && active !== 715"
      :key="`${active}-${selected}`"
      :collection="gateType ? 'project-gates' : 'project-closeouts'"
      :context="context"
      @changed="reload"
    />
  </template>
</template>
<style scoped>
.ledger {
  display: grid;
  grid-template-columns: 165px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}
.types {
  display: grid;
  padding: 12px;
  gap: 4px;
}
.types h2 {
  font-size: 15px;
  margin: 6px 10px 10px;
}
.types button {
  display: flex;
  justify-content: space-between;
  gap: 14px;
  border: 0;
  background: transparent;
  border-radius: 6px;
  padding: 10px;
  color: inherit;
  cursor: pointer;
}
.types button:hover,
.types button[aria-pressed='true'] {
  background: #fff2f2;
  color: var(--action);
  font-weight: 600;
}
.ledger-body {
  min-width: 0;
  overflow: hidden;
}
.ledger-body .table-scroll {
  max-height: 430px;
}
progress {
  display: block;
  width: 76px;
  height: 5px;
  margin-top: 6px;
  accent-color: var(--action);
}
.detail,
.actions {
  display: grid;
  gap: 14px;
  grid-template-columns: minmax(0, 1fr);
  overflow-wrap: anywhere;
}
.detail p,
.actions h3 {
  margin: 0;
}
.actions {
  padding-top: 16px;
  border-top: 1px solid #eee;
}
.detail .button-row {
  flex-wrap: wrap;
}
small {
  display: block;
  color: var(--muted);
}
@media (max-width: 800px) {
  .ledger {
    grid-template-columns: minmax(0, 1fr);
  }
  .types {
    display: flex;
    overflow: auto;
    white-space: nowrap;
  }
  .types h2 {
    display: none;
  }
}
</style>
