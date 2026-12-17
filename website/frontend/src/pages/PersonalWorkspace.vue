<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, errorText, newId, segment } from '../api'
import { favorites } from '../favorites'
import { assetLink, available, blocks, defaults, permitted, readViews, readWorkspace, shortcuts, tile, workspacePath, type Bookmark, type View, type Workspace } from './cockpit'

const config = ref<Workspace>({layout:defaults(),groups:[],links:[]})
const ready = ref(false), saving = ref(false), message = ref(''), failure = ref('')
const views = ref<View[]>([]), folder = ref('*'), groupName = ref(''), destination = ref('')
const selected = ref<string[]>([]), keyword = ref(''), source = ref('asset'), candidates = ref<Bookmark[]>([])
const searching = ref(false), searchError = ref('')
const visible = computed(() => config.value.links.filter(l => permitted(l.to) && (folder.value==='*' || l.folder===folder.value)))
const folders = computed(() => config.value.groups.map(g => {
  let path = g.name, id = g.parent
  const seen = new Set([g.id])
  while (id && !seen.has(id)) {
    seen.add(id)
    const parent = config.value.groups.find(f => f.id===id)
    if (!parent) break
    path = `${parent.name} / ${path}`; id = parent.parent
  }
  return {id:g.id,path}
}).sort((a,b) => a.path.localeCompare(b.path,'zh')))
const palette = computed(() => Object.keys(blocks).filter(available))
const locationOf = (key:string) => config.value.layout.findIndex(t=>t.key===key)
function dirty() { message.value = '有未保存的修改' }
function place(key:string,index:number) {
  if (!palette.value.includes(key)) return
  const list = config.value.layout, old = locationOf(key)
  const item = old < 0 ? tile(key) : list.splice(old,1)[0]
  list.splice(Math.max(0,index),0,item); dirty()
}
function toggle(key:string) {
  const i = locationOf(key)
  if (i < 0) place(key,config.value.layout.length)
  else { config.value.layout.splice(i,1); dirty() }
}
function drag(event:DragEvent,key:string) { event.dataTransfer?.setData('text/plain',key) }
function drop(event:DragEvent,index:number) { place(event.dataTransfer?.getData('text/plain') || '',index) }
function reset() { config.value.layout = defaults(); dirty() }
function choose(id:string) { folder.value = id; selected.value = [] }
function createGroup() {
  const name = groupName.value.trim(), parent = folder.value==='*' ? '' : folder.value
  if (!name) return
  if (config.value.groups.some(g=>g.parent===parent && g.name===name)) { message.value = '该层级已有同名分组'; return }
  const id = newId()
  config.value.groups.push({id,name,parent}); choose(id); groupName.value = ''; dirty()
}
function deleteGroup() {
  const id = folder.value
  if (!id || id==='*') return
  config.value.groups = config.value.groups.filter(g=>g.id!==id)
  for (const g of config.value.groups) if (g.parent===id) g.parent=''
  for (const l of config.value.links) if (l.folder===id) l.folder=''
  choose('*'); dirty()
}
function move(target:string|null) {
  const set = new Set(selected.value)
  if (target===null) config.value.links = config.value.links.filter(l=>!set.has(l.to))
  else for (const item of config.value.links) if (set.has(item.to)) item.folder = target
  selected.value = []; dirty()
}
function add(item:Bookmark) {
  if (config.value.links.some(l=>l.to===item.to)) return
  config.value.links.push({...item,folder:folder.value==='*'?'':folder.value}); dirty()
}
let searchId = 0
async function search() {
  const token = ++searchId, kind = source.value, q = keyword.value.trim()
  candidates.value = []; searchError.value = ''; searching.value = true
  try {
    let results:Bookmark[] = []
    if (kind==='page') results = shortcuts.filter(([name,to])=>permitted(to) && name.includes(q)).map(([name,to])=>({name,to,folder:''}))
    else if (kind==='diagram') {
      const data = await api<{items:{id:string;name:string}[]}>(`/er/diagrams?page=1&pageSize=30&keyword=${segment(q)}`)
      results = data.items.map(d=>({name:d.name,to:`/er/diagrams/${segment(d.id)}`,folder:''}))
    } else {
      const ids = favorites.value.map(a=>a.id)
      const query = kind==='star' ? `ids=${ids.map(segment).join(',')}` : `keyword=${segment(q)}`
      const assets = kind==='star' && !ids.length ? [] : await api<{id:string;name:string;domain:string}[]>(`/workbench/cockpit/assets?${query}`)
      results = assets.map(a=>({name:a.name,to:assetLink(a),folder:''}))
    }
    if (token===searchId) candidates.value = results
  } catch (e) { if (token===searchId) searchError.value = errorText(e) }
  finally { if (token===searchId) searching.value = false }
}
async function load() {
  failure.value = ''
  try {
    config.value = await readWorkspace(); ready.value = true
    config.value.layout = config.value.layout.filter(t => available(t.key))
    await search()
  } catch (e) { failure.value = errorText(e) }
}
async function save() {
  saving.value = true; message.value = ''
  try {
    await api(workspacePath,{method:'PUT',body:config.value})
    message.value = '已保存，进入驾驶舱查看首页布局'
  } catch (e) { message.value = errorText(e) }
  finally { saving.value = false }
}
onMounted(() => {
  load()
  readViews().then(v=>views.value=v).catch(e=>message.value=errorText(e))
})
</script>
<template>
  <div class="personal">
    <div v-if="failure" class="panel" role="alert">{{ failure }} <button @click="load">重试</button></div>
    <p v-else-if="!ready">正在读取个人配置…</p>
    <fieldset v-else :disabled="saving">
      <div class="bar panel"><strong>个人工作空间</strong><span role="status">{{ message }}</span>
        <RouterLink to="/workbench?tab=overview" class="link">查看驾驶舱</RouterLink><button @click="reset">恢复默认布局</button>
        <button class="primary" :disabled="!config.layout.length" @click="save">{{ saving?'保存中…':'保存布局与收藏' }}</button>
      </div>
      <div class="columns">
        <section class="panel pool"><h2>组件素材</h2><p>拖入画布，或点击显示与隐藏</p>
          <button v-for="key in palette" :key="key" draggable="true" :aria-pressed="locationOf(key)>=0" @dragstart="drag($event,key)" @click="toggle(key)">{{ blocks[key] }} <small>{{ locationOf(key)>=0?'隐藏':'添加' }}</small></button>
        </section>
        <section class="panel"><h2>首页画布</h2><p>拖动组件排序，宽度按四列网格设置。窄屏自动换行。</p>
          <div class="canvas" @dragover.prevent @drop.prevent="drop($event,config.layout.length)">
            <div v-for="(t,i) in config.layout" :key="t.key" class="tile" :style="{'--span':t.width}" draggable="true" @dragstart="drag($event,t.key)" @dragover.prevent @drop.stop.prevent="drop($event,i)">
              <strong>{{ blocks[t.key] }}</strong>
              <select v-model.number="t.width" :aria-label="blocks[t.key]+'宽度'" @change="dirty"><option v-for="w in 4" :value="w" :key="w">{{ w }} 列</option></select>
              <div class="controls"><button class="link" :disabled="i===0" :aria-label="'前移'+blocks[t.key]" @click="place(t.key,i-1)">前移</button><button class="link" :disabled="i===config.layout.length-1" :aria-label="'后移'+blocks[t.key]" @click="place(t.key,i+1)">后移</button><button class="link" @click="toggle(t.key)">隐藏</button></div>
            </div>
            <p v-if="!config.layout.length">请至少添加一个组件</p>
          </div>
          <h2>复合筛选视图</h2><p>在驾驶舱组合筛选并保存，点击下方名称加载。</p>
          <RouterLink v-for="v in views" :key="v.name" class="button" :to="{path:'/workbench',query:{tab:'overview',view:v.name}}">{{ v.name }}</RouterLink>
          <RouterLink class="link" to="/workbench?tab=overview">管理视图</RouterLink>
        </section>
        <section class="panel library"><h2>收藏分组</h2>
          <select :value="folder" aria-label="当前分组" @change="choose(($event.target as HTMLSelectElement).value)"><option value="*">全部收藏</option><option value="">未分组</option><option v-for="g in folders" :key="g.id" :value="g.id">{{ g.path }}</option></select>
          <div class="controls"><input v-model="groupName" maxlength="32" aria-label="分组名称" placeholder="项目或业务域" @keyup.enter="createGroup"><button @click="createGroup">{{ folder && folder!=='*'?'建子组':'新建分组' }}</button></div>
          <button v-if="folder && folder!=='*'" class="link" @click="deleteGroup">删除本组，保留收藏和子组</button>
          <div class="scroller"><label v-for="l in visible" :key="l.to"><input v-model="selected" type="checkbox" :value="l.to" :aria-label="l.name"><RouterLink :to="l.to" class="link">{{ l.name }}</RouterLink><small>{{ folders.find(g=>g.id===l.folder)?.path || '未分组' }}</small></label><p v-if="!visible.length">本组暂无收藏</p></div>
          <div v-if="visible.length" class="controls"><button class="link" @click="selected=selected.length===visible.length?[]:visible.map(l=>l.to)">{{ selected.length===visible.length?'取消全选':'全选' }}</button>
            <select v-model="destination" aria-label="移动目标"><option value="">未分组</option><option v-for="g in folders" :key="g.id" :value="g.id">{{ g.path }}</option></select></div>
          <div v-if="selected.length" class="controls"><button @click="move(destination)">移入 ({{ selected.length }})</button><button @click="move('')">移出</button><button @click="move(null)">取消收藏</button></div>
          <h2>添加至当前组</h2>
          <select v-model="source" aria-label="资源类型" @change="keyword='';search()"><option value="asset">资产台账</option><option value="star">本机星标资产</option><option value="diagram">ER 架构图纸</option><option value="page">建模画布、报表与功能入口</option></select>
          <div v-if="source!=='star'" class="controls"><input v-model="keyword" aria-label="搜索资源" placeholder="名称关键词" @keyup.enter="search"><button @click="search">查询</button></div>
          <p v-if="searching">查询中…</p><p v-else-if="searchError" role="alert">{{ searchError }}</p><p v-else-if="!candidates.length">未找到可用资源</p><p v-else-if="candidates.length===30">显示前 30 项，可细化关键词</p>
          <div class="scroller"><div v-for="item in candidates" :key="item.to" class="controls"><RouterLink :to="item.to">{{ item.name }}</RouterLink><small v-if="config.links.some(l=>l.to===item.to)">已收藏</small><button v-else class="link" @click="add(item)">收藏</button></div></div>
        </section>
      </div>
    </fieldset>
  </div>
