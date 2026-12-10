<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Operations from '../Operations.vue'
import type { Collection } from '../fields'
const route = useRoute(), router = useRouter()
const tabs = [
  { key: 'projects', title: '项目台账' },
  { key: 'project-gates', title: '预审与预检' },
  { key: 'project-closeouts', title: '竣工归档' },
] as const
const active = computed<Collection>(() => tabs.find(tab => tab.key === route.query.tab)?.key || 'projects')
</script>

<template>
  <header class="page-heading"><div><h1>项目联动</h1><p>管理信息化项目及立项、上线预检、竣工归档记录。</p></div><RouterLink class="button" to="/governance">查看变更工单</RouterLink></header>
  <div class="tabs module-tabs" aria-label="项目管理"><button v-for="tab in tabs" :key="tab.key" :aria-pressed="active === tab.key" @click="router.replace({ query: { tab: tab.key } })">{{ tab.title }}</button></div>
  <Operations :collection="active" />
</template>
