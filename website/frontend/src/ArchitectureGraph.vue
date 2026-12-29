<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { api, BASE, download, errorText, loadGraph, sameId, user, type Asset, type GraphData } from './api'
import { assetDetailRoute } from './modelReference'
import { domainLabels, label, matches, useResource } from './ui'
import Topology from './Topology.vue'
import ResourceState from './ResourceState.vue'
import RelationshipMatrix from './RelationshipMatrix.vue'

const props = defineProps<{ refresh: number; matrix?: boolean; simulation?: boolean }>()
const board = ref<HTMLElement>(),
  business = ref(''),
  chain = ref(''),
  message = ref('')
const partition = (a: Asset) => String(a.attributes?.businessDomain || a.attributes?.所属业务域 || a.attributes?.业务域 || '未提供')
const partitions = computed(() => [...new Set(data.value.nodes.map(partition))].sort())
let timer: number | undefined,
  generation = 0
async function sync() {
  if (document.hidden || busy.value) return
  const version = ++generation
  try {
    const graph = await loadGraph('')
    if (version === generation) data.value = graph
    if (version === generation) error.value = ''
  } catch (e) {
    if (version === generation) message.value = '自动刷新失败，当前为上次结果 · ' + errorText(e)
  }
}
onMounted(() => {
  if (props.simulation) {
    timer = window.setInterval(sync, 15000)
    window.addEventListener('focus', sync)
  }
})
onBeforeUnmount(() => {
  generation++
  clearInterval(timer)
  window.removeEventListener('focus', sync)
})
interface Diagram {
  id: string
  fileName: string
  createdAt: string
}
const library = ref<Diagram[]>([]),
  librarySearch = ref('')
async function diagrams() {
  try {
    library.value = (await api<Diagram[]>('/attachments')).filter(
      (f) => f.fileName.startsWith('仿真拓扑-') && f.fileName.endsWith('.png'),
    )
  } catch (e) {
    message.value = errorText(e)
  }
}
async function retrieve(f: Diagram) {
  try {
    download((await api<{ blob: Blob }>(`/attachments/${encodeURIComponent(f.id)}/download`, { file: true })).blob, f.fileName)
  } catch (e) {
    message.value = errorText(e)
  }
}
async function capture(save: boolean) {
  const boxes = [...(board.value?.querySelectorAll<HTMLElement>('.graph-node') ?? [])]
  if (!boxes.length) return
  try {
    const canvas = document.createElement('canvas'),
      ctx = canvas.getContext('2d')!
    const left = Math.min(...boxes.map((b) => b.offsetLeft)) - 50,
      top = Math.min(...boxes.map((b) => b.offsetTop)) - 48
    const w = Math.max(...boxes.map((b) => b.offsetLeft + b.offsetWidth)) - left + 65
    const h = Math.max(...boxes.map((b) => b.offsetTop + b.offsetHeight)) - top + 45
    const scale = Math.min(2, 15000 / w, 15000 / h, Math.sqrt(30000000 / (w * h)))
    canvas.width = w * scale
    canvas.height = h * scale
    ctx.scale(scale, scale)
    ctx.fillStyle = 'white'
    ctx.fillRect(0, 0, w, h)
    ctx.translate(-left, -top)
    ctx.strokeStyle = '#8b99ab'
    ctx.lineWidth = 1.6
    board.value?.querySelectorAll<SVGPathElement>('.graph-lines g path').forEach((path) => {
      ctx.stroke(new Path2D(path.getAttribute('d')!))
      const p = path.getPointAtLength(path.getTotalLength()),
        q = path.getPointAtLength(path.getTotalLength() - 5)
      ctx.save()
      ctx.translate(p.x, p.y)
      ctx.rotate(Math.atan2(p.y - q.y, p.x - q.x))
      ctx.beginPath()
      ctx.moveTo(-9, -5)
      ctx.lineTo(0, 0)
      ctx.lineTo(-9, 5)
      ctx.stroke()
      ctx.restore()
    })
    boxes.forEach((b) => {
      const x = b.offsetLeft,
        y = b.offsetTop
      ctx.fillStyle = '#fff'
      ctx.fillRect(x, y, b.offsetWidth, b.offsetHeight)
      ctx.strokeStyle = b.ariaPressed === 'true' ? '#c00000' : '#8898ab'
      ctx.strokeRect(x, y, b.offsetWidth, b.offsetHeight)
      ctx.fillStyle = '#202738'
      ctx.font = 'bold 14px sans-serif'
      ctx.fillText(b.querySelector('strong')!.textContent!, x + 9, y + 24, 150)
      ctx.font = '12px sans-serif'
      ctx.fillText(b.querySelector('small')!.textContent!, x + 9, y + 44, 150)
    })
    const title = (selected.value?.name || [business.value, chain.value, domain.value, search.value].filter(Boolean).join('-') || '全域')
      .replace(/[^\p{L}\p{N}._-]/gu, '_')
      .slice(0, 45)
    const file = new File(
      [await new Promise<Blob>((resolve, reject) => canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('图像过大，请缩小范围')))))],
      `仿真拓扑-${title}-${Date.now()}.png`,
      { type: 'image/png' },
    )
    if (!save) return download(file, file.name)
    const form = new FormData()
    form.append('file', file)
    const res = await fetch(`${BASE}/attachments`, {
      method: 'POST',
      body: form,
      headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session')}` },
    })
    if (!res.ok) throw new Error(`保存失败（${res.status}），请检查权限和 5 MiB 文件限制`)
    message.value = `已保存至拓扑文档库 · ${(await res.json()).fileName}`
    await diagrams()
  } catch (e) {
    message.value = errorText(e)
  }
}
const { data, busy, error, load } = useResource<GraphData>({ nodes: [], edges: [] })
const domain = ref(''),
  search = ref(''),
  focus = ref('')
