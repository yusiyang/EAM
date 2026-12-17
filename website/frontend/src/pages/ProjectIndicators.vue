<script setup lang="ts">
import { computed, ref } from 'vue'
import { download, sameId, type Data, type RecordRow } from '../api'
import type { Ledger } from './ProjectReview.vue'
import Chart from '../Chart.vue'
import { label } from '../ui'
const props = defineProps<{ projects: RecordRow[]; changes: RecordRow[]; ledger: Ledger; loading: boolean }>()
const emit = defineEmits<{ open: [id: unknown] }>()
const from = ref(''),
  to = ref(''),
  group = ref('department'),
  failed = ref(false)
const invalid = computed(() => !!from.value && !!to.value && from.value > to.value)
function during(value: unknown) {
  const date = new Date(String(value))
  return (!from.value || date >= new Date(`${from.value}T00:00:00`)) && (!to.value || date <= new Date(`${to.value}T23:59:59.999`))
}
function ratio(n: number, d: number) {
  return d ? `${((n * 100) / d).toFixed(1)}% (${n}/${d})` : '—'
}
const rows = computed(() =>
  props.projects
    .map((p) => {
      const decisions = props.ledger.decisions.filter((d) => sameId(d.projectId, p.id) && during(d.at))
      const reviews = decisions.filter((d) => ['approve_pre_review', 'return_pre_review'].includes(d.action))
      const events = props.ledger.events.filter((e) => sameId(e.projectId, p.id) && during(e.at))
      const latest = [...new Map([...events].reverse().map((e) => [e.recordId, e])).values()]
      const risks = latest.filter((e) => e.collection === 'risks')
      const closed = risks.filter((e) => e.snapshot.status === 'CLOSED').length
      const docs = latest.filter((e) => e.collection === 'project-closeouts')
      const complete = docs.filter((e) => {
        const d = e.snapshot.data
        return (
          d?.topologyId &&
          d.interfaceDocumentId &&
          d.implementationPlanId &&
          Array.isArray(d.assetVersionIds) &&
          d.assetVersionIds.length &&
          Array.isArray(d.baselineIds) &&
          d.baselineIds.length
        )
      }).length
      const assessment = props.ledger.entries.find(
        (e) => sameId(e.projectId, p.id) && e.kind === 'REPORT' && e.data.decision === 'approve_pre_review' && during(e.at),
      )?.data.assessment as Data | undefined
      const duplicate = assessment?.duplicate || '待核验',
        roadmap = assessment?.roadmap || '待核验'
      const returns = decisions.filter((d) => d.action.startsWith('return_')).length
      const changes = props.changes.filter((c) => sameId(c.projectId, p.id) && during(c.createdAt)).length
      const reasons = []
      if (returns) reasons.push(`退回 ${returns} 次`)
      if (closed < risks.length) reasons.push(`未关闭风险 ${risks.length - closed} 项`)
      if (complete < docs.length) reasons.push('竣工资料缺项')
      if (duplicate === '是') reasons.push('重复建设')
      if (roadmap === '否') reasons.push('偏离路线图')
      return {
        p,
        department: String(p.data?.department || '未指定'),
        businessDomain: String(p.data?.businessDomain || '未指定'),
        reviews: reviews.length,
        approved: reviews.filter((d) => d.action === 'approve_pre_review').length,
        changes,
        risks: risks.length,
        closed,
        docs: docs.length,
        complete,
        duplicate,
        roadmap,
        reasons: reasons.join('、'),
        activity: decisions.length + events.length + changes,
      }
    })
    .filter((r) => (!failed.value || r.reasons) && ((!from.value && !to.value) || r.activity)),
)
type Row = (typeof rows.value)[number]
function summarize(items: Row[]) {
  const count = (key: 'approved' | 'reviews' | 'changes' | 'closed' | 'risks' | 'complete' | 'docs') =>
    items.reduce((sum, r) => sum + r[key], 0)
  return [
    ratio(count('approved'), count('reviews')),
    count('changes'),
    ratio(count('closed'), count('risks')),
    ratio(count('complete'), count('docs')),
  ]
}
const groups = computed(() => {
  const map = new Map<string, Row[]>()
  for (const r of rows.value) {
    const k = group.value === 'department' ? r.department : r.businessDomain
    const a = map.get(k) || []
    a.push(r)
    map.set(k, a)
  }
  return Array.from(map, ([k, items]) => [
    k,
    items.length,
    ...summarize(items),
    items.filter((r) => r.duplicate === '是').length,
    items.filter((r) => r.roadmap === '否').length,
    items.filter((r) => r.reasons).length,
  ])
})
const metrics = ['立项预审通过率', '周期内变更数', '风险整改完成率', '竣工资料完整率']
const headers = ['项目编号', '项目名称', '责任部门', '业务域', ...metrics, '重复建设', '遵从路线图', '不合格记录']
const groupHeaders = computed(() => [
  group.value === 'department' ? '部门' : '业务域',
  '项目数',
  ...metrics,
  '重复建设数',
  '偏离路线图数',
  '不合格项目数',
])
const statusChart = computed(() => ({
  tooltip: { trigger: 'item' as const },
  legend: { bottom: 0 },
  color: ['#c00000', '#e3423b', '#de9820', '#f5b355', '#ffda98'],
  series: [
    {
      type: 'pie' as const,
      radius: ['44%', '68%'],
      center: ['50%', '40%'],
      label: { show: false },
      data: [...new Set(rows.value.map((r) => r.p.status))].map((s) => ({
        name: label(String(s)),
        value: rows.value.filter((r) => r.p.status === s).length,
      })),
    },
  ],
}))
const chart = computed(() => ({
  tooltip: { trigger: 'axis' as const },
  grid: { left: 35, right: 15, bottom: 50, top: 15 },
  xAxis: { type: 'category' as const, data: rows.value.map((r) => String(r.p.code)), axisLabel: { rotate: 20 } },
  yAxis: { type: 'value' as const, minInterval: 1 },
  series: [{ type: 'bar' as const, itemStyle: { color: '#c00000' }, data: rows.value.map((r) => r.changes) }],
}))
function exportReport() {
  const report = [
    ['起始日期', from.value || '不限', '结束日期', to.value || '不限'],
    groupHeaders.value,
    ...groups.value,
    [],
    headers,
    ...rows.value.map((r) => [
      r.p.code,
      r.p.name,
      r.department,
      r.businessDomain,
      ...summarize([r]),
      r.duplicate,
      r.roadmap,
      r.reasons,
    ]),
  ]
  const csv = report
    .map((row) =>
      row
        .map(
          (cell) =>
            '"' +
            String(cell ?? '')
              .replace(/^([\s]*[=+@-])/, "'$1")
              .replaceAll('"', '""') +
            '"',
        )
        .join(','),
    )
    .join('\r\n')
  download(new Blob(['\uFEFF', csv], { type: 'text/csv;charset=utf-8' }), `项目治理_${from.value || '开始'}_${to.value || '至今'}.csv`)
}
</script>
<template>
  <section class="panel padded">
    <div class="controls">
      <label>从 <input v-model="from" type="date" /></label><label>至 <input v-model="to" type="date" /></label
      ><select v-model="group" aria-label="汇总方式">
        <option value="department">按责任部门</option>
        <option value="businessDomain">按业务域</option></select
      ><label><input v-model="failed" type="checkbox" /> 仅不合格项目</label
      ><button class="button primary" :disabled="loading || invalid || !rows.length" @click="exportReport">导出周期报表</button>
    </div>
    <p v-if="invalid" role="alert" class="inline-error">结束日期不能早于开始日期。</p>
    <p class="muted">
      按本地日期统计预审通过与退回、工单创建及期内有操作的项目风险和归档记录。整改率按风险最后一次状态已关闭计算，完整率检查三份资料、资产版本和基线引用。退回历史计入不合格清单。无样本显示
      —。
    </p>
    <div v-if="!loading && rows.length && !invalid">
      <div class="metrics">
        <div class="metric" v-for="(v, i) in summarize(rows)" :key="i">
          <span>{{ metrics[i] }}</span
          ><strong>{{ v }}</strong>
        </div>
      </div>
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th v-for="h in groupHeaders" :key="h">{{ h }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in groups" :key="r[0]">
              <td v-for="(v, i) in r" :key="i">{{ v }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="dash-row">
        <div>
          <h3>当前项目状态分布</h3>
          <Chart :option="statusChart" height="210px" label="项目状态分布" />
        </div>
        <div>
          <h3>项目变更频次</h3>
          <Chart :option="chart" height="210px" label="项目周期变更数" />
        </div>
      </div>
      <h3>{{ failed ? '不合格项目' : '项目明细' }} · {{ rows.length }}</h3>
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th v-for="h in headers" :key="h">{{ h }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in rows" :key="r.p.id">
              <td>
                <button class="link" @click="emit('open', r.p.id)">{{ r.p.code }}</button>
              </td>
              <td>
                {{ r.p.name }}<small>{{ label(String(r.p.status)) }}</small>
              </td>
              <td>{{ r.department }}</td>
              <td>{{ r.businessDomain }}</td>
              <td v-for="(v, i) in summarize([r])" :key="i">{{ v }}</td>
              <td>{{ r.duplicate }}</td>
              <td>{{ r.roadmap }}</td>
              <td class="inline-error">{{ r.reasons || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <p v-else-if="!invalid">{{ loading ? '正在汇总…' : '暂无符合条件的项目' }}</p>
  </section>
</template>
<style scoped>
.metric strong {
  font-size: 20px;
}
small {
  display: block;
  color: var(--muted);
}
h3 {
  margin: 18px 0 12px;
}
</style>
