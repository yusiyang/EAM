<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RefreshCw, Search } from 'lucide-vue-next'
import { getList, type RecordRow } from './api'
import { matches, time, useResource } from './ui'
import ResourceState from './ResourceState.vue'
import RecordData from './RecordData.vue'

const props = defineProps<{ endpoint: string; versionsOnly?: boolean }>()
const { data, busy, error, load } = useResource<RecordRow[]>([])
const search = ref(''), action = ref(''), start = ref(''), end = ref('')
const selected = ref<RecordRow | null>(null)
const actions = computed(() => [...new Set(data.value.map(row => String(row.action || '')).filter(Boolean))])
const filtered = computed(() => data.value.filter(row => {
  const date = String(row.createdAt || row.occurredAt || '').slice(0, 10)
  return (!action.value || row.action === action.value) && (!start.value || date >= start.value) && (!end.value || date <= end.value) && matches([row.actor, row.actorName, row.entityId, row.action, row.id, row.targetId], search.value)
}))
const actionNames: Record<string, string> = { CHANGE_SUBMITTED: '提交变更', CHANGE_APPROVE: '评审通过', CHANGE_RETURN: '评审退回', BASELINE_PUBLISHED: '发布基线', RELEASE_FAILED: '发布失败', SIMULATION_COMPLETED: '完成仿真', create: '创建记录', patch: '编辑记录' }
const reload = () => load(async () => {
  const records = await getList<RecordRow>(props.endpoint)
  return props.versionsOnly ? records.filter(row => /BASELINE|VERSION|RELEASE|RESTORE|ROLLBACK|PUBLISH/i.test(String(row.action))) : records
})
watch(() => props.endpoint, reload, { immediate: true })
</script>
<template>
  <section class="panel"><div class="panel-heading"><div><h2>审计记录</h2><p>按操作、对象与时间追溯业务事件。</p></div><button class="button icon-button" aria-label="刷新审计记录" :disabled="busy" @click="reload"><RefreshCw :size="16" /></button></div><div class="filter"><div class="search"><Search :size="16"/><input v-model="search" aria-label="搜索审计" placeholder="搜索操作人或对象标识"></div><select v-model="action" aria-label="操作类型"><option value="">全部操作</option><option v-for="item in actions" :key="item" :value="item">{{ actionNames[item] || item }}</option></select><input v-model="start" type="date" aria-label="起始日期"><input v-model="end" type="date" aria-label="截止日期"></div>
  <ResourceState :busy="busy" :error="error" :empty="!filtered.length" message="暂无符合条件的审计记录" @retry="reload"><div class="table-scroll"><table><thead><tr><th>操作</th><th>操作人</th><th>对象</th><th>时间</th><th>详情</th></tr></thead><tbody><tr v-for="row in filtered" :key="row.id"><td>{{ actionNames[String(row.action)] || row.action }}</td><td>{{ row.actor || row.actorName || row.actorId || '—' }}</td><td>{{ row.entityType || row.targetType || '—' }}<small>{{ row.entityId || row.targetId }}</small></td><td>{{ time(row.createdAt || row.occurredAt) }}</td><td><button class="link" @click="selected = row">查看</button></td></tr></tbody></table></div></ResourceState></section>
  <el-dialog :model-value="!!selected" title="审计详情" class="workspace-dialog" @update:model-value="!$event && (selected = null)"><RecordData :value="selected" /><div v-if="selected" class="dialog-actions"><button class="button" @click="selected = null">关闭</button></div></el-dialog>
</template>
