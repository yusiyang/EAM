<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { Asset } from './api'
import type { DomainRecord } from './domainModel'
import { BUSINESS_COMPONENTS, businessComponentByName, resolveBusinessComponentNames } from './businessComponents'

const props = defineProps<{
  domain?: DomainRecord | null
  domainName: string
  capabilities: Asset[]
  stakeholders: Asset[]
  events: Asset[]
}>()
const emit = defineEmits<{
  selectAsset: [asset: Asset]
  selectComponent: [name: string]
}>()

const text = (value: unknown) => String(value ?? '').trim()
const splitNames = (value: unknown) => Array.from(new Set(
  String(value ?? '').split(/[、；;，,\n]+/).map((part) => part.trim()).filter(Boolean),
))

const domainTitle = computed(() => props.domain?.name || props.domainName || '未命名领域')

/* 外部干系人：来自领域干系人清单的「外部干系人」关系。 */
const externalStakeholders = computed(() => props.stakeholders.filter((asset) => {
  const relation = text(asset.attributes?.relationType)
  return relation.includes('外部干系人') && !relation.includes('如果') && relation.length <= 40
}))

/* 中心业务组件：优先读取干系人清单中的「内部业务组件」；缺失时由关联能力反查组件，再补预设组件目录。 */
const componentNames = computed(() => {
  const names: string[] = []
  const push = (value: string) => {
    const name = value.trim()
    if (name && !names.includes(name)) names.push(name)
  }
  const pushResolved = (value: string) => {
    const token = value.trim()
    if (!token) return
    const resolved = resolveBusinessComponentNames(token)
    if (resolved.length) resolved.forEach(push)
    else push(token)
  }
  for (const asset of props.stakeholders) {
    if (text(asset.attributes?.relationType) === '内部业务组件') pushResolved(asset.name)
  }
  if (names.length) return names
  const capabilities = [...props.capabilities].sort((a, b) => {
    const ao = Number(a.attributes?.sourceOrder)
    const bo = Number(b.attributes?.sourceOrder)
    return (Number.isFinite(ao) ? ao : Number.MAX_SAFE_INTEGER)
      - (Number.isFinite(bo) ? bo : Number.MAX_SAFE_INTEGER)
  })
  for (const capability of capabilities) {
    for (const name of splitNames(capability.attributes?.responsibleComponentText)) pushResolved(name)
  }
  const catalogNames = BUSINESS_COMPONENTS
    .filter((component) => component.group === domainTitle.value || component.group === text(props.domain?.serviceClass))
    .sort((a, b) => a.seq - b.seq)
  for (const component of catalogNames) push(component.name)
  const order = new Map(BUSINESS_COMPONENTS.map((component) => [component.name, component.seq]))
  names.sort((a, b) => (order.get(a) ?? Number.MAX_SAFE_INTEGER) - (order.get(b) ?? Number.MAX_SAFE_INTEGER))
  if (!names.length) {
    for (const capability of capabilities) push(text(capability.attributes?.level2Name))
  }
  return names
})

const eventTypeOf = (asset: Asset) => text(asset.attributes?.eventType) || '其他事件'
const externalStakeholderOf = (asset: Asset) => text(asset.attributes?.externalStakeholder)
const externalEvents = computed(() => props.events.filter((asset) => eventTypeOf(asset) === '外部事件'))

type ContextEventItem = { key: string; name: string; asset: Asset }
type ContextBox = { key: string; name: string; items: ContextEventItem[]; order: number; asset?: Asset }

/* 外部干系人盒子：领域干系人 + 外部事件清单按外部干系人归并。 */
const actorBoxes = computed<ContextBox[]>(() => {
  const boxes: ContextBox[] = []
  const map = new Map<string, ContextBox>()
  const ensure = (name: string) => {
    let box = map.get(name)
    if (!box) {
      box = { key: `actor:${name}`, name, items: [], order: boxes.length }
      boxes.push(box)
      map.set(name, box)
    }
    return box
  }
  for (const stakeholder of externalStakeholders.value) ensure(stakeholder.name).asset = stakeholder
  for (const event of externalEvents.value) {
    ensure(externalStakeholderOf(event) || '未指定外部干系人').items.push({ key: String(event.id), name: event.name, asset: event })
  }
  return boxes.sort((a, b) => b.items.length - a.items.length || a.order - b.order)
})

