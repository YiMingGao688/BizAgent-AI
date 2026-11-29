import axios from 'axios'
import { createPinia } from 'pinia'
import { createApp } from 'vue'
import { useAuthStore } from '@/features/iam/authStore'
import { http } from '@/shared/http'
import App from './App.vue'
import { router } from './router'
import '@/styles/main.css'

const pinia = createPinia()
const auth = useAuthStore(pinia)

router.beforeEach(async (target) => {
  try {
    await auth.initialize()
  } catch {
    return target.name === 'login' || { name: 'login' }
  }
  const ready = auth.mode === 'demo' || !!auth.session
  if (target.name === 'login') return ready ? { name: 'dashboard' } : true
  return ready || { name: 'login' }
})

http.interceptors.response.use(undefined, (error: unknown) => {
  if (axios.isAxiosError(error) && error.response?.status === 401
      && error.config?.url !== '/auth/login' && auth.session) {
    auth.clear()
    if (router.currentRoute.value.name !== 'login') {
      void router.replace({ name: 'login', query: { reason: 'expired' } })
    }
  }
  return Promise.reject(error)
})

createApp(App).use(pinia).use(router).mount('#app')
