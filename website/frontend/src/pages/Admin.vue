<script setup lang="ts">
import { modules } from '../navigation'
import { computed, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Plus, RefreshCw } from 'lucide-vue-next'
import { api, errorText, getList, user, type RecordRow, type User } from '../api'
import { roleLabel, time, useResource } from '../ui'
import AdminConsole from './AdminConsole.vue'
import AdminAudit from './AdminAudit.vue'
const generation = ref(0)
import ResourceState from '../ResourceState.vue'
import Operations from '../Operations.vue'
import Status from '../Status.vue'
const tabs = modules
  .find((module) => module.key === 'admin')!
  .children.map((item) => ({ key: item.to.split('tab=')[1], title: item.label }))
const editing = ref<{ id: string; displayName: string; role: string; active: boolean | undefined } | null>(null)
const editOpen = ref(false),
  editBusy = ref(false),
  editError = ref('')
const backupBusy = ref(false),
  backupMessage = ref('')
const purgeBusy = ref(false),
  purgeMessage = ref('')
async function purgeDemoData() {
  const confirm = window.prompt(
    '此操作将清空本机构全部资产、审计、评审、导入批次、附件索引和除当前账号外的所有账号，且不可恢复。请确认已备份后输入 PURGE-DEMO-DATA：',
  )
  if (confirm !== 'PURGE-DEMO-DATA') return
  purgeBusy.value = true
  purgeMessage.value = ''
  try {
    const result = await api<RecordRow>('/admin/demo-data/purge', { method: 'POST', body: { confirm } })
    purgeMessage.value = `演示数据已清空：${JSON.stringify(result.counts || {})}`.slice(0, 300)
  } catch (error) {
    purgeMessage.value = errorText(error)
  } finally {
    purgeBusy.value = false
  }
}
function startEdit(account: User) {
  editing.value = { id: String(account.id), displayName: account.displayName, role: account.role, active: undefined }
  editError.value = ''
  editOpen.value = true
}
async function saveEdit() {
  if (!editing.value || !window.confirm(`确认修改 ${editing.value.displayName} 的账号资料、角色或状态？`)) return
  if (
    editing.value.id === String(user.value?.id) &&
    (editing.value.role !== 'ADMIN' || editing.value.active === false)
  ) {
    editError.value = '不可停用或降级当前管理员。'
    return
  }
  editBusy.value = true
  editError.value = ''
  try {
    await api('/admin/manage/update', {
      method: 'POST',
      body: {
        id: editing.value.id,
        confirm: 'update',
        fields: {
          displayName: editing.value.displayName,
          role: editing.value.role,
          active: editing.value.active === undefined ? '' : String(editing.value.active),
        },
      },
    })
    editOpen.value = false
    generation.value++
    await reload()
  } catch (error) {
    editError.value = errorText(error)
  } finally {
    editBusy.value = false
  }
}
async function downloadBackup() {
  if (!window.confirm('确认下载整库 SQL？其中可能包含其他机构及认证数据，请仅在获授权的安全环境保存。')) return
  backupBusy.value = true
  backupMessage.value = ''
  try {
    const response = await fetch('/api/v1/admin/backups', {
      headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session')}` },
    })
    if (!response.ok) throw new Error(`备份失败（${response.status}）`)
    const blob = await response.blob()
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = 'eam-backup.sql'
    link.click()
    URL.revokeObjectURL(url)
    backupMessage.value = '数据库备份已下载。'
  } catch (error) {
    backupMessage.value = error instanceof Error ? error.message : '备份失败。'
  } finally {
    backupBusy.value = false
  }
}
const roleMatrix = [
  { capability: '查看架构资产', ADMIN: true, DESIGNER: true, REVIEWER: true, VIEWER: true },
  { capability: '维护草稿与建模', ADMIN: true, DESIGNER: true, REVIEWER: false, VIEWER: false },
  { capability: '提交变更评审', ADMIN: true, DESIGNER: true, REVIEWER: false, VIEWER: false },
  { capability: '变更工单审批', ADMIN: false, DESIGNER: false, REVIEWER: true, VIEWER: false },
  { capability: '提交项目、门禁与归档', ADMIN: true, DESIGNER: true, REVIEWER: false, VIEWER: false },
  { capability: '项目、门禁与归档审批', ADMIN: true, DESIGNER: false, REVIEWER: true, VIEWER: false },
  { capability: '资产处置审批与执行确认', ADMIN: true, DESIGNER: false, REVIEWER: true, VIEWER: false },
  { capability: '运行仿真', ADMIN: true, DESIGNER: true, REVIEWER: true, VIEWER: false },
  { capability: '平台配置、消息与账号', ADMIN: true, DESIGNER: false, REVIEWER: false, VIEWER: false },
  { capability: '管理审计与发布任务', ADMIN: true, DESIGNER: false, REVIEWER: false, VIEWER: false },
  { capability: '报表导出', ADMIN: true, DESIGNER: true, REVIEWER: true, VIEWER: true },
]
const roleCounts = computed(() =>
  Object.fromEntries(
    ['ADMIN', 'DESIGNER', 'REVIEWER', 'VIEWER'].map((role) => [
      role,
      loadUsers.data.value.filter((account) => account.role === role).length,
    ]),
  ),
)
const route = useRoute()
const tab = ref(tabs.find((item) => item.key === route.query.tab)?.key || 'users'),
  loadUsers = useResource<User[]>([]),
  jobs = useResource<RecordRow[]>([]),
  open = ref(false),
  busy = ref(false),
  failure = ref('')
