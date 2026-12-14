<script setup lang="ts">
import type { Field } from './fields'
import { label as optionLabel, text } from './ui'
const props = defineProps<{ fields: Field[]; modelValue: Record<string, unknown>; disabled?: boolean; suggestions?: Record<string, Record<string, string>> }>()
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
function pick(field: Field, event: Event) {
  const select = event.target as HTMLSelectElement
  const previous = props.modelValue[field.key]
  if (select.value) emit('update:modelValue', { ...props.modelValue, [field.key]: field.kind === 'list' ? [...new Set([...(Array.isArray(previous) ? previous : []), select.value])] : select.value })
  select.value = ''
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
</script>
<template>
  <div class="form-grid">
    <template v-for="field in fields" :key="field.key">
    <label :class="{ 'span-all': field.kind === 'textarea' || field.kind === 'list' }" class="field"><span>{{ field.label }}<span v-if="field.required" aria-hidden="true" class="required-mark"> *</span></span>
      <textarea v-if="field.kind === 'textarea' || field.kind === 'list'" rows="3" :value="existing(field)" :disabled="disabled || field.readonly" :required="field.required" :placeholder="field.placeholder || (field.kind === 'list' ? '每行一项' : undefined)" @change="set(field, $event)"></textarea>
      <select v-else-if="field.kind === 'choice' || field.kind === 'boolean'" :value="existing(field)" :disabled="disabled || field.readonly" :required="field.required" @change="set(field, $event)"><option value="">请选择</option><template v-if="field.kind === 'boolean'"><option value="true">是</option><option value="false">否</option></template><template v-else><option v-if="existing(field) && !field.options?.includes(existing(field))">{{ existing(field) }}</option><option v-for="option in field.options" :key="option" :value="option">{{ field.optionLabels?.[option] ?? optionLabel(option) }}</option></template></select>
      <input v-else :type="field.kind || 'text'" :step="field.kind === 'number' ? field.step ?? 'any' : undefined" :min="field.min" :max="field.max" :placeholder="field.placeholder" :value="existing(field)" :disabled="disabled || field.readonly" :required="field.required" @input="set(field, $event)">
    </label>
      <label v-if="!field.readonly && suggestions?.[field.key] && Object.keys(suggestions[field.key]).length" class="field">
        <span>{{ field.kind === 'list' ? '追加' : '选择' }}{{ field.label }}</span>
        <select :disabled="disabled" @change="pick(field, $event)"><option value="">从已有记录中选择</option><option v-for="(name, id) in suggestions[field.key]" :key="id" :value="id">{{ name }}</option></select>
      </label>
    </template>
  </div>
</template>