function reload() {
  generation++
  message.value = ''
  return load(() => loadGraph('', { refresh: true }))
}
watch(() => props.refresh, reload, { immediate: true })
const assets = computed(() => new Map(data.value.nodes.map((node) => [String(node.id), node])))
const edges = computed(() =>
  data.value.edges.filter((edge) => assets.value.has(String(edge.sourceId)) && assets.value.has(String(edge.targetId))),
)
const selected = computed(() => assets.value.get(focus.value))
const selectedRoute = computed(() => selected.value ? assetDetailRoute(selected.value) : null)
const neighbors = computed(() =>
  edges.value
    .filter((edge) => sameId(edge.sourceId, focus.value) || sameId(edge.targetId, focus.value))
    .map((edge) => {
      const outgoing = sameId(edge.sourceId, focus.value)
      return { edge, outgoing, node: assets.value.get(String(outgoing ? edge.targetId : edge.sourceId))! }
    }),
)
const dependencies = computed(() => {
  if (!props.simulation || !selected.value) return []
  return [false, true].flatMap((outgoing) => {
    const adjacency = new Map<string, string[]>()
    for (const edge of edges.value) {
      const key = String(outgoing ? edge.sourceId : edge.targetId)
      if (!adjacency.has(key)) adjacency.set(key, [])
      adjacency.get(key)!.push(String(outgoing ? edge.targetId : edge.sourceId))
    }
    const depths = new Map([[focus.value, 0]])
    for (const [id, depth] of depths) {
      for (const next of adjacency.get(id) || []) if (!depths.has(next)) depths.set(next, depth + 1)
    }
    return [...depths].filter(([, depth]) => depth > 1).map(([id, depth]) => ({ outgoing, depth, node: assets.value.get(id)! }))
  })
})
const view = computed(() => {
  const ids = new Set<string>()
  if (selected.value) {
    ids.add(focus.value)
    for (const item of neighbors.value) ids.add(String(item.node.id))
  } else {
    for (const node of data.value.nodes) {
      if ((!domain.value || domain.value === node.domain) && matches([node.name, node.code, label(node.type)], search.value))
        ids.add(String(node.id))
    }
  }
  let links = edges.value.filter((e) => ids.has(String(e.sourceId)) && ids.has(String(e.targetId)))
  if (!selected.value && (chain.value || business.value)) {
    links = links.filter((e) => {
      const nodes = [assets.value.get(String(e.sourceId))!, assets.value.get(String(e.targetId))!]
      const domains = nodes.map((n) => n.domain as string)
      return (
        (!business.value || nodes.some((n) => partition(n) === business.value)) &&
        (!chain.value || (domains.includes('APPLICATION') && domains.includes(chain.value)))
      )
    })
    ids.clear()
    links.forEach((e) => {
      ids.add(String(e.sourceId))
      ids.add(String(e.targetId))
    })
    if (!chain.value)
      data.value.nodes
        .filter((n) => partition(n) === business.value && matches([n.name, n.code, label(n.type)], search.value))
        .forEach((n) => ids.add(String(n.id)))
  }
  return { nodes: data.value.nodes.filter((node) => ids.has(String(node.id))), edges: links }
})
function select(node: Asset) {
  focus.value = String(node.id)
}
</script>

