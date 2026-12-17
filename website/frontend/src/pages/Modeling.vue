<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ArrowRight, Plus, RefreshCw, Search } from 'lucide-vue-next'
import { getList, user, type Draft, type RecordRow } from '../api'
import { titles } from '../navigation'
import { domainLabels, label, matches, time, useResource } from '../ui'
import DraftEditor from '../DraftEditor.vue'
import FeatureView from '../FeatureView.vue'
import Operations from '../Operations.vue'
import ResourceState from '../ResourceState.vue'
import Status from '../Status.vue'
import ModelingAssets from './ModelingAssets.vue'

const route = useRoute()
const descriptions = {
  738: '查看当前基线的资产和关系。按已有层级筛选，选择节点可查看相邻资产，暂不支持逐层折叠。',
  745: '按当前机构的基线统计资产与关系。更新时间不等于创建时间，暂无新增数量、合规率或跨机构统计。',
  750: '查看待审批事项、变更工单和风险记录。手动刷新获取最新数据，暂不支持实时推送和批量已读。',
  755: '检索当前基线的资产名称、编码、类型、标签或责任人，双击结果可定位到全景。日期按最近更新时间筛选。',
  761: '按业务场景查看资产、维护关系或发起变更。跨场景关联需手动维护。',
  767: '按已登记的系统分类和层级梳理应用。暂不支持自动分层和拖拽调整。',
  772: '检查应用系统、服务和组件的同名、孤立及能力关联情况。结果供人工核对，无法判定职责重叠或自动修复边界。',
  777: '根据已发布的应用与集成关系绘图。选择节点查看调用方向和已登记的协议，暂不支持从运行流量发现链路。',
  782: '检索现有技术资产，查看属性和关联，或新建组件草稿。暂不支持自动匹配和拖拽引用。',
  787: '查阅技术路线和兼容预检记录，供人工选型参考。暂不支持按场景自动推荐、合规评级和选用日志。',
  792: '查看技术资源及关联应用的部署关系，按资源类型筛选。暂不支持自动分层或部署仿真。',
  798: '维护元模型配置。现有配置未验证覆盖全部企业规范，草稿字段仍由编辑器定义。',
  803: '下载 CSV 模板，校验后批量生成草稿，或导出基线资产和关系。图纸与咨询成果分开处理，暂不支持全量多格式导出。',
  808: '按当前基线检查资产并查看修正建议。草稿编辑器支持手动校验，正式规则在提交时执行，暂无实时弹窗或自动修复。',
  813: '查看草稿的最近保存时间和修订号。请在编辑器内手动保存，暂不支持定时保存或临时快照的创建、比较与恢复。',
  818: '按登录账号的机构权限查看草稿和基线。切换账号请先退出登录，暂不支持在此切换机构或汇总总部数据。',
}
const aliases: Record<string, string> = { drafts: '813', metamodels: '798', graph: '738' }
const editing = computed(() => route.query.new === '1' || typeof route.query.draft === 'string')
const active = computed(() => {
  const tab = typeof route.query.tab === 'string' ? route.query.tab : ''
  if (tab === 'freshness') return tab
  if (Object.hasOwn(descriptions, tab)) return tab
  return Object.hasOwn(aliases, tab) ? aliases[tab] : route.query.asset ? '738' : '813'
})
const section = computed(() => Number(active.value) as keyof typeof descriptions)
const scenes = [
  { title: '领域', types: ['DOMAIN'] }, { title: '流程', types: ['PROCESS'] },
  { title: '实体', types: ['BUSINESS_OBJECT', 'ENTITY'] }, { title: '产品', types: ['PRODUCT', 'LEGACY_PRODUCT'] },
  { title: '市场', types: ['MARKET'] }, { title: '能力', types: ['CAPABILITY'] },
]
const scene = ref(scenes[0])
const drafts = useResource<Draft[]>([])
const draftSearch = ref('')
const visibleDrafts = computed(() => drafts.data.value.filter(draft => matches([draft.name, draft.code, domainLabels[draft.domain], label(draft.status)], draftSearch.value)))
const loadDrafts = () => drafts.load(() => getList('/modeling/drafts'))
const inbox = [
  { title: '待审批', endpoint: '/workbench/approvals', to: '/workbench?tab=pending' },
  { title: '变更工单', endpoint: '/governance/changes', to: '/governance?tab=changes' },
  { title: '风险记录', endpoint: '/operations/risks', to: '/governance?tab=risks' },
  { title: '整改督办', endpoint: '/operations/remediations', to: '/governance?tab=remediations' },
]
const channel = ref(inbox[0])
const messages = useResource<RecordRow[]>([])
const loadMessages = () => messages.load(() => getList(channel.value.endpoint))
function destination(row: RecordRow) {
  if (channel.value.endpoint === inbox[0].endpoint && typeof row.link === 'string' && /^\/(imports|er|governance)(\?|$)/.test(row.link)) return row.link
  if (channel.value.endpoint === inbox[1].endpoint) return { path: '/governance', query: { change: String(row.id) } }
  return channel.value.to
}
watch([active, editing, channel], ([tab, editor]) => {
  if (editor) return
  if (tab === '813' || tab === '818') void loadDrafts()
  if (tab === '750') void loadMessages()
}, { immediate: true })
</script>

