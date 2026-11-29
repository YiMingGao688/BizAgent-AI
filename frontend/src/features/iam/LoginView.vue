<script setup lang="ts">
import axios from 'axios'
import { ArrowRight, Database, Eye, EyeOff, LockKeyhole, UserRound } from 'lucide-vue-next'
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button } from '@/components/ui/button'
import BrandLockup from '@/components/BrandLockup.vue'
import { useAuthStore } from './authStore'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const username = ref('')
const password = ref('')
const showPassword = ref(false)
const submitting = ref(false)
const formError = ref('')
const usernameError = ref('')
const passwordError = ref('')
const expired = computed(() => route.query.reason === 'expired')

// 校验表单后建立同源会话。提交结束时清空密码并恢复掩码。
async function submit() {
  if (submitting.value) return
  formError.value = ''
  const login = username.value.trim()
  usernameError.value = /^[a-z0-9][a-z0-9._-]{2,63}$/i.test(login) ? '' : '请输入 3 至 64 位有效账号。'
  const bytes = new TextEncoder().encode(password.value).length
  passwordError.value = bytes > 0 && bytes <= 72 ? '' : '请输入不超过 72 字节的密码。'
  if (usernameError.value || passwordError.value) return

  submitting.value = true
  try {
    await auth.login(login, password.value)
    await router.replace({ name: 'dashboard' })
  } catch (error) {
    const status = axios.isAxiosError(error) ? error.response?.status : undefined
    formError.value = status === 401 ? '账号或密码错误，或账号当前不可用。'
      : status === 403 ? '登录校验已失效，请重试。'
      : '暂时无法连接登录服务，请稍后重试。'
  } finally {
    password.value = ''
    showPassword.value = false
    submitting.value = false
  }
}
</script>

<template>
  <main class="login-page">
    <div class="login-layout">
      <div class="login-identity">
        <BrandLockup />
        <p class="login-product-name">企业智能<br>运营平台</p>
        <div class="identity-motif" aria-hidden="true"><i></i><i></i><i></i></div>
      </div>
      <section class="login-card" aria-labelledby="login-title">
        <header>
          <h1 id="login-title">登录经营工作台</h1>
          <p>使用账号访问已授权的租户与店铺。</p>
        </header>

        <p v-if="expired && !formError" class="login-notice" role="status">会话已失效，请重新登录。</p>
        <p v-if="auth.runtimeError || formError" class="login-error" role="alert">{{ auth.runtimeError || formError }}</p>

        <form class="login-form" novalidate @submit.prevent="submit">
          <div class="login-field">
            <label for="login-username">账号</label>
            <div class="login-input"><UserRound :size="18" aria-hidden="true" />
              <input id="login-username" v-model="username" autocomplete="username" maxlength="64"
                placeholder="输入登录账号" :aria-invalid="!!usernameError" :aria-describedby="usernameError ? 'username-error' : undefined"
                @input="usernameError = ''">
            </div>
            <p v-if="usernameError" id="username-error" class="field-error">{{ usernameError }}</p>
          </div>
          <div class="login-field">
            <label for="login-password">密码</label>
            <div class="login-input"><LockKeyhole :size="18" aria-hidden="true" />
              <input id="login-password" v-model="password" :type="showPassword ? 'text' : 'password'" autocomplete="current-password"
                maxlength="72" placeholder="输入密码" :aria-invalid="!!passwordError" :aria-describedby="passwordError ? 'password-error' : undefined"
                @input="passwordError = ''">
              <button type="button" class="password-toggle" aria-label="显示密码" :aria-pressed="showPassword"
                :title="showPassword ? '隐藏密码' : '显示密码'" @click="showPassword = !showPassword">
                <EyeOff v-if="showPassword" :size="18" /><Eye v-else :size="18" />
              </button>
            </div>
            <p v-if="passwordError" id="password-error" class="field-error">{{ passwordError }}</p>
          </div>
          <Button type="submit" class="login-submit" :disabled="submitting">
            {{ submitting ? '正在登录…' : '登录' }}<ArrowRight :size="17" />
          </Button>
        </form>

        <p class="login-footnote"><Database :size="15" />本地开发环境</p>
      </section>
    </div>
  </main>
