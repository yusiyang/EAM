<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText, getList, isData, segment, type Asset, type Data } from './api'
import { escapeHtml as esc, flowSvg, processModel, saveReport } from './businessModel'
import BpmnEditor from './BpmnEditor.vue'
import { differences, text } from './ui'
const props = defineProps<{ assets: Asset[]; historical: boolean; editor: boolean }>()
interface Snapshot {
  asset: Asset
  relations: Data[]
}
const sides = ref(
  ['基准', '对比'].map((title) => ({
    title,
    id: '',
    version: '',
    versions: [] as number[],
    snapshot: null as Snapshot | null,
    error: '',
    busy: false,
  })),
)
for (const s of sides.value) {
  watch(
    () => s.id,
    async (id, _, cleanup) => {
      let stale = false
      cleanup(() => (stale = true))
      s.snapshot = null
      s.version = ''
      s.versions = []
      s.error = ''
      s.busy = false
      if (!id) return
      try {
        const rows = await getList<{ version: number }>(`/modeling/assets/${segment(id)}/versions`)
        if (!stale) s.versions = rows.map((r) => r.version)
      } catch (e) {
        if (!stale) s.error = errorText(e)
      }
    },
  )
  watch(
    () => [s.id, s.version],
    async ([id, v], _, cleanup) => {
      let stale = false
      cleanup(() => (stale = true))
      s.snapshot = null
      const a = props.assets.find((a) => String(a.id) === id)
      if (!a) return
      s.busy = true
      s.error = ''
      try {
        const result = await api<Snapshot>(`/modeling/assets/${segment(id)}/versions/${segment(v || a.version)}`)
        result.asset.attributes = await processModel(result.asset, props.historical || !!v)
        if (!stale) s.snapshot = result
      } catch (e) {
        if (!stale) s.error = errorText(e)
      } finally {
        if (!stale) s.busy = false
      }
    },
  )
}
const pair = computed(() => sides.value.map((s) => s.snapshot))
const report = computed(() => {
  const [a, b] = pair.value,
    hot = new Set<string>(),
    rows: { name: string; detail: string; advice: string }[] = []
  if (!a || !b) return { hot: [], rows }
  function add(name: string, detail: string, advice: string) {
    rows.push({ name, detail, advice })
  }
  const summary = (s: Snapshot) => {
    const { flow, ...fields } = s.asset.attributes
    return { ...fields, name: s.asset.name, relations: s.relations }
  }
  for (const d of differences(summary(a), summary(b)))
    add(d.key, `${text(d.before)} → ${text(d.after)}`, '复核属性与依赖影响')
  const flows = [a, b].map((s) => s.asset.attributes.flow)
  if (!flows.every((f) => isData(f) && Array.isArray(f.nodes) && Array.isArray(f.edges))) {
    add('图纸缺失', '至少一侧无可解析流程图，无法判断节点增删', '补齐版本图纸')
    return { rows, hot: [] }
  }
  const parts = (key: string) => flows.map((f) => ((f as Data)[key] as unknown[]).filter(isData))
  for (const k of ['nodes', 'edges', 'lanes']) {
    if (k === 'lanes' && !flows.every((f) => Array.isArray((f as Data).lanes))) {
      if (flows.some((f) => Array.isArray((f as Data).lanes))) add('泳道', '泳道配置变化', '检查责任分工')
      continue
    }
    const [left, right] = parts(k).map((items) => new Map(items.map((n) => [String(n.id), n])))
    for (const id of new Set([...left.keys(), ...right.keys()])) {
      const old = left.get(id),
        next = right.get(id),
        item = (next || old)!
      const diff = differences(old || {}, next || {})
      if (old && next && !diff.length) continue
      for (const n of [old, next])
        if (n) {
          hot.add(id)
          if (n.from) hot.add(String(n.from))
          if (n.to) hot.add(String(n.to))
        }
      add(
        String(item.name || `${item.from} → ${item.to}`),
        `${!old ? '新增' : !next ? '删除' : '修改'}${k === 'edges' ? '分支' : k === 'nodes' ? '节点' : '泳道'} · ` +
          diff.map((d) => `${d.key} ${text(d.before)} → ${text(d.after)}`).join('，'),
        k === 'edges' ? '核验分支条件与路径可达性' : '核对业务规则、责任与输入输出',
      )
    }
  }
  const [left, right] = parts('nodes')
  const names = (nodes: Data[]) => nodes.filter((n) => n.type === 'task').map((n) => String(n.name).trim())
  const tasks = names(right)
  if (a.asset.id !== b.asset.id && tasks.length && JSON.stringify(names(left)) === JSON.stringify(tasks))
    add('疑似重复流程', '任务名称及存储顺序相同', '对照分支与执行角色后评估复用')
  for (const name of new Set(tasks))
    if (tasks.filter((t) => t === name).length > 1) add(name, '存在同名任务', '确认是否重复流转')
  for (const n of right)
    if (/人工|手工/.test([n.name, n.operationMode, n.rule].join(' ')))
      add(String(n.name), '包含人工操作描述', '结合实际耗时评估自动化收益')
  return { rows, hot: [...hot] }
})
function exportDiff() {
  saveReport(
    '流程差异分析',
    pair.value
      .map((s) =>
        s
          ? `<h2>${esc(s.asset.name)} v${esc(s.asset.version)}</h2>${flowSvg(s.asset.attributes, report.value.hot)}`
          : '',
      )
      .join('') +
      report.value.rows
        .map((r) => `<article><h3>${esc(r.name)}</h3>${esc(r.detail)}<p>${esc(r.advice)}</p></article>`)
        .join(''),
  )
}
</script>
<template>
  <section class="compare">
    <aside class="panel padded">
      <div v-for="s in sides" :key="s.title">
        <label
          >{{ s.title }}流程<select v-model="s.id">
            <option value="">选择流程</option>
            <option v-for="a in assets" :key="a.id" :value="String(a.id)">{{ a.name }} · {{ a.code }}</option>
          </select></label
        ><select v-model="s.version" :aria-label="s.title + '版本'">
          <option value="">所选基线</option>
          <option v-for="v in s.versions" :key="v" :value="String(v)">v{{ v }}</option>
        </select>
        <p v-if="s.error" class="inline-error">{{ s.error }}</p>
      </div>
    </aside>
    <section v-for="s in sides" :key="s.title" class="panel padded">
      <h3>{{ s.title }} · {{ s.snapshot?.asset.name }} {{ s.snapshot ? 'v' + s.snapshot.asset.version : '' }}</h3>
      <BpmnEditor
        v-if="s.snapshot"
        :key="s.id + s.version"
        :model-value="s.snapshot.asset.attributes"
        :hot="report.hot"
        readonly
      />
      <p v-else>{{ s.busy ? '读取中…' : '请选择流程与版本' }}</p>
    </section>
  </section>
  <section v-if="pair[0] && pair[1]" class="panel">
    <div class="panel-heading">
      <h3>差异与优化建议 · {{ report.rows.length }}</h3>
      <button class="button" @click="exportDiff">导出报告</button
      ><RouterLink
        v-if="editor"
        class="button primary"
        :to="{ path: '/modeling', query: { new: '1', asset: pair[1].asset.id, domain: 'BUSINESS' } }"
        >发起对比流程变更</RouterLink
      >
    </div>
    <p class="padded muted">按节点与连线 ID 比对，红框标记变化位置。人工与重复提示仅供复核。</p>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>节点 / 字段</th>
            <th>变更内容</th>
            <th>优化建议</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(r, i) in report.rows" :key="i">
            <td>{{ r.name }}</td>
            <td>{{ r.detail }}</td>
            <td>{{ r.advice }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
<style scoped>
.compare {
  display: grid;
  grid-template-columns: 200px repeat(2, minmax(0, 1fr));
  gap: 10px;
}
.compare > * {
  min-width: 0;
}
select {
  width: 100%;
  margin: 6px 0;
}
td {
  white-space: normal;
  overflow-wrap: anywhere;
}
@media (max-width: 950px) {
  .compare {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
