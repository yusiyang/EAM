<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Plus, Search, SlidersHorizontal, X } from 'lucide-vue-next'
import { SEARCH_OPERATORS, newSearchCondition, type SearchCondition, type SearchField, type SearchOperator } from './modelSearch'
import ModelSelect from './ModelSelect.vue'

const props = withDefaults(defineProps<{
  modelValue: string
  conditions: SearchCondition[]
  fields: SearchField[]
  placeholder?: string
}>(), { placeholder: '搜索编号、名称或PDS' })
const emit = defineEmits<{
  'update:modelValue': [value: string]
  'update:conditions': [value: SearchCondition[]]
}>()
const advancedOpen = ref(props.conditions.length > 0)
watch(() => props.conditions.length, (length) => { if (length) advancedOpen.value = true })

const activeCount = computed(() => props.conditions.filter((c) => c.field && (c.operator === 'empty' || c.operator === 'not_empty' || c.value.trim())).length)
const fieldOptions = computed(() => props.fields.map((field) => ({ value: field.key, label: field.label })))
function patchCondition(id: string, patch: Partial<SearchCondition>) {
  emit('update:conditions', props.conditions.map((condition) => condition.id === id ? { ...condition, ...patch } : condition))
}
function selectField(value: string | number | boolean, id: string) { patchCondition(id, { field: String(value) }) }
function selectOperator(value: string | number | boolean, id: string) { patchCondition(id, { operator: String(value) as SearchOperator }) }
function selectJoin(value: string | number | boolean, id: string) { patchCondition(id, { join: String(value) === 'OR' ? 'OR' : 'AND' }) }
function setValue(event: Event, id: string) { patchCondition(id, { value: (event.target as HTMLInputElement).value }) }
function addCondition() { emit('update:conditions', [...props.conditions, newSearchCondition(props.fields[0]?.key || 'code')]) }
function removeCondition(id: string) { emit('update:conditions', props.conditions.filter((condition) => condition.id !== id)) }
function clearConditions() { emit('update:conditions', []) }
function toggleAdvanced() {
  advancedOpen.value = !advancedOpen.value
  if (advancedOpen.value && !props.conditions.length) addCondition()
}
function clearDaily() { emit('update:modelValue', '') }
</script>

<template>
  <div class="model-search-window">
    <div class="ms-main">
      <Search :size="16" aria-hidden="true" />
      <input
        :value="modelValue"
        type="search"
        :placeholder="placeholder"
        aria-label="日常检索"
        @input="emit('update:modelValue', ($event.target as HTMLInputElement).value)"
        @keydown.esc="clearDaily"
      />
      <button v-if="modelValue" type="button" class="ms-clear" aria-label="清空日常检索" @click="clearDaily"><X :size="13" aria-hidden="true" /></button>
      <button type="button" class="ms-advanced-toggle" :class="{ 'is-on': advancedOpen }" :aria-expanded="advancedOpen" @click="toggleAdvanced">
        <SlidersHorizontal :size="14" aria-hidden="true" />高级检索<span v-if="activeCount">{{ activeCount }}</span>
      </button>
    </div>
    <div v-if="advancedOpen" class="ms-advanced">
      <div v-for="(condition, index) in conditions" :key="condition.id" class="ms-condition">
        <span v-if="index === 0" class="ms-join-label">满足</span>
        <ModelSelect
          v-else
          :model-value="condition.join"
          class="ms-join"
          :options="[{ value: 'AND', label: '与' }, { value: 'OR', label: '或' }]"
          aria-label="与前一条语句的连接方式"
          @change="selectJoin($event, condition.id)"
        />
        <span v-if="index > 0" class="ms-join-label">满足</span>
        <ModelSelect :model-value="condition.field" class="ms-condition-field" :options="fieldOptions" aria-label="检索字段" @change="selectField($event, condition.id)" />
        <ModelSelect :model-value="condition.operator" class="ms-condition-operator" :options="SEARCH_OPERATORS" aria-label="检索逻辑" @change="selectOperator($event, condition.id)" />
        <input
          :value="condition.value"
          class="ms-condition-value"
          :disabled="condition.operator === 'empty' || condition.operator === 'not_empty'"
          :placeholder="condition.operator === 'empty' || condition.operator === 'not_empty' ? '无需填写' : '请输入条件值'"
          aria-label="条件值"
          @input="setValue($event, condition.id)"
        />
        <button type="button" class="ms-condition-remove" aria-label="删除该条件" @click="removeCondition(condition.id)"><X :size="13" aria-hidden="true" /></button>
      </div>
      <div class="ms-advanced-actions">
        <button type="button" class="link" @click="addCondition"><Plus :size="13" aria-hidden="true" />添加条件</button>
        <button v-if="conditions.length" type="button" class="link" @click="clearConditions">清空高级条件</button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.model-search-window { display: grid; gap: 8px; padding: 10px 12px 2px; min-width: 0; }
