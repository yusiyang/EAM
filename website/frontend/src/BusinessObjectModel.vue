<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowLeft, ChevronDown, ChevronRight, Info, Layers3, ListTree, Network, Search, X } from 'lucide-vue-next'
import type { Asset, GraphData } from './api'
import BusinessMap from './BusinessMap.vue'
import { time } from './ui'
import {
  buildBusinessObjectAtlas,
  entityCountOf,
  layoutTreemap,
  objectAction,
  objectSubject,
  type BusinessObjectTopic,
  type TreemapCell,
} from './businessObjectModel'

const props = defineProps<{
  graph: GraphData
  types: string[]
  editor: boolean
  historical: boolean
}>()

type DisplayMode = 'atlas' | 'ledger'
type TreemapMetric = 'objects' | 'entities'

interface TopicTone {
  main: string
  deep: string
  bg: string
  line: string
}

const TOPIC_TONES: Record<string, TopicTone> = {
  事件: { main: '#b4612c', deep: '#8e4920', bg: '#fff3e9', line: '#edc9ac' },
  资源项: { main: '#287c6d', deep: '#1d5c51', bg: '#eaf7f2', line: '#aedacf' },
  业务方向: { main: '#37679f', deep: '#294e7a', bg: '#edf3fb', line: '#b8cee7' },
  协议: { main: '#7057a6', deep: '#533f80', bg: '#f3effa', line: '#cfc0e8' },
  参与人: { main: '#a44f6b', deep: '#7e3b52', bg: '#fceef3', line: '#e8bfce' },
  产品: { main: '#9b761f', deep: '#765912', bg: '#fbf5e5', line: '#e6d7a3' },
  账户: { main: '#267b96', deep: '#1b5d74', bg: '#eaf6fa', line: '#afd8e5' },
  介质: { main: '#5d6d82', deep: '#445266', bg: '#f0f3f7', line: '#cbd4df' },
  渠道: { main: '#906237', deep: '#6d4926', bg: '#f9f1e8', line: '#e0c6a7' },
  未分类: { main: '#64748b', deep: '#475569', bg: '#f1f5f9', line: '#cbd5e1' },
}
const FALLBACK_TONE = TOPIC_TONES['未分类']

const displayMode = ref<DisplayMode>('atlas')
const activeTopic = ref('')
const selectedId = ref('')
const query = ref('')
const treemapMetric = ref<TreemapMetric>('objects')

const atlas = computed(() => buildBusinessObjectAtlas(props.graph))
const objects = computed(() => atlas.value.objects)
const topics = computed(() => atlas.value.topics)
const topicByName = computed(() => new Map(topics.value.map((topic) => [topic.name, topic])))
const activeTopicData = computed(() => topicByName.value.get(activeTopic.value) || null)
const selectedObject = computed(() => objects.value.find((object) => String(object.id) === selectedId.value) || null)
const selectedTopicName = computed(() => (selectedObject.value ? objectSubject(selectedObject.value) : ''))
const selectedEntities = computed(() => {
  const object = selectedObject.value
  if (!object) return []
  return atlas.value.entitiesByObject.get(String(object.id)) || []
})
const selectedEntitiesByName = computed(() =>
  [...selectedEntities.value].sort((a, b) => String(a.name || '').localeCompare(String(b.name || ''), 'zh-CN')),
)

const linkedEntityCount = computed(() => atlas.value.linkedEntityCount || atlas.value.entityCount)
const averageEntities = computed(() => (objects.value.length ? (linkedEntityCount.value / objects.value.length).toFixed(1) : '0'))
const topTopic = computed(() => topics.value[0] || null)
const topObjects = computed(() =>
  [...objects.value].sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN')).slice(0, 10),
)
const maxEntityCount = computed(() => Math.max(1, topObjects.value[0] ? entityCountOf(atlas.value, topObjects.value[0].id) : 1))

const normalizedQuery = computed(() => query.value.trim().toLowerCase())
const searchResults = computed(() => {
  const q = normalizedQuery.value
  if (!q) return []
  return [...objects.value]
    .filter((object) => {
      const attrs = object.attributes || {}
      return [object.name, object.code, attrs.purpose, attrs.definition, attrs.scope, attrs.subject, attrs.sourceAction]
        .some((value) => String(value ?? '').toLowerCase().includes(q))
    })
    .sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN'))
})

const treemapCells = computed(() =>
  layoutTreemap(
    topics.value.map((topic) => ({
      name: topic.name,
      value: treemapMetric.value === 'objects' ? topic.objects.length : Math.max(1, topic.entityCount),
    })),
    1000,
    540,
  ),
)

const activeActions = computed(() => atlas.value.actionTotals)
const selectedOwner = computed(() => attr(selectedObject.value, 'objectOwner') || '未登记')
const selectedArchitect = computed(() => attr(selectedObject.value, 'architect') || '未登记')
const selectedPurpose = computed(() => attr(selectedObject.value, 'purpose') || '源清单未填写目的')
const selectedDefinition = computed(() => attr(selectedObject.value, 'definition') || '源清单未填写定义')
const selectedScope = computed(() => attr(selectedObject.value, 'scope') || '源清单未填写范围')

function attr(object: Asset | null | undefined, key: string): string {
  const value = object?.attributes?.[key]
  return value == null ? '' : String(value).trim()
}

function toneOf(topic: string): TopicTone {
  return TOPIC_TONES[topic] || FALLBACK_TONE
}

function topicStyle(topic: string): Record<string, string> {
  const tone = toneOf(topic)
  return { '--bo-tone': tone.main, '--bo-tone-deep': tone.deep, '--bo-tone-bg': tone.bg, '--bo-tone-line': tone.line }
}

function topicOf(cell: TreemapCell): BusinessObjectTopic | null {
  return topicByName.value.get(cell.name) || null
}