<template>
  <section ref="board" class="panel architecture">
    <div v-if="simulation" class="controls">
      <template v-if="!selected">
        <select v-model="business" aria-label="业务域" @change="domain = ''">
          <option value="">全部业务域</option>
          <option v-for="name in partitions" :key="name">{{ name }}</option>
        </select>
        <select v-model="chain" aria-label="应用关联链路" @change="domain = ''">
          <option value="">全部链路</option>
          <option value="DATA">应用—数据</option>
          <option value="INTEGRATION">应用—接口</option>
          <option value="TECHNOLOGY">应用—基础设施</option>
        </select>
      </template>
      <button class="button" :disabled="!view.nodes.length" @click="capture(false)">导出当前拓扑 PNG</button>
      <button
        v-if="['ADMIN', 'REVIEWER', 'DESIGNER'].includes(user?.role || '')"
        class="button"
        :disabled="!view.nodes.length"
        @click="capture(true)"
      >
        保存至附件库
      </button>
      <span class="muted" role="status">{{ message || '每 15 秒同步生效基线，选中节点可查看全部直接关联。' }}</span>
    </div>
    <ResourceState :busy="busy" :error="error" :empty="!data.nodes.length" message="当前基线暂无架构资产" @retry="reload">
      <RelationshipMatrix v-if="matrix" :nodes="data.nodes" :edges="edges" />
      <template v-else>
        <div class="card-head">
          <h2>全域架构全景图</h2>
          <RouterLink class="link" to="/reports?tab=matrix">关系矩阵</RouterLink>
        </div>
        <div class="controls">
          <template v-if="selected">
            <button class="button" @click="focus = ''">返回全景</button>
            <RouterLink v-if="selectedRoute" class="link" :to="selectedRoute">{{ selected.name }} · 查看详情</RouterLink>
          </template>
          <template v-else>
            <select
              v-model="domain"
              aria-label="架构域"
              @change="
                business = '';
                chain = ''
              "
            >
              <option value="">全部架构域</option>
              <option v-for="(name, key) in domainLabels" :key="key" :value="key">{{ name }}</option>
            </select>
            <input v-model="search" type="search" aria-label="搜索架构资产" placeholder="名称、编码或类型" />
          </template>
          <span class="muted">{{ view.nodes.length }} 项资产 · {{ view.edges.length }} 条关系</span>
        </div>
        <Topology v-if="view.nodes.length" :nodes="view.nodes" :edges="view.edges" :selected="focus" @select="select" />
        <p v-else class="empty-mini">没有符合条件的资产。</p>
        <div v-if="selected" class="neighbors">
          <button v-for="item in neighbors" :key="item.edge.id" class="link" @click="select(item.node)">
            {{ item.outgoing ? '出向 →' : '入向 ←' }} {{ label(item.edge.type) }} · {{ item.node.name }}（{{ item.node.code }}）
          </button>
          <button v-for="item in dependencies" :key="`${item.outgoing}-${item.node.id}`" class="link" @click="select(item.node)">
            {{ item.outgoing ? '出向 →' : '入向 ←' }} 第 {{ item.depth }} 层 · {{ item.node.name }}（{{ item.node.code }}）
          </button>
          <span v-if="!neighbors.length" class="muted">当前资产没有直接关联。</span>
        </div>
        <p v-else class="hint muted">选择节点查看跨域入向和出向关系，可继续下钻至关联资产。</p>
      </template>
      <p v-if="edges.length < data.edges.length" class="hint muted">
        有 {{ data.edges.length - edges.length }} 条关系缺少可见端点，未纳入统计。
      </p>
    </ResourceState>
    <details v-if="simulation" class="hint" @toggle="($event.target as HTMLDetailsElement).open && diagrams()">
      <summary>拓扑文档库（按平台附件权限查看）</summary>
      <div class="controls">
        <input v-model="librarySearch" aria-label="查找拓扑" placeholder="检索拓扑文件名或日期" /><span v-if="!library.length"
          >暂无可见拓扑</span
        >
        <button
          v-for="file in library.filter((f) => matches([f.fileName, f.createdAt], librarySearch))"
          :key="file.id"
          class="link"
          @click="retrieve(file)"
        >
          {{ file.fileName }} · {{ file.createdAt.slice(0, 10) }}
        </button>
      </div>
    </details>
  </section>
</template>

<style scoped>
.architecture {
  min-width: 0;
}
.controls,
.neighbors {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 12px 16px;
}
.controls :is(select, input) {
  width: auto;
  max-width: 100%;
}
.neighbors {
  max-height: 145px;
  overflow: auto;
}
.hint {
  padding: 10px 16px;
  margin: 0;
}
.architecture :deep(.graph) {
  height: 380px;
}
</style>
