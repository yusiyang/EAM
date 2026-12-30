<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText, isData, segment, type Data, type Draft } from './api'
import { assetFields } from './fields'
import FieldEditor from './FieldEditor.vue'
import Operations from './Operations.vue'
import {
  productStructureCatalog,
  type ProductStructureSelection,
} from './productStructureModel'
import type {
  ProductComponent,
  ProductCondition,
  ProductInfoDefinition,
} from './productStructureTypes'

type StructureKind = ProductStructureSelection['kind']

const props = withDefaults(defineProps<{
  modelValue: boolean
  kind: StructureKind
  asset?: ProductComponent | ProductCondition | ProductInfoDefinition | null
}>(), {
  asset: null,
})
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; saved: [draft: Draft] }>()
const visible = computed({ get: () => props.modelValue, set: (value: boolean) => emit('update:modelValue', value) })

const code = ref('')
const name = ref('')
const form = ref<Data>({})
const selectedConditions = ref<string[]>([])
const originalConditions = ref<string[]>([])
const conditionSearch = ref('')
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref<Draft | null>(null)
const retireOpen = ref(false)

const kind = computed(() => props.kind)
const editing = computed(() => !!props.asset)
const title = computed(() => `${editing.value ? '编辑' : '新建'}${labelOf(kind.value)}`)
const assetType = computed(() => kind.value === 'component' ? 'PRODUCT_COMPONENT' : kind.value === 'condition' ? 'PRODUCT_CONDITION' : 'PRODUCT_INFO')
const fields = computed(() => assetFields('BUSINESS', assetType.value))
const catalog = computed(() => productStructureCatalog.value)
const conditions = computed(() => {
  const needle = conditionSearch.value.trim().toLowerCase()
  return catalog.value.conditions.filter((item) => !needle
    || `${item.name} ${item.component} ${item.purpose}`.toLowerCase().includes(needle))
})

function labelOf(kind: StructureKind) {
  return kind === 'component' ? '产品组件' : kind === 'condition' ? '产品条件' : '产品信息定义'
}

function initialForm(asset: ProductComponent | ProductCondition | ProductInfoDefinition | null): Data {
  const value: Data = {}
  for (const field of fields.value) {
    const current = asset ? (asset as unknown as Data)[field.key] : ''
    value[field.key] = current == null ? '' : current
  }
  if (!asset && kind.value === 'info') value.infoType = '产品属性'
  return value
}

function prepare() {
  error.value = ''
  success.value = null
  retireOpen.value = false
  conditionSearch.value = ''
  code.value = props.asset?.code || ''
  name.value = props.asset?.name || ''
  form.value = initialForm(props.asset || null)
  const current = props.asset && kind.value === 'component'
    ? [...(catalog.value.componentConditions[props.asset.id] || [])] : []
  selectedConditions.value = current
  originalConditions.value = [...current]
}

watch(() => [props.modelValue, props.kind, props.asset?.id], ([open]) => {
  if (open) prepare()
})

function toggleCondition(id: string) {
  const index = selectedConditions.value.indexOf(id)
  if (index >= 0) selectedConditions.value.splice(index, 1)
  else selectedConditions.value.push(id)
}

function changedAttributes() {
  const result: Data = {}
  const original = initialForm(props.asset || null)
  for (const field of fields.value) {
    if (JSON.stringify(form.value[field.key] ?? '') !== JSON.stringify(original[field.key] ?? '')) {
      result[field.key] = form.value[field.key] ?? ''
    }
  }
  return result
}

async function save() {
  if (busy.value || success.value) return
  const trimmedCode = code.value.trim().toUpperCase()
  const trimmedName = name.value.trim()
  if (!trimmedName) { error.value = '请填写名称。'; return }
  if (!editing.value && !/^[A-Z0-9][A-Z0-9._-]{0,63}$/.test(trimmedCode)) {
    error.value = '编码需为大写字母、数字、点、横线或下划线，且以字母或数字开头。'
    return
  }
  busy.value = true
  error.value = ''
  try {
    let saved: Draft
    if (editing.value && props.asset) {
      const working = await api<{ draft: Draft; created: boolean }>(
        `/modeling/assets/${segment(props.asset.id)}/working-draft`,
        { method: 'POST', body: {}, timeout: 60000 },
      )
      const draft = working.draft
      const attributes = { ...(isData(draft.attributes) ? draft.attributes : {}), ...changedAttributes() }
      saved = await api<Draft>(`/modeling/drafts/${segment(draft.id)}`, {
        method: 'PATCH',
        body: { revision: draft.revision, name: trimmedName, attributes },
        timeout: 60000,
      })
    } else {
      saved = await api<Draft>('/modeling/drafts', {
        method: 'POST',
        body: { domain: 'BUSINESS', type: assetType.value, code: trimmedCode, name: trimmedName, attributes: form.value },
        timeout: 60000,
      })
    }
    const conditionsChanged = kind.value === 'component'
      && (JSON.stringify([...selectedConditions.value].sort()) !== JSON.stringify([...originalConditions.value].sort()))
    if (kind.value === 'component' && (conditionsChanged || (!editing.value && selectedConditions.value.length))) {
      saved = await api<Draft>(`/modeling/drafts/${segment(saved.id)}/component-conditions`, {
        method: 'PUT',
        body: { revision: saved.revision, conditionIds: selectedConditions.value },
        timeout: 60000,
      })
    }
    success.value = saved
    emit('saved', saved)
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    busy.value = false
  }
}

