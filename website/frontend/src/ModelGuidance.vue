<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  api,
  ApiError,
  errorText,
  getList,
  sameId,
  segment,
  type Asset,
  type Draft,
  type Data,
  type GraphData,
  type Id,
  type RecordRow,
} from './api'
import type { Field } from './fields'
import { label, matches, useResource } from './ui'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
const props = defineProps<{
  draft: Draft | null
  dirty: boolean
  disabled: boolean
  domain: string
  type: string
  code: string
  name: string
  fields: Field[]
  assetId: Id
  attributes: Data
  relations: { type: string; targetId: Id }[]
  diagramError?: string
}>()
const emit = defineEmits<{ patch: [data: Data]; bind: [asset: Asset, kind: string] }>()
const relationKindOptions: ModelSelectOption[] = ['DEPENDS_ON', 'PART_OF', 'HOSTS', 'SUPPORTS', 'RELATES_TO', 'CALLS'].map((value) => ({
  value,
  label: label(value),
}))
const source = useResource<GraphData>({ nodes: [], edges: [] }),
  schemas = useResource<RecordRow[]>([])
void source.load(() => api('/modeling/graph?compact=true'))
void schemas.load(() => getList('/operations/metamodels'))
const models = computed(() =>
  schemas.data.value.filter(
    (m) => m.status === 'PUBLISHED' && Array.isArray(m.data?.assetTypes) && m.data.assetTypes.includes(props.type),
  ),
)
const others = computed(() => source.data.value.nodes.filter((a) => !sameId(a.id, props.assetId)))
const names = computed(() => new Map(source.data.value.nodes.map((a) => [String(a.id), a.name])))
const candidates = computed(() => others.value.filter((a) => a.domain === props.domain && a.type === props.type))
const parent = computed(() => candidates.value.find((a) => a.code === props.attributes.parentCode))
const server = ref(''),
  query = ref(''),
  kind = ref('DEPENDS_ON')
