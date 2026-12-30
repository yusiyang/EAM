<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Info, Pencil, Trash2, TriangleAlert, Upload } from 'lucide-vue-next'
import type { Asset } from './api'
import AttachmentImage from './AttachmentImage.vue'
import ProcessFlowViewer from './ProcessFlowViewer.vue'
import SourceSwimlaneEditor from './SourceSwimlaneEditor.vue'
import {
  SOURCE_SUPPLEMENT_FORMAT,
  type SourceSupplementInput,
} from './sourceSupplements'
import type { ProcessSourceDocument } from './processSourceDiagrams'
import {
  validateSourceDiagramFlow,
  validateSupplementCandidate,
  type ValidationIssue,
} from './sourceDiagramValidation'
import type { FlowDoc, ProcessDiagram } from './processModel'

const props = defineProps<{
  modelValue: boolean
  activity: Asset | null
  existing?: ProcessSourceDocument | null
  starterFlow?: FlowDoc | null
  /** 修改既有后端源图时，作为底稿带入的当前源图。 */
  seedFlow?: FlowDoc | null
  seedTitle?: string
  initialTab?: Tab
  /** 新建人工源图并替换某张导入源图时使用。 */
  replacesImportId?: string
  busy?: boolean
  error?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  save: [input: SourceSupplementInput]
  remove: []
}>()

type Tab = 'upload' | 'draw'
const tab = ref<Tab>('upload')
const title = ref('')
const fileName = ref('')
const mimeType = ref('')
const dataUrl = ref('')
const uploadedFlow = ref<FlowDoc | null>(null)
const drawFlow = ref<FlowDoc | null>(null)
const drawEditorKey = ref(0)
const localError = ref('')
const imageBusy = ref(false)
const fileInput = ref<HTMLInputElement>()
const pendingWarnings = ref<ValidationIssue[]>([])
const pendingFingerprint = ref('')
const pendingCandidate = ref<SourceSupplementInput | null>(null)
const exitConfirmVisible = ref(false)
const pendingTabSwitch = ref<Tab | null>(null)
let pendingCloseDone: (() => void) | null = null

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})
const dialogTitle = computed(() => props.existing ? '管理人工源图' : props.seedFlow ? '替换导入源图' : '补齐源泳道图')
const shownError = computed(() => localError.value || props.error || '')
const existingImageAttachmentId = computed(() => {
  if (tab.value !== 'upload' || dataUrl.value || uploadedFlow.value) return ''
  return props.existing?.contentKind === 'IMAGE' ? String(props.existing.attachmentId || '') : ''
})
const uploadPreview = computed<ProcessDiagram[]>(() => {
  if (!uploadedFlow.value || !props.activity) return []
  return [{
    id: 'upload-preview',
    title: title.value.trim() || props.activity.name,
    flow: uploadedFlow.value,
  }]
})

function cloneFlow(flow?: FlowDoc | null): FlowDoc | null {
  if (!flow || typeof flow !== 'object') return null
  try {
    return JSON.parse(JSON.stringify(flow)) as FlowDoc
  } catch {
    return null
  }
}

function blankFlow(): FlowDoc {
  return {
    title: '',
    width: 920,
    height: 140,
    lanes: [{ id: 'lane-1', name: '主责角色', x: 0, y: 18, w: 920, h: 104, labelX: 0, labelW: 128 }],
    nodes: [],
    edges: [],
    annotations: [],
  }
}

