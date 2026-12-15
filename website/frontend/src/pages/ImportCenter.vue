<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { CheckCircle2, Download, FileSpreadsheet, RefreshCw, RotateCcw, Search, Upload, XCircle } from 'lucide-vue-next'
import { api, downloadAuthorized, errorText, sameId, segment, uploadImport, user } from '../api'
import { label, text, time } from '../ui'
import Pagination from '../Pagination.vue'

type Row = Record<string, any>
const route = useRoute(), router = useRouter()
const batches = ref<Row[]>([])
const detail = ref<Row | null>(null)
const issues = ref<Row[]>([]), items = ref<Row[]>([]), links = ref<Row[]>([]), files = ref<Row[]>([]),
  sheets = ref<Row[]>([]), slides = ref<Row[]>([]), reviews = ref<Row[]>([]), rows = ref<Row[]>([])
const activeTab = ref('issues')
const issuePage = ref(1), itemPage = ref(1), linkPage = ref(1), slidePage = ref(1), pageSize = ref(20)
const issueSeverity = ref(''), itemType = ref(''), itemState = ref(''), itemAction = ref(''), keyword = ref('')
const loading = ref(false), uploading = ref(false), busy = ref(''), message = ref(''), error = ref('')
const uploadOpen = ref(false), uploadFiles = ref<File[]>([])
const form = ref({ sourceSet: '高阶模型', packageVersion: '', topic: '', reason: '' })
const expandedFile = ref(''), expandedSlide = ref(''), selectedItem = ref<Row | null>(null), rowsSheet = ref('')
const canEdit = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const canReview = computed(() => ['REVIEWER'].includes(user.value?.role || ''))
const activeId = computed(() => typeof route.query.batch === 'string' ? route.query.batch : '')
const tabs = [['issues', '质量问题'], ['diff', '差异预览'], ['items', '全部资产项'], ['links', '关系清单'], ['files', '原始文件'], ['slides', 'PPT 页面'], ['reviews', '评审记录']]
const filteredIssues = computed(() => issues.value.filter(row => (!issueSeverity.value || row.severity === issueSeverity.value) &&
  (!keyword.value || String(row.message || '').toLowerCase().includes(keyword.value.toLowerCase()))))
const filteredItems = computed(() => items.value.filter(row => (!itemType.value || row.type === itemType.value) && (!itemState.value || row.state === itemState.value) &&
  (!itemAction.value || row.action === itemAction.value) && (!keyword.value || [row.name, row.code].some(value => String(value || '').toLowerCase().includes(keyword.value.toLowerCase())))))
const itemTypes = computed(() => [...new Set(items.value.map(row => String(row.type)))])
const pagedIssues = computed(() => filteredIssues.value.slice((issuePage.value - 1) * pageSize.value, issuePage.value * pageSize.value))
const pagedItems = computed(() => filteredItems.value.slice((itemPage.value - 1) * pageSize.value, itemPage.value * pageSize.value))
const pagedLinks = computed(() => links.value.slice((linkPage.value - 1) * pageSize.value, linkPage.value * pageSize.value))
const pagedSlides = computed(() => slides.value.slice((slidePage.value - 1) * pageSize.value, slidePage.value * pageSize.value))
const sheetRows = computed(() => rows.value.slice(0, 100))
const rowColumns = computed(() => [...new Set(rows.value.slice(0, 100).flatMap(row => Object.keys(row.cells || {})))])
const statRows = computed(() => Object.entries((detail.value?.stats || {}) as Row).filter(([, value]) => value && typeof value === 'object').map(([key, value]) => ({
  key,
  rows: Array.isArray(value)
    ? (value as Row[]).map(item => ({ name: item.statKey ?? item.STAT_KEY ?? item.key, count: item.statValue ?? item.STAT_VALUE ?? item.value }))
    : Object.entries(value as Row).map(([name, count]) => ({ name, count })),
})))

