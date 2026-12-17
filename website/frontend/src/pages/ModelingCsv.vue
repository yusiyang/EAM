<script setup lang="ts">
import { computed, ref } from 'vue'
import { Download, Upload } from 'lucide-vue-next'
import { api, user, download, errorText, getList, isData, type Data, type Domain, type Draft, type GraphData, type Id } from '../api'
import { domainTypes } from '../fields'
import { domainLabels, label } from '../ui'

const props = defineProps<{ graph: GraphData; disabled: boolean }>()
const open = ref(false), busy = ref(false), source = ref(''), failure = ref('')
const headers = ['架构域', '类型', '编码', '名称', '责任人', '描述', '属性', '关系类型', '目标编码']
const fields = ['domain', 'type', 'code', 'name', 'owner', 'description', 'attributes', 'relationtype', 'targetcode']
const domains = Object.keys(domainLabels) as Domain[]
const relationTypes = ['DEPENDS_ON','CALLS','PROVIDES','WRITES','READS','SUPPORTS','HOSTS','RELATES_TO','PART_OF','FLOWS_TO','MAPS_TO','SEQUENCE','PARALLEL','EXCLUSIVE']
const key = (domain: string, code: string) => `${domain}:${code.toUpperCase()}`
function csvCell(value: string) {
  const safe = /^[\s\p{Cf}]*[=+@\-＝＋－＠]|^[\t\r\n]/u.test(value) ? "'" + value : value
  return `"${safe.replaceAll('"', '""')}"`
}
function saveCsv(name: string, rows: string[][]) {
  const csv = [headers, ...rows].map(row => row.map(csvCell).join(',')).join('\r\n')
  download(new Blob(['\uFEFF', csv], { type: 'text/csv;charset=utf-8' }), name)
}
function template() { saveCsv('eam-import-template.csv', []) }
const format=ref('csv')
function json(name:string,value:unknown){download(new Blob([JSON.stringify(value,null,2)],{type:'application/json'}),name)}
function exportLog(){json('eam-model-log.json',preview.value.rows.map(row=>({line:row.line,code:row.id,errors:row.errors,result:results.value.get(row.id)?.message,draft:results.value.get(row.id)?.draft?.id})))}
function exportAssets() {
  const assets = new Map(props.graph.nodes.map(a => [String(a.id), key(a.domain, a.code)]))
  const outgoing = new Map<string, { type: string; target: string }[]>()
  for (const edge of props.graph.edges) {
    const id = String(edge.sourceId), list = outgoing.get(id) ?? []
    list.push({ type: edge.type, target: assets.get(String(edge.targetId)) ?? String(edge.targetId) })
    outgoing.set(id, list)
  }
  saveCsv('eam-assets.csv', props.graph.nodes.map(a => {
    const links = outgoing.get(String(a.id)) ?? []
    const attrs = { ...a.attributes }
    function extract(field: string) {
      const value = attrs[field]
      if (typeof value !== 'string') return ''
      delete attrs[field]
      return value
    }
    return [a.domain, a.type, a.code, a.name, extract('owner'), extract('description'), JSON.stringify(attrs), links.map(r => r.type).join(';'), links.map(r => r.target).join(';')]
  }))
}