function resetFromProps() {
  localError.value = ''
  imageBusy.value = false
  pendingWarnings.value = []
  pendingFingerprint.value = ''
  pendingCandidate.value = null
  exitConfirmVisible.value = false
  pendingTabSwitch.value = null
  pendingCloseDone = null
  const existing = props.existing
  tab.value = existing ? (existing.origin === 'DRAW' ? 'draw' : 'upload') : (props.initialTab || 'upload')
  title.value = existing?.title || props.seedTitle || (props.activity ? `${props.activity.name} · 源泳道图` : '')
  fileName.value = existing?.fileName || ''
  mimeType.value = existing?.mediaType || ''
  dataUrl.value = ''
  uploadedFlow.value = existing?.contentKind === 'FLOW' ? cloneFlow(existing.flow) : null
  drawFlow.value = cloneFlow(existing?.flow) || cloneFlow(props.seedFlow) || cloneFlow(props.starterFlow) || blankFlow()
  drawEditorKey.value += 1
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    nextTick(resetFromProps)
  },
  { immediate: true },
)

function readAsDataUrl(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result || ''))
    reader.onerror = () => reject(new Error('读取图片失败，请更换文件后重试。'))
    reader.readAsDataURL(file)
  })
}

function loadImage(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image()
    img.onload = () => resolve(img)
    img.onerror = () => reject(new Error('无法解析该图片文件。'))
    img.src = src
  })
}

async function prepareImage(file: File): Promise<{ dataUrl: string; mimeType: string }> {
  const original = await readAsDataUrl(file)
  const img = await loadImage(original)
  if (!img.width || !img.height) throw new Error('图片尺寸无效。')
  const scale = Math.min(1, 1800 / img.width, 1800 / img.height)
  if ((file.type === 'image/png' || file.type === 'image/jpeg') && scale >= 1 && file.size <= 1.5 * 1024 * 1024) {
    return { dataUrl: original, mimeType: file.type }
  }
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(img.width * scale))
  canvas.height = Math.max(1, Math.round(img.height * scale))
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('当前浏览器无法压缩图片，请更换较小图片。')
  ctx.fillStyle = '#ffffff'
  ctx.fillRect(0, 0, canvas.width, canvas.height)
  ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
  const compressed = canvas.toDataURL('image/jpeg', 0.86)
  if (compressed.length > 2_800_000) throw new Error('图片压缩后仍过大，请截取更小的页面后重试。')
  return { dataUrl: compressed, mimeType: 'image/jpeg' }
}

function normalizeUploadedFlow(value: unknown): FlowDoc | null {
  if (!value || typeof value !== 'object') return null
  const record = value as Record<string, unknown>
  const raw = record.format === SOURCE_SUPPLEMENT_FORMAT && record.flow
    ? record.flow
    : record.flow && typeof record.flow === 'object'
      ? record.flow
      : record
  return cloneFlow(raw as FlowDoc)
}

async function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  localError.value = ''
  clearPending()
  if (!file) return
  fileName.value = file.name
  try {
    if (file.type.startsWith('image/') || /\.(png|jpe?g|webp|svg)$/i.test(file.name)) {
      if (file.size > 8 * 1024 * 1024) throw new Error('图片文件不能超过 8 MB。')
      imageBusy.value = true
      const prepared = await prepareImage(file)
      dataUrl.value = prepared.dataUrl
      mimeType.value = prepared.mimeType
      uploadedFlow.value = null
      if (!title.value.trim()) title.value = `${props.activity?.name || '活动'} · 源泳道图`
    } else if (/\.json$/i.test(file.name)) {
      if (file.size > 4 * 1024 * 1024) throw new Error('JSON 文件不能超过 4 MB。')
      let parsed: unknown
      try {
        parsed = JSON.parse(await file.text())
      } catch {
        throw new Error('JSON 解析失败，请确认文件内容完整。')
      }
      const flow = normalizeUploadedFlow(parsed)
      if (!flow) throw new Error('JSON 中未找到泳道图数据。')
      const check = validateSourceDiagramFlow(flow)
      if (!check.ok) throw new Error(`JSON 物理校验未通过：${check.hardErrors.map((issue) => issue.message).join('；')}`)
      uploadedFlow.value = flow
      dataUrl.value = ''
      mimeType.value = 'application/json'
      if (!title.value.trim()) title.value = flow.title || `${props.activity?.name || '活动'} · 上传源泳道图`
    } else {
      throw new Error('仅支持 PNG / JPG / WebP / SVG 图片，或本工具导出的泳道图 JSON。')
    }
  } catch (error) {
    dataUrl.value = ''
    uploadedFlow.value = null
    localError.value = error instanceof Error ? error.message : String(error)
  } finally {
    imageBusy.value = false
    input.value = ''
  }
}

