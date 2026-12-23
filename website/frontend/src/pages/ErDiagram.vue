<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Download, Edit3, Save, Search, X } from 'lucide-vue-next'
import { api, downloadAuthorized, errorText, segment, user } from '../api'
import { label } from '../ui'
import RelationPanel from '../RelationPanel.vue'

type Row = Record<string, any>
const route = useRoute(), router = useRouter()
const diagramId = computed(() => String(route.params.id))
const baselineId = computed(() => typeof route.query.baselineId === 'string' ? route.query.baselineId : '')
const originAssetId = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
const contextual = computed(() => route.query.from === 'entity' && !!originAssetId.value)
const backTarget = computed(() => contextual.value ? { path: '/business', query: { tab: 'entity', asset: originAssetId.value } } : '/er?tab=diagrams')
const diagram = ref<Row | null>(null), pages = ref<Row[]>([]), pageIndex = ref(0)
const busy = ref(false), error = ref(''), message = ref('')
const canEdit = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const editing = ref(false), saving = ref(false)
const selectedKey = ref(''), search = ref(''), showFields = ref(true), zoom = ref(0.72), viewMode = ref<'source' | 'model'>('source')
const showDiff = ref(false), baselines = ref<Row[]>([]), fromBaseline = ref(''), toBaseline = ref(''), diff = ref<Row | null>(null), diffBusy = ref(false)
const draftPayload = ref<Row | null>(null)
const canvasScroll = ref<HTMLElement | null>(null)
let drag: { key: string; startX: number; startY: number; cardX: number; cardY: number } | null = null

const page = computed<Row>(() => pages.value[pageIndex.value] || { cards: [], edges: [] })
const cards = computed(() => (page.value.cards || []) as Row[])
const visibleCards = computed(() => {
  const query = search.value.trim().toLowerCase()
  return cards.value.filter(card => viewMode.value === 'source' || card.entityId != null).filter(card => !query || [card.title, ...(card.fields || []).map((f: Row) => f.name)].some(value => String(value || '').toLowerCase().includes(query)))
})
const bounds = computed(() => {
  const list = cards.value.map(card => ({ x: Number(card.bbox?.x || 0), y: Number(card.bbox?.y || 0), w: Math.max(260, Number(card.bbox?.w || 260)), h: Math.max(130, Number(card.bbox?.h || 130)) }))
  if (!list.length) return { minX: 0, minY: 0, width: 900, height: 600 }
  const minX = Math.min(...list.map(item => item.x)) - 40, minY = Math.min(...list.map(item => item.y)) - 40
  const maxX = Math.max(...list.map(item => item.x + item.w)) + 40, maxY = Math.max(...list.map(item => item.y + item.h)) + 40
  return { minX, minY, width: Math.max(600, maxX - minX), height: Math.max(400, maxY - minY) }
})
const positionedCards = computed<Row[]>(() => visibleCards.value.map(card => {
  const box = card.bbox || {}
  return {
    ...card,
    left: Math.max(260, Number(box.w || 260)),
    top: Math.max(130, Number(box.h || 130)),
    x: Number(box.x || 0) - bounds.value.minX,
    y: Number(box.y || 0) - bounds.value.minY,
  }
}))
const cardByKey = computed(() => new Map(cards.value.map(card => [String(card.key), card])))
const edgeLines = computed(() => (page.value.edges || []).filter((edge: Row) => edge.entityEdge !== false && cardByKey.value.has(String(edge.sourceKey)) && cardByKey.value.has(String(edge.targetKey))).map((edge: Row) => {
  const s = cardByKey.value.get(String(edge.sourceKey)) as Row, t = cardByKey.value.get(String(edge.targetKey)) as Row
  const sb = s.bbox || {}, tb = t.bbox || {}
  return {
    id: `${edge.id}-${edge.occurrence}`,
    x1: Number(sb.x || 0) - bounds.value.minX + Math.max(260, Number(sb.w || 260)) / 2,
    y1: Number(sb.y || 0) - bounds.value.minY + Math.max(130, Number(sb.h || 130)) / 2,
    x2: Number(tb.x || 0) - bounds.value.minX + Math.max(260, Number(tb.w || 260)) / 2,
    y2: Number(tb.y || 0) - bounds.value.minY + Math.max(130, Number(tb.h || 130)) / 2,
    label: edge.label || edge.cardinality || '',
  }
}))
const selectedCard = computed(() => cards.value.find(card => String(card.key) === selectedKey.value) || null)
function focusSelectedCard() {
  const scroller = canvasScroll.value
  const card = positionedCards.value.find((item: Row) => String(item.key) === selectedKey.value)
  if (!scroller || !card) return
  scroller.scrollTo({
    left: Math.max(0, (card.x + card.left / 2) * zoom.value - scroller.clientWidth / 2),
    top: Math.max(0, (card.y + card.top / 2) * zoom.value - scroller.clientHeight / 2),
    behavior: 'auto',
  })
}
const fieldsText = computed({
  get: () => (selectedCard.value?.fields || []).map((field: Row) => `${field.pk ? 'PK ' : ''}${field.fk ? 'FK ' : ''}${field.name}`).join('\n'),
  set: (value: string) => {
    if (!selectedCard.value) return
    selectedCard.value.fields = value.split('\n').map(line => line.trim()).filter(Boolean).map((line, ordinal) => ({
      name: line.replace(/^(PK|FK)\s+/i, '').trim(), pk: /^PK\s+/i.test(line), fk: /^FK\s+/i.test(line), ordinal: ordinal + 1, type: null, definition: null,
    }))
  },
})

