<script setup lang="ts">
import axios from 'axios'
import { BookOpen, CheckCircle2, CircleAlert, FileText, Folder, LoaderCircle, Plus, Search, ShieldCheck, Upload, X } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Button } from '@/components/ui/button'
import { csrfHeaders, useAuthStore } from '@/features/iam/authStore'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import { http } from '@/shared/http'
import KnowledgeReferences from './KnowledgeReferences.vue'
import RetrievalDebug from './RetrievalDebug.vue'
import { pdfLink, vectorLabel, searchStrategies, type KnowledgeDocument, type KnowledgeSearch, type Library,
  type SearchDebug, type SearchStrategy } from './contracts'

const auth = useAuthStore()
const router = useRouter()
const scope = computed(() => {
  const session = auth.session
  return auth.mode === 'local' && session?.tenant && session.shop && session.permissions.includes('knowledge:read')
    ? { tenantId: session.tenant.id, shopId: session.shop.id } : null
})
const canManage = computed(() => !!scope.value && !!auth.session?.permissions.includes('knowledge:manage'))
const scopeKey = computed(() => scope.value && auth.session
  ? [auth.session.userId, scope.value.tenantId, scope.value.shopId, canManage.value].join('/') : '')
const collapsed = ref(false)
const libraries = shallowRef<Library[]>([])
const selectedLibrary = ref<number | null>(null)
const library = computed(() => libraries.value.find(item => item.id === selectedLibrary.value))
const documents = shallowRef<KnowledgeDocument[]>([])
const selectedDocument = ref<number | null>(null)
const current = computed(() => documents.value.find(item => item.id === selectedDocument.value))
const active = computed(() => current.value?.versions.find(version => version.id === current.value?.activeVersionId))
const loading = ref(false)
const blocked = ref(false)
const error = ref('')
const busy = ref(false)
const searching = ref(false)
const query = ref('')
const search = shallowRef<KnowledgeSearch | null>(null)
const debug = shallowRef<SearchDebug | null>(null)
const strategy = ref<SearchStrategy>('HYBRID')
const topic = ref('')
const indexing = ref(false)
const indexNotice = ref('')
const dialog = ref<HTMLDialogElement>()
const action = ref<'library' | 'upload' | 'version' | 'delete' | 'review' | null>(null)
const name = ref('')
const adminOnly = ref(false)
const policy = ref(false)
const file = shallowRef<File | null>(null)
const notice = ref('')
const headerLinks = [
  { id: 'knowledge', label: '知识中心', detail: '查看制度与文档', target: 'knowledge-search' },
  { id: 'dashboard', label: '经营工作台', detail: '查看经营数据', target: 'dashboard-intro' },
]
const phases: Record<string, string> = {
  UPLOADING: '保存原件', QUEUED: '等待处理', PARSING: '解析中', CHUNKING: '切分文本',
  EMBEDDING: '向量化中', INDEXING: '写入索引', READY: '入库完成', RETRY_WAIT: '等待重试', FAILED: '处理失败', RETIRED: '历史版本',
}
const issues: Record<string, string> = {
  PDF_INVALID: 'PDF 无法解析', PDF_ENCRYPTED: '加密 PDF', PDF_NO_TEXT: '无可抽取的文本',
  PDF_PAGE_LIMIT: '超过 30 个物理页', PDF_PAGE_MAPPING: '无法验证物理页码', PDF_TEXT_LIMIT: '可抽取文本超过限额',
  EMBEDDING_UNCONFIGURED: '嵌入服务未配置', EMBEDDING_BUDGET_EXHAUSTED: '嵌入请求额度用完',
  EMBEDDING_PROVIDER_FAILED: '嵌入服务请求失败', OBJECT_WRITE_FAILED: '原件存储失败',
  EMBEDDING_RATE_LIMITED: '嵌入服务限流', EMBEDDING_TIMEOUT: '嵌入服务超时',
  EMBEDDING_PROVIDER_TRANSIENT: '嵌入服务暂不可用', EMBEDDING_REVIEW_REQUIRED: '需核对供应商用量，暂停重试',
  EMBEDDING_CHECKPOINT_MISMATCH: '当前向量配置或切片与已完成批次不一致',
  OBJECT_READ_FAILED: '原件暂不可读', OBJECT_MISSING: '原件不存在，请重新上传', OBJECT_FORBIDDEN: '存储访问被拒绝',
  OBJECT_INVALID: '原件内容或校验值无效', VECTOR_WRITE_FAILED: '向量索引写入失败', VECTOR_UNAVAILABLE: '向量索引暂不可用',
  VECTOR_DELETE_FAILED: '向量索引暂不可用', VECTOR_PARTIAL_WRITE: '向量索引未完整写入',
  UPLOAD_INTERRUPTED: '原件上传已中断', INTERRUPTED: '旧版入库任务已中断', CONSUMER_INTERRUPTED: '消费者中断，任务已保留',
  DELIVERY_TIMEOUT: '消息长期无人领取', DENIED: '入库权限已变化',
}
const retryClock = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' })
let timer: number | undefined
let view = 0

