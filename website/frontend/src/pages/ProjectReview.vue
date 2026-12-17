<script lang="ts">
import type { Data, RecordRow } from '../api'
export interface Entry {
  id: number
  projectId: string
  revision: number
  kind: string
  data: Data
  actor: string
  at: string
}
export interface Decision {
  projectId: string
  action: string
  comment: string
  actor: string
  at: string
}
export interface Ledger {
  entries: Entry[]
  decisions: Decision[]
  events: { projectId: string; collection: string; recordId: string; action: string; at: string; snapshot: RecordRow }[]
}
interface Results {
  warnings: string[]
  extra: Record<string, string>
  major?: boolean
  allowance?: number
  blocked: boolean
  outcomes: Data[]
  risks: RecordRow[]
}
</script>
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText, sameId, segment, user } from '../api'
import { label, time, useResource } from '../ui'
import ProjectFile from './ProjectFile.vue'
import Operations from '../Operations.vue'
import Status from '../Status.vue'
const props = defineProps<{
  project: RecordRow
  tab: number
  entries: Entry[]
  decisions: Decision[]
  gates: RecordRow[]
  archives: RecordRow[]
  changes: RecordRow[]
  assets: RecordRow[]
}>()
const emit = defineEmits<{ changed: [] }>()
const editor = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const editable = computed(() => editor.value && !['PAUSED', 'TERMINATED', 'CLOSED'].includes(String(props.project.status)))
const profile = computed(() => props.entries.find((e) => e.kind === 'PROFILE')?.data)
const plan = computed(() => (profile.value?.plan || []) as Data[])
const reports = computed(() =>
  props.entries.filter(
    (e) =>
      e.kind === 'REPORT' && (props.tab === 705 || String(e.data.decision).includes(props.tab === 710 ? 'pre_review' : 'go_live')),
  ),
)
const archived = computed(() => props.entries.find((e) => e.kind === 'ARCHIVE')?.data as RecordRow | undefined)
const deliveries = computed(() => (archived.value ? [archived.value] : props.archives))
const checks = useResource<Results | null>(null)
const result = checks.data
const path = computed(() => `/project-details/${segment(props.project.id)}`)
watch(
  () => [props.project, props.entries],
  () => checks.load(() => api(`${path.value}/checks`)),
  { immediate: true },
)
const reason = ref(''),
  fileId = ref(''),
  title = ref(''),
  busy = ref(false),
  error = ref(''),
  assetId = ref('')