</template>

<style scoped>
.login-page { min-height: 100dvh; display: grid; place-items: center; padding: clamp(16px, 5vw, 72px); }
.login-layout { display: grid; grid-template-columns: .86fr 1.14fr; width: min(100%, 940px); overflow: hidden; border: 1px solid var(--line); border-radius: 22px; background: #fff; box-shadow: 0 12px 34px rgb(25 43 76 / 8%); }
.login-identity { position: relative; isolation: isolate; overflow: hidden; display: flex; flex-direction: column; gap: clamp(50px, 6vw, 88px); padding: clamp(30px, 4vw, 54px); background: #172d53; color: white; }
.login-identity :deep(.brand-mark) { background: #fff; color: #234caa; }
.login-product-name { font-size: clamp(2.1rem, 3.25vw, 3.1rem); line-height: 1.26; font-weight: 600; letter-spacing: -.025em; }
.identity-motif { position: absolute; z-index: -1; right: -2%; bottom: -52px; width: 76%; height: 43%; display: flex; align-items: flex-end; gap: 8%; transform: skew(-12deg); }
.identity-motif i { flex: 1; height: 48%; border-radius: 9px 9px 0 0; background: #264d94; }
.identity-motif i:nth-child(2) { height: 73%; background: #2b56ac; }
.identity-motif i:nth-child(3) { height: 100%; background: #3867d3; }
.login-card { display: flex; flex-direction: column; justify-content: center; min-width: 0; padding: clamp(32px, 4.4vw, 66px); }
.login-card h1 { font-size: clamp(1.7rem, 2.3vw, 2.1rem); line-height: 1.3; font-weight: 650; letter-spacing: -.025em; }
.login-card header p { color: var(--muted); margin: 9px 0 0; font-size: var(--type-body); }
.login-form { display: grid; gap: 18px; margin-top: 28px; }
.login-field { display: grid; gap: 7px; }
.login-field label { color: var(--text); font-size: var(--type-body); font-weight: 550; }
.login-input { min-width: 0; display: flex; align-items: center; gap: 10px; padding: 0 9px 0 14px; min-height: 48px; border: 1px solid var(--line-strong); border-radius: 9px; background: #fff; color: var(--muted); }
.login-input:focus-within { border-color: var(--brand); box-shadow: 0 0 0 3px var(--brand-soft); }
.login-input:has(input[aria-invalid="true"]) { border-color: var(--negative); }
.login-input input { min-width: 0; flex: 1; height: 44px; color: var(--ink); font-size: 1rem; outline: 0; }
.login-input input::placeholder { color: var(--subtle); }
.password-toggle { display: grid; flex: none; place-items: center; width: 34px; height: 34px; border-radius: 6px; color: var(--muted); }
.password-toggle:hover { background: #edf1f7; color: var(--ink); }
.field-error { color: var(--negative); font-size: var(--type-small); }
.login-notice, .login-error { margin-top: 15px; padding: 9px 12px; border-radius: 7px; font-size: var(--type-small); }
.login-error { color: var(--negative); background: #fbecef; }
.login-notice { color: var(--muted); background: #edf2f7; }
.login-submit { width: 100%; height: 48px; margin-top: 6px; border-radius: 9px; font-size: 1rem; font-weight: 600; }
.login-footnote { display: inline-flex; align-items: center; gap: 7px; margin-top: 24px; color: var(--muted); font-size: var(--type-caption); }
@media (max-width: 690px) {
  .login-layout { grid-template-columns: minmax(0, 1fr); max-width: 440px; }
  .login-identity { padding: 22px 26px; }
  .login-product-name, .identity-motif { display: none; }
  .login-card { padding: 29px clamp(20px, 5.5vw, 30px); }
}
</style>
