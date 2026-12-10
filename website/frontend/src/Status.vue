<script setup lang="ts">
import { label, tone } from './ui'
defineProps<{ value: unknown }>()
</script>
<template><span class="status" :class="tone(value)"><i aria-hidden="true"></i>{{ label(value) }}</span></template>
