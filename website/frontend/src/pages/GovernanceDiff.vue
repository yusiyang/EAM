<script setup lang="ts">
import { computed } from 'vue'
import { isData } from '../api'
const props=defineProps<{before:unknown;after:unknown;title?:string}>()
const rows=computed(()=>{
  const changes:{path:string;left:unknown;right:unknown}[]=[]
  function visit(left:unknown,right:unknown,path:string) {
    if (left===right) return
    if (Array.isArray(left) && Array.isArray(right)) {
      for(let i=0;i<Math.max(left.length,right.length);i++) visit(left[i],right[i],`${path}[${i+1}]`)
    } else if (isData(left) && isData(right)) {
      for(const key of new Set([...Object.keys(left),...Object.keys(right)])) visit(Object.hasOwn(left,key)?left[key]:undefined,Object.hasOwn(right,key)?right[key]:undefined,path?path+'.'+key:key)
    } else changes.push({path,left,right})
  }
  visit(props.before,props.after,'')
  return changes
})
const value=(v:unknown)=>v===undefined?'（无）':JSON.stringify(v,null,2)
</script>
<template>
  <details v-if="rows.length" :open="!title" class="expand-record">
    <summary>{{ title || '字段、模型与关系' }} · {{ rows.length }} 处差异</summary>
    <div class="table-scroll"><table><thead><tr><th>字段路径</th><th>对照值</th><th>目标值</th></tr></thead><tbody>
      <tr v-for="(row,i) in rows" :key="i"><td>{{ row.path }}</td><td><pre>{{ value(row.left) }}</pre></td><td><pre>{{ value(row.right) }}</pre></td></tr>
    </tbody></table></div>
  </details>
  <p v-else-if="!title" class="muted">无字段差异</p>
</template>
<style scoped>
table {table-layout:fixed;width:100%;min-width:600px} td,pre {white-space:pre-wrap;overflow-wrap:anywhere} pre {margin:0;color:var(--danger,#b42318);background:rgba(204,30,30,.055);padding:8px;max-height:240px;overflow:auto}
</style>
