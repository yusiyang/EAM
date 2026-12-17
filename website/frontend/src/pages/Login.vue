<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowDown, ArrowRight, Eye, EyeOff, LockKeyhole, Network, ShieldCheck, UserRound } from 'lucide-vue-next'
import logo from '../cnpc.png?inline'
import { errorText, login } from '../api'

const router = useRouter()
const route = useRoute()
const username = ref('')
const password = ref('')
const reveal = ref(false)
const busy = ref(false)
const error = ref('')
const message = computed(() => error.value || (typeof route.query.error === 'string' ? route.query.error : ''))
async function signIn() {
  if (busy.value) return
  if (!username.value.trim() || !password.value) { error.value = '请输入用户名和密码。'; return }
  busy.value = true
  error.value = ''
  try {
    await login(username.value.trim(), password.value)
    const redirect = route.query.redirect
    const target = typeof redirect === 'string' && /^\/(?![\/\\])/.test(redirect) ? router.resolve(redirect) : null
    await router.replace(target && target.path !== '/login' ? target.fullPath : '/workbench')
  } catch (failure) { error.value = errorText(failure) }
  finally { busy.value = false }
}
</script>

<template>
  <main class="login-page">
    <section class="login-identity" aria-labelledby="login-platform">
      <div class="login-brand"><img class="brand-mark" :src="logo" alt="中国石油"><strong>中油财务公司</strong></div>
      <div class="login-story">
        <h1 id="login-platform">企业架构资产管控平台</h1>
        <p>统一管理业务与 IT 架构资产，追踪建模、评审与发布。</p>
        <ol class="login-flow" aria-label="架构资产治理流程">
          <li><Network :size="21" /><span>架构建模</span></li><ArrowDown :size="15" aria-hidden="true" />
          <li><ShieldCheck :size="21" /><span>变更评审</span></li><ArrowDown :size="15" aria-hidden="true" />
          <li><Layers3 :size="21" /><span>基线发布</span></li>
        </ol>
      </div>
    </section>
    <section class="login-form-area" aria-labelledby="login-title">
      <form class="login-form" @submit.prevent="signIn">
        <h2 id="login-title">登录工作台</h2><p>使用你的工作账号访问架构资产。</p>
        <div v-if="message" class="feedback danger" role="alert">{{ message }}</div>
        <label for="username">用户名</label><div class="login-input"><UserRound :size="17" /><input id="username" v-model="username" name="username" autocomplete="username" placeholder="输入用户名" required autofocus></div>
        <label for="password">密码</label><div class="login-input"><LockKeyhole :size="17" /><input id="password" v-model="password" name="password" :type="reveal ? 'text' : 'password'" autocomplete="current-password" placeholder="输入密码" required><button type="button" class="icon-button" :aria-label="reveal ? '隐藏密码' : '显示密码'" :aria-pressed="reveal" @click="reveal = !reveal"><EyeOff v-if="reveal" :size="17" /><Eye v-else :size="17" /></button></div>
        <button class="button primary login-submit" :disabled="busy" type="submit">{{ busy ? '正在登录…' : '登录' }}<ArrowRight v-if="!busy" :size="17" /></button>
      </form>
    </section>
  </main>
</template>
