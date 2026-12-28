<script setup lang="ts">
import { computed } from 'vue'
import type { Asset } from './api'
import {
  COMPONENT_BY_ID,
  COMPONENT_BY_NAME,
  CONDITION_BY_ID,
  CONDITION_BY_NAME,
  INFO_BY_ID,
  buildProductStructureModel,
  productInfoFieldBindings,
  productInfoFieldLabels,
  productInfoTargetHint,
  type ProductStructureSelection,
} from './productStructureModel'
import {
  PRODUCT_STRUCTURE_SEED,
  type ProductComponent,
  type ProductCondition,
  type ProductInfoDefinition,
} from './data/productStructureSeed'

const props = defineProps<{
  selection: ProductStructureSelection | null
  products: Asset[]
  page?: boolean
}>()

const emit = defineEmits<{
  'update:selection': [selection: ProductStructureSelection]
  'open-product': [code: string]
}>()

interface DetailPair {
  label: string
  value: string
  wide?: boolean
}

const model = computed(() => buildProductStructureModel(props.products))
const detail = computed(() => props.selection)

function plain(value: string): string {
  if (!value) return ''
  return value.replace(/^(?:\d+|[YNPAS])-/, '')
}

function flagText(value: string): string {
  if (value === 'Y') return '强制协商'
  if (value === 'N') return '不强制协商'
  return plain(value) || '—'
}

const activeComponent = computed<ProductComponent | undefined>(() =>
  detail.value?.kind === 'component' ? COMPONENT_BY_ID.get(detail.value.id) : undefined,
)
const activeCondition = computed<ProductCondition | undefined>(() =>
  detail.value?.kind === 'condition' ? CONDITION_BY_ID.get(detail.value.id) : undefined,
)
const activeInfo = computed<ProductInfoDefinition | undefined>(() =>
  detail.value?.kind === 'info' ? INFO_BY_ID.get(detail.value.id) : undefined,
)
const detailProduct = computed<Asset | undefined>(() =>
  detail.value?.productCode ? model.value.productByCode.get(detail.value.productCode) : undefined,
)

const detailName = computed(
  () => activeComponent.value?.name || activeCondition.value?.name || activeInfo.value?.name || '',
)
const detailTypeLabel = computed(() => {
  if (activeComponent.value) return '产品组件'
  if (activeCondition.value) return `产品条件 · ${plain(activeCondition.value.valueType) || '条件'}`
  if (activeInfo.value) return activeInfo.value.type
  return ''
})
const detailPurpose = computed(
  () => activeComponent.value?.purpose || activeCondition.value?.purpose || activeInfo.value?.purpose || '',
)
const detailDefinition = computed(
  () =>
    activeComponent.value?.definition ||
    activeCondition.value?.definition ||
    activeInfo.value?.definition ||
    '',
)
const detailScope = computed(
  () => activeComponent.value?.scope || activeCondition.value?.scope || activeInfo.value?.scope || '',
)
const detailContext = computed(() => {
  const current = detailProduct.value ? ` · 当前产品：${detailProduct.value.name}` : ''
  if (activeComponent.value) {
    const conditions = PRODUCT_STRUCTURE_SEED.componentConditions[activeComponent.value.id]?.length || 0
    const products = model.value.componentProducts.get(activeComponent.value.id)?.length || 0
    return `${conditions} 个产品条件 · ${products} 项基础产品${current}`
  }
  if (activeCondition.value) return `所属组件：${activeCondition.value.component}${current}`
  if (activeInfo.value) {
    return `${model.value.infoProducts.get(activeInfo.value.id)?.length || 0} 项基础产品适用${current}`
  }
  return ''
})