async function load() {
  busy.value = true; error.value = ''; message.value = ''
  try {
    const result = await api<Row>(`/er/diagrams/${segment(diagramId.value)}${baselineId.value ? `?baselineId=${segment(baselineId.value)}` : ''}`, { timeout: 120000 })
    diagram.value = result
    pages.value = JSON.parse(JSON.stringify(result.pages || []))
    draftPayload.value = JSON.parse(JSON.stringify(result.pages ? (() => {
      const stored = (result.payload || {}) as Row
      return stored
    })() : {}))
    // Keep original payload object for saving; update its pages from mutated copy on save.
    const queryPage = Number(route.query.page || 1)
    if (queryPage >= 1 && queryPage <= pages.value.length) pageIndex.value = queryPage - 1
    selectedKey.value = typeof route.query.occurrence === 'string' ? route.query.occurrence : ''
    if (!selectedKey.value && cards.value.length) selectedKey.value = String(cards.value[0].key)
    await nextTick()
    requestAnimationFrame(focusSelectedCard)
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = false }
}
async function loadBaselines() {
  try { baselines.value = await api<Row[]>('/governance/baselines') } catch { baselines.value = [] }
  if (baselines.value.length && !toBaseline.value) { toBaseline.value = String(baselines.value[0].id); fromBaseline.value = String(baselines.value[1]?.id || baselines.value[0].previousId || '') }
}
async function runDiff() {
  if (!fromBaseline.value || !toBaseline.value) { error.value = '请选择两个基线进行对比。'; return }
  diffBusy.value = true; error.value = ''
  try {
    diff.value = await api<Row>(`/er/diagrams/${segment(diagramId.value)}/diff?fromBaselineId=${segment(fromBaseline.value)}&toBaselineId=${segment(toBaseline.value)}`)
  } catch (failure) { error.value = errorText(failure) } finally { diffBusy.value = false }
}
function selectCard(card: Row) { selectedKey.value = String(card.key) }
function onPointerDown(event: PointerEvent, card: Row) {
  if (!editing.value) return
  const target = event.target as HTMLElement
  if (target.closest('textarea,button,input')) return
  selectCard(card)
  drag = { key: String(card.key), startX: event.clientX, startY: event.clientY, cardX: Number(card.bbox?.x || 0), cardY: Number(card.bbox?.y || 0) }
  ;(event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId)
}
function onPointerMove(event: PointerEvent) {
  if (!drag) return
  const card = cards.value.find(item => String(item.key) === drag!.key)
  if (!card) return
  card.bbox = { ...(card.bbox || {}), x: drag.cardX + (event.clientX - drag.startX) / zoom.value, y: drag.cardY + (event.clientY - drag.startY) / zoom.value }
}
function onPointerUp() { drag = null }
async function saveDraft() {
  if (!diagram.value) return
  saving.value = true; error.value = ''
  try {
    const payload = JSON.parse(JSON.stringify(diagram.value.payload || {}))
    payload.pages = JSON.parse(JSON.stringify(pages.value))
    payload.title = diagram.value.name; payload.topic = diagram.value.payload?.topic || payload.topic
    const stableKey = `topic:${String(payload.topic || '').replace(/\s+/g, '').replace(/（/g, '(').replace(/）/g, ')')}`
    const draft = await api<Row>('/er/drafts', { method: 'POST', body: { kind: 'DIAGRAM', stableKey, name: diagram.value.name, reason: '在线维护ER图纸', payload } })
    message.value = '已保存为ER草稿批次，请提交评审后发布。'
    await router.push({ path: '/er', query: { tab: 'batches', batch: draft.id } })
  } catch (failure) { error.value = errorText(failure) } finally { saving.value = false }
}
async function exportFile(format: string) {
  try { await downloadAuthorized(`/er/diagrams/${segment(diagramId.value)}/export?format=${segment(format)}${baselineId.value ? `&baselineId=${segment(baselineId.value)}` : ''}`, `${diagram.value?.name || 'er-diagram'}.${format}`) }
  catch (failure) { error.value = errorText(failure) }
}
function updateZoom(event: Event) { zoom.value = Number((event.target as HTMLInputElement).value) }
watch(pageIndex, () => { if (!cards.value.some(card => String(card.key) === selectedKey.value)) selectedKey.value = cards.value.length ? String(cards.value[0].key) : '' })
onMounted(async () => { await load(); await loadBaselines() })
</script>