function close() {
  visible.value = false
}
</script>

<template>
  <el-drawer v-model="visible" :title="title" size="min(680px, 95vw)" class="product-structure-editor" :close-on-click-modal="!busy">
    <div class="pse-body">
      <div v-if="success" class="pse-success" role="status">
        <strong>{{ labelOf(kind) }}已保存到草稿</strong>
        <p>草稿修订 {{ success.revision }}。提交评审并发布后，新的{{ labelOf(kind) }}才会进入当前基线并可供产品选择。</p>
        <div class="pse-actions">
          <RouterLink class="button primary" :to="{ path: '/modeling', query: { draft: success.id } }">打开草稿</RouterLink>
          <button type="button" class="button" @click="close">关闭</button>
        </div>
      </div>
      <template v-else>
        <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
        <div class="pse-fields">
          <label class="field">编码<input v-model.trim="code" :disabled="editing" maxlength="64" placeholder="如 PC-075" /></label>
          <label class="field">名称<input v-model.trim="name" maxlength="200" placeholder="填写名称" /></label>
        </div>
        <FieldEditor v-model="form" :fields="fields" />

        <section v-if="kind === 'component'" class="pse-conditions">
          <header>
            <div>
              <strong>包含的产品条件</strong>
              <span>已选 {{ selectedConditions.length }} 项</span>
            </div>
            <input v-model="conditionSearch" type="search" placeholder="搜索条件名称或所属组件" aria-label="搜索产品条件" />
          </header>
          <div class="pse-condition-list">
            <label v-for="item in conditions" :key="item.id" class="pse-condition" :class="{ selected: selectedConditions.includes(item.id) }">
              <input type="checkbox" :checked="selectedConditions.includes(item.id)" @change="toggleCondition(item.id)" />
              <span><strong>{{ item.name }}</strong><small>{{ item.component || '未归属组件' }} · {{ item.valueType || '条件' }}</small></span>
            </label>
            <p v-if="!conditions.length" class="muted">没有符合条件的已发布产品条件。可先新建条件并发布，再回到组件中关联。</p>
          </div>
        </section>

        <details v-if="editing && asset" class="pse-retire">
          <summary>申请退役</summary>
          <p class="pse-hint">仍被产品引用的组件或条件会被后端阻止退役，并返回引用校验结果。</p>
          <Operations collection="retirements" :context="{ assetId: asset.id }" />
        </details>

        <div class="pse-actions">
          <button type="button" class="button" :disabled="busy" @click="close">取消</button>
          <button type="button" class="button primary" :disabled="busy" @click="save">{{ busy ? '保存中…' : '保存到草稿' }}</button>
        </div>
      </template>
    </div>
  </el-drawer>
</template>

<style scoped>
.pse-body { display: grid; gap: 14px; padding-bottom: 16px; }
.pse-fields { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.4fr); gap: 10px; }
.pse-fields .field { display: grid; gap: 5px; color: #445d75; font-size: 12px; font-weight: 600; }
.pse-fields input { padding: 8px 10px; border: 1px solid #d5e0eb; border-radius: 7px; background: #fff; font: inherit; }
.pse-conditions { display: grid; gap: 8px; padding: 12px; border: 1px solid #e0e8f0; border-radius: 9px; background: #fbfdff; }
.pse-conditions header { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
.pse-conditions header > div { display: grid; gap: 2px; }
.pse-conditions header strong { color: #36516b; font-size: 12.5px; }
.pse-conditions header span { color: #8494a5; font-size: 11px; }
.pse-conditions header input { min-width: 200px; padding: 6px 9px; border: 1px solid #d5e0eb; border-radius: 7px; font: inherit; font-size: 12px; }
.pse-condition-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 5px; max-height: 260px; overflow: auto; padding-right: 3px; }
.pse-condition { display: flex; align-items: flex-start; gap: 7px; padding: 7px 8px; border: 1px solid #e5ecf3; border-radius: 7px; background: #fff; cursor: pointer; }
.pse-condition.selected { border-color: #bdd4e8; background: #f3f8fc; }
.pse-condition input { margin-top: 2px; accent-color: var(--action); }
.pse-condition span { display: grid; gap: 2px; min-width: 0; }
.pse-condition strong { color: #334b63; font-size: 12px; font-weight: 600; }
.pse-condition small { color: #8897a8; font-size: 10.5px; }
.pse-retire { padding: 10px 12px; border: 1px solid #f0dcdc; border-radius: 9px; background: #fffafa; }
.pse-retire summary { color: #96392f; font-size: 12.5px; font-weight: 600; cursor: pointer; }
.pse-retire[open] summary { margin-bottom: 8px; }
.pse-hint { margin: 0 0 8px; color: #927b7b; font-size: 11.5px; line-height: 1.65; }
.pse-success { display: grid; gap: 9px; padding: 16px; border: 1px solid #c9e2d2; border-radius: 10px; background: #f5fbf7; }
.pse-success strong { color: #286b44; font-size: 14px; }
.pse-success p { margin: 0; color: #567562; font-size: 12px; line-height: 1.65; }
.pse-actions { display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap; padding-top: 2px; }
@media (max-width: 620px) { .pse-fields, .pse-condition-list { grid-template-columns: minmax(0, 1fr); } }
</style>