// Keep the physical start line even when a quoted field spans several lines.
function parseCsv(input: string) {
  const text = input.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n')
  const rows: { line: number; cells: string[]; error: string }[] = []
  let cells: string[] = [], cell = '', error = '', quoted = false, closed = false, line = 1, start = 1
  for (let i = 0; i <= text.length; i++) {
    const ch = text[i] ?? '\n'
    if (quoted && i < text.length) {
      if (ch === '"') {
        if (text[i + 1] === '"') { cell += '"'; i++ }
        else { quoted = false; closed = true }
      } else { cell += ch; if (ch === '\n') line++ }
    } else if (ch === ',' || ch === '\n') {
      cells.push(cell)
      cell = ''; closed = false
      if (ch === '\n') {
        if (cells.length > 1 || cells[0].trim() || quoted || error) rows.push({ line: start, cells, error: quoted ? '引号未闭合' : error })
        cells = []; error = ''; start = ++line
      }
    } else if (ch === '"' && !cell && !closed) quoted = true
    else {
      if (closed || ch === '"') error = '引号位置错误，请用双引号转义'
      cell += ch
    }
  }
  return rows
}
function column(value: string) {
  const name = value.trim().toLowerCase().replaceAll('_', '')
  return fields[headers.indexOf(name)] ?? ({ 域: 'domain', 关系目标: 'targetcode', 目标资产编码: 'targetcode', 属性json: 'attributes' } as Record<string,string>)[name] ?? name
}
const preview = computed(() => {
  const [header, ...records] = parseCsv(source.value)
  if (!header) return { error: '', rows: [] }
  const columns = header.cells.map(column)
  if (header.error || new Set(columns).size !== columns.length || columns.some(c => !fields.includes(c)) || fields.slice(0,4).some(c => !columns.includes(c))) {
    return { error: '表头需包含架构域、类型、编码、名称，请按模板检查重复或未知列。', rows: [] }
  }
  const published = new Map(props.graph.nodes.map(a => [key(a.domain, a.code), a]))
  const counts = new Map<string, number>()
  const rows = records.map(({ cells, line, error }) => {
    const errors: string[] = []
    if (error) errors.push(error)
    if (cells.length !== columns.length) errors.push(`应有 ${columns.length} 列，实际 ${cells.length} 列`)
    const get = (name: string) => cells[columns.indexOf(name)]?.trim() ?? ''
    const raw = get('domain').toUpperCase()
    const domain = domains.find(d => d === raw || domainLabels[d] === raw || domainLabels[d] === raw + '架构')
    const typeName = get('type').toUpperCase()
    const type = domain && domainTypes[domain].find(t => t === typeName || label(t) === typeName)
    const code = get('code').toUpperCase(), name = get('name'), id = key(domain ?? raw, code)
    counts.set(id, (counts.get(id) ?? 0) + 1)
    if (!domain) errors.push('架构域无效')
    else if (!type) errors.push('类型与架构域不匹配')
    if (!/^[A-Z0-9][A-Z0-9._-]{0,63}$/.test(code)) errors.push('编码需以字母或数字开头，限 64 位字母、数字、点、横线、下划线')
    if (!name || name.length > 200) errors.push('名称需为 1–200 个字符')
    if (published.has(id)) errors.push('同域编码已发布，请通过发起变更维护')
    let attributes: Data = {}
    try {
      const parsed: unknown = JSON.parse(get('attributes') || '{}')
      if (isData(parsed)) attributes = parsed
      else errors.push('属性需为 JSON 对象')
    } catch { errors.push('属性 JSON 格式错误') }
    for (const field of ['owner','description']) if (get(field)) attributes[field] = get(field)
    const split = (field: string) => get(field) ? get(field).split(/[;；]/).map(v => v.trim().toUpperCase()) : []
    const kinds = split('relationtype'), targets = split('targetcode')
    const relations: { targetId: Id; type: string }[] = []
    if (kinds.length !== targets.length || targets.length > 200) errors.push('关系类型与目标需一一对应，最多 200 条')
    targets.forEach((target, i) => {
      const kind = kinds[i]
      if (!relationTypes.includes(kind)) errors.push(`关系类型无效 ${kind || i + 1}`)
      const matches = target.includes(':') ? [published.get(target)] : props.graph.nodes.filter(a => a.code.toUpperCase() === target)
      const asset = matches[0]
      if (matches.length > 1) errors.push(`${target} 存在多个域，请指定域`)
      else if (!asset) errors.push(`目标 ${target || i + 1} 未发布或不存在`)
      else if (relations.some(r => r.targetId === asset.id && r.type === kind)) errors.push(`重复关系 ${target}`)
      else relations.push({ targetId: asset.id, type: kind })
    })
    return { line, id, errors, body: { domain: domain ?? raw, type: type ?? typeName, code, name, attributes }, relations, links: targets.map((t,i) => `${kinds[i] ?? ''} → ${t}`).join('、') }
  })
  for (const row of rows) if (counts.get(row.id)! > 1) row.errors.push('文件内同域编码重复')
  return { error: rows.length ? '' : '缺少数据行', rows }
})
const results = ref(new Map<string, { draft?: Draft; message: string; done: boolean }>())
const valid = computed(() => preview.value.rows.filter(r => !r.errors.length))
const pending = computed(() => valid.value.filter(r => !results.value.get(r.id)?.done))
const failed = computed(() => pending.value.filter(r => results.value.has(r.id)).length)
async function pick(event: Event) {
  const input = event.target as HTMLInputElement, file = input.files?.[0]
  if (!file) return
  busy.value = true; failure.value = ''; source.value = ''
  try { source.value = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer()) }
  catch { failure.value = '读取失败，请使用 UTF-8 CSV 文件。' }
  finally { input.value = ''; busy.value = false }
}
async function run() {
  if (busy.value || props.disabled) return
  busy.value = true; failure.value = ''
  try {
    const existing = await getList<Draft>('/modeling/drafts')
    const taken = new Set(existing.filter(d => ['DRAFT','SUBMITTED','IN_REVIEW','RETURNED'].includes(d.status)).map(d => key(d.domain,d.code)))
    for (const row of pending.value) {
      let draft = results.value.get(row.id)?.draft
      try {
        if (!draft && taken.has(row.id)) {
          results.value.set(row.id, { message: '已有同域编码草稿，请在我的草稿中核对', done: false })
          continue
        }
        draft = await api<Draft>('/modeling/workspace/drafts', { method: 'POST', body: {draft:row.body,relations:row.relations} })
        results.value.set(row.id, { draft, done: true, message: row.relations.length ? '草稿及关系已保存' : '草稿已创建' })
      } catch (e) {
        results.value.set(row.id, { draft, done: false, message: `${draft ? '草稿已创建，关系保存失败' : '创建失败'} · ${errorText(e)}` })
      }
    }
  } catch (e) { failure.value = `无法核对已有草稿 · ${errorText(e)}` }
  finally { busy.value = false }
}
function reset() { source.value = ''; failure.value = ''; results.value.clear() }
</script>

