<script setup lang="ts">
import {onBeforeUnmount,ref,watch} from 'vue'
import type {Tile} from './ReportStudio.vue'
import {studio} from './ReportLibrary.vue'
import {api,errorText} from '../api'
const props=defineProps<{tile:Tile}>()
const url=ref(''),error=ref('')
let version=0,timer:number
function refresh(){
  const current=++version;clearTimeout(timer);error.value=''
  timer=window.setTimeout(async()=>{
    try{
      const {blob}=await api<{blob:Blob}>(studio+'/image?tile=true',{method:'POST',body:{name:'预览',tiles:[props.tile]},file:true})
      if(current!==version)return
      URL.revokeObjectURL(url.value);url.value=URL.createObjectURL(blob.slice(0,blob.size,'image/png'))
    }catch(e){if(current===version)error.value=errorText(e)}
  },300)
}
watch(()=>props.tile,refresh,{deep:true,immediate:true})
onBeforeUnmount(()=>{version++;clearTimeout(timer);URL.revokeObjectURL(url.value)})
</script>
<template><p v-if="error" class="inline-error">{{error}}<button class="button" @click="refresh">重试</button></p><img v-else-if="url" :src="url" :alt="tile.title" draggable="false"><p v-else class="empty-mini">正在生成图表…</p></template>
<style scoped>img{width:100%;display:block;aspect-ratio:2}</style>