async function loadBatches() {
  try { batches.value = await api<Row[]>('/imports?limit=100') } catch (failure) { error.value = errorText(failure) }
  if (!activeId.value && batches.value.length) await openBatch(batches.value[0].id)
  else if (activeId.value) await openBatch(activeId.value)
}
async function openBatch(id: string) {
  loading.value = true; error.value = ''; message.value = ''; selectedItem.value = null; rows.value = []; rowsSheet.value = ''; links.value = []; slides.value = []
  try {
    if (String(route.query.batch || '') !== id) await router.replace({ query: { batch: id } })
    issues.value = []; items.value = []; links.value = []; slides.value = []
    issuePage.value = 1; itemPage.value = 1; linkPage.value = 1; slidePage.value = 1
    detail.value = await api<Row>(`/imports/${segment(id)}`, { timeout: 120000 })
    sheets.value = detail.value?.sheets || []
    files.value = detail.value?.files || []
    reviews.value = detail.value?.reviews || []
    await new Promise(resolve => requestAnimationFrame(() => resolve(null)))
    await loadTabData(activeTab.value)
  } catch (failure) { error.value = errorText(failure) } finally { loading.value = false }
}
async function loadIssues() { issues.value = await api<Row[]>(`/imports/${segment(activeId.value)}/issues`, { timeout: 120000 }) }
async function loadItems() { items.value = await api<Row[]>(`/imports/${segment(activeId.value)}/items`, { timeout: 120000 }) }
async function loadLinks() { links.value = await api<Row[]>(`/imports/${segment(activeId.value)}/links`, { timeout: 120000 }) }
async function loadSlides() { slides.value = await api<Row[]>(`/imports/${segment(activeId.value)}/slides`, { timeout: 120000 }) }
async function loadTabData(tab: string) {
  if (!activeId.value) return
  if (tab === 'issues' && !issues.value.length) await loadIssues()
  else if ((tab === 'items' || tab === 'diff') && !items.value.length) await loadItems()
  else if (tab === 'links' && !links.value.length) await loadLinks()
  else if (tab === 'slides' && !slides.value.length) await loadSlides()
}
watch(activeTab, async tab => { try { await loadTabData(tab) } catch (failure) { error.value = errorText(failure) } })
watch([issueSeverity, keyword], () => { issuePage.value = 1; itemPage.value = 1 })
watch([itemType, itemState, itemAction], () => { itemPage.value = 1 })
async function refresh() { if (activeId.value) await openBatch(activeId.value); await loadBatchesOnly() }
async function loadBatchesOnly() { try { batches.value = await api<Row[]>('/imports?limit=100') } catch { /* keep previous */ } }
function pickFiles(event: Event) { uploadFiles.value = [...((event.target as HTMLInputElement).files || [])] }
async function submitUpload() {
  if (!uploadFiles.value.length) { error.value = '请选择至少一个压缩包、Excel 或 PPT 文件。'; return }
  uploading.value = true; error.value = ''; message.value = '正在上传并解析，请稍候…'
  try {
    const batch = await uploadImport(uploadFiles.value, form.value)
    uploadOpen.value = false; uploadFiles.value = []; message.value = `批次已创建：${label(batch.state)}`
    await router.replace({ query: { batch: String(batch.id) } })
    await refresh()
  } catch (failure) { error.value = errorText(failure); message.value = '' } finally { uploading.value = false }
}
async function decide(issue: Row, action: string) {
  const reason = action === 'KEEP_ITEM' ? '确认保留并作为有效资产导入' : action === 'SKIP_ITEM' ? '确认跳过该记录' : '人工确认处理'
  busy.value = issue.id; error.value = ''
  try {
    detail.value = await api<Row>(`/imports/${segment(activeId.value)}/decisions`, { method: 'POST', body: { issueIds: [issue.id], action, reason }, timeout: 120000 })
    message.value = `已处理：${issue.ruleCode}`; await openBatch(activeId.value)
  } catch (failure) { error.value = errorText(failure) } finally { busy.value = '' }
}
async function batchAction(action: string) {
  busy.value = action; error.value = ''; message.value = ''
  try {
    detail.value = await api<Row>(`/imports/${segment(activeId.value)}/actions`, { method: 'POST', body: { action, comment: action }, timeout: 600000 })
    message.value = action === 'SUBMIT' ? '已提交评审，等待独立评审人审批。' : `已执行：${action}`
    await openBatch(activeId.value)
  } catch (failure) { error.value = timeoutHint(failure) } finally { busy.value = '' }
}
function timeoutHint(failure: unknown) { const text = errorText(failure); return text.includes('超时') ? '请求超时，但服务端可能仍在处理或已经完成。请点击“刷新”查看批次状态，不要重复提交同一评审。' : text }
async function review(decision: string) {
  const comment = decision === 'APPROVE' ? '导入批次评审通过' : '请补充或核实数据后重新提交'
  busy.value = decision; error.value = ''; message.value = ''
  try {
    detail.value = await api<Row>(`/imports/${segment(activeId.value)}/reviews`, { method: 'POST', body: { decision, comment }, timeout: 600000 })
    message.value = decision === 'APPROVE' ? '评审通过，批次已发布并生成基线。' : '批次已退回。'
    await openBatch(activeId.value)
  } catch (failure) { error.value = timeoutHint(failure) } finally { busy.value = '' }
}
async function toggleFile(file: Row) {
  expandedFile.value = expandedFile.value === file.id ? '' : String(file.id)
}
async function selectSheet(sheet: Row) {
  rowsSheet.value = rowsSheet.value === sheet.id ? '' : String(sheet.id)
  rows.value = rowsSheet.value ? await api<Row[]>(`/imports/${segment(activeId.value)}/rows?sheetId=${segment(sheet.id)}`) : []
}
async function downloadFile(file: Row) {
  try { await downloadAuthorized(`/imports/${segment(activeId.value)}/files/${segment(file.id)}/download`, file.fileName) }
  catch (failure) { error.value = errorText(failure) }
}
function fileSheets(fileId: string) { return sheets.value.filter(sheet => sameId(sheet.fileId, fileId)) }
function stateTone(state: string) { return /PUBLISHED|NO_CHANGE|READY|RESOLVED/.test(state) ? 'chip-success' : /REVIEW|NEEDS|RETURN|CONFLICT/.test(state) ? 'chip-warning' : /FAIL|BLOCK|CANCEL/.test(state) ? 'chip-danger' : 'chip-neutral' }
onMounted(loadBatches)
</script>

