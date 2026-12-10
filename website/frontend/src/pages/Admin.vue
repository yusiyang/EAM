<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { Plus, RefreshCw } from 'lucide-vue-next'
import { api, errorText, getList, user, type RecordRow, type User } from '../api'
import { roleLabel, time, useResource } from '../ui'
import Audit from '../Audit.vue'
import ResourceState from '../ResourceState.vue'
import Operations from '../Operations.vue'
import Status from '../Status.vue'
const tabs = [{ key: 'users', title: '账号与角色' }, { key: 'audit', title: '操作审计' }, { key: 'jobs', title: '发布任务' }, { key: 'config', title: '平台配置' }, { key: 'message', title: '消息模板' }]
const tab = ref('users'), loadUsers = useResource<User[]>([]), jobs = useResource<RecordRow[]>([]), open = ref(false), busy = ref(false), failure = ref('')
const admin = computed(() => user.value?.role === 'ADMIN')
const form = reactive({ username: '', displayName: '', password: '', role: 'VIEWER' })
const reload = () => tab.value === 'users' ? loadUsers.load(() => getList('/admin/users')) : tab.value === 'jobs' ? jobs.load(() => getList('/admin/jobs')) : undefined
watch([tab, admin], () => { if (admin.value) void reload() }, { immediate: true })
function create() { Object.assign(form, { username: '', displayName: '', password: '', role: 'VIEWER' }); failure.value = ''; open.value = true }
async function save() { busy.value = true; failure.value = ''; try { await api('/admin/users', { method: 'POST', body: form }); open.value = false; form.password = ''; await reload() } catch (error) { failure.value = errorText(error) } finally { busy.value = false } }
</script>

<template>
  <header class="page-heading"><div><h1>系统管理</h1><p>维护机构账号、审计记录和后台任务。</p></div><button v-if="admin && ['users','jobs'].includes(tab)" class="button" @click="reload"><RefreshCw :size="16" />刷新</button></header>
  <ResourceState v-if="!admin" error="系统管理仅供管理员访问。" />
  <template v-else><div class="tabs module-tabs" aria-label="系统管理"><button v-for="item in tabs" :key="item.key" :aria-pressed="tab === item.key" @click="tab = item.key">{{ item.title }}</button></div>
  <Audit v-if="tab === 'audit'" endpoint="/admin/audit" /><Operations v-else-if="tab === 'config'" collection="admin-config" /><Operations v-else-if="tab === 'message'" collection="admin-notifications" />
  <section v-else-if="tab === 'jobs'" class="panel"><div class="panel-heading"><h2>发布任务</h2></div><ResourceState :busy="jobs.busy.value" :error="jobs.error.value" :empty="!jobs.data.value.length" message="暂无发布任务" @retry="reload"><div class="table-scroll"><table><thead><tr><th>关联工单</th><th>状态</th><th>尝试次数</th><th>更新时间</th></tr></thead><tbody><tr v-for="job in jobs.data.value" :key="job.id"><td>{{ job.changeId || job.id }}</td><td><Status :value="job.status" /></td><td>{{ job.attempt || job.attempts || 0 }}</td><td>{{ time(job.updatedAt || job.createdAt) }}</td></tr></tbody></table></div></ResourceState></section>
  <section v-else class="panel"><div class="panel-heading"><h2>机构账号</h2><button class="button primary" @click="create"><Plus :size="16" />添加账号</button></div><ResourceState :busy="loadUsers.busy.value" :error="loadUsers.error.value" :empty="!loadUsers.data.value.length" message="暂无账号" @retry="reload"><div class="table-scroll"><table><thead><tr><th>姓名</th><th>用户名</th><th>角色</th><th>所属组织</th></tr></thead><tbody><tr v-for="account in loadUsers.data.value" :key="account.id"><td>{{ account.displayName }}</td><td>{{ account.username }}</td><td>{{ roleLabel(account.role) }}</td><td>{{ account.orgId }}</td></tr></tbody></table></div></ResourceState></section>
  <el-dialog v-model="open" title="添加机构账号" class="workspace-dialog"><form class="form-grid" @submit.prevent="save"><label class="field"><span>用户名</span><input v-model="form.username" required maxlength="64" autocomplete="off"></label><label class="field"><span>姓名</span><input v-model="form.displayName" required maxlength="80"></label><label class="field"><span>初始密码</span><input v-model="form.password" required minlength="12" maxlength="72" type="password" autocomplete="new-password"></label><label class="field"><span>角色</span><select v-model="form.role"><option v-for="role in ['VIEWER','DESIGNER','REVIEWER','AUDITOR','ADMIN']" :key="role" :value="role">{{ roleLabel(role) }}</option></select></label><p v-if="failure" class="inline-error span-all" role="alert">{{ failure }}</p><div class="dialog-actions span-all"><button class="button" type="button" @click="open = false">取消</button><button class="button primary" :disabled="busy">保存</button></div></form></el-dialog>
  </template>
</template>