function clearScope() {
  view++
  dialog.value?.close()
  libraries.value = []
  documents.value = []
  selectedLibrary.value = null
  selectedDocument.value = null
  search.value = null
  debug.value = null
  topic.value = indexNotice.value = ''
  indexing.value = false
  loading.value = busy.value = searching.value = false
  name.value = query.value = error.value = notice.value = ''
}

function failure(cause: unknown, fallback: string) {
  const status = axios.isAxiosError(cause) ? cause.response?.status : undefined
  if (status === 401 || status === 403) {
    clearScope()
    blocked.value = true
    return
  }
  error.value = status === 409 ? '该操作与现有文档或入库任务冲突。' : status === 404
    ? '该知识库、文档或版本已不在可见范围。' : fallback
}

async function list() {
  const ticket = view
  if (!scope.value || blocked.value) return
  loading.value = true
  try {
    const { data } = await http.get<Library[]>('/knowledge/libraries', { params: scope.value })
    if (ticket !== view) return
    libraries.value = data
    if (!data.some(item => item.id === selectedLibrary.value)) selectLibrary(data[0]?.id ?? null)
    else void loadDocuments()
  } catch (cause) {
    if (ticket === view) failure(cause, '暂时无法读取知识库。')
  } finally {
    if (ticket === view) loading.value = false
  }
}

function selectLibrary(id: number | null) {
  selectedLibrary.value = id
  selectedDocument.value = null
  documents.value = []
  search.value = null
  error.value = ''
  if (id) void loadDocuments()
}

async function loadDocuments() {
  const ticket = view
  const id = selectedLibrary.value
  if (!scope.value || !id || blocked.value) return
  try {
    const { data } = await http.get<KnowledgeDocument[]>('/knowledge/libraries/' + id + '/documents', { params: scope.value })
    if (ticket !== view || id !== selectedLibrary.value) return
    documents.value = data
    if (selectedDocument.value && !data.some(doc => doc.id === selectedDocument.value)) selectedDocument.value = null
  } catch (cause) {
    if (ticket === view && id === selectedLibrary.value) {
      if (axios.isAxiosError(cause) && cause.response?.status === 404) {
        selectedDocument.value = null
        search.value = null
        documents.value = []
        libraries.value = libraries.value.filter(item => item.id !== id)
        selectedLibrary.value = null
      }
      failure(cause, '暂时无法读取文档。')
    }
  }
}

function openAction(kind: typeof action.value) {
  error.value = notice.value = name.value = ''
  adminOnly.value = policy.value = false
  file.value = null
  action.value = kind
  dialog.value?.showModal()
}

