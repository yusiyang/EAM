<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Plus, RefreshCw, Search } from 'lucide-vue-next'
import { api, errorText, getList, logout, user, type Draft, type RecordRow } from '../api'
import { titles } from '../navigation'
import { domainTypes } from '../fields'
import type { Domain } from '../api'
const modelDomain = ref<Domain>('BUSINESS'),
  modelType = ref('DOMAIN')
const previewFields = computed(() => modelFields(modelDomain.value, modelType.value))
import { domainLabels, label, matches, time, useResource } from '../ui'
import DraftEditor, { modelFields } from '../DraftEditor.vue'
import FeatureView from '../FeatureView.vue'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'
import ModelingAssets from './ModelingAssets.vue'
import ModelSelection from './ModelSelection.vue'

const route = useRoute(),
  router = useRouter()
const descriptions = {
  738: '按架构域、层级与关系查看当前基线，选择节点可查看下级与相邻资产。',
  745: '按首版日期筛选资产，变更以当前版本高于首版计，合规仅统计已登记结论。',
  750: '通知每 30 秒刷新。清空仅隐藏本人的当前通知，不删除待办。',
  755: '按名称、编码、标签、首版日期和机构检索，双击结果定位到全景。',
  761: '按业务场景建模，选择已发布模板或在草稿中拖拽关联目标。',
  767: '按上级编码和登记分类梳理应用，拖动子项到上级以创建变更草稿。',
  772: '核对职责、归属和承载能力。修正在草稿中进行。',
  777: '按基线记录绘制上下游链路，悬停查看协议和方向。',
  782: '按类型查看技术资源，选择或拖入组件以绑定到草稿。',
  787: '按已登记场景、层级与预检资料筛选。选用写入审计日志。',
  792: '查看物理层、资源层和部署层，绑定资源后在草稿中编辑属性。',
  798: '管理员维护元模型版本与引用，编辑器按已发布的类型与关系规则提示。',
  803: '下载空白模板，校验后批量生成草稿，导出资产台账或模型图数据。',
  808: '查看基线问题与建议，打开变更草稿进行实时校验。',
  813: '打开草稿管理版本快照。填写有效名称和编码后自动保存，提交评审需手动确认。',
  818: '当前账号仅在所属机构建模。总部管理员可切换只读基线视图。',
}
const aliases: Record<string, string> = { drafts: '813', metamodels: '798', graph: '738' }
const editing = computed(
  () => route.query.new === '1' || typeof route.query.draft === 'string' || typeof route.query.template === 'string',
)
const active = computed(() => {
  const tab = String(route.query.tab || '')
  return tab === 'freshness' || Object.hasOwn(descriptions, tab)
    ? tab
    : Object.hasOwn(aliases, tab)
      ? aliases[tab]
      : route.query.asset
        ? '738'
        : '813'
})
const section = computed(() => Number(active.value) as keyof typeof descriptions)
const canEdit = computed(() => ['ADMIN', 'DESIGNER'].includes(user.value?.role || ''))
const scenes = [
  { title: '能力', types: ['CAPABILITY'] },
  { title: '市场', types: ['MARKET'] },
  { title: '产品', types: ['PRODUCT', 'LEGACY_PRODUCT'] },
  { title: '流程', types: ['PROCESS', 'DOMAIN'] },
  { title: '业务对象', types: ['BUSINESS_OBJECT'] },
  { title: '实体', types: ['ENTITY'] },
]
const scene = ref(scenes[0]),
  templates = useResource<RecordRow[]>([])
const applicable = computed(() =>
  templates.data.value.filter((t) => t.status === 'PUBLISHED' && scene.value.types.includes(String(t.data?.templateType))),
)
const drafts = useResource<Draft[]>([]),
  draftSearch = ref('')
const visibleDrafts = computed(() =>
  drafts.data.value.filter((d) => matches([d.name, d.code, domainLabels[d.domain], label(d.status)], draftSearch.value)),
)
const loadDrafts = () => drafts.load(() => getList('/modeling/drafts'))
async function switchAccount() {
  if (!confirm('退出当前账号并重新登录其他机构账号？')) return
  try {
    await logout()
  } catch {
    /* logout clears local session */
  }
  await router.replace({ path: '/login', query: { redirect: '/modeling?tab=818' } })
}
const inbox = [
  { title: '系统通知', endpoint: '/workbench/messages?limit=500', to: '/workbench?tab=messages' },
  { title: '待审批', endpoint: '/workbench/approvals', to: '/workbench?tab=pending' },
  { title: '变更工单', endpoint: '/governance/changes', to: '/governance?tab=changes' },
  { title: '风险记录', endpoint: '/operations/risks', to: '/governance?tab=risks' },
  { title: '整改督办', endpoint: '/operations/remediations', to: '/governance?tab=remediations' },
]
const channel = ref(inbox[0]),
  messages = useResource<RecordRow[]>([]),
  failure = ref(''),
  marking = ref(false)
