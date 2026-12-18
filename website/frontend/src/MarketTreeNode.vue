<script lang="ts">
import type { Asset } from './api'

export interface MarketTreeItem {
  a: Asset
  kids: MarketTreeItem[]
  count: number
}

export interface MarketTreeCtx {
  editor: boolean
  canAdd: boolean
  selectedId: string
  matched: Set<Asset> | null
  isOpen(a: Asset): boolean
  levelOf(a: Asset): number
  labelOf(name: string): string
  onSelect(a: Asset): void
  onToggle(a: Asset): void
  onCreate(a: Asset): void
  onDrop(a: Asset): void
  onContext(a: Asset): void
  onDragStart(a: Asset, e: DragEvent): void
  onDragEnd(): void
}
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { ChevronRight, Plus } from 'lucide-vue-next'

const props = defineProps<{
  item: MarketTreeItem
  depth: number
  ctx: MarketTreeCtx
}>()

const picked = computed(() => props.ctx.selectedId === String(props.item.a.id))
const matched = computed(() => !!props.ctx.matched && props.ctx.matched.has(props.item.a))
const open = computed(() => props.ctx.isOpen(props.item.a))
const level = computed(() => props.ctx.levelOf(props.item.a))
</script>

<template>
  <div class="tnode" role="none">
    <div
      class="trow"
      :class="{ 'is-selected': picked, 'is-match': matched }"
      role="treeitem"
      :aria-selected="picked"
      :aria-expanded="item.count ? open : undefined"
      :tabindex="picked ? 0 : -1"
      :data-row="item.a.id"
      :draggable="ctx.editor"
      @click="ctx.onSelect(item.a)"
      @dragstart="ctx.onDragStart(item.a, $event)"
      @dragend="ctx.onDragEnd()"
      @dragover.prevent
      @drop.prevent="ctx.onDrop(item.a)"
      @contextmenu.prevent="ctx.onContext(item.a)"
    >
      <button
        type="button"
        class="tchev"
        :class="{ 'is-open': open, 'is-leaf': !item.count }"
        tabindex="-1"
        :aria-label="(open ? '折叠 ' : '展开 ') + item.a.name"
        @click.stop="ctx.onToggle(item.a)"
      >
        <ChevronRight :size="13" aria-hidden="true" />
      </button>
      <span class="tname" :title="item.a.code + ' ' + item.a.name" v-html="ctx.labelOf(item.a.name)"></span>
      <span class="tlv" :class="'lv' + level">{{ 'L' + level }}</span>
      <span v-if="item.count" class="tkids" :title="item.count + ' 个直接下级'">{{ item.count }}</span>
      <button
        v-if="ctx.canAdd"
        type="button"
        class="tadd"
        tabindex="-1"
        :aria-label="'新增下级 ' + item.a.name"
        title="新增下级"
        @click.stop="ctx.onCreate(item.a)"
      >
        <Plus :size="13" aria-hidden="true" />
      </button>
    </div>
    <div v-if="item.count && open" class="tkids-box" role="group">
      <MarketTreeNode v-for="kid in item.kids" :key="kid.a.id" :item="kid" :depth="depth + 1" :ctx="ctx" />
    </div>
  </div>
</template>

<style scoped>
.trow {
  position: relative;
  display: flex;
  align-items: center;
  gap: 4px;
  height: 31px;
  padding: 0 8px 0 4px;
  border-radius: 7px;
  cursor: pointer;
  user-select: none;
  outline: none;
  transition: background 0.12s;
}
.trow:hover {
  background: #f4f6f9;
}
.trow:focus-visible {
  box-shadow: 0 0 0 2px rgba(192, 0, 0, 0.3);
}
.trow.is-selected {
  background: linear-gradient(90deg, #ffeaea, #fff5f5);
  box-shadow: inset 3px 0 0 var(--action);
}
.trow.is-selected .tname {
  color: #a30000;
  font-weight: 700;
}
.tchev {
  flex: none;
  width: 20px;
  height: 20px;
  border: 0;
  background: none;
  border-radius: 5px;
  display: grid;
  place-items: center;
  color: #8792a3;
  padding: 0;
  transition: background 0.12s;
}
.tchev svg {
  width: 13px;
  height: 13px;
  transition: transform 0.15s;
}
.tchev:hover {
  background: #e6eaf0;
  color: #39414e;
}
.tchev.is-open svg {
  transform: rotate(90deg);
}
.tchev.is-leaf {
  visibility: hidden;
  pointer-events: none;
}
.tname {
  flex: 1;
  min-width: 0;
  font-size: 13.5px;
  color: #363d49;
  line-height: 1.3;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  padding: 0 2px;
}
.trow.is-match .tname {
  color: #7a4a00;
  font-weight: 600;
}
.tname :deep(mark) {
  background: #ffe7a3;
  color: inherit;
  border-radius: 2px;
  padding: 0 1px;
}
.tlv {
  flex: none;
  font-size: 9.5px;
  font-weight: 700;
  line-height: 1;
  padding: 3px 5px;
  border-radius: 4px;
  background: #eef1f5;
  color: #6b7686;
  letter-spacing: 0.2px;
  font-family: var(--font-mono);
}
.tlv.lv0,
.tlv.lv1 {
  background: #fde7e7;
  color: #b00000;
}
.tlv.lv2 {
  background: #fdf1df;
  color: #a86200;
}
.trow.is-selected .tlv {
  background: #fbdede;
  color: #a30000;
}
.tkids {
  flex: none;
  font-size: 10.5px;
  font-weight: 600;
  color: #8792a2;
  background: #f1f3f6;
  border-radius: 999px;
  min-width: 18px;
  height: 16px;
  line-height: 16px;
  text-align: center;
  padding: 0 5px;
  font-variant-numeric: tabular-nums;
}
.trow.is-selected .tkids {
  background: #fbdede;
  color: #a30000;
}
.tadd {
  flex: none;
  width: 20px;
  height: 20px;
  border: 0;
  background: none;
  border-radius: 5px;
  display: grid;
  place-items: center;
  color: #8f99a8;
  padding: 0;
  opacity: 0;
  transition: 0.12s;
}
.trow:hover .tadd,
.trow:focus-within .tadd,
.trow.is-selected .tadd {
  opacity: 1;
}
.tadd:hover {
  background: #fdeaea;
  color: #b00000;
}
.tkids-box {
  margin-left: 13px;
  border-left: 1px solid #e2e6ed;
}
.tkids-box > .tnode > .trow::before {
  content: '';
  position: absolute;
  left: -8px;
  top: 50%;
  width: 8px;
  height: 1px;
  background: #dde2ea;
}
</style>
