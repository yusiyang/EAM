<script setup lang="ts">
import { computed } from 'vue'
import type { Asset } from './api'
import { naturalSortAssets } from './processModel'

const props = defineProps<{
  domainName: string
  streams: Asset[]
  activities: Asset[]
}>()
const emit = defineEmits<{ select: [asset: Asset] }>()

const STREAM_CLASS_ORDER = ['计划', '执行', '监督'] as const
const classRank = new Map<string, number>(STREAM_CLASS_ORDER.map((label, index) => [label, index]))

function streamClassLabel(stream: Asset): string {
  const value = String(stream.attributes?.streamClass ?? '').trim()
  if (!value) return '未分类'
  if (classRank.has(value)) return value
  // 源表里混入过填表说明，不应成为一级分类；其它短分类名原样保留。
  if (value.length > 8 || /[；;。]/.test(value) || /必填|选择|如果/.test(value)) return '未分类'
  return value
}

const orderedStreams = computed(() => naturalSortAssets(props.streams))
const streamById = computed(() => new Map(props.streams.map((stream) => [String(stream.id), stream])))
const streamByName = computed(() => new Map(props.streams.map((stream) => [stream.name, String(stream.id)])))

function streamKeyOf(activity: Asset): string {
  const id = String(activity.attributes?.valueStreamId ?? '').trim()
  if (id && streamById.value.has(id)) return id
  return streamByName.value.get(String(activity.attributes?.valueStreamName ?? '').trim()) || ''
}

const activitiesByStream = computed(() => {
  const map = new Map<string, Asset[]>()
  for (const stream of orderedStreams.value) map.set(String(stream.id), [])
  for (const activity of props.activities) {
    const key = streamKeyOf(activity)
    if (key && map.has(key)) map.get(key)!.push(activity)
  }
  for (const [key, list] of map) map.set(key, naturalSortAssets(list))
  return map
})

const unassignedActivities = computed(() => naturalSortAssets(
  props.activities.filter((activity) => !streamKeyOf(activity)),
))

type StreamColumn = { key: string; name: string; activities: Asset[]; asset?: Asset }
type StreamStage = { key: string; label: string; tone: string; streams: StreamColumn[]; firstSeen: number }

function stageTone(label: string): string {
  if (label === '计划') return 'is-plan'
  if (label === '执行') return 'is-execute'
  if (label === '监督') return 'is-supervise'
  return 'is-other'
}

const stages = computed<StreamStage[]>(() => {
  const groups = new Map<string, StreamStage>()
  for (const stream of orderedStreams.value) {
    const label = streamClassLabel(stream)
    let stage = groups.get(label)
    if (!stage) {
      stage = { key: label, label, tone: stageTone(label), streams: [], firstSeen: groups.size }
      groups.set(label, stage)
    }
    stage.streams.push({
      key: String(stream.id),
      name: stream.name,
      activities: activitiesByStream.value.get(String(stream.id)) || [],
      asset: stream,
    })
  }
  if (unassignedActivities.value.length) {
    let stage = groups.get('未分类')
    if (!stage) {
      stage = { key: '未分类', label: '未分类', tone: 'is-other', streams: [], firstSeen: groups.size }
      groups.set('未分类', stage)
    }
    stage.streams.push({ key: '__unassigned__', name: '未归属价值流', activities: unassignedActivities.value })
  }
  return [...groups.values()].sort((a, b) => {
    const ar = classRank.get(a.label)
    const br = classRank.get(b.label)
    if (ar != null || br != null) return (ar ?? Number.MAX_SAFE_INTEGER) - (br ?? Number.MAX_SAFE_INTEGER)
    if (a.label === '未分类') return 1
    if (b.label === '未分类') return -1
    return a.firstSeen - b.firstSeen
  })
})

const totalStreams = computed(() => stages.value.reduce((sum, stage) => sum + stage.streams.length, 0))
const totalActivities = computed(() => stages.value.reduce(
  (sum, stage) => sum + stage.streams.reduce((n, stream) => n + stream.activities.length, 0),
  0,
))
const chartMinWidth = computed(() => `${Math.max(0, totalStreams.value * 120 + Math.max(0, totalStreams.value - 1) * 8)}px`)
const stageMinWidth = (stage: StreamStage) => `${Math.max(0, stage.streams.length * 120 + Math.max(0, stage.streams.length - 1) * 8)}px`
</script>

