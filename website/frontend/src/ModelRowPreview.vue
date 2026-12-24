<script setup lang="ts">
import { onBeforeUnmount, onMounted } from 'vue'
import type { PdsListRow } from './ModelPdsList.vue'

defineProps<{ row: PdsListRow }>()
const emit = defineEmits<{ close: []; go: [] }>()
function onKey(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close')
}
onMounted(() => window.addEventListener('keydown', onKey))
onBeforeUnmount(() => window.removeEventListener('keydown', onKey))
</script>

<template>
  <Teleport to="body">
    <div class="row-preview-mask" @click.self="emit('close')">
      <section class="row-preview-card" role="dialog" aria-modal="true" aria-label="记录详情预览">
        <div class="row-preview-fields">
          <div class="rp-field">
            <span>编号</span>
            <p class="rp-code">{{ row.code || '—' }}</p>
          </div>
          <div class="rp-field">
            <span>名称</span>
            <p class="rp-name">{{ row.name || '—' }}</p>
          </div>
          <div class="rp-field rp-pds">
            <span>PDS</span>
            <div class="rp-pds-line"><b>P</b><p>{{ row.purpose || '—' }}</p></div>
            <div class="rp-pds-line"><b>D</b><p>{{ row.definition || '—' }}</p></div>
            <div class="rp-pds-line"><b>S</b><p>{{ row.scope || '—' }}</p></div>
          </div>
        </div>
        <div class="row-preview-actions">
          <button type="button" class="button" @click="emit('close')">取消</button>
          <button type="button" class="button primary" @click="emit('go')">跳转</button>
        </div>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.row-preview-mask {
  position: fixed;
  inset: 0;
  z-index: 2100;
  display: grid;
  place-items: center;
  padding: 24px;
  background: rgba(20, 34, 50, 0.32);
  animation: model-preview-mask-in 0.2s cubic-bezier(0.2, 0.75, 0.25, 1) both;
}
.row-preview-card {
  display: grid;
  gap: 14px;
  width: min(720px, 100%);
  max-height: min(84dvh, 820px);
  overflow: auto;
  padding: 20px 22px 16px;
  border: 1px solid #dbe5ef;
  border-radius: 13px;
  background: #fff;
  box-shadow: 0 18px 50px rgba(22, 39, 59, 0.22);
  animation: model-preview-card-in 0.2s cubic-bezier(0.2, 0.75, 0.25, 1) both;
}
.row-preview-fields { display: grid; gap: 11px; }
.rp-field > span { display: block; margin-bottom: 3px; color: #7b8fa4; font-size: 11px; font-weight: 600; }
.rp-field > p { margin: 0; color: #263e56; font-size: 14px; font-weight: 600; line-height: 1.65; overflow-wrap: anywhere; }
.rp-code { font-family: var(--font-mono); font-size: 12px !important; font-weight: 500 !important; color: #61788f !important; }
.rp-pds { display: grid; gap: 4px; }
.rp-pds-line { display: flex; align-items: flex-start; gap: 8px; min-width: 0; }
.rp-pds-line > b { flex: none; width: 14px; color: #9b6d3e; font-size: 11px; line-height: 22px; }
.rp-pds-line > p { margin: 0; color: #425b73; font-size: 12.5px; line-height: 1.8; white-space: pre-wrap; overflow-wrap: anywhere; }
.row-preview-actions { display: flex; justify-content: flex-end; gap: 8px; padding-top: 10px; border-top: 1px solid #edf1f6; }
@keyframes model-preview-mask-in { from { opacity: 0; } to { opacity: 1; } }
@keyframes model-preview-card-in { from { opacity: 0; transform: translateY(8px) scale(0.985); } to { opacity: 1; transform: none; } }
@media (prefers-reduced-motion: reduce) { .row-preview-mask, .row-preview-card { animation: none; } }
</style>