<template>
  <header class="page-heading er-detail-head">
    <div><h1>{{ diagram?.name || 'ER图纸' }} <span v-if="diagram" class="chip chip-info">v{{ diagram.version }}</span></h1>
      <p v-if="diagram">{{ diagram.payload?.topic }} · 来源 {{ diagram.payload?.sourceFileName || '—' }} · 基线 {{ diagram.baselineId }}</p></div>
    <div class="button-row">
      <RouterLink class="button" :to="backTarget"><ArrowLeft :size="16" />{{ contextual ? '返回实体' : '返回台账' }}</RouterLink>
      <button v-if="canEdit && !contextual" class="button" :class="{ primary: editing }" @click="editing = !editing"><Edit3 :size="16" />{{ editing ? '退出编辑' : '在线维护' }}</button>
      <button v-if="canEdit && editing && !contextual" class="button primary" :disabled="saving" @click="saveDraft"><Save :size="16" />{{ saving ? '保存中…' : '保存草稿' }}</button>
      <button v-if="!contextual" class="button" @click="showDiff = !showDiff">版本对比</button>
      <button class="button" @click="exportFile('drawio')"><Download :size="16" />Draw.io</button>
      <button class="button" @click="exportFile('svg')">SVG</button>
      <button class="button" @click="exportFile('png')">PNG</button>
    </div>
  </header>
  <p v-if="error" class="inline-error">{{ error }}</p>
  <p v-if="message" class="notice">{{ message }}</p>

  <section v-if="showDiff" class="panel padded diff-panel">
    <h3>图纸版本差异</h3>
    <div class="button-row">
      <label class="field-inline">起始基线 <select v-model="fromBaseline"><option value="">选择</option><option v-for="item in baselines" :key="item.id" :value="item.id">{{ item.code }} · {{ item.createdAt?.slice(0, 10) }}</option></select></label>
      <label class="field-inline">目标基线 <select v-model="toBaseline"><option value="">选择</option><option v-for="item in baselines" :key="item.id" :value="item.id">{{ item.code }} · {{ item.createdAt?.slice(0, 10) }}</option></select></label>
      <button class="button primary" :disabled="diffBusy" @click="runDiff">{{ diffBusy ? '比较中…' : '开始比较' }}</button>
    </div>
    <template v-if="diff">
      <p class="muted">布局变化：{{ diff.layoutChanged ? '是' : '否' }}；新增实体 {{ diff.addedEntities?.length || 0 }}，移出候选 {{ diff.removedEntities?.length || 0 }}，字段差异 {{ diff.changedFields?.length || 0 }}，关系差异 {{ diff.changedRelations?.length || 0 }}</p>
      <div class="diff-columns">
        <div><h4>新增实体</h4><ul><li v-for="item in diff.addedEntities" :key="item.id">{{ item.name }}</li></ul><p v-if="!diff.addedEntities?.length" class="muted">无</p></div>
        <div><h4>移出候选</h4><ul><li v-for="item in diff.removedEntities" :key="item.id">{{ item.name }}</li></ul><p v-if="!diff.removedEntities?.length" class="muted">无</p></div>
        <div><h4>字段变化</h4><ul><li v-for="(item, index) in diff.changedFields" :key="index">{{ item.entityName }} · {{ item.field }} · {{ label(item.change) }}</li></ul><p v-if="!diff.changedFields?.length" class="muted">无</p></div>
        <div><h4>关系变化</h4><ul><li v-for="(item, index) in diff.changedRelations" :key="index">{{ item.key }} · {{ label(item.change) }}</li></ul><p v-if="!diff.changedRelations?.length" class="muted">无</p></div>
      </div>
    </template>
  </section>

  <div v-if="busy" class="busy-state panel padded">正在加载图纸…</div>
  <div v-if="diagram" class="er-workspace" :class="{ 'is-contextual': contextual }">
    <section class="panel er-canvas-panel">
      <div class="er-toolbar">
        <div class="segmented" aria-label="视图"><button :aria-pressed="viewMode === 'source'" @click="viewMode = 'source'">原始成果</button><button :aria-pressed="viewMode === 'model'" @click="viewMode = 'model'">系统建模</button></div>
        <select v-if="pages.length > 1" v-model="pageIndex" aria-label="选择页面"><option v-for="(item, index) in pages" :key="index" :value="index">第 {{ item.pageNo }} 页 · {{ item.name }}</option></select>
        <div class="search er-search"><Search :size="15" /><input v-model="search" placeholder="搜索实体或字段" /></div>
        <label class="checkbox"><input v-model="showFields" type="checkbox" />显示字段</label>
        <label class="zoom">缩放 <input type="range" min="0.35" max="1.5" step="0.05" :value="zoom" @input="updateZoom" /><span>{{ Math.round(zoom * 100) }}%</span></label>
      </div>
      <div ref="canvasScroll" class="canvas-scroll">
        <div class="canvas-inner" :style="{ width: `${bounds.width * zoom}px`, height: `${bounds.height * zoom}px` }">
          <div class="canvas-scale" :style="{ transform: `scale(${zoom})`, width: `${bounds.width}px`, height: `${bounds.height}px` }">
            <svg class="edge-layer" :width="bounds.width" :height="bounds.height" aria-hidden="true">
              <g v-for="line in edgeLines" :key="line.id"><line :x1="line.x1" :y1="line.y1" :x2="line.x2" :y2="line.y2" stroke="#9b8278" stroke-width="1.4" /><text :x="(line.x1 + line.x2) / 2" :y="(line.y1 + line.y2) / 2 - 5" font-size="11" fill="#8a5a4a">{{ line.label }}</text></g>
            </svg>
            <article v-for="card in positionedCards" :key="card.key" class="er-card" :class="{ selected: String(card.key) === selectedKey, core: card.core, unbound: !card.entityId, editing }" :style="{ left: `${card.x}px`, top: `${card.y}px`, width: `${card.left}px`, minHeight: `${card.top}px` }" @click="selectCard(card)" @pointerdown="onPointerDown($event, card)" @pointermove="onPointerMove" @pointerup="onPointerUp">
              <header>{{ card.title }}<span v-if="card.core" class="core-dot" title="核心实体">●</span></header>
              <ul v-if="showFields">
                <li v-for="field in card.fields" :key="`${card.key}-${field.ordinal}-${field.name}`" :class="{ pk: field.pk, fk: field.fk }"><span v-if="field.pk" class="key-tag pk">PK</span><span v-if="field.fk" class="key-tag fk">FK</span>{{ field.name }}</li>
                <li v-if="!card.fields?.length" class="muted">暂无字段</li>
              </ul>
            </article>
          </div>
        </div>
      </div>
      <div class="er-foot muted">共 {{ cards.length }} 张实体卡片、{{ page.edges?.length || 0 }} 条图形连线；{{ editing ? '拖动卡片可调整布局，右侧可编辑字段。' : '点击卡片查看实体详情、字段和关系约束。' }}</div>
    </section>
    <aside v-if="!contextual" class="panel er-side">
      <template v-if="selectedCard">
        <div class="panel-heading"><div><h2>{{ selectedCard.title }}</h2><p>{{ selectedCard.core ? '核心实体' : '描述实体' }} · {{ selectedCard.entityId ? '已绑定正式资产' : '未绑定' }}</p></div><button class="icon-button" aria-label="关闭详情" @click="selectedKey = ''"><X :size="16" /></button></div>
        <div class="er-side-body">
          <div v-if="selectedCard.entityId" class="button-row"><RouterLink class="button" :to="{ path: '/business', query: { tab: 'entity', asset: selectedCard.entityId } }">打开业务实体详情</RouterLink></div>
          <div v-if="editing" class="field"><span>字段清单（每行一个，可加 PK/FK 前缀）</span><textarea v-model="fieldsText" rows="8"></textarea></div>
          <RelationPanel v-if="selectedCard.entityId" :asset-id="String(selectedCard.entityId)" :asset-name="selectedCard.title" :baseline-id="baselineId" :return-to-entity="contextual ? originAssetId : ''" />
          <p v-else class="muted">该卡片尚未绑定正式实体，将通过导入评审建立或关联。</p>
        </div>
      </template>
      <div v-else class="padded"><p class="muted">从画布选择实体卡片查看字段、主外键、关系约束及出现在图纸中的位置。</p></div>
    </aside>
  </div>