const notices = computed(() => channel.value.endpoint === inbox[0].endpoint)
const unread = computed(() => messages.data.value.filter((m) => m.unread))
const pref = '/workbench/preferences/model-notices'
function loadMessages() {
  failure.value = ''
  const source = channel.value.endpoint
  return messages.load(async () => {
    const rows = await getList<RecordRow>(source)
    if (source !== inbox[0].endpoint) return rows
    const { hidden = [] } = await api<{ hidden?: string[] }>(pref)
    return rows.filter((r) => !hidden.includes(String(r.id)))
  })
}
async function mark(clear = false) {
  if (marking.value || (clear && !confirm('清空当前显示的通知并标为已读？'))) return
  marking.value = true
  try {
    const ids = messages.data.value.map((m) => String(m.id))
    await api('/workbench/messages/read', { method: 'POST', body: ids })
    if (clear) {
      const { hidden = [] } = await api<{ hidden?: string[] }>(pref)
      await api(pref, { method: 'PUT', body: { hidden: [...new Set([...hidden, ...ids])].slice(-500) } })
    }
    await loadMessages()
  } catch (e) {
    failure.value = errorText(e)
  } finally {
    marking.value = false
  }
}
function destination(row: RecordRow) {
  const link = String(row.target || row.link || '')
  if (/^\/(imports|er|governance|workbench|modeling|projects|reports|admin)(\?|$)/.test(link)) return link
  if (channel.value.endpoint === inbox[2].endpoint) return { path: '/governance', query: { change: String(row.id) } }
  return channel.value.to
}
watch(
  [active, editing, channel],
  ([tab, editor]) => {
    if (editor) return
    if (tab === '813' || tab === '818') void loadDrafts()
    if (tab === '750') void loadMessages()
    if (tab === '761') void templates.load(() => getList('/operations/business-templates'))
  },
  { immediate: true },
)
const clock = setInterval(() => {
  if (!document.hidden && !editing.value && active.value === '750' && !marking.value && !messages.busy.value) void loadMessages()
}, 30000)
onBeforeUnmount(() => clearInterval(clock))
</script>
<template>
  <DraftEditor v-if="editing" :key="route.fullPath" />
  <template v-else>
    <header class="page-heading">
      <div>
        <h1>{{ active === 'freshness' ? titles[893] : titles[section] }}</h1>
        <p>{{ active === 'freshness' ? '查看已发布资产的维护情况。' : descriptions[section] }}</p>
      </div>
      <RouterLink v-if="canEdit" to="/modeling?new=1" class="button primary"><Plus :size="17" />新建草稿</RouterLink>
    </header>
    <div class="tabs module-tabs" aria-label="建模快捷入口">
      <RouterLink
        v-for="[id, title] in [
          ['738', '全景视图'],
          ['755', '检索'],
          ['761', titles[761]],
          ['813', '我的草稿'],
          ['freshness', '资产保鲜'],
          ['798', '元模型'],
          ['818', '机构空间'],
        ]"
        :key="id"
        class="button"
        :class="{ primary: active === id }"
        :to="{ query: { tab: id } }"
        >{{ title }}</RouterLink
      >
    </div>
    <template v-if="active === '798'">
      <section class="panel">
        <div class="panel-heading">
          <h2>内置属性规范预览</h2>
          <div class="button-row">
            <select v-model="modelDomain" aria-label="预览架构域" @change="modelType = domainTypes[modelDomain][0]">
              <option v-for="(value, key) in domainLabels" :key="key" :value="key">{{ value }}</option></select
            ><select v-model="modelType" aria-label="预览模型类型">
              <option v-for="t in domainTypes[modelDomain]" :key="t" :value="t">{{ label(t) }}</option></select
            ><RouterLink v-if="canEdit" class="button" :to="{ query: { new: '1', domain: modelDomain, type: modelType } }"
              >按此类型建模</RouterLink
            >
          </div>
        </div>
        <details class="detail-body">
          <summary>属性字段 · {{ previewFields.length }}</summary>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>属性</th>
                  <th>字段</th>
                  <th>取值</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="f in previewFields" :key="f.key">
                  <td>{{ f.label }}</td>
                  <td>{{ f.key }}</td>
                  <td>{{ f.options?.join('、') || f.kind || '文本' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </details>
      </section>
      <Operations collection="metamodels" />
    </template>
    <template v-else-if="active === '787'"
      ><ModelSelection /><Operations collection="tech-roadmaps" /><Operations collection="tech-compatibility"
    /></template>
    <template v-else-if="active === '761'">
      <div class="tabs" aria-label="业务模型场景">
        <button v-for="item in scenes" :key="item.title" :aria-pressed="scene.title === item.title" @click="scene = item">
          {{ item.title }}
        </button>
      </div>
      <div v-if="canEdit" class="filter">
        <span>已发布模板</span><span v-if="!applicable.length">{{ templates.error.value || '暂无匹配模板' }}</span
        ><RouterLink v-for="t in applicable" :key="t.id" class="button" :to="{ query: { new: '1', template: String(t.id) } }"
          >应用 {{ t.name }} · {{ t.data?.version }}</RouterLink
        >
      </div>
      <FeatureView
        :key="scene.title"
        domain="BUSINESS"
        :title="`${scene.title}模型`"
        :types="scene.types"
        :new-type="scene.types[0]"
        graph
      />
    </template>
    <section v-else-if="active === '750'" class="panel">
      <div class="panel-heading">
        <div class="tabs">
          <button
            v-for="item in inbox"
            :key="item.endpoint"
            :disabled="marking"
            :aria-pressed="channel.endpoint === item.endpoint"
            @click="channel = item"
          >
            {{ item.title }} <strong v-if="notices && item === inbox[0] && unread.length" class="badge">{{ unread.length }}</strong>
          </button>
        </div>
        <button class="button" @click="loadMessages">刷新</button>
      </div>
      <p v-if="failure" role="alert">{{ failure }}</p>
      <ResourceState
        :busy="messages.busy.value"
        :error="messages.error.value"
        :empty="!messages.data.value.length"
        :message="`暂无${channel.title}`"
        @retry="loadMessages"
      >
        <div v-if="notices" class="filter">
          <button class="button" :disabled="marking || !unread.length" @click="mark()">批量已读</button
          ><button class="button" :disabled="marking" @click="mark(true)">清空当前通知</button>
        </div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>事项</th>
                <th>状态</th>
                <th>时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in messages.data.value" :key="row.id">
                <td>{{ row.action || row.title || row.name || row.code || row.id }}</td>
                <td>
                  <Status v-if="row.status" :value="row.status" /><span v-else-if="notices" :class="{ badge: row.unread }">{{
                    row.unread ? '未读' : '已读'
                  }}</span>
                </td>
                <td>{{ time(row.at || row.updatedAt || row.createdAt) }}</td>
                <td>
                  <RouterLink class="link" :to="destination(row)">查看{{ channel.title }}</RouterLink>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </ResourceState>
    </section>
    <template v-else-if="active === '813' || active === '818'">
      <template v-if="active === '818'"
        ><div class="panel-heading">
          <h2>{{ user?.displayName }} · {{ user?.orgId }} · {{ label(user?.role || '') }}</h2>
          <button class="button" @click="switchAccount">切换机构账号</button>
        </div>
        <ModelingAssets tab="818"
      /></template>
      <section class="panel">
        <div class="panel-heading">
          <h2>我的草稿 · {{ user?.orgId }}</h2>
          <button class="button icon-button" aria-label="刷新草稿" @click="loadDrafts"><RefreshCw :size="16" /></button>
        </div>
        <div class="filter">
          <div class="search">
            <Search :size="16" /><input v-model="draftSearch" aria-label="搜索草稿" placeholder="名称、编码或状态" />
          </div>
        </div>
        <ResourceState
          :busy="drafts.busy.value"
          :error="drafts.error.value"
          :empty="!visibleDrafts.length"
          :message="draftSearch ? '没有符合筛选条件的草稿' : '暂无草稿'"
          @retry="loadDrafts"
        >
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>草稿 / 编码</th>
                  <th>架构域</th>
                  <th>状态</th>
                  <th>修订</th>
                  <th>最近保存</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="d in visibleDrafts" :key="d.id">
                  <td>
                    {{ d.name }}<small>{{ d.code }}</small>
                  </td>
                  <td>{{ domainLabels[d.domain] }}</td>
                  <td><Status :value="d.status" /></td>
                  <td>{{ d.revision }}</td>
                  <td>{{ time(d.updatedAt) }}</td>
                  <td>
                    <RouterLink class="link" :to="{ query: { draft: String(d.id) } }">{{
                      canEdit ? '打开与管理快照' : '查看'
                    }}</RouterLink>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </ResourceState>
      </section>
    </template>
    <ModelingAssets v-else :key="active" :tab="active" />
  </template>
</template>
<style scoped>
.badge {
  background: var(--action);
  color: white;
  border-radius: 12px;
  padding: 2px 7px;
}
</style>
