<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Boxes, Network, Server } from 'lucide-vue-next'
import { sameId, type Asset } from '../api'
import { label } from '../ui'
const props = defineProps<{ tab: string; assets: Asset[]; all: Asset[]; editable: boolean }>()
const emit = defineEmits<{ select: [a: Asset] }>()
const router = useRouter(),
  detail = ref<Asset>(),
  target = ref(''),
  failure = ref(''),
  selected = ref<Asset>()
const applications = computed(() => props.all.filter((a) => a.domain === 'APPLICATION'))
const byCode = computed(() => new Map(applications.value.map((a) => [a.code, a])))
function group(a: Asset) {
  const f = a.attributes
  if (props.tab === '782') return label(a.type)
  if (props.tab === '792')
    return String(
      f.infrastructureLayer ||
        (a.domain === 'APPLICATION' ? '部署层' : ['RACK', 'ROOM', 'DATACENTER'].includes(a.type) ? '物理层' : '资源层'),
    )
  return String(f.applicationLayer || (f.category === '外部系统' ? '外联应用' : '待分类'))
}
const groups = computed(() => {
  const map = new Map<string, Asset[]>()
  if (props.tab === '792') for (const k of ['物理层', '资源层', '部署层']) map.set(k, [])
  for (const a of props.assets) {
    const k = group(a)
    if (!map.has(k)) map.set(k, [])
    map.get(k)!.push(a)
  }
  return Array.from(map.entries())
})
const tree = computed(() => {
  const children = new Map<string, Asset[]>(),
    seen = new Set<string>(),
    rows: { a: Asset; depth: number }[] = []
  for (const a of props.assets) {
    const p = String(a.attributes.parentCode || '')
    if (!children.has(p)) children.set(p, [])
    children.get(p)!.push(a)
  }
  const visible = new Set(props.assets.map((a) => a.code))
  function visit(a: Asset, depth: number) {
    if (seen.has(a.code)) return
    seen.add(a.code)
    rows.push({ a, depth })
    for (const child of children.get(a.code) || []) visit(child, depth + 1)
  }
  for (const a of props.assets) if (!visible.has(String(a.attributes.parentCode || ''))) visit(a, 0)
  for (const a of props.assets) visit(a, 0)
  return rows
})
function bind(a?: Asset, parent?: Asset) {
  if (!props.editable || !a) return
  failure.value = ''
  if (parent) {
    const seen = new Set([a.code])
    let node: Asset | undefined = parent
    while (node) {
      if (seen.has(node.code)) {
        failure.value = '上级关系将形成循环，请重新选择。'
        return
      }
      seen.add(node.code)
      node = byCode.value.get(String(node.attributes.parentCode || ''))
    }
  }
  void router.push({
    path: '/modeling',
    query: {
      new: '1',
      asset: parent ? String(a.id) : target.value || undefined,
      bind: String(parent?.id || a.id),
      domain: 'APPLICATION',
      type: 'SYSTEM',
      link: parent ? 'PART_OF' : 'DEPENDS_ON',
    },
  })
}
function drop(e: DragEvent, parent?: Asset) {
  bind(
    props.assets.find((a) => sameId(a.id, e.dataTransfer?.getData('text/plain'))),
    parent,
  )
}
</script>
<template>
  <div class="layers">
    <p v-if="failure" role="alert" class="feedback danger">{{ failure }}</p>
    <div v-if="tab === '767'" class="tree">
      <div
        v-for="{ a, depth } in tree"
        :key="a.id"
        :style="{ paddingLeft: `${Math.min(depth, 12) * 22}px` }"
        @dragover.prevent
        @drop.prevent="drop($event, a)"
      >
        <button
          class="button"
          :draggable="editable"
          @dragstart="$event.dataTransfer?.setData('text/plain', String(a.id))"
          @click="() => { selected = a; detail = a }"
        >
          <Network :size="15" />{{ a.name }} · {{ group(a) }} · {{ a.attributes.level || a.code }}
        </button>
        <button v-if="editable && selected && selected.id !== a.id" class="link" @click="bind(selected, a)">
          设为 {{ selected.name }} 的上级
        </button>
      </div>
    </div>
    <template v-else>
      <div v-if="editable" class="drop" @dragover.prevent @drop.prevent="drop">
        <select v-model="target" aria-label="绑定目标">
          <option value="">新建系统草稿</option>
          <option v-for="a in applications" :key="a.id" :value="String(a.id)">{{ a.name }}</option>
        </select>
        将资源拖放到此处绑定，或点击资源查看详情
      </div>
      <div class="tree">
        <details v-for="[key, items] in groups" :key="key" open>
          <summary>{{ key }} · {{ items.length }}</summary>
          <button
            v-for="a in items"
            :key="a.id"
            class="button"
            :draggable="editable && a.domain === 'TECHNOLOGY'"
            @dragstart="$event.dataTransfer?.setData('text/plain', String(a.id))"
            @click="() => { detail = a; emit('select', a) }"
          >
            <component :is="a.type === 'SERVER' ? Server : a.type === 'NETWORK' ? Network : Boxes" :size="15" />{{ a.name }}
          </button>
        </details>
      </div>
    </template>
    <el-dialog :model-value="!!detail" :title="detail?.name" @close="detail = undefined">
      <template v-if="detail"
        ><p>{{ detail.code }} · {{ label(detail.type) }} · {{ group(detail) }}</p>
        <pre>{{ JSON.stringify(detail.attributes, null, 2) }}</pre>
        <div v-if="editable" class="button-row">
          <RouterLink class="button" :to="{ query: { new: '1', asset: String(detail.id) } }">编辑属性草稿</RouterLink
          ><button v-if="detail.domain === 'TECHNOLOGY'" class="button primary" @click="bind(detail)">绑定到目标</button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>
<style scoped>
.layers {
  padding: 12px 16px;
}
.tree {
  max-height: 390px;
  overflow: auto;
}
.tree button {
  margin: 4px;
}
.drop {
  padding: 12px;
  border: 1px dashed var(--action);
  margin-bottom: 10px;
}
summary {
  cursor: pointer;
  padding: 8px;
  border-bottom: 1px solid var(--line);
}
pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 45vh;
  overflow: auto;
}
</style>
