<script lang="ts">
export interface Finding {
  assetId: string
  name: string
  business: string
  work: string
  importance: string
  dependency: string
  score: number
  level: string
  basis: string[]
  hazards: string[]
  advice: string[]
}
export const grades: Record<string, string> = { CRITICAL: '重大风险', HIGH: '较大风险', MEDIUM: '一般风险', LOW: '低风险' }
</script>
<script setup lang="ts">
import { ref, watch } from 'vue'
import { api, errorText, segment, user } from '../api'
const props = defineProps<{ runId: string; rows: Finding[]; editable?: boolean }>()
const tasks = ref<Record<string, string>>({}),
  owners = ref<{ id: string; name: string }[]>([])
const target = ref(''),
  owner = ref(''),
  due = ref(''),
  action = ref(''),
  error = ref(''),
  busy = ref(false)
const editor = props.editable && ['ADMIN', 'DESIGNER'].includes(user.value?.role || '')
watch(
  () => props.runId,
  async (id) => {
    tasks.value = {}
    target.value = ''
    error.value = ''
    if (!editor) return
    try {
      const [list, assigned] = await Promise.all([
        api<{ id: string; name: string }[]>('/simulation/owners'),
        api<Record<string, string>>(`/simulation/runs/${segment(id)}/assignments`),
      ])
      if (props.runId === id) {
        owners.value = list
        tasks.value = assigned
      }
    } catch (e) {
      error.value = errorText(e)
    }
  },
  { immediate: true },
)
async function assign() {
  const id = props.runId
  busy.value = true
  error.value = ''
  try {
    const result = await api<Record<string, string>>(`/simulation/runs/${segment(id)}/assignments`, {
      method: 'POST',
      body: { assetId: target.value, owner: owner.value, due: due.value, action: action.value },
    })
    if (id === props.runId) {
      tasks.value = result
      target.value = ''
    }
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
  <article v-for="item in rows" :key="item.assetId" :class="item.level">
    <strong>{{ grades[item.level] }} · {{ item.score }} 分</strong>　{{ item.name }} · {{ item.dependency }}
    <p>{{ item.hazards.join('；') }}</p>
    <p>建议　{{ item.advice.join('；') }}</p>
    <details>
      <summary>查看评分依据与业务信息</summary>
      <p>{{ item.business }} · {{ item.work }}</p>
      {{ item.basis.join(' ｜ ') }}
    </details>
    <template v-if="editor && item.score >= 50">
      <RouterLink v-if="tasks[item.assetId]" class="link" to="/governance?tab=remediations"
        >已派发整改单 {{ tasks[item.assetId] }}</RouterLink
      >
      <button
        v-else-if="target !== item.assetId"
        class="link"
        @click="
          target = item.assetId;
          action = item.advice.join('；')
          owner = ''
          due = ''
        "
      >
        转整改
      </button>
      <form v-else class="form-grid" @submit.prevent="assign">
        <label class="field"
          >责任人<select v-model="owner" required>
            <option value="">选择本机构责任人</option>
            <option v-for="u in owners" :key="u.id" :value="u.id">{{ u.name }}</option>
          </select></label
        >
        <label class="field">截止日期<input v-model="due" type="date" required /></label>
        <label class="field span-all">整改措施<textarea v-model="action" required maxlength="500" /></label>
        <div class="dialog-actions span-all">
          <button type="button" class="button" @click="target = ''">取消</button
          ><button class="button primary" :disabled="busy">生成风险及整改待办</button>
        </div>
      </form>
    </template>
  </article>
</template>
<style scoped>
article {
  margin: 12px 0;
  padding: 6px 14px;
  border-left: 3px solid currentColor;
  color: #337854;
  overflow-wrap: anywhere;
}
article.HIGH {
  color: #b34b12;
}
article.CRITICAL {
  color: #b60000;
}
article.MEDIUM {
  color: #916000;
}
p,
details,
form {
  color: #344054;
  margin: 6px 0;
  line-height: 1.7;
}
summary {
  cursor: pointer;
}
</style>
