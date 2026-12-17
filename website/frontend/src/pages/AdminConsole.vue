<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { api, errorText, user, type User } from '../api'
import { time, roleLabel } from '../ui'
import { modules } from '../navigation'
import AdminAudit from './AdminAudit.vue'
const props = defineProps<{ tab: string }>()
const emit = defineEmits<{ create: []; edit: [account: User]; changed: [] }>()
type Fields = Record<string, string>
type Entry = { id: string; revision: number; fields: Fields; updated: string }
type Account = {
  id: string
  username: string
  display_name: string
  active: boolean
  role: string
  last_login: string
  created_at: string
}
type FileRow = {
  id: string
  file_name: string
  media_type: string
  sha256: string
  size_bytes: number
  created_at: string
  username: string
}
type Schedule = { task: string; minutes: number; enabled: boolean; next_run: string }
type Run = {
  id: string
  task: string
  started_at: string
  finished_at: string
  summary: string
  result: string
  artifact: string
}
type Message = {
  message_key: string
  username: string
  title: string
  urgent: boolean
  occurred_at: string
  read_at: string
}
type Page = Partial<
  Record<
    'department' | 'profile' | 'role' | 'grant' | 'config' | 'dictionary' | 'file' | 'template' | 'ticket',
    Entry[]
  >
> & {
  users?: Account[]
  files?: FileRow[]
  free?: number
  total?: number
  schedules?: Schedule[]
  runs?: Run[]
  messages?: Message[]
}
const page = ref<Page>({}),
  busy = ref(false),
  loaded = ref(false),
  error = ref(''),
  note = ref(''),
  dialog = ref(false),
  failure = ref('')
const selected = ref<string[]>([]),
  department = ref(''),
  search = ref(''),
  idleOnly = ref(false),
  detail = ref<Account>(),
  showUser = ref(false)
const fileType = ref(''),
  since = ref(''),
  until = ref(''),
  category = ref('通用设置'),
  jobFilter = ref('')
const entry = (list: Entry[] | undefined, id: string) => list?.find((e) => e.id === id)
const setting = (id: string, fallback = '') => entry(page.value.config, id)?.fields.value || fallback
const profile = (id: string) => entry(page.value.profile, id)?.fields
const grant = (id: string) => entry(page.value.grant, id)?.fields
const departments = computed(() => {
  const rows: { item: Entry; depth: number }[] = []
  function visit(parent: string, depth: number) {
    for (const item of page.value.department || [])
      if (item.fields.parent === parent) {
        rows.push({ item, depth })
        visit(item.id, depth + 1)
      }
  }
  visit('', 0)
  return rows
})
const idle = (u: Account) =>
  Date.now() - Date.parse(u.last_login || u.created_at) >= Number(setting('idle', '90')) * 86400000
const users = computed(() =>
  (page.value.users || []).filter(
    (u) =>
      (!department.value || (profile(u.id)?.department || '-') === department.value) &&
      (!idleOnly.value || (u.active && idle(u))) &&
      `${u.username} ${u.display_name}`.toLowerCase().includes(search.value.toLowerCase()),
  ),
)
const size = (n: number) =>
  n >= 1073741824
    ? `${(n / 1073741824).toFixed(2)} GiB`
    : n >= 1048576
      ? `${(n / 1048576).toFixed(2)} MiB`
      : `${Math.ceil(n / 1024)} KiB`