watch(
  () => [props.draft?.revision, props.dirty],
  async (_, __, cleanup) => {
    let current = true
    cleanup(() => {
      current = false
    })
    server.value = ''
    if (!props.draft || props.dirty) return
    try {
      await api(`/modeling/workspace/${segment(props.draft.id)}/validate?revision=${props.draft.revision}`)
    } catch (e) {
      if (current) server.value = e instanceof ApiError ? String(e.payload.detail || e.message) : errorText(e)
    }
  },
  { immediate: true },
)
type Issue = { group: string; tip: string; field?: string; fix?: Data; target?: Asset }
const issues = computed(() => {
  const list: Issue[] = [],
    attrs = props.attributes
  if (!props.name.trim()) list.push({ group: '必填', tip: '填写资产名称', field: '名称' })
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(props.code.trim()))
    list.push({ group: '格式', tip: '编码以字母或数字开头，限 64 位，可含点、横线、下划线', field: '资产编码' })
  if (!attrs.owner) list.push({ group: '属性', tip: '请核对责任人', field: '责任人' })
  for (const f of props.fields)
    if (f.options && attrs[f.key] && !f.options.includes(String(attrs[f.key])))
      list.push({ group: '规范', tip: `${f.label} 应选择标准枚举值`, field: f.label })
  const expected = ({ VALUE_STREAM: 'L2', ACTIVITY: 'L3', TASK: 'L4' } as Record<string, string>)[String(attrs.processKind)]
  if (props.type === 'PROCESS' && expected && expected !== attrs.level)
    list.push({ group: '层级', tip: `流程类型对应 ${expected}`, fix: { level: expected } })
  if (props.domain === 'APPLICATION') {
    if (!String(attrs.boundary || '').trim()) list.push({ group: '边界', tip: '填写系统或模块职责边界', field: '职责边界' })
    const overlap = others.value.find(
      (a) =>
        a.domain === 'APPLICATION' && ((attrs.boundary && attrs.boundary === a.attributes.boundary) || a.name === props.name.trim()),
    )
    if (overlap) list.push({ group: '边界', tip: `与 ${overlap.code} 同名或职责重叠，请核对`, field: '职责边界' })
    if (attrs.category === '外部系统' && attrs.applicationLayer !== '外联应用')
      list.push({ group: '分层', tip: '外部系统建议归入外联应用', fix: { applicationLayer: '外联应用' } })
  }
  if (source.data.value.nodes.length) {
    if (attrs.parentCode && !others.value.some((a) => a.domain === props.domain && a.code === attrs.parentCode))
      list.push({ group: '层级', tip: '上级编码不存在、跨域或指向自身', field: '上级' })
    if (parent.value && !props.relations.some((r) => r.type === 'PART_OF'))
      list.push({ group: '关联', tip: `补充上级关系 → ${parent.value.name}`, target: parent.value })
    const byId = new Map(others.value.map((a) => [String(a.id), a]))
    for (const r of props.relations) {
      const a = byId.get(String(r.targetId))
      if (!a || (r.type === 'PART_OF' && a.domain !== props.domain))
        list.push({ group: '关联', tip: `核对失效或跨域归属 ${a?.name || r.targetId}`, field: '目标资产' })
      if (
        models.value.length &&
        !models.value.some((m) => Array.isArray(m.data?.relationshipTypes) && m.data.relationshipTypes.includes(r.type))
      )
        list.push({ group: '元模型', tip: `${r.type} 未列入匹配的元模型，请核对关系类型`, field: '关系类型' })
    }
  }
  if (props.diagramError) list.push({ group: '图形', tip: props.diagramError })
  if (server.value) list.push({ group: '服务端', tip: server.value })
  return list
})
function fix(i: Issue) {
  if (i.fix) emit('patch', i.fix)
  else if (i.target) emit('bind', i.target, 'PART_OF')
  else {
    const node = i.field
      ? Array.from(document.querySelectorAll('.draft-grid label'))
          .find((el) => el.textContent?.trim().startsWith(i.field!))
          ?.querySelector<HTMLElement>('input,textarea,select')
      : document.querySelector<HTMLElement>('.draft-grid + section')
    node?.scrollIntoView({ block: 'center' })
    node?.focus()
  }
}
const alert = ref('')
watch(
  () => issues.value.map((i) => i.tip).join('|'),
  (_, __, cleanup) => {
    alert.value = ''
    if (!props.dirty || !issues.value.length) return
    const show = setTimeout(() => {
        alert.value = issues.value[0]?.tip || ''
      }, 450),
      hide = setTimeout(() => (alert.value = ''), 5000)
    cleanup(() => {
      clearTimeout(show)
      clearTimeout(hide)
    })
  },
)
const resources = computed(() =>
  others.value
    .filter((a) => matches([a.code, a.name, label(a.type)], query.value) && (query.value || a.domain === 'TECHNOLOGY'))
    .slice(0, 20),
)
function bind(id: string) {
  const item = resources.value.find((a) => sameId(id, a.id))
  if (
    item &&
    !props.disabled &&
    !item.attributes.prohibited &&
    !item.attributes.banReason &&
    !['禁用', '禁止', 'BANNED', 'PROHIBITED'].includes(String(item.attributes.complianceLevel))
  )
    emit('bind', item, kind.value)
}
</script>
<template>
  <p v-if="source.error.value || schemas.error.value" role="alert">{{ source.error.value || schemas.error.value }}</p>
  <p v-for="m in models" :key="m.id">元模型 {{ m.name }} · {{ m.data?.modelVersion }} · {{ m.data?.schemaRef }}</p>
  <details :open="!!issues.length">
    <summary>规范校验 · {{ issues.length }} 项待核对</summary>
    <div v-for="(i, index) in issues" :key="index" class="feedback danger">
      <span>{{ i.group }} · {{ i.tip }}</span
      ><button class="link" :disabled="disabled" @click="fix(i)">{{ i.fix || i.target ? '应用建议' : '定位修正' }}</button>
    </div>
  </details>
  <div v-if="alert" role="alert" class="notice" @click="alert = ''">{{ alert }}</div>
  <div v-if="relations.length" class="branches" aria-label="草稿关系预览">
    <strong>{{ name || code }}</strong>
    <div>
      <div v-for="(r, i) in relations" :key="i" class="branch">
        <span>— {{ label(r.type) }} →</span> {{ names.get(String(r.targetId)) || r.targetId }}
      </div>
    </div>
  </div>
  <details>
    <summary>拖拽关联与资源绑定</summary>
    <input v-model="query" placeholder="搜索资产名称或编号" aria-label="关联资产检索" /><ModelSelect
      variant="field"
      :model-value="kind"
      :options="relationKindOptions"
      aria-label="绑定类型"
      @update:model-value="kind = String($event)"
    />
    <div class="resources">
      <button
        v-for="a in resources"
        :key="a.id"
        class="button"
        draggable="true"
        :disabled="
          disabled ||
          !!a.attributes.prohibited ||
          !!a.attributes.banReason ||
          ['禁用', '禁止', 'BANNED', 'PROHIBITED'].includes(String(a.attributes.complianceLevel))
        "
        @dragstart="$event.dataTransfer?.setData('text/plain', String(a.id))"
        @click="bind(String(a.id))"
      >
        {{ a.name }}
      </button>
    </div>
    <div class="drop" @dragover.prevent @drop.prevent="bind($event.dataTransfer?.getData('text/plain') || '')">
      {{ name || '当前草稿' }} → {{ label(kind) }} → 拖入目标或点击资源
    </div>
  </details>
</template>
<style scoped>
.branches {
  display: grid;
  grid-template-columns: minmax(60px, 1fr) 2fr;
  align-items: center;
  max-height: 180px;
  overflow: auto;
  overflow-wrap: anywhere;
}
.branches strong,
.branch {
  padding: 8px;
  border: 1px solid var(--line);
  border-radius: 6px;
}
.branch span {
  color: var(--action);
}
.notice {
  position: fixed;
  right: 24px;
  bottom: 24px;
  max-width: min(420px, 85vw);
  background: white;
  border-left: 4px solid var(--action);
  padding: 16px;
  box-shadow: 0 4px 20px #0002;
  z-index: 100;
}
.resources {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  max-height: 160px;
  overflow: auto;
}
.drop {
  padding: 16px;
  border: 1px dashed var(--action);
}
summary {
  cursor: pointer;
  margin: 10px 0;
}
</style>
