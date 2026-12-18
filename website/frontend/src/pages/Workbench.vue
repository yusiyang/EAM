<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute } from 'vue-router'
import { getList,errorText,type Asset,type RecordRow } from '../api'
import { titles } from '../navigation'
import GovernanceAnalysis from './GovernanceAnalysis.vue'
import Cockpit from './Cockpit.vue'
import PersonalWorkspace from './PersonalWorkspace.vue'
import ApprovalCenter from './ApprovalCenter.vue'
import PersonalLedger from './PersonalLedger.vue'
const headings:Record<string,string>={overview:titles[299],risks:titles[306],pending:titles[311],workspace:titles[316],progress:titles[321],history:titles[326],messages:titles[331]}
const route=useRoute()
const tab=computed(()=>Object.hasOwn(headings,String(route.query.tab))?String(route.query.tab):'overview')
const records=shallowRef<RecordRow[]>([]),changes=shallowRef<RecordRow[]>([]),assets=shallowRef<Asset[]>([])
const failure=ref(''),busy=ref(false)
let ticket=0
async function load(){
  const turn=++ticket, risk=tab.value==='risks'
  busy.value=false;failure.value=''
  if(!risk&&tab.value!=='progress')return
  busy.value=true
  try {
    const result=await Promise.all([getList<RecordRow>(risk?'/operations/risks':'/projects'),risk?[]:getList<RecordRow>('/governance/changes'),getList<Asset>('/modeling/assets?projection=summary')])
    if(turn===ticket){records.value=result[0];changes.value=result[1];assets.value=result[2]}
  }catch(e){if(turn===ticket)failure.value=errorText(e)}finally{if(turn===ticket)busy.value=false}
}
watch(tab,load,{immediate:true})
</script>
<template>
  <div class="dash-head"><h1>{{ headings[tab] }}</h1><div v-if="tab==='overview'" class="button-row"><RouterLink to="/reports?tab=summary" class="button">统计与导出</RouterLink><RouterLink to="/modeling?new=1" class="button primary">新建资产</RouterLink></div></div>
  <p v-if="busy" role="status">正在加载台账…</p>
  <p v-else-if="failure" role="alert">{{ failure }} <button @click="load">重试</button></p>
  <GovernanceAnalysis v-else-if="tab==='risks'||tab==='progress'" :key="tab" :mode="tab" :records="records" :changes="changes" :assets="assets" @changed="load" />
  <PersonalLedger v-else-if="tab==='history'||tab==='messages'" :key="tab" :messages="tab==='messages'" />
  <PersonalWorkspace v-else-if="tab==='workspace'" />
  <ApprovalCenter v-else-if="tab==='pending'" />
  <Cockpit v-else />
</template>
<style scoped>
.dash-head{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:12px;margin-bottom:16px}.dash-head h1{font-size:22px;margin:0}
</style>