<template>
  <header class="page-heading">
    <div><h1>咨询成果导入</h1><p>上传高阶模型压缩包或 Excel / PPT，完成解析、质量检查、人工裁决、批量评审与基线发布。</p></div>
    <div class="button-row"><RouterLink class="button" to="/er">ER图增量导入</RouterLink><button v-if="canEdit" class="button primary" @click="uploadOpen = !uploadOpen"><Upload :size="16" />上传资料</button></div>
  </header>
  <p v-if="error" role="alert" class="problem">{{ error }}</p>
  <p v-if="message" role="status" class="notice">{{ message }}</p>

  <section v-if="uploadOpen" class="panel upload-panel">
    <div class="panel-heading"><div><h2>新建导入批次</h2><p>支持 .7z、.zip、.xlsx、.pptx；同名文件与不同版本会分别保留。</p></div></div>
    <div class="form-grid">
      <label>来源体系<input v-model="form.sourceSet" placeholder="例如：高阶模型" /></label>
      <label>资料来源版本<input v-model="form.packageVersion" placeholder="例如：V0.71" /></label>
      <label>业务专题 / 适用范围<input v-model="form.topic" placeholder="可不填，默认按目录识别专题" /></label>
      <label>导入说明<input v-model="form.reason" placeholder="例如：V0.71 首次导入" /></label>
    </div>
    <div class="upload-row">
      <input type="file" multiple accept=".7z,.zip,.xlsx,.pptx" @change="pickFiles" />
      <span class="muted">{{ uploadFiles.length ? `已选择 ${uploadFiles.length} 个文件` : '尚未选择文件' }}</span>
      <button class="button primary" :disabled="uploading" @click="submitUpload">{{ uploading ? '上传解析中…' : '开始上传并解析' }}</button>
    </div>
  </section>

  <section class="panel">
    <div class="panel-heading"><div><h2>导入批次</h2><p>共 {{ batches.length }} 个批次</p></div><button class="button icon-button" aria-label="刷新批次" @click="loadBatches"><RefreshCw :size="16" /></button></div>
    <div class="table-scroll"><table><thead><tr><th>批次 / 版本</th><th>来源</th><th>状态</th><th>文件</th><th>资产项</th><th>关系</th><th>问题</th><th>创建时间</th></tr></thead>
      <tbody><tr v-for="batch in batches" :key="batch.id" :class="{ 'selected-row': sameId(batch.id, activeId) }" class="clickable-row" @click="openBatch(batch.id)">
        <td><strong>{{ batch.packageVersion || '未标注版本' }}</strong><small>{{ batch.id }}</small></td><td>{{ batch.sourceSet }}<small>{{ batch.topic || '全部专题' }}</small></td>
        <td><span class="chip" :class="stateTone(batch.state)">{{ label(batch.state) }}</span></td><td>{{ batch.fileCount }} 文件 / {{ batch.sheetCount }} 表 / {{ batch.slideCount }} 页</td>
        <td>{{ batch.itemCount }}</td><td>{{ batch.linkCount }}</td><td>{{ batch.issueCount }}<small v-if="batch.errorCount">阻断 {{ batch.errorCount }}</small></td><td>{{ time(batch.createdAt) }}</td>
      </tr></tbody></table></div>
  </section>

  <template v-if="detail">
    <section class="panel">
      <div class="panel-heading">
        <div><h2>{{ detail.packageVersion || '未标注版本' }} · {{ detail.sourceSet }}</h2><p>{{ detail.reason }} · 创建人 {{ detail.creatorName || detail.creatorId }} · 更新 {{ time(detail.updatedAt) }}</p></div>
        <div class="button-row">
          <button v-if="canEdit && ['READY','NEEDS_ACTION','RETURNED'].includes(detail.state)" class="button primary" :disabled="!!busy" @click="batchAction('SUBMIT')"><CheckCircle2 :size="15" />提交评审</button>
          <button v-if="canEdit && ['READY','NEEDS_ACTION','RETURNED'].includes(detail.state)" class="button" :disabled="!!busy" @click="batchAction('REBASE')"><RotateCcw :size="15" />重新基于基线</button>
          <button v-if="canEdit && !['PUBLISHED','NO_CHANGE','CANCELLED'].includes(detail.state)" class="button" :disabled="!!busy" @click="batchAction('CANCEL')">取消批次</button>
          <button v-if="canReview && detail.state === 'IN_REVIEW'" class="button primary" :disabled="!!busy" @click="review('APPROVE')"><CheckCircle2 :size="15" />评审通过并发布</button>
          <button v-if="canReview && detail.state === 'IN_REVIEW'" class="button" :disabled="!!busy" @click="review('RETURN')"><XCircle :size="15" />退回修改</button>
          <button class="button" :disabled="loading" @click="refresh"><RefreshCw :size="15" />刷新</button>
        </div>
      </div>
      <div class="summary-grid">
        <div><strong>{{ detail.state }}</strong><span>批次状态</span></div>
        <div><strong>{{ detail.fileCount }}</strong><span>原始文件</span></div>
        <div><strong>{{ detail.sheetCount }}</strong><span>工作表</span></div>
        <div><strong>{{ detail.slideCount }}</strong><span>PPT 页</span></div>
        <div><strong>{{ detail.itemCount }}</strong><span>候选资产</span></div>
        <div><strong>{{ detail.linkCount }}</strong><span>候选关系</span></div>
        <div><strong>{{ detail.errorCount }}</strong><span>阻断问题</span></div>
        <div><strong>{{ detail.publishedBaselineId ? detail.publishedBaselineId.slice(0, 8) : '—' }}</strong><span>发布基线</span></div>
      </div>
      <div v-if="statRows.length" class="stat-groups">
        <div v-for="group in statRows" :key="group.key" class="stat-group"><h4>{{ group.key }}</h4><span v-for="item in group.rows" :key="item.name" class="chip chip-neutral">{{ label(item.name) }} · {{ item.count }}</span></div>
      </div>
    </section>

    <div class="tabs module-tabs">
      <button v-for="[key, title] in tabs" :key="key" :aria-pressed="activeTab === key" @click="activeTab = key">{{ title }}
        <small v-if="key === 'issues'">({{ detail.issueCount }})</small><small v-if="key === 'items'">({{ detail.itemCount }})</small></button>
    </div>

    <section v-if="activeTab === 'issues'" class="panel">
      <div class="filter"><div class="search"><Search :size="16" /><input v-model="keyword" placeholder="搜索问题说明" /></div>
        <select v-model="issueSeverity"><option value="">全部级别</option><option value="ERROR">阻断 ERROR</option><option value="REVIEW">待确认 REVIEW</option><option value="INFO">提示 INFO</option></select></div>
      <div class="table-scroll"><table><thead><tr><th>级别</th><th>规则</th><th>问题说明</th><th>定位</th><th>状态</th><th>处理</th></tr></thead>
        <tbody><tr v-for="issue in pagedIssues" :key="issue.id">
          <td><span class="chip" :class="issue.severity === 'ERROR' ? 'chip-danger' : issue.severity === 'REVIEW' ? 'chip-warning' : 'chip-neutral'">{{ issue.severity }}</span></td>
          <td>{{ issue.ruleCode }}</td><td>{{ issue.message }}<small v-if="issue.detail">{{ text(issue.detail) }}</small></td>
          <td><small>表 {{ issue.sheetId?.slice(0, 6) || '—' }} · 行 {{ issue.rowNo ?? '—' }} · 页 {{ issue.pageNo ?? '—' }}</small></td><td>{{ label(issue.state) }}</td>
          <td><template v-if="issue.state === 'OPEN' && canEdit"><div class="button-row"><button class="button" :disabled="busy === issue.id" @click="decide(issue, 'RESOLVE')">确认</button><button v-if="issue.itemId" class="button" :disabled="busy === issue.id" @click="decide(issue, 'KEEP_ITEM')">保留资产</button><button v-if="issue.itemId" class="button" :disabled="busy === issue.id" @click="decide(issue, 'SKIP_ITEM')">跳过</button></div></template></td>
        </tr></tbody></table></div>
      <Pagination :page="issuePage" :page-size="pageSize" :total="filteredIssues.length" @update:page="issuePage = $event" @update:page-size="value => { pageSize = value; issuePage = 1 }" />
    </section>

    <section v-else-if="activeTab === 'diff'" class="panel">
      <div class="table-scroll"><table><thead><tr><th>类型</th><th>编码</th><th>名称</th><th>动作</th><th>状态</th><th>来源位置</th></tr></thead>
        <tbody><tr v-for="item in items.filter(row => ['NEW','UPDATE','DELETE'].includes(row.action) && row.state === 'READY').slice(0, 200)" :key="item.id"><td>{{ label(item.type) }}</td><td>{{ item.code }}</td><td>{{ item.name }}</td><td>{{ item.action }}</td><td>{{ label(item.state) }}</td><td><small>行 {{ item.rowNo ?? '—' }}</small></td></tr></tbody></table></div>
    </section>

    <section v-else-if="activeTab === 'items'" class="panel">
      <div class="filter"><div class="search"><Search :size="16" /><input v-model="keyword" placeholder="搜索名称 / 编码" /></div>
        <select v-model="itemType"><option value="">全部类型</option><option v-for="type in itemTypes" :key="type" :value="type">{{ label(type) }}</option></select>
        <select v-model="itemAction"><option value="">全部动作</option><option value="NEW">新增</option><option value="UPDATE">更新</option><option value="UNCHANGED">无变化</option><option value="DELETE">标记删除</option><option value="SKIP">跳过</option></select>
        <select v-model="itemState"><option value="">全部状态</option><option value="READY">就绪</option><option value="UNCHANGED">无变化</option><option value="BLOCKED">阻断</option><option value="SKIPPED">已跳过</option></select></div>
      <div class="table-scroll"><table><thead><tr><th>类型</th><th>编码</th><th>名称</th><th>动作</th><th>状态</th><th>标记</th><th>原值摘要</th></tr></thead>
        <tbody><tr v-for="item in pagedItems" :key="item.id" class="clickable-row" @click="selectedItem = item"><td>{{ label(item.type) }}</td><td>{{ item.code }}</td><td>{{ item.name }}</td><td>{{ item.action }}</td><td>{{ label(item.state) }}</td><td>{{ item.issueCount || 0 }}</td><td><small>{{ item.attributes?.sourceCode || item.attributes?.orderNo || '—' }}</small></td></tr></tbody></table></div>
      <Pagination :page="itemPage" :page-size="pageSize" :total="filteredItems.length" @update:page="itemPage = $event" @update:page-size="value => { pageSize = value; itemPage = 1 }" />
      <div v-if="selectedItem" class="detail-box"><h4>{{ selectedItem.name }} <small>{{ selectedItem.code }} · {{ selectedItem.action }} · {{ label(selectedItem.state) }}</small></h4><pre>{{ JSON.stringify(selectedItem.attributes, null, 2) }}</pre></div>
    </section>

    <section v-else-if="activeTab === 'links'" class="panel">
      <div class="table-scroll"><table><thead><tr><th>来源资产</th><th>关系</th><th>关系 ID</th><th>目标</th><th>状态</th><th>来源标记</th></tr></thead>
        <tbody><tr v-for="link in pagedLinks" :key="link.id"><td>{{ link.sourceName }}<small>{{ label(link.sourceType) }}</small></td><td>{{ link.relationType }}<small>{{ link.relationName }}</small></td><td>{{ link.sourceRelationId || '—' }}</td><td>{{ link.targetName || link.targetRef || '—' }}<small>{{ label(link.targetType) }}</small></td><td>{{ label(link.state) }}</td><td>{{ link.sourceLoc }}</td></tr></tbody></table></div>
      <Pagination :page="linkPage" :page-size="pageSize" :total="links.length" @update:page="linkPage = $event" @update:page-size="value => { pageSize = value; linkPage = 1 }" />
    </section>

    <section v-else-if="activeTab === 'files'" class="panel">
      <div class="file-list"><div v-for="file in files" :key="file.id" class="file-card">
        <div class="file-head" @click="toggleFile(file)"><FileSpreadsheet :size="17" /><strong>{{ file.fileName }}</strong><span class="muted">{{ file.relativePath }} · {{ file.sizeBytes }} B · {{ file.slideCount || file.pageCount || 0 }} 页 / {{ file.sheetCount || 0 }} 表</span><span class="chip" :class="stateTone(file.state)">{{ label(file.state) }}</span>
          <button class="button" @click.stop="downloadFile(file)"><Download :size="14" />下载原件</button></div>
        <div v-if="expandedFile === file.id" class="file-body">
          <div v-for="sheet in fileSheets(file.id)" :key="sheet.id" class="sheet-row"><button class="link" @click="selectSheet(sheet)">{{ sheet.sheetNo }} · {{ sheet.sheetName }}（{{ sheet.templateKey }} · {{ sheet.rowCount }} 行）</button>
            <div v-if="rowsSheet === sheet.id" class="table-scroll"><table><thead><tr><th>行</th><th>类别</th><th v-for="col in rowColumns" :key="col">{{ col }}</th></tr></thead><tbody><tr v-for="row in sheetRows" :key="row.id"><td>{{ row.rowNo }}</td><td>{{ row.category }} / {{ row.disposition }}</td><td v-for="col in rowColumns" :key="col">{{ row.cells?.[col] || '' }}</td></tr></tbody></table></div>
          </div>
        </div>
      </div></div>
    </section>

    <section v-else-if="activeTab === 'slides'" class="panel">
      <div class="table-scroll"><table><thead><tr><th>页面</th><th>文件</th><th>标题</th><th>类型</th><th>文本预览</th></tr></thead>
        <tbody><tr v-for="slide in pagedSlides" :key="slide.id" class="clickable-row" @click="expandedSlide = expandedSlide === slide.id ? '' : slide.id"><td>{{ slide.pageNo }}</td><td>{{ slide.fileName }}</td><td>{{ slide.title || '（无标题）' }}</td><td>{{ slide.pageKind }}</td><td><small>{{ String(slide.textContent || '').slice(0, expandedSlide === slide.id ? 2000 : 140) }}</small></td></tr></tbody></table></div>
      <Pagination :page="slidePage" :page-size="pageSize" :total="slides.length" @update:page="slidePage = $event" @update:page-size="value => { pageSize = value; slidePage = 1 }" />
    </section>

    <section v-else-if="activeTab === 'reviews'" class="panel">
      <div class="table-scroll"><table><thead><tr><th>轮次</th><th>决定</th><th>意见</th><th>摘要</th><th>时间</th></tr></thead><tbody><tr v-for="row in reviews" :key="row.id"><td>{{ row.roundNumber }}</td><td>{{ label(row.decision) }}</td><td>{{ row.comment }}</td><td><small>{{ row.digest?.slice(0, 16) }}</small></td><td>{{ time(row.createdAt) }}</td></tr></tbody></table></div>
      <p v-if="!reviews.length" class="muted">暂无评审记录。</p>
    </section>
  </template>
