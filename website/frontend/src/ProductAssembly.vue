<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowLeft, Layers, Plus, RefreshCw, Search } from 'lucide-vue-next'
import type { Asset } from './api'
import {
  buildProductStructureModel,
  componentById,
  conditionById,
  infoById,
  loadProductStructure,
  productStructureCatalog,
  productStructureError,
  productStructureLoading,
  type ProductStructureSelection,
} from './productStructureModel'
import type { AssemblyTabKey, ProductComponent, ProductCondition, ProductInfoDefinition } from './productStructureTypes'
import Pagination from './Pagination.vue'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
import ProductStructureEditDrawer from './ProductStructureEditDrawer.vue'
import ProductStructureDetailContent from './ProductStructureDetailContent.vue'
import ProductStructureList, { type StructureListRow } from './ProductStructureList.vue'

const props = withDefaults(defineProps<{ products: Asset[]; editable?: boolean; baselineId?: string }>(), {
  editable: false,
  baselineId: '',
})
const emit = defineEmits<{ 'open-product': [code: string] }>()
const model = computed(() => buildProductStructureModel(props.products))
const catalog = computed(() => productStructureCatalog.value)
const components = computed(() => catalog.value.components)
const conditions = computed(() => catalog.value.conditions)
const infos = computed(() => catalog.value.infos)

const tabDefs: { key: AssemblyTabKey; label: string; description: string }[] = [
  { key: 'components', label: '产品组件', description: '可复用产品组件清单，查看组件定义与适用范围。' },
  { key: 'conditions', label: '产品条件', description: '组件级产品条件清单，查看条件定义、业务规则与适用范围。' },
  { key: 'infos', label: '产品属性与关系', description: '产品属性与关系信息定义，查看定义、规则与适用范围。' },
]

const tab = ref<AssemblyTabKey>('components')
const query = ref('')
const componentFilter = ref('')
const kindFilter = ref('')
const infoTypeFilter = ref('')
const page = ref(1)
const pageSize = ref(20)
const detailSelection = ref<ProductStructureSelection | null>(null)
const editorOpen = ref(false)
const editorKind = ref<ProductStructureSelection['kind']>('component')
const editorAsset = ref<ProductComponent | ProductCondition | ProductInfoDefinition | null>(null)
type StructureKind = ProductStructureSelection['kind']

const tabCounts = computed<Record<AssemblyTabKey, number>>(() => ({
  components: components.value.length,
  conditions: conditions.value.length,
  infos: infos.value.length,
}))

const currentTab = computed(() => tabDefs.find((item) => item.key === tab.value) || tabDefs[0])
const detailKey = computed(() =>
  detailSelection.value
    ? `detail:${detailSelection.value.kind}:${detailSelection.value.id}:${detailSelection.value.productCode || ''}`
    : 'none',
)

function plain(value: string): string {
  if (!value) return ''
  return value.replace(/^(?:\d+|[YNPAS])-/, '')
}

function hit(needle: string, ...fields: (string | undefined)[]): boolean {
  const q = needle.trim().toLowerCase()
  if (!q) return true
  return fields.join(' ').toLowerCase().includes(q)
}

const componentOptions = computed(() => components.value)
const conditionTypeOptions = computed(() => [...new Set(conditions.value.map((item) => item.valueType).filter(Boolean))])
const componentSelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '全部产品组件' },
  ...componentOptions.value.map((item) => ({ value: item.id, label: item.name })),
])
const kindSelectOptions = computed<ModelSelectOption[]>(() => [
  { value: '', label: '全部条件类型' },
  ...conditionTypeOptions.value.map((item) => ({ value: item, label: plain(item) })),
])
const infoTypeSelectOptions: ModelSelectOption[] = [
  { value: '', label: '全部信息类型' },
  { value: '产品属性', label: '产品属性' },
  { value: '关系信息', label: '关系信息' },
]

const filteredComponents = computed(() =>
  components.value.filter((item) =>
    hit(query.value, item.name, item.purpose, item.definition, item.scope, item.remarks),
  ),
)
const filteredConditions = computed(() =>
  conditions.value.filter((item) => {
    if (componentFilter.value && item.componentId !== componentFilter.value) return false
    if (kindFilter.value && item.valueType !== kindFilter.value) return false
    return hit(query.value, item.name, item.component, item.purpose, item.definition, item.scope, item.rule, item.remarks)
  }),
)
const filteredInfos = computed(() =>
  infos.value.filter((item) => {
    if (infoTypeFilter.value && item.type !== infoTypeFilter.value) return false
    return hit(query.value, item.name, item.type, item.purpose, item.definition, item.scope, item.rule, item.remarks)
  }),
)

