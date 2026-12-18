<script setup lang="ts">
import type * as echarts from 'echarts'
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

const props = withDefaults(defineProps<{ option: echarts.EChartsOption; height?: string; label?: string }>(), {
  height: '240px',
  label: '数据图表',
})
const el = ref<HTMLDivElement>()
let chart: echarts.ECharts | undefined
let observer: ResizeObserver | undefined

const loadFailed = ref(false)
onMounted(async () => {
  const module = await import('echarts').catch(() => { loadFailed.value = true })
  if (!module || !el.value) return
  chart = module.init(el.value)
  chart.setOption(props.option)
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(el.value)
})
watch(() => props.option, option => chart?.setOption(option, true), { deep: true })
onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
  chart = undefined
})
</script>

<template>
  <p v-if="loadFailed" role="alert">图表加载失败，请刷新重试。</p>
  <div v-else ref="el" class="chart" :style="{ height }" role="img" :aria-label="label" />
</template>
