import axios from 'axios'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { csrfHeaders, useAuthStore } from '@/features/iam/authStore'
import { http } from '@/shared/http'
import { activeTask, type AgentTask, type Conversation, type ModelState, type TaskEvent, type TaskStatus } from './contracts'
import type { PresentationFormat, UiLayout } from './ui/contracts'

const PAGE_SIZE = 40
const conversationPath = '/agent/conversations'
const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i
interface ModelOption { key: string; name: string; provider: string; simulated: boolean; available: boolean }
const finalEvents: Record<string, TaskStatus> = {
  completed: 'SUCCEEDED', failed: 'FAILED', cancelled: 'CANCELLED', timed_out: 'TIMED_OUT', interrupted: 'INTERRUPTED',
}

/** 从受理、历史和 SSE 恢复同一任务，所有异步响应按当前视图代次丢弃旧范围数据。 */
export function useAssistantWorkspace() {
  const auth = useAuthStore()
  const route = useRoute()
  const router = useRouter()
  const scope = computed(() => {
    const session = auth.session
    return auth.mode === 'local' && session?.tenant && session.shop && session.permissions.includes('dashboard:read')
      ? { tenantId: session.tenant.id, shopId: session.shop.id } : null
  })
  const scopeKey = computed(() => scope.value && auth.session
    ? [auth.session.userId, scope.value.tenantId, scope.value.shopId, ...[...auth.session.permissions].sort()].join('/')
    : '')
  const chosen = ref<string | null>(null)
  const model = shallowRef<ModelState | null>(null)
  const modelOptions = shallowRef<ModelOption[]>([])
  const selectedModel = ref('default')
  const conversations = shallowRef<Conversation[]>([])
  const turns = shallowRef<AgentTask[]>([])
  const question = ref('')
  const error = ref('')
  const blocked = ref(false)
  const loading = ref(false)
  const submitting = ref(false)
  const presenting = ref(false)
  const stopping = ref(false)
  const olderTurns = ref(false)
  const moreConversations = ref(false)
  const paging = ref(false)
  const loadingList = ref(false)
  const link = ref<'connecting' | 'online' | 'recovering' | 'idle'>('idle')
  const pending = computed(() => {
    const latest = turns.value.at(-1)
    return latest && activeTask(latest) ? latest : undefined
  })
  const selectedTitle = computed(() => conversations.value.find(item => item.id === chosen.value)?.title ?? '新对话')
  const displayModel = computed(() => pending.value?.model ?? model.value ?? turns.value.at(-1)?.model)
  const modelReady = computed(() => !!model.value?.name || modelOptions.value.some(item => item.key === selectedModel.value))
  const canSend = computed(() => !!scope.value && !blocked.value && modelReady.value
    && !loading.value && !paging.value && !pending.value && !submitting.value && !!question.value.trim())
  let view = 0
  let source: EventSource | undefined
  let recovery: number | undefined
  let attempts = 0
  let historyOffset: number | null = null
  let listOffset = 0
  let request: { conversationId: string; clientRequestId: string; question: string; modelKey?: string } | undefined

  function closeStream() {
    source?.close()
    source = undefined
    if (recovery !== undefined) window.clearTimeout(recovery)
    recovery = undefined
  }

  function clearView(id: string | null) {
    view++
    closeStream()
    chosen.value = id
    turns.value = []
    request = undefined
    question.value = ''
    error.value = ''
    submitting.value = stopping.value = loading.value = paging.value = false
    presenting.value = false
    link.value = 'idle'
    historyOffset = null
    olderTurns.value = false
  }

  function deny(cause?: unknown) {
    const status = axios.isAxiosError(cause) ? cause.response?.status : undefined
    if (cause !== undefined && status !== 401 && status !== 403) return false
    blocked.value = true
    clearView(null)
    conversations.value = []
    moreConversations.value = false
    loadingList.value = false
    model.value = null
    modelOptions.value = []
    selectedModel.value = 'default'
    void setAddress(null)
    void auth.readSession().catch(() => {})
    return true
  }

  async function setAddress(id: string | null) {
    const query = { ...route.query }
    if (id) query.c = id
    else delete query.c
    await router.replace({ name: 'assistant', query })
  }

  async function fetchModel() {
    const snapshot = scopeKey.value
    if (!scope.value) return
    try {
      const { data } = await http.get<ModelState>('/agent/status', { params: scope.value })
      if (scopeKey.value === snapshot && !blocked.value) model.value = data
    } catch (cause) {
      if (scopeKey.value === snapshot && !deny(cause)) model.value = { mode: 'UNAVAILABLE', name: null }
    }
  }

  /** 手动选模只显示服务端确认的候选，切换用户或店铺后清除旧选择。 */
  async function fetchOptions() {
    const snapshot = scopeKey.value
    if (!scope.value || !auth.session?.permissions.includes('governance:select')) return
    try {
      const { data } = await http.get<ModelOption[]>('/agent/model-options', { params: scope.value })
      if (scopeKey.value !== snapshot || blocked.value) return
      modelOptions.value = data
      if (!data.some(item => item.key === selectedModel.value)) selectedModel.value = 'default'
    } catch (cause) {
      if (scopeKey.value === snapshot && !deny(cause)) {
        modelOptions.value = []
        selectedModel.value = 'default'
      }
    }
  }

  async function fetchList(more = false) {
    if (!scope.value || blocked.value || loadingList.value) return
    const snapshot = scopeKey.value
    const offset = more ? listOffset : 0
    loadingList.value = true
    try {
      const { data } = await http.get<Conversation[]>(conversationPath, { params: { ...scope.value, offset } })
      if (scopeKey.value !== snapshot || blocked.value) return
      const merged = more ? [...conversations.value, ...data] : data
      conversations.value = [...new Map(merged.map(item => [item.id, item])).values()]
      listOffset = offset + data.length
      moreConversations.value = data.length === PAGE_SIZE
    } catch (cause) {
      if (scopeKey.value === snapshot && !deny(cause)) error.value = '暂时无法读取历史对话。'
    } finally {
      if (scopeKey.value === snapshot) loadingList.value = false
    }
  }

  async function select(id: string | null, fromAddress = false) {
    if (id === chosen.value || blocked.value) return
    clearView(id)
    if (!fromAddress) void setAddress(id)
    if (id) await loadHistory()
  }

  async function loadHistory(more = false) {
    const id = chosen.value
    const ticket = view
    if (!id || !scope.value || blocked.value || loading.value || paging.value) return
    // 提交会在历史头部插入新任务并推进偏移。等待提交返回后再用新偏移读早期历史。
    if (more && submitting.value) return
    const offset = more ? historyOffset : 0
    if (offset === null) return
    if (more) paging.value = true
    else loading.value = true
    try {
      const { data, headers } = await http.get<AgentTask[]>(conversationPath + '/' + id + '/messages', {
        params: { ...scope.value, offset },
      })
      if (ticket !== view) return
      const chronological = [...data].reverse()
      const merged = more ? [...chronological, ...turns.value] : chronological
      turns.value = [...new Map(merged.map(item => [item.id, item])).values()]
      // 游标按服务端实际扫描的记录推进，失效引用造成空页时也可继续翻页。
      const next = Number(headers['x-bizagent-next-offset'])
      historyOffset = Number.isSafeInteger(next) && next > offset ? next : null
      olderTurns.value = historyOffset !== null
      const current = pending.value
      if (!more && !source && current) connect(current.id, current.sequence)
    } catch (cause) {
      if (ticket !== view || deny(cause)) return
      if (axios.isAxiosError(cause) && cause.response?.status === 404) {
        clearView(null)
        void setAddress(null)
      } else error.value = '暂时无法读取对话消息。'
    } finally {
      if (ticket === view) loading.value = paging.value = false
    }
  }

  function put(task: AgentTask) {
    const index = turns.value.findIndex(item => item.id === task.id)
    if (index === -1) {
      turns.value = [...turns.value, task]
      if (historyOffset !== null) historyOffset++
    } else turns.value = turns.value.map(item => item.id === task.id ? task : item)
  }

  /** 断开后补读原任务，并按已持久化序号开启新订阅。 */
  async function recover(taskId: string, ticket: number) {
    if (ticket !== view || !scope.value) return
    closeStream()
    link.value = 'recovering'
    try {
      const { data } = await http.get<AgentTask>('/agent/tasks/' + taskId, { params: scope.value })
      if (ticket !== view || data.conversationId !== chosen.value) return
      put(data)
      if (activeTask(data)) {
        recovery = window.setTimeout(() => {
          if (ticket === view) connect(taskId, data.sequence)
        }, Math.min(300 * 2 ** Math.min(attempts++, 4), 4800))
      } else {
        link.value = 'idle'
        void fetchModel()
      }
    } catch (cause) {
      if (ticket !== view || deny(cause)) return
      if (axios.isAxiosError(cause) && cause.response?.status === 404) {
        void loadHistory()
        link.value = 'idle'
        return
      }
      recovery = window.setTimeout(() => void recover(taskId, ticket), 2600)
    }
  }

  function connect(taskId: string, after: number) {
    if (!scope.value) return
    closeStream()
    const ticket = view
    const currentScope = scope.value
    const query = new URLSearchParams({ tenantId: String(currentScope.tenantId), shopId: String(currentScope.shopId), after: String(after) })
    const stream = new EventSource('/api/agent/tasks/' + taskId + '/events?' + query)
    source = stream
    link.value = after ? 'recovering' : 'connecting'
    stream.onopen = () => { if (source === stream) link.value = 'online' }
    stream.onerror = () => { if (source === stream) void recover(taskId, ticket) }
    stream.addEventListener('access_changed', () => { if (source === stream) deny() })
    const types = ['accepted', 'running', 'tool_started', 'tool_completed', 'result', ...Object.keys(finalEvents)]
    for (const type of types) stream.addEventListener(type, (event: MessageEvent<string>) => {
      if (source !== stream || ticket !== view) return
      const sequence = Number(event.lastEventId)
      if (!Number.isInteger(sequence) || sequence <= after) return
      const previous = turns.value.find(item => item.id === taskId)
      if (!previous) return
      let payload: TaskEvent
      try { payload = JSON.parse(event.data) as TaskEvent } catch { void recover(taskId, ticket); return }
      if (payload.taskId !== taskId) return
      if (payload.result && (payload.result.scope.tenantId !== currentScope.tenantId
          || payload.result.scope.shopId !== currentScope.shopId)) { deny(); return }
      after = sequence
      attempts = 0
      const status = finalEvents[type] ?? (type === 'running' ? 'RUNNING' : previous.status)
      put({ ...previous, status, sequence, result: payload.result ?? previous.result,
        steps: payload.step ? [...previous.steps, payload.step] : previous.steps, error: payload.error })
      if (finalEvents[type]) {
        closeStream()
        link.value = 'idle'
        void fetchModel()
      }
    })
  }

  /** 新工作区在第一次提问或显式新建时才保存空会话。 */
  async function create() {
    const ticket = view
    const selected = scope.value
    if (!selected || blocked.value) return null
    const headers = await csrfHeaders()
    if (ticket !== view) return null
    const { data } = await http.post<Conversation>(conversationPath, selected, { headers })
    if (ticket !== view) return null
    clearView(data.id)
    conversations.value = [data, ...conversations.value]
    listOffset++
    void setAddress(data.id)
    return data.id
  }

  async function newConversation() {
    if (submitting.value) return
    const ticket = view
    submitting.value = true
    try {
      await create()
    } catch (cause) {
      if (ticket === view && !deny(cause)) error.value = '新建对话失败，请重试。'
    } finally {
      if (ticket === view) submitting.value = false
    }
  }

  async function send(text = question.value.trim()) {
    if (!scope.value || blocked.value || !modelReady.value || submitting.value || pending.value || loading.value || paging.value || !text) return
    let ticket = view
    submitting.value = true
    error.value = ''
    try {
      const id = chosen.value ?? await create()
      if (!id || id !== chosen.value || !scope.value) return
      ticket = view
      submitting.value = true
      const selected = scope.value
      const modelKey = selectedModel.value === 'default' ? undefined : selectedModel.value
      if (!request || request.conversationId !== id || request.question !== text || request.modelKey !== modelKey) {
        request = { conversationId: id, question: text, clientRequestId: crypto.randomUUID(), modelKey }
      }
      const headers = await csrfHeaders()
      if (ticket !== view) return
      const { data } = await http.post<AgentTask>(conversationPath + '/' + id + '/tasks', {
        ...selected, clientRequestId: request.clientRequestId, question: text, modelKey: request.modelKey,
      }, { headers })
      if (ticket !== view) return
      request = undefined
      question.value = ''
      put(data)
      if (activeTask(data)) connect(data.id, data.sequence === 1 ? 0 : data.sequence)
      else void fetchModel()
      void fetchList()
    } catch (cause) {
      if (ticket !== view || deny(cause)) return
      question.value = text
      if (axios.isAxiosError(cause) && cause.response?.status === 409) {
        error.value = '该对话有任务在分析中，已尝试恢复原任务。'
        void loadHistory()
      } else if (axios.isAxiosError(cause) && cause.response?.status === 400 && selectedModel.value !== 'default') {
        error.value = '当前模型选择已失效，请根据最新策略重新选择。'
        void fetchOptions()
      } else error.value = '提交未确认。再次发送同一问题会找回原任务。'
    } finally {
      if (ticket === view) submitting.value = false
    }
  }

  async function stop() {
    const ticket = view
    const current = pending.value
    const selected = scope.value
    if (!current || !selected || stopping.value) return
    stopping.value = true
    try {
      const headers = await csrfHeaders()
      if (ticket !== view) return
      const { data } = await http.post<AgentTask>('/agent/tasks/' + current.id + '/cancel', selected, { headers })
      if (ticket !== view) return
      put(data)
      if (!activeTask(data)) {
        closeStream()
        link.value = 'idle'
        void fetchModel()
      }
    } catch (cause) {
      if (ticket === view && !deny(cause)) error.value = '停止请求未确认，请重试或恢复连接。'
    } finally {
      if (ticket === view) stopping.value = false
    }
  }

  /** 历史格式切换单独核权，只替换当前视图中原任务的布局，范围切换时抛弃在途结果。 */
  async function present(taskId: string, format: PresentationFormat) {
    const id = chosen.value
    const selected = scope.value
    if (!id || !selected || blocked.value || presenting.value || !turns.value.some(turn => turn.id === taskId && turn.result)) return
    const ticket = view
    presenting.value = true
    error.value = ''
    try {
      const { data } = await http.get<UiLayout>(conversationPath + '/' + id + '/tasks/' + taskId + '/presentation/' + format, {
        params: selected,
      })
      if (ticket !== view) return
      turns.value = turns.value.map(turn => turn.id === taskId && turn.result
        ? { ...turn, result: { ...turn.result, ui: data } } : turn)
    } catch (cause) {
      if (ticket === view && !deny(cause)) error.value = '暂时无法切换这条历史答复的图表。'
    } finally {
      if (ticket === view) presenting.value = false
    }
  }

  async function editConversation(id: string, title?: string) {
    const current = scope.value
    const snapshot = scopeKey.value
    if (!current || blocked.value) return false
    try {
      const headers = await csrfHeaders()
      if (scopeKey.value !== snapshot) return false
      if (title === undefined) {
        await http.delete(conversationPath + '/' + id, { params: current, headers })
      } else {
        await http.patch(conversationPath + '/' + id, { ...current, title }, { headers })
      }
      if (scopeKey.value !== snapshot) return false
      if (title === undefined && chosen.value === id) await select(null)
      void fetchList()
      return true
    } catch (cause) {
      if (scopeKey.value === snapshot && !deny(cause)) {
        error.value = axios.isAxiosError(cause) && cause.response?.status === 409
          ? '该会话还在分析中，请先停止生成。' : '暂时无法保存会话变更。'
      }
      return false
    }
  }

  function recheck() {
    if (blocked.value || !scope.value) return
    void fetchModel()
    if (pending.value && !source) void recover(pending.value.id, view)
    else if (!pending.value && chosen.value && !submitting.value) void loadHistory()
  }

  function reconnect() {
    const task = pending.value
    if (task) void recover(task.id, view)
  }

  watch(scopeKey, (next, previous) => {
    clearView(null)
    model.value = null
    modelOptions.value = []
    selectedModel.value = 'default'
    listOffset = 0
    moreConversations.value = loadingList.value = false
    conversations.value = []
    blocked.value = !next
    if (previous && previous !== next) void setAddress(null)
    if (!next) return
    void fetchModel()
    void fetchOptions()
    void fetchList()
    if (previous === undefined) {
      const id = route.query.c
      if (typeof id === 'string' && uuid.test(id)) void select(id, true)
    }
  }, { immediate: true, flush: 'sync' })
  watch(() => route.query.c, (id) => {
    if (scope.value && !blocked.value) void select(typeof id === 'string' && uuid.test(id) ? id : null, true)
  })
  onMounted(() => window.addEventListener('focus', recheck))
  onBeforeUnmount(() => {
    window.removeEventListener('focus', recheck)
    clearView(null)
  })
  return {
    auth, scope, scopeKey, blocked, model, displayModel, modelOptions, selectedModel, modelReady, conversations, turns, pending, chosen, selectedTitle,
    error, question, canSend, loading, loadingList, submitting, presenting, stopping, link, olderTurns, moreConversations, paging,
    select, loadHistory, fetchList, fetchModel, newConversation, editConversation, send, stop, reconnect, present,
  }
}
