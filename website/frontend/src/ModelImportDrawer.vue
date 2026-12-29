<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CheckCircle2, Download, FileText, Upload } from 'lucide-vue-next'
import { errorText, uploadImport, user, type Data } from './api'
import { label } from './ui'

const props = withDefaults(defineProps<{
  modelValue: boolean
  modelLabel: string
  modelType: string
  templateReady?: boolean
}>(), {
  templateReady: false,
})

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

const files = ref<File[]>([])
const busy = ref(false)
const error = ref('')
const task = ref<Data | null>(null)
const taskLink = computed(() => task.value?.id
  ? { path: '/imports', query: { batch: String(task.value.id) } }
  : null)

watch(() => props.modelValue, (open) => {
  if (!open) return
  files.value = []
  busy.value = false
  error.value = ''
  task.value = null
})

function pickFiles(event: Event) {
  const input = event.target as HTMLInputElement
  files.value = [...(input.files || [])]
  error.value = ''
}

function resetTask() {
  task.value = null
  files.value = []
  error.value = ''
}

async function createTask() {
  if (busy.value) return
  if (!files.value.length) {
    error.value = '请选择要导入的数据文件。'
    return
  }
  if (!['ADMIN', 'DESIGNER'].includes(user.value?.role || '')) {
    error.value = '当前账号没有创建导入任务的权限。'
    return
  }
  busy.value = true
  error.value = ''
  try {
    const batch = await uploadImport(files.value, {
      sourceSet: `${props.modelLabel}模型导入`,
      packageVersion: '',
      topic: '',
      reason: `从${props.modelLabel}模型页面导入`,
    })
    task.value = batch
    files.value = []
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <el-drawer
    v-model="visible"
    title="导入清单"
    size="min(560px, 94vw)"
    class="model-import-drawer"
    body-class="model-import-drawer-body"
    :close-on-click-modal="!busy"
    :close-on-press-escape="!busy"
  >
    <div class="mi-body">
      <p class="mi-intro">
        {{ modelLabel }}模型使用专用导入模板。下载模板并按格式整理数据后，在此上传并创建导入任务。
      </p>

      <section class="mi-step">
        <div class="mi-step-head">
          <span class="mi-step-no">01</span>
          <div>
            <h3>下载导入模板</h3>
            <p>不同模型使用各自的导入格式，请先按模板整理数据。</p>
          </div>
        </div>
        <div class="mi-action-row">
          <button
            type="button"
            class="button"
            :disabled="!templateReady"
            :title="templateReady ? '下载当前模型的导入模板' : '当前模型的导入模板正在编制中'"
          >
            <Download :size="14" aria-hidden="true" />下载模板
          </button>
          <span v-if="!templateReady" class="mi-pending">模板编制中</span>
        </div>
      </section>

      <section class="mi-step">
        <div class="mi-step-head">
          <span class="mi-step-no">02</span>
          <div>
            <h3>上传数据并创建任务</h3>
            <p>上传后会立即创建一个导入任务，解析结果可在导入任务中查看。</p>
          </div>
        </div>
        <div class="mi-upload">
          <label class="mi-file-picker" :class="{ 'is-busy': busy }">
            <Upload :size="16" aria-hidden="true" />
            <span>{{ files.length ? '重新选择文件' : '选择数据文件' }}</span>
            <input
              type="file"
              multiple
              accept=".7z,.zip,.xlsx,.pptx"
              :disabled="busy"
              aria-label="选择导入数据文件"
              @change="pickFiles"
            />
          </label>
          <span v-if="files.length" class="mi-file-count">已选择 {{ files.length }} 个文件</span>
        </div>
        <ul v-if="files.length" class="mi-file-list">
          <li v-for="file in files" :key="file.name">
            <FileText :size="13" aria-hidden="true" /><span>{{ file.name }}</span>
          </li>
        </ul>
        <p v-if="error" class="mi-error" role="alert">{{ error }}</p>
        <div class="mi-action-row">
          <button type="button" class="button primary" :disabled="busy || !files.length" @click="createTask">
            <Upload :size="14" aria-hidden="true" />{{ busy ? '正在创建…' : '上传并创建导入任务' }}
          </button>
        </div>
      </section>

      <section v-if="task" class="mi-result" role="status">
        <CheckCircle2 :size="20" aria-hidden="true" />
        <div class="mi-result-copy">
          <strong>导入任务已创建</strong>
          <p>任务 {{ String(task.id || '') }} · {{ label(String(task.state || 'UPLOADED')) }} · {{ modelLabel }}模型</p>
        </div>
        <div class="mi-result-actions">
          <RouterLink v-if="taskLink" class="button" :to="taskLink">查看导入任务</RouterLink>
          <button type="button" class="button" @click="resetTask">继续上传</button>
        </div>
      </section>
    </div>
  </el-drawer>
</template>

<style scoped>
.mi-body {
  display: grid;
  gap: 14px;
  padding-bottom: 14px;
}
.mi-intro {
  margin: 0;
  color: #657a90;
  font-size: 12px;
  line-height: 1.7;
}
.mi-step {
  display: grid;
  gap: 11px;
  padding: 15px 16px;
  border: 1px solid #e1e9f1;
  border-radius: 11px;
  background: #fff;
}
.mi-step-head {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}
.mi-step-no {
  display: inline-grid;
  place-items: center;
  flex: none;
  width: 26px;
  height: 26px;
  border-radius: 8px;
  background: #f7efed;
  color: #a33d30;
  font-family: var(--font-mono);
  font-size: 10.5px;
  font-weight: 700;
}
.mi-step h3 {
  margin: 0;
  color: #24394e;
  font-size: 13.5px;
  line-height: 1.4;
}
.mi-step p {
  margin: 3px 0 0;
  color: #8392a4;
  font-size: 11.5px;
  line-height: 1.6;
}
.mi-action-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.mi-action-row .button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.mi-pending {
  color: #9a6a1c;
  font-size: 11px;
}
.mi-upload {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.mi-file-picker {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 34px;
  padding: 0 12px;
  border: 1px solid #d7e2ed;
  border-radius: 8px;
  background: #f9fbfd;
  color: #36556f;
  font-size: 12.5px;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}
.mi-file-picker:hover {
  border-color: #b7cbdd;
  background: #f3f8fc;
}
.mi-file-picker.is-busy {
  opacity: 0.55;
  cursor: wait;
}
.mi-file-picker input {
  display: none;
}
.mi-file-count {
  color: #8392a4;
  font-size: 11.5px;
}
.mi-file-list {
  display: grid;
  gap: 5px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.mi-file-list li {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  color: #526b82;
  font-size: 11.5px;
}
.mi-file-list li span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.mi-error {
  margin: 0;
  padding: 9px 11px;
  border-radius: 8px;
  background: #fff3f2;
  color: #a12b24;
  font-size: 12px;
  line-height: 1.55;
}
.mi-result {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: start;
  gap: 10px;
  padding: 14px 15px;
  border: 1px solid #cfe5d7;
  border-radius: 11px;
  background: #f6fbf8;
  color: #2c6f47;
}
.mi-result-copy strong {
  display: block;
  font-size: 13px;
  line-height: 1.4;
}
.mi-result-copy p {
  margin: 3px 0 0;
  color: #5e7d6a;
  font-size: 11.5px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.mi-result-actions {
  grid-column: 1 / -1;
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