function switchTab(next: Tab) {
  if (next === tab.value) return
  // 绘制模式就是全屏编辑态。离开全屏前先确认，确认后视为结束编辑并放弃未保存的绘制修改。
  if (tab.value === 'draw' && next === 'upload') {
    pendingCloseDone = null
    pendingTabSwitch.value = next
    exitConfirmVisible.value = true
    return
  }
  localError.value = ''
  clearPending()
  tab.value = next
}

function askExitDraw() {
  pendingTabSwitch.value = null
  pendingCloseDone = null
  exitConfirmVisible.value = true
}

function cancelExitEdit() {
  exitConfirmVisible.value = false
  pendingTabSwitch.value = null
  pendingCloseDone = null
}

function confirmExitEdit() {
  const nextTab = pendingTabSwitch.value
  const done = pendingCloseDone
  exitConfirmVisible.value = false
  pendingTabSwitch.value = null
  pendingCloseDone = null
  if (nextTab) {
    resetFromProps()
    tab.value = nextTab
    return
  }
  if (done) {
    done()
    visible.value = false
    return
  }
  visible.value = false
}

function beforeDialogClose(done: () => void) {
  if (tab.value !== 'draw') {
    done()
    return
  }
  pendingTabSwitch.value = null
  pendingCloseDone = done
  exitConfirmVisible.value = true
}

function clearPending() {
  pendingWarnings.value = []
  pendingFingerprint.value = ''
  pendingCandidate.value = null
}

function runValidation(candidate: SourceSupplementInput) {
  const validation = validateSupplementCandidate(candidate)
  if (!validation.ok) {
    clearPending()
    localError.value = `物理校验未通过：${validation.hardErrors.map((issue) => issue.message).join('；')}`
    return
  }
  if (validation.warnings.length) {
    pendingWarnings.value = validation.warnings
    pendingFingerprint.value = validation.fingerprint
    pendingCandidate.value = candidate
    return
  }
  emit('save', { ...candidate })
}

function acceptWarnings() {
  const candidate = pendingCandidate.value
  if (!candidate || !pendingFingerprint.value) return
  emit('save', {
    ...candidate,
    acknowledgedHash: pendingFingerprint.value,
    acknowledgedWarningCount: pendingWarnings.value.length,
  })
  clearPending()
}

function submit() {
  const activity = props.activity
  if (!activity) return
  localError.value = ''
  clearPending()
  const finalTitle = title.value.trim() || `${activity.name} · 源泳道图`
  if (tab.value === 'upload') {
    if (dataUrl.value) {
      runValidation({
        mode: 'upload',
        kind: 'image',
        title: finalTitle,
        fileName: fileName.value || '上传源泳道图',
        mimeType: mimeType.value || 'image/png',
        dataUrl: dataUrl.value,
      })
      return
    }
    if (uploadedFlow.value) {
      runValidation({
        mode: 'upload',
        kind: 'flow',
        title: finalTitle,
        fileName: fileName.value || '上传源泳道图.json',
        mimeType: 'application/json',
        flow: uploadedFlow.value,
      })
      return
    }
    if (props.existing?.contentKind === 'IMAGE') {
      // 只修改标题：不重新上传附件，也不生成新版本。
      emit('save', {
        mode: 'upload',
        kind: 'image',
        title: finalTitle,
        fileName: props.existing.fileName || '源泳道图.png',
        mimeType: props.existing.mediaType || 'image/png',
        dataUrl: '',
      })
      return
    }
    localError.value = '请先选择要上传的源泳道图文件，或切换到「直接绘制」。'
    return
  }
  const flow = drawFlow.value || blankFlow()
  runValidation({
    mode: 'draw',
    kind: 'flow',
    title: finalTitle,
    fileName: '直接绘制',
    mimeType: 'application/json',
    flow: props.existing ? flow : { ...flow, title: finalTitle },
  })
}