const riskId = ref('')
const resources = {
  planVersionId: '方案版本',
  attachmentVersionIds: '附件版本',
  architectureDiagramId: '架构图纸',
  designDocumentId: '设计文档',
  operationsManualId: '运维手册',
  topologyId: '最终拓扑图',
  interfaceDocumentId: '接口文档',
  implementationPlanId: '实施方案',
  baselineIds: '发布基线',
  deploymentScope: '部署范围',
}
function refs(v: unknown) {
  return Array.isArray(v) ? v.map(String) : v ? [String(v)] : []
}
function assetName(id: unknown) {
  return props.assets.find((a) => sameId(a.id, id))?.name || id || '—'
}
async function submit(kind: string) {
  busy.value = true
  error.value = ''
  try {
    await api(`${path.value}/${kind}`, {
      method: 'POST',
      body: kind === 'files' ? { fileId: fileId.value, title: title.value } : { reason: reason.value },
    })
    fileId.value = ''
    title.value = ''
    reason.value = ''
    emit('changed')
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
const version = ref<Data>(),
  versionError = ref('')
async function view(refId: string) {
  const [id, v] = refId.split(':')
  versionError.value = ''
  version.value = undefined
  try {
    version.value = await api(`/modeling/assets/${segment(id)}/versions/${segment(v)}`)
  } catch (e) {
    versionError.value = errorText(e)
  }
}
const historyLabels: Record<string, string> = {
  create: '新增',
  patch: '修改',
  submit_pre_review: '提交立项预审',
  approve_pre_review: '通过立项预审',
  return_pre_review: '退回立项预审',
  start_implementation: '开始实施',
  submit_go_live: '提交预检',
  approve_go_live: '预检通过',
  return_go_live: '退回预检',
  go_live: '确认上线',
  submit_closeout: '提交归档',
  closeout: '竣工归档',
  return_closeout: '退回归档',
  reopen_go_live: '重开预检',
  reopen_pre_review: '重开预审',
  pause: '暂停',
  terminate: '终止',
  resume: '恢复',
}
</script>
<template>
  <section class="project-review">
    <p class="inline-error" role="alert" v-if="error || checks.error.value || versionError">
      {{ error || checks.error.value || versionError }}
    </p>
    <template v-if="tab === 705 || tab === 710">
      <h3>立项档案</h3>
      <p>{{ profile?.type || '未分类' }} · {{ profile?.sector || '未指定板块' }} · 负责人 {{ profile?.manager || '—' }}</p>
      <p>立项时间 {{ profile?.approvalDate || '—' }}　预算（元） {{ profile?.budget || '—' }}</p>
      <p>风险说明　{{ profile?.risk || '—' }}</p>
      <p>立项批复 <ProjectFile :model-value="String(profile?.approvalFile || '')" /></p>
      <p v-if="tab === 710">建设方案　{{ project.description || '—' }}<br />建设目标　{{ project.data?.objective || '—' }}</p>
    </template>
    <template v-if="tab !== 725">
      <h3>立项建设范围 · {{ plan.length }}</h3>
      <div v-for="(p, i) in plan" :key="i">
        {{ p.kind }} · {{ p.name }} · {{ p.domain || '未指定业务域' }}
        <button v-if="p.assetId" class="link" @click="view(`${p.assetId}:${p.version}`)">立项版本 v{{ p.version }}</button>
      </div>
    </template>
    <template v-if="tab === 715 && result">
      <h3>变更范围比对</h3>
      <p v-if="result.major === undefined">未配置计划清单或允许偏差，无法判断是否属于重大变更。</p>
      <p v-else :class="{ 'inline-error': result.major }">
        计划外 {{ Object.keys(result.extra).length }} 项，允许 {{ result.allowance }} 项 ·
        {{ result.major ? '重大变更，须专项备案' : '未超出允许范围' }}
      </p>
      <p>{{ Object.values(result.extra).join('、') }}</p>
      <div v-if="result.major && editable && project.status === 'IMPLEMENTING'" class="controls">
        <input v-model.trim="reason" maxlength="2000" aria-label="备案说明" placeholder="偏差原因、影响与处置方案" /><button
          class="button"
          :disabled="!reason || busy"
          @click="submit('filings')"
        >
          提交专项备案
        </button>
      </div>
      <p v-for="e in entries.filter((e) => e.kind === 'FILING')" :key="e.id">
        {{ time(e.at) }} · {{ e.actor }} · {{ e.data.reason }} · {{ Object.values(e.data.extra as Data).join('、') }}
      </p>
    </template>
    <template v-if="tab === 715 || tab === 725">
      <div v-if="editable" class="controls">
        <RouterLink class="button primary" :to="{ path: '/modeling', query: { new: '1', project: project.id } }"
          >新增资产并发起变更</RouterLink
        >
        <select v-model="assetId" aria-label="选择修改资产">
          <option value="">选择修改资产</option>
          <option v-for="a in assets" :key="a.id" :value="a.id">{{ a.code }} · {{ a.name }}</option>
        </select>
        <RouterLink v-if="assetId" class="button" :to="{ path: '/modeling', query: { new: '1', asset: assetId, project: project.id } }"
          >编辑资产</RouterLink
        >
      </div>
      <p class="muted">资产变更经专家评审及发布后生效。归档时选择已发布的基线和资产版本。</p>
      <details v-if="tab === 725">
        <summary>资产停用与归档申请</summary>
        <Operations collection="retirements" :context="{ projectId: project.id }" @changed="emit('changed')" />
      </details>
    </template>
    <template v-if="tab === 710 || tab === 720">
      <h3>{{ tab === 710 ? '建设方案风险检测' : '上线预检报告' }}</h3>
      <template v-if="result">
        <p v-for="warning in result.warnings" :key="warning" class="inline-error">{{ warning }}</p>
        <p v-if="result.blocked" class="inline-error">高风险未关闭或高风险规则未通过，请整改并复核。</p>
        <p v-if="!result.outcomes.length" class="muted">尚未配置项目属性规则，未作合规判定。</p>
        <div class="table-scroll" v-else>
          <table>
            <thead>
              <tr>
                <th>建设对象</th>
                <th>检查项 / 标准依据</th>
                <th>属性</th>
                <th>要求 / 实际值</th>
                <th>风险</th>
                <th>结果</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(o, i) in result.outcomes" :key="i">
                <td>{{ o.name }} {{ o.version ? `v${o.version}` : '' }}</td>
                <td>{{ o.category }} · {{ o.basis }}</td>
                <td>{{ o.attribute }}</td>
                <td>{{ o.expected }} / {{ o.actual ?? '—' }}</td>
                <td>{{ label(String(o.severity)) }}</td>
                <td>{{ o.status }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <h4>违规资产与整改复核</h4>
        <p v-if="!result.risks.length">暂无登记风险</p>
        <p v-for="r in result.risks" :key="r.id">
          <button class="link" @click="riskId = String(r.id)">{{ r.name }}</button> · {{ assetName(r.data?.assetId) }} ·
          {{ label(String(r.data?.severity)) }} · <Status :value="r.status" />
        </p>
        <details>
          <summary>风险登记与复核</summary>
          <Operations collection="risks" :context="{ projectId: project.id }" @changed="emit('changed')" />
        </details>
        <Operations v-if="riskId" :key="riskId" collection="remediations" :context="{ riskId }" @changed="emit('changed')" />
      </template>
    </template>
    <template v-if="tab !== 715">
      <h3>阶段资料与关联版本</h3>
      <p v-if="tab === 720" class="muted">
        提交预检会将未通过和待核验的规则登记为项目风险，默认由提交人跟进。上线审批需复核架构图纸、设计文档、运维手册、部署范围和现行基线。
      </p>
      <p v-if="tab === 725 && archived" class="muted">已按项目竣工时的交付版本归集资料。点击资产版本查看交付快照。</p>
      <div v-if="tab === 720" v-for="gate in gates.filter((g) => g.data?.gateType === 'GO_LIVE')" :key="gate.id">
        {{ gate.code }} ·
        {{
          ['architectureDiagramId', 'designDocumentId', 'operationsManualId', 'deploymentScope', 'baselineIds']
            .filter((k) => !refs(gate.data?.[k]).length)
            .map((k) => resources[k as keyof typeof resources])
            .join('、') || '资料引用齐备'
        }}
        <span
          v-if="
            ['architectureDiagramId', 'designDocumentId', 'operationsManualId', 'deploymentScope', 'baselineIds'].some(
              (k) => !refs(gate.data?.[k]).length,
            )
          "
        >
          待补齐</span
        >
      </div>
      <template
        v-for="row in [
          ...(tab === 725 ? [] : gates.filter((g) => tab === 705 || g.data?.gateType === (tab === 710 ? 'PRE_REVIEW' : 'GO_LIVE'))),
          ...([705, 725].includes(tab) ? deliveries : []),
        ]"
        :key="row.id"
      >
        <details :open="tab !== 705">
          <summary>{{ row.code }} · {{ row.name }} · {{ label(String(row.status)) }}</summary>
          <template v-for="(title, key) in resources" :key="key"
            ><div v-for="v in refs(row.data?.[key])" :key="v">
              {{ title }} ·
              <RouterLink v-if="key === 'baselineIds'" class="link" :to="{ path: '/governance', query: { baseline: v } }">{{
                v
              }}</RouterLink
              ><span v-else-if="key === 'deploymentScope'">{{ v }}</span
              ><ProjectFile v-else :model-value="v" /></div
          ></template>
          <p v-for="v in refs(row.data?.assetVersionIds)" :key="v">
            <button class="link" @click="view(v)">{{ assetName(v.split(':')[0]) }} · v{{ v.split(':')[1] }}</button>
            <RouterLink class="link" :to="{ path: '/modeling', query: { asset: v.split(':')[0] } }">资产详情</RouterLink>
          </p>
        </details>
      </template>
      <p v-for="e in entries.filter((e) => e.kind === 'FILE')" :key="e.id">
        {{ label(String(e.data.stage)) }} · {{ e.data.title }} · {{ time(e.at)
        }}<ProjectFile :model-value="String(e.data.fileId)" /><code>{{ e.data.fileId }}</code>
      </p>
      <details v-if="editable">
        <summary>上传阶段资料</summary>
        <label class="field">资料名称及版本<input v-model.trim="title" maxlength="2000" /></label
        ><ProjectFile v-model="fileId" editable @uploading="busy = $event" /><button
          class="button"
          :disabled="!fileId || !title || busy"
          @click="submit('files')"
        >
          绑定当前阶段资料
        </button>
      </details>
    </template>
    <details v-if="version" open>
      <summary>资产版本详情</summary>
      <pre>{{ JSON.stringify(version, null, 2) }}</pre>
    </details>
    <template v-if="[705, 710, 720].includes(tab)">
      <h3>评审及报告留档</h3>
      <details v-for="e in reports" :key="e.id">
        <summary>{{ historyLabels[String(e.data.decision)] }} · {{ e.actor }} · {{ time(e.at) }}</summary>
        <p v-if="e.data.decision === 'approve_go_live'">
          上线预检凭证 · {{ project.code }} / {{ e.id }} · 门禁 {{ (e.data.gate as RecordRow)?.code }} · 有效期至
          {{ time((e.data.gate as RecordRow)?.data?.expiresAt) }}（审批时快照）
        </p>
        <p>{{ e.data.comment }}</p>
        <pre>{{ JSON.stringify(e.data, null, 2) }}</pre>
      </details>
      <p v-for="(d, i) in decisions" :key="i">
        {{ time(d.at) }} · {{ d.actor }} · {{ historyLabels[d.action] || d.action }} {{ d.comment }}
      </p>
    </template>
  </section>
</template>
<style scoped>
.project-review {
  display: grid;
  gap: 10px;
  min-width: 0;
  font-size: 13px;
  overflow-wrap: anywhere;
  grid-template-columns: minmax(0, 1fr);
}
h3 {
  margin: 8px 0 0;
  border-left: 3px solid var(--action);
  padding-left: 9px;
  font-size: 15px;
}
p {
  margin: 0;
  line-height: 1.7;
}
summary {
  cursor: pointer;
  color: var(--action);
  padding: 6px 0;
}
pre {
  white-space: pre-wrap;
  overflow: auto;
  max-height: 360px;
  background: #f7f8fa;
  padding: 12px;
}
.controls select {
  max-width: 100%;
}
</style>