function treemapStyle(cell: TreemapCell): Record<string, string> {
  const tone = toneOf(cell.name)
  return {
    left: `${(cell.x / 1000) * 100}%`,
    top: `${(cell.y / 540) * 100}%`,
    width: `${(cell.w / 1000) * 100}%`,
    height: `${(cell.h / 540) * 100}%`,
    '--bo-tone': tone.main,
    '--bo-tone-deep': tone.deep,
  }
}

function treemapClass(cell: TreemapCell): string {
  if (cell.w >= 360 || cell.h >= 250) return 'is-large'
  if (cell.w >= 200 || cell.h >= 170) return 'is-medium'
  if (cell.w < 96 || cell.h < 72) return 'is-small is-tiny'
  return 'is-small'
}

function treemapDetail(cell: TreemapCell): string {
  const topic = topicOf(cell)
  if (!topic) return ''
  return treemapMetric.value === 'objects' ? `关联 ${topic.entityCount} 个实体` : `${topic.objects.length} 个业务对象`
}

function treemapTitle(cell: TreemapCell): string {
  const topic = topicOf(cell)
  if (!topic) return cell.name
  const examples = [...topic.objects]
    .sort((a, b) => entityCountOf(atlas.value, b.id) - entityCountOf(atlas.value, a.id) || String(a.name).localeCompare(String(b.name), 'zh-CN'))
    .slice(0, 4)
    .map((object) => object.name)
  return `${topic.name}：${topic.objects.length} 个业务对象，${topic.entityCount} 个关联实体。代表对象：${examples.join('、')}`
}

function actionClass(action: string): string {
  if (action === '增加') return 'is-add'
  if (action === '修改') return 'is-change'
  if (action === '确认') return 'is-confirm'
  return 'is-plain'
}

function actionPercent(count: number): string {
  return objects.value.length ? `${((count / objects.value.length) * 100).toFixed(0)}%` : '0%'
}

function barWidth(object: Asset): string {
  const count = entityCountOf(atlas.value, object.id)
  return `${Math.max(5, Math.round((count / maxEntityCount.value) * 100))}%`
}

function topicAverage(topic: BusinessObjectTopic): string {
  return topic.objects.length ? (topic.entityCount / topic.objects.length).toFixed(1) : '0'
}

function openAll() {
  activeTopic.value = ''
  selectedId.value = ''
  query.value = ''
}

function openTopic(name: string) {
  activeTopic.value = name
  selectedId.value = ''
  query.value = ''
}

function openObject(object: Asset) {
  selectedId.value = String(object.id)
}

function openSearchObject(object: Asset) {
  activeTopic.value = objectSubject(object)
  selectedId.value = String(object.id)
  query.value = ''
}

function backFromDetail() {
  selectedId.value = ''
}

function clearQuery() {
  query.value = ''
}

watch(
  () => props.graph,
  () => {
    const ids = new Set(atlas.value.objects.map((object) => String(object.id)))
    if (selectedId.value && !ids.has(selectedId.value)) selectedId.value = ''
    if (activeTopic.value && !atlas.value.topics.some((topic) => topic.name === activeTopic.value)) activeTopic.value = ''
  },
)
</script>