const uploadFlowCheck = computed(() => (uploadedFlow.value ? validateSourceDiagramFlow(uploadedFlow.value) : null))

watch([tab, title, dataUrl, uploadedFlow, drawFlow], () => {
  if (pendingWarnings.value.length) clearPending()
}, { deep: true })
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="dialogTitle"
    width="min(1180px, 96vw)"
    top="4vh"
    :fullscreen="tab === 'draw'"
    :close-on-click-modal="false"
    :before-close="beforeDialogClose"
    class="source-supp-dialog"
  >
    <div v-if="activity" class="ssd">
      <div class="ssd-target">
        <span class="ssd-target-label">补齐对象</span>
        <strong>{{ activity.name }}</strong>
        <code>{{ activity.code }}</code>
        <span v-if="activity.attributes?.orderNo" class="ssd-order">{{ activity.attributes.orderNo }}</span>
        <span v-if="existing" class="ssd-existing">已保存到服务端</span>
        <span v-else-if="seedFlow" class="ssd-existing">替换导入源图</span>
        <span v-else-if="replacesImportId" class="ssd-existing">替代导入源图</span>
      </div>
      <div class="ssd-tabs segmented" role="tablist" aria-label="补充源泳道图方式">
        <button type="button" role="tab" :aria-selected="tab === 'upload'" :aria-pressed="tab === 'upload'" @click="switchTab('upload')">
          <Upload :size="14" aria-hidden="true" />上传导入
        </button>
        <button type="button" role="tab" :aria-selected="tab === 'draw'" :aria-pressed="tab === 'draw'" @click="switchTab('draw')">
          <Pencil :size="14" aria-hidden="true" />直接绘制
        </button>
      </div>

      <div v-if="tab === 'upload'" class="ssd-panel">
        <div class="ssd-upload-row">
          <input
            ref="fileInput"
            class="ssd-file"
            type="file"
            accept=".png,.jpg,.jpeg,.webp,.svg,.json,image/png,image/jpeg,image/webp,image/svg+xml,application/json"
            aria-label="选择源泳道图文件"
            @change="onFileChange"
          />
          <button type="button" class="button" :disabled="imageBusy" @click="fileInput?.click()">
            <Upload :size="14" aria-hidden="true" />{{ imageBusy ? '正在处理图片…' : '选择文件' }}
          </button>
          <span class="ssd-file-name">{{ fileName || '尚未选择文件' }}</span>
        </div>
        <p class="ssd-hint">支持 PNG / JPG / WebP / SVG 截图，或直接绘制后导出的泳道图 JSON；较大图片会自动压缩。</p>
        <div v-if="dataUrl" class="ssd-preview is-image">
          <img :src="dataUrl" :alt="`${activity.name} 的补充源泳道图预览`" />
        </div>
        <div v-else-if="uploadedFlow" class="ssd-preview is-flow">
          <ProcessFlowViewer :diagrams="uploadPreview" :title="activity.name" />
        </div>
        <div v-else-if="existingImageAttachmentId" class="ssd-preview is-image">
          <AttachmentImage :attachment-id="existingImageAttachmentId" :alt="`${activity.name} 的当前源泳道图`" />
        </div>
        <div v-else class="ssd-upload-empty">
          <Upload :size="20" aria-hidden="true" />
          <span>{{ existing ? '当前源图没有本地文件预览；修改标题不会改变内容，重新选择文件将生成新版本。' : '还没有选择源泳道图文件。' }}</span>
        </div>
        <p v-if="uploadFlowCheck && uploadFlowCheck.ok" class="ssd-upload-check">
          物理格式校验通过 · 建议提示 {{ uploadFlowCheck.warnings.length }} 条（保存时确认）
        </p>
      </div>

      <div v-else class="ssd-panel">
        <SourceSwimlaneEditor
          :key="drawEditorKey"
          :initial-flow="drawFlow"
          :starter-flow="starterFlow"
          :title="title.trim() || activity.name"
          :active="visible && tab === 'draw'"
          @change="drawFlow = $event"
        />
      </div>

      <label class="ssd-title-field">
        <span>展示名称</span>
        <input v-model="title" maxlength="80" placeholder="补充源图的展示名称" />
      </label>
      <p v-if="shownError" class="inline-error" role="alert">{{ shownError }}</p>
      <section v-if="pendingWarnings.length" class="ssd-validation" role="alert" aria-live="assertive">
        <div class="ssd-validation-head">
          <TriangleAlert :size="16" aria-hidden="true" />
          <strong>物理格式校验通过，有 {{ pendingWarnings.length }} 项建议需要确认</strong>
        </div>
        <ul class="ssd-validation-list">
          <li v-for="(issue, index) in pendingWarnings" :key="`${issue.category}-${index}`">
            <em>{{ issue.category }}</em><span>{{ issue.message }}</span>
          </li>
        </ul>
        <div class="ssd-validation-actions">
          <button type="button" class="button" @click="clearPending">返回修改</button>
          <button type="button" class="button primary" @click="acceptWarnings">忽略提示并保存</button>
        </div>
      </section>
      <p class="ssd-prototype-note">
        <Info :size="12" aria-hidden="true" />
        <span>源图保存在服务端当前来源图库，不随基线冻结；修改标题不生成版本，修改内容会生成新版本，退役后仍保留历史。</span>
        <span v-if="existing?.replacesImportId">退役此替代图后，原导入源图会恢复有效。</span>
      </p>
    </div>
    <template #footer>
      <div class="ssd-footer">
        <button v-if="existing" type="button" class="button ssd-remove" :disabled="busy" @click="emit('remove')">
          <Trash2 :size="14" aria-hidden="true" />退役人工源图
        </button>
        <span class="ssd-footer-spacer"></span>
        <button v-if="tab === 'draw'" type="button" class="button" @click="askExitDraw">退出</button>
        <button v-else type="button" class="button" :disabled="busy" @click="visible = false">取消</button>
        <button v-if="!pendingWarnings.length" type="button" class="button primary" :disabled="imageBusy || busy" @click="submit">
          {{ busy ? '正在保存…' : tab === 'draw' ? '完成编辑' : existing || seedFlow ? '保存修改' : '保存并补齐' }}
        </button>
      </div>
    </template>
  </el-dialog>
  <Teleport to="body">
    <div v-if="exitConfirmVisible" class="ssd-exit-mask" @click.self="cancelExitEdit">
      <div class="ssd-exit-dialog" role="dialog" aria-modal="true" aria-label="退出编辑确认">
        <strong>{{ pendingTabSwitch ? '退出编辑并切换到上传导入？' : '确认退出编辑？' }}</strong>
        <p>{{ pendingTabSwitch ? '退出后当前尚未保存的绘制修改将丢失。' : '退出后将放弃尚未保存的修改，并退出全屏和编辑界面。' }}</p>
        <div class="ssd-exit-actions">
          <button type="button" class="button" @click="cancelExitEdit">继续编辑</button>
          <button type="button" class="button primary" @click="confirmExitEdit">{{ pendingTabSwitch ? '退出并切换' : '确认退出' }}</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.ssd { display: grid; gap: 10px; min-width: 0; }