const filteredRows = computed<StructureListRow[]>(() => {
  if (tab.value === 'components') {
    return filteredComponents.value.map((item) => ({
      id: item.id,
      name: item.name,
      purpose: item.purpose,
      definition: item.definition,
      scope: item.scope,
    }))
  }
  if (tab.value === 'conditions') {
    return filteredConditions.value.map((item) => ({
      id: item.id,
      name: item.name,
      meta: [`所属组件：${item.component}`, `条件类型：${plain(item.valueType) || '—'}`],
      purpose: item.purpose,
      definition: item.definition,
      scope: item.scope,
    }))
  }
  return filteredInfos.value.map((item) => ({
    id: item.id,
    name: item.name,
    meta: [item.type],
    purpose: item.purpose,
    definition: item.definition,
    scope: item.scope,
  }))
})
const pagedRows = computed(() => filteredRows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
const listFiltersActive = computed(
  () =>
    !!query.value ||
    (tab.value === 'conditions' && (!!componentFilter.value || !!kindFilter.value)) ||
    (tab.value === 'infos' && !!infoTypeFilter.value),
)
const searchPlaceholder = computed(() => {
  if (tab.value === 'components') return '搜索组件'
  if (tab.value === 'conditions') return '搜索条件'
  return '搜索属性或关系'
})
const emptyText = computed(() => {
  if (tab.value === 'components') return '没有符合条件的组件，请调整检索条件。'
  if (tab.value === 'conditions') return '没有符合条件的产品条件，请调整检索条件。'
  return '没有符合条件的产品属性或关系信息，请调整检索条件。'
})

watch([query, componentFilter, kindFilter, infoTypeFilter], () => {
  page.value = 1
})
watch(tab, () => {
  page.value = 1
})

function clearListFilters() {
  query.value = ''
  componentFilter.value = ''
  kindFilter.value = ''
  infoTypeFilter.value = ''
  page.value = 1
}

function switchTab(next: AssemblyTabKey) {
  if (tab.value === next && !detailSelection.value) return
  tab.value = next
  detailSelection.value = null
  clearListFilters()
}

function tabForKind(kind: ProductStructureSelection['kind']): AssemblyTabKey {
  return kind === 'condition' ? 'conditions' : kind === 'info' ? 'infos' : 'components'
}

function openDetail(kind: ProductStructureSelection['kind'], id: string, productCode?: string) {
  tab.value = tabForKind(kind)
  detailSelection.value = { kind, id, ...(productCode ? { productCode } : {}) }
  clearListFilters()
}

function slotKind(nextTab: AssemblyTabKey): StructureKind {
  return nextTab === 'conditions' ? 'condition' : nextTab === 'infos' ? 'info' : 'component'
}

function slotLabel(kind: StructureKind) {
  return kind === 'component' ? '产品组件' : kind === 'condition' ? '产品条件' : '产品信息定义'
}

function createStructureItem() {
  editorKind.value = slotKind(tab.value)
  editorAsset.value = null
  editorOpen.value = true
}

function editCurrent() {
  if (!detailSelection.value) return
  editorKind.value = detailSelection.value.kind
  editorAsset.value = detailSelection.value.kind === 'component'
    ? componentById(detailSelection.value.id) || null
    : detailSelection.value.kind === 'condition'
      ? conditionById(detailSelection.value.id) || null
      : infoById(detailSelection.value.id) || null
  editorOpen.value = true
}

async function refreshStructure() {
  try {
    await loadProductStructure(props.baselineId || undefined, true)
  } catch {
    /* error is exposed by productStructureError */
  }
}

function selectRow(row: StructureListRow) {
  const kind = tab.value === 'components' ? 'component' : tab.value === 'conditions' ? 'condition' : 'info'
  openDetail(kind, row.id)
}

function updateDetailSelection(selection: ProductStructureSelection) {
  detailSelection.value = selection
  tab.value = tabForKind(selection.kind)
}

function backToList() {
  detailSelection.value = null
}

function openProductPage(code: string) {
  emit('open-product', code)
}

function focus(nextTab: AssemblyTabKey, selection?: ProductStructureSelection) {
  tab.value = nextTab
  detailSelection.value = selection || null
  clearListFilters()
}

defineExpose({ focus })
</script>

<template>
  <section class="panel pa" aria-label="产品结构">
    <header class="pa-head">
      <div class="pa-head-main">
        <span class="pa-eyebrow"><Layers :size="13" aria-hidden="true" />产品模型 · 资产扩展</span>
        <h2>产品结构</h2>
        <p>以当前 EAM 基础产品资产为中心，集中展示产品组件、产品条件、产品属性与关系。</p>
      </div>
      <div class="pa-stats" aria-label="产品结构数据概览">
        <span><b>{{ model.products.length }}</b><small>当前产品</small></span>
        <span><b>{{ tabCounts.components }}</b><small>产品组件</small></span>
        <span><b>{{ tabCounts.conditions }}</b><small>产品条件</small></span>
        <span><b>{{ tabCounts.infos }}</b><small>属性与关系</small></span>
      </div>
    </header>
    <p v-if="productStructureError" class="inline-error pa-status" role="alert">{{ productStructureError }}</p>
    <p v-else-if="productStructureLoading" class="pa-status" role="status">正在读取当前基线的产品结构…</p>

    <nav class="pa-tabs" role="tablist" aria-label="产品结构视图">
      <button
        v-for="item in tabDefs"
        :key="item.key"
        type="button"
        role="tab"
        :aria-selected="tab === item.key"
        :aria-pressed="tab === item.key"
        @click="switchTab(item.key)"
      >
        {{ item.label }} <b>{{ tabCounts[item.key] }}</b>
      </button>
    </nav>

    <div class="pa-body">
      <Transition name="model-view-swap" mode="out-in">
        <div v-if="detailSelection" :key="detailKey" class="pa-state pa-detail-state">
          <div class="pa-detail-backrow">
            <button type="button" class="pa-page-back" @click="backToList">
              <ArrowLeft :size="14" aria-hidden="true" />返回{{ currentTab.label }}列表
            </button>
          </div>
          <ProductStructureDetailContent
            :selection="detailSelection"
            :products="products"
            page
            @update:selection="updateDetailSelection"
            @open-product="openProductPage"
          >
            <template #actions>
              <button v-if="editable" type="button" class="button pa-edit" @click="editCurrent">编辑</button>
            </template>
          </ProductStructureDetailContent>
        </div>
        <div v-else :key="`list:${tab}`" class="pa-state pa-list-state">
          <header class="pa-toolbar">
            <div>
              <h3>{{ currentTab.label }}</h3>
              <p>{{ currentTab.description }}</p>
            </div>
            <div class="pa-toolbar-actions">
              <span class="pa-total">共 {{ filteredRows.length }} 条</span>
              <button type="button" class="button" :disabled="productStructureLoading" @click="refreshStructure"><RefreshCw :size="13" aria-hidden="true" />刷新</button>
              <button v-if="editable" type="button" class="button primary" @click="createStructureItem"><Plus :size="14" aria-hidden="true" />新建{{ slotLabel(slotKind(tab)) }}</button>
            </div>
          </header>

          <div class="pa-filters">
            <label class="pa-search">
              <Search :size="14" aria-hidden="true" />
              <input v-model.trim="query" type="search" :placeholder="searchPlaceholder" :aria-label="searchPlaceholder" />
            </label>
            <span v-if="tab === 'conditions'" class="pa-filter-select">
              <ModelSelect
                variant="field"
                :model-value="componentFilter"
                :options="componentSelectOptions"
                aria-label="按产品组件筛选"
                @update:model-value="componentFilter = String($event)"
              />
            </span>
            <span v-if="tab === 'conditions'" class="pa-filter-select">
              <ModelSelect
                variant="field"
                :model-value="kindFilter"
                :options="kindSelectOptions"
                aria-label="按条件类型筛选"
                @update:model-value="kindFilter = String($event)"
              />
            </span>
            <span v-if="tab === 'infos'" class="pa-filter-select">
              <ModelSelect
                variant="field"
                :model-value="infoTypeFilter"
                :options="infoTypeSelectOptions"
                aria-label="按信息类型筛选"
                @update:model-value="infoTypeFilter = String($event)"
              />
            </span>
            <button v-if="listFiltersActive" type="button" class="pa-clear" @click="clearListFilters">清除筛选</button>
          </div>

          <div class="simple-list-scroll pa-list-scroll">
            <ProductStructureList :rows="pagedRows" :measure-rows="filteredRows" :resize-key="`product-structure-${tab}`" :empty-text="emptyText" @select="selectRow" />
          </div>

          <Pagination
            v-if="filteredRows.length > pageSize"
            :page="page"
            :page-size="pageSize"
            :total="filteredRows.length"
            :sizes="[20, 50, 100]"
            @update:page="page = $event"
            @update:page-size="pageSize = $event; page = 1"
          />
        </div>
      </Transition>
    </div>
    <ProductStructureEditDrawer v-model="editorOpen" :kind="editorKind" :asset="editorAsset" />
  </section>
</template>

<style scoped>
.pa {
  min-width: 0;
  overflow: hidden;
  border: 1px solid #e4e9ef;
  border-radius: 10px;
  background: #fff;
  box-shadow: 0 1px 2px rgba(28, 44, 62, 0.03);
}
.pa-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px 24px;
  padding: 18px 22px 16px;
  border-bottom: 1px solid #edf1f5;
  background: linear-gradient(135deg, #fff8f7 0%, #fff 48%, #f8fafc 100%);
}
.pa-head-main { min-width: 0; max-width: 760px; }
.pa-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: #a3211b;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.06em;
}
.pa-head h2 { margin: 7px 0 0; color: #26394e; font-size: 22px; line-height: 1.35; }
.pa-head p { margin: 5px 0 0; color: #74869a; font-size: 12px; line-height: 1.75; }
.pa-stats { display: flex; flex-wrap: wrap; gap: 8px; }
.pa-stats span {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
  padding: 7px 10px;
  border: 1px solid #ebeef3;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.8);
  color: #75879a;
  font-size: 11px;
  white-space: nowrap;
}
.pa-stats b { color: #a1261f; font-size: 16px; line-height: 1.2; font-variant-numeric: tabular-nums; }
.pa-stats small { font-size: 11px; }
.pa-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 2px;
  padding: 0 14px;
  border-bottom: 1px solid #e9eef3;
  background: #fff;
}
.pa-tabs button {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 43px;
  padding: 8px 14px;
  border: 0;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: #687b8e;
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.pa-tabs button:hover { color: #a1261f; }
.pa-tabs button[aria-selected='true'] { border-bottom-color: #b00000; color: #9f1f19; }
.pa-tabs b {
  padding: 1px 7px;
  border-radius: 999px;
  background: #f1f4f7;
  color: #788a9c;
  font-size: 10.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.pa-tabs button[aria-selected='true'] b { background: #fff0ee; color: #a1261f; }
.pa-body { display: grid; gap: 12px; padding: 14px 18px 16px; min-width: 0; }
.pa-state { display: grid; gap: 12px; min-width: 0; }
.pa-detail-backrow { display: flex; padding: 0 2px; }
.pa-page-back {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0;
  border: 0;
  background: none;
  color: #8a6a45;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}
.pa-page-back:hover { color: var(--action); }
.pa-toolbar { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 8px 16px; }
.pa-toolbar-actions { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }
.pa-toolbar-actions .button { min-height: 30px; padding: 4px 10px; font-size: 12px; }
.pa-status { margin: 10px 22px 0; padding: 8px 10px; border: 1px solid #e3ebf3; border-radius: 7px; background: #f8fbfe; color: #6e8296; font-size: 12px; }
.pa-edit { min-height: 28px; padding: 3px 9px; font-size: 11.5px; }
.pa-toolbar h3 { margin: 0; color: #2e4054; font-size: 15px; line-height: 1.4; }
.pa-toolbar p { margin: 3px 0 0; color: #8291a2; font-size: 11.5px; line-height: 1.6; }
.pa-total { flex: none; color: #7b8b9d; font-size: 11.5px; line-height: 28px; }
.pa-filters { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.pa-filter-select { display: inline-flex; width: 190px; max-width: 100%; }
.pa-search {
  display: flex;
  align-items: center;
  flex: 0 1 340px;
  gap: 6px;
  min-width: 220px;
  padding: 0 10px;
  border: 1px solid #dce4ec;
  border-radius: 7px;
  background: #fff;
  color: #8c9bae;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}
.pa-search:focus-within { border-color: #d08c84; box-shadow: 0 0 0 2px rgba(176, 0, 0, 0.08); }
.pa-search input { flex: 1; min-width: 0; height: 34px; padding: 0; border: 0; outline: 0; background: transparent; color: #34485c; font: inherit; font-size: 12px; }
.pa-search input::placeholder { color: #9aa8b6; }
.pa-filters select {
  height: 34px;
  max-width: 200px;
  padding: 0 26px 0 10px;
  border: 1px solid #dce4ec;
  border-radius: 7px;
  background: #fff;
  color: #476077;
  font: inherit;
  font-size: 12px;
}
.pa-clear { padding: 2px 0; border: 0; background: none; color: #8b98a8; font: inherit; font-size: 12px; cursor: pointer; }
.pa-clear:hover { color: #a1261f; }
.pa-list-scroll { border: 0; }
@media (max-width: 760px) {
  .pa-head { padding: 15px 16px 14px; }
  .pa-body { padding: 12px 12px 14px; }
  .pa-stats { gap: 6px; }
  .pa-stats span { padding: 6px 8px; }
  .pa-search { flex-basis: 100%; }
}
</style>