/* 非外部事件按事件类型分组：条件事件、时间事件等均由 eventType 动态生成。 */
const eventBoxes = computed<ContextBox[]>(() => {
  const map = new Map<string, ContextBox>()
  for (const event of props.events) {
    const type = eventTypeOf(event)
    if (type === '外部事件') continue
    let box = map.get(type)
    if (!box) {
      box = { key: `event:${type}`, name: type, items: [], order: map.size }
      map.set(type, box)
    }
    box.items.push({ key: String(event.id), name: event.name, asset: event })
  }
  return [...map.values()]
})

const componentDescription = (name: string) => businessComponentByName.get(name)?.description || ''
const contextLabel = computed(() => `${domainTitle.value}业务领域上下文背景图：${actorBoxes.value.length} 个外部干系人，${eventBoxes.value.length} 类事件，${componentNames.value.length} 个业务组件`)

/* 动态连线：根据真实 DOM 位置计算外框到中心椭圆的贝塞尔箭头，窗口或内容尺寸变化时重算。 */
const stageRef = ref<HTMLElement | null>(null)
const coreRef = ref<HTMLElement | null>(null)
const links = ref<{ key: string; d: string }[]>([])
let resizeObserver: ResizeObserver | undefined
let linkFrame = 0

function updateLinks() {
  const stage = stageRef.value
  const core = coreRef.value
  if (!stage || !core) return
  const stageRect = stage.getBoundingClientRect()
  const coreRect = core.getBoundingClientRect()
  const cx = coreRect.left + coreRect.width / 2 - stageRect.left
  const cy = coreRect.top + coreRect.height / 2 - stageRect.top
  const rx = coreRect.width / 2
  const ry = coreRect.height / 2
  if (!rx || !ry) return
  const next: { key: string; d: string }[] = []
  for (const box of stage.querySelectorAll<HTMLElement>('[data-ctx-key]')) {
    const rect = box.getBoundingClientRect()
    const left = box.dataset.ctxSide === 'left'
    const sx = (left ? rect.right : rect.left) - stageRect.left
    const sy = rect.top + rect.height / 2 - stageRect.top
    const dx = sx - cx
    const dy = sy - cy
    const scale = Math.sqrt((dx / rx) ** 2 + (dy / ry) ** 2)
    if (!Number.isFinite(scale) || scale <= 1) continue
    const tx = cx + dx / scale
    const ty = cy + dy / scale
    const c1x = sx + (tx - sx) * 0.42
    const c2x = tx + (sx - tx) * 0.34
    next.push({
      key: box.dataset.ctxKey || `${sx}:${sy}`,
      d: `M ${sx.toFixed(1)} ${sy.toFixed(1)} C ${c1x.toFixed(1)} ${sy.toFixed(1)}, ${c2x.toFixed(1)} ${ty.toFixed(1)}, ${tx.toFixed(1)} ${ty.toFixed(1)}`,
    })
  }
  links.value = next
}

function scheduleLinks() {
  if (linkFrame) cancelAnimationFrame(linkFrame)
  linkFrame = requestAnimationFrame(() => {
    linkFrame = 0
    updateLinks()
  })
}

onMounted(() => {
  if (typeof ResizeObserver !== 'undefined' && stageRef.value) {
    resizeObserver = new ResizeObserver(scheduleLinks)
    resizeObserver.observe(stageRef.value)
    if (coreRef.value) resizeObserver.observe(coreRef.value)
  }
  scheduleLinks()
})

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  if (linkFrame) cancelAnimationFrame(linkFrame)
})

watch(
  [actorBoxes, eventBoxes, componentNames, domainTitle],
  async () => {
    await nextTick()
    scheduleLinks()
  },
  { flush: 'post' },
)
</script>

