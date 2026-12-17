<script setup lang="ts">
import { computed, ref } from 'vue'
import { api, errorText, segment, type Draft } from './api'
import { differences, time } from './ui'

type Snapshot = { id: string; title: string; revision: number; createdAt: string }
const props = defineProps<{ draft: Draft; disabled: boolean; locked: boolean }>()
const emit = defineEmits<{ restored: [value: Draft]; conflict: [] }>()
const open = ref(false),
  busy = ref(false),
  failure = ref(''),
  title = ref('')
const history = ref<Snapshot[]>([]),
  preview = ref<Draft>(),
  selected = ref(''),
  comparison = ref<Draft>()
const base = computed(() => `/modeling/workspace/${segment(props.draft.id)}/snapshots`)
const fields = (d: Draft) => ({ ...d.attributes, 资产名称: d.name, 出向关系: d.relations })
const diff = computed(() => (preview.value ? differences(fields(comparison.value || props.draft), fields(preview.value)) : []))
async function run(job: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  failure.value = ''
  try {
    await job()
  } catch (e) {
    failure.value = errorText(e)
    if ((e as { status?: number }).status === 412) emit('conflict')
  } finally {
    busy.value = false
  }
}
async function refresh() {
  selected.value = ''
  preview.value = undefined
  comparison.value = undefined
  history.value = await api<Snapshot[]>(base.value)
}
function capture() {
  if (props.disabled || props.locked || !title.value.trim()) return
  void run(async () => {
    await api(base.value, { method: 'POST', body: { title: title.value.trim(), revision: props.draft.revision } })
    title.value = ''
    await refresh()
  })
}
function show(id: string, compare = false) {
  void run(async () => {
    const record = await api<Draft>(`${base.value}/${segment(id)}`)
    if (compare) comparison.value = record
    else {
      selected.value = id
      preview.value = record
      comparison.value = undefined
    }
  })
}
function restore() {
  if (props.disabled || props.locked || !confirm('将快照内容写入新修订，保留当前参考基线。确定恢复？')) return
  void run(async () => {
    const next = await api<Draft>(`${base.value}/${segment(selected.value)}/restore`, {
      method: 'POST',
      body: { revision: props.draft.revision },
    })
    emit('restored', next)
    open.value = false
  })
}
function remove(id: string) {
  if (!confirm('确定永久删除此快照？')) return
  void run(async () => {
    await api(`${base.value}/${segment(id)}`, { method: 'DELETE' })
    await refresh()
  })
}
</script>
<template>
  <button
    class="button"
    :disabled="busy"
    @click="() => { open = true; run(refresh) }"
  >
    版本快照
  </button>
  <el-dialog
    v-model="open"
    title="版本快照"
    width="min(940px,94vw)"
    :show-close="!busy"
    :close-on-click-modal="false"
    :close-on-press-escape="!busy"
  >
    <form v-if="!locked" class="button-row" @submit.prevent="capture">
      <input v-model="title" aria-label="快照名称" placeholder="快照名称" maxlength="100" /><button
        class="button primary"
        :disabled="busy || disabled || !title.trim()"
      >
        保存修订 {{ draft.revision }} 的快照</button
      ><small v-if="disabled">请先完成草稿保存</small>
    </form>
    <p v-if="failure" class="feedback danger" role="alert">{{ failure }}</p>
    <p v-if="busy">正在处理…</p>
    <p v-else-if="!history.length">暂无快照</p>
    <div v-for="item in history" :key="item.id" class="panel-heading">
      <strong>{{ item.title }} · r{{ item.revision }}</strong
      >{{ time(item.createdAt) }}
      <div class="button-row">
        <button class="link" :disabled="busy" @click="show(item.id)">预览与对比</button
        ><button v-if="preview && selected !== item.id" class="link" @click="show(item.id, true)">用作对比基准</button
        ><button class="link" :disabled="busy" @click="remove(item.id)">删除</button>
      </div>
    </div>
    <template v-if="preview"
      ><h3>{{ comparison ? '历史' : '当前' }}修订 {{ (comparison || draft).revision }} → 快照修订 {{ preview.revision }}</h3>
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th>字段</th>
              <th>基准</th>
              <th>快照</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="d in diff" :key="d.key">
              <th>{{ d.key }}</th>
              <td>{{ JSON.stringify(d.before) }}</td>
              <td>{{ JSON.stringify(d.after) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="!diff.length">内容一致</p>
      <details>
        <summary>完整快照</summary>
        <pre>{{ JSON.stringify(preview, null, 2) }}</pre>
      </details>
      <button v-if="!locked" class="button primary" :disabled="disabled || busy" @click="restore">恢复为新修订</button>
    </template>
  </el-dialog>
</template>
<style scoped>
pre,
td {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-width: 36vw;
}
pre {
  max-width: 100%;
  max-height: 36vh;
  overflow: auto;
}
</style>