.ms-main {
  display: flex;
  align-items: center;
  gap: 7px;
  min-height: 38px;
  padding: 0 8px 0 11px;
  border: 1px solid #d8e3ee;
  border-radius: 9px;
  background: #fbfdff;
  color: #7f91a6;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}
.ms-main:focus-within { border-color: #aac3da; box-shadow: 0 0 0 2px rgba(79, 123, 181, 0.1); }
.ms-main > svg { flex: none; }
.ms-main > input { flex: 1 1 auto; min-width: 0; height: 34px; border: 0; outline: 0; background: transparent; color: #30485f; font: inherit; font-size: 13px; }
.ms-main > input::placeholder { color: #98a8b9; }
.ms-clear { display: inline-grid; place-items: center; flex: none; width: 22px; height: 22px; padding: 0; border: 0; border-radius: 50%; background: none; color: #8a9aae; cursor: pointer; }
.ms-clear:hover { background: #eef4fa; color: #506c88; }
.ms-advanced-toggle {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex: none;
  height: 28px;
  padding: 0 8px;
  border: 1px solid #dbe6f0;
  border-radius: 6px;
  background: #fff;
  color: #5f7a94;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}
.ms-advanced-toggle:hover { border-color: #b7cdde; background: #f6fafd; }
.ms-advanced-toggle.is-on { border-color: #b4ccdf; background: #edf6fc; color: #2e5c7d; font-weight: 600; }
.ms-advanced-toggle > span { display: inline-grid; place-items: center; min-width: 16px; height: 16px; padding: 0 4px; border-radius: 999px; background: #dcebf7; color: #376586; font-size: 10px; font-variant-numeric: tabular-nums; }
.ms-advanced { display: grid; gap: 6px; padding: 9px 10px; border: 1px solid #e1ebf3; border-radius: 8px; background: #f7fafd; }
.ms-condition { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; min-width: 0; }
.ms-join-label { color: #7d91a7; font-size: 11.5px; white-space: nowrap; }
.ms-condition :deep(.ms-join), .ms-condition :deep(.ms-condition-field), .ms-condition :deep(.ms-condition-operator), .ms-condition-value { height: 29px; border: 1px solid #d8e3ee; border-radius: 6px; background: #fff; color: #365069; font: inherit; font-size: 12px; }
.ms-condition :deep(.ms-join) { padding: 0 22px 0 8px; }
.ms-condition :deep(.ms-condition-field) { min-width: 96px; padding: 0 22px 0 8px; }
.ms-condition :deep(.ms-condition-operator) { min-width: 84px; padding: 0 22px 0 8px; }
.ms-condition-value { flex: 1 1 150px; min-width: 120px; padding: 0 8px; outline: none; }
.ms-condition-value:focus, .ms-condition :deep(.model-select-host.is-open .model-select-trigger), .ms-condition :deep(.model-select-trigger:focus-visible) { border-color: #a9c3da; box-shadow: 0 0 0 2px rgba(79, 123, 181, 0.1); outline: none; }
.ms-condition-value:disabled { background: #f1f5f9; color: #9aaaba; }
.ms-condition-remove { display: inline-grid; place-items: center; width: 24px; height: 24px; padding: 0; border: 0; border-radius: 5px; background: none; color: #93a2b3; cursor: pointer; }
.ms-condition-remove:hover { background: #eaf2f9; color: #a24a39; }
.ms-advanced-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; padding: 1px 2px 0; }
.ms-advanced-actions .link { display: inline-flex; align-items: center; gap: 3px; font-size: 11.5px; }
</style>
