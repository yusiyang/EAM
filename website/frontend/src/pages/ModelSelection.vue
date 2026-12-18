<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, errorText, getList, sameId, segment, user, type Asset, type GraphData, type RecordRow } from '../api'
import { label, useResource } from '../ui'
const router = useRouter(),
  open = ref(true),
  scenario = ref(''),
  level = ref(''),
  system = ref(''),
  busy = ref(false),
  failure = ref('')
const assets = useResource<GraphData>({ nodes: [], edges: [] }),
  tests = useResource<RecordRow[]>([])
void assets.load(() => api('/modeling/graph?compact=true'))
void tests.load(() => getList('/operations/tech-compatibility'))
const systems = computed(() => assets.data.value.nodes.filter((a) => a.domain === 'APPLICATION' && a.type === 'SYSTEM'))
function chooseSystem() {
  const a = systems.value.find((a) => sameId(a.id, system.value))
  level.value = String(a?.attributes.applicationLayer || a?.attributes.level || '')
  scenario.value = String(a?.attributes.scenario || a?.attributes.purpose || '').slice(0, 200)
}
const options = computed(() =>
  assets.data.value.nodes
    .filter((a) => a.domain === 'TECHNOLOGY')
    .map((a) => {
      const f = a.attributes,
        checks = tests.data.value.filter((t) => sameId(t.data?.componentAssetId, a.id))
      const use = String(f.scenario || f.scope || f.purpose || f.tags || ''),
        tiers = String(f.systemLevel || f.applicationLayer || f.level || '')
      const rating = String(f.complianceLevel || '未评级')
      const ban = String(f.banReason || (f.prohibited || ['禁用', '禁止', 'BANNED', 'PROHIBITED'].includes(rating) ? '登记禁用' : ''))
      const terms = scenario.value
        .trim()
        .toLowerCase()
        .split(/[，、,\s]+/)
        .filter(Boolean)
      const scene = terms.some((word) =>
        [use, a.name, f.description, ...checks.map((c) => c.data?.targetPlatform)].join(' ').toLowerCase().includes(word),
      )
      const tier = !!level.value && tiers.split(/[,，、\s]+/).includes(level.value.trim())
      const failed = checks.some((c) => c.status === 'FAILED' && (!f.productVersion || c.data?.componentVersion === f.productVersion))
      return { a, use, tiers, rating, ban, failed, scene, tier, checks, score: (scene ? 2 : 0) + (tier ? 1 : 0) }
    })
    .filter((o) => (!scenario.value.trim() && !level.value.trim()) || o.score > 0)
    .sort((a, b) => b.score - a.score),
)
async function select(a: Asset) {
  if (busy.value) return
  busy.value = true
  failure.value = ''
  try {
    await api(`/modeling/workspace/selection/${segment(a.id)}`, {
      method: 'POST',
      body: { scenario: scenario.value, level: level.value },
    })
    await router.push({
      path: '/modeling',
      query: { new: '1', domain: 'APPLICATION', type: 'SYSTEM', asset: system.value || undefined, bind: String(a.id) },
    })
  } catch (e) {
    failure.value = errorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <button class="button primary" @click="open = true">技术栈推荐</button>
  <el-dialog v-model="open" title="技术栈推荐" width="min(1060px,94vw)">
    <div class="filter">
      <select v-model="system" aria-label="目标系统" @change="chooseSystem">
        <option value="">新建系统草稿</option>
        <option v-for="a in systems" :key="a.id" :value="String(a.id)">{{ a.name }}</option></select
      ><input v-model="scenario" maxlength="200" placeholder="业务场景或平台" aria-label="业务场景" /><input
        v-model="level"
        maxlength="80"
        placeholder="系统层级"
        aria-label="系统层级"
      />
    </div>
    <p>场景与层级均匹配且登记合规的组件可选用。预检完成仅表示存在结果记录。</p>
    <p v-if="failure || assets.error.value || tests.error.value" role="alert">
      {{ failure || assets.error.value || tests.error.value }}
    </p>
    <p v-if="assets.busy.value || tests.busy.value">正在加载技术资料…</p>
    <p v-else-if="!options.length">暂无匹配技术资料</p>
    <div v-else class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>资源</th>
            <th>场景与层级</th>
            <th>合规等级 / 禁用说明</th>
            <th>预检</th>
            <th>选型</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="o in options" :key="o.a.id">
            <td>
              {{ o.a.name }}<small>{{ label(o.a.type) }} · {{ o.a.attributes.productVersion }}</small>
            </td>
            <td>
              {{ o.use || '未登记' }} · {{ o.tiers || '未登记'
              }}<small>{{ o.scene ? '场景匹配' : '' }} {{ o.tier ? '层级匹配' : '' }}</small>
            </td>
            <td>{{ o.rating }} {{ o.ban }}</td>
            <td>
              <small v-for="c in o.checks" :key="c.id">{{ c.data?.targetPlatform }} · {{ label(c.status || '') }}</small>
            </td>
            <td>
              <button
                v-if="['ADMIN', 'DESIGNER'].includes(user?.role || '')"
                class="button"
                :disabled="
                  busy ||
                  !!tests.error.value ||
                  !!o.ban ||
                  o.failed ||
                  !o.scene ||
                  !o.tier ||
                  !['合规', '推荐', 'COMPLIANT', 'APPROVED'].includes(o.rating)
                "
                @click="select(o.a)"
              >
                选用
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </el-dialog>
</template>
<style scoped>
.table-scroll {
  max-height: 52vh;
}
</style>
