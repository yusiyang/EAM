<script setup lang="ts">
import { CircleAlert, Inbox, LoaderCircle } from 'lucide-vue-next'
withDefaults(defineProps<{ busy?: boolean; error?: string; empty?: boolean; message?: string }>(), { message: '暂无记录' })
defineEmits<{ retry: [] }>()
</script>
<template>
  <div v-if="busy" class="resource-state" role="status"><LoaderCircle class="spinner" :size="23" /><span>正在加载…</span></div>
  <div v-else-if="error" class="resource-state state-error" role="alert"><CircleAlert :size="23" /><strong>加载失败</strong><span>{{ error }}</span><button class="button" @click="$emit('retry')">重新加载</button></div>
  <div v-else-if="empty" class="resource-state"><Inbox :size="25" /><strong>{{ message }}</strong><slot name="empty" /></div>
  <slot v-else />
</template>