<template>
  <button class="button" @click="template"><Download :size="16" />下载模板</button>
  <button v-if="user?.role === 'ADMIN' || user?.role === 'DESIGNER'" class="button" :disabled="disabled" @click="open = true"><Upload :size="16" />批量导入</button>
  <select v-model="format" aria-label="批量导出格式"><option value="csv">CSV 台账</option><option value="json">JSON 模型及关系</option><option value="diagram">JSON 内嵌 ER 与流程图</option></select>
  <button class="button" :disabled="disabled || !graph.nodes.length" @click="format==='csv'?exportAssets():json('eam-models.json',format==='json'?graph:graph.nodes.filter(a=>a.attributes.flow || a.attributes.er))"><Download :size="16" />批量导出</button>
  <el-dialog v-model="open" title="咨询成果批量导入" width="min(980px, 94vw)" :show-close="!busy" :close-on-click-modal="false" :close-on-press-escape="!busy">
    <p>仅创建新草稿，跳过错误行，不覆盖正式版本。属性填 JSON 对象，责任人和描述列优先。</p>
    <p class="muted">关系目标须已发布，填写编码或 APPLICATION:APP-01。多条关系按顺序用分号分隔，如 SUPPORTS;CALLS。</p>
    <div class="button-row"><input type="file" accept=".csv,text/csv" aria-label="选择 CSV 文件" :disabled="busy || !!results.size" @change="pick"><button class="button" @click="template">下载模板</button></div>
    <textarea v-model="source" rows="4" aria-label="CSV 内容" :disabled="busy || !!results.size" placeholder="粘贴带表头的 UTF-8 CSV 或选择文件" @input="failure = ''"></textarea>
    <p v-if="failure || preview.error" role="alert" class="problem">{{ failure || preview.error }}</p>
    <template v-if="preview.rows.length">
      <progress v-if="valid.length" :value="results.size" :max="valid.length" aria-label="已处理行数"/><button class="link" @click="exportLog">下载校验与执行日志</button>
      <p role="status">预览 {{ preview.rows.length }} 行 · 校验错误 {{ preview.rows.length - valid.length }} · 待导入 {{ pending.length - failed }} · 成功 {{ valid.length - pending.length }} · 失败 {{ failed }}</p>
      <div class="table-scroll preview"><table><thead><tr><th>行号</th><th>架构域 / 类型</th><th>名称 / 编码</th><th>属性 / 关系目标</th><th>校验与导入结果</th></tr></thead>
        <tbody><tr v-for="row in preview.rows" :key="row.line">
          <td>{{ row.line }}</td><td>{{ row.body.domain }}<small>{{ row.body.type }}</small></td><td>{{ row.body.name }}<small>{{ row.body.code }}</small></td>
          <td>{{ JSON.stringify(row.body.attributes) }}<small>{{ row.links }}</small></td>
          <td :class="{ problem: row.errors.length || (results.has(row.id) && !results.get(row.id)?.done) }">{{ row.errors.join('、') || results.get(row.id)?.message || '校验通过' }}</td>
        </tr></tbody></table></div>
    </template>
    <div class="dialog-actions">
      <button v-if="results.size" class="button" :disabled="busy" @click="reset">清空并重新导入</button>
      <button class="button" :disabled="busy" @click="open = false">关闭</button>
      <button class="button primary" :disabled="disabled || busy || !pending.length" @click="run">{{ busy ? '处理中…' : failed ? '重试失败行' : `导入通过行 (${pending.length})` }}</button>
    </div>
  </el-dialog>
</template>

<style scoped>
textarea { width: 100%; margin-top: 12px; }
.preview { max-height: 35vh; overflow: auto; }
.preview td, .preview small { white-space: pre-wrap; overflow-wrap: anywhere; max-width: 260px; }
.problem { color: #b42318; }
</style>