<template>
  <DraftEditor v-if="editing" :key="String(route.query.draft || 'new')" />
  <template v-else>
    <header class="page-heading">
      <div><h1>{{ active === 'freshness' ? titles[893] : titles[section] }}</h1><p>{{ active === 'freshness' ? '查看已发布资产的维护情况。' : descriptions[section] }}</p></div>
      <RouterLink to="/modeling?new=1" class="button primary"><Plus :size="17" />新建草稿</RouterLink>
    </header>
    <div class="tabs module-tabs" aria-label="建模快捷入口">
      <RouterLink v-for="[id, title] in [['738', '全景视图'], ['813', '我的草稿'], ['freshness', '资产保鲜'], ['798', '元模型']]" :key="id" class="button" :class="{ primary: active === id }" :to="{ query: { tab: id } }">{{ title }}</RouterLink>
    </div>
    <Operations v-if="active === '798'" collection="metamodels" />
    <template v-else-if="active === '787'">
      <Operations collection="tech-roadmaps" />
      <Operations collection="tech-compatibility" />
    </template>
    <template v-else-if="active === '761'">
      <div class="tabs" aria-label="业务建模场景"><button v-for="item in scenes" :key="item.title" :aria-pressed="scene.title === item.title" @click="scene = item">{{ item.title }}</button></div>
      <FeatureView :key="scene.title" domain="BUSINESS" :title="`${scene.title}建模`" :types="scene.types" :new-type="scene.types[0]" graph />
    </template>
    <section v-else-if="active === '750'" class="panel">
      <div class="panel-heading"><div class="tabs" aria-label="消息分类"><button v-for="item in inbox" :key="item.endpoint" :aria-pressed="channel.endpoint === item.endpoint" @click="channel = item">{{ item.title }}</button></div>
        <button class="button icon-button" aria-label="刷新消息" :disabled="messages.busy.value" @click="loadMessages"><RefreshCw :size="16" /></button>
      </div>
      <ResourceState :busy="messages.busy.value" :error="messages.error.value" :empty="!messages.data.value.length" :message="`暂无${channel.title}`" @retry="loadMessages">
        <div class="table-scroll"><table><thead><tr><th>事项</th><th>状态</th><th>更新时间 / 创建时间</th><th>操作</th></tr></thead>
          <tbody><tr v-for="row in messages.data.value" :key="row.id"><td>{{ row.title || row.name || row.code || row.id }}</td><td><Status v-if="row.status" :value="row.status" /></td><td>{{ time(row.updatedAt || row.createdAt) }}</td><td><RouterLink class="link" :to="destination(row)">查看{{ channel.title }}</RouterLink></td></tr></tbody>
        </table></div>
      </ResourceState>
    </section>
    <section v-else-if="active === '813' || active === '818'" class="panel">
      <div v-if="active === '818'" class="panel-heading"><div><h2>{{ user?.displayName }}</h2><p>机构 ID {{ user?.orgId }} · {{ label(user?.role || '') }}</p></div><RouterLink class="button" to="/modeling?tab=738">当前机构全景</RouterLink></div>
      <div class="panel-heading"><div><h2>我的草稿</h2><p>继续编辑或查看已提交的修订。</p></div><button class="button icon-button" aria-label="刷新草稿" :disabled="drafts.busy.value" @click="loadDrafts"><RefreshCw :size="16" /></button></div>
      <div class="filter"><div class="search"><Search :size="16" /><input v-model="draftSearch" aria-label="搜索草稿" placeholder="搜索草稿名称、编码或状态"></div></div>
      <ResourceState :busy="drafts.busy.value" :error="drafts.error.value" :empty="!visibleDrafts.length" :message="draftSearch ? '没有符合筛选条件的草稿' : '暂无草稿'" @retry="loadDrafts">
        <template #empty><RouterLink class="button" to="/modeling?new=1"><Plus :size="16" />新建草稿</RouterLink></template>
        <div class="table-scroll"><table><thead><tr><th>草稿 / 编码</th><th>架构域</th><th>状态</th><th>修订</th><th>最近保存</th><th>操作</th></tr></thead>
          <tbody><tr v-for="draft in visibleDrafts" :key="draft.id"><td><RouterLink :to="{ query: { tab: 'drafts', draft: draft.id } }" class="link row-name">{{ draft.name }}</RouterLink><small>{{ draft.code }}</small></td><td>{{ domainLabels[draft.domain] }}</td><td><Status :value="draft.status" /></td><td>{{ draft.revision }}</td><td>{{ time(draft.updatedAt) }}</td><td><RouterLink class="link" :to="{ query: { tab: 'drafts', draft: draft.id } }">打开<ArrowRight :size="14" /></RouterLink></td></tr></tbody>
        </table></div>
      </ResourceState>
    </section>
    <ModelingAssets v-else :key="active" :tab="active" />
  </template>
</template>
