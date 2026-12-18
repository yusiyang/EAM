<script setup lang="ts">
import { computed, ref } from 'vue'
import { isData, type GraphData, type Asset } from './api'
import { indexGraph, escapeHtml as esc, saveReport } from './businessModel'
const props = defineProps<{ graph: GraphData }>()
const org = ref(false),
  idx = computed(() => indexGraph(props.graph))
const rules = [
  ['业务域完整性', '补齐目的、定义、范围、责任部门'],
  ['流程建模覆盖率', '在流程版本中保存含节点与连线的流程图'],
  ['业务实体标准化', '补齐业务对象、定义、核心标识和操作类型'],
  ['能力目录完善度', '补齐所属领域、层级、责任组件和责任活动'],
  ['资产更新及时性', '复核超过 365 天或缺少更新时间的资产'],
]
const grade = (v: number) => (v >= 90 ? '成熟' : v >= 75 ? '优化' : v >= 60 ? '规范' : '初始')
function evaluate(name: string, assets: Asset[]) {
  const groups = ['DOMAIN', 'PROCESS', 'ENTITY', 'CAPABILITY', ''].map((type) =>
    assets.filter((a) => !type || a.type === type),
  )
  const metrics = groups.map((list, i) => {
    const good = list.filter((a) => {
      const v = a.attributes,
        has = (...values: unknown[]) => values.every((x) => String(x ?? '').trim().length > 0)
      switch (i) {
        case 0:
          return has(v.purpose, v.definition, v.scope, v.department || v.departments)
        case 1:
          return (
            v.hasDiagram === true || isData(v.flow) &&
            Array.isArray(v.flow.nodes) &&
            v.flow.nodes.length &&
            Array.isArray(v.flow.edges) &&
            v.flow.edges.length
          )
        case 2:
          return has(v.businessObject, v.definition, v.isCore, v.implementationMode)
        case 3:
          return has(
            v.domainName || v.domainCode,
            v.level,
            v.responsibleComponent || v.responsibleComponentText,
            v.activity || v.responsibleActivityText,
          )
        default: {
          const age = Date.now() - Date.parse(String(a.updatedAt))
          return age >= 0 && age <= 365 * 86400000
        }
      }
    }).length
    return {
      name: rules[i][0],
      advice: rules[i][1],
      good,
      total: list.length,
      score: list.length ? (good / list.length) * 100 : 0,
    }
  })
  const score = Math.round(metrics.reduce((sum, m) => sum + m.score, 0) / 5)
  return { name, score, metrics, grade: grade(score) }
}
const total = computed(() => evaluate('全域', props.graph.nodes))
const groups = computed(() => {
  const list = props.graph.nodes
  if (org.value) {
    const map = new Map<string, Asset[]>()
    for (const a of list) {
      const key = String(a.attributes.branch || a.attributes.branchName || a.orgId)
      if (!map.has(key)) map.set(key, [])
      map.get(key)!.push(a)
    }
    return [...map].map(([key, rows]) => evaluate(key, rows))
  }
  return list
    .filter((a) => a.type === 'DOMAIN')
    .map((a) => {
      const set = new Set([a])
      for (const item of set) {
        for (const child of idx.value.children.get(item) || []) set.add(child)
        if (item.type === 'DOMAIN')
          for (const other of idx.value.links.get(item) || []) if (other.type !== 'DOMAIN') set.add(other)
        if (item.type === 'PROCESS')
          for (const other of idx.value.links.get(item) || []) if (other.type === 'ENTITY') set.add(other)
      }
      return evaluate(a.name + ' · ' + a.code, [...set])
    })
    .sort((a, b) => a.score - b.score)
})
const method =
  '五维等权，各占 20%。每维按符合条件的资产数除以该类总数，缺样本计 0。60 / 75 / 90 分为规范、优化、成熟门槛。领域统计含下级、直接关联资产与流程关联实体，更新按今天回溯，流程只计版本内图纸。'
function report() {
  saveReport(
    '业务架构成熟度评估',
    method +
      [total.value, ...groups.value]
        .map(
          (g) =>
            `<article><h2>${esc(g.name)} · ${g.score} · ${g.grade}</h2>${g.metrics.map((m) => `<p>${m.name} ${m.good}/${m.total} · ${Math.round(m.score)} 分 ${m.score < 75 ? m.advice : ''}</p>`).join('')}</article>`,
        )
        .join(''),
  )
}
</script>
<template>
  <template v-if="graph.nodes.length">
    <section class="panel padded">
      <div class="button-row">
        <h2>全域 {{ total.score }} 分 · {{ total.grade }}</h2>
        <button class="button" @click="report">导出评估报表</button>
      </div>
      <p class="muted">{{ method }}</p>
      <div class="metrics">
        <div v-for="m in total.metrics" :key="m.name">
          <b>{{ m.name }}</b>
          <h2>{{ Math.round(m.score) }} 分</h2>
          <small>{{ m.good }} / {{ m.total }} · {{ m.advice }}</small>
        </div>
      </div>
    </section>
    <section class="panel padded">
      <div class="segmented">
        <button :aria-pressed="!org" @click="org = false">业务域</button
        ><button :aria-pressed="org" @click="org = true">机构</button>
      </div>
      <p v-if="org" class="muted">按分支名称或可见机构 ID 统计，仅含当前账号授权范围。</p>
      <div class="bars">
        <details v-for="g in groups" :key="g.name">
          <summary>
            <span>{{ g.name }}</span
            ><span><i :style="{ width: g.score + '%' }" /></span><b>{{ g.score }} · {{ g.grade }}</b>
          </summary>
          <p v-for="m in g.metrics" :key="m.name">
            {{ m.name }} · {{ m.good }} / {{ m.total }} · {{ Math.round(m.score) }} 分
          </p>
        </details>
      </div>
    </section>
    <section class="panel padded">
      <h3>短板与整改建议 · 单项低于 75 分</h3>
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th>板块</th>
              <th>指标</th>
              <th>达标 / 总数</th>
              <th>优化方向</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="g in groups" :key="g.name"
              ><tr v-for="m in g.metrics.filter((m) => m.score < 75)" :key="m.name">
                <td>{{ g.name }}</td>
                <td>{{ m.name }}</td>
                <td>{{ m.good }} / {{ m.total }}</td>
                <td>{{ m.advice }}</td>
              </tr></template
            >
          </tbody>
        </table>
      </div>
    </section>
  </template>
  <p v-else>当前基线暂无可评估业务资产。</p>
</template>
<style scoped>
.metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 16px;
  margin-top: 16px;
}
.metrics h2 {
  color: var(--action);
}
small {
  color: var(--muted);
}
.bars {
  max-height: 420px;
  overflow: auto;
}
summary {
  display: grid;
  align-items: center;
  grid-template-columns: 30% 1fr 85px;
  gap: 12px;
  padding: 10px;
  cursor: pointer;
}
summary span:nth-child(2) {
  background: var(--selected-surface);
}
i {
  display: block;
  height: 14px;
  background: var(--action);
  border-radius: 2px;
}
</style>
