import axios from 'axios'
import { defineStore } from 'pinia'
import { ref, shallowRef } from 'vue'
import { useAuthStore } from '@/features/iam/authStore'
import { http } from '@/shared/http'
import type { DashboardSnapshot, Period } from './contracts'

export const useDashboardStore = defineStore('dashboard', () => {
  const auth = useAuthStore()
  const snapshot = shallowRef<DashboardSnapshot | null>(null)
  const period = ref<Period>('7d')
  const phase = ref<'idle' | 'loading' | 'ready' | 'error' | 'forbidden'>('idle')
  let activeRequest: AbortController | undefined

  /** 两处周期控件共享查询。local 首先检查界面授权，并由服务端复核实际 Session 范围。 */
  async function load(next: Period = period.value) {
    if (activeRequest && period.value === next) return
    period.value = next
    const local = auth.mode === 'local'
    const tenantId = local ? auth.session?.tenant?.id : undefined
    const shopId = local ? auth.session?.shop?.id : undefined
    if (local && (tenantId === undefined || shopId === undefined || !auth.session?.permissions.includes('dashboard:read'))) {
      reset()
      phase.value = 'forbidden'
      return
    }
    activeRequest?.abort()
    snapshot.value = null
    const request = new AbortController()
    activeRequest = request
    phase.value = 'loading'
    try {
      const { data } = await http.get<DashboardSnapshot>('/dashboard', {
        params: { period: next, tenantId, shopId },
        signal: request.signal,
      })
      if (activeRequest !== request) return
      if (data.source !== (local ? 'SIMULATED_DB' : 'DEMO') || data.period !== next) {
        throw new Error('Unexpected dashboard snapshot')
      }
      snapshot.value = data
      phase.value = 'ready'
    } catch (error) {
      if (activeRequest !== request) return
      snapshot.value = null
      phase.value = axios.isAxiosError(error) && error.response?.status === 403 ? 'forbidden' : 'error'
    } finally {
      if (activeRequest === request) activeRequest = undefined
    }
  }

  /** 切换授权范围或离开工作台时丢弃旧范围的响应与快照。 */
  function reset() {
    activeRequest?.abort()
    activeRequest = undefined
    snapshot.value = null
    phase.value = 'idle'
  }

  return { snapshot, period, phase, load, reset }
})
