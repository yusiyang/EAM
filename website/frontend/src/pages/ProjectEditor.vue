<script setup lang="ts">
import { ref } from 'vue'
import { api, errorText, getList, type Asset, type Data, type RecordRow } from '../api'
import ProjectFile from './ProjectFile.vue'

const props = defineProps<{ types: string[] }>()
const emit = defineEmits<{ saved: [row: RecordRow] }>()
const dialog = ref<HTMLDialogElement>()
const busy = ref(false),
  error = ref(''),
  assets = ref<Asset[]>([])
const base = ref<Record<string, string>>({}),
  profile = ref<Record<string, string>>({})
const fields = {
  businessDomain: '归属业务域',
  department: '建设责任部门',
  plannedStart: '计划开始',
  plannedEnd: '计划完成',
  objective: '建设目标',
  sourceSystem: '来源系统',
  sourceId: '来源编号',
}
const extra = {
  sector: '业务板块',
  manager: '项目负责人',
  approvalDate: '立项时间',
  budget: '建设预算（元）',
  risk: '风险说明',
  allowance: '允许超出计划的资产数',
}
interface Plan {
  kind: string
  name: string
  domain?: string
  assetId?: string
  version?: number
}
interface Rule {
  index: number
  category: string
  basis: string
  attribute: string
  expected: string
  severity: string
}
const plan = ref<Plan[]>([]),
  rules = ref<Rule[]>([])
