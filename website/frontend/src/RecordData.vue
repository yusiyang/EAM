<script setup lang="ts">
import { isData } from './api'
import { label, text, time } from './ui'

defineProps<{ value: unknown; fields?: Record<string, string>; omit?: string[] }>()
const labels: Record<string, string> = { id: '标识', assetId: '资产标识', name: '名称', code: '编码', domain: '架构域', type: '类型', status: '状态', state: '状态', orgId: '机构', version: '版本', description: '说明', revision: '修订', createdAt: '创建时间', updatedAt: '更新时间', effectiveAt: '生效时间', sourceId: '源资产', targetId: '目标资产', reason: '原因', comment: '意见', decision: '处理决定', actor: '操作人', author: '申请人', action: '操作', history: '操作历史', attributes: '资产属性', relations: '关系', baselineId: '基线标识', projectId: '项目标识', ruleId: '规则编号', severity: '级别', message: '消息', result: '结果', evidence: '证据', stage: '阶段', path: '影响路径', depth: '影响深度' }
function display(key: string, item: unknown) {
  if (key.endsWith('At')) return time(item)
  if (['type', 'domain', 'status', 'state', 'severity', 'decision'].includes(key)) return label(item)
  return text(item)
}
</script>
<template>
  <dl v-if="isData(value) && Object.keys(value).some(key => !omit?.includes(key))" class="record-data">
    <template v-for="(item, key) in value" :key="key"><div v-if="!omit?.includes(String(key))"><dt>{{ fields?.[key] || labels[key] || key }}</dt><dd v-if="isData(item) || (Array.isArray(item) && item.some(isData))"><RecordData :value="item" :fields="fields" /></dd><dd v-else>{{ display(String(key), item) }}</dd></div></template>
  </dl>
  <ol v-else-if="Array.isArray(value) && value.length" class="record-stack"><li v-for="(item, index) in value" :key="index"><RecordData :value="item" :fields="fields" /></li></ol>
  <span v-else class="muted">{{ text(value) }}</span>
</template>
