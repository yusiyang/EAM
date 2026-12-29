<script setup lang="ts">
withDefaults(defineProps<{
  metrics?: { value: string | number; label: string }[]
  readonly?: boolean
}>(), {
  metrics: () => [],
  readonly: false,
})
</script>

<template>
  <div class="model-bar">
    <div class="model-bar-head">
      <div class="model-bar-main">
        <slot name="controls" />
        <span v-if="readonly" class="model-bar-badge">历史基线 · 只读</span>
      </div>
      <div v-if="$slots.actions" class="model-bar-actions">
        <slot name="actions" />
      </div>
    </div>
    <div v-if="metrics.length" class="model-bar-stats" aria-live="polite">
      <span v-for="metric in metrics" :key="metric.label" class="model-bar-stat">
        <b>{{ metric.value }}</b><em>{{ metric.label }}</em>
      </span>
    </div>
  </div>
</template>

<style scoped>
.model-bar {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 7px;
  min-width: 0;
  min-height: 47px;
  padding: 7px 10px;
  box-sizing: border-box;
  border: 1px solid #e3eaf2;
  border-radius: 10px;
  background: #fff;
}
.model-bar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 7px 12px;
  min-width: 0;
}
.model-bar-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px 12px;
  min-width: 0;
}
.model-bar :deep(.segmented button) {
  min-height: 29px;
  padding: 4px 10px;
  font-size: 12.5px;
  line-height: 1.4;
}
.model-bar-stats {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 15px;
  padding-top: 7px;
  border-top: 1px solid #edf1f6;
  color: #708196;
  font-size: 11.5px;
  line-height: 1.4;
}
.model-bar-stat {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  white-space: nowrap;
}
.model-bar-stat b {
  color: #21364d;
  font-size: 15px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}
.model-bar-stat em {
  font-style: normal;
}
.model-bar-badge {
  flex: none;
  padding: 1px 7px;
  border-radius: 999px;
  background: #fff7e6;
  color: #9a6a1c;
  font-size: 11px;
  line-height: 1.7;
}
.model-bar-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-left: auto;
}
.model-bar-actions :deep(.button) {
  min-height: 31px;
  padding: 4px 10px;
  font-size: 12px;
}
.model-bar-actions :deep(.button:disabled) {
  opacity: 0.55;
  cursor: not-allowed;
}
@media (max-width: 720px) {
  .model-bar-head { align-items: flex-start; }
  .model-bar-actions { margin-left: 0; }
}
</style>