const editing = ref<RecordRow>()
async function open(row?: RecordRow, detail?: Data) {
  editing.value = row
  base.value = { code: row?.code || '', name: row?.name || '', description: row?.description || '' }
  profile.value = {}
  for (const key of Object.keys(fields)) base.value[key] = String(row?.data?.[key] ?? '')
  for (const key of ['type', 'approvalFile', ...Object.keys(extra)]) profile.value[key] = String(detail?.[key] ?? '')
  plan.value = ((detail?.plan || []) as Plan[]).map(({ kind, name, domain, assetId }) => ({ kind, name, domain, assetId }))
  rules.value = ((detail?.rules || []) as Rule[]).map((rule) => ({ ...rule }))
  error.value = ''
  dialog.value?.showModal()
  try {
    assets.value = await getList<Asset>('/modeling/assets?projection=labels')
  } catch (e) {
    error.value = errorText(e)
  }
}
defineExpose({ open })
function remove(index: number) {
  plan.value.splice(index, 1)
  rules.value = rules.value.filter((r) => r.index !== index).map((r) => ({ ...r, index: r.index > index ? r.index - 1 : r.index }))
}
async function save() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const { code, name, description, ...values } = base.value
    const data = Object.fromEntries(Object.entries(values).map(([k, v]) => [k, v || null]))
    const details: Data = Object.fromEntries(Object.entries(profile.value).filter(([, v]) => v !== ''))
    if ('allowance' in details) details.allowance = Number(details.allowance)
    details.plan = plan.value.map((p) => ({
      kind: p.kind,
      name: p.name,
      domain: p.domain || undefined,
      assetId: p.assetId || undefined,
    }))
    details.rules = rules.value
    const result = await api<RecordRow>('/project-details', {
      method: 'POST',
      body: { id: editing.value?.id, project: { code, name, description, data, revision: editing.value?.revision }, profile: details },
    })
    dialog.value?.close()
    emit('saved', result)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <dialog ref="dialog" aria-labelledby="projectTitle" @cancel="busy && $event.preventDefault()">
    <form @submit.prevent="save">
      <header class="panel-heading">
        <h2 id="projectTitle">{{ editing ? '编辑项目' : '新增项目' }}</h2>
        <button type="button" class="button" :disabled="busy" @click="dialog?.close()">取消</button>
      </header>
      <div class="grid">
        <label class="field">项目编号<input v-model.trim="base.code" required maxlength="64" :readonly="!!editing" /></label>
        <label class="field">项目名称<input v-model.trim="base.name" required maxlength="200" /></label>
        <label class="field"
          >项目类型<select v-model="profile.type" required>
            <option value="">请选择</option>
            <option v-for="v in props.types" :key="v">{{ v }}</option>
          </select></label
        >
        <label v-for="(title, key) in fields" :key="key" class="field"
          >{{ title
          }}<input
            v-model.trim="base[key]"
            :type="key.startsWith('planned') ? 'date' : 'text'"
            :min="key === 'plannedEnd' ? base.plannedStart : undefined"
            maxlength="2000"
        /></label>
        <label v-for="(title, key) in extra" :key="key" class="field"
          >{{ title
          }}<input
            v-model.trim="profile[key]"
            :type="key === 'approvalDate' ? 'date' : 'text'"
            :pattern="key === 'budget' ? '[0-9]{1,16}([.][0-9]{1,2})?' : key === 'allowance' ? '[0-9]{1,6}' : undefined"
            maxlength="2000"
        /></label>
        <label class="field">项目建设方案<textarea v-model.trim="base.description" rows="3" maxlength="4000" /></label>
        <div class="field">立项批复文件<ProjectFile v-model="profile.approvalFile" editable @uploading="busy = $event" /></div>
      </div>
      <h3>计划建设清单</h3>
      <div v-for="(p, i) in plan" :key="i" class="line">
        <select v-model="p.kind" aria-label="建设对象类型">
          <option v-for="v in ['应用', '数据库', '对外接口', '基础设施']" :key="v">{{ v }}</option>
        </select>
        <select v-model="p.assetId" aria-label="已有资产" @change="p.name = assets.find((a) => a.id === p.assetId)?.name || ''">
          <option value="">新增资产</option>
          <option v-for="a in assets" :key="a.id" :value="a.id">{{ a.code }} · {{ a.name }} v{{ a.version }}</option>
        </select>
        <input v-model.trim="p.name" required placeholder="建设对象名称" aria-label="建设对象名称" /><input
          v-model.trim="p.domain"
          placeholder="业务域"
          aria-label="对象业务域"
        />
        <button class="link" type="button" @click="remove(i)">删除</button>
      </div>
      <button type="button" class="button" @click="plan.push({ kind: '应用', name: '', assetId: '' })">添加建设项</button>
      <h3>发布版本合规规则</h3>
      <p class="muted">逐条核对资产属性值。新建资产按唯一同名匹配。高风险规则不符合或待核验会阻止本页上线。</p>
      <div v-for="(r, i) in rules" :key="i" class="line">
        <select v-model="r.index" aria-label="检查对象">
          <option v-for="(p, j) in plan" :key="j" :value="j">{{ p.name || `第 ${j + 1} 项` }}</option>
        </select>
        <select v-model="r.category" aria-label="标准分类">
          <option v-for="v in ['数据标准', '接口规范', '技术栈', '网络安全', '信创适配']" :key="v">{{ v }}</option>
        </select>
        <input v-model.trim="r.basis" required placeholder="标准依据" aria-label="标准依据" /><input
          v-model.trim="r.attribute"
          required
          placeholder="属性键"
          aria-label="属性键"
        /><input v-model.trim="r.expected" required placeholder="期望值" aria-label="期望值" />
        <select v-model="r.severity" aria-label="风险等级">
          <option value="HIGH">高</option>
          <option value="MEDIUM">中</option>
          <option value="LOW">低</option></select
        ><button class="link" type="button" @click="rules.splice(i, 1)">删除</button>
      </div>
      <button
        type="button"
        class="button"
        :disabled="!plan.length"
        @click="rules.push({ index: 0, category: '数据标准', basis: '', attribute: '', expected: '', severity: 'MEDIUM' })"
      >
        添加规则
      </button>
      <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
      <div class="dialog-actions"><button class="button primary" :disabled="busy">保存项目</button></div>
    </form>
  </dialog>
</template>
<style scoped>
dialog {
  width: min(960px, 94vw);
  border: 0;
  border-radius: 12px;
  color: inherit;
  padding: 24px;
  max-height: 90vh;
}
dialog::backdrop {
  background: #25181966;
}
.grid,
.line {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(235px, 100%), 1fr));
  gap: 12px;
  margin: 14px 0;
}
.line {
  grid-template-columns: repeat(auto-fit, minmax(110px, 1fr));
  gap: 6px;
}
.line > * {
  min-width: 0;
  width: 100%;
}
h3 {
  margin: 20px 0 10px;
}
form {
  display: block;
}
</style>
