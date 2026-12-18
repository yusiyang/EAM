<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { ECharts, EChartsOption } from 'echarts'
import { charts, text, percent, type Summary } from './cockpit'
const props = defineProps<{ kind:string; result:Summary }>()
const emit = defineEmits<{ drill:[key:string,value:string] }>()
const container = ref<HTMLElement>()
let chart:ECharts | undefined, observer:ResizeObserver | undefined
const seriesKeys = computed(() => props.kind === 'trend' ? ['added','retired'] : [props.kind])
const names = computed(() => Object.keys(props.result.charts[seriesKeys.value[0]]))
const legend = (key:string) => key === 'added' ? '新增' : key === 'retired' ? '退役' : charts[key]
const option = computed<EChartsOption>(() => {
  const key = props.kind, data = props.result.charts, trend = key === 'trend', pie = ['domain','classification','adaptation'].includes(key)
  const common:EChartsOption = { animation:false, color:['#bf171c','#e29935','#58718e','#46887b','#935674','#9dabad'],
    tooltip:{ trigger:'item', renderMode:'richText', confine:true }, aria:{enabled:true} }
  if (pie) return { ...common, legend:{type:'scroll',bottom:0}, series:[{type:'pie',name:charts[key],radius:['38%','68%'],center:['50%','44%'],
    label:{show:false}, tooltip:{formatter:'{b}  {c} 项 ({d}%)'},data:names.value.map(n => ({name:text(key,n),value:data[key][n]}))}] }
  return { ...common, legend:{show:trend}, grid:{left:8,right:14,top:36,bottom:8,containLabel:true},
    xAxis:{type:'category',data:names.value.map(n => text(key,n)),axisLabel:{hideOverlap:true,rotate:22}},
    yAxis:{type:'value',minInterval:1}, series:seriesKeys.value.map(k => ({type:trend?'line':'bar',name:legend(k),barMaxWidth:38,symbolSize:9,
      data:names.value.map(n => data[k][n]),label:{show:key==='riskType',position:'top',formatter:(p:{value:unknown}) => percent(Number(p.value),props.result.metrics.total)}})) }
})
function save() {
  if (!chart) return
  const a = document.createElement('a')
  a.href = chart.getDataURL({pixelRatio:3,backgroundColor:'#fff'})
  a.download = `${charts[props.kind]}.png`
  a.click()
}
const loadFailed = ref(false), ready = ref(false)
onMounted(async () => {
  const module = await import('echarts').catch(() => { loadFailed.value = true })
  if (!module || !container.value) return
  chart = module.init(container.value)
  chart.setOption(option.value)
  ready.value = true
  chart.on('click', p => { if (p.componentType === 'series') emit('drill',seriesKeys.value[p.seriesIndex || 0],names.value[p.dataIndex]) })
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(container.value!)
})
watch(option, next => chart?.setOption(next,true))
onBeforeUnmount(() => { observer?.disconnect(); chart?.dispose() })
</script>
<template>
  <div class="card-head"><h2>{{ charts[kind] }}</h2><button class="link" :disabled="!names.length || !ready" @click="save">导出 PNG</button></div>
  <p v-if="loadFailed" role="alert">图表加载失败，请刷新重试。</p>
  <div ref="container" style="height:232px" v-show="names.length && !loadFailed" />
  <p v-if="!names.length">当前范围无记录</p>
  <details v-else><summary>查看数值与下钻</summary>
    <div v-for="k in seriesKeys" :key="k"><button v-for="n in names" :key="n" class="link" @click="emit('drill',k,n)">{{ kind==='trend' ? legend(k) : '' }} {{ text(k,n) }} · {{ result.charts[k][n] }} {{ kind==='trend' ? '' : percent(result.charts[k][n],result.metrics.total) }}</button></div>
  </details>
</template>
<style scoped>summary{cursor:pointer;color:var(--muted);font-size:12px}details,p{padding:10px 14px}details button{margin:6px}</style>