const detailProducts = computed<Asset[]>(() => {
  if (activeComponent.value) return model.value.componentProducts.get(activeComponent.value.id) || []
  if (activeCondition.value) return model.value.componentProducts.get(activeCondition.value.componentId) || []
  if (activeInfo.value) return model.value.infoProducts.get(activeInfo.value.id) || []
  return []
})
const detailReferencedProducts = computed<Asset[]>(() => {
  if (!activeCondition.value) return []
  return model.value.conditionReferences.get(activeCondition.value.id) || []
})
const detailComponentConditions = computed<ProductCondition[]>(() => {
  if (!activeComponent.value) return []
  return (PRODUCT_STRUCTURE_SEED.componentConditions[activeComponent.value.id] || [])
    .map((id) => CONDITION_BY_ID.get(id))
    .filter((item): item is ProductCondition => !!item)
})
const detailInfoAndCondition = computed(() => activeCondition.value || activeInfo.value)
const detailFieldBindings = computed(() =>
  activeInfo.value && detailProduct.value
    ? productInfoFieldBindings(activeInfo.value, detailProduct.value)
    : [],
)
const detailFieldLabels = computed(() => (activeInfo.value ? productInfoFieldLabels(activeInfo.value) : []))
const detailRelationHint = computed(() => (activeInfo.value ? productInfoTargetHint(activeInfo.value) : ''))

const detailParameters = computed<DetailPair[]>(() => {
  const item = detailInfoAndCondition.value
  if (!item) return []
  return [
    { label: '强制协商', value: flagText(item.mandatory) },
    { label: '协商层级', value: plain(item.negotiation) || '—' },
    { label: activeInfo.value ? '矩阵结构' : '矩阵标识', value: plain(item.matrix) || '—' },
    { label: '条件前提', value: plain(item.role) || '—' },
    { label: '是否复选', value: plain(item.multi) || '—' },
    { label: activeInfo.value ? '取值类型' : '条件类型', value: plain(item.valueType) || '—' },
    { label: '度量单位', value: plain(item.unit) || '—' },
  ]
})
const detailRules = computed<DetailPair[]>(() => {
  if (activeComponent.value) {
    return [{ label: '备注', value: activeComponent.value.remarks || '—', wide: true }]
  }
  const item = detailInfoAndCondition.value
  if (!item) return []
  const range = [
    item.min ? `起始 ${item.min}` : '',
    item.step ? `步长 ${item.step}` : '',
    item.max ? `结束 ${item.max}` : '',
  ]
    .filter(Boolean)
    .join(' · ')
  return [
    { label: '业务规则', value: item.rule || '—', wide: true },
    { label: activeInfo.value ? '默认值' : '基本价格/默认值', value: item.defaultValue || '—' },
    { label: '单位', value: item.customUnit || '—' },
    { label: '取值范围', value: range || '—' },
    { label: '取值列举', value: item.enumeration || '—', wide: true },
    { label: '备注', value: item.remarks || '—', wide: true },
  ]
})
const detailSourceFields = computed<DetailPair[]>(() => {
  const item = detailInfoAndCondition.value
  if (!item) return []
  return [
    { label: '数据来源', value: item.dataSource },
    { label: '表名', value: item.tableName },
    { label: '字段名称', value: item.fieldName },
    { label: '字段代码', value: item.fieldCode },
    { label: '数据去向', value: item.destination },
  ].filter((item) => item.value)
})

function selectComponent(name: string, productCode?: string) {
  const item = COMPONENT_BY_NAME.get(name)
  if (item) emit('update:selection', { kind: 'component', id: item.id, ...(productCode ? { productCode } : {}) })
}

function selectCondition(name: string, productCode?: string) {
  const item = CONDITION_BY_NAME.get(name)
  if (item) emit('update:selection', { kind: 'condition', id: item.id, ...(productCode ? { productCode } : {}) })
}

function openProduct(code: string) {
  emit('open-product', code)
}
</script>