const openedLedger = ref(false)
watch(tab, () => { openedLedger.value = false })
const admin = computed(() => user.value?.role === 'ADMIN')
const form = reactive({ username: '', displayName: '', password: '', role: 'VIEWER' })
const reload = () =>
  tab.value === 'roles'
    ? loadUsers.load(() => getList('/admin/users'))
    : tab.value === 'jobs'
      ? jobs.load(() => getList('/admin/jobs'))
      : undefined
watch(
  [tab, admin],
  () => {
    if (admin.value) {
      void reload()
    }
  },
  { immediate: true },
)
watch(
  () => route.query.tab,
  (value) => {
    tab.value = tabs.find((item) => item.key === value)?.key || 'users'
  },
)
function create() {
  Object.assign(form, { username: '', displayName: '', password: '', role: 'VIEWER' })
  failure.value = ''
  open.value = true
}
async function save() {
  if (!form.password.trim() || new TextEncoder().encode(form.password).length > 72) {
    failure.value = '密码不能为空白，且最多 72 个 UTF-8 字节。'
    return
  }
  if (!window.confirm(`确认创建 ${form.username} 并授予${roleLabel(form.role)}权限？`)) return
  busy.value = true
  failure.value = ''
  try {
    await api('/admin/users', { method: 'POST', body: form })
    open.value = false
    form.password = ''
    generation.value++
    await reload()
  } catch (error) {
    failure.value = errorText(error)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <header class="page-heading">
    <div>
      <h1>{{ tabs.find((item) => item.key === tab)?.title }}</h1>
      <p>维护机构账号、审计记录和后台任务。</p>
    </div>
    <button
      v-if="admin && ['users', 'jobs'].includes(tab)"
      class="button"
      @click="
        generation++;
        reload()
      "
    >
      <RefreshCw :size="16" />刷新
    </button>
  </header>
  <ResourceState v-if="!admin" error="系统管理仅供管理员访问。" />
  <template v-else>
    <AdminAudit v-if="tab === 'audit'" />
    <AdminConsole
      v-else
      :key="`${tab}-${generation}`"
      :tab="tab"
      @create="create"
      @edit="startEdit"
      @changed="reload"
    />
    <details v-if="tab === 'config' || tab === 'message'" :key="tab" class="panel padded" @toggle="openedLedger = true">
      <summary>{{ tab === 'config' ? '原有配置台账与审批' : '原有通知台账与审批' }}</summary>
      <Operations v-if="openedLedger" :collection="tab === 'config' ? 'admin-config' : 'admin-notifications'" />
    </details>
    <section v-else-if="tab === 'jobs'" class="panel">
      <div class="panel-heading">
        <h2>发布任务</h2>
        <RouterLink class="button" to="/reports?tab=report-schedules">管理报表定时任务</RouterLink>
      </div>
      <ResourceState
        :busy="jobs.busy.value"
        :error="jobs.error.value"
        :empty="!jobs.data.value.length"
        message="暂无发布任务"
        @retry="reload"
        ><div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>关联工单</th>
                <th>状态</th>
                <th>尝试次数</th>
                <th>更新时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="job in jobs.data.value" :key="job.id">
                <td>{{ job.changeId || job.id }}</td>
                <td><Status :value="job.status" /></td>
                <td>{{ job.attempt || job.attempts || 0 }}</td>
                <td>{{ time(job.updatedAt || job.createdAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div></ResourceState
      >
    </section>
    <section v-else-if="tab === 'backup'" class="panel">
      <div class="panel-heading">
        <div>
          <h2>备份与恢复</h2>
          <p>通过服务器 pg_dump 生成当前数据库逻辑备份。</p>
        </div>
        <div class="button-row">
          <button class="button primary" :disabled="backupBusy" @click="downloadBackup">
            {{ backupBusy ? '正在备份…' : '下载数据库备份' }}</button
          ><button class="button" :disabled="purgeBusy" @click="purgeDemoData">
            {{ purgeBusy ? '清理中…' : '清空演示数据' }}
          </button>
        </div>
      </div>
      <div class="padded backup-notes">
        <p v-if="backupMessage" role="status">{{ backupMessage }}</p>
        <p v-if="purgeMessage" role="status">{{ purgeMessage }}</p>
        <ol>
          <li>备份文件由服务器 <code>pg_dump</code> 生成，包含当前机构与架构资产数据。</li>
          <li>恢复须通过运维工单审批并在隔离库验证，页面不执行数据库覆盖。附件目录需要独立归档。</li>
          <li>“清空演示数据”用于正式导入前清理本机构资产和其他账号，仅保留当前操作者，执行后需重新登录。</li>
        </ol>
      </div>
    </section>
    <section v-else-if="tab === 'roles'" class="panel">
      <div class="panel-heading">
        <div>
          <h2>角色权限矩阵</h2>
          <p>平台按角色控制功能与数据范围，账号权限以服务端鉴权为准。</p>
        </div>
      </div>
      <div class="table-scroll">
        <table>
          <thead>
            <tr>
              <th>能力</th>
              <th>系统管理员</th>
              <th>架构建模人</th>
              <th>评审人</th>
              <th>查看者</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in roleMatrix" :key="row.capability">
              <td>{{ row.capability }}</td>
              <td>{{ row.ADMIN ? '✓' : '—' }}</td>
              <td>{{ row.DESIGNER ? '✓' : '—' }}</td>
              <td>{{ row.REVIEWER ? '✓' : '—' }}</td>
              <td>{{ row.VIEWER ? '✓' : '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="role-summary">
        <span v-for="(count, role) in roleCounts" :key="role">{{ roleLabel(String(role)) }}：{{ count }} 人</span>
      </div>
    </section>
    <el-dialog v-model="open" title="添加机构账号" class="workspace-dialog"
      ><form class="form-grid" @submit.prevent="save">
        <label class="field"
          ><span>用户名</span
          ><input
            v-model="form.username"
            required
            maxlength="80"
            pattern="[a-zA-Z0-9][a-zA-Z0-9._@\-]{0,79}"
            title="以英文字母或数字开头，可包含点、下划线、@ 和连字符"
            autocomplete="off" /></label
        ><label class="field"><span>姓名</span><input v-model="form.displayName" required maxlength="160" /></label
        ><label class="field"
          ><span>初始密码</span
          ><input
            v-model="form.password"
            required
            minlength="12"
            maxlength="72"
            type="password"
            autocomplete="new-password" /></label
        ><label class="field"
          ><span>角色</span
          ><select v-model="form.role">
            <option v-for="role in ['VIEWER', 'DESIGNER', 'REVIEWER', 'ADMIN']" :key="role" :value="role">
              {{ roleLabel(role) }}
            </option>
          </select></label
        >
        <p v-if="failure" class="inline-error span-all" role="alert">{{ failure }}</p>
        <div class="dialog-actions span-all">
          <button class="button" type="button" @click="open = false">取消</button
          ><button class="button primary" :disabled="busy">保存</button>
        </div>
      </form></el-dialog
    >
    <el-dialog v-model="editOpen" title="编辑账号" class="workspace-dialog"
      ><form v-if="editing" class="form-grid" @submit.prevent="saveEdit">
        <label class="field"><span>姓名</span><input v-model="editing.displayName" required maxlength="160" /></label
        ><label class="field"
          ><span>角色</span
          ><select v-model="editing.role">
            <option v-for="role in ['VIEWER', 'DESIGNER', 'REVIEWER', 'ADMIN']" :key="role" :value="role">
              {{ roleLabel(role) }}
            </option>
          </select></label
        ><label class="field span-all"
          ><span>账号状态</span
          ><select v-model="editing.active">
            <option :value="undefined">保持原状态</option>
            <option :value="true">启用</option>
            <option :value="false">停用</option>
          </select></label
        >
        <p v-if="editError" class="inline-error span-all" role="alert">{{ editError }}</p>
        <div class="dialog-actions span-all">
          <button type="button" class="button" @click="editOpen = false">取消</button
          ><button class="button primary" :disabled="editBusy">保存</button>
        </div>
      </form></el-dialog
    >
  </template>
</template>
