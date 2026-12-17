<script setup lang="ts">
import { computed, ref } from 'vue'
import { isData, newId, type Asset, type Data } from './api'
const props = defineProps<{ products: Asset[]; current: Asset; editor: boolean }>()
const model = defineModel<Data>({ required: true })
const tab = ref(0)
const tabs = ['产品组件', '产品条件', '产品属性', '关系矩阵']
const keys = ['components', 'productConditions', 'productAttributes']
const columns = [
  ['名称', '分类', '目的', '定义', '范围'],
  ['名称', '强制协商', '协商层级', '条件前提', '是否复选', '条件取值', '限额', '业务规则', '所属组件'],
  ['名称', '强制协商', '协商层级', '矩阵标识', '条件前提', '属性取值', '约束关系'],
]
function entries(data: Data, k: number): Data[] {
  const v = data[keys[k]]
  return Array.isArray(v) ? v.filter(isData) : []
}
const rows = computed(() => entries(model.value, tab.value))
const products = computed(() =>
  props.products
    .filter((a) => a.attributes.productTier === '基础产品')
    .map((a) => ({ name: a.name, code: a.code, attrs: a.id === props.current.id ? model.value : a.attributes })),
)
const available = computed(
  () => new Map(products.value.flatMap((a) => entries(a.attrs, 0).map((c) => [String(c.id), c] as const))),
)
function set(list: Data[]) {
  model.value = { ...model.value, [keys[tab.value]]: list }
}
function reuse(id: string) {
  const component = available.value.get(id)
  if (component && !rows.value.some((c) => c.id === id)) set([...rows.value, { ...component }])
}
const matrix = computed(() => [
  ...new Set(
    products.value.flatMap((p) => [
      ...entries(p.attrs, 0).map((c) => '组件 · ' + c['名称']),
      ...entries(p.attrs, 2).map((c) => '属性 · ' + c['名称']),
      ...(p.attrs.component ? ['组件 · ' + p.attrs.component] : []),
    ]),
  ),
])
function mark(attrs: Data, key: string) {
  const c = entries(attrs, 0).find((c) => '组件 · ' + c['名称'] === key)
  if (c)
    return (
      entries(attrs, 1)
        .filter((r) => r['所属组件'] === c.id)
        .map((r) => r['名称'])
        .join('、') || '已关联'
    )
  return (attrs.component && '组件 · ' + attrs.component === key) ||
    entries(attrs, 2).some((r) => '属性 · ' + r['名称'] === key)
    ? '已关联'
    : '—'
}
</script>
<template>
  <div class="tabs">
    <button v-for="(t, i) in tabs" :key="t" :aria-pressed="tab === i" @click="tab = i">{{ t }}</button>
  </div>
  <div v-if="tab === 3" class="table-scroll">
    <table>
      <thead>
        <tr>
          <th>基础产品 / 组件下列出条件</th>
          <th v-for="key in matrix" :key="key">{{ key }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="p in products" :key="p.code">
          <td>{{ p.name }}</td>
          <td v-for="key in matrix" :key="key">{{ mark(p.attrs, key) }}</td>
        </tr>
      </tbody>
    </table>
  </div>
  <p v-else-if="model.productTier !== '基础产品'" class="muted">选择基础产品维护装配明细。</p>
  <template v-else>
    <div v-if="editor" class="button-row">
      <button class="button" @click="set([...rows, { id: newId() }])">新增{{ tabs[tab] }}</button>
      <select
        v-if="!tab"
        aria-label="复用组件"
        @change="
          reuse(($event.target as HTMLSelectElement).value)
          ;($event.target as HTMLSelectElement).value = ''
        "
      >
        <option value="">复用已配置组件</option>
        <option v-for="[id, c] in available" :key="id" :value="id">{{ c['名称'] }}</option>
      </select>
    </div>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th v-for="key in columns[tab]" :key="key">{{ key }}</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(r, i) in rows" :key="String(r.id)">
            <td v-for="key in columns[tab]" :key="key">
              <select v-if="key === '所属组件'" v-model="r[key]" :disabled="!editor" :aria-label="key">
                <option value="">未指定</option>
                <option v-for="c in entries(model, 0)" :key="String(c.id)" :value="c.id">{{ c['名称'] }}</option>
              </select>
              <input
                v-else-if="['强制协商', '是否复选'].includes(key)"
                v-model="r[key]"
                type="checkbox"
                :disabled="!editor"
                :aria-label="key"
              /><input v-else v-model="r[key]" :disabled="!editor" :aria-label="key" />
            </td>
            <td>
              <button
                v-if="editor"
                class="link"
                :disabled="!tab && entries(model, 1).some((v) => v['所属组件'] === r.id)"
                @click="set(rows.filter((_, j) => i !== j))"
              >
                移除
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </template>
</template>
<style scoped>
.tabs {
  margin-top: 16px;
}
.table-scroll {
  overflow: auto;
}
td input:not([type='checkbox']),
select {
  min-width: 125px;
  width: auto;
}
</style>