<template>
  <article v-if="activeComponent || activeCondition || activeInfo" class="pdc" :class="{ 'is-page': page }">
    <header class="pdc-head">
      <div class="pdc-top">
        <span class="pdc-kind">{{ detailTypeLabel }}</span>
        <div class="pdc-actions"><slot name="actions" /></div>
      </div>
      <h3>{{ detailName }}</h3>
      <p>{{ detailContext }}</p>
    </header>

    <div class="pdc-scroll">
      <div class="pdc-cards">
        <section class="pdc-card pdc-purpose">
          <span>业务目的</span>
          <p>{{ detailPurpose || '—' }}</p>
        </section>
        <section class="pdc-card">
          <span>业务定义</span>
          <p>{{ detailDefinition || '—' }}</p>
        </section>
        <section class="pdc-card">
          <span>适用范围</span>
          <p>{{ detailScope || '—' }}</p>
        </section>
      </div>

      <section v-if="detailParameters.length" class="pdc-section">
        <div class="pdc-section-head"><h4>参数与协商规则</h4></div>
        <div class="pdc-fields">
          <div v-for="item in detailParameters" :key="item.label" class="pdc-field">
            <span>{{ item.label }}</span>
            <b>{{ item.value }}</b>
          </div>
        </div>
      </section>

      <section v-if="detailRules.length" class="pdc-section">
        <div class="pdc-section-head"><h4>{{ activeComponent ? '备注' : '取值规则' }}</h4></div>
        <div class="pdc-fields">
          <div v-for="item in detailRules" :key="item.label" class="pdc-field" :class="{ 'is-wide': item.wide }">
            <span>{{ item.label }}</span>
            <b>{{ item.value }}</b>
          </div>
        </div>
      </section>

      <section v-if="activeInfo" class="pdc-section">
        <div class="pdc-section-head">
          <h4>关联现有产品模型</h4>
          <span v-if="detailProduct">{{ detailProduct.code }}</span>
        </div>
        <div v-if="detailFieldBindings.length" class="pdc-fields">
          <div v-for="item in detailFieldBindings" :key="item.label" class="pdc-field">
            <span>{{ item.label }} <em v-if="item.derived" class="pdc-derived">派生</em></span>
            <b>{{ item.value }}</b>
            <small>{{ item.source }}{{ item.hint ? ` · ${item.hint}` : '' }}</small>
          </div>
        </div>
        <p v-else-if="detailFieldLabels.length" class="pdc-binding-note">
          该属性已映射到现有产品字段：{{ detailFieldLabels.join('、') }}。打开具体基础产品可查看当前值。
        </p>
        <p v-if="detailRelationHint" class="pdc-binding-note">
          模型关联对象：{{ detailRelationHint }}。
        </p>
        <p
          v-if="!detailFieldBindings.length && !detailFieldLabels.length && !detailRelationHint"
          class="pdc-binding-note"
        >
          尚未直接关联现有产品字段，作为产品模型扩展定义使用。
        </p>
      </section>

      <section v-if="detailSourceFields.length" class="pdc-section">
        <div class="pdc-section-head"><h4>数据来源与去向</h4></div>
        <div class="pdc-fields">
          <div v-for="item in detailSourceFields" :key="item.label" class="pdc-field">
            <span>{{ item.label }}</span>
            <b>{{ item.value }}</b>
          </div>
        </div>
      </section>

      <section v-if="activeCondition" class="pdc-section">
        <div class="pdc-section-head">
          <h4>所属产品组件</h4>
          <span>1 个</span>
        </div>
        <button type="button" class="pdc-link-row" @click="selectComponent(activeCondition.component, detail?.productCode)">
          <span>{{ activeCondition.component }}</span>
          <small>查看组件所含条件</small>
        </button>
      </section>

      <section v-if="activeCondition && detailReferencedProducts.length" class="pdc-section">
        <div class="pdc-section-head">
          <h4>被基础产品实例化引用</h4>
          <span>{{ detailReferencedProducts.length }} 项</span>
        </div>
        <p class="pdc-binding-note">
          当前产品备注中直接引用了该条件定义。可回溯到对应基础产品查看实例化说明。
        </p>
        <div class="pdc-product-chips">
          <button
            v-for="item in detailReferencedProducts"
            :key="item.id"
            type="button"
            class="pdc-product-chip"
            :title="item.code"
            @click="openProduct(item.code)"
          >
            {{ item.name }}
          </button>
        </div>
      </section>

      <section v-if="activeComponent" class="pdc-section">
        <div class="pdc-section-head">
          <h4>包含的产品条件</h4>
          <span>{{ detailComponentConditions.length }} 条</span>
        </div>
        <div v-if="detailComponentConditions.length" class="pdc-link-grid">
          <button
            v-for="item in detailComponentConditions"
            :key="item.id"
            type="button"
            class="pdc-linked-item"
            @click="selectCondition(item.name, detail?.productCode)"
          >
            <strong>{{ item.name }}</strong>
            <small>{{ plain(item.valueType) || '条件' }} · {{ flagText(item.mandatory) }}</small>
          </button>
        </div>
        <p v-else class="pdc-empty">该组件暂未关联产品条件。</p>
      </section>

      <section class="pdc-section">
        <div class="pdc-section-head">
          <h4>适用基础产品</h4>
          <span>{{ detailProducts.length }} 项</span>
        </div>
        <div v-if="detailProducts.length" class="pdc-product-chips">
          <button
            v-for="item in detailProducts"
            :key="item.id"
            type="button"
            class="pdc-product-chip"
            :title="item.code"
            @click="openProduct(item.code)"
          >
            {{ item.name }}
          </button>
        </div>
        <p v-else class="pdc-empty">暂无适用基础产品。</p>
      </section>
    </div>
  </article>