const files = computed(() =>
  (page.value.files || []).filter((f) => {
    const date = new Date(f.created_at).toLocaleDateString('sv-SE')
    return (
      (!fileType.value || f.media_type === fileType.value) &&
      (!since.value || date >= since.value) &&
      (!until.value || date <= until.value) &&
      f.file_name.includes(search.value)
    )
  }),
)
const tasks: Fields = {
  quality: '资产必填项合规扫描与完整率',
  baseline: '当前基线资产快照',
  overdue: '变更审批超时预警',
  idle: '闲置账号预警',
  health: '附件完整性巡检',
  cleanup: '过期临时附件清理',
  archive: '审计日志全量归档',
  backup: '数据库全量备份',
}
const runs = computed(() =>
  (page.value.runs || []).filter((r) =>
    props.tab === 'backup' ? r.task === 'backup' : !jobFilter.value || r.task === jobFilter.value,
  ),
)
const schedule = (task: string) => page.value.schedules?.find((s) => s.task === task)
const parameters = [
  ['通用设置', 'risk', '风险等级', '风险等级名称，按严重程度排列'],
  ['通用设置', 'reminder', '合规提醒', '提前提醒天数'],
  ['通用设置', 'format', '导出格式', '报表首选格式'],
  ['通用设置', 'baseline', '基线归档', '归档周期（天）'],
  ['通用设置', 'inventory', '盘点提醒', '提醒周期（天）'],
  ['通用设置', 'idle', '闲置账号', '未记录登录的预警天数', '90'],
  ['工单配置', 'approval', '审批超时', '变更提交后待审预警时长（小时）', '48'],
  ['文件管理', 'upload', '附件上传', '机构上限（1–5 MiB）', '5'],
  ['文件管理', 'watermark', '默认水印', '水印文字'],
  ['文件管理', 'expiry', '临时文件', '标记后的有效天数，需开启清理任务', '30'],
  ['文件管理', 'retention', '归档保留', '成功生成同类归档后清理超过保留天数的包', '30'],
  ['通知设置', 'channel', '通知渠道', '当前已接入站内收件箱', '站内消息'],
]
const kinds: Fields = {
  department: '部门',
  profile: '岗位与联系方式',
  role: '业务角色',
  grant: '分配业务角色',
  config: '参数',
  dictionary: '字典项',
  ticket: '运维故障工单',
  template: '消息模板',
  reset: '重置密码',
  batchRole: '批量修改系统角色',
  schedule: '调度策略',
  send: '发送站内消息',
}
const labels: Fields = {
  name: '名称',
  parent: '上级部门',
  state: '状态',
  department: '所属部门',
  post: '岗位',
  contact: '联系方式',
  domain: '分管业务域',
  quiet: '消息偏好',
  menus: '菜单资源',
  buttons: '功能按钮',
  domains: '资产域',
  scope: '数据访问范围',
  role: '角色',
  until: '有效期至（留空长期）',
  value: '参数值',
  group: '字典分类',
  problem: '故障现象',
  cause: '原因',
  steps: '处置步骤',
  result: '解决结果',
  content: '通知文案',
  priority: '优先级',
  password: '新密码（至少 12 字符）',
  minutes: '执行周期（15–525600 分钟）',
  enabled: '自动执行',
}
const defaults: Record<string, Fields> = {
  department: { name: '', parent: '', state: '启用' },
  profile: { department: '', post: '', contact: '', domain: '', quiet: '正常' },
  role: { name: '', menus: '', buttons: '', domains: '', scope: '本人' },
  grant: { role: '', until: '' },
  dictionary: { group: '', name: '', value: '', state: '启用' },
  ticket: { name: '', problem: '', state: '待处理', cause: '', steps: '', result: '' },
  template: { name: '', content: '', priority: '普通' },
  reset: { password: '' },
  batchRole: { role: 'VIEWER' },
  send: {},
}
const choices: Record<string, string[]> = {
  quiet: ['正常', '仅紧急'],
  scope: ['本人', '本部门', '本机构'],
  priority: ['普通', '紧急'],
  enabled: ['开启', '关闭'],
}
const checks: Record<string, { key: string; label: string }[]> = {
  menus: [...modules.map((m) => ({ key: m.key, label: m.label })), { key: 'files', label: '附件资源' }],
  buttons: ['查看', '上传', '下载'].map((key) => ({ key, label: key })),
  domains: ['BUSINESS', 'APPLICATION', 'DATA', 'TECHNOLOGY', 'INTEGRATION'].map((key, i) => ({
    key,
    label: ['业务', '应用', '数据', '技术', '集成'][i],
  })),
}
const kind = ref(''),
  id = ref(''),
  revision = ref(0),
  fields = ref<Fields>({}),
  targets = ref<string[]>([]),
  caption = ref('')