<template>
  <div class="bo-model">
    <div class="bo-modebar">
      <div class="segmented bo-modes" role="group" aria-label="业务对象展示方式">
        <button type="button" :aria-pressed="displayMode === 'atlas'" @click="displayMode = 'atlas'">
          <Network :size="14" aria-hidden="true" />全景图谱
        </button>
        <button type="button" :aria-pressed="displayMode === 'ledger'" @click="displayMode = 'ledger'">
          <ListTree :size="14" aria-hidden="true" />对象台账
        </button>
      </div>
      <span v-if="displayMode === 'atlas'" class="bo-source-note">
        <Info :size="13" aria-hidden="true" />
        源清单 {{ objects.length }} 条 · 按「主题」归为 {{ topics.length }} 类 · 可向下查看承载实体
      </span>
      <span v-else class="bo-source-note">在台账中新增、编辑、导入导出或查看版本历史</span>
      <span v-if="historical" class="bo-history-tag">历史基线 · 只读</span>
    </div>

    <BusinessMap
      v-if="displayMode === 'ledger'"
      key="bo-ledger"
      :graph="graph"
      :types="types"
      :editor="editor"
      :historical="historical"
      :relations="false"
    />

    <div v-else class="bo-layout">
      <aside class="bo-side panel" aria-label="业务对象目录">
        <header class="bo-side-head">
          <div>
            <strong>业务对象目录</strong>
            <span class="bo-side-total">{{ objects.length }} 个对象</span>
          </div>
        </header>
        <label class="bo-search">
          <Search :size="15" aria-hidden="true" />
          <input
            v-model="query"
            type="search"
            placeholder="搜索名称、编码、目的或定义"
            aria-label="搜索业务对象"
            @keydown.esc="clearQuery"
          />
          <button v-if="query" type="button" aria-label="清空搜索" @click="clearQuery"><X :size="13" aria-hidden="true" /></button>
        </label>
        <div class="bo-side-scroll">
          <template v-if="normalizedQuery">
            <div class="bo-side-caption"><span>搜索结果</span><b>{{ searchResults.length }}</b></div>
            <button
              v-for="object in searchResults"
              :key="object.id"
              type="button"
              class="bo-dir-object"
              :class="{ 'is-selected': selectedId === String(object.id) }"
              @click="openSearchObject(object)"
            >
              <span class="bo-dir-obj-name">{{ object.name }}</span>
              <span class="bo-dir-obj-meta">{{ objectSubject(object) }} · {{ objectAction(object) }} · {{ entityCountOf(atlas, object.id) }} 个实体</span>
            </button>
            <p v-if="!searchResults.length" class="bo-side-empty">没有找到匹配的业务对象，换一个名称、编码或关键词试试。</p>
          </template>
          <template v-else>
            <button type="button" class="bo-dir-all" :class="{ 'is-active': !activeTopic && !selectedObject }" @click="openAll">
              <Layers3 :size="15" aria-hidden="true" />
              <span>全部主题</span>
              <b>{{ objects.length }}</b>
            </button>
            <div v-for="topic in topics" :key="topic.name" class="bo-dir-group">
              <button
                type="button"
                class="bo-dir-topic"
                :class="{ 'is-active': activeTopic === topic.name }"
                :aria-expanded="activeTopic === topic.name"
                @click="openTopic(topic.name)"
              >
                <span class="bo-dir-dot" :style="{ background: toneOf(topic.name).main }" aria-hidden="true"></span>
                <span class="bo-dir-topic-name">{{ topic.name }}</span>
                <small>{{ topic.entityCount }} 实体</small>
                <b>{{ topic.objects.length }}</b>
                <ChevronDown v-if="activeTopic === topic.name" :size="13" aria-hidden="true" />
                <ChevronRight v-else :size="13" aria-hidden="true" />
              </button>
              <div v-if="activeTopic === topic.name" class="bo-dir-children">
                <button
                  v-for="object in topic.objectsByName"
                  :key="object.id"
                  type="button"
                  class="bo-dir-object"
                  :class="{ 'is-selected': selectedId === String(object.id) }"
                  @click="openObject(object)"
                >
                  <span class="bo-dir-obj-name">{{ object.name }}</span>
                  <span class="bo-dir-obj-meta">{{ entityCountOf(atlas, object.id) }} 个关联实体</span>
                </button>
              </div>
            </div>
          </template>
        </div>
        <footer class="bo-side-foot">
          按源清单「主题」归类；点击主题查看对象，点击对象查看定义、范围与关联实体。
        </footer>
      </aside>

      <main class="bo-main">
        <!-- 业务对象详情 -->
        <template v-if="selectedObject">
          <div class="bo-backrow">
            <button type="button" class="bo-back" @click="backFromDetail">
              <ArrowLeft :size="14" aria-hidden="true" />{{ activeTopic ? `返回「${activeTopic}」` : '返回主题全景' }}
            </button>
          </div>
          <article class="bo-detail panel" :style="topicStyle(selectedTopicName)">
            <header class="bo-detail-head">
              <div class="bo-detail-tags">
                <span class="bo-topic-badge"><span class="bo-topic-dot" aria-hidden="true"></span>主题 · {{ selectedTopicName }}</span>
                <span class="bo-action-badge" :class="actionClass(objectAction(selectedObject))">清单操作 · {{ objectAction(selectedObject) }}</span>
                <code>{{ selectedObject.code }}</code>
              </div>
              <h2>{{ selectedObject.name }}</h2>
              <div class="bo-purpose"><span>目的</span><p>{{ selectedPurpose }}</p></div>
            </header>

            <dl class="bo-detail-facts">
              <div>
                <dt>关联实体</dt>
                <dd>{{ selectedEntities.length }} 个</dd>
              </div>
              <div>
                <dt>主题</dt>
                <dd>{{ selectedTopicName }}</dd>
              </div>
              <div>
                <dt>业务对象负责人</dt>
                <dd :class="{ 'is-empty': selectedOwner === '未登记' }">{{ selectedOwner }}</dd>
              </div>
              <div>
                <dt>专项架构师 · 业务架构方向</dt>
                <dd :class="{ 'is-empty': selectedArchitect === '未登记' }">{{ selectedArchitect }}</dd>
              </div>
            </dl>

            <div class="bo-detail-body">
              <section class="bo-prose">
                <h3><span class="bo-prose-mark" aria-hidden="true"></span>定义</h3>
                <p>{{ selectedDefinition }}</p>
              </section>
              <section class="bo-prose is-scope">
                <h3><span class="bo-prose-mark" aria-hidden="true"></span>范围</h3>
                <p>{{ selectedScope }}</p>
              </section>
            </div>

            <section class="bo-entity-section">
              <header class="bo-section-head">
                <div>
                  <h3>承载实体 <small>{{ selectedEntities.length }} 个</small></h3>
                  <p>实体清单中通过「归属业务对象」关系挂接到当前业务对象的实体。</p>
                </div>
              </header>
              <div v-if="selectedEntities.length" class="bo-entity-grid">
                <article v-for="(entity, index) in selectedEntitiesByName" :key="entity.id" class="bo-entity-card">
                  <span class="bo-entity-no">{{ String(index + 1).padStart(2, '0') }}</span>
                  <span class="bo-entity-info">
                    <span class="bo-entity-name" :title="entity.name">{{ entity.name }}</span>
                    <code class="bo-entity-code">{{ entity.code }}</code>
                  </span>
                </article>
              </div>
              <p v-else class="bo-empty-note">当前基线没有读取到归属于该对象的实体。</p>
            </section>

            <footer class="bo-detail-foot">
              <span>源清单专题：{{ attr(selectedObject, 'topic') || '实体模型' }}</span>
              <span>标准编码：{{ attr(selectedObject, 'standardCode') || selectedObject.code }}</span>
              <span>最后更新：{{ time(selectedObject.updatedAt) }}</span>
            </footer>
          </article>
        </template>

        <!-- 主题下的对象清单 -->
        <template v-else-if="activeTopicData">
          <div class="bo-backrow">
            <button type="button" class="bo-back" @click="openAll"><ArrowLeft :size="14" aria-hidden="true" />返回主题全景</button>
          </div>
          <header class="bo-topic-hero" :style="topicStyle(activeTopicData.name)">
            <div class="bo-topic-hero-main">
              <div class="bo-eyebrow">主题 · {{ activeTopicData.name }}</div>
              <h2>{{ activeTopicData.name }}</h2>
              <p>源清单中以「{{ activeTopicData.name }}」为主题的 {{ activeTopicData.objects.length }} 个业务对象，共关联 {{ activeTopicData.entityCount }} 个实体。</p>
            </div>
            <div class="bo-topic-stats">
              <div><b>{{ activeTopicData.objects.length }}</b><span>业务对象</span></div>
              <div><b>{{ activeTopicData.entityCount }}</b><span>关联实体</span></div>
              <div><b>{{ topicAverage(activeTopicData) }}</b><span>平均每个对象</span></div>
            </div>
          </header>
          <div class="bo-object-grid">
            <button
              v-for="object in activeTopicData.objectsByName"
              :key="object.id"
              type="button"
              class="bo-object-card"
              :style="topicStyle(activeTopicData.name)"
              @click="openObject(object)"
            >
              <span class="bo-obj-card-top">
                <span class="bo-topic-mini"><span class="bo-mini-dot" aria-hidden="true"></span>{{ activeTopicData.name }}</span>
                <span class="bo-action-badge" :class="actionClass(objectAction(object))">{{ objectAction(object) }}</span>
              </span>
              <h3>{{ object.name }}</h3>
              <p>{{ attr(object, 'purpose') || '源清单未填写目的' }}</p>
              <span class="bo-obj-card-foot">
                <span class="bo-obj-entities"><Layers3 :size="13" aria-hidden="true" />{{ entityCountOf(atlas, object.id) }} 个关联实体</span>
                <span class="bo-obj-link">查看定义 →</span>
              </span>
            </button>
          </div>
        </template>

        <!-- 主题全景 -->
        <template v-else>
          <header class="bo-hero">
            <div class="bo-eyebrow">BUSINESS OBJECT ATLAS</div>
            <h2>业务对象全景</h2>
            <p>业务对象是业务概念层的稳定载体。按源清单「主题」铺开 {{ objects.length }} 个业务对象，看清主题构成与实体覆盖，再向下穿透到对象定义、范围和承载实体。</p>
          </header>

          <div class="bo-metrics">
            <article class="bo-metric is-primary">
              <span class="bo-metric-icon"><Layers3 :size="18" aria-hidden="true" /></span>
              <div><small>业务对象</small><strong>{{ objects.length }}</strong><em>来自 2.12 业务对象清单</em></div>
            </article>
            <article class="bo-metric">
              <span class="bo-metric-icon is-teal"><Network :size="18" aria-hidden="true" /></span>
              <div><small>关联实体</small><strong>{{ linkedEntityCount }}</strong><em>实体清单归属关系</em></div>
            </article>
            <article class="bo-metric">
              <span class="bo-metric-icon is-amber"><ListTree :size="18" aria-hidden="true" /></span>
              <div><small>主题分类</small><strong>{{ topics.length }}</strong><em>最大主题「{{ topTopic?.name || '—' }}」</em></div>
            </article>
            <article class="bo-metric">
              <span class="bo-metric-icon is-violet"><Layers3 :size="18" aria-hidden="true" /></span>
              <div><small>平均实体覆盖</small><strong>{{ averageEntities }}</strong><em>每个业务对象承载实体数</em></div>
            </article>
          </div>

          <section class="bo-card bo-treemap-card" aria-labelledby="bo-treemap-title">
            <header class="bo-card-head">
              <div>
                <h3 id="bo-treemap-title">主题版图</h3>
                <p>矩形面积代表{{ treemapMetric === 'objects' ? '业务对象数量' : '关联实体数量' }}，点击主题进入该主题下的对象清单。</p>
              </div>
              <div class="segmented bo-metric-switch" role="group" aria-label="主题版图面积口径">
                <button type="button" :aria-pressed="treemapMetric === 'objects'" @click="treemapMetric = 'objects'">按对象数</button>
                <button type="button" :aria-pressed="treemapMetric === 'entities'" @click="treemapMetric = 'entities'">按实体数</button>
              </div>
            </header>
            <div class="bo-treemap" role="group" aria-label="业务对象主题版图">
              <button
                v-for="cell in treemapCells"
                :key="cell.name"
                type="button"
                class="bo-tm-cell"
                :class="treemapClass(cell)"
                :style="treemapStyle(cell)"
                :title="treemapTitle(cell)"
                @click="openTopic(cell.name)"
              >
                <span class="bo-tm-name">{{ cell.name }}</span>
                <span class="bo-tm-count"><b>{{ cell.value }}</b><span>{{ treemapMetric === 'objects' ? '个对象' : '个实体' }}</span></span>
                <span class="bo-tm-sub">{{ treemapDetail(cell) }}</span>
                <span class="bo-tm-arrow">进入主题 →</span>
              </button>
            </div>
            <p class="bo-viz-foot"><Info :size="12" aria-hidden="true" />「主题」取自业务对象源清单；面积随所选口径变化。悬停区块可预览代表对象，点击查看全部。</p>
          </section>

          <div class="bo-overview-cols">
            <section class="bo-card bo-rank-card" aria-labelledby="bo-rank-title">
              <header class="bo-card-head">
                <div>
                  <h3 id="bo-rank-title">实体关联 Top 10</h3>
                  <p>按承载实体数量排序，点击对象查看其定义与实体清单。</p>
                </div>
                <span class="bo-card-badge">共 {{ linkedEntityCount }} 个关联实体</span>
              </header>
              <div class="bo-rank-list">
                <button v-for="(object, index) in topObjects" :key="object.id" type="button" class="bo-rank-item" @click="openObject(object)">
                  <span class="bo-rank-index" :class="{ 'is-top': index < 3 }">{{ index + 1 }}</span>
                  <span class="bo-rank-info">
                    <span class="bo-rank-name">{{ object.name }}</span>
                    <span class="bo-rank-topic" :style="topicStyle(objectSubject(object))">{{ objectSubject(object) }}</span>
                  </span>
                  <span class="bo-rank-bar" aria-hidden="true"><i :style="{ width: barWidth(object), background: toneOf(objectSubject(object)).main }"></i></span>
                  <b class="bo-rank-count">{{ entityCountOf(atlas, object.id) }}</b>
                </button>
              </div>
            </section>

            <section class="bo-card bo-action-card" aria-labelledby="bo-action-title">
              <header class="bo-card-head">
                <div>
                  <h3 id="bo-action-title">源清单操作标记</h3>
                  <p>「操作」字段反映对象在本次清单中的标记动作。</p>
                </div>
              </header>
              <div class="bo-action-grid">
                <div v-for="item in activeActions" :key="item.name" class="bo-action-stat" :class="actionClass(item.name)">
                  <strong>{{ item.count }}</strong>
                  <span>{{ item.name }}</span>
                  <small>{{ actionPercent(item.count) }}</small>
                </div>
              </div>
              <p class="bo-action-note">
                业务对象负责人、专项架构师字段在源清单中暂为空，详情中保留登记状态；可从台账继续补充维护。
              </p>
            </section>
          </div>

          <footer class="bo-source-foot">
            数据口径：2.12 业务对象清单 v0.7 · {{ objects.length }} 条源记录 · 关联实体来自实体清单「业务对象」归属关系（{{ linkedEntityCount }} 条）。
          </footer>
        </template>
      </main>
    </div>
  </div>
