<script setup lang="ts">
import { ClipboardCheck, FileClock, RefreshCw } from 'lucide-vue-next'
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button } from '@/components/ui/button'
import { useAuthStore } from '@/features/iam/authStore'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import { http } from '@/shared/http'
import ReplenishmentFacts from './ReplenishmentFacts.vue'
import { auditActions, executionError, executionPath, mutateDraft, stages, timeLabel, type Draft } from './contracts'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const scope = computed(() => {
  const actor = auth.session
  return actor?.shop && actor.tenant && actor.permissions.includes('replenishment:read')
    ? { tenantId: actor.tenant.id, shopId: actor.shop.id } : null
})
const scopeKey = computed(() => scope.value && auth.session
  ? [auth.session.userId, scope.value.tenantId, scope.value.shopId, ...[...auth.session.permissions].sort()].join('/') : '')
const selected = computed(() => typeof route.query.draft === 'string' ? route.query.draft : '')
const rows = shallowRef<Draft[]>([])
const current = shallowRef<Draft | null>(null)
const collapsed = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const modal = ref<HTMLDialogElement>()
const operation = ref<'APPROVE' | 'REJECT' | 'RECOVER' | 'RETRY'>('APPROVE')
const reason = ref('')
let view = 0

const labels = { APPROVE: '确认批准', REJECT: '确认驳回', RECOVER: '核对原执行', RETRY: '授权重试一次' }
const shortcuts = [{ id: 'execution', label: '补货执行中心', detail: '查阅草案与回执', target: 'replenishment-heading' }]

function home() { void router.push({ name: 'dashboard' }) }
function select(id: string) { void router.replace({ name: 'execution', query: { draft: id } }) }
function focusHeading() { document.getElementById('replenishment-heading')?.focus() }

/** 同时读取列表和当前草案。切换身份、店铺或草案后丢弃旧响应。 */
async function load(ticket = view) {
  const params = scope.value
  if (!params) return
  const id = selected.value
  loading.value = true
  error.value = ''
  try {
    const { data } = await http.get<Draft[]>(executionPath, { params })
    if (ticket !== view) return
    rows.value = data
    if (id) {
      const detail = await http.get<Draft>(executionPath + '/' + encodeURIComponent(id), { params })
      if (ticket === view) current.value = detail.data
    }
  } catch (cause) {
    if (ticket === view) {
      current.value = null
      error.value = executionError(cause, '暂时无法读取草案，请重试。')
    }
  } finally {
    if (ticket === view) loading.value = false
  }
}

function ask(action: typeof operation.value) {
  if (!current.value?.actions.includes(action)) return
  operation.value = action
  reason.value = ''
  error.value = ''
  modal.value?.showModal()
}

async function commit() {
  const target = current.value
  const params = scope.value
  const action = operation.value
  const ticket = view
  if (!target || !params || busy.value || !target.actions.includes(action)
    || (action === 'REJECT' && !reason.value.trim())) return
  busy.value = true
  error.value = ''
  try {
    const decision = action === 'APPROVE' || action === 'REJECT'
    const result = await mutateDraft('/' + target.id + (decision ? '/decision' : '/recover'), params,
      decision ? { approve: action === 'APPROVE', revision: target.revision, reason: reason.value.trim() } : { retry: action === 'RETRY' })
    if (ticket !== view) return
    current.value = result
    modal.value?.close()
    await load(ticket)
  } catch (cause) {
    if (ticket === view) {
      modal.value?.close()
      error.value = executionError(cause, '本次结果暂不可读。刷新草案可查询原批准版本。')
    }
  } finally {
    if (ticket === view) busy.value = false
  }
}

watch([scopeKey, selected], () => {
  const ticket = ++view
  modal.value?.close()
  current.value = null
  rows.value = []
  error.value = ''
  busy.value = loading.value = false
  void load(ticket)
}, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { view++; modal.value?.close() })
</script>