</template>
<style scoped>
.personal{container-type:inline-size}fieldset{border:0;margin:0;padding:0;min-width:0}.columns{display:grid;grid-template-columns:185px minmax(0,1fr) minmax(280px,28%);gap:12px;margin-top:12px;align-items:start}.panel{padding:14px;min-width:0;margin:0}.bar,.controls,label,.pool button{display:flex;align-items:center;flex-wrap:wrap;gap:8px}.bar{flex-direction:row}.bar strong,.controls a{margin-right:auto}.pool button{width:100%;justify-content:space-between;margin-top:6px;cursor:grab;height:auto;white-space:normal}.pool button[aria-pressed=true]{border-color:var(--line);background:var(--selected-surface)}.canvas{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px;min-height:100px}.tile{grid-column:span var(--span);padding:10px;border:1px dashed #d7b7b7;border-radius:8px;background:var(--canvas);cursor:grab;overflow-wrap:anywhere}.tile select,.library>select{width:100%;margin:8px 0}.controls input,.controls select{min-width:80px;flex:1}.controls{margin:5px 0}.scroller{max-height:290px;overflow:auto;margin:10px 0}.scroller>*{padding:6px 0;border-bottom:1px solid var(--line);overflow-wrap:anywhere}.scroller a{white-space:normal;max-width:100%}h2{font-size:15px}h2:not(:first-child){margin:18px 0 6px}small,p{color:var(--muted);font-size:12px}select,input{min-width:0;max-width:100%}.tile button{font-size:12px;padding:0}@container(max-width:1080px){.columns{grid-template-columns:1fr}.pool button{width:auto;margin-right:6px;display:inline-flex}}@container(max-width:540px){.canvas{grid-template-columns:repeat(2,minmax(0,1fr))}.tile{grid-column:span min(2,var(--span))}}
</style>
