<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { Plus, RefreshCw } from 'lucide-vue-next'
import { api, errorText, getList, user, type RecordRow, type User } from '../api'
import { roleLabel, time, useResource } from '../ui'
import Audit from '../Audit.vue'
import ResourceState from '../ResourceState.vue'
import Operations from '../Operations.vue'
import Status from '../Status.vue'
const tabs = [{ key: 'users', title: '账号管理' }, { key: 'roles', title: '角色权限' }, { key: 'audit', title: '操作审计' }, { key: 'jobs', title: '发布任务' }, { key: 'files', title: '文件存储' }, { key: 'config', title: '平台配置' }, { key: 'message', title: '消息模板' }]
interface Attachment { id: string; fileName: string; sizeBytes: number; createdAt: string }
const files = ref<Attachment[]>([]), uploading = ref(false), fileMessage = ref('')
async function loadFiles() {
  try { files.value = await getList<Attachment>('/attachments') } catch { files.value = [] }
}
async function uploadFile(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  uploading.value = true; fileMessage.value = ''
  try {
    const body = new FormData(); body.append('file', file)
    const response = await fetch('/api/v1/attachments', { method: 'POST', headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session')}` }, body })
    if (!response.ok) throw new Error(`上传失败（${response.status}）`)
    fileMessage.value = '文件已上传。'; await loadFiles()
  } catch (failure) { fileMessage.value = failure instanceof Error ? failure.message : '上传失败。' } finally { uploading.value = false; (event.target as HTMLInputElement).value = '' }
}
async function downloadFile(id: string) {
  const response = await fetch(`/api/v1/attachments/${id}/download`, { headers: { Authorization: `Bearer ${sessionStorage.getItem('eam.session')}` } })
  if (!response.ok) return
  const blob = await response.blob(); const url = URL.createObjectURL(blob); const link = document.createElement('a'); link.href = url; link.download = ''; link.click(); URL.revokeObjectURL(url)
}
const roleMatrix = [
  { capability: '查看架构资产', ADMIN: true, DESIGNER: true, REVIEWER: true, VIEWER: true },
  { capability: '维护草稿与建模', ADMIN: true, DESIGNER: true, REVIEWER: false, VIEWER: false },
  { capability: '提交变更评审', ADMIN: true, DESIGNER: true, REVIEWER: false, VIEWER: false },
  { capability: '评审与审批', ADMIN: true, DESIGNER: false, REVIEWER: true, VIEWER: false },
  { capability: '发布基线与退役', ADMIN: true, DESIGNER: false, REVIEWER: true, VIEWER: false },
  { capability: '项目门禁推进', ADMIN: true, DESIGNER: true, REVIEWER: true, VIEWER: false },
  { capability: '平台配置与账号', ADMIN: true, DESIGNER: false, REVIEWER: false, VIEWER: false },
  { capability: '审计与导出', ADMIN: true, DESIGNER: false, REVIEWER: false, VIEWER: false },
]
const roleCounts = computed(() => Object.fromEntries(['ADMIN', 'DESIGNER', 'REVIEWER', 'VIEWER'].map(role => [role, loadUsers.data.value.filter(account => account.role === role).length])))
const tab = ref('users'), loadUsers = useResource<User[]>([]), jobs = useResource<RecordRow[]>([]), open = ref(false), busy = ref(false), failure = ref('')
const admin = computed(() => user.value?.role === 'ADMIN')
const form = reactive({ username: '', displayName: '', password: '', role: 'VIEWER' })
const reload = () => tab.value === 'users' ? loadUsers.load(() => getList('/admin/users')) : tab.value === 'jobs' ? jobs.load(() => getList('/admin/jobs')) : undefined
watch([tab, admin], () => { if (admin.value) { void reload(); if (tab.value === 'files') void loadFiles() } }, { immediate: true })
function create() { Object.assign(form, { username: '', displayName: '', password: '', role: 'VIEWER' }); failure.value = ''; open.value = true }
async function save() { busy.value = true; failure.value = ''; try { await api('/admin/users', { method: 'POST', body: form }); open.value = false; form.password = ''; await reload() } catch (error) { failure.value = errorText(error) } finally { busy.value = false } }
</script>

<template>
  <header class="page-heading"><div><h1>系统管理</h1><p>维护机构账号、审计记录和后台任务。</p></div><button v-if="admin && ['users','jobs'].includes(tab)" class="button" @click="reload"><RefreshCw :size="16" />刷新</button></header>
  <ResourceState v-if="!admin" error="系统管理仅供管理员访问。" />
  <template v-else><div class="tabs module-tabs" aria-label="系统管理"><button v-for="item in tabs" :key="item.key" :aria-pressed="tab === item.key" @click="tab = item.key">{{ item.title }}</button></div>
  <Audit v-if="tab === 'audit'" endpoint="/admin/audit" /><Operations v-else-if="tab === 'config'" collection="admin-config" /><Operations v-else-if="tab === 'message'" collection="admin-notifications" />
  <section v-else-if="tab === 'jobs'" class="panel"><div class="panel-heading"><h2>发布任务</h2></div><ResourceState :busy="jobs.busy.value" :error="jobs.error.value" :empty="!jobs.data.value.length" message="暂无发布任务" @retry="reload"><div class="table-scroll"><table><thead><tr><th>关联工单</th><th>状态</th><th>尝试次数</th><th>更新时间</th></tr></thead><tbody><tr v-for="job in jobs.data.value" :key="job.id"><td>{{ job.changeId || job.id }}</td><td><Status :value="job.status" /></td><td>{{ job.attempt || job.attempts || 0 }}</td><td>{{ time(job.updatedAt || job.createdAt) }}</td></tr></tbody></table></div></ResourceState></section>
  <section v-else-if="tab === 'files'" class="panel"><div class="panel-heading"><div><h2>文件存储</h2><p>架构图纸、方案文档与导出附件；上传后按机构与上传人授权访问。</p></div><label class="button primary">{{ uploading ? '上传中…' : '上传文件' }}<input type="file" accept=".pdf,.png,.jpg,.jpeg,.txt,.csv" aria-label="上传文件" :disabled="uploading" @change="uploadFile"></label></div><p v-if="fileMessage" class="padded" role="status">{{ fileMessage }}</p><div class="table-scroll"><table><thead><tr><th>文件名</th><th>大小</th><th>上传时间</th><th>操作</th></tr></thead><tbody><tr v-for="file in files" :key="file.id"><td>{{ file.fileName }}</td><td>{{ Math.ceil(file.sizeBytes / 1024) }} KB</td><td>{{ time(file.createdAt) }}</td><td><button class="link" @click="downloadFile(file.id)">下载</button></td></tr><tr v-if="!files.length"><td colspan="4" class="muted">暂无附件。</td></tr></tbody></table></div></section>
  <section v-else-if="tab === 'roles'" class="panel"><div class="panel-heading"><div><h2>角色权限矩阵</h2><p>平台按角色控制功能与数据范围，账号权限以服务端鉴权为准。</p></div></div><div class="table-scroll"><table><thead><tr><th>能力</th><th>系统管理员</th><th>架构建模人</th><th>评审人</th><th>查看者</th></tr></thead><tbody><tr v-for="row in roleMatrix" :key="row.capability"><td>{{ row.capability }}</td><td>{{ row.ADMIN ? '✓' : '—' }}</td><td>{{ row.DESIGNER ? '✓' : '—' }}</td><td>{{ row.REVIEWER ? '✓' : '—' }}</td><td>{{ row.VIEWER ? '✓' : '—' }}</td></tr></tbody></table></div><div class="role-summary"><span v-for="(count, role) in roleCounts" :key="role">{{ roleLabel(String(role)) }}：{{ count }} 人</span></div></section>
  <section v-else class="panel"><div class="panel-heading"><div><h2>机构账号</h2><p>当前机构：{{ user?.orgId }}</p></div><button class="button primary" @click="create"><Plus :size="16" />添加账号</button></div><ResourceState :busy="loadUsers.busy.value" :error="loadUsers.error.value" :empty="!loadUsers.data.value.length" message="暂无账号" @retry="reload"><div class="table-scroll"><table><thead><tr><th>姓名</th><th>用户名</th><th>角色</th><th>所属组织</th></tr></thead><tbody><tr v-for="account in loadUsers.data.value" :key="account.id"><td>{{ account.displayName }}</td><td>{{ account.username }}</td><td>{{ roleLabel(account.role) }}</td><td>{{ account.orgId }}</td></tr></tbody></table></div></ResourceState></section>
  <el-dialog v-model="open" title="添加机构账号" class="workspace-dialog"><form class="form-grid" @submit.prevent="save"><label class="field"><span>用户名</span><input v-model="form.username" required maxlength="64" autocomplete="off"></label><label class="field"><span>姓名</span><input v-model="form.displayName" required maxlength="80"></label><label class="field"><span>初始密码</span><input v-model="form.password" required minlength="12" maxlength="72" type="password" autocomplete="new-password"></label><label class="field"><span>角色</span><select v-model="form.role"><option v-for="role in ['VIEWER','DESIGNER','REVIEWER','AUDITOR','ADMIN']" :key="role" :value="role">{{ roleLabel(role) }}</option></select></label><p v-if="failure" class="inline-error span-all" role="alert">{{ failure }}</p><div class="dialog-actions span-all"><button class="button" type="button" @click="open = false">取消</button><button class="button primary" :disabled="busy">保存</button></div></form></el-dialog>
  </template>
</template>
