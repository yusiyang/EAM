<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Check, ChevronDown } from 'lucide-vue-next'

export interface ModelSelectOption {
  value: string | number | boolean
  label: string
  disabled?: boolean
}

defineOptions({ inheritAttrs: false })
const props = withDefaults(defineProps<{
  modelValue?: string | number | boolean | null
  options: ModelSelectOption[]
  placeholder?: string
  disabled?: boolean
}>(), { modelValue: '', placeholder: '', disabled: false })
const emit = defineEmits<{
  'update:modelValue': [value: string | number | boolean]
  change: [value: string | number | boolean]
}>()

const hostRef = ref<HTMLElement | null>(null)
const triggerRef = ref<HTMLButtonElement | null>(null)
const menuRef = ref<HTMLElement | null>(null)
const open = ref(false)
const menuStyle = ref<Record<string, string>>({})
const selectedLabel = computed(() => {
  const option = props.options.find((item) => item.value === props.modelValue)
  return option?.label ?? props.placeholder ?? ''
})

function updatePosition() {
  const rect = triggerRef.value?.getBoundingClientRect()
  if (!rect) return
  const width = Math.max(rect.width, 160)
  const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8))
  const spaceBelow = window.innerHeight - rect.bottom
  const above = spaceBelow < 240 && rect.top > spaceBelow
  menuStyle.value = {
    left: `${left}px`,
    minWidth: `${Math.round(rect.width)}px`,
    maxHeight: `${Math.max(140, Math.min(320, (above ? rect.top : spaceBelow) - 18))}px`,
    ...(above ? { bottom: `${Math.round(window.innerHeight - rect.top + 6)}px` } : { top: `${Math.round(rect.bottom + 6)}px` }),
  }
}
function close() {
  open.value = false
}
function toggle() {
  if (props.disabled) return
  if (open.value) close()
  else {
    updatePosition()
    open.value = true
  }
}
function choose(option: ModelSelectOption) {
  if (option.disabled) return
  emit('update:modelValue', option.value)
  emit('change', option.value)
  close()
}
function onDocumentPointerDown(event: PointerEvent) {
  if (!open.value) return
  const target = event.target as Node
  if (hostRef.value?.contains(target) || menuRef.value?.contains(target)) return
  close()
}
function onViewportChange() { close() }

watch(open, (isOpen) => {
  if (isOpen) {
    window.addEventListener('scroll', onViewportChange, true)
    window.addEventListener('resize', onViewportChange)
    void nextTick(() => {
      const selected = menuRef.value?.querySelector<HTMLElement>('[role="option"][aria-selected="true"]:not(:disabled)')
      const first = menuRef.value?.querySelector<HTMLElement>('[role="option"]:not(:disabled)')
      ;(selected || first)?.focus()
    })
  } else {
    window.removeEventListener('scroll', onViewportChange, true)
    window.removeEventListener('resize', onViewportChange)
  }
})
onMounted(() => document.addEventListener('pointerdown', onDocumentPointerDown, true))
onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', onDocumentPointerDown, true)
  window.removeEventListener('scroll', onViewportChange, true)
  window.removeEventListener('resize', onViewportChange)
})
</script>

<template>
  <span ref="hostRef" class="model-select-host" :class="{ 'is-open': open, 'is-disabled': disabled }" @keydown.esc.stop="close">
    <button
      ref="triggerRef"
      type="button"
      class="model-select-trigger"
      v-bind="$attrs"
      :disabled="disabled"
      :aria-expanded="open"
      aria-haspopup="listbox"
      @click="toggle"
      @keydown.down.prevent="!open && toggle()"
      @keydown.up.prevent="!open && toggle()"
    >
      <span class="model-select-value">{{ selectedLabel }}</span>
      <ChevronDown class="model-select-chevron" :class="{ 'is-open': open }" :size="14" aria-hidden="true" />
    </button>
    <Teleport to="body">
      <Transition name="model-select-menu">
        <div v-if="open" ref="menuRef" class="model-select-menu" role="listbox" :style="menuStyle" @keydown.esc.stop="close">
          <button
            v-for="option in options"
            :key="String(option.value)"
            type="button"
            class="model-select-option"
            :class="{ 'is-selected': option.value === modelValue }"
            role="option"
            :aria-selected="option.value === modelValue"
            :disabled="option.disabled"
            :title="option.label"
            @click="choose(option)"
          >
            <span class="model-select-option-label">{{ option.label }}</span>
            <Check v-if="option.value === modelValue" class="model-select-option-check" :size="13" aria-hidden="true" />
          </button>
        </div>
      </Transition>
    </Teleport>
  </span>
</template>

<style scoped>
.model-select-host { position: relative; display: inline-flex; min-width: 0; max-width: 100%; vertical-align: middle; }
.model-select-trigger {
  position: relative;
  width: 100%;
  display: inline-flex;
  align-items: center;
  justify-content: flex-start;
  min-width: 0;
  overflow: hidden;
  text-align: left;
  white-space: nowrap;
  font: inherit;
  cursor: pointer;
  appearance: none;
  -webkit-appearance: none;
}
.model-select-value { flex: 1 1 auto; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.model-select-chevron { position: absolute; right: 8px; top: 50%; margin-top: -7px; flex: none; pointer-events: none; color: #8195a9; transition: color 0.15s ease, transform 0.18s cubic-bezier(0.2, 0.75, 0.25, 1); }
.model-select-trigger:hover .model-select-chevron { color: #3f688f; }
.model-select-chevron.is-open { color: #315d89; transform: rotate(180deg); }
.model-select-trigger:disabled { cursor: not-allowed; opacity: 0.56; }
.model-select-host.is-open .model-select-trigger { border-color: #a8c2db !important; box-shadow: 0 0 0 2px rgba(79, 123, 181, 0.1); }
.model-select-menu {
  position: fixed;
  z-index: 2600;
  display: grid;
  gap: 2px;
  width: max-content;
  max-width: min(360px, calc(100vw - 16px));
  overflow: auto;
  padding: 6px;
  border: 1px solid #dbe6f0;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.98);
  box-shadow: 0 14px 34px rgba(31, 55, 82, 0.16), 0 3px 9px rgba(31, 55, 82, 0.08);
  backdrop-filter: blur(10px);
  scrollbar-width: thin;
}
.model-select-option {
  width: 100%;
  min-height: 32px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 10px 0 11px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: #38526d;
  font: inherit;
  font-size: 12.5px;
  line-height: 1.35;
  text-align: left;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 0.14s ease, color 0.14s ease;
}
.model-select-option:hover, .model-select-option:focus-visible { background: #f1f6fb; color: #214964; outline: none; }
.model-select-option.is-selected { background: linear-gradient(90deg, #e9f3fb, #f4f9fe); color: #214c73; font-weight: 600; }
.model-select-option:disabled { cursor: not-allowed; opacity: 0.45; }
.model-select-option-label { flex: 1 1 auto; min-width: 0; overflow: hidden; text-overflow: ellipsis; }
.model-select-option-check { flex: none; margin-left: auto; color: #3c74a6; }
.model-select-menu-enter-active, .model-select-menu-leave-active { transition: opacity 0.15s ease, transform 0.15s cubic-bezier(0.2, 0.75, 0.25, 1); }
.model-select-menu-enter-from, .model-select-menu-leave-to { opacity: 0; transform: translateY(-4px) scale(0.985); }
@media (prefers-reduced-motion: reduce) {
  .model-select-chevron, .model-select-option, .model-select-menu-enter-active, .model-select-menu-leave-active { transition: none; }
}
</style>
