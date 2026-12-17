<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RefreshCw, Save, ShieldCheck } from 'lucide-vue-next'
import { api, errorText, sameId, type Asset } from './api'
import { label } from './ui'
import ResourceState from './ResourceState.vue'
import Status from './Status.vue'

const applications = ref<Asset[]>([]), capabilities = ref<Asset[]>([])
const appRelations = ref<{ targetId: string; type: string }[]>([])
const busy = ref(false), loadError = ref('')
const selected = ref('')
const bound = ref<string[]>([])
const saving = ref(false), scoring = ref(false), feedback = ref(''), failure = ref('')
const app = computed(() => applications.value.find((node: Asset) => sameId(node.id, selected.value)) || null)
const boundCount = computed(() => bound.value.length)
const coverage = computed(() => capabilities.value.length ? Math.round(boundCount.value / capabilities.value.length * 100) : 0)
const dependencies = computed(() => appRelations.value.filter(edge => edge.type !== 'SUPPORTS').length)
const score = computed(() => {
  const ownership = app.value?.attributes?.owner ? 100 : 60
  const dependencyScore = Math.max(40, 100 - dependencies.value * 8)
  return Math.round(coverage.value * 0.5 + ownership * 0.2 + dependencyScore * 0.2 + (app.value ? 100 : 0) * 0.1)
})
const grade = computed(() => score.value >= 85 ? '优秀' : score.value >= 70 ? '良好' : score.value >= 55 ? '预警' : '高危')

async function loadAllAssets(query: string) {
  const all: Asset[] = []
  for (let page = 1; page <= 100; page++) {
    const result = await api<{ items: Asset[]; total: number }>(`/modeling/assets?${query}&page=${page}&pageSize=200`)
    all.push(...(result.items || []))
    if (all.length >= (result.total || 0) || !(result.items || []).length) break
    await new Promise(resolve => requestAnimationFrame(() => resolve(null)))
  }
  return all
}
async function load() {
  busy.value = true; loadError.value = ''
  try {
    const [apps, caps] = await Promise.all([
      loadAllAssets('domain=APPLICATION&types=SYSTEM,SERVICE'),
      loadAllAssets('domain=BUSINESS&types=CAPABILITY'),
    ])
    applications.value = apps
    capabilities.value = caps
    if (!selected.value && applications.value.length) await select(applications.value[0].id)
  } catch (failure) { loadError.value = errorText(failure) } finally { busy.value = false }
}
async function select(id: unknown) {
  selected.value = String(id)
  feedback.value = ''; failure.value = ''
  try {
    const rels = await api<{ targetId: string; type: string }[]>(`/modeling/relations?assetId=${encodeURIComponent(String(id))}`)
    appRelations.value = rels.map(edge => ({ targetId: String(edge.targetId), type: edge.type }))
    bound.value = appRelations.value.filter(edge => edge.type === 'SUPPORTS').map(edge => edge.targetId).filter(targetId => capabilities.value.some(capability => sameId(capability.id, targetId)))
  } catch (error) { failure.value = errorText(error); appRelations.value = []; bound.value = [] }
}
function toggle(id: string) {
  bound.value = bound.value.includes(id) ? bound.value.filter(item => item !== id) : [...bound.value, id]
}
async function saveBinding() {
  if (!app.value || saving.value) return
  saving.value = true; failure.value = ''; feedback.value = ''
  try {
    const relations = appRelations.value.filter(edge => edge.type !== 'SUPPORTS').map(edge => ({ targetId: edge.targetId, type: edge.type }))
    for (const id of bound.value) relations.push({ targetId: id, type: 'SUPPORTS' })
    const draft = await api<{ id: string; revision: number }>('/modeling/drafts', { method: 'POST', body: { assetId: app.value.id, name: app.value.name, attributes: app.value.attributes } })
    const edited = await api<{ revision: number }>(`/modeling/drafts/${draft.id}`, { method: 'PATCH', body: { revision: draft.revision, name: app.value.name, attributes: app.value.attributes, relations } })
    await api('/governance/changes', { method: 'POST', body: { draftId: draft.id, draftRevision: edited.revision, reason: `应用能力绑定调整：${app.value.name}` } })
    feedback.value = '能力绑定变更已提交评审，评审通过后生效。'
  } catch (error) { failure.value = errorText(error) } finally { saving.value = false }
}
async function saveScore() {
  if (!app.value || scoring.value) return
  scoring.value = true; failure.value = ''; feedback.value = ''
  try {
    const record = await api<{ id: string; revision: number }>('/operations/app-assessments', { method: 'POST', body: { code: `APP-SCORE-${Date.now()}`, name: `${app.value.name} 能力覆盖评分`, description: '应用能力绑定与健康评分', data: { applicationId: app.value.id, assessmentType: 'HEALTH', criteria: [`能力覆盖 ${coverage.value}%`, `依赖 ${dependencies.value} 条`, `评级 ${grade.value}`], businessScore: score.value, securityScore: 80, operationsScore: Math.max(40, 100 - dependencies.value * 8), coverageScore: coverage.value } } })
    let current = record
    for (const step of ['queue', 'start']) current = await api<{ id: string; revision: number }>(`/operations/app-assessments/${record.id}/actions`, { method: 'POST', body: { action: step, comment: '演示评分', revision: current.revision } })
    await api(`/operations/app-assessments/${record.id}/actions`, { method: 'POST', body: { action: 'complete', comment: '演示评分', evidence: `APP-SCORE-${Date.now()}`, revision: current.revision } })
    feedback.value = `评分已保存：${score.value} 分（${grade.value}）。`
  } catch (error) { failure.value = errorText(error) } finally { scoring.value = false }
}
onMounted(load)
</script>

