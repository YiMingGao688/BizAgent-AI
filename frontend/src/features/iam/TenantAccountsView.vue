<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import { Button } from '@/components/ui/button'
import { csrfHeaders, useAuthStore } from '@/features/iam/authStore'
import { http } from '@/shared/http'

interface Role { code: string; name: string }
interface Shop { id: number; name: string }
/** 可管理的既有租户成员及授权版本。全局状态仅供查看。 */
interface Account {
  profile: { id: number; username: string; displayName: string; enabled: boolean; loginEnabled: boolean; revision: number }
  roles: Role[]
  shopIds: number[]
}
interface AccountList { accounts: Account[]; roles: Role[]; shops: Shop[] }
interface Draft { enabled: boolean; revision: number; roleCodes: string[]; shopIds: number[] }

const auth = useAuthStore()
const router = useRouter()
const collapsed = ref(false)
const tenant = computed(() => auth.session?.permissions.includes('iam:manage') ? auth.session.tenant : null)
const data = shallowRef<AccountList>()
const target = shallowRef<Account>()
const draft = ref<Draft>()
const loading = ref(false)
const saving = ref(false)
const message = ref('')
const error = ref('')
let request = 0

/** 切换租户时销毁旧授权视图，过时响应不会回填。 */
async function load() {
  const version = ++request
  const current = tenant.value
  target.value = undefined
  draft.value = undefined
  data.value = undefined
  error.value = ''
  loading.value = !!current
  if (!current) return
  try {
    const response = await http.get<AccountList>('/iam/accounts', { params: { tenantId: current.id } })
    if (version === request) data.value = response.data
  } catch {
    if (version === request) error.value = '暂时无法读取当前租户的账号。'
  } finally {
    if (version === request) loading.value = false
  }
}

/** 使用读取时的授权版本，避免并发修改相互覆盖。 */
function edit(account: Account) {
  target.value = account
  draft.value = { enabled: account.profile.enabled, revision: account.profile.revision,
    roleCodes: account.roles.map(role => role.code), shopIds: [...account.shopIds] }
  error.value = ''
  message.value = ''
}

async function save() {
  const current = tenant.value
  if (!current || !target.value || !draft.value || saving.value) return
  const id = target.value.profile.id
  const revision = request
  saving.value = true
  error.value = ''
  try {
    const headers = await csrfHeaders()
    if (revision !== request) return
    await http.put(`/iam/accounts/${id}`, draft.value, { headers, params: { tenantId: current.id } })
    if (revision === request) {
      message.value = '本租户授权已保存。'
      await load()
    }
  } catch (cause) {
    const status = (cause as { response?: { status: number } }).response?.status
    if (revision === request) error.value = status === 409 ? '授权已由其他请求更新，请刷新后重试。' : '无法保存此成员授权。'
  } finally {
    saving.value = false
  }
}

watch(() => tenant.value?.id, () => { message.value = ''; void load() }, { immediate: true })
</script>

<template>
  <div class="app-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="router.push({ name: 'dashboard' })" />
    <div class="app-main">
      <AppHeader title="账号与授权" section="" :shop="auth.session?.shop?.name ?? '未选店铺'" :results="[]" />
      <main class="dashboard account-page">
        <header class="dashboard-intro">
          <div><h1>账号与授权</h1><p v-if="tenant">{{ tenant.name }} · 当前租户成员</p></div>
          <Button v-if="tenant" variant="outline" :disabled="loading || saving" @click="load">刷新</Button>
        </header>
        <p v-if="!tenant" class="surface-card account-panel" role="alert">需要当前租户的账号管理权限。</p>
        <p v-if="loading" class="surface-card account-panel" role="status">正在读取成员…</p>
        <p v-if="error" class="surface-card account-panel account-error" role="alert">{{ error }}</p>
        <p v-if="message" class="surface-card account-panel" role="status">{{ message }}</p>
        <section v-if="data && tenant" class="surface-card account-panel">
          <div class="accounts-table">
            <table>
              <thead><tr><th scope="col">成员</th><th scope="col">角色</th><th scope="col">店铺</th><th scope="col">状态</th><th scope="col">操作</th></tr></thead>
              <tbody>
                <tr v-for="account in data.accounts" :key="account.profile.id">
                  <td><strong>{{ account.profile.displayName }}</strong><small>{{ account.profile.username }}</small></td>
                  <td>{{ account.roles.map(role => role.name).join('、') || '无' }}</td>
                  <td>{{ data.shops.filter(shop => account.shopIds.includes(shop.id)).map(shop => shop.name).join('、') || '无' }}</td>
                  <td>{{ !account.profile.loginEnabled ? '全局停用' : account.profile.enabled ? '已启用' : '本租户停用' }}</td>
                  <td><Button v-if="!account.roles.some(role => role.code === 'TENANT_ADMIN')" variant="outline" size="sm"
                    :disabled="saving" @click="edit(account)">编辑授权</Button><span v-else>管理账号</span></td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-if="!data.accounts.length">当前租户暂无账号。</p>
        </section>
        <form v-if="tenant && data && target && draft" class="surface-card account-panel account-form" @submit.prevent="save">
          <h2>{{ target.profile.displayName }}的授权</h2>
          <label><input v-model="draft.enabled" type="checkbox" :disabled="saving"> 允许访问当前租户</label>
          <fieldset :disabled="saving"><legend>预置角色</legend>
            <label v-for="role in data.roles" :key="role.code"><input v-model="draft.roleCodes" type="checkbox" :value="role.code"> {{ role.name }}</label>
          </fieldset>
          <fieldset :disabled="saving"><legend>店铺范围</legend>
            <label v-for="shop in data.shops" :key="shop.id"><input v-model="draft.shopIds" type="checkbox" :value="shop.id"> {{ shop.name }}</label>
          </fieldset>
          <div class="account-actions"><Button type="submit" :disabled="saving">{{ saving ? '保存中…' : '保存授权' }}</Button>
            <Button type="button" variant="outline" :disabled="saving" @click="target = undefined">取消</Button></div>
        </form>
      </main>
    </div>
  </div>
</template>

<style scoped>
.account-panel { margin-bottom: 16px; padding: 16px; }
.accounts-table { overflow-x: auto; }
table { width: 100%; min-width: 570px; border-collapse: collapse; text-align: left; }
th, td { padding: 12px; border-bottom: 1px solid var(--line); }
th, small { color: var(--muted); }
small { display: block; }
.account-form { display: grid; gap: 14px; }
.account-form fieldset { border: 1px solid var(--line); border-radius: 8px; padding: 8px; display: flex; flex-wrap: wrap; gap: 14px; }
.account-form legend { margin-inline: 4px; padding-inline: 4px; }
input[type='checkbox'] { accent-color: #3465ff; }
.account-actions { display: flex; gap: 8px; }
.account-error { color: #a12626; }
</style>