function chooseFile(event: Event) {
  const selected = (event.target as HTMLInputElement).files?.[0] ?? null
  file.value = selected && selected.size <= 10 * 1024 * 1024 && /\.pdf$/i.test(selected.name) ? selected : null
  notice.value = selected && !file.value ? '请选择不超过 10 MiB 的 PDF。' : ''
}

async function perform() {
  if (!scope.value || !canManage.value || busy.value) return
  const ticket = view
  const params = scope.value
  const selection = selectedLibrary.value
  const doc = current.value
  busy.value = true
  error.value = ''
  try {
    const headers = await csrfHeaders()
    if (ticket !== view || selection !== selectedLibrary.value) return
    if (action.value === 'library') {
      const response = await http.post<Library>('/knowledge/libraries', { name: name.value, adminOnly: adminOnly.value }, { headers, params })
      if (ticket === view) {
        libraries.value = [...libraries.value, response.data]
        selectLibrary(response.data.id)
      }
    } else if (action.value === 'delete' && doc) {
      await http.delete('/knowledge/documents/' + doc.id, { headers, params })
    } else if (action.value === 'review' && doc) {
      const latest = doc.versions[0]
      if (!latest?.paidReviewRequired) return
      await http.post(retryPath(doc.id, latest.id), { providerReference: name.value }, { headers, params })
    } else if (file.value && selection) {
      const body = new FormData()
      body.append('file', file.value)
      const isVersion = action.value === 'version' && doc
      const endpoint = isVersion ? '/knowledge/documents/' + doc.id + '/versions'
        : '/knowledge/libraries/' + selection + '/documents'
      const { data } = await http.post<KnowledgeDocument>(endpoint, body, {
        headers, params: { ...params, policy: !isVersion && policy.value }, timeout: 20_000,
      })
      if (ticket === view && selection === selectedLibrary.value) selectedDocument.value = data.id
    }
    if (ticket !== view) return
    dialog.value?.close()
    void loadDocuments()
  } catch (cause) {
    if (ticket === view) failure(cause, '知识库变更暂未保存。')
  } finally {
    if (ticket === view) busy.value = false
  }
}

/** 普通重试和已核对恢复沿用同一失败版本接口。 */
function retryPath(documentId: number, versionId: number) {
  return '/knowledge/documents/' + documentId + '/versions/' + versionId + '/retry'
}

async function retry(doc: KnowledgeDocument, versionId: number) {
  const ticket = view
  const params = scope.value
  if (!params || busy.value || !canManage.value || !doc.versions.find(item => item.id === versionId)?.retryAllowed) return
  busy.value = true
  error.value = ''
  try {
    const headers = await csrfHeaders()
    if (ticket !== view) return
    await http.post(retryPath(doc.id, versionId), {}, { headers, params })
    if (ticket === view) await loadDocuments()
  } catch (cause) {
    if (ticket === view) failure(cause, '重新解析暂时不可用。')
  } finally {
    if (ticket === view) busy.value = false
  }
}

async function changeAudience(target: Library) {
  const ticket = view
  const params = scope.value
  if (!params || busy.value) return
  busy.value = true
  try {
    const headers = await csrfHeaders()
    if (ticket !== view) return
    const { data } = await http.patch<Library>('/knowledge/libraries/' + target.id, { adminOnly: !target.adminOnly }, { headers, params })
    if (ticket === view) {
      libraries.value = libraries.value.map(item => item.id === data.id ? data : item)
      search.value = null
    }
  } catch (cause) {
    if (ticket === view) failure(cause, '暂时无法修改知识库权限。')
  } finally {
    if (ticket === view) busy.value = false
  }
}