<template>
  <div class="app-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="home" />
    <div class="app-main">
      <AppHeader title="执行中心" section="" :shop="auth.session?.shop?.name ?? '未选店铺'" :results="shortcuts"
        @navigate="focusHeading" />
      <main class="dashboard execution-page">
        <header class="dashboard-intro">
          <div><h1 id="replenishment-heading" tabindex="-1">补货执行中心</h1>
            <p>{{ auth.session?.shop?.name ?? '未选店铺' }} · 模拟补货</p></div>
          <Button v-if="scope" variant="outline" type="button" :disabled="loading || busy" @click="load()">
            <RefreshCw :size="15" />刷新
          </Button>
        </header>
        <section v-if="!scope" class="surface-card execution-panel" role="alert">当前店铺的补货权限未开通。</section>
        <template v-else>
          <p v-if="error" class="execution-error" role="alert">{{ error }}</p>
          <div class="execution-grid">
            <aside class="surface-card execution-panel" aria-label="店铺草案">
              <h2><FileClock :size="18" />补货草案</h2>
              <p v-if="loading && !rows.length" class="muted" role="status">正在读取…</p>
              <p v-else-if="!rows.length" class="muted">暂无已提交草案。可从 AI 对话预览并确认提交。</p>
              <ul v-else class="draft-list">
                <li v-for="row in rows" :key="row.id">
                  <button class="draft-row" type="button" :aria-pressed="selected === row.id" @click="select(row.id)">
                    <span><strong>{{ row.proposal.sku }}</strong><small>{{ row.proposal.quantity }} 件 · {{ row.id.slice(0, 8) }}</small></span>
                    <span class="stage" :data-state="row.state">{{ stages[row.state] }}</span>
                  </button>
                </li>
              </ul>
            </aside>
            <section class="surface-card execution-panel">
              <template v-if="current">
                <div class="draft-heading"><h2><ClipboardCheck :size="18" />{{ current.proposal.sku }} 补货草案</h2>
                  <span class="stage" :data-state="current.state">{{ stages[current.state] }}</span></div>
                <p class="muted draft-id">草案 {{ current.id }}</p>
                <p class="muted">状态版本 {{ current.revision }}<template v-if="current.expiresAt"> · 有效至 {{ timeLabel(current.expiresAt) }}（北京时间）</template></p>
                <ReplenishmentFacts :draft="current" :scope="scope" />
                <p v-if="current.reason" class="status-reason">{{ current.reason }}</p>
                <div v-if="current.receipt" class="receipt">
                  <strong>{{ current.state === 'EXECUTED' ? '模拟补货单 · 待到货' : '已找到原单 · 结果待核对' }}</strong>
                  <span>{{ current.receipt.number }}</span>
                  <small>{{ current.receipt.quantity }} 件 · {{ timeLabel(current.receipt.createdAt) }} · 批准版本 {{ current.approvedVersion }}</small>
                </div>
                <div class="execution-actions">
                  <Button v-if="current.actions.includes('APPROVE')" type="button" @click="ask('APPROVE')">批准并模拟建单</Button>
                  <Button v-if="current.actions.includes('REJECT')" variant="outline" type="button" @click="ask('REJECT')">驳回</Button>
                  <Button v-if="current.actions.includes('RECOVER')" variant="outline" type="button" @click="ask('RECOVER')">核对原执行</Button>
                  <Button v-if="current.actions.includes('RETRY')" variant="outline" type="button" @click="ask('RETRY')">授权重试</Button>
                </div>
                <div v-if="current.audit.length" class="audit">
                  <h3>执行审计</h3>
                  <ol>
                    <li v-for="(entry, index) in current.audit" :key="index">
                      <strong>{{ auditActions[entry.actionCode] ?? entry.actionCode }}</strong>
                      <span>人员 {{ entry.actorId }} · {{ timeLabel(entry.createdAt) }}</span>
                      <p v-if="entry.note">{{ entry.note }}</p>
                    </li>
                  </ol>
                </div>
              </template>
              <p v-else class="muted">{{ loading ? '正在读取草案…' : '选择草案以查看审批状态、证据和回执。' }}</p>
            </section>
          </div>
        </template>
      </main>
    </div>
    <dialog ref="modal" class="execution-modal" aria-labelledby="decision-heading" @cancel.prevent="!busy && modal?.close()">
      <h2 id="decision-heading">{{ labels[operation] }}</h2>
      <p v-if="current" class="muted">{{ current.proposal.sku }} · {{ current.proposal.quantity }} 件 · {{ current.proposal.policyVersion }}</p>
      <p v-if="operation === 'APPROVE'">批准后系统会重新核验权限、政策和库存，再创建模拟待到货单。</p>
      <label v-if="operation === 'REJECT'">驳回原因
        <textarea v-model="reason" maxlength="240" rows="3" placeholder="说明需要补充的证据或条件"></textarea>
      </label>
      <footer class="execution-actions">
        <Button variant="outline" type="button" :disabled="busy" @click="modal?.close()">取消</Button>
        <Button type="button" :disabled="busy || operation === 'REJECT' && !reason.trim()" @click="commit">
          {{ busy ? '处理中…' : labels[operation] }}
        </Button>
      </footer>
    </dialog>
  </div>
