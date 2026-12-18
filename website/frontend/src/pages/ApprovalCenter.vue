<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { api, download, errorText, getList } from '../api'

const states = ['待处理', '已办结', '驳回', '草稿']
const actions = { APPROVE: '同意', RETURN: '驳回', TRANSFER: '转交', COMMENT: '批注' }
type Action = keyof typeof actions
interface Ticket {
  key: string; id: string; type: string; title: string; state: string; status: string
  domain?: string; author?: string; createdAt?: string; dueAt?: string; link?: string
  round?: string; assignee?: string; actions: Action[]; mine: boolean; summary?: string
}
interface Detail {
  description?: string; attachments: string[]; drawings: string[]
  diff: { field: string; before: unknown; after: unknown }[]
  impact: { direction: string; name: string; relation: string }[]
  history: { at: string; actor: string; action: string; comment?: string }[]
}
const root = '/approvals'
const creating = ref(false), kind = ref('ACCESS'), subject = ref(''), reason = ref('')
async function request(draft: boolean, row?: Ticket) {
  if (busy.value || (!row && (!subject.value.trim() || !reason.value.trim()))) return
  if (!draft && !window.confirm('确认提交申请？审批通过后仍需按原权限流程办理。')) return
  busy.value = true; error.value = ''
  try {
    if (row) await api(root + '/action', { method: 'POST', body: { key: row.key, action: 'SUBMIT' } })
    else await api(root + '/requests', { method: 'POST', body: { kind: kind.value, subject: subject.value, reason: reason.value, draft } })
    creating.value = false; subject.value = ''; reason.value = ''
    domain.value = ''; type.value = ''; start.value = ''; end.value = ''; mine.value = true
    state.value = draft ? '草稿' : '待处理'; notice.value = draft ? '草稿已保存。' : '申请已提交。'
    await load()
  } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
const rows = ref<Ticket[]>([]), selected = ref<string[]>([])
const state = ref('待处理'), domain = ref(''), type = ref(''), start = ref(''), end = ref(''), mine = ref(false)
const busy = ref(false), error = ref(''), notice = ref(''), comment = ref(''), target = ref('')
const current = ref<Ticket>(), detail = ref<Detail>(), now = ref(Date.now())
const date = (s?: string) => s ? new Date(s).toLocaleString('zh-CN', { hour12: false }) : '—'
function remaining(s?: string) {
  if (!s) return '未设时限'
  const ms = Date.parse(s) - now.value, minutes = Math.ceil(Math.abs(ms) / 60000)
  return `${ms < 0 ? '逾期' : '剩余'} ${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`
}
const domains = computed(() => [...new Set(rows.value.map(r => r.domain).filter((v): v is string => !!v))])
const types = computed(() => [...new Set(rows.value.map(r => r.type))])
const filtered = computed(() => rows.value.filter(r => (!mine.value || r.mine) && (!domain.value || domain.value === r.domain)
  && (!type.value || type.value === r.type) && (!start.value || (r.createdAt && Date.parse(r.createdAt) >= Date.parse(start.value + 'T00:00:00')))
  && (!end.value || (r.createdAt && Date.parse(r.createdAt) <= Date.parse(end.value + 'T23:59:59.999')))))
const visible = computed(() => filtered.value.filter(r => r.state === state.value))
const chosen = computed(() => visible.value.filter(r => selected.value.includes(r.key)))
const allowed = (a: Action) => chosen.value.length > 0 && chosen.value.every(r => r.actions.includes(a))
function clear() { selected.value = []; comment.value = ''; target.value = '' }
watch([state, domain, type, start, end, mine], clear)
async function load() {
  busy.value = true; error.value = ''; clear(); current.value = undefined
  try { rows.value = await getList<Ticket>(root) }
  catch (e) { rows.value = []; error.value = errorText(e) }
  finally { busy.value = false }
}
let timer: number
onMounted(() => { void load(); timer = window.setInterval(() => now.value = Date.now(), 30000) })
onUnmounted(() => window.clearInterval(timer))
async function inspect(row: Ticket) {
  busy.value = true; error.value = ''; detail.value = undefined
  try {
    detail.value = await api<Detail>(root + '/detail', { method: 'POST', body: { key: row.key } })
    current.value = row
  } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
async function submit(action: Action) {
  const tickets = chosen.value, note = comment.value.trim(), recipient = target.value.trim()
  if (busy.value || !allowed(action)) return
  if (action !== 'APPROVE' && !note) { error.value = '请填写办理意见。'; return }
  if (action === 'TRANSFER' && !recipient) { error.value = '请填写接收人账号。'; return }
  if (!window.confirm(`确认${actions[action]}所选 ${tickets.length} 条工单${action === 'TRANSFER' ? '给 ' + recipient : ''}？`)) return
  busy.value = true; error.value = ''; notice.value = ''
  let count = 0, failure = ''
  try {
    for (const row of tickets) {
      await api(root + '/action', { method: 'POST', body: { key: row.key, action, comment: note, target: recipient } })
      count++
    }
  } catch (e) { failure = `已停止，请核对工单状态。${errorText(e)}` }
  notice.value = `${actions[action]}已确认 ${count}/${tickets.length} 条。${failure}`
  await load()
}
async function archive(keys: string[]) {
  if (busy.value || !keys.length) return
  busy.value = true; error.value = ''
  try {
    const { blob } = await api<{ blob: Blob }>(root + '/export', { method: 'POST', body: { keys }, file: true, timeout: 120000 })
    download(blob, '审批记录及附件.zip')
  } catch (e) { error.value = errorText(e) } finally { busy.value = false }
}
</script>

<template>
  <section class="card approvals" :aria-busy="busy">
    <header class="card-head"><h2>审批中心</h2><button class="button" :disabled="busy" @click="load">刷新</button></header>
    <fieldset :disabled="busy">
      <button class="button" @click="creating = !creating">{{ creating ? '收起申请' : '申请跨组织查阅或账号调整' }}</button>
      <Transition name="slide">
      <div v-if="creating" class="controls">
        <select v-model="kind" aria-label="申请类别"><option value="ACCESS">跨组织资产查阅</option><option value="ACCOUNT">账号调整</option></select>
        <input v-model="subject" maxlength="200" :placeholder="kind === 'ACCESS' ? '目标组织及资产范围' : '账号及调整事项'">
        <textarea v-model="reason" maxlength="2000" placeholder="申请理由，请勿填写密码或凭证"></textarea>
        <button class="button" :disabled="!subject.trim() || !reason.trim()" @click="request(true)">保存草稿</button>
        <button class="button primary" :disabled="!subject.trim() || !reason.trim()" @click="request(false)">提交申请</button>
        <small>由本组织其他管理员审批。通过后仍需按原权限流程办理，不会自动授权或修改账号。</small>
      </div>
      </Transition>
      <div class="controls">
        <select v-model="domain" aria-label="业务域"><option value="">全部业务域</option><option v-for="d in domains" :key="d">{{ d }}</option></select>
        <select v-model="type" aria-label="工单类型"><option value="">全部工单类型</option><option v-for="t in types" :key="t">{{ t }}</option></select>
        <label>提交时间 <input v-model="start" type="date" :max="end"></label>至<input v-model="end" aria-label="截止日期" type="date" :min="start">
        <label><input type="checkbox" v-model="mine"> 我提交的</label>
      </div>
      <nav class="controls"><button class="button" v-for="s in states" :key="s" :aria-pressed="state === s" :class="{ primary: state === s }" @click="state = s">{{ s }} ({{ filtered.filter(r => r.state === s).length }})</button></nav>
      <p v-if="error" role="alert">{{ error }}</p><p v-if="notice" role="status">{{ notice }}</p>
      <div class="table-scroll"><table><thead><tr>
        <th><input type="checkbox" aria-label="全选当前列表" :checked="!!visible.length && chosen.length === visible.length" @change="selected = chosen.length === visible.length ? [] : visible.map(r => r.key)"></th>
        <th>工单 / 类型</th><th>事项</th><th>业务域</th><th>申请人 / 提交时间</th><th>状态 / 轮次</th><th>办理时限</th><th>办理</th>
      </tr></thead><tbody><tr v-for="r in visible" :key="r.key">
        <td><input type="checkbox" v-model="selected" :value="r.key" :aria-label="`选择 ${r.title}`"></td>
        <td>{{ r.type }}<small>{{ r.id }}</small></td><td><button class="link" @click="inspect(r)">{{ r.title }}</button><small>{{ r.summary }}</small></td>
        <td>{{ r.domain || '—' }}</td><td>{{ r.author || '—' }}<small>{{ date(r.createdAt) }}</small></td><td>{{ r.status }} {{ r.round }}<small v-if="r.assignee">转交给 {{ r.assignee }}</small></td>
        <td :title="date(r.dueAt)">{{ r.state === '待处理' ? remaining(r.dueAt) : '—' }}</td><td><RouterLink v-if="r.link" class="link" :to="r.link">原流程</RouterLink><button v-else-if="r.mine && r.state === '草稿'" class="link" @click="request(false, r)">提交申请</button></td>
      </tr><tr v-if="!visible.length"><td colspan="8">{{ busy ? '正在加载…' : error ? '未取得工单' : '当前条件下暂无工单' }}</td></tr></tbody></table></div>
      <div class="controls" v-if="chosen.length">
        已选 {{ chosen.length }} 条
        <input v-if="allowed('COMMENT')" v-model="comment" placeholder="办理意见" maxlength="1000">
        <input v-if="allowed('TRANSFER')" v-model="target" placeholder="接收人账号">
        <button v-for="(label, a) in actions" :key="a" class="button" :disabled="!allowed(a)" @click="submit(a)">{{ label }}</button>
        <button class="button" @click="archive(selected)">导出记录及附件</button>
        <small v-if="!allowed('APPROVE')">仅可批量执行所有选中工单共同允许的操作。需要凭据或专门校验的事项请进入原流程。</small>
        <small v-else-if="allowed('TRANSFER')">仅可转交给本组织其他在用管理员，申请人不能接收。通过后仍需按原权限流程办理。</small>
        <small v-else>会签中间节点、整改复核和驳回须填写意见。</small>
      </div>
    </fieldset>
    <el-dialog :model-value="!!current" @close="current = undefined" :title="current?.title" width="min(900px, 94vw)">
      <article v-if="detail && current">
        <p>{{ current.type }} · {{ current.id }} · {{ current.status }} {{ current.round }}</p><p>{{ detail.description }}</p>
        <h3>图纸</h3><img v-for="src in detail.drawings" :key="src" :src="src" alt="审批图纸"><p v-if="!detail.drawings.length">暂无可预览图纸</p>
        <h3>版本差异</h3><table v-if="detail.diff.length"><thead><tr><th>字段</th><th>变更前</th><th>变更后</th></tr></thead><tbody><tr v-for="d in detail.diff" :key="d.field"><td>{{ d.field }}</td><td>{{ d.before }}</td><td>{{ d.after }}</td></tr></tbody></table><p v-else>暂无可比较版本</p>
        <h3>上下游影响清单</h3><p v-for="(i,n) in detail.impact" :key="n">{{ i.direction }} · {{ i.name }} · {{ i.relation }}</p><p v-if="!detail.impact.length">暂无可见影响项</p>
        <h3>附件</h3><p>{{ detail.attachments.join('、') || '无' }}</p>
        <h3>审批记录</h3><p v-for="(h,n) in detail.history" :key="n">{{ date(h.at) }} · {{ h.actor }} · {{ h.action }}　{{ h.comment }}</p>
        <p role="alert" v-if="error">{{ error }}</p><button class="button" :disabled="busy" @click="archive([current.key])">导出记录及附件</button>
        <RouterLink v-if="current.link" class="button primary" :to="current.link">查看原流程</RouterLink>
      </article>
    </el-dialog>
  </section>
</template>

<style scoped>
.approvals,fieldset{min-width:0}fieldset{border:0;margin:0;padding:0}.controls{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:16px 0}
small{display:block;color:var(--muted);margin-top:4px}article{overflow-wrap:anywhere}article img{max-width:100%}article td{white-space:pre-wrap} [role=alert]{color:#b42318}
</style>
