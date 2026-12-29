<script setup lang="ts">
import type { Field } from './fields'
import { label as optionLabel, text } from './ui'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
const props = withDefaults(defineProps<{
  fields: Field[]
  modelValue: Record<string, unknown>
  disabled?: boolean
  suggestions?: Record<string, Record<string, string>>
  errors?: Record<string, string>
}>(), { disabled: false, suggestions: () => ({}), errors: () => ({}) })
const emit = defineEmits<{ 'update:modelValue': [value: Record<string, unknown>] }>()

function set(field: Field, event: Event) {
  const value = (event.target as HTMLInputElement).value
  const data = { ...props.modelValue }
  if (value === '') delete data[field.key]
  else if (field.kind === 'number') data[field.key] = Number(value)
  else if (field.kind === 'boolean') data[field.key] = value === 'true'
  else if (field.kind === 'list') data[field.key] = value.split(/[,，\n]+/).map(item => item.trim()).filter(Boolean)
  else if (field.kind === 'datetime-local') data[field.key] = new Date(value).toISOString()
  else data[field.key] = value
  emit('update:modelValue', data)
}
function existing(field: Field) {
  const value = props.modelValue[field.key]
  if (value == null) return ''
  if (field.kind === 'list' && Array.isArray(value)) return value.join('\n')
  if (field.kind === 'boolean') return String(value)
  if (field.kind === 'datetime-local') {
    const date = new Date(String(value))
    return Number.isNaN(+date) ? '' : new Date(+date - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
  }
  return text(value)
}
function choiceValue(field: Field) {
  if (field.kind === 'boolean') {
    const value = props.modelValue[field.key]
    return value === true ? 'true' : value === false ? 'false' : ''
  }
  return existing(field)
}
function choiceOptions(field: Field): ModelSelectOption[] {
  const list: ModelSelectOption[] = [{ value: '', label: '请选择' }]
  if (field.kind === 'boolean') {
    list.push({ value: 'true', label: '是' }, { value: 'false', label: '否' })
  } else {
    for (const option of field.options || []) {
      list.push({ value: option, label: field.optionLabels?.[option] ?? optionLabel(option) })
    }
  }
  return list
}
function setChoice(field: Field, value: string | number | boolean) {
  const data = { ...props.modelValue }
  const next = String(value ?? '')
  if (next === '') delete data[field.key]
  else if (field.kind === 'boolean') data[field.key] = next === 'true'
  else data[field.key] = value
  emit('update:modelValue', data)
}
function pickSuggestion(field: Field, value: string | number | boolean) {
  const picked = String(value ?? '')
  if (!picked) return
  const previous = props.modelValue[field.key]
  if (field.kind === 'list') {
    emit('update:modelValue', { ...props.modelValue, [field.key]: [...new Set([...(Array.isArray(previous) ? previous : []), picked])] })
  } else {
    emit('update:modelValue', { ...props.modelValue, [field.key]: picked })
  }
}
function suggestionOptions(field: Field): ModelSelectOption[] {
  const map = props.suggestions?.[field.key]
  if (!map || !Object.keys(map).length) return []
  return [
    { value: '', label: field.kind === 'list' ? `追加${field.label}` : `选择${field.label}` },
    ...Object.entries(map).map(([value, label]) => ({ value, label: label || value })),
  ]
}
</script>
<template>
  <div class="form-grid field-editor">
    <template v-for="field in fields" :key="field.key">
      <label :class="{ 'span-all': field.kind === 'textarea' || field.kind === 'list', 'has-error': !!errors[field.key] }" class="field">
        <span class="field-label">{{ field.label }}<span v-if="field.required" aria-hidden="true" class="required-mark"> *</span></span>
        <textarea
          v-if="field.kind === 'textarea' || field.kind === 'list'"
          rows="3"
          :value="existing(field)"
          :disabled="disabled || field.readonly"
          :placeholder="field.placeholder || (field.kind === 'list' ? '每行一项' : undefined)"
          @input="set(field, $event)"
        ></textarea>
        <ModelSelect
          v-else-if="field.kind === 'choice' || field.kind === 'boolean'"
          variant="field"
          :model-value="choiceValue(field)"
          :options="choiceOptions(field)"
          :disabled="disabled || field.readonly"
          :invalid="!!errors[field.key]"
          :aria-label="field.label"
          @update:model-value="setChoice(field, $event)"
        />
        <input
          v-else
          :type="field.kind || 'text'"
          :step="field.kind === 'number' ? field.step ?? 'any' : undefined"
          :min="field.min"
          :max="field.max"
          :placeholder="field.placeholder"
          :value="existing(field)"
          :disabled="disabled || field.readonly"
          @input="set(field, $event)"
        />
        <small v-if="errors[field.key]" class="field-error" role="alert">{{ errors[field.key] }}</small>
      </label>
      <label v-if="!field.readonly && suggestions?.[field.key] && Object.keys(suggestions[field.key]).length" class="field field-suggestion">
        <span class="field-label">{{ field.kind === 'list' ? '追加' : '选择' }}{{ field.label }}</span>
        <ModelSelect
          variant="field"
          :model-value="''"
          :options="suggestionOptions(field)"
          :disabled="disabled"
          :aria-label="`选择${field.label}`"
          @update:model-value="pickSuggestion(field, $event)"
        />
      </label>
    </template>
  </div>
</template>

<style scoped>
.field-editor { row-gap: 12px; }
.field > .field-label { display: inline-flex; align-items: baseline; gap: 3px; color: #40546a; font-weight: 600; }
.field.has-error > input,
.field.has-error > textarea { border-color: #dc9f99 !important; background: #fffafa !important; }
.field.has-error > input:focus,
.field.has-error > textarea:focus { outline: 0; box-shadow: 0 0 0 3px rgba(192, 57, 43, 0.09); }
.field.has-error > :deep(.model-select-host) .model-select-trigger { border-color: #dc9f99 !important; background: #fffafa !important; }
.field-error { display: block; margin-top: 2px; color: #a23a33; font-size: 10.8px; font-weight: 500; line-height: 1.45; }
.field-suggestion { opacity: 0.96; }
</style>