<template>
  <section class="context-card" :aria-label="contextLabel">
    <header class="context-head">
      <h2>{{ domainTitle }}业务领域上下文背景图</h2>
      <span class="context-stats">
        <b>{{ actorBoxes.length }}</b> 个外部干系人
        <i aria-hidden="true">·</i>
        <b>{{ eventBoxes.length }}</b> 类事件
        <i aria-hidden="true">·</i>
        <b>{{ componentNames.length }}</b> 个业务组件
      </span>
    </header>

    <div ref="stageRef" class="context-stage">
      <svg class="context-links" aria-hidden="true">
        <defs>
          <marker id="context-arrow" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
            <path d="M 0 0 L 8 4 L 0 8 Z" fill="#c9a3a3" />
          </marker>
        </defs>
        <path v-for="link in links" :key="link.key" :d="link.d" marker-end="url(#context-arrow)" />
      </svg>

      <div class="context-col context-col-left">
        <article
          v-for="box in actorBoxes"
          :key="box.key"
          class="context-box context-actor"
          :class="{ 'is-clickable': box.asset }"
          :data-ctx-key="box.key"
          data-ctx-side="left"
          @click="box.asset && emit('selectAsset', box.asset)"
        >
          <button
            v-if="box.asset"
            type="button"
            class="context-box-title is-clickable"
            :aria-label="`${box.name}，查看干系人速览`"
            @click.stop="emit('selectAsset', box.asset)"
          >{{ box.name }}</button>
          <h3 v-else>{{ box.name }}</h3>
          <ul v-if="box.items.length">
            <li v-for="item in box.items" :key="item.key">
              <button
                type="button"
                class="context-event-link"
                :aria-label="`${item.name}，查看事件速览`"
                @click.stop="emit('selectAsset', item.asset)"
              >{{ item.name }}</button>
            </li>
          </ul>
          <p v-else class="context-box-empty">暂无关联外部事件</p>
        </article>
        <p v-if="!actorBoxes.length" class="context-column-empty">暂无外部干系人</p>
      </div>

      <div class="context-center">
        <div ref="coreRef" class="context-oval">
          <div class="context-domain">{{ domainTitle }}</div>
          <div v-if="componentNames.length" class="context-components">
            <button
              v-for="name in componentNames"
              :key="name"
              type="button"
              class="context-component"
              :class="{ 'is-static': !businessComponentByName.has(name) }"
              :title="componentDescription(name) || undefined"
              @click="businessComponentByName.has(name) && emit('selectComponent', name)"
            >{{ name }}</button>
          </div>
          <p v-else class="context-box-empty">暂无业务组件</p>
        </div>
      </div>

      <div class="context-col context-col-right">
        <article
          v-for="box in eventBoxes"
          :key="box.key"
          class="context-box context-event"
          :data-ctx-key="box.key"
          data-ctx-side="right"
        >
          <h3>{{ box.name }}</h3>
          <ul>
            <li v-for="item in box.items" :key="item.key">
              <button
                type="button"
                class="context-event-link"
                :aria-label="`${item.name}，查看事件速览`"
                @click.stop="emit('selectAsset', item.asset)"
              >{{ item.name }}</button>
            </li>
          </ul>
        </article>
        <p v-if="!eventBoxes.length" class="context-column-empty">暂无事件</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.context-card {
  min-width: 0;
  padding: 16px 16px 14px;
  border: 1px solid #e4e8ef;
  border-radius: 12px;
  background: #fff;
  color: #2e3743;
}

.context-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px 18px;
  flex-wrap: wrap;
  padding: 0 2px 12px;
  border-bottom: 1px solid #f0e4e4;
}

.context-head h2 {
  margin: 0;
  color: #a00000;
  font-size: 18px;
  font-weight: 700;
  line-height: 1.45;
}

.context-stats {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  color: #7c8797;
  font-size: 11.5px;
  white-space: nowrap;
}