<template>
  <section class="value-stream-card" :aria-label="`${domainName}领域价值流图`">
    <header class="value-stream-head">
      <h2>{{ domainName }}领域价值流图</h2>
      <span class="value-stream-stats">
        <b>{{ streams.length }}</b> 条价值流
        <i aria-hidden="true">·</i>
        <b>{{ totalActivities }}</b> 个活动
      </span>
    </header>

    <div v-if="!stages.length" class="value-stream-empty">当前领域暂无价值流数据。</div>
    <div v-else class="value-stream-scroll">
      <div class="value-stream-chart" :style="{ minWidth: chartMinWidth }">
        <section
          v-for="stage in stages"
          :key="stage.key"
          class="value-stage"
          :class="stage.tone"
          :data-stage="stage.label"
          :style="{ flex: `${stage.streams.length} 1 0`, minWidth: stageMinWidth(stage) }"
        >
          <div class="value-stage-head">{{ stage.label }}</div>
          <div
            class="value-streams"
            :style="{ gridTemplateColumns: `repeat(${stage.streams.length}, minmax(0, 1fr))` }"
          >
            <div v-for="stream in stage.streams" :key="stream.key" class="value-stream" :data-stream="stream.name">
              <button
                v-if="stream.asset"
                type="button"
                class="value-stream-name is-clickable"
                :aria-label="`${stream.name}，查看价值流速览`"
                @click="emit('select', stream.asset)"
              >{{ stream.name }}</button>
              <h3 v-else class="value-stream-name">{{ stream.name }}</h3>
              <div v-if="stream.activities.length" class="value-activities">
                <button
                  v-for="activity in stream.activities"
                  :key="activity.id"
                  type="button"
                  class="value-activity"
                  :aria-label="`${activity.name}，查看活动速览`"
                  :title="String(activity.attributes?.purpose || activity.attributes?.pds || '') || undefined"
                  @click="emit('select', activity)"
                >{{ activity.name }}</button>
              </div>
              <p v-else class="value-empty-col">暂无活动</p>
            </div>
          </div>
        </section>
      </div>
    </div>
  </section>
</template>

<style scoped>
.value-stream-card {
  min-width: 0;
  padding: 16px 16px 14px;
  border: 1px solid #e4e8ef;
  border-radius: 12px;
  background: #fff;
  color: #303946;
}

.value-stream-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px 18px;
  flex-wrap: wrap;
  padding: 0 2px 12px;
  border-bottom: 1px solid #f0e4e4;
}

.value-stream-head h2 {
  margin: 0;
  color: #a00000;
  font-size: 18px;
  font-weight: 700;
  line-height: 1.45;
}

.value-stream-stats {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  color: #7c8797;
  font-size: 11.5px;
  white-space: nowrap;
}

.value-stream-stats b {
  color: #3b4857;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}

.value-stream-stats i {
  padding: 0 2px;
  color: #c3a6a6;
  font-style: normal;
}

.value-stream-empty {
  padding: 42px 12px 34px;
  color: #8a96a6;
  font-size: 13px;
  text-align: center;
}

.value-stream-scroll {
  overflow-x: auto;
  padding: 16px 2px 4px;
  scrollbar-gutter: stable;
}

.value-stream-chart {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  width: 100%;
}

.value-stage {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.value-stage-head {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 36px;
  padding: 7px 10px;
  border-radius: 7px;
  font-size: 13px;
  font-weight: 700;
  line-height: 1.45;
  letter-spacing: 0.06em;
  text-align: center;
  box-sizing: border-box;
}

.value-stage.is-plan .value-stage-head {
  background: #f8e3e3;
  color: #8f2020;
  border: 1px solid #ecc8c8;
}

.value-stage.is-execute .value-stage-head {
  background: #b00000;
  color: #fff;
  border: 1px solid #b00000;
}

.value-stage.is-supervise .value-stage-head {
  background: #5d6674;
  color: #fff;
  border: 1px solid #5d6674;
}

.value-stage.is-other .value-stage-head {
  background: #edf0f4;
  color: #46505e;
  border: 1px solid #e1e6ed;
}

.value-streams {
  display: grid;
  align-items: start;
  gap: 8px;
  min-width: 0;
}

.value-stream {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.value-stream-name {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 48px;
  margin: 0;
  padding: 8px 12px;
  border: 1.5px dashed #d39b9b;
  border-radius: 7px;
  background: #fdf2f2;
  color: #9b1b1b;
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.5;
  text-align: center;
  overflow-wrap: anywhere;
  box-sizing: border-box;
  font-family: inherit;
}

.value-stream-name.is-clickable { cursor: pointer; }
.value-stream-name.is-clickable:hover { border-color: #c77f7f; background: #fceaea; color: #7f1010; }

.value-stage.is-execute .value-stream-name {
  border-color: #dba9a9;
  background: #fdf5f5;
}

.value-stage.is-supervise .value-stream-name {
  border-color: #c2c9d2;
  background: #f7f9fb;
  color: #44505f;
}

.value-stage.is-other .value-stream-name {
  border-color: #d5dce5;
  background: #f7f9fb;
  color: #4e5a69;
}

.value-activities {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}

.value-activity {
  width: 100%;
  padding: 8px 10px;
  border: 1px solid #e9dddd;
  border-radius: 6px;
  background: #fbf8f8;
  color: #3d4654;
  font-size: 12px;
  line-height: 1.6;
  text-align: center;
  overflow-wrap: anywhere;
  font-family: inherit;
  cursor: pointer;
}

.value-activity:hover { border-color: #d4aaaa; background: #fff5f5; color: #8d1818; }
.value-stream-name:focus-visible,
.value-activity:focus-visible { outline: 2px solid rgba(176, 0, 0, 0.28); outline-offset: 1px; }

.value-empty-col {
  margin: 0;
  padding: 8px 4px;
  color: #8b96a5;
  font-size: 11.5px;
  text-align: center;
}

@media (prefers-reduced-motion: reduce) {
  .value-stream-scroll {
    scroll-behavior: auto;
  }
}
</style>
