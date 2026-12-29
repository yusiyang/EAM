<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import {
  api,
  download,
  errorText,
  getList,
  segment,
  type Asset,
  type GraphData,
  type RecordRow,
  type Data,
} from './api'
import { draft, escapeHtml as esc, flowSvg, saveReport } from './businessModel'
import { label, matches, time } from './ui'
import Operations from './Operations.vue'
import RecordData from './RecordData.vue'
import BpmnEditor from './BpmnEditor.vue'
import ModelSelect, { type ModelSelectOption } from './ModelSelect.vue'
const props = defineProps<{ graph: GraphData; scenario: boolean; editor: boolean; picker?: string[] }>()
const router = useRouter(),
  collection = props.scenario ? 'business-scenarios' : 'business-templates'
const endpoint = '/operations/' + collection,
  types = ['CAPABILITY', 'MARKET', 'PRODUCT', 'PROCESS', 'DOMAIN', 'BUSINESS_OBJECT', 'ENTITY']
const rows = ref<RecordRow[]>([]),
  templates = ref<RecordRow[]>([]),
  current = ref<RecordRow>(),
  preview = shallowRef<Asset[]>([])
const query = ref(''),
  filter = ref(''),
  part = ref(''),
  error = ref(''),
  busy = ref(false),
  mode = ref(''),
  code = ref(''),
  name = ref(''),
  data = ref<Data>({}),
  source = ref(''),
  selected = ref<string[]>([]),
  scope = ref('集团通用')
