<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText, isData, segment, type Asset, type Draft } from './api'
import { label } from './ui'
import {
  loadProductStructure,
  productStructureCatalog,
  productStructureError,
  productStructureLoading,
} from './productStructureModel'
import type { ProductCondition, ProductConditionConfig } from './productStructureTypes'

interface ConfigState {
  enabled: boolean
  value: string
  override: boolean
  required: boolean
  source: string
  remark: string
}

const props = withDefaults(defineProps<{
  modelValue: boolean
  product?: Asset | null
  baselineId?: string
}>(), {
  product: null,
  baselineId: '',
})
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
const visible = computed({ get: () => props.modelValue, set: (value: boolean) => emit('update:modelValue', value) })

const selectedComponents = ref<string[]>([])
const selectedInfos = ref<string[]>([])
const configs = ref<Record<string, ConfigState>>({})
const componentSearch = ref('')
const infoSearch = ref('')
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref<Draft | null>(null)
const catalog = computed(() => productStructureCatalog.value)

function emptyConfig(): ConfigState {
  return { enabled: false, value: '', override: false, required: false, source: 'manual', remark: '' }
}

function configOf(condition: ProductCondition): ConfigState {
  return configs.value[condition.id] || emptyConfig()
}

function prepareConfigs(rawConfigs: Record<string, ProductConditionConfig>) {
  const next: Record<string, ConfigState> = {}
  for (const condition of productStructureCatalog.value.conditions) {
    const raw = rawConfigs[condition.id]
    next[condition.id] = raw ? {
      enabled: true,
      value: String(raw.value ?? ''),
      override: Boolean(raw.override),
      required: Boolean(raw.required),
      source: String(raw.source ?? 'manual'),
      remark: String(raw.remark ?? ''),
    } : emptyConfig()
  }
  configs.value = next
}

async function prepare() {
  if (!props.product) return
  loading.value = true
  error.value = ''
  success.value = null
  componentSearch.value = ''
  infoSearch.value = ''
  try {
    await loadProductStructure(props.baselineId || undefined, true)
    const current = productStructureCatalog.value
    selectedComponents.value = [...(current.productComponents[props.product.code] || [])]
    selectedInfos.value = [...(current.productInfos[props.product.code] || [])]
    prepareConfigs(current.configurations[props.product.code] || {})
  } catch (failure) {
    error.value = errorText(failure)
  } finally {
    loading.value = false
  }
}

watch(() => [props.modelValue, props.product?.id], ([open]) => {
  if (open) void prepare()
})

const filteredComponents = computed(() => {
  const needle = componentSearch.value.trim().toLowerCase()
  return catalog.value.components.filter((item) => !needle
    || `${item.name} ${item.code} ${item.purpose}`.toLowerCase().includes(needle))
})

const filteredInfos = computed(() => {
  const needle = infoSearch.value.trim().toLowerCase()
  return catalog.value.infos.filter((item) => !needle
    || `${item.name} ${item.type} ${item.purpose}`.toLowerCase().includes(needle))
})

const selectedComponentCount = computed(() => selectedComponents.value.length)

const conditionGroups = computed(() => selectedComponents.value.map((componentId) => {
  const component = catalog.value.components.find((item) => item.id === componentId)
  const conditionIds = catalog.value.componentConditions[componentId] || []
  const conditions = conditionIds
    .map((id) => catalog.value.conditions.find((item) => item.id === id))
    .filter((item): item is ProductCondition => !!item)
  return { component, conditions }
}).filter((group) => group.component))

const allowedConditionIds = computed(() => new Set(conditionGroups.value.flatMap((group) => group.conditions.map((item) => item.id))))

const taintedConfigs = computed(() => Object.entries(configs.value)
  .filter(([id, config]) => config.enabled && !allowedConditionIds.value.has(id)).map(([id]) => id))