<template>
  <section class="panel">
    <div class="panel-heading"><div><h2>应用能力绑定与评分</h2><p>选择应用系统，绑定其承载的业务能力，并生成覆盖评分。</p></div><button class="button icon-button" aria-label="刷新" :disabled="busy" @click="load"><RefreshCw :size="16" /></button></div>
    <ResourceState :busy="busy" :error="loadError" @retry="load">
      <div class="binding-layout">
        <div class="binding-main">
          <div class="filter"><label class="field"><span>应用系统</span><select :value="selected" aria-label="应用系统" @change="select(($event.target as HTMLSelectElement).value)"><option v-for="item in applications" :key="item.id" :value="String(item.id)">{{ item.name }} · {{ item.code }}</option></select></label><span class="muted">已绑定 {{ boundCount }} / {{ capabilities.length }} 项能力</span></div>
          <div class="capability-grid">
            <label v-for="capability in capabilities" :key="capability.id" class="capability-item" :class="{ bound: bound.includes(String(capability.id)) }"><input type="checkbox" :checked="bound.includes(String(capability.id))" @change="toggle(String(capability.id))"><span><strong>{{ capability.name }}</strong><small>{{ capability.code }}</small></span></label>
            <p v-if="!capabilities.length" class="empty-mini">暂无业务能力资产。</p>
          </div>
          <div class="button-row binding-actions"><button class="button primary" :disabled="!app || saving" @click="saveBinding"><Save :size="16" />{{ saving ? '提交中…' : '提交绑定变更' }}</button><button class="button" :disabled="!app || scoring" @click="saveScore"><ShieldCheck :size="16" />{{ scoring ? '保存中…' : '保存评分' }}</button></div>
          <p v-if="feedback" class="feedback success" role="status">{{ feedback }}</p><p v-if="failure" class="inline-error" role="alert">{{ failure }}</p>
        </div>
        <aside class="binding-score">
          <h3>{{ app?.name || '选择应用' }}</h3>
          <div class="score-ring" :class="score >= 70 ? 'good' : 'warn'"><strong>{{ score }}</strong><small>{{ grade }}</small></div>
          <dl><div><dt>能力覆盖</dt><dd>{{ coverage }}%</dd></div><div><dt>绑定能力</dt><dd>{{ boundCount }}</dd></div><div><dt>依赖关系</dt><dd>{{ dependencies }}</dd></div><div><dt>责任人</dt><dd>{{ app?.attributes?.owner || '未填写' }}</dd></div></dl>
          <Status :value="app?.status || 'ACTIVE'" />
          <p class="muted">评分按能力覆盖 50%、责任人 20%、依赖复杂度 20%、资产有效性 10% 加权，用于演示。</p>
        </aside>
      </div>
    </ResourceState>
  </section>
</template>

<style scoped>
.binding-layout { display: grid; grid-template-columns: minmax(0, 1fr) 280px; gap: 0; }
.binding-main { padding: 12px 16px 16px; border-right: 1px solid var(--line); }
.capability-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: 8px; padding: 12px 0; }
.capability-item { display: flex; gap: 8px; align-items: flex-start; border: 1px solid var(--line); border-radius: 8px; padding: 10px; background: #fff; cursor: pointer; }
.capability-item.bound { border-color: #edbaba; background: var(--selected-surface); }
.capability-item span { display: grid; gap: 2px; }
.capability-item small { color: var(--muted); }
.binding-actions { padding-top: 6px; }
.binding-score { padding: 16px; display: grid; gap: 12px; align-content: start; }
.score-ring { width: 130px; height: 130px; border-radius: 50%; display: grid; place-items: center; margin: 0 auto; border: 8px solid #e9f8ef; background: #fff; }
.score-ring.good { border-color: #1f9d55; }
.score-ring.warn { border-color: #d48806; }
.score-ring strong { font-size: 34px; line-height: 38px; }
.score-ring small { color: var(--muted); }
.binding-score dl { margin: 0; display: grid; gap: 8px; }
.binding-score dl div { display: flex; justify-content: space-between; font-size: 13px; border-bottom: 1px solid #f3f4f7; padding-bottom: 6px; }
.binding-score dt { color: var(--muted); }
.binding-score dd { margin: 0; font-weight: 500; }
@media (max-width: 980px) { .binding-layout { grid-template-columns: minmax(0, 1fr); } .binding-main { border-right: 0; border-bottom: 1px solid var(--line); } }
</style>
