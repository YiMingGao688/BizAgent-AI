import axios from 'axios'
import { defineStore } from 'pinia'
import { ref, shallowRef } from 'vue'
import { http } from '@/shared/http'

interface Tenant { id: number; code: string; name: string }
interface Shop { id: number; tenantId: number; code: string; name: string }
interface Role { code: string; name: string }
export interface IamSession {
  userId: number
  username: string
  displayName: string
  tenants: Tenant[]
  tenant: Tenant | null
  shops: Shop[]
  shop: Shop | null
  roles: Role[]
  permissions: string[]
}

/** 与当前后端建立会话之前读取的构建、路由和模型信息。 */
interface RuntimeIdentity {
  application: string
  protocol: number
  version: string
  buildTime: string | null
  release?: string
  port: number
  profile: 'local' | 'demo'
  modelMode: string
  model: { mode: string; name: string | null }
  embedding: string
}

export async function csrfHeaders() {
  const { data } = await http.get<{ headerName: string; token: string }>('/auth/csrf')
  return { [data.headerName]: data.token }
}

export const useAuthStore = defineStore('auth', () => {
  const bundleRelease: string | undefined = import.meta.env.VITE_BIZAGENT_RELEASE
  const mode = ref<'local' | 'demo' | null>(null)
  const session = shallowRef<IamSession | null>(null)
  const runtime = shallowRef<RuntimeIdentity | null>(null)
  const runtimeError = ref('')
  let initialisation: Promise<void> | undefined

  async function initialize() {
    if (mode.value) return
    initialisation ??= detectMode()
    try {
      await initialisation
    } finally {
      initialisation = undefined
    }
  }

  /** 检查代理目标和实际构件，拒绝提交凭据到旧运行实例。 */
  async function verifyRuntime() {
    try {
      const { data, headers } = await http.get<RuntimeIdentity>('/runtime')
      const expectedPort = headers['x-bizagent-expected-port']
      const expectedBuild = headers['x-bizagent-expected-build']
      const expectedRelease = headers['x-bizagent-expected-release']
      if (data.application !== 'bizagent-ai' || data.protocol !== 1 || !data.version
        || !Number.isInteger(data.port) || data.port < 1 || !['local', 'demo'].includes(data.profile) || !data.model
        || (expectedPort && Number(expectedPort) !== data.port)
        || (expectedRelease && expectedRelease !== data.release)
        || (bundleRelease && (bundleRelease !== expectedRelease || bundleRelease !== data.release))
        || (expectedBuild && Date.parse(expectedBuild) !== Date.parse(data.buildTime ?? ''))) {
        throw new Error('Backend identity mismatch')
      }
      runtime.value = data
      runtimeError.value = ''
      return data
    } catch (cause) {
      runtime.value = null
      mode.value = null
      runtimeError.value = '未连接到支持当前工作台的后端版本，请核对本地启动实例和代理端口。'
      throw cause
    }
  }

  /** demo 保留匿名首页，local 只使用服务端恢复的会话。 */
  async function detectMode() {
    const identity = await verifyRuntime()
    if (identity.profile === 'local') {
      try {
        await readSession()
      } catch (error) {
        if (!axios.isAxiosError(error) || error.response?.status !== 401) throw error
      }
    }
    mode.value = identity.profile
  }

  async function readSession() {
    const { data } = await http.get<IamSession>('/auth/me')
    session.value = data
  }

  async function login(username: string, password: string) {
    if ((await verifyRuntime()).profile !== 'local') return
    const headers = await csrfHeaders()
    await http.post('/auth/login', new URLSearchParams({ username, password }), { headers })
    await readSession()
  }

  async function setScope(tenantId: number, shopId?: number) {
    const headers = await csrfHeaders()
    const { data } = await http.post<IamSession>('/auth/scope', { tenantId, shopId }, { headers })
    session.value = data
  }

  async function logout() {
    const headers = await csrfHeaders()
    await http.post('/auth/logout', undefined, { headers })
    clear()
  }

  function clear() {
    session.value = null
  }

  return { mode, session, runtime, runtimeError, initialize, readSession, login, setScope, logout, clear }
})