async function runSearch() {
  const ticket = view
  const id = selectedLibrary.value
  const params = scope.value
  if (!params || !id || !query.value.trim() || searching.value) return
  searching.value = true
  search.value = null
  debug.value = null
  error.value = ''
  try {
    const headers = await csrfHeaders()
    if (ticket !== view || id !== selectedLibrary.value) return
    const payload = { libraryId: id, query: query.value.trim(), topK: 5 }
    if (canManage.value) {
      const { data } = await http.post<SearchDebug>('/knowledge/search/debug',
        { ...payload, strategy: strategy.value, topic: topic.value.trim() || null }, { headers, params, timeout: 55_000 })
      if (ticket === view && id === selectedLibrary.value) {
        debug.value = data
        search.value = data.result
      }
    } else {
      const { data } = await http.post<KnowledgeSearch>('/knowledge/search', payload, { headers, params, timeout: 45_000 })
      if (ticket === view && id === selectedLibrary.value) search.value = data
    }
  } catch (cause) {
    if (ticket === view && id === selectedLibrary.value) failure(cause, '检索暂时不可用。')
  } finally {
    if (ticket === view) searching.value = false
  }
}

/** 回填已发布版本的关键词索引，等待状态返回后再发起检索。 */
async function indexKeywords() {
  const ticket = view
  const id = selectedLibrary.value
  const params = scope.value
  if (!canManage.value || !id || !params || indexing.value) return
  indexing.value = true
  indexNotice.value = ''
  try {
    const headers = await csrfHeaders()
    if (ticket !== view || id !== selectedLibrary.value) return
    const { data } = await http.post<{ indexed: number; remaining: number; errorCode: string | null }>(
      '/knowledge/libraries/' + id + '/keyword-index', {}, { headers, params, timeout: 55_000 })
    if (ticket === view && id === selectedLibrary.value) indexNotice.value = data.errorCode
      ? '索引服务暂不可用，可以稍后重试。' : '完成 ' + data.indexed + ' 个版本 · 待索引 ' + data.remaining + ' 个'
  } catch (cause) {
    if (ticket === view && id === selectedLibrary.value) failure(cause, '暂时无法更新关键词索引。')
  } finally {
    if (ticket === view) indexing.value = false
  }
}

function navigate(target: string) {
  if (target === 'knowledge-search') document.getElementById(target)?.focus()
  else void router.push({ name: 'dashboard', hash: '#' + target })
}

function refresh() {
  if (scope.value && !blocked.value) {
    search.value = null
    void list()
  }
}

watch(scopeKey, () => {
  clearScope()
  blocked.value = !scope.value
  void list()
}, { immediate: true, flush: 'sync' })
watch([selectedLibrary, strategy, search], () => {
  if (!search.value || debug.value?.result !== search.value) debug.value = null
}, { flush: 'post' })
watch([selectedLibrary, strategy], () => {
  debug.value = null
  search.value = null
  indexNotice.value = ''
}, { flush: 'sync' })
onMounted(() => {
  timer = window.setInterval(() => {
    if (documents.value.some(doc => doc.cleanupPending || doc.versions.some(v => v.status === 'PROCESSING' || v.status === 'UPLOADING'))) {
      void loadDocuments()
    }
  }, 900)
  window.addEventListener('focus', refresh)
})
onBeforeUnmount(() => {
  view++
  if (timer !== undefined) window.clearInterval(timer)
  window.removeEventListener('focus', refresh)
})
</script>