</template>

<style scoped>
.bo-model { display: grid; gap: 10px; grid-template-columns: minmax(0, 1fr); min-width: 0; }
.bo-modebar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; min-height: 30px; }
.bo-modes button { display: inline-flex; align-items: center; gap: 5px; }
.bo-source-note { margin-left: auto; display: inline-flex; align-items: center; gap: 5px; color: #8895a6; font-size: 11.5px; line-height: 1.6; }
.bo-source-note svg { flex: none; }
.bo-history-tag { padding: 1px 7px; border-radius: 999px; background: #fff7e6; color: #9a6a1c; font-size: 11px; }

.bo-layout { display: grid; grid-template-columns: 294px minmax(0, 1fr); gap: 14px; align-items: start; min-width: 0; }
.bo-side { position: sticky; top: 72px; max-height: calc(100vh - 86px); overflow: hidden; min-width: 0; }
.bo-side-head { padding: 13px 14px 8px; }
.bo-side-head strong { font-size: 13.5px; color: #27394d; }
.bo-side-total { margin-left: 7px; color: #8997a8; font-size: 11.5px; }
.bo-search { display: flex; align-items: center; gap: 6px; margin: 0 10px 8px; padding: 0 8px; border: 1px solid #dce4ed; border-radius: 8px; background: #fff; }
.bo-search:focus-within { border-color: #adc3da; box-shadow: 0 0 0 2px rgba(75, 123, 181, 0.1); }
.bo-search > svg { flex: none; color: #8d9aab; }
.bo-search input { flex: 1; min-width: 0; height: 32px; border: 0; outline: 0; background: transparent; color: #2f4054; font-size: 12.5px; }
.bo-search input::placeholder { color: #a0aab7; }
.bo-search > button { display: inline-grid; place-items: center; width: 21px; height: 21px; padding: 0; border: 0; border-radius: 4px; background: none; color: #97a3b1; cursor: pointer; }
.bo-search > button:hover { background: #f1f4f8; color: #526275; }
.bo-side-scroll { flex: 1; min-height: 220px; overflow: auto; padding: 2px 8px 8px; display: grid; align-content: start; gap: 4px; }
.bo-side-caption { display: flex; justify-content: space-between; padding: 3px 6px 3px; color: #8997a7; font-size: 11.5px; }
.bo-side-caption b { color: #5d6f83; font-weight: 600; }
.bo-side-empty { margin: 8px 4px; color: #8a98a8; font-size: 12px; line-height: 1.75; }
.bo-side-foot { padding: 9px 13px 11px; border-top: 1px solid #eef1f5; color: #95a1af; font-size: 10.5px; line-height: 1.65; }

.bo-dir-all { display: flex; align-items: center; gap: 7px; width: 100%; min-height: 33px; padding: 5px 7px; border: 0; border-radius: 6px; background: none; color: #37485c; font: inherit; font-size: 12.5px; text-align: left; cursor: pointer; }
.bo-dir-all > svg { flex: none; color: #8293a7; }
.bo-dir-all > span { flex: 1; }
.bo-dir-all b { color: #748398; font-size: 11.5px; font-variant-numeric: tabular-nums; }
.bo-dir-all:hover { background: #f5f8fb; }
.bo-dir-all.is-active { background: #fff4e9; color: #a34b11; font-weight: 600; }
.bo-dir-all.is-active > svg, .bo-dir-all.is-active b { color: #a34b11; }
.bo-dir-group { display: grid; gap: 1px; }
.bo-dir-topic { display: flex; align-items: center; gap: 6px; width: 100%; min-height: 33px; padding: 4px 6px; border: 0; border-radius: 6px; background: none; color: #334457; font: inherit; font-size: 12.5px; text-align: left; cursor: pointer; }
.bo-dir-topic:hover { background: #f5f8fb; }
.bo-dir-topic.is-active { background: #f1f7fd; color: #214c7b; font-weight: 600; }
.bo-dir-dot { flex: none; width: 9px; height: 9px; border-radius: 3px; }
.bo-dir-topic-name { flex: 1; min-width: 0; }
.bo-dir-topic small { color: #8c99a9; font-size: 10.5px; font-variant-numeric: tabular-nums; }
.bo-dir-topic b { min-width: 24px; text-align: right; color: #6f7f93; font-size: 11.5px; font-variant-numeric: tabular-nums; }
.bo-dir-topic > svg { flex: none; color: #a2afbd; }
.bo-dir-children { display: grid; gap: 1px; margin: 1px 0 4px 14px; padding-left: 5px; border-left: 1px dashed #dbe4ee; }
.bo-dir-object { display: flex; flex-direction: column; align-items: flex-start; gap: 1px; width: 100%; padding: 5px 7px; border: 0; border-radius: 5px; background: none; font: inherit; text-align: left; cursor: pointer; }
.bo-dir-object:hover { background: #f5f8fb; }
.bo-dir-object.is-selected { background: #edf4fc; box-shadow: inset 2px 0 0 #4d7dab; }
.bo-dir-obj-name { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #324357; font-size: 12px; line-height: 1.55; }
.bo-dir-obj-meta { color: #93a0af; font-size: 10.5px; line-height: 1.45; }

.bo-main { display: grid; gap: 12px; align-content: start; min-width: 0; }
.bo-backrow { min-height: 20px; }
.bo-back { display: inline-flex; align-items: center; gap: 4px; padding: 0; border: 0; background: none; color: #8a5b2f; font: inherit; font-size: 12px; cursor: pointer; }
.bo-back:hover { color: var(--action); }

.bo-hero { padding: 2px 2px 0; }
.bo-eyebrow { color: #9a6b3c; font-size: 10.5px; font-weight: 700; letter-spacing: 0.12em; text-transform: uppercase; }
.bo-hero h2 { margin: 3px 0 6px; color: #203044; font-size: 24px; line-height: 1.35; }
.bo-hero p { max-width: 810px; margin: 0; color: #6c7c8f; font-size: 12.5px; line-height: 1.75; }

.bo-metrics { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.bo-metric { display: flex; align-items: center; gap: 10px; min-width: 0; padding: 12px 13px; border: 1px solid #e4eaf1; border-radius: 10px; background: #fff; }
.bo-metric-icon { flex: none; display: inline-grid; place-items: center; width: 34px; height: 34px; border-radius: 9px; background: #eef4fb; color: #4c7aad; }
.bo-metric-icon.is-teal { background: #eaf7f2; color: #247d6b; }
.bo-metric-icon.is-amber { background: #fbf3e5; color: #997224; }
.bo-metric-icon.is-violet { background: #f3effa; color: #7256a4; }
.bo-metric div { min-width: 0; }
.bo-metric small { display: block; color: #7d8b9d; font-size: 11.5px; line-height: 1.45; }
.bo-metric strong { display: block; color: #243449; font-size: 22px; line-height: 1.3; font-variant-numeric: tabular-nums; }
.bo-metric em { display: block; margin-top: 1px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #8d99a8; font-size: 10.5px; font-style: normal; line-height: 1.45; }

.bo-card { min-width: 0; padding: 14px 16px 16px; border: 1px solid #e4eaf1; border-radius: 10px; background: #fff; }
.bo-card-head { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; margin-bottom: 10px; }
.bo-card-head h3 { margin: 0; color: #27394e; font-size: 14px; line-height: 1.5; }
.bo-card-head p { margin: 2px 0 0; color: #8794a5; font-size: 11.5px; line-height: 1.65; }
.bo-card-badge { padding: 2px 7px; border-radius: 999px; background: #f2f6fa; color: #6e8299; font-size: 10.5px; white-space: nowrap; }
.bo-metric-switch button { padding: 3px 9px; font-size: 11.5px; }

.bo-treemap { position: relative; width: 100%; aspect-ratio: 1000 / 540; overflow: hidden; border-radius: 8px; background: #f1f5fa; }
.bo-tm-cell { position: absolute; display: flex; flex-direction: column; align-items: flex-start; justify-content: flex-start; gap: 2px; box-sizing: border-box; padding: 13px 14px; overflow: hidden; border: 2px solid #fff; border-radius: 9px; background: linear-gradient(142deg, var(--bo-tone), var(--bo-tone-deep)); color: #fff; font: inherit; text-align: left; cursor: pointer; transition: filter 0.15s ease, box-shadow 0.15s ease; }
.bo-tm-cell:hover, .bo-tm-cell:focus-visible { z-index: 2; filter: brightness(1.06); box-shadow: 0 0 0 2px #fff, 0 6px 18px rgba(29, 48, 72, 0.28); outline: none; }
.bo-tm-name { font-size: 17px; font-weight: 700; line-height: 1.3; letter-spacing: 0.01em; }
.bo-tm-count { font-size: 11.5px; line-height: 1.5; opacity: 0.92; white-space: nowrap; }
.bo-tm-count b { font-size: 21px; line-height: 1.2; font-weight: 700; font-variant-numeric: tabular-nums; margin-right: 2px; }
.bo-tm-count > span { margin-left: 2px; }
.bo-tm-sub { margin-top: 2px; font-size: 10.5px; line-height: 1.5; opacity: 0.8; }
.bo-tm-arrow { margin-top: auto; font-size: 10.5px; line-height: 1.5; opacity: 0.9; }
.bo-tm-cell.is-large { padding: 18px 20px; gap: 3px; }
.bo-tm-cell.is-large .bo-tm-name { font-size: 25px; }
.bo-tm-cell.is-large .bo-tm-count b { font-size: 30px; }
.bo-tm-cell.is-large .bo-tm-count { font-size: 12.5px; }
.bo-tm-cell.is-large .bo-tm-sub { font-size: 11.5px; }
.bo-tm-cell.is-medium { padding: 15px 16px; }
.bo-tm-cell.is-medium .bo-tm-name { font-size: 20px; }
.bo-tm-cell.is-medium .bo-tm-count b { font-size: 25px; }
.bo-tm-cell.is-small { padding: 8px 9px; gap: 1px; }
.bo-tm-cell.is-small .bo-tm-name { font-size: 13px; }
.bo-tm-cell.is-small .bo-tm-count { font-size: 10px; }
.bo-tm-cell.is-small .bo-tm-count b { font-size: 16px; }
.bo-tm-cell.is-small .bo-tm-sub, .bo-tm-cell.is-small .bo-tm-arrow { display: none; }
.bo-tm-cell.is-tiny { padding: 7px 6px; }
.bo-tm-cell.is-tiny .bo-tm-name { font-size: 12.5px; letter-spacing: 0; white-space: nowrap; }
.bo-tm-cell.is-tiny .bo-tm-count > span { display: none; }
.bo-viz-foot { display: flex; align-items: flex-start; gap: 5px; margin: 8px 0 0; color: #909cab; font-size: 10.5px; line-height: 1.65; }
.bo-viz-foot svg { flex: none; margin-top: 2px; }

.bo-overview-cols { display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(260px, 0.65fr); align-items: stretch; gap: 12px; min-width: 0; }
.bo-rank-list { display: grid; gap: 0; }
.bo-rank-item { display: flex; align-items: center; gap: 8px; width: 100%; padding: 5px 2px; border: 0; border-bottom: 1px solid #f0f3f7; background: none; font: inherit; text-align: left; cursor: pointer; }
.bo-rank-item:last-child { border-bottom: 0; }
.bo-rank-item:hover .bo-rank-name { color: #a14d18; }
.bo-rank-index { flex: none; width: 17px; color: #9ba7b6; font-size: 10.5px; text-align: right; font-variant-numeric: tabular-nums; }
.bo-rank-index.is-top { color: #b06a28; font-weight: 700; }
.bo-rank-info { flex: 0 1 200px; display: flex; align-items: center; gap: 5px; min-width: 0; }
.bo-rank-name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #36475b; font-size: 12px; line-height: 1.6; }
.bo-rank-topic { flex: none; padding: 0 4px; border: 1px solid var(--bo-tone-line); border-radius: 3px; background: var(--bo-tone-bg); color: var(--bo-tone); font-size: 9.5px; line-height: 16px; }
.bo-rank-bar { flex: 1; min-width: 32px; height: 6px; overflow: hidden; border-radius: 3px; background: #edf2f7; }
.bo-rank-bar i { display: block; height: 100%; border-radius: inherit; }
.bo-rank-count { flex: none; width: 23px; color: #425972; font-size: 11.5px; text-align: right; font-variant-numeric: tabular-nums; }
.bo-action-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.bo-action-stat { display: grid; grid-template-columns: 1fr auto; grid-template-areas: 'n p' 'l p'; align-items: center; column-gap: 5px; padding: 8px 10px; border: 1px solid #e7edf3; border-radius: 8px; background: #fbfcfe; }
.bo-action-stat strong { grid-area: n; color: #3d4f64; font-size: 19px; line-height: 1.25; font-variant-numeric: tabular-nums; }
.bo-action-stat span { grid-area: l; color: #7c8b9d; font-size: 11px; }
.bo-action-stat small { grid-area: p; color: #98a4b2; font-size: 10px; }
.bo-action-stat.is-add strong { color: #2e7b59; }
.bo-action-stat.is-change strong { color: #a36a21; }
.bo-action-stat.is-confirm strong { color: #3f6d9e; }
.bo-action-stat.is-plain strong { color: #778595; }
.bo-action-note { margin: 10px 0 0; padding-top: 9px; border-top: 1px dashed #e5eaf0; color: #8a97a7; font-size: 10.5px; line-height: 1.7; }
.bo-source-foot { padding: 0 2px 4px; color: #97a2b0; font-size: 10.5px; line-height: 1.6; }

.bo-topic-hero { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px 20px; padding: 16px 18px; border: 1px solid var(--bo-tone-line); border-radius: 11px; background: linear-gradient(125deg, var(--bo-tone-bg), #fff 80%); }
.bo-topic-hero h2 { margin: 1px 0 4px; color: #243448; font-size: 24px; line-height: 1.35; }
.bo-topic-hero .bo-eyebrow { color: var(--bo-tone); letter-spacing: 0.04em; }
.bo-topic-hero p { margin: 0; color: #65768a; font-size: 12px; line-height: 1.7; }
.bo-topic-stats { display: flex; align-items: center; gap: 18px; }
.bo-topic-stats div { display: flex; flex-direction: column; align-items: flex-end; }
.bo-topic-stats b { color: #263a50; font-size: 22px; line-height: 1.3; font-variant-numeric: tabular-nums; }
.bo-topic-stats span { color: #8290a1; font-size: 10.5px; }
.bo-object-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; min-width: 0; }
.bo-object-card { display: flex; flex-direction: column; align-items: flex-start; gap: 7px; min-width: 0; padding: 12px 13px 11px; border: 1px solid #e2e9f1; border-radius: 9px; background: #fff; font: inherit; text-align: left; cursor: pointer; transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease; }
.bo-object-card:hover { border-color: var(--bo-tone-line); box-shadow: 0 5px 16px rgba(35, 57, 83, 0.08); transform: translateY(-1px); }
.bo-obj-card-top { display: flex; align-items: center; justify-content: space-between; gap: 6px; width: 100%; }
.bo-topic-mini { display: inline-flex; align-items: center; gap: 4px; padding: 1px 7px; border-radius: 999px; background: var(--bo-tone-bg); color: var(--bo-tone); font-size: 10.5px; font-weight: 600; }
.bo-mini-dot { width: 5px; height: 5px; border-radius: 50%; background: var(--bo-tone); }
.bo-object-card h3 { margin: 0; color: #293a4f; font-size: 14px; line-height: 1.5; }
.bo-object-card p { display: -webkit-box; margin: 0; overflow: hidden; color: #69798c; font-size: 12px; line-height: 1.68; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.bo-obj-card-foot { display: flex; align-items: center; justify-content: space-between; gap: 8px; width: 100%; margin-top: auto; padding-top: 3px; }
.bo-obj-entities { display: inline-flex; align-items: center; gap: 3px; color: #718296; font-size: 10.5px; }
.bo-obj-link { color: #9c5f2d; font-size: 10.5px; }

.bo-action-badge { display: inline-flex; align-items: center; padding: 1px 6px; border-radius: 4px; font-size: 10.5px; font-weight: 600; line-height: 17px; white-space: nowrap; }
.bo-action-badge.is-add, .bo-action-stat.is-add span { color: #2d7657; background: #ebf7f0; }
.bo-action-badge.is-change { color: #99651e; background: #fbf3e4; }
.bo-action-badge.is-confirm { color: #3c6898; background: #edf4fb; }
.bo-action-badge.is-plain { color: #778595; background: #f0f3f7; }

.bo-detail { overflow: hidden; border-top: 3px solid var(--bo-tone); }
.bo-detail-head { padding: 17px 20px 15px; border-bottom: 1px solid #e9eef4; background: linear-gradient(125deg, var(--bo-tone-bg), #fff 76%); }
.bo-detail-tags { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; }
.bo-topic-badge { display: inline-flex; align-items: center; gap: 5px; padding: 2px 8px; border-radius: 999px; background: var(--bo-tone); color: #fff; font-size: 11px; font-weight: 600; line-height: 18px; }
.bo-topic-dot { width: 5px; height: 5px; border-radius: 50%; background: rgba(255, 255, 255, 0.82); }
.bo-detail-tags code { margin-left: 1px; color: #8d5961; font-family: var(--font-mono); font-size: 11px; }
.bo-detail-head h2 { margin: 10px 0 10px; color: #202f43; font-size: 24px; line-height: 1.4; }
.bo-purpose { display: flex; align-items: flex-start; gap: 8px; }
.bo-purpose > span { flex: none; margin-top: 2px; padding: 1px 7px; border-radius: 4px; background: #f3e8da; color: #8a5d2c; font-size: 10.5px; font-weight: 600; line-height: 17px; }
.bo-purpose p { margin: 0; color: #4e6075; font-size: 13px; line-height: 1.8; }

.bo-detail-facts { display: grid; grid-template-columns: 0.8fr 0.8fr 1.1fr 1.4fr; margin: 0; border-bottom: 1px solid #edf1f6; }
.bo-detail-facts > div { min-width: 0; padding: 11px 18px; border-right: 1px solid #edf1f6; }
.bo-detail-facts > div:last-child { border-right: 0; }
.bo-detail-facts dt { color: #8896a7; font-size: 10.5px; line-height: 1.5; }
.bo-detail-facts dd { margin: 3px 0 0; overflow-wrap: anywhere; color: #304257; font-size: 12.5px; font-weight: 600; line-height: 1.55; }
.bo-detail-facts dd.is-empty { color: #a1acb9; font-weight: 400; }

.bo-detail-body { display: grid; grid-template-columns: 1.08fr 0.92fr; border-bottom: 1px solid #edf1f6; }
.bo-prose { min-width: 0; padding: 16px 20px 19px; }
.bo-prose + .bo-prose { border-left: 1px solid #edf1f6; background: #fcfdfe; }
.bo-prose h3 { display: flex; align-items: center; gap: 4px; margin: 0 0 7px; color: #304358; font-size: 13px; }
.bo-prose-mark { display: inline-block; width: 4px; height: 13px; border-radius: 2px; background: #6d89a9; }
.bo-prose.is-scope .bo-prose-mark { background: #b18958; }
.bo-prose p { margin: 0; color: #53657a; font-size: 12.5px; line-height: 1.9; white-space: pre-wrap; overflow-wrap: anywhere; }

.bo-entity-section { padding: 16px 20px 18px; }
.bo-section-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 8px; margin-bottom: 10px; }
.bo-section-head h3 { margin: 0; color: #2d3f54; font-size: 14px; line-height: 1.5; }
.bo-section-head h3 small { margin-left: 3px; color: #8c99a9; font-size: 11.5px; font-weight: 500; }
.bo-section-head p { margin: 2px 0 0; color: #8a97a8; font-size: 11px; line-height: 1.6; }
.bo-entity-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(190px, 1fr)); gap: 7px; }
.bo-entity-card { display: flex; align-items: center; gap: 7px; min-width: 0; padding: 7px 9px; border: 1px solid #e5ecf3; border-radius: 7px; background: #fbfcfe; }
.bo-entity-no { flex: none; display: inline-grid; place-items: center; width: 21px; height: 21px; border-radius: 5px; background: #edf4fb; color: #6b86a3; font-size: 9.5px; font-variant-numeric: tabular-nums; }
.bo-entity-info { display: flex; flex-direction: column; min-width: 0; }
.bo-entity-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #37495e; font-size: 12px; font-weight: 500; line-height: 1.55; }
.bo-entity-code { color: #94a1b0; font-family: var(--font-mono); font-size: 9.5px; line-height: 1.45; }
.bo-empty-note { margin: 0; padding: 12px; border: 1px dashed #dbe4ee; border-radius: 8px; color: #8c99a9; font-size: 12px; }
.bo-detail-foot { display: flex; flex-wrap: wrap; gap: 4px 18px; padding: 9px 20px; border-top: 1px solid #edf1f6; background: #fbfcfd; color: #94a0af; font-size: 10.5px; line-height: 1.6; }

@media (max-width: 1180px) {
  .bo-layout { grid-template-columns: 250px minmax(0, 1fr); }
  .bo-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bo-overview-cols { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 900px) {
  .bo-layout { grid-template-columns: minmax(0, 1fr); }
  .bo-side { position: static; max-height: 48vh; }
  .bo-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bo-object-grid { grid-template-columns: minmax(0, 1fr); }
  .bo-detail-facts { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .bo-detail-facts > div:nth-child(2) { border-right: 0; }
  .bo-detail-facts > div:nth-child(-n + 2) { border-bottom: 1px solid #edf1f6; }
  .bo-detail-body { grid-template-columns: minmax(0, 1fr); }
  .bo-prose + .bo-prose { border-left: 0; border-top: 1px solid #edf1f6; }
  .bo-rank-info { flex-basis: 150px; }
}
</style>