const byId = computed(() => new Map(props.graph.nodes.map((a) => [String(a.id), a])))
const visible = computed(() =>
  rows.value.filter(
    (r) =>
      (!filter.value || filter.value === r.data?.templateType || (filter.value === 'PROCESS' && r.data?.templateType === 'DOMAIN')) &&
      (!props.picker || (props.picker.includes(String(r.data?.templateType)) && r.status === 'PUBLISHED')) &&
      matches([r.name, r.code, r.data], query.value),
  ),
)
const refOf = (a: Asset) => `${a.id}:${a.version}`
const templateSelectOptions = computed<ModelSelectOption[]>(() =>
  templates.value.filter((t) => t.status === 'PUBLISHED').map((r) => ({ value: String(r.id), label: r.name || r.code || String(r.id) })),
)
function graphNodes() {
  return props.graph.nodes.filter((a) => types.includes(a.type))
}
const assetSelectOptions = computed<ModelSelectOption[]>(() =>
  graphNodes().map((a) => ({ value: refOf(a), label: `${label(a.type)} · ${a.name} v${a.version}` })),
)
const sourceSelectOptions = computed<ModelSelectOption[]>(() => {
  const list = assetSelectOptions.value.slice()
  if (source.value && !props.graph.nodes.some((a) => refOf(a) === source.value)) {
    list.push({ value: source.value, label: source.value })
  }
  return list
})
const templateValue = computed(() => String(data.value.templateId ?? ''))
function pickTemplate(value: string | number | boolean) { data.value = { ...data.value, templateId: String(value) } }
function pickSource(value: string | number | boolean) { source.value = String(value) }
async function read(path: string) {
  const out: RecordRow[] = []
  for (;;) {
    const page = await getList<RecordRow>(`${path}?limit=500&offset=${out.length}`)
    out.push(...page)
    if (page.length < 500) return out
  }
}
async function load() {
  busy.value = true
  error.value = ''
  try {
    rows.value = await read(endpoint)
    templates.value = props.scenario ? await read('/operations/business-templates') : rows.value
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
void load()
function start(action: string, row?: RecordRow) {
  mode.value = action
  current.value = row
  code.value = ''
  name.value = row?.name || ''
  error.value = ''
  data.value = { ...row?.data }
  selected.value = Array.isArray(data.value.participants) ? [...data.value.participants] : []
  source.value = String(data.value.modelRef || '')
  scope.value = Array.isArray(data.value.tags) ? String(data.value.tags[0] || '集团通用') : '集团通用'
}
async function save() {
  if (busy.value || !props.editor) return
  busy.value = true
  error.value = ''
  try {
    if (mode.value === 'reuse') {
      const a = preview.value[0]
      const d = await draft(a.type, code.value, name.value, a.attributes)
      await router.push({ path: '/modeling', query: { draft: String(d.id) } })
      return
    }
    let values: Data
    if (props.scenario) {
      values = { ...data.value, participants: selected.value }
      const process = selected.value.map((ref) => byId.value.get(ref.split(':')[0])).find((a) => a?.type === 'PROCESS')
      if (process) values.processAssetId = process.id
      else if (
        Array.isArray(current.value?.data?.participants) &&
        current.value?.data?.participants.some((v) => String(v).split(':')[0] === values.processAssetId)
      )
        delete values.processAssetId
    } else {
      const a = byId.value.get(source.value.split(':')[0])
      if (!a) throw new Error('请选择模板来源资产。')
      values = {
        templateType: a.type,
        modelRef: source.value,
        version: data.value.version,
        tags: [scope.value, ...(Array.isArray(data.value.tags) ? data.value.tags.slice(1) : [])],
      }
    }
    await api(endpoint, {
      method: 'POST',
      body: { code: code.value, name: name.value, description: current.value?.description || '', data: values },
    })
    mode.value = ''
    await load()
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
async function view(row: RecordRow) {
  busy.value = true
  error.value = ''
  preview.value = []
  current.value = row
  part.value = ''
  mode.value = 'view'
  try {
    const d = row.data || {},
      refs = props.scenario ? [...(Array.isArray(d.participants) ? d.participants : [])] : [d.modelRef]
    if (props.scenario && d.processAssetId && !refs.some((v) => String(v).split(':')[0] === d.processAssetId))
      refs.push(d.processAssetId)
    if (props.scenario && !refs.length) refs.push(templates.value.find((t) => t.id === d.templateId)?.data?.modelRef)
    const assets: Asset[] = [],
      missing: string[] = []
    for (const value of new Set(refs)) {
      const [id, v] = String(value).split(':'),
        a = byId.value.get(id) || props.graph.nodes.find((n) => n.code === id)
      if (!a) {
        missing.push(String(value))
        continue
      }
      const version = v && /^\d+$/.test(v) ? v : a.version
      const asset = await api<Asset>(`/modeling/assets/${segment(a.id)}?version=${segment(version)}`)
      if (!props.scenario && asset.type !== d.templateType) {
        missing.push(String(value))
        continue
      }
      assets.push(asset)
    }
    preview.value = assets
    if (missing.length) error.value = '未解析为业务资产的引用 · ' + missing.join('、')
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
const overview = computed(() => {
  const h = Math.max(160, preview.value.length * 68 + 60)
  return `<svg xmlns="http://www.w3.org/2000/svg" width="860" height="${h}" viewBox="0 0 860 ${h}" font-size="14"><text x="10" y="${h / 2}">${esc(current.value?.name)}</text>${preview.value.map((a, i) => `<path d="M210 ${h / 2} L330 ${i * 68 + 40}" stroke="#b23b3b"/><rect x="330" y="${i * 68 + 15}" width="510" height="50" rx="6" fill="#fff3f3" stroke="#b23b3b"/><text x="350" y="${i * 68 + 45}">${esc(label(a.type))} · ${esc(a.name)} · v${esc(a.version)}</text>`).join('')}</svg>`
})
function report() {
  saveReport(
    current.value?.name || '业务架构',
    overview.value +
      `<pre>${esc(JSON.stringify(current.value, null, 2))}</pre>` +
      preview.value
        .map(
          (a) =>
            `<article><h2>${esc(a.name)} · ${esc(a.code)}</h2>${flowSvg(a.attributes)}<pre>${esc(JSON.stringify(a, null, 2))}</pre></article>`,
        )
        .join(''),
  )
}
function picture() {
  download(new Blob([overview.value], { type: 'image/svg+xml' }), '场景架构.svg')
}
</script>
<template>
  <div class="button-row">
    <input type="search" placeholder="检索名称、编码或标签" aria-label="检索" v-model="query" /><button
      v-if="editor && !picker"
      class="button primary"
      @click="start('new')"
    >
      {{ scenario ? '新建场景' : '资产另存为模板' }}</button
    ><button class="button" :disabled="busy" @click="load">刷新</button>
  </div>
  <div v-if="!scenario && !picker" class="tabs">
    <button v-for="t in ['', ...types.filter(type => type !== 'DOMAIN')]" :key="t" :aria-pressed="filter === t" @click="filter = t">
      {{ t === 'PROCESS' ? '流程（含领域）' : t ? label(t) : '全部' }}
    </button>
  </div>
  <p v-if="busy" role="status">正在读取…</p>
  <p v-if="error && !mode" class="inline-error">{{ error }}</p>
  <div class="cards">
    <article v-for="r in visible" :key="r.id" class="panel padded">
      <small
        >{{ scenario ? r.data?.businessDomain : label(String(r.data?.templateType)) }} ·
        {{ label(r.status || '') }}</small
      >
      <h3>{{ r.name }}</h3>
      <p>{{ r.code }} · {{ r.data?.version || `修订 ${r.revision}` }} · {{ time(String(r.createdAt || '')) }}</p>
      <p>{{ r.data?.objective || r.description || r.data?.modelRef }}</p>
      <button class="link" :disabled="busy" @click="view(r)">预览与复用</button>
    </article>
  </div>
  <p v-if="!busy && !visible.length" class="muted">没有匹配记录</p>
  <details v-if="!picker">
    <summary>原始台账 · 编辑、评审与归档</summary>
    <Operations :collection="collection" @changed="load" />
  </details>
  <el-dialog
    :model-value="!!mode"
    :title="mode === 'view' ? current?.name : '新建' + (mode === 'reuse' ? '资产草稿' : scenario ? '场景' : '模板')"
    width="min(860px,96vw)"
    append-to-body
    @close="mode = ''"
  >
    <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
    <template v-if="mode === 'view' && current">
      <RecordData :value="current.data || {}" />
      <div class="button-row">
        <button v-if="editor && !picker" class="button" :disabled="busy" @click="start('copy', current)">
          {{ scenario ? '复制场景' : '另存模板' }}</button
        ><button
          v-if="editor && !scenario && current.status === 'PUBLISHED' && preview.length"
          class="button primary"
          @click="start('reuse', current)"
        >
          复用为资产草稿
        </button>
        <button v-if="preview.length" class="button" @click="report">导出图纸与台账 HTML</button
        ><button v-if="scenario && preview.length" class="button" @click="picture">导出总图 SVG</button>
      </div>
      <div v-if="scenario" class="tabs">
        <button
          v-for="t in ['', 'PROCESS', 'PRODUCT', 'CAPABILITY']"
          :key="t"
          :aria-pressed="part === t"
          @click="part = t"
        >
          {{ t ? label(t) : '场景总览' }}
        </button>
      </div>
      <div v-if="scenario && !part && preview.length" class="table-scroll" v-html="overview"></div>
      <article v-for="a in preview.filter((a) => !part || part === a.type)" :key="a.id">
        <h3>{{ a.name }} · v{{ a.version }}</h3>
        <BpmnEditor v-if="a.attributes.flow" :model-value="a.attributes" readonly /><RecordData
          :value="a.attributes"
          :omit="['flow']"
        />
      </article>
    </template>
    <form v-else-if="mode" @submit.prevent="save">
      <label>新编码<input v-model.trim="code" required maxlength="64" /></label
      ><label>名称<input v-model.trim="name" required /></label>
      <template v-if="scenario"
        ><label>板块<input required v-model.trim="data.businessDomain" /></label
        ><label>目标<input required v-model.trim="data.objective" /></label>
        <label
          >关联模板<ModelSelect variant="field" :model-value="templateValue" :options="templateSelectOptions" aria-label="关联模板" @update:model-value="pickTemplate($event)" /></label
        >
        <label
          >参与资产（可多选，保留版本）<select multiple v-model="selected" size="9">
            <option v-for="a in graph.nodes.filter((a) => types.includes(a.type))" :key="a.id" :value="refOf(a)">
              {{ label(a.type) }} · {{ a.name }} v{{ a.version }}
            </option>
            <option v-for="v in selected.filter((v) => !graph.nodes.some((a) => refOf(a) === v))" :key="v" :value="v">
              历史引用 · {{ v }}
            </option>
          </select></label
        >
      </template>
      <template v-else-if="mode !== 'reuse'"
        ><label
          >来源资产<ModelSelect variant="field" :model-value="source" :options="sourceSelectOptions" aria-label="来源资产" @update:model-value="pickSource($event)" /></label
        ><label>模板版本<input required v-model.trim="data.version" /></label
        ><label>适用范围标签<input required v-model.trim="scope" /></label
      ></template>
      <button class="button primary" :disabled="busy">
        {{ mode === 'reuse' ? '创建草稿并进入评审' : '保存为草稿' }}
      </button>
    </form>
  </el-dialog>
</template>
<style scoped>
.cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(245px, 1fr));
  gap: 12px;
}
.cards article,
form {
  display: grid;
  gap: 10px;
  overflow-wrap: anywhere;
}
.button-row input {
  max-width: 300px;
}
summary {
  cursor: pointer;
}
form :is(input, select) {
  width: 100%;
}
select[multiple] {
  height: 220px;
}
.button-row {
  margin: 10px 0;
}
</style>