<template>
  <div class="app-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="navigate('dashboard-intro')" />
    <div class="app-main">
      <AppHeader title="知识中心" section="" :shop="auth.session?.shop?.name ?? '未选店铺'" :results="headerLinks" @navigate="navigate" />
      <main class="dashboard knowledge-page">
        <header class="dashboard-intro">
          <div>
            <h1>知识中心</h1>
            <p>管理企业制度、查看文档版本和检索引用。</p>
          </div>
          <span v-if="scope" class="kb-scope"><ShieldCheck :size="15" />{{ auth.session?.tenant?.name }}</span>
        </header>
        <section v-if="blocked" class="surface-card kb-notice" role="alert">当前租户、店铺或角色未授权访问知识中心。</section>
        <template v-else>
          <p v-if="error" class="kb-error" role="alert"><CircleAlert :size="16" />{{ error }}</p>
          <div class="kb-layout">
            <aside class="surface-card library-panel">
              <div class="kb-section-heading"><h2><Folder :size="17" />知识库</h2>
                <button v-if="canManage" type="button" class="kb-icon" title="新建知识库" aria-label="新建知识库" @click="openAction('library')"><Plus :size="18" /></button>
              </div>
              <p v-if="loading && !libraries.length" class="quiet">正在读取…</p>
              <p v-else-if="!libraries.length" class="quiet">暂无可访问的知识库。</p>
              <button v-for="item in libraries" :key="item.id" type="button" class="library-item"
                :class="{ chosen: item.id === selectedLibrary }" :aria-pressed="item.id === selectedLibrary"
                @click="selectLibrary(item.id)">
                <BookOpen :size="16" /><span><strong>{{ item.name }}</strong><small>{{ item.adminOnly ? '仅管理员' : '授权角色可见' }}</small></span>
              </button>
            </aside>

            <section class="surface-card document-panel" aria-labelledby="kb-library-name">
              <div class="kb-section-heading">
                <div>
                  <h2 id="kb-library-name">{{ library?.name ?? '文档库' }}</h2>
                  <p v-if="library" class="quiet">共 {{ documents.length }} 份文档</p>
                </div>
                <Button v-if="library && canManage" size="sm" @click="openAction('upload')"><Upload :size="15" />上传 PDF</Button>
              </div>
              <div v-if="library && canManage" class="audience-row">
                <span>{{ library.adminOnly ? '仅管理员可见' : '向授权角色开放' }}</span>
                <button type="button" :disabled="busy" @click="changeAudience(library)">{{ library.adminOnly ? '开放给授权角色' : '限制为仅管理员' }}</button>
              </div>
              <p v-if="!documents.length" class="empty-docs">{{ library ? '这个知识库暂时没有可见文档。' : '选择一个知识库以查看文档。' }}</p>
              <div v-else class="kb-table-scroll">
                <table class="kb-table">
                  <thead><tr><th>文档名称</th><th>最新版本</th><th>入库状态</th><th>物理页</th></tr></thead>
                  <tbody>
                    <tr v-for="doc in documents" :key="doc.id" :class="{ 'selected-row': selectedDocument === doc.id }">
                      <td><button type="button" class="doc-button" @click="selectedDocument = doc.id">
                        <FileText :size="16" />{{ doc.name }}
                      </button></td>
                      <td>{{ doc.versions[0]?.version ?? '—' }}</td>
                      <td><span class="kb-state" :class="doc.cleanupPending ? 'FAILED' : doc.versions[0]?.stage">
                        {{ doc.cleanupPending ? '待清理' : phases[doc.versions[0]?.stage ?? ''] ?? '等待入库' }}
                      </span></td>
                      <td>{{ doc.versions[0]?.pages ?? '—' }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <section v-if="current" class="doc-details" aria-label="文档详情">
                <div class="kb-section-heading">
                  <div><h3>{{ current.name }}</h3><p v-if="current.policyRegistered" class="quiet">已登记模拟补货制度</p></div>
                  <button type="button" class="kb-icon" title="关闭详情" aria-label="关闭详情" @click="selectedDocument = null"><X :size="17" /></button>
                </div>
                <ol class="versions">
                  <li v-for="version in current.versions" :key="version.id">
                    <span><strong>版本 {{ version.version }}</strong>
                      <small>{{ version.status === 'RETIRED' ? phases.RETIRED : phases[version.stage] ?? version.stage }}{{ version.pages ? ' · ' + version.pages + ' 页' : '' }}
                        {{ version.chunks ? ' · ' + version.chunks + ' 切片' : '' }}</small></span>
                    <span v-if="version.error || version.deliveryError || version.traceId" class="version-meta quiet">
                      <span v-if="version.error" class="version-issue">{{ issues[version.error] ?? '当前阶段未完成' }}</span>
                      <span v-if="version.deliveryError">消息暂未发送，等待恢复</span>
                      <span v-if="version.retryAt">预计 {{ retryClock.format(new Date(version.retryAt)) }} 起重试</span>
                      <span v-if="version.traceId" :title="version.traceId">追踪 {{ version.traceId.slice(0, 8) }} · 已领取 {{ version.attempts }} 次</span>
                    </span>
                    <span v-else class="quiet">{{ vectorLabel(version.vectorSpace) }}</span>
                    <button v-if="canManage && version.retryAllowed && version.id === current.versions[0]?.id && !current.cleanupPending"
                      class="kb-inline" type="button" :disabled="busy" @click="retry(current, version.id)">重试入库</button>
                    <button v-if="canManage && version.paidReviewRequired && version.id === current.versions[0]?.id && !current.cleanupPending"
                      class="kb-inline" type="button" :disabled="busy" @click="openAction('review')">登记核对结果</button>
                    <span v-if="active?.id === version.id" class="published"><CheckCircle2 :size="14" />当前有效</span>
                  </li>
                </ol>
                <div class="details-actions">
                  <a v-if="active && scope" :href="pdfLink(scope, active.id)" target="_blank" rel="noopener noreferrer">查看当前原文</a>
                  <button v-if="canManage && !current.cleanupPending" type="button" @click="openAction('version')">上传新版本</button>
                  <button v-if="canManage" type="button" class="delete-button" @click="openAction('delete')">{{ current.cleanupPending ? '重试清理' : '删除文档' }}</button>
                </div>
              </section>
            </section>

            <aside class="surface-card search-panel">
              <div class="kb-section-heading"><h2><Search :size="17" />检索测试</h2></div>
              <form @submit.prevent="runSearch">
                <fieldset v-if="canManage" class="strategy-switch" :disabled="searching">
                  <legend>检索策略</legend>
                  <button v-for="option in searchStrategies" :key="option.id" type="button" :aria-pressed="strategy === option.id"
                    @click="strategy = option.id">{{ option.label }}</button>
                </fieldset>
                <label class="sr-only" for="knowledge-search">检索问题</label>
                <textarea id="knowledge-search" v-model="query" maxlength="400" rows="3" placeholder="例如，补货制度的预警线是多少？" />
                <label v-if="canManage && strategy === 'REWRITE_HYBRID_RERANK'" class="trace-topic">上一轮话题（可选）
                  <input v-model="topic" maxlength="120" placeholder="输入要模拟的前文话题" />
                </label>
                <div class="search-actions">
                  <Button v-if="canManage && strategy !== 'DENSE'" size="sm" variant="outline" type="button"
                    :disabled="!library || indexing || searching" @click="indexKeywords">更新关键词索引</Button>
                  <Button size="sm" type="submit" :disabled="!library || !query.trim() || searching || indexing">
                    <LoaderCircle v-if="searching" :size="15" class="spinning" />检索当前库
                  </Button>
                </div>
                <p v-if="indexNotice" class="trace-topic" role="status">{{ indexNotice }}</p>
              </form>
              <RetrievalDebug v-if="canManage && debug && scope" :details="debug" :scope="scope" />
              <KnowledgeReferences v-if="search && scope" :result="search" :scope="scope" />
            </aside>
          </div>
        </template>
      </main>
    </div>
    <dialog ref="dialog" class="kb-dialog" aria-labelledby="kb-dialog-title">
      <form @submit.prevent="perform">
        <h2 id="kb-dialog-title">{{ action === 'library' ? '新建知识库' : action === 'delete' ? '删除文档' : action === 'review' ? '核对付费请求' : action === 'version' ? '上传新版本' : '上传 PDF' }}</h2>
        <template v-if="action === 'library'">
          <label for="kb-library-input">知识库名称</label>
          <input id="kb-library-input" v-model="name" maxlength="80" required />
          <label class="check"><input v-model="adminOnly" type="checkbox" />仅本租户管理员可见</label>
        </template>
        <p v-else-if="action === 'delete'">删除后，「{{ current?.name }}」会从搜索结果与历史引用中撤销。</p>
        <template v-else-if="action === 'review'">
          <p>请先确认原请求已结束，并获准为未保存的批次重新调用。</p>
          <label for="kb-provider-reference">账单或工单核对编号</label>
          <input id="kb-provider-reference" v-model="name" pattern="(?:BILL|TICKET)-[0-9]{8}-[0-9]{4,8}"
                 placeholder="BILL-20261201-0001" title="使用 BILL 或 TICKET、八位日期与 4 至 8 位数字流水号"
                 required autocomplete="off" />
        </template>
        <template v-else>
          <label for="kb-file">文本型 PDF，最多 10 MiB、30 页</label>
          <input id="kb-file" type="file" accept=".pdf,application/pdf" required @change="chooseFile" />
          <label v-if="action === 'upload'" class="check"><input v-model="policy" type="checkbox" />登记为模拟补货制度</label>
        </template>
        <p v-if="notice || error" class="kb-error" role="alert">{{ notice || error }}</p>
        <div class="dialog-actions">
          <Button type="button" variant="outline" @click="dialog?.close()">取消</Button>
          <Button type="submit" :disabled="busy || ((action === 'library' || action === 'review') && !name.trim()) || ((action === 'upload' || action === 'version') && !file)">
            {{ action === 'delete' ? '确认删除' : action === 'review' ? '确认并恢复入库' : '保存' }}
          </Button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.knowledge-page { max-width: 1670px; }
.kb-scope { display: inline-flex; align-items: center; gap: 7px; border: 1px solid var(--line); padding: 5px 10px; border-radius: 8px; color: var(--muted); background: white; }
.kb-layout { display: grid; align-items: start; grid-template-columns: minmax(146px, .55fr) minmax(0, 2.1fr) minmax(248px, 1.05fr); gap: 15px; }
.library-panel, .document-panel, .search-panel { min-width: 0; padding: 15px; }
.kb-section-heading { display: flex; align-items: center; justify-content: space-between; min-height: 34px; gap: 10px; margin-bottom: 9px; }
.kb-section-heading h2, .kb-section-heading h3 { display: flex; align-items: center; gap: 7px; font-size: 1.04rem; font-weight: 670; color: var(--ink); overflow-wrap: anywhere; }
.kb-icon { color: var(--brand-text); display: grid; place-items: center; width: 30px; height: 30px; border-radius: 7px; }
.kb-icon:hover { background: var(--brand-soft); }
.quiet { color: var(--muted); font-size: var(--type-small); }
.library-item { width: 100%; display: flex; align-items: start; gap: 8px; padding: 8px 7px; border: 1px solid transparent; border-radius: 8px; text-align: left; overflow-wrap: anywhere; }
.library-item svg { margin-top: 3px; flex: none; color: var(--brand-text); }
.library-item strong { display: block; font-weight: 600; }
.library-item small { display: block; color: var(--muted); }
.library-item:hover, .library-item.chosen { background: var(--brand-soft); border-color: #d9e4ff; color: var(--brand-text); }
.audience-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 6px 0; color: var(--muted); font-size: var(--type-small); }
.audience-row button, .kb-inline, .details-actions a, .details-actions button { color: var(--brand-text); font-weight: 550; }
.kb-notice, .empty-docs { padding: 28px 10px; text-align: center; color: var(--muted); }
.kb-table-scroll { max-width: 100%; overflow: auto; }
.kb-table { min-width: 360px; width: 100%; border-collapse: collapse; text-align: left; font-size: var(--type-small); }
.kb-table th, .kb-table td { padding: 10px 8px; border-bottom: 1px solid var(--line); }
.kb-table th { color: var(--muted); font-weight: 600; background: #f5f7fb; white-space: nowrap; }
.kb-table td:last-child { font-variant-numeric: tabular-nums; }
.selected-row { background: #f4f8ff; }
.doc-button { display: inline-flex; align-items: center; gap: 6px; color: var(--ink); font-weight: 560; text-align: left; overflow-wrap: anywhere; }
.doc-button svg { color: var(--brand-text); flex: none; }
.doc-button:hover { color: var(--brand-text); }
.kb-state, .published { display: inline-flex; align-items: center; gap: 4px; padding: 2px 6px; border-radius: 6px; color: #365085; background: #edf2ff; white-space: nowrap; }
.kb-state.READY, .published { background: #eaf7ee; color: #286040; }
.kb-state.FAILED { background: #fceded; color: var(--negative); }
.kb-state.RETRY_WAIT { background: #fff5db; color: #795000; }
.version-meta { display: grid; gap: 3px; min-width: 0; }
.doc-details { padding: 12px; margin-top: 14px; border: 1px solid var(--line); border-radius: 10px; }
.versions { margin-bottom: 10px; }
.versions li { display: flex; align-items: center; flex-wrap: wrap; gap: 5px 12px; padding: 7px 0; border-bottom: 1px solid var(--line); font-size: var(--type-small); }
.versions li small { margin-left: 6px; color: var(--muted); }
.version-issue, .kb-error, .details-actions .delete-button { color: var(--negative); }
.details-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px; }
.search-panel form { display: grid; gap: 9px; margin-bottom: 15px; justify-items: end; }
.strategy-switch, .search-actions { display: flex; flex-wrap: wrap; gap: 5px; }
.strategy-switch { width: 100%; padding: 5px 0; }
.strategy-switch legend, .trace-topic { font-size: var(--type-small); color: var(--muted); }
.strategy-switch button { padding: 4px 7px; border-radius: 6px; border: 1px solid var(--line); font-size: var(--type-small); }
.strategy-switch button[aria-pressed=true] { border-color: #afc5fc; color: var(--brand-text); background: #edf3ff; }
.trace-topic { width: 100%; }
.trace-topic input { width: 100%; padding: 6px; border: 1px solid var(--line); border-radius: 6px; }
.search-panel textarea, .kb-dialog input:not([type=checkbox]) { padding: 7px 9px; width: 100%; border: 1px solid var(--line-strong); border-radius: 9px; background: white; color: var(--ink); }
.kb-error { display: flex; align-items: center; gap: 6px; margin-block: 6px; }
.kb-dialog { inset: 0; margin: auto; width: min(100% - 24px, 440px); padding: 18px; border: 1px solid var(--line); border-radius: 16px; color: var(--ink); background: white; }
.kb-dialog::backdrop { background: #17234059; }
.kb-dialog h2 { font-size: 1.13rem; font-weight: 680; margin-bottom: 11px; }
.kb-dialog label { display: block; margin-bottom: 5px; }
.kb-dialog .check { display: flex; align-items: center; gap: 7px; margin-top: 10px; }
.dialog-actions { display: flex; gap: 8px; justify-content: end; margin-top: 15px; }
.spinning { animation: spin 1s linear infinite; }
@keyframes spin { to { transform: rotate(360deg); } }
@media (max-width: 1200px) { .kb-layout { grid-template-columns: minmax(135px,.55fr) minmax(0,2fr); } .search-panel { grid-column: 2; } }
@media (max-width: 640px) { .kb-layout { grid-template-columns: minmax(0,1fr); } .search-panel { grid-column: 1; } }
@media (prefers-reduced-motion: reduce) { .spinning { animation: none; } }
</style>

