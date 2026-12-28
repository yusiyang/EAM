<script setup lang="ts">
import { computed } from 'vue'
import { Layers, ListTree } from 'lucide-vue-next'
import type { Asset } from './api'
import { productStructureExtension, type ProductStructureSelection } from './productStructureModel'
import type { ProductCondition } from './data/productStructureSeed'

const props = defineProps<{ product: Asset }>()
const emit = defineEmits<{
  'open-detail': [selection: ProductStructureSelection]
}>()

const extension = computed(() => productStructureExtension(props.product))
const components = computed(() => extension.value.components)
const conditions = computed(() => extension.value.componentConditions)
const mappedInstantiation = computed(() =>
  extension.value.instantiationConditions.filter(
    (item): item is { token: string; condition: ProductCondition } => !!item.condition,
  ),
)
const unmappedInstantiation = computed(() => extension.value.instantiationConditions.filter((item) => !item.condition))

function openDetail(kind: ProductStructureSelection['kind'], id: string) {
  emit('open-detail', { kind, id, productCode: props.product.code })
}

function plain(value: string): string {
  return value ? value.replace(/^(?:\d+|[YNPAS])-/, '') : ''
}
</script>

<template>
  <section v-if="components.length || conditions.length" class="ps" aria-label="产品结构">
    <header class="ps-head">
      <div class="ps-title">
        <span class="ps-icon"><Layers :size="14" aria-hidden="true" /></span>
        <div><h4>产品结构</h4></div>
      </div>
    </header>

    <div class="ps-grid">
      <section class="ps-group">
        <header class="ps-group-head">
          <div>
            <span class="ps-group-icon is-component"><Layers :size="13" aria-hidden="true" /></span>
            <h5>适用组件</h5>
          </div>
        </header>
        <div class="ps-chips">
          <button
            v-for="item in components"
            :key="item.id"
            type="button"
            class="ps-chip"
            :title="item.definition || item.name"
            @click="openDetail('component', item.id)"
          >
            {{ item.name }}
          </button>
        </div>
      </section>

      <section class="ps-group">
        <header class="ps-group-head">
          <div>
            <span class="ps-group-icon is-condition"><ListTree :size="13" aria-hidden="true" /></span>
            <h5>实例化条件</h5>
          </div>
        </header>
        <div v-if="extension.instantiationConditions.length" class="ps-chips">
          <button
            v-for="item in mappedInstantiation"
            :key="`mapped:${item.token}`"
            type="button"
            class="ps-chip is-condition is-modeled"
            :title="`现有备注条件「${item.token}」已关联产品条件定义「${item.condition.name}」\n${item.condition.definition || ''}`"
            @click="openDetail('condition', item.condition.id)"
          >
            {{ item.condition.name }}
          </button>
          <span
            v-for="item in unmappedInstantiation"
            :key="`unmapped:${item.token}`"
            class="ps-chip is-unresolved"
            title="现有产品备注中的条件，尚未在产品条件清单中找到对应定义"
          >
            {{ item.token }}
            <small>待建模</small>
          </span>
        </div>
        <p v-else class="ps-empty">现有产品备注未列出实例化条件。</p>
      </section>

    </div>
  </section>
</template>

<style scoped>
.ps {
  min-width: 0;
}
.ps-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 14px;
}
.ps-title { display: flex; align-items: flex-start; gap: 9px; min-width: 0; }
.ps-icon {
  display: inline-grid;
  place-items: center;
  flex: none;
  width: 28px;
  height: 28px;
  border-radius: 7px;
  background: #fff0ee;
  color: #a1261f;
}
.ps-title h4 { margin: 1px 0 0; color: #2d4156; font-size: 14px; line-height: 1.5; }
.ps-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  align-items: start;
  gap: 12px;
  margin-top: 12px;
}
.ps-group {
  min-width: 0;
  padding: 13px 16px 14px;
  border: 1px solid var(--line, #e5e8ee);
  border-radius: 11px;
  background: #fff;
}
.ps-group-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.ps-group-head > div { display: flex; align-items: center; gap: 6px; min-width: 0; }
.ps-group-icon { display: inline-grid; place-items: center; flex: none; width: 23px; height: 23px; border-radius: 6px; }
.ps-group-icon.is-component { background: #fff0ee; color: #a1261f; }
.ps-group-icon.is-condition { background: #f0f5fb; color: #3f6e9c; }
.ps-group-head h5 { margin: 0; color: #40566c; font-size: 12px; line-height: 1.5; white-space: nowrap; }
.ps-chips { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 9px; }
.ps-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  padding: 4px 8px;
  border: 1px solid #e0e8ef;
  border-radius: 6px;
  background: #fff;
  color: #50677d;
  font: inherit;
  font-size: 10.5px;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
}
.ps-chip:hover { border-color: #d6a8a2; background: #fff8f7; color: #a1261f; }
.ps-chip small { color: #95a3b2; font-size: 9.5px; white-space: nowrap; }
.ps-chip:hover small { color: #b7776f; }
.ps-chip.is-modeled { border-color: #c9dfcf; background: #f8fcf9; color: #416d4a; }
.ps-chip.is-modeled:hover { border-color: #9ec1a7; background: #eef8f0; color: #2f5c39; }
.ps-chip.is-unresolved { border-style: dashed; background: #fcfcfb; color: #8e8a80; cursor: default; }
.ps-chip.is-unresolved small { color: #aaa397; }
.ps-empty { margin: 9px 0 0; color: #93a1b0; font-size: 10.5px; }
@media (max-width: 1360px) {
  .ps-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