</template>



<style scoped>
.er-detail-head h1 { display: flex; align-items: center; gap: 8px; }
.diff-panel h3 { margin: 0 0 10px; font-size: 14px; }
.field-inline { display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--muted); }
.field-inline select { width: auto; min-width: 150px; }
.diff-columns { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-top: 8px; font-size: 12px; }
.diff-columns h4 { margin: 0 0 4px; }
.diff-columns ul { margin: 0; padding-left: 16px; }
.er-workspace { display: grid; grid-template-columns: minmax(0, 1fr) minmax(310px, 360px); gap: 16px; align-items: stretch; height: calc(100vh - 230px); min-height: 560px; }
.er-workspace.is-contextual { grid-template-columns: minmax(0, 1fr); }
.er-canvas-panel { height: 100%; overflow: hidden; }
.er-side { height: 100%; overflow-y: auto; }
.er-side-body { padding: 12px 14px; display: flex; flex-direction: column; gap: 12px; }
.er-toolbar { display: flex; gap: 10px; flex-wrap: wrap; align-items: center; padding: 10px 14px; border-bottom: 1px solid var(--line); }
.er-toolbar select { width: auto; min-width: 150px; }
.er-search { max-width: 220px; }
.zoom { display: flex; align-items: center; gap: 5px; font-size: 12px; color: var(--muted); }
.zoom input { width: 100px; }
.canvas-scroll { overflow: auto; height: calc(100% - 94px); background: #f6f8fa; }
.canvas-inner { position: relative; }
.canvas-scale { position: relative; transform-origin: top left; background-image: radial-gradient(#d9e1e7 1px, transparent 1px); background-size: 18px 18px; }
.edge-layer { position: absolute; left: 0; top: 0; pointer-events: none; }
.er-card { position: absolute; background: #dbeef3; border: 1px solid #8b959c; border-radius: 8px; padding: 6px 8px; overflow: hidden; cursor: pointer; box-shadow: 0 1px 2px rgba(20, 35, 45, 0.08); user-select: none; }
.er-card.core { background: #fff2cc; }
.er-card.selected { outline: 2px solid var(--action); box-shadow: 0 0 0 4px rgba(192, 0, 0, 0.12); }
.er-card.unbound { border-style: dashed; }
.er-card.editing { cursor: grab; }
.er-card header { font-size: 12px; font-weight: 700; border-bottom: 1px solid rgba(120, 130, 140, 0.25); padding-bottom: 3px; margin-bottom: 3px; display: flex; justify-content: space-between; gap: 6px; }
.core-dot { color: #c0392b; font-size: 9px; }
.er-card ul { list-style: none; margin: 0; padding: 0; font-size: 10px; line-height: 15px; }
.er-card li { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.key-tag { display: inline-block; font-size: 9px; padding: 0 4px; border-radius: 3px; margin-right: 3px; font-weight: 700; }
.key-tag.pk { background: #f5d47c; color: #6d4a00; }
.key-tag.fk { background: #a9d7e3; color: #164f5e; }
.er-foot { padding: 7px 14px; border-top: 1px solid var(--line); font-size: 12px; }
@media (max-width: 1080px) { .er-workspace { grid-template-columns: 1fr; height: auto; } .er-canvas-panel { height: 70vh; } .er-side { height: auto; } .diff-columns { grid-template-columns: 1fr 1fr; } }
</style>