</template>

<style scoped>
.upload-panel { margin-bottom: 14px; }
.form-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(220px, 1fr)); gap: 10px; padding: 8px 16px; }
.form-grid label { display: grid; gap: 5px; font-size: 13px; color: var(--muted); }
.form-grid input { border: 1px solid var(--line); border-radius: 8px; padding: 8px 10px; color: var(--ink); background: #fff; }
.upload-row { display: flex; align-items: center; gap: 12px; padding: 8px 16px 16px; flex-wrap: wrap; }
.summary-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(120px, 1fr)); gap: 10px; padding: 12px 16px; }
.summary-grid div { border: 1px solid var(--line); border-radius: 10px; padding: 10px 12px; display: grid; gap: 3px; background: #fff; }
.summary-grid strong { font-size: 20px; color: var(--action); word-break: break-all; }
.summary-grid span { font-size: 12px; color: var(--muted); }
.stat-groups { display: grid; gap: 8px; padding: 0 16px 14px; }
.stat-group { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
.stat-group h4 { margin: 0 6px 0 0; font-size: 12px; color: var(--muted); font-weight: 600; }
.selected-row { background: #fff7ed; }
.notice { background: #ecfdf5; color: #065f46; border-radius: 8px; padding: 9px 12px; margin: 8px 0; }
.problem { background: #fef2f2; color: #991b1b; border-radius: 8px; padding: 9px 12px; margin: 8px 0; }
.file-list { display: grid; gap: 6px; padding: 8px 16px 16px; }
.file-card { border: 1px solid var(--line); border-radius: 10px; background: #fff; overflow: hidden; }
.file-head { display: flex; gap: 10px; align-items: center; padding: 9px 12px; cursor: pointer; flex-wrap: wrap; }
.file-head strong { font-size: 13px; }
.file-body { border-top: 1px dashed var(--line); padding: 8px 14px; display: grid; gap: 6px; }
.sheet-row { display: grid; gap: 6px; }
.detail-box { margin: 12px 16px 16px; border-top: 1px solid var(--line); padding-top: 10px; }
.detail-box pre { max-height: 360px; overflow: auto; background: #f8fafc; border-radius: 8px; padding: 10px; font-size: 12px; }
.tabs small { color: var(--muted); margin-left: 3px; }
</style>
