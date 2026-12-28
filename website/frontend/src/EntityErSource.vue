<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { ArrowUpRight, FileText } from 'lucide-vue-next'
import { api, errorText, segment } from './api'
import { domainErTarget, domainForErTopic } from './domainEr'

interface Occurrence {
  diagramId: string
  diagramName: string
  diagramVersion: number
  topic?: string
  pageNo: number
  occurrenceKey?: string
  title?: string
}
interface SourceField {
  id: string
  name: string
  pk?: boolean
  fk?: boolean
  ordinal?: number
  type?: string
  definition?: string
}

const props = withDefaults(defineProps<{ assetId: string; baselineId?: string }>(), { baselineId: '' })
const emit = defineEmits<{ loaded: [items: Occurrence[]] }>()
const occurrences = ref<Occurrence[]>([])
const fields = ref<SourceField[]>([])
const loading = ref(false)
const error = ref('')
let ticket = 0

async function load() {
  const current = ++ticket
  loading.value = true
  error.value = ''
  occurrences.value = []
  fields.value = []
  try {
    const q = props.baselineId ? `?baselineId=${segment(props.baselineId)}` : ''
    const items = await api<Occurrence[]>(`/er/assets/${segment(props.assetId)}/occurrences${q}`, { timeout: 60000 })
    if (current !== ticket) return
    occurrences.value = items || []
    emit('loaded', occurrences.value)
    if (occurrences.value.length) {
      const attr = await api<{ items: SourceField[] }>(`/er/attributes?entityId=${segment(props.assetId)}&pageSize=200${props.baselineId ? `&baselineId=${segment(props.baselineId)}` : ''}`, { timeout: 60000 })
      if (current !== ticket) return
      fields.value = attr.items || []
    }
  } catch (failure) {
    if (current === ticket) error.value = errorText(failure)
  } finally {
    if (current === ticket) loading.value = false
  }
}
watch(() => [props.assetId, props.baselineId], () => { void load() }, { immediate: true })

const sortedFields = computed(() => [...fields.value].sort((a, b) => (a.ordinal ?? 0) - (b.ordinal ?? 0) || a.name.localeCompare(b.name, 'zh-CN')))
const pkCount = computed(() => fields.value.filter((field) => field.pk).length)
const fkCount = computed(() => fields.value.filter((field) => field.fk).length)
function diagramLink(item: Occurrence) {
  const domain = domainForErTopic(item.topic)
  if (domain) {
    return domainErTarget(domain, {
      diagramId: item.diagramId,
      entityId: props.assetId,
      pageNo: item.pageNo,
    })
  }
  return {
    path: `/er/diagrams/${segment(item.diagramId)}`,
    query: { page: String(item.pageNo), occurrence: item.occurrenceKey || '', from: 'entity', asset: props.assetId },
  }
}
</script>

<template>
  <section class="entity-er-source" aria-label="源 ER 图纸">
    <header class="er-source-head">
      <div class="er-source-title">
        <FileText :size="14" aria-hidden="true" />
        <h3>源 ER 图纸</h3>
        <span v-if="!loading && !error" class="er-source-count">{{ occurrences.length }} 张</span>
      </div>
    </header>
    <p v-if="error" class="inline-error er-source-message" role="alert">
      源 ER 图纸加载失败：{{ error }}
      <button type="button" class="link" @click="load">重试</button>
    </p>
    <p v-else-if="loading" class="er-source-message" role="status"><span class="er-spinner" aria-hidden="true"></span>正在查找源 ER 图纸…</p>
    <template v-else-if="occurrences.length">
      <div class="er-source-links">
        <RouterLink v-for="item in occurrences" :key="`${item.diagramId}-${item.pageNo}-${item.occurrenceKey || ''}`" class="er-source-link" :to="diagramLink(item)">
          <span class="er-source-badge" aria-hidden="true">ER</span>
          <span class="er-source-link-body">
            <strong>{{ item.diagramName }}</strong>
            <small>{{ item.topic || '未分类' }} · 第 {{ item.pageNo }} 页 · v{{ item.diagramVersion }}</small>
          </span>
          <span class="er-source-open">跳转到ER图<ArrowUpRight :size="12" aria-hidden="true" /></span>
        </RouterLink>
      </div>
      <details v-if="sortedFields.length" class="er-source-fields">
        <summary>
          <span>源图字段</span>
          <b>{{ sortedFields.length }}</b>
          <span class="er-key-summary"><template v-if="pkCount">PK {{ pkCount }}</template><template v-if="pkCount && fkCount"> · </template><template v-if="fkCount">FK {{ fkCount }}</template></span>
        </summary>
        <div class="er-field-list">
          <span v-for="field in sortedFields" :key="field.id" class="er-field" :title="field.name">
            <span v-if="field.pk || field.fk" class="er-field-keys"><b v-if="field.pk" class="is-pk">PK</b><b v-if="field.fk" class="is-fk">FK</b></span>{{ field.name }}
          </span>
        </div>
      </details>
    </template>
    <p v-else class="er-source-message">未关联源 ER 图纸</p>
  </section>
