<script setup lang="ts">
import { computed, type Component } from 'vue'
import { ArrowRight, Plus } from 'lucide-vue-next'

export interface ModelAddOption {
  key: string
  title: string
  description: string
  icon?: Component
  disabled?: boolean
}

const props = withDefaults(defineProps<{
  modelValue: boolean
  options: ModelAddOption[]
  description?: string
}>(), {
  description: '选择要新增的内容，再进入对应的新增抽屉填写具体信息。',
})

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  select: [key: string]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})

function choose(key: string) {
  emit('select', key)
}
</script>

<template>
  <el-drawer
    v-model="visible"
    title="新增"
    size="min(460px, 94vw)"
    class="model-add-drawer"
    body-class="model-add-drawer-body"
  >
    <div class="mad-body">
      <p class="mad-description">{{ description }}</p>
      <div class="mad-options" role="group" aria-label="选择要新增的内容">
        <button
          v-for="option in options"
          :key="option.key"
          type="button"
          class="mad-option"
          :disabled="option.disabled"
          @click="choose(option.key)"
        >
          <span class="mad-icon" aria-hidden="true">
            <component :is="option.icon || Plus" :size="18" />
          </span>
          <span class="mad-copy">
            <strong>{{ option.title }}</strong>
            <small>{{ option.description }}</small>
          </span>
          <ArrowRight class="mad-arrow" :size="16" aria-hidden="true" />
        </button>
      </div>
    </div>
  </el-drawer>
</template>

<style scoped>
.mad-body {
  display: grid;
  gap: 14px;
  padding-bottom: 12px;
}
.mad-description {
  margin: 0;
  color: #6f8195;
  font-size: 12px;
  line-height: 1.65;
}
.mad-options {
  display: grid;
  gap: 9px;
}
.mad-option {
  display: grid;
  grid-template-columns: 40px minmax(0, 1fr) 18px;
  align-items: center;
  gap: 11px;
  width: 100%;
  min-height: 72px;
  padding: 12px 13px;
  border: 1px solid #e2e9f1;
  border-radius: 11px;
  background: #fff;
  color: #263a50;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease;
}
.mad-option:hover {
  border-color: #dfb1aa;
  background: #fffaf9;
  box-shadow: 0 4px 12px rgba(65, 57, 50, 0.07);
  transform: translateY(-1px);
}
.mad-option:disabled {
  border-color: #e6edf4;
  background: #f8fafc;
  box-shadow: none;
  color: #7f8ea0;
  cursor: not-allowed;
  transform: none;
}
.mad-option:disabled .mad-icon {
  background: #eef2f6;
  color: #95a4b5;
}
.mad-option:disabled .mad-arrow {
  color: #c1cbd6;
  transform: none;
}
.mad-option:focus-visible {
  outline: 2px solid rgba(79, 123, 181, 0.45);
  outline-offset: 2px;
}
.mad-option:active {
  transform: translateY(0);
}
.mad-icon {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 10px;
  background: #f6f1ee;
  color: #a23c32;
}
.mad-copy {
  display: grid;
  gap: 3px;
  min-width: 0;
}
.mad-copy strong {
  font-size: 13.5px;
  font-weight: 650;
  line-height: 1.4;
}
.mad-copy small {
  color: #8493a5;
  font-size: 11.5px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.mad-arrow {
  color: #aab5c2;
  transition: color 0.16s ease, transform 0.16s ease;
}
.mad-option:hover .mad-arrow {
  color: #a23c32;
  transform: translateX(2px);
}
</style>
