<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, X } from 'lucide-vue-next'
import type { Asset } from './api'
import {
  COMPONENT_BY_ID,
  CONDITION_BY_ID,
  INFO_BY_ID,
  type ProductStructureSelection,
} from './productStructureModel'
import type { AssemblyTabKey } from './data/productStructureSeed'
import ProductStructureDetailContent from './ProductStructureDetailContent.vue'

const props = defineProps<{
  open: boolean
  selection: ProductStructureSelection | null
  products: Asset[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  'update:selection': [selection: ProductStructureSelection]
  'open-product': [code: string]
  'jump-directory': [tab: AssemblyTabKey, name?: string, productCode?: string]
}>()

const visible = computed({
  get: () => props.open,
  set: (value: boolean) => emit('update:open', value),
})

const detailName = computed(() => {
  const selection = props.selection
  if (!selection) return ''
  if (selection.kind === 'component') return COMPONENT_BY_ID.get(selection.id)?.name || ''
  if (selection.kind === 'condition') return CONDITION_BY_ID.get(selection.id)?.name || ''
  return INFO_BY_ID.get(selection.id)?.name || ''
})
const directoryLabel = computed(() => {
  if (props.selection?.kind === 'condition') return '跳转到产品条件目录'
  if (props.selection?.kind === 'info') return '跳转到产品属性与关系目录'
  return '跳转到产品组件目录'
})

function jumpDirectory() {
  const selection = props.selection
  if (!selection) return
  const tab: AssemblyTabKey =
    selection.kind === 'condition' ? 'conditions' : selection.kind === 'info' ? 'infos' : 'components'
  emit('jump-directory', tab, detailName.value, selection.productCode)
}
</script>

<template>
  <el-drawer
    v-model="visible"
    :with-header="false"
    :title="directoryLabel"
    size="min(680px,95vw)"
    class="pa-drawer"
    modal-class="pa-overlay"
    body-class="pa-drawer-body"
  >
    <ProductStructureDetailContent
      :selection="selection"
      :products="products"
      @update:selection="emit('update:selection', $event)"
      @open-product="emit('open-product', $event)"
    >
      <template #actions>
        <button type="button" class="pa-jump" @click="jumpDirectory">
          {{ directoryLabel }}<ArrowRight :size="12" aria-hidden="true" />
        </button>
        <button type="button" class="pa-detail-close" aria-label="关闭产品结构详情" title="关闭" @click="visible = false">
          <X :size="16" aria-hidden="true" />
        </button>
      </template>
    </ProductStructureDetailContent>
  </el-drawer>
</template>

<style scoped>
:global(.el-drawer__body.pa-drawer-body) { padding: 0; display: flex; flex-direction: column; overflow: hidden; }
.pa-jump { display: inline-flex; align-items: center; gap: 4px; min-height: 28px; padding: 3px 9px; border: 1px solid rgba(255, 255, 255, 0.48); border-radius: 8px; background: rgba(255, 255, 255, 0.16); color: #fff; font: inherit; font-size: 11px; font-weight: 600; line-height: 1.35; cursor: pointer; }
.pa-jump:hover { background: rgba(255, 255, 255, 0.28); }
.pa-detail-close { display: inline-grid; place-items: center; width: 28px; height: 28px; padding: 0; border: 1px solid rgba(255, 255, 255, 0.35); border-radius: 8px; background: rgba(255, 255, 255, 0.14); color: #fff; cursor: pointer; }
.pa-detail-close:hover { background: rgba(255, 255, 255, 0.28); }
@media (max-width: 480px) {
  .pa-jump { max-width: 180px; white-space: normal; text-align: left; }
}
</style>