watch(selectedComponents, () => {
  const allowed = allowedConditionIds.value
  for (const [id, config] of Object.entries(configs.value)) {
    if (config.enabled && !allowed.has(id)) config.enabled = false
  }
}, { deep: true })

function toggleEnabled(id: string) {
  const state = configs.value[id] || (configs.value[id] = emptyConfig())
  state.enabled = !state.enabled
}

function updateConfig(id: string, key: keyof ConfigState, value: string | boolean) {
  const state = configs.value[id] || (configs.value[id] = emptyConfig())
  ;(state as unknown as Record<string, string | boolean>)[key] = value
}

async function save() {
  if (!props.product || busy.value || success.value) return
  if (taintedConfigs.value.length) {
    error.value = '存在已配置但不属于当前已选组件或组件条件已移除的条件，请取消这些配置后再保存。'
    return
  }
  busy.value = true
  error.value = ''
  try {
    const working = await api<{ draft: Draft; created: boolean }>(
      `/modeling/assets/${segment(props.product.id)}/working-draft`,
      { method: 'POST', body: {}, timeout: 60000 },
    )
    const conditions = Object.entries(configs.value)
      .filter(([id, config]) => config.enabled && allowedConditionIds.value.has(id))
      .map(([conditionId, config]) => ({
        conditionId,
        value: config.value,
        override: config.override,
        required: config.required,
        source: config.source || 'manual',
        remark: config.remark || null,
      }))
    const updated = await api<Draft>(`/modeling/drafts/${segment(working.draft.id)}/product-composition`, {
      method: 'PUT',
      body: {
        revision: working.draft.revision,
        componentIds: selectedComponents.value,
        infoIds: selectedInfos.value,
        conditions,
      },
      timeout: 60000,
    })
    success.value = updated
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
  <el-drawer v-model="visible" :title="`配置产品结构${product ? ' · ' + product.name : ''}`" size="min(820px, 96vw)" class="product-composition-drawer" :close-on-click-modal="!busy">
    <div class="pcd">
      <div v-if="success" class="pcd-success" role="status">
        <strong>产品结构已保存到草稿</strong>
        <p>草稿修订 {{ success.revision }}。提交评审并发布后，组件、产品信息与条件配置才会进入当前基线。</p>
        <div class="pcd-actions">
          <RouterLink class="button primary" :to="{ path: '/modeling', query: { draft: success.id } }">打开草稿</RouterLink>
          <button type="button" class="button" @click="close">关闭</button>
        </div>
      </div>
      <template v-else>
        <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
        <p v-else-if="productStructureError" class="inline-error" role="alert">{{ productStructureError }}</p>
        <div v-if="loading || productStructureLoading" class="pcd-loading" role="status">正在读取产品结构…</div>
        <template v-else>
          <header class="pcd-head">
            <p>选择该产品使用的组件、信息定义，并为组件下的条件填写实例配置。保存后进入产品草稿，发布后生效。</p>
            <span>已选 {{ selectedComponentCount }} 个组件 · {{ selectedInfos.length }} 项信息 · {{ Object.values(configs).filter((item) => item.enabled).length }} 个条件</span>
          </header>

          <section class="pcd-section">
            <header><div><strong>使用组件</strong><small>组件决定产品可使用哪些条件。</small></div><input v-model="componentSearch" type="search" placeholder="搜索组件" aria-label="搜索产品组件" /></header>
            <div class="pcd-check-grid pcd-component-list">
              <label v-for="item in filteredComponents" :key="item.id" class="pcd-check">
                <input v-model="selectedComponents" type="checkbox" :value="item.id" />
                <span><strong>{{ item.name }}</strong><small>{{ item.code }} · {{ label(item.status) }}</small></span>
              </label>
              <p v-if="!filteredComponents.length" class="pcd-empty">当前基线没有匹配的产品组件。</p>
            </div>
          </section>

          <section v-if="selectedComponents.length" class="pcd-section pcd-conditions">
            <header><div><strong>组件条件与实例配置</strong><small>只显示已选组件包含的产品条件；勾选并填写需要配置的条件。</small></div></header>
            <div v-for="group in conditionGroups" :key="group.component!.id" class="pcd-condition-group">
              <h4>{{ group.component!.name }} <span>{{ group.conditions.length }} 个条件</span></h4>
              <p v-if="!group.conditions.length" class="pcd-empty">该组件尚未关联产品条件。</p>
              <div v-for="condition in group.conditions" :key="condition.id" class="pcd-condition-card" :class="{ active: configOf(condition).enabled }">
                <label class="pcd-condition-title">
                  <input type="checkbox" :checked="configOf(condition).enabled" @change="toggleEnabled(condition.id)" />
                  <span><strong>{{ condition.name }}</strong><small>{{ condition.valueType || '条件' }} · {{ condition.mandatory === 'Y' ? '强制协商' : '非强制协商' }} · {{ condition.rule || condition.definition }}</small></span>
                </label>
                <div v-if="configOf(condition).enabled" class="pcd-config-grid">
                  <label class="field">配置值<input :value="configOf(condition).value" placeholder="填写条件值或选项" @input="updateConfig(condition.id, 'value', ($event.target as HTMLInputElement).value)" /></label>
                  <label class="field">来源<input :value="configOf(condition).source" placeholder="manual" @input="updateConfig(condition.id, 'source', ($event.target as HTMLInputElement).value)" /></label>
                  <label class="field">备注<input :value="configOf(condition).remark" placeholder="可选" @input="updateConfig(condition.id, 'remark', ($event.target as HTMLInputElement).value)" /></label>
                  <div class="pcd-flags">
                    <label><input type="checkbox" :checked="configOf(condition).required" @change="updateConfig(condition.id, 'required', ($event.target as HTMLInputElement).checked)" />必填</label>
                    <label><input type="checkbox" :checked="configOf(condition).override" @change="updateConfig(condition.id, 'override', ($event.target as HTMLInputElement).checked)" />覆盖默认值</label>
                  </div>
                </div>
              </div>
            </div>
            <p v-if="taintedConfigs.length" class="pcd-warning" role="alert">有 {{ taintedConfigs.length }} 个已配置条件不在当前已选组件下，请取消其配置后再保存。</p>
          </section>

          <section class="pcd-section">
            <header><div><strong>产品信息定义</strong><small>选择产品需要承载的属性或关系信息。</small></div><input v-model="infoSearch" type="search" placeholder="搜索信息定义" aria-label="搜索产品信息定义" /></header>
            <div class="pcd-check-grid pcd-info-list">
              <label v-for="item in filteredInfos" :key="item.id" class="pcd-check">
                <input v-model="selectedInfos" type="checkbox" :value="item.id" />
                <span><strong>{{ item.name }}</strong><small>{{ item.type }} · {{ item.valueType || '定义' }}</small></span>
              </label>
              <p v-if="!filteredInfos.length" class="pcd-empty">当前基线没有匹配的产品信息定义。</p>
            </div>
          </section>
        </template>
        <div class="pcd-actions">
          <button type="button" class="button" :disabled="busy" @click="close">取消</button>
          <button type="button" class="button primary" :disabled="busy || loading" @click="save">{{ busy ? '保存中…' : '保存到产品草稿' }}</button>
        </div>
      </template>
    </div>
  </el-drawer>
</template>

<style scoped>
.pcd { display: grid; gap: 14px; padding-bottom: 18px; }
.pcd-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 14px; flex-wrap: wrap; padding: 12px 14px; border: 1px solid #e0e8f0; border-radius: 9px; background: #f8fbfe; }
.pcd-head p { margin: 0; color: #62778b; font-size: 12px; line-height: 1.7; max-width: 520px; }
.pcd-head span { color: #4f6b85; font-size: 12px; font-weight: 600; white-space: nowrap; }
.pcd-loading { padding: 22px; color: #8192a4; font-size: 12px; text-align: center; }
.pcd-section { display: grid; gap: 9px; min-width: 0; }
.pcd-section > header { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; }
.pcd-section > header > div { display: grid; gap: 2px; }
.pcd-section > header strong { color: #30485f; font-size: 13px; }
.pcd-section > header small { color: #8594a5; font-size: 11px; }
.pcd-section > header input { width: min(260px, 100%); padding: 7px 9px; border: 1px solid #d7e2ec; border-radius: 7px; background: #fff; font: inherit; font-size: 12px; }
.pcd-check-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 6px; }
.pcd-component-list, .pcd-info-list { max-height: 215px; overflow: auto; padding-right: 3px; }
.pcd-check { display: flex; align-items: flex-start; gap: 7px; padding: 8px 9px; border: 1px solid #e5ecf3; border-radius: 7px; background: #fff; cursor: pointer; }
.pcd-check input { margin-top: 2px; accent-color: var(--action); }
.pcd-check span { display: grid; gap: 2px; min-width: 0; }
.pcd-check strong { color: #344c63; font-size: 12px; font-weight: 600; }
.pcd-check small { color: #8998a8; font-size: 10.5px; }
.pcd-conditions { padding: 12px; border: 1px solid #e2eaf2; border-radius: 9px; background: #fbfdff; }
.pcd-condition-group { display: grid; gap: 6px; }
.pcd-condition-group h4 { margin: 7px 0 1px; color: #334e66; font-size: 12.5px; }
.pcd-condition-group h4 span { margin-left: 6px; color: #8c9aa9; font-size: 10.5px; font-weight: 400; }
.pcd-condition-card { display: grid; gap: 8px; padding: 9px 10px; border: 1px solid #e6edf4; border-radius: 8px; background: #fff; }
.pcd-condition-card.active { border-color: #bcd4e8; background: #f8fbfe; }
.pcd-condition-title { display: flex; align-items: flex-start; gap: 8px; cursor: pointer; }
.pcd-condition-title input { margin-top: 2px; accent-color: var(--action); }
.pcd-condition-title span { display: grid; gap: 2px; }
.pcd-condition-title strong { color: #344c63; font-size: 12px; }
.pcd-condition-title small { color: #8a98a7; font-size: 10.5px; line-height: 1.55; }
.pcd-config-grid { display: grid; grid-template-columns: minmax(0, 1.1fr) minmax(0, .8fr) minmax(0, 1fr) auto; gap: 8px; align-items: end; }
.pcd-config-grid .field { display: grid; gap: 4px; color: #60758a; font-size: 10.5px; }
.pcd-config-grid input[type='text'], .pcd-config-grid input:not([type]) { padding: 6px 8px; border: 1px solid #d6e1ec; border-radius: 6px; font: inherit; font-size: 11.5px; }
.pcd-flags { display: flex; gap: 10px; align-items: center; white-space: nowrap; color: #667b90; font-size: 11px; }
.pcd-flags input { accent-color: var(--action); }
.pcd-empty { margin: 0; padding: 8px; color: #8e9cab; font-size: 11.5px; }
.pcd-warning { margin: 0; padding: 7px 9px; border-radius: 6px; background: #fff4ee; color: #a14e2f; font-size: 11.5px; }
.pcd-success { display: grid; gap: 9px; padding: 16px; border: 1px solid #c9e2d2; border-radius: 10px; background: #f5fbf7; }
.pcd-success strong { color: #286b44; font-size: 14px; }
.pcd-success p { margin: 0; color: #567562; font-size: 12px; line-height: 1.65; }
.pcd-actions { display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap; padding-top: 2px; }
@media (max-width: 720px) { .pcd-check-grid, .pcd-config-grid { grid-template-columns: minmax(0, 1fr); } .pcd-flags { padding-bottom: 4px; } }
</style>