</template>

<style scoped>
.pdc { display: flex; flex: 1; flex-direction: column; min-height: 0; background: #f4f7fa; color: #2f3f52; }
.pdc-head { position: relative; flex: none; overflow: hidden; padding: 18px 20px 17px; color: #fff; background: linear-gradient(135deg, #8d211c 0%, #b3342c 68%, #c24c3d 100%); }
.pdc-head::after { content: ''; position: absolute; right: -34px; top: -50px; width: 160px; height: 160px; border-radius: 50%; background: rgba(255, 255, 255, 0.1); pointer-events: none; }
.pdc-top { position: relative; z-index: 1; display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.pdc-kind { display: inline-flex; padding: 3px 8px; border: 1px solid rgba(255, 255, 255, 0.35); border-radius: 999px; background: rgba(255, 255, 255, 0.14); color: #fff; font-size: 11px; font-weight: 600; }
.pdc-actions { display: flex; align-items: center; gap: 8px; min-width: 0; }
.pdc-head h3 { position: relative; z-index: 1; margin: 10px 0 0; font-size: 22px; line-height: 1.4; overflow-wrap: anywhere; }
.pdc-head p { position: relative; z-index: 1; margin: 6px 0 0; color: rgba(255, 255, 255, 0.82); font-size: 12px; line-height: 1.6; }
.pdc-scroll { min-height: 0; overflow-y: auto; display: grid; gap: 12px; padding: 14px 16px 18px; }
.pdc-cards { display: grid; gap: 8px; }
.pdc-card { padding: 12px 14px; border: 1px solid #e3eaf1; border-radius: 8px; background: #fff; }
.pdc-purpose { border-left: 3px solid #b52a21; background: #fffdfc; }
.pdc-card > span { display: block; margin-bottom: 5px; color: #8a99aa; font-size: 10.5px; font-weight: 600; letter-spacing: 0.04em; }
.pdc-card p { margin: 0; color: #40566d; font-size: 12.5px; line-height: 1.85; overflow-wrap: anywhere; }
.pdc-section { padding: 12px 14px 14px; border: 1px solid #e3eaf1; border-radius: 8px; background: #fff; }
.pdc-section-head { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; margin-bottom: 9px; }
.pdc-section-head h4 { margin: 0; color: #33495f; font-size: 12.5px; line-height: 1.5; }
.pdc-section-head span { color: #91a0af; font-size: 10.5px; }
.pdc-fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 7px; }
.pdc-field { display: grid; gap: 3px; min-width: 0; padding: 8px 9px; border: 1px solid #edf1f5; border-radius: 6px; background: #fafcfd; }
.pdc-field.is-wide { grid-column: 1 / -1; }
.pdc-field span { color: #8b9aaa; font-size: 10.5px; }
.pdc-field b { color: #41576d; font-size: 11.5px; font-weight: 500; line-height: 1.65; overflow-wrap: anywhere; }
.pdc-field small { color: #93a0ae; font-size: 10px; line-height: 1.55; overflow-wrap: anywhere; }
.pdc-derived { display: inline-block; margin-left: 4px; padding: 0 4px; border: 1px solid #d8e6db; border-radius: 4px; background: #f1f7f2; color: #5a7f61; font-size: 9px; font-style: normal; line-height: 1.45; vertical-align: 1px; }
.pdc-binding-note { margin: 0; color: #718396; font-size: 11px; line-height: 1.75; }
.pdc-binding-note + .pdc-product-chips, .pdc-binding-note + .pdc-fields { margin-top: 9px; }
.pdc-link-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 7px; }
.pdc-linked-item { display: grid; gap: 4px; padding: 9px 10px; border: 1px solid #e3eaf1; border-radius: 7px; background: #fbfcfd; color: #40566d; font: inherit; text-align: left; cursor: pointer; }
.pdc-linked-item:hover { border-color: #d7a8a2; background: #fff8f7; }
.pdc-linked-item strong { font-size: 12px; font-weight: 600; line-height: 1.45; overflow-wrap: anywhere; }
.pdc-linked-item small { color: #8998a8; font-size: 10.5px; line-height: 1.4; }
.pdc-link-row { display: flex; align-items: baseline; justify-content: space-between; width: 100%; gap: 10px; padding: 9px 10px; border: 1px solid #e3eaf1; border-radius: 7px; background: #fbfcfd; color: #2e628c; font: inherit; text-align: left; cursor: pointer; }
.pdc-link-row:hover { border-color: #d7a8a2; background: #fff8f7; color: #a1261f; }
.pdc-link-row span { font-size: 12px; font-weight: 600; }
.pdc-link-row small { color: #8c9bab; font-size: 10.5px; white-space: nowrap; }
.pdc-product-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.pdc-product-chip { padding: 5px 9px; border: 1px solid #e1e8ef; border-radius: 6px; background: #fff; color: #50677d; font: inherit; font-size: 11.5px; line-height: 1.4; cursor: pointer; }
.pdc-product-chip:hover { border-color: #d7a8a2; background: #fff7f5; color: #a1261f; }
.pdc-empty { margin: 0; color: #8b9aaa; font-size: 11.5px; }
.pdc.is-page { display: block; background: transparent; }
.pdc.is-page .pdc-head { overflow: visible; padding: 14px 16px 13px; border: 1px solid var(--line, #e5e8ee); border-radius: 11px; background: #fff; color: #26394e; }
.pdc.is-page .pdc-head::after { display: none; }
.pdc.is-page .pdc-kind { border-color: #f0d5d0; background: #fff4f2; color: #a1261f; }
.pdc.is-page .pdc-head h3 { margin-top: 8px; color: #26394e; font-size: 20px; }
.pdc.is-page .pdc-head p { color: #74869a; }
.pdc.is-page .pdc-scroll { overflow: visible; padding: 12px 0 0; }
@media (max-width: 480px) {
  .pdc-top { align-items: flex-start; flex-wrap: wrap; }
  .pdc-scroll { padding-left: 12px; padding-right: 12px; }
  .pdc.is-page .pdc-scroll { padding-left: 0; padding-right: 0; }
}
</style>