</template>

<style scoped>
.execution-page { display: grid; gap: 16px; }
.execution-grid { display: grid; grid-template-columns: minmax(230px, 1fr) minmax(0, 2.35fr); align-items: start; gap: 16px; }
.execution-panel { display: grid; gap: 13px; min-width: 0; padding: 16px; }
h2 { display: flex; align-items: center; gap: 7px; font-size: 1.08rem; font-weight: 680; }
h2 svg { color: var(--brand-text); }
.muted, small { color: var(--muted); font-size: var(--type-small); }
.draft-list { display: grid; gap: 6px; }
.draft-row { display: flex; width: 100%; align-items: center; gap: 7px; justify-content: space-between; text-align: left;
  padding: 8px 10px; border: 1px solid var(--line); border-radius: 10px; }
.draft-row:hover, .draft-row[aria-pressed=true] { background: #f1f5ff; border-color: #bdccf7; }
.draft-row small { display: block; }
.draft-heading, .execution-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.draft-heading { justify-content: space-between; }
.draft-id, .receipt span { overflow-wrap: anywhere; }
.stage { white-space: nowrap; padding: 3px 7px; border-radius: 6px; background: #edf2ff; color: #294ca0; font-size: var(--type-small); }
.stage[data-state='EXECUTED'], .receipt { background: #edf8f4; color: #20634e; }
.stage[data-state='INVALIDATED'], .stage[data-state='REJECTED'], .stage[data-state='VERIFYING'] { background: #fff2e9; color: #94451e; }
.status-reason { color: var(--muted); padding: 9px 11px; border-radius: 8px; background: #f6f7fa; }
.receipt { display: grid; gap: 4px; padding: 11px 13px; border-radius: 10px; }
.audit h3 { font-size: .98rem; font-weight: 670; margin-bottom: 6px; }
.audit li { display: grid; gap: 3px; padding-block: 7px; border-top: 1px solid var(--line); }
.audit li span { color: var(--muted); font-size: var(--type-small); }
.execution-error { color: var(--negative); }
.execution-modal { inset: 0; margin: auto; width: min(100% - 26px, 460px); padding: 18px;
  border: 1px solid var(--line); border-radius: 16px; background: white; color: var(--ink); }
.execution-modal::backdrop { background: #17234059; }
.execution-modal p { margin-block: 8px; }
textarea { display: block; width: 100%; padding: 7px 9px; border: 1px solid var(--line-strong); border-radius: 8px; }
footer { justify-content: flex-end; margin-top: 15px; }
@media (max-width: 820px) { .execution-grid { grid-template-columns: 1fr; } }
</style>