</template>

<style scoped>
.entity-er-source { padding: 14px 17px 15px; border-bottom: 1px solid #edf1f6; }
.er-source-head { display: flex; align-items: center; justify-content: space-between; gap: 6px 10px; flex-wrap: wrap; margin-bottom: 8px; }
.er-source-title { display: flex; align-items: center; gap: 6px; min-width: 0; }
.er-source-title > svg { flex: none; color: #607b96; }
.er-source-title h3 { margin: 0; color: #273d54; font-size: 13px; }
.er-source-count { color: #7c8ea2; font-size: 10.5px; }
.er-source-message { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; margin: 0; color: #8795a7; font-size: 11.5px; line-height: 1.6; }
.er-spinner { width: 12px; height: 12px; border: 1.5px solid #d7e1eb; border-top-color: #6a8ca8; border-radius: 50%; animation: er-spin 0.8s linear infinite; }
@keyframes er-spin { to { transform: rotate(360deg); } }
.er-source-links { display: flex; flex-wrap: wrap; gap: 7px; }
.er-source-link { display: inline-flex; align-items: center; gap: 8px; max-width: 100%; padding: 7px 9px; border: 1px solid #dce6f0; border-radius: 9px; background: #f8fbfe; color: #2c5379; text-decoration: none; transition: border-color 0.16s ease, background-color 0.16s ease; }
.er-source-link:hover { border-color: #aac7df; background: #f1f8fe; }
.er-source-link:focus-visible { outline: 2px solid #9cbad5; outline-offset: 1px; }
.er-source-badge { flex: none; padding: 2px 5px; border-radius: 4px; background: #e7f1fa; color: #3f779f; font-size: 9.5px; font-weight: 700; letter-spacing: 0.04em; line-height: 1.4; }
.er-source-link-body { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.er-source-link-body strong { color: #274662; font-size: 12px; font-weight: 600; line-height: 1.45; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.er-source-link-body small { color: #7c8ea2; font-size: 10.5px; line-height: 1.45; white-space: nowrap; }
.er-source-open { display: inline-flex; align-items: center; gap: 2px; flex: none; margin-left: 4px; color: #5c84a8; font-size: 10.5px; white-space: nowrap; }
.er-source-fields { margin-top: 8px; border: 1px solid #e6edf4; border-radius: 8px; background: #fbfdff; }
.er-source-fields summary { display: flex; align-items: center; gap: 6px; padding: 7px 9px; color: #4a627a; font-size: 11.5px; line-height: 1.6; cursor: pointer; list-style: none; }
.er-source-fields summary::-webkit-details-marker { display: none; }
.er-source-fields summary::before { content: '›'; color: #8da0b4; font-size: 14px; line-height: 1; transition: transform 0.16s ease; }
.er-source-fields[open] summary::before { transform: rotate(90deg); }
.er-source-fields summary b { color: #365a7b; font-weight: 600; font-variant-numeric: tabular-nums; }
.er-key-summary { margin-left: auto; color: #8a99aa; font-size: 10.5px; }
.er-field-list { display: flex; flex-wrap: wrap; gap: 5px; max-height: 170px; overflow: auto; padding: 0 9px 9px; }
.er-field { display: inline-flex; align-items: center; gap: 4px; max-width: 100%; padding: 2px 6px; border: 1px solid #e6edf4; border-radius: 4px; background: #fff; color: #51677d; font-size: 11px; line-height: 1.65; }
.er-field-keys { display: inline-flex; align-items: center; gap: 2px; }
.er-field-keys b { padding: 0 3px; border-radius: 2px; font-size: 8.5px; line-height: 1.45; }
.er-field-keys .is-pk { background: #f5d47c; color: #6d4a00; }
.er-field-keys .is-fk { background: #a9d7e3; color: #164f5e; }
</style>