function edit(type: string, item?: Entry, key = '', initial?: Fields, title = '') {
  kind.value = type
  id.value = item?.id || key
  revision.value = item?.revision || 0
  fields.value = { ...(item?.fields || initial || defaults[type]) }
  caption.value = title || kinds[type]
  targets.value = [...selected.value]
  failure.value = ''
  dialog.value = true
}
function check(key: string, value: string) {
  const values = new Set(fields.value[key].split(',').filter(Boolean))
  if (values.has(value)) values.delete(value)
  else values.add(value)
  fields.value[key] = [...values].join(',')
}
function configure(task: string) {
  const s = schedule(task)
  edit(
    'schedule',
    undefined,
    task,
    { minutes: String(s?.minutes || 1440), enabled: s?.enabled ? '开启' : '关闭' },
    tasks[task] + ' · 调度策略',
  )
}
async function load() {
  error.value = ''
  busy.value = true
  try {
    page.value = await api(`/admin/manage/${props.tab}`)
    loaded.value = true
    selected.value = []
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
onMounted(load)
async function command(action: string, payload: object, prompt: string) {
  if (busy.value || !window.confirm(prompt)) return
  busy.value = true
  failure.value = ''
  error.value = ''
  note.value = ''
  try {
    const result = await api<{ sent?: number; result?: string; summary?: string }>(`/admin/manage/${action}`, {
      method: 'POST',
      body: { ...payload, confirm: action },
      timeout: action === 'run' ? 660000 : 90000,
    })
    note.value =
      result.sent != null
        ? `已投递 ${result.sent} 条，其余收件人已开启免打扰。`
        : result.summary
          ? `${result.result} · ${result.summary}`
          : '操作已完成。'
    dialog.value = false
    showUser.value = false
    fields.value = {}
    await load()
    emit('changed')
    return true
  } catch (e) {
    if (dialog.value) failure.value = errorText(e)
    else error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
function save() {
  const f = { ...fields.value },
    type = kind.value
  if (f.until) f.until = new Date(f.until).toISOString()
  const data =
    type === 'schedule'
      ? { task: id.value, minutes: Number(f.minutes), enabled: f.enabled === '开启' }
      : { id: id.value, revision: revision.value, fields: f, ids: targets.value }
  const warning =
    type === 'schedule' && id.value === 'cleanup'
      ? '启用后会删除到期临时文件。'
      : type === 'schedule' && id.value === 'backup'
        ? '会在服务器保存含认证数据的整库备份。'
        : ''
  void command(
    type,
    data,
    `确认${caption.value}${['send', 'batchRole', 'grant', 'reset'].includes(type) ? `（${targets.value.length} 人）` : ''}？${warning}`,
  )
}
function download(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
async function exportUsers() {
  const rows = users.value.map((u) => ({
    username: u.username,
    displayName: u.display_name,
    role: u.role,
    active: u.active,
    ...profile(u.id),
  }))
  if (await command('export', {}, `确认导出 ${rows.length} 条账号和岗位资料？不含密码。`))
    download(new Blob([JSON.stringify(rows, null, 2)], { type: 'application/json' }), 'accounts.json')
}
async function importUsers(event: Event) {
  const input = event.target as HTMLInputElement,
    file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    if (file.size > 256000) throw Error('文件过大')
    const users = JSON.parse(await file.text())
    if (!Array.isArray(users) || !users.length || users.length > 50) throw Error('请使用包含 1–50 个账号的 JSON 数组')
    await command('import', { users }, `确认导入 ${users.length} 个账号？请核对角色并安全处理初始密码。`)
  } catch (e) {
    error.value = errorText(e)
  }
}
async function upload(event: Event) {
  const input = event.target as HTMLInputElement,
    file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (file.size > Number(setting('upload', '5')) * 1048576) {
    error.value = '文件超过机构大小限制。'
    return
  }
  if (!window.confirm(`确认已核实文件密级，允许上传 ${file.name} 至本机构？`)) return
  busy.value = true
  try {
    const body = new FormData()
    body.append('file', file)
    const res = await fetch('/api/v1/attachments', {
      method: 'POST',
      body,
      headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session')}`, 'X-EAM-Page': '/admin?tab=files' },
    })
    if (!res.ok) throw Error(`上传失败（${res.status}），请检查格式及内容。`)
    await load()
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
async function fetchFile(key: string, name: string, archive = false) {
  if (!window.confirm(`确认下载 ${name} 并妥善保存？`)) return
  busy.value = true
  try {
    const result = await api<{ blob: Blob }>(
      archive ? '/admin/manage/download' : `/attachments/${encodeURIComponent(key)}/download`,
      { file: true, timeout: 180000, ...(archive ? { method: 'POST', body: { id: key, confirm: 'download' } } : {}) },
    )
    download(result.blob, name)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}
function mark(f: FileRow, state: string) {
  void command(
    'file',
    { id: f.id, revision: entry(page.value.file, f.id)?.revision || 0, fields: { state } },
    `确认将 ${f.file_name} 标记为${state}？${state === '临时' ? '到期后可被定时清理。' : ''}`,
  )
}
function run(task: string) {
  void command(
    'run',
    { task },
    `立即执行${tasks[task]}？${task === 'cleanup' ? '将永久删除已到期的临时附件。' : task === 'backup' ? '整库备份含认证数据。' : ''}`,
  )
}
</script>
<template>
  <div class="admin-tools">
    <p v-if="error" class="inline-error" role="alert">
      {{ error }} <button class="link" @click="load">重新加载</button>
    </p>
    <p v-if="note" role="status">{{ note }}</p>
    <p v-if="busy" role="status">正在处理…</p>
    <template v-if="loaded">
      <div v-if="tab === 'users'" class="org">
        <aside class="panel padded">
          <h2>组织机构</h2>
          <button
            class="tree"
            :class="{ active: department === '' }"
            @click="
              department = '';
              selected = []
            "
          >
            全部账号
          </button>
          <button
            v-for="{ item, depth } in departments"
            :key="item.id"
            class="tree"
            :style="{ paddingLeft: 10 + depth * 16 + 'px' }"
            :class="{ active: department === item.id }"
            @click="
              department = item.id;
              selected = []
            "
          >
            {{ item.fields.name }}{{ item.fields.state === '停用' ? '（停用）' : '' }}
          </button>
          <button
            class="tree"
            :class="{ active: department === '-' }"
            @click="
              department = '-';
              selected = []
            "
          >
            未分配部门
          </button>
          <div class="button-row">
            <button
              class="button"
              @click="
                edit('department', undefined, '', {
                  ...defaults.department,
                  parent: department === '-' ? '' : department,
                })
              "
            >
              新增部门</button
            ><button
              v-if="entry(page.department, department)"
              class="link"
              @click="edit('department', entry(page.department, department))"
            >
              编辑 / 调整
            </button>
          </div>
        </aside>
        <section class="panel">
          <div class="panel-heading">
            <h2>机构账号 · {{ users.length }}</h2>
            <div class="button-row">
              <button class="button" @click="exportUsers">导出</button
              ><label class="button">批量导入<input hidden type="file" accept=".json" @change="importUsers" /></label
              ><button class="button primary" @click="emit('create')">添加账号</button>
            </div>
          </div>
          <div class="padded">
            <details>
              <summary>导入格式与闲置说明</summary>
              JSON 数组，每项含 username、displayName、role、password，最多 50 人，初始密码至少 12
              字符。闲置按已记录的最近登录或创建时间估算，历史未采集的登录无法补录。
            </details>
          </div>
          <div class="button-row padded">
            <input v-model="search" placeholder="姓名或用户名" @input="selected = []" /><label
              ><input v-model="idleOnly" type="checkbox" @change="selected = []" />{{
                setting('idle', '90')
              }}
              天无登录记录</label
            ><button class="button" :disabled="!selected.length" @click="edit('batchRole')">
              批量调岗（{{ selected.length }}）</button
            ><button
              class="button"
              :disabled="!selected.length"
              @click="
                command('freeze', { ids: selected, fields: {} }, `确认冻结选中 ${selected.length} 人并撤销会话？`)
              "
            >
              批量冻结
            </button>
          </div>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>选择</th>
                  <th>姓名 / 账号</th>
                  <th>部门 / 岗位</th>
                  <th>角色 / 状态</th>
                  <th>最后登录</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="u in users" :key="u.id">
                  <td>
                    <input
                      v-model="selected"
                      type="checkbox"
                      :aria-label="u.username"
                      :value="u.id"
                      :disabled="u.id === user?.id"
                    />
                  </td>
                  <td>
                    <button
                      class="link"
                      @click="
                        detail = u;
                        showUser = true
                      "
                    >
                      {{ u.display_name }}</button
                    ><br />{{ u.username }}
                  </td>
                  <td>
                    {{ entry(page.department, profile(u.id)?.department || '')?.fields.name || '未分配' }} /
                    {{ profile(u.id)?.post || '—' }}
                  </td>
                  <td>{{ roleLabel(u.role) }} · {{ u.active ? '启用' : '冻结或销户' }}</td>
                  <td>
                    {{ u.last_login ? time(u.last_login) : '无记录' }}<br /><strong v-if="u.active && idle(u)"
                      >闲置预警</strong
                    >
                  </td>
                  <td>
                    <div class="button-row">
                      <button
                        class="link"
                        @click="emit('edit', { ...u, displayName: u.display_name, orgId: user!.orgId })"
                      >
                        编辑</button
                      ><button
                        class="link"
                        @click="
                          edit('profile', entry(page.profile, u.id), u.id, undefined, u.display_name + ' · 岗位资料')
                        "
                      >
                        岗位</button
                      ><button
                        v-if="u.id !== user?.id"
                        class="link"
                        @click="
                          command(
                            u.active ? 'freeze' : 'enable',
                            { ids: [u.id], fields: {} },
                            `确认${u.active ? '冻结' : '启用'} ${u.username}？`,
                          )
                        "
                      >
                        {{ u.active ? '冻结' : '启用' }}</button
                      ><button
                        v-if="u.id !== user?.id"
                        class="link"
                        @click="
                          edit('reset', undefined, '', undefined, u.username + ' · 重置密码');
                          targets = [u.id]
                        "
                      >
                        重置密码</button
                      ><button
                        v-if="u.id !== user?.id"
                        class="link"
                        @click="
                          command(
                            'close',
                            { ids: [u.id], fields: {} },
                            `确认离职销户 ${u.username}？将停用、撤销会话、随机重置密码并降为查看者，保留审计关联。`,
                          )
                        "
                      >
                        销户
                      </button>
                    </div>
                  </td>
                </tr>
                <tr v-if="!users.length">
                  <td colspan="6">暂无匹配账号</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
        <el-dialog v-model="showUser" class="workspace-dialog" title="账号详情" destroy-on-close
          ><template v-if="detail"
            ><h2>{{ detail.display_name }} · {{ detail.username }}</h2>
            <p>
              {{ roleLabel(detail.role) }} /
              {{ entry(page.role, grant(detail.id)?.role || '')?.fields.name || '未分配业务角色' }}
            </p>
            <p>
              岗位 {{ profile(detail.id)?.post || '—' }} · 联系方式 {{ profile(detail.id)?.contact || '—' }} · 业务域
              {{ profile(detail.id)?.domain || '—' }}
            </p>
            <AdminAudit :actor="detail.id" /></template
        ></el-dialog>
      </div>
      <section v-if="tab === 'roles'" class="panel">
        <div class="panel-heading">
          <h2>业务角色与资源范围</h2>
          <button class="button primary" @click="edit('role')">新增角色</button>
        </div>
        <p class="padded">
          附件菜单及按钮作为现有权限的附加限制，到期后拒绝访问，解除分配可恢复基础权限。其他菜单、业务域与范围用于授权登记，尚未接入业务接口。
        </p>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>角色</th>
                <th>菜单</th>
                <th>按钮</th>
                <th>数据范围</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in page.role" :key="r.id">
                <td>{{ r.fields.name }}</td>
                <td>
                  {{
                    checks.menus
                      .filter((m) => r.fields.menus.split(',').includes(m.key))
                      .map((m) => m.label)
                      .join('、')
                  }}
                </td>
                <td>{{ r.fields.buttons }}</td>
                <td>{{ r.fields.scope }} · {{ r.fields.domains }}</td>
                <td>
                  <button class="link" @click="edit('role', r)">编辑</button>
                  <button
                    class="link"
                    @click="edit('role', undefined, '', { ...r.fields, name: r.fields.name + ' 副本' })"
                  >
                    复制
                  </button>
                </td>
              </tr>
              <tr v-if="!page.role?.length">
                <td colspan="5">尚未配置业务角色</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
      <section v-if="tab === 'roles' || tab === 'message'" class="panel">
        <div class="panel-heading">
          <h2>{{ tab === 'roles' ? '账号授权' : '选择收件人' }} · 已选 {{ selected.length }}</h2>
          <button v-if="tab === 'roles'" class="button primary" :disabled="!selected.length" @click="edit('grant')">
            批量授权 / 解除
          </button>
        </div>
        <div class="people padded">
          <label v-for="u in page.users" :key="u.id"
            ><input
              v-model="selected"
              type="checkbox"
              :value="u.id"
              :disabled="tab === 'roles' ? u.role === 'ADMIN' : !u.active"
            />
            {{ u.display_name }} ({{ u.username }}) ·
            {{
              tab === 'roles'
                ? entry(page.role, grant(u.id)?.role || '')?.fields.name || roleLabel(u.role)
                : profile(u.id)?.quiet || '正常'
            }}
            <span v-if="tab === 'roles' && grant(u.id)?.until">至 {{ time(grant(u.id)?.until) }}</span></label
          >
        </div>
      </section>
      <section v-if="tab === 'config'" class="panel">
        <div class="button-row padded">
          <button
            v-for="c in ['通用设置', '工单配置', '文件管理', '通知设置', '数据字典']"
            :key="c"
            class="button"
            :class="{ primary: category === c }"
            @click="category = c"
          >
            {{ c }}
          </button>
        </div>
        <div v-if="category !== '数据字典'" class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>配置项</th>
                <th>说明</th>
                <th>当前值</th>
                <th>应用状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in parameters.filter((p) => p[0] === category)" :key="p[1]">
                <td>{{ p[2] }}</td>
                <td>{{ p[3] }}</td>
                <td>{{ setting(p[1], p[4]) || '未设置' }}</td>
                <td>{{ p[4] ? '已接入' : '登记，待业务接入' }}</td>
                <td>
                  <button
                    class="link"
                    @click="edit('config', entry(page.config, p[1]), p[1], { value: p[4] || '' }, p[2] + ' · ' + p[3])"
                  >
                    修改
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
      <section v-if="tab === 'files'" class="panel">
        <div class="panel-heading">
          <h2>存储用量</h2>
          <label class="button primary"
            >上传文件<input hidden type="file" accept=".pdf,.png,.jpg,.jpeg,.txt,.csv" @change="upload"
          /></label>
        </div>
        <div class="padded">
          <template v-if="page.total && page.free != null"
            ><progress :value="page.total - page.free" :max="page.total" /> 磁盘可用 {{ size(page.free) }} /
            {{ size(page.total) }} · </template
          >本机构 {{ page.files?.length }} 个附件，合计
          {{ size(page.files?.reduce((s, f) => s + f.size_bytes, 0) || 0) }}。单文件上限
          {{ setting('upload', '5') }} MiB，临时文件标记 {{ setting('expiry', '30') }} 天后可清理。
        </div>
        <div class="button-row padded">
          <input v-model="search" placeholder="文件名" /><select v-model="fileType" aria-label="文件类型">
            <option value="">所有类型</option>
            <option v-for="t in new Set(page.files?.map((f) => f.media_type))" :key="t">{{ t }}</option></select
          ><input v-model="since" type="date" aria-label="上传起日" />至<input
            v-model="until"
            type="date"
            aria-label="上传止日"
          /><button
            class="button"
            :disabled="!selected.length"
            @click="
              command(
                'clean',
                { ids: selected },
                `确认永久清理已选 ${selected.length} 个废弃文件？请先核对引用，操作不可撤销。`,
              )
            "
          >
            清理废弃（{{ selected.length }}）
          </button>
        </div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>选择</th>
                <th>文件 / 存储键</th>
                <th>上传人 / 时间</th>
                <th>大小</th>
                <th>分类</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="f in files" :key="f.id">
                <td>
                  <input
                    v-model="selected"
                    :value="f.id"
                    :aria-label="f.file_name"
                    type="checkbox"
                    :disabled="entry(page.file, f.id)?.fields.state !== '废弃'"
                  />
                </td>
                <td>
                  {{ f.file_name }}
                  <strong v-if="(page.files || []).some((x) => x.id !== f.id && x.sha256 === f.sha256)">内容重复</strong
                  ><br /><small>附件根目录 / {{ f.id }}</small>
                </td>
                <td>{{ f.username }}<br />{{ time(f.created_at) }}</td>
                <td>{{ size(f.size_bytes) }}</td>
                <td>{{ entry(page.file, f.id)?.fields.state || '保留' }}</td>
                <td>
                  <div class="button-row">
                    <button class="link" @click="fetchFile(f.id, f.file_name)">下载</button
                    ><button
                      v-for="state in ['保留', '临时', '废弃']"
                      :key="state"
                      class="link"
                      @click="mark(f, state)"
                    >
                      {{ state }}
                    </button>
                  </div>
                </td>
              </tr>
              <tr v-if="!files.length">
                <td colspan="6">暂无匹配附件</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
      <section v-if="tab === 'backup' || tab === 'jobs'" class="panel">
        <div class="panel-heading">
          <h2>{{ tab === 'jobs' ? '内置任务调度' : '备份策略与记录' }}</h2>
          <button class="button" @click="load">刷新记录</button>
        </div>
        <p class="padded">
          自动执行依赖服务端调度器及策略创建人的有效管理员权限。备份使用 PostgreSQL 全量包，归档保留
          {{ setting('retention', '30') }} 天，恢复请提交运维工单。
        </p>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>任务</th>
                <th>执行周期</th>
                <th>下次执行</th>
                <th>最近执行</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="task in tab === 'backup' ? ['backup'] : Object.keys(tasks)" :key="task">
                <td>{{ tasks[task] }}</td>
                <td>{{ schedule(task)?.enabled ? `每 ${schedule(task)?.minutes} 分钟` : '关闭' }}</td>
                <td>{{ schedule(task)?.enabled ? time(schedule(task)?.next_run) : '—' }}</td>
                <td>
                  {{ time(page.runs?.find((r) => r.task === task)?.started_at) }}
                  {{ page.runs?.find((r) => r.task === task)?.result }}
                </td>
                <td>
                  <div class="button-row">
                    <button class="link" @click="configure(task)">调整策略</button
                    ><button class="link" :disabled="busy" @click="run(task)">立即执行</button
                    ><button v-if="tab === 'jobs'" class="link" @click="jobFilter = task">历史</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="panel-heading">
          <h2>执行日志 · {{ tasks[jobFilter] || '最近记录' }}</h2>
          <button v-if="jobFilter" class="link" @click="jobFilter = ''">全部</button>
        </div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>任务</th>
                <th>开始 / 结束</th>
                <th>状态</th>
                <th>结果与异常</th>
                <th>归档</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in runs" :key="r.id">
                <td>{{ tasks[r.task] }}</td>
                <td>{{ time(r.started_at) }}<br />{{ time(r.finished_at) }}</td>
                <td>{{ r.result }}</td>
                <td class="wrap">{{ r.summary }}</td>
                <td>
                  <button v-if="r.artifact" class="link" @click="fetchFile(r.id, r.artifact, true)">下载包</button>
                </td>
              </tr>
              <tr v-if="!runs.length">
                <td colspan="5">暂无运行记录</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
      <template v-for="type in ['dictionary', 'ticket', 'template'] as const" :key="type"
        ><section
          v-if="
            (type === 'dictionary' && tab === 'config' && category === '数据字典') ||
            (type === 'ticket' && tab === 'backup') ||
            (type === 'template' && tab === 'message')
          "
          class="panel"
        >
          <div class="panel-heading">
            <h2>{{ kinds[type] }}{{ type === 'ticket' ? '与处置知识库' : '' }}</h2>
            <div class="button-row">
              <input v-model="search" placeholder="检索内容" /><button class="button primary" @click="edit(type)">
                新增{{ kinds[type] }}
              </button>
            </div>
          </div>
          <div class="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>名称</th>
                  <th>内容</th>
                  <th>更新时间</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="item in page[type]?.filter((i) => Object.values(i.fields).join(' ').includes(search))"
                  :key="item.id"
                >
                  <td>{{ item.fields.name }}</td>
                  <td class="wrap">
                    <template v-for="(v, k) in item.fields" :key="k"
                      ><div v-if="k !== 'name' && v">{{ labels[k] }} · {{ v }}</div></template
                    >
                  </td>
                  <td>{{ time(item.updated) }}</td>
                  <td>
                    <button v-if="item.fields.state !== '已办结'" class="link" @click="edit(type, item)">编辑</button>
                    <button
                      v-if="type === 'template'"
                      class="link"
                      :disabled="!selected.length"
                      @click="
                        command(
                          'send',
                          { id: item.id, revision: item.revision, ids: selected, fields: {} },
                          `确认向选中的 ${selected.length} 人发送站内消息「${item.fields.name}」？`,
                        )
                      "
                    >
                      发送
                    </button>
                  </td>
                </tr>
                <tr v-if="!page[type]?.length">
                  <td colspan="4">暂无记录</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section></template
      >
      <section v-if="tab === 'message'" class="panel">
        <div class="panel-heading">
          <h2>站内投递与已读状态</h2>
          <button class="button" @click="load">刷新</button>
        </div>
        <div class="table-scroll">
          <table>
            <thead>
              <tr>
                <th>接收账号</th>
                <th>消息</th>
                <th>优先级</th>
                <th>发送时间</th>
                <th>回执</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="m in page.messages" :key="m.message_key">
                <td>{{ m.username }}</td>
                <td class="wrap">{{ m.title }}</td>
                <td>{{ m.urgent ? '紧急' : '普通' }}</td>
                <td>{{ time(m.occurred_at) }}</td>
                <td>{{ m.read_at ? time(m.read_at) + ' 已读' : '未读' }}</td>
              </tr>
              <tr v-if="!page.messages?.length">
                <td colspan="5">暂无站内投递记录</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
    <el-dialog v-model="dialog" class="workspace-dialog" :title="caption" destroy-on-close @closed="fields = {}"
      ><form class="form-grid" @submit.prevent="save">
        <div
          v-for="(_, key) in fields"
          :key="key"
          class="field"
          :class="{ 'span-all': checks[key] || ['steps', 'result', 'content', 'problem'].includes(key) }"
        >
          <label :for="'manage-' + key">{{ labels[key] }}</label>
          <div v-if="checks[key]" class="button-row">
            <label v-for="option in checks[key]" :key="option.key"
              ><input
                type="checkbox"
                :checked="fields[key].split(',').includes(option.key)"
                @change="check(key, option.key)"
              />{{ option.label }}</label
            >
          </div>
          <select v-else-if="key === 'department' || key === 'parent'" :id="'manage-' + key" v-model="fields[key]">
            <option value="">{{ key === 'parent' ? '顶级部门' : '未分配' }}</option>
            <option
              v-for="d in departments.filter((d) => d.item.id !== id && d.item.fields.state === '启用')"
              :key="d.item.id"
              :value="d.item.id"
            >
              {{ '—'.repeat(d.depth) + d.item.fields.name }}
            </option>
          </select>
          <select v-else-if="key === 'role' && kind === 'grant'" :id="'manage-' + key" v-model="fields[key]">
            <option value="">解除业务角色限制</option>
            <option v-for="r in page.role" :key="r.id" :value="r.id">{{ r.fields.name }}</option>
          </select>
          <select v-else-if="key === 'role'" :id="'manage-' + key" v-model="fields[key]">
            <option v-for="r in ['ADMIN', 'DESIGNER', 'REVIEWER', 'VIEWER']" :key="r" :value="r">
              {{ roleLabel(r) }}
            </option>
          </select>
          <select v-else-if="key === 'state'" :id="'manage-' + key" v-model="fields[key]">
            <option
              v-for="s in kind !== 'ticket'
                ? ['启用', '停用']
                : !revision
                  ? ['待处理']
                  : entry(page.ticket, id)?.fields.state === '待处理'
                    ? ['待处理', '处置中']
                    : ['处置中', '已办结']"
              :key="s"
            >
              {{ s }}
            </option>
          </select>
          <select v-else-if="choices[key]" :id="'manage-' + key" v-model="fields[key]">
            <option v-for="s in choices[key]" :key="s">{{ s }}</option>
          </select>
          <textarea
            v-else-if="['steps', 'result', 'problem', 'content', 'cause'].includes(key)"
            :id="'manage-' + key"
            v-model="fields[key]"
            maxlength="2000"
            :required="key === 'problem' || key === 'content' || fields.state === '已办结'"
          />
          <input
            v-else
            :id="'manage-' + key"
            v-model="fields[key]"
            :type="
              key === 'password'
                ? 'password'
                : key === 'until'
                  ? 'datetime-local'
                  : key === 'minutes'
                    ? 'number'
                    : 'text'
            "
            :required="['name', 'value', 'password', 'minutes', 'group'].includes(key)"
            maxlength="2000"
            autocomplete="off"
          />
        </div>
        <p v-if="failure" role="alert" class="inline-error span-all">{{ failure }}</p>
        <div class="dialog-actions span-all">
          <button type="button" class="button" @click="dialog = false">取消</button
          ><button class="button primary" :disabled="busy">保存</button>
        </div>
      </form></el-dialog
    >
  </div>
</template>
<style scoped>
.admin-tools {
  display: grid;
  gap: 16px;
  min-width: 0;
  margin-bottom: 16px;
  grid-template-columns: minmax(0, 1fr);
}
.org {
  display: grid;
  grid-template-columns: minmax(180px, 21%) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}
.panel {
  min-width: 0;
}
.tree {
  display: block;
  text-align: left;
  width: 100%;
  padding: 9px;
  background: none;
  border: none;
  border-radius: 5px;
  cursor: pointer;
  margin: 4px 0;
  overflow-wrap: anywhere;
}
.tree.active,
.tree:hover {
  background: #fff1ef;
  color: #ac191e;
}
.button-row,
.panel-heading {
  flex-wrap: wrap;
}
.people {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
  max-height: 260px;
  overflow: auto;
}
.button-row input:not([type='checkbox']),
.button-row select {
  border: 1px solid #dadce0;
  border-radius: 5px;
  padding: 7px;
  max-width: 100%;
}
.field input[type='checkbox'] {
  width: auto;
  height: auto;
}
.wrap {
  white-space: normal;
  overflow-wrap: anywhere;
  max-width: 44rem;
  min-width: 14rem;
}
summary {
  cursor: pointer;
}
progress {
  accent-color: #b51f25;
}
strong {
  color: #b51f25;
}
@media (max-width: 880px) {
  .org {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
