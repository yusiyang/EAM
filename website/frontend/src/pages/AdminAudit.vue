<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import { api, errorText } from '../api'
import { time } from '../ui'
const props = defineProps<{ actor?: string }>()
const filters = reactive({ who: props.actor || '', action: '', start: '', end: '' })
const rows = ref<Record<string, string>[]>([]),
  offset = ref(0),
  busy = ref(false),
  error = ref('')
function parse(value: string) {
  try {
    return JSON.parse(value)
  } catch {
    return value
  }
}
async function load(page = 0) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const query = new URLSearchParams({ who: filters.who, action: filters.action, offset: String(page) })
    if (filters.start) query.set('start', new Date(filters.start).toISOString())
    if (filters.end) query.set('end', new Date(filters.end).toISOString())
    rows.value = await api(`/admin/manage/logs?${query}`)
    offset.value = page
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
onMounted(() => load())
</script>
<template>
  <section class="panel">
    <div class="panel-heading">
      <h2>{{ actor ? '账号轨迹' : '核心与业务台账审计' }}</h2>
      <RouterLink v-if="!actor" class="button" to="/admin?tab=jobs">归档与下载</RouterLink>
    </div>
    <form class="button-row padded" @submit.prevent="load()">
      <input v-if="!actor" v-model.trim="filters.who" aria-label="账号或姓名" placeholder="账号或姓名" />
      <input v-model.trim="filters.action" aria-label="操作类型" placeholder="操作类型" />
      <input v-model="filters.start" type="datetime-local" aria-label="开始时间" /> 至
      <input v-model="filters.end" type="datetime-local" aria-label="结束时间（不含）" />
      <button class="button primary" :disabled="busy">查询</button
      ><button
        v-if="actor"
        type="button"
        class="button"
        @click="
          filters.action = 'LOGIN';
          load()
        "
      >
        登录记录
      </button>
    </form>
    <p v-if="error" role="alert" class="inline-error padded">{{ error }}</p>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>时间 / 账号</th>
            <th>操作 / 对象</th>
            <th>IP / 页面</th>
            <th>操作详情</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="r in rows.slice(0, 100)" :key="r.log_id">
            <td>{{ time(r.occurred_at) }}<br />{{ r.username }}</td>
            <td>{{ r.action }}<br />{{ r.entity_type }} · {{ r.entity_id }}</td>
            <td>{{ r.client_ip || '未记录' }}<br />{{ r.page_path }}</td>
            <td>
              <details>
                <summary>查看变更</summary>
                <template v-if="r.after_json"
                  ><b>变更前</b>
                  <pre>{{ parse(r.before_json) }}</pre>
                  <b>变更后</b>
                  <pre>{{ parse(r.after_json) }}</pre>
                </template>
                <pre>{{ parse(r.details_json) }}</pre>
              </details>
            </td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="4">{{ busy ? '加载中…' : '暂无匹配日志' }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div class="button-row padded">
      <button class="button" :disabled="busy || !offset" @click="load(offset - 100)">上一页</button>第
      {{ offset / 100 + 1 }} 页<button
        class="button"
        :disabled="busy || rows.length <= 100"
        @click="load(offset + 100)"
      >
        下一页
      </button>
    </div>
  </section>
</template>
<style scoped>
pre {
  max-width: 38rem;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
summary {
  cursor: pointer;
}
.button-row {
  flex-wrap: wrap;
}
input {
  padding: 7px;
  border: 1px solid #d6d9df;
  border-radius: 5px;
}
</style>