.ssd-target { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding: 9px 11px; border: 1px solid #e4e9f0; border-radius: 8px; background: #f8fafc; font-size: 12.5px; }
.ssd-target-label { color: #7c899a; }
.ssd-target code { font-family: var(--font-mono); font-size: 11.5px; color: #8a4b4b; }
.ssd-order { padding: 1px 6px; border-radius: 999px; background: #eaf0f8; color: #476381; font-size: 11px; font-variant-numeric: tabular-nums; }
.ssd-existing { margin-left: auto; padding: 2px 8px; border-radius: 999px; background: #e9f6ee; color: #1b7f45; font-size: 11.5px; font-weight: 600; }
.ssd-tabs { justify-self: start; }
.ssd-tabs button { display: inline-flex; align-items: center; gap: 5px; }
.ssd-panel { min-width: 0; }
.ssd-upload-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.ssd-file { position: absolute; width: 1px; height: 1px; opacity: 0; overflow: hidden; pointer-events: none; }
.ssd-file-name { color: #52627a; font-size: 12.5px; overflow-wrap: anywhere; }
.ssd-hint { margin: 6px 0 8px; color: #8390a2; font-size: 12px; line-height: 1.6; }
.ssd-preview { border: 1px solid #dce4ee; border-radius: 9px; background: #f7f9fc; overflow: auto; min-width: 0; }
.ssd-preview.is-image { max-height: 46vh; padding: 10px; text-align: center; }
.ssd-preview.is-image img { display: inline-block; max-width: 100%; height: auto; max-height: 43vh; border-radius: 4px; background: #fff; }
.ssd-preview.is-flow { max-height: 46vh; padding: 8px; }
.ssd-upload-empty { display: flex; align-items: center; gap: 8px; padding: 28px 16px; border: 1px dashed #c8d3e0; border-radius: 9px; color: #8390a2; font-size: 12.5px; background: #fbfcfe; }
.ssd-upload-check { margin: 7px 0 0; color: #58715f; font-size: 12px; }
.ssd-title-field { display: grid; gap: 4px; font-size: 12.5px; color: #5d6d81; }
.ssd-title-field input { min-height: 32px; padding: 4px 8px; border: 1px solid #dbe2eb; border-radius: 6px; font-size: 13px; color: #2e3a49; background: #fff; }
.ssd-prototype-note { display: flex; align-items: flex-start; gap: 5px; margin: 0; color: #8390a2; font-size: 11.5px; line-height: 1.65; }
.ssd-prototype-note svg { flex: none; margin-top: 3px; }
.ssd-validation { display: grid; gap: 8px; padding: 11px 12px; border: 1px solid #e6c480; border-radius: 8px; background: #fffaf0; color: #684e18; }
.ssd-validation-head { display: flex; align-items: center; gap: 6px; font-size: 13px; }
.ssd-validation-head svg { flex: none; color: #aa720b; }
.ssd-validation-list { display: grid; gap: 5px; margin: 0; padding: 0 0 0 2px; list-style: none; max-height: 190px; overflow: auto; font-size: 12px; line-height: 1.65; }
.ssd-validation-list li { display: flex; align-items: flex-start; gap: 6px; }
.ssd-validation-list em { flex: none; padding: 0 5px; border-radius: 4px; background: #f4e7c2; color: #775512; font-style: normal; font-size: 11px; line-height: 19px; }
.ssd-validation-hint { margin: 0; color: #8a6a2e; font-size: 12px; }
.ssd-validation-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.ssd-footer { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.ssd-footer-spacer { flex: 1; }
.ssd-remove { color: #a42a2a; }
.ssd-exit-mask { position: fixed; inset: 0; z-index: 5000; display: grid; place-items: center; padding: 20px; background: rgba(22, 34, 50, 0.36); }
.ssd-exit-dialog { width: min(420px, 92vw); display: grid; gap: 10px; padding: 20px 22px 18px; border-radius: 12px; background: #fff; box-shadow: 0 18px 54px rgba(17, 31, 50, 0.26); color: #253447; }
.ssd-exit-dialog strong { font-size: 16px; }
.ssd-exit-dialog p { margin: 0; color: #5c6c80; font-size: 13px; line-height: 1.75; }
.ssd-exit-actions { display: flex; justify-content: flex-end; gap: 9px; margin-top: 4px; }
</style>