.context-stats b {
  color: #3b4857;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}

.context-stats i {
  padding: 0 2px;
  color: #c3a6a6;
  font-style: normal;
}

.context-stage {
  position: relative;
  display: grid;
  grid-template-columns: minmax(210px, 0.9fr) minmax(360px, 1.6fr) minmax(210px, 0.9fr);
  align-items: center;
  gap: 24px;
  min-width: 0;
  padding: 22px 6px 6px;
}

.context-links {
  position: absolute;
  inset: 0;
  z-index: 0;
  width: 100%;
  height: 100%;
  overflow: visible;
  pointer-events: none;
}

.context-links path {
  fill: none;
  stroke: #c9a3a3;
  stroke-width: 1.5;
  stroke-linecap: round;
  opacity: 0.9;
}

.context-col {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.context-center {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 0;
}

.context-box {
  min-width: 0;
  padding: 11px 13px 12px;
  border: 1.5px solid #d8b5b5;
  border-radius: 7px;
  background: #fff;
  box-shadow: 0 2px 9px rgba(80, 38, 38, 0.05);
}

.context-event {
  border-color: #e2cccc;
  background: #fffafa;
}

.context-actor.is-clickable { cursor: pointer; transition: border-color 0.16s ease, background-color 0.16s ease; }
.context-actor.is-clickable:hover { border-color: #cc8f8f; background: #fffafa; }

.context-box h3,
.context-box-title {
  margin: 0 0 8px;
  padding: 0;
  border: 0;
  background: transparent;
  color: #252d37;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.45;
  text-align: left;
  overflow-wrap: anywhere;
}

.context-box-title { display: block; width: 100%; font-family: inherit; cursor: pointer; }
.context-box-title.is-clickable:hover { color: #a00000; }
.context-box-title:focus-visible,
.context-event-link:focus-visible,
.context-component:focus-visible { outline: 2px solid rgba(176, 0, 0, 0.28); outline-offset: 2px; border-radius: 3px; }

.context-box ul {
  display: grid;
  gap: 4px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.context-box li {
  position: relative;
  padding-left: 12px;
  color: #3e4856;
  font-size: 12px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}

.context-box li::before {
  content: '■';
  position: absolute;
  left: 0;
  top: 0;
  color: #a00000;
  font-size: 7px;
  line-height: 19px;
}

.context-event-link {
  margin: 0;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  line-height: inherit;
  text-align: left;
  overflow-wrap: anywhere;
  cursor: pointer;
}

.context-event-link:hover { color: #a00000; text-decoration: underline; text-underline-offset: 2px; }

.context-box-empty,
.context-column-empty {
  margin: 0;
  color: #8a96a6;
  font-size: 12px;
  line-height: 1.7;
}

.context-column-empty {
  padding: 14px 4px;
  text-align: center;
}

.context-oval {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 22px;
  width: 100%;
  min-height: 310px;
  padding: 38px 46px;
  border: 2px solid #d8a9a9;
  border-radius: 50%;
  background: #fffafa;
  box-sizing: border-box;
}

.context-domain {
  flex: none;
  padding: 9px 26px;
  border-radius: 999px;
  background: #ac0000;
  color: #fff;
  font-size: 16px;
  font-weight: 700;
  line-height: 1.5;
  text-align: center;
  overflow-wrap: anywhere;
  box-shadow: 0 4px 12px rgba(172, 0, 0, 0.16);
}

.context-components {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-width: 0;
  max-width: 100%;
}

.context-component {
  padding: 6px 10px;
  border: 1px solid #e5c8c8;
  border-radius: 5px;
  background: #fff;
  color: #3a4250;
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.45;
  text-align: center;
  overflow-wrap: anywhere;
  cursor: pointer;
}

.context-component:not(.is-static):hover { border-color: #d49898; background: #fff4f4; color: #a00000; }
.context-component.is-static { cursor: default; }

@media (max-width: 1050px) {
  .context-stage {
    grid-template-columns: minmax(180px, 0.85fr) minmax(300px, 1.3fr) minmax(180px, 0.85fr);
    gap: 18px;
  }

  .context-oval {
    padding: 32px 32px;
  }
}

@media (max-width: 900px) {
  .context-stage {
    grid-template-columns: minmax(0, 1fr);
    gap: 16px;
    padding-top: 16px;
  }

  .context-center {
    order: -1;
  }

  .context-links {
    display: none;
  }

  .context-oval {
    max-width: 560px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .context-box,
  .context-domain {
    box-shadow: none;
  }
}
</style>
