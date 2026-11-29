<script setup lang="ts">
import axios from 'axios'
import type { EChartsOption } from 'echarts'
import { Activity, RefreshCw } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import EChartCanvas from '@/components/business/EChartCanvas.vue'
import { Button } from '@/components/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select'
import { csrfHeaders, useAuthStore } from '@/features/iam/authStore'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import { http } from '@/shared/http'

type Mode = 'FIXED' | 'AUTO' | 'MANUAL'
interface Policy { mode: Mode; modelKey: string; autoExperimental: boolean }
interface ModelSpec {
  key: string; provider: string; modelId: string; endpoint: string | null; contextTokens: number; timeoutSeconds: number
  enabled: boolean; priority: number; fallback: string; routeApproved: boolean; simulated: boolean
  capability: { tools: boolean; structured: boolean; streaming: boolean }
  price: { version: string; currency: string; input: number; output: number; cachedInput: number }
}
interface Tokens { input: number | null; output: number | null; cached: number | null; unknownCalls: number }
interface Cost { currency: string; amount: number }
interface TraceRow { id: string; origin: string; state: string; startedAt: string; elapsedMs: number | null }
interface Stage {
  stage: string; label: string | null; startedAt: string; elapsedMs: number; state: string; reason: string | null; detail: string | null
}
interface Call {
  kind: string; providerCode: string; modelId: string; simulated: boolean; status: string; reason: string | null
  inputTokens: number | null; outputTokens: number | null; cachedTokens: number | null
  estimatedCost: number | null; currency: string; priceVersion: string; elapsedMs: number | null; startedAt: string
}
interface Overview {
  models: { spec: ModelSpec; available: boolean }[]; policy: Policy; simulated: boolean; truncated: boolean
  summary: { calls: number; successes: number; tokens: Tokens; costs: Cost[]; p50Ms: number | null; p95Ms: number | null; fallbacks: number }
  trend: { date: string; tokens: Tokens; costs: Cost[] }[]; traces: TraceRow[]
}
interface Trace { request: TraceRow; stages: Stage[]; calls: Call[] }
interface RouteDecision { selected: string | null; fallback: string | null; complexity: number; candidates: { key: string; eligible: boolean; reason: string }[] }

const modes: Record<Mode, string> = { FIXED: '固定模型', AUTO: '自动路由 · 实验', MANUAL: '授权手动选择' }
const shortcuts = [{ id: 'governance', label: '模型治理', detail: '配置、调用统计与追踪', target: 'governance-heading' }]
const auth = useAuthStore()
const router = useRouter()
const collapsed = ref(false)
const channel = ref('provider')
const overview = shallowRef<Overview>()
const trace = shallowRef<Trace>()
const selected = ref('')
const traceLoading = ref(false)
const mode = ref<Mode>('FIXED')
const modelKey = ref('')
const busy = ref(false)
const loading = ref(false)
const error = ref('')
let view = 0
let traceView = 0

const scope = computed(() => {
  const actor = auth.session
  return auth.mode === 'local' && actor?.tenant && actor.shop && actor.permissions.includes('governance:manage')
    ? { tenantId: actor.tenant.id, shopId: actor.shop.id } : null
})
const scopeKey = computed(() => scope.value && auth.session ? `${auth.session.userId}/${scope.value.tenantId}/${scope.value.shopId}` : '')
const summary = computed(() => overview.value?.summary)
const available = computed(() => overview.value?.models.filter(item => item.available && item.spec.capability.tools && item.spec.capability.structured) ?? [])
const routeStage = computed(() => trace.value?.stages.find(stage => stage.stage === 'ROUTE'))
const routed = computed(() => {
  const detail = routeStage.value?.detail
  return detail ? JSON.parse(detail) as RouteDecision : null
})
const actualModel = computed(() => trace.value?.calls.filter(call => call.kind === 'CHAT' && call.status !== 'NOT_SENT').at(-1)?.modelId)

const formatter = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 0 })
const clock = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3, hour12: false })
function count(value: number | null | undefined) { return value == null ? '—' : formatter.format(value) }
function duration(value: number | null) { return value == null ? '—' : `${count(value)} ms` }
function cost(value: number, currency: string) { return `${currency} ${value.toLocaleString('en-US', { maximumFractionDigits: 10 })}` }
function at(time: string) { return clock.format(new Date(time)) }
function focusHeading() { document.getElementById('governance-heading')?.focus() }

/** 异步返回只写入当前视图。店铺、租户及展示口径切换即清理旧数据。 */
async function load() {
  const params = scope.value
  if (!params) return
  const ticket = ++view
  loading.value = true
  error.value = ''
  try {
    const { data } = await http.get<Overview>('/governance/overview', { params: { ...params, simulated: channel.value === 'fixture' } })
    if (ticket !== view) return
    overview.value = data
    mode.value = data.policy.mode
    modelKey.value = data.policy.modelKey
  } catch (cause) {
    if (ticket === view) showError(cause)
  } finally {
    if (ticket === view) loading.value = false
  }
}

async function openTrace(id: string) {
  const params = scope.value
  if (!params) return
  const ticket = ++traceView
  trace.value = undefined
  selected.value = id
  traceLoading.value = true
  error.value = ''
  try {
    const { data } = await http.get<Trace>('/governance/traces/' + encodeURIComponent(id), { params })
    if (ticket === traceView) trace.value = data
  } catch (cause) {
    if (ticket === traceView) showError(cause)
  } finally {
    if (ticket === traceView) traceLoading.value = false
  }
}

function showError(cause: unknown) {
  const status = axios.isAxiosError(cause) ? cause.response?.status : null
  if (status === 401 || status === 403) {
    overview.value = trace.value = undefined
    selected.value = ''
    traceView++
    void auth.readSession().catch(() => {})
  }
  error.value = status === 401 || status === 403 ? '当前会话或店铺的治理权限已失效。' : '暂时无法取得最新结果，请刷新后再试。'
}

async function save() {
  const params = scope.value
  if (!params || busy.value || !available.value.some(item => item.spec.key === modelKey.value)) return
  busy.value = true
  const ticket = view
  try {
    const headers = await csrfHeaders()
    if (view !== ticket) return
    await http.put('/governance/policy', { ...params, mode: mode.value, modelKey: modelKey.value }, { headers })
    if (view === ticket) await load()
  } catch (cause) {
    if (view === ticket) showError(cause)
  } finally {
    if (scope.value === params) busy.value = false
  }
}

const currencies = computed(() => [...new Set(overview.value?.trend.flatMap(day => day.costs.map(item => item.currency)) ?? [])])
function lineOption(unit: string, values: (number | null)[], color: string): EChartsOption {
  return {
    animation: false, color: [color], grid: { left: 10, right: 16, top: 20, bottom: 12, containLabel: true },
    tooltip: { trigger: 'axis', valueFormatter: value => `${value} ${unit}` },
    xAxis: { type: 'category', data: overview.value?.trend.map(day => day.date.slice(5)), axisLabel: { color: '#475569' } },
    yAxis: { type: 'value', axisLabel: { color: '#475569' }, splitLine: { lineStyle: { color: '#e9edf4' } } },
    series: [{ type: 'line', data: values, symbolSize: 7, lineStyle: { width: 2 } }],
  }
}
const tokenTrend = computed(() => lineOption('Token', overview.value?.trend.map(day => day.tokens.input === null || day.tokens.output === null
  ? null : day.tokens.input + day.tokens.output) ?? [], '#3465ff'))
function costTrend(currency: string) {
  return lineOption(currency, overview.value?.trend.map(day => day.costs.find(item => item.currency === currency)?.amount ?? null) ?? [], '#176b60')
}

/** 回到标签页后刷新权限和展示，避免保留已撤权店铺的时间线。 */
function recheck() {
  if (!scope.value) return
  const id = selected.value
  void load()
  if (id) void openTrace(id)
}

watch([scopeKey, channel], () => {
  ++view
  ++traceView
  overview.value = trace.value = undefined
  selected.value = error.value = ''
  busy.value = loading.value = traceLoading.value = false
  void load()
}, { immediate: true, flush: 'sync' })
onMounted(() => window.addEventListener('focus', recheck))
onBeforeUnmount(() => {
  window.removeEventListener('focus', recheck)
  ++view
  ++traceView
})
</script>

<template>
  <div class="app-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="router.push({ name: 'dashboard' })" />
    <div class="app-main">
      <AppHeader title="治理与观测" section="" :shop="auth.session?.shop?.name ?? '未选店铺'" :results="shortcuts"
        @navigate="focusHeading" />
      <main class="dashboard governance-page">
        <header class="dashboard-intro">
          <div><h1 id="governance-heading" tabindex="-1">模型治理</h1><p>{{ auth.session?.shop?.name }} · 最近 7 天</p></div>
          <Button v-if="scope" variant="outline" :disabled="loading || busy" @click="load"><RefreshCw :size="15" />刷新</Button>
        </header>
        <p v-if="!scope" class="surface-card panel" role="alert">需要当前店铺的模型治理权限。</p>
        <p v-if="error" class="surface-card panel warning" role="alert">{{ error }}</p>
        <p v-if="loading && !overview" class="surface-card panel" role="status">正在读取计量记录…</p>
        <template v-if="overview && summary">
          <section class="surface-card panel" aria-labelledby="policy-heading">
            <div class="section-title"><h2 id="policy-heading">模型目录与路由</h2><span class="tag">{{ modes[overview.policy.mode] }}</span></div>
            <form class="policy" @submit.prevent="save">
              <label>路由模式
                <Select v-model="mode"><SelectTrigger aria-label="路由模式"><SelectValue /></SelectTrigger>
                  <SelectContent><SelectItem v-for="(label, key) in modes" :key="key" :value="key">{{ label }}</SelectItem></SelectContent>
                </Select>
              </label>
              <label>首选模型
                <Select v-model="modelKey"><SelectTrigger aria-label="首选模型"><SelectValue placeholder="选择可用模型" /></SelectTrigger>
                  <SelectContent><SelectItem v-for="item in available" :key="item.spec.key" :value="item.spec.key">{{ item.spec.modelId }}</SelectItem></SelectContent>
                </Select>
              </label>
              <Button type="submit" :disabled="busy || loading || !available.some(item => item.spec.key === modelKey)">保存租户策略</Button>
            </form>
            <div class="table-scroll">
              <table><thead><tr><th>模型 / 供应商</th><th>能力</th><th>上下文 / 超时</th><th>优先级 / 备选</th><th>每百万 Token 计价</th><th>状态</th></tr></thead>
                <tbody><tr v-for="{ spec, available: ready } in overview.models" :key="spec.key">
                  <td><strong>{{ spec.modelId }}</strong><small :title="spec.endpoint ?? undefined">{{ spec.provider }}{{ spec.simulated ? ' · 测试' : '' }}</small></td>
                  <td>{{ [spec.capability.tools && '工具', spec.capability.structured && '结构化', spec.capability.streaming && '流式'].filter(Boolean).join(' · ') || '—' }}</td>
                  <td>{{ count(spec.contextTokens) }} Token / {{ spec.timeoutSeconds }} s</td>
                  <td>{{ spec.priority }} / {{ spec.fallback || '—' }}<small v-if="!spec.routeApproved">待验证自动路由</small></td>
                  <td>{{ cost(spec.price.input, spec.price.currency) }} 输入 / {{ cost(spec.price.output, spec.price.currency) }} 输出<small>缓存 {{ cost(spec.price.cachedInput, spec.price.currency) }} · {{ spec.price.version }}</small></td>
                  <td><span class="tag" :data-good="ready">{{ ready ? '可用' : spec.enabled ? '暂不可用' : '未启用' }}</span></td>
                </tr></tbody>
              </table>
            </div>
          </section>
          <div class="section-title report-title"><h2>调用与费用</h2>
            <div class="channels" aria-label="计量来源">
              <button v-for="item in [{ id: 'provider', label: '供应商调用' }, { id: 'fixture', label: '本地测试' }]" :key="item.id"
                type="button" :aria-pressed="channel === item.id" @click="channel = item.id">{{ item.label }}</button>
            </div>
          </div>
          <p v-if="overview.truncated" class="warning">调用指标基于近 10,000 条记录。降级次数为当前七天内的总计。</p>
          <div class="metrics">
            <section class="surface-card panel"><small>调用次数</small><strong>{{ count(summary.calls) }}</strong><span>降级 {{ count(summary.fallbacks) }} 次</span></section>
            <section class="surface-card panel"><small>成功率</small><strong>{{ summary.calls ? (100 * summary.successes / summary.calls).toFixed(1) + '%' : '—' }}</strong><span>{{ count(summary.successes) }} 次成功</span></section>
            <section class="surface-card panel"><small>模型 P50 / P95</small><strong>{{ duration(summary.p50Ms) }} / {{ duration(summary.p95Ms) }}</strong><span>按已完成调用计算</span></section>
            <section class="surface-card panel"><small>已知 Token</small><strong>{{ count(summary.tokens.input) }} / {{ count(summary.tokens.output) }}</strong><span>输入 / 输出 · 未知 {{ summary.tokens.unknownCalls }} 次</span></section>
          </div>
          <div v-if="summary.calls > 0" class="trends">
            <section class="surface-card panel"><h2>Token 趋势</h2><p>已知输入与输出，按日汇总</p>
              <EChartCanvas v-if="summary.tokens.input !== null" class="chart" :options="tokenTrend" /><p v-else>暂无已知用量。</p></section>
            <section v-for="currency in currencies" :key="currency" class="surface-card panel"><h2>费用估算 · {{ currency }}</h2>
              <p>{{ cost(summary.costs.find(item => item.currency === currency)?.amount ?? 0, currency) }}{{ overview.simulated ? ' · 测试计价' : ' · 依据本应用计价快照' }}</p>
              <EChartCanvas class="chart" :options="costTrend(currency)" />
            </section>
            <section v-if="!currencies.length" class="surface-card panel"><h2>费用估算</h2><p>供应商未返回完整计量，暂无估算数据。</p></section>
          </div>
          <p v-else class="surface-card panel muted">当前店铺在该计量模式下暂无调用记录。</p>
          <div class="trace-grid">
            <section class="surface-card panel"><div class="section-title"><h2>最近追踪</h2><Activity :size="17" /></div>
              <p v-if="!overview.traces.length" class="muted">暂无请求记录。</p>
              <div v-else class="trace-list">
                <button v-for="item in overview.traces" :key="item.id" class="trace-row" type="button" :aria-pressed="selected === item.id" @click="openTrace(item.id)">
                  <span><strong>{{ item.origin }} · {{ item.id.slice(0, 8) }}</strong><small>{{ at(item.startedAt) }}</small></span>
                  <span class="tag">{{ item.state }}</span>
                </button>
              </div>
            </section>
            <section class="surface-card panel"><h2>请求时间线</h2>
              <p v-if="!trace" class="muted">{{ traceLoading ? '正在加载所选请求…' : '选择一条请求查看阶段和用量。' }}</p>
              <template v-else>
                <p class="trace-id">{{ trace.request.id }} · {{ duration(trace.request.elapsedMs) }}</p>
                <div v-if="routed" class="decision">
                  <strong>{{ routeStage?.reason }} · 首选 {{ routed.selected ?? '—' }} · 实际 {{ actualModel ?? '—' }}</strong>
                  <p>复杂度 {{ routed.complexity }} · 备选 {{ routed.fallback ?? '—' }}</p>
                  <span v-for="candidate in routed.candidates" :key="candidate.key" class="tag" :data-good="candidate.eligible">{{ candidate.key }} · {{ candidate.reason }}</span>
                </div>
                <ol class="timeline"><li v-for="(step, index) in trace.stages" :key="index">
                  <div><strong>{{ step.stage }}</strong> {{ step.label }}<small>{{ at(step.startedAt) }}<template v-if="step.reason"> · {{ step.reason }}</template></small></div>
                  <div><span class="tag" :data-good="step.state === 'OK'">{{ step.state }}</span><small>{{ duration(step.elapsedMs) }}</small></div>
                </li></ol>
                <div v-if="trace.calls.length" class="table-scroll">
                  <table><thead><tr><th>调用</th><th>Token 入 / 出 / 缓存</th><th>估算费用</th><th>结果</th></tr></thead>
                    <tbody><tr v-for="(call, index) in trace.calls" :key="index">
                      <td>{{ call.kind }} · {{ call.providerCode }}<small>{{ call.modelId }}{{ call.simulated ? ' · 测试' : '' }}</small></td>
                      <td>{{ [call.inputTokens, call.outputTokens, call.cachedTokens].map(count).join(' / ') }}</td>
                      <td>{{ call.estimatedCost == null ? '未知' : cost(call.estimatedCost, call.currency) }}<small>{{ call.priceVersion }}</small></td>
                      <td>{{ call.status }} · {{ duration(call.elapsedMs) }}<small v-if="call.reason">{{ call.reason }}</small></td>
                    </tr></tbody>
                  </table>
                </div>
              </template>
            </section>
          </div>
        </template>
      </main>
    </div>
  </div>
</template>

<style scoped>
.governance-page { display: grid; gap: 18px; }
.panel { padding: 18px 20px; min-width: 0; }
.panel h2, .section-title h2 { margin: 0; font-size: 16px; font-weight: 650; }
.panel p { margin: 8px 0 0; }
.section-title { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.policy { display: flex; align-items: end; flex-wrap: wrap; gap: 12px; margin: 16px 0; }
.policy label { min-width: 180px; display: grid; gap: 6px; font-size: 13px; }
.metrics, .trends, .trace-grid { display: grid; gap: 16px; }
.metrics { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.metrics > section { display: grid; gap: 6px; }
.metrics strong { font-size: 21px; font-variant-numeric: tabular-nums; }
.metrics span, .panel small, .muted { color: var(--muted-foreground); font-size: 12px; }
.panel small { display: block; margin-top: 3px; }
.trends { grid-template-columns: repeat(auto-fit, minmax(min(260px,100%), 1fr)); }
.trends .chart { width: 100%; height: 184px; }
.trace-grid { grid-template-columns: minmax(250px, 1fr) minmax(0, 2fr); align-items: start; scroll-margin-top: 76px; }
.trace-list { max-height: 620px; margin-top: 10px; overflow: auto; overscroll-behavior: contain; }
.trace-row { display: flex; width: 100%; align-items: center; justify-content: space-between; text-align: left; border-bottom: 1px solid var(--border); padding: 10px 3px; }
.trace-row[aria-pressed=true] { color: var(--brand-text); background: var(--brand-soft); }
.tag { display: inline-flex; padding: 3px 7px; border-radius: 6px; font-size: 11px; color: #475569; background: #eef1f6; }
.tag[data-good=true] { color: #166451; background: #e6f3ee; }
.warning { color: #9b3d23; }
.channels { display: flex; gap: 4px; padding: 3px; background: #e9edf4; border-radius: 8px; }
.channels button { padding: 5px 10px; border-radius: 6px; font-size: 13px; }
.channels button[aria-pressed=true] { color: var(--brand-text); background: white; }
.table-scroll { overflow: auto; }
table { width: 100%; border-collapse: collapse; font-size: 13px; text-align: left; font-variant-numeric: tabular-nums; }
th, td { padding: 9px 7px; border-bottom: 1px solid var(--border); }
th { font-weight: 600; white-space: nowrap; }
.trace-id { color: #475569; overflow-wrap: anywhere; font-family: ui-monospace, monospace; font-size: 12px; }
.decision { background: #f4f6fa; border-radius: 10px; margin: 12px 0; padding: 12px; }
.decision .tag { margin: 8px 6px 0 0; }
.timeline { list-style: none; padding: 0; margin: 10px 0; font-size: 13px; }
.timeline li { display: flex; justify-content: space-between; align-items: center; gap: 8px; padding: 8px 0 8px 12px; border-left: 2px solid #d9e4fd; border-bottom: 1px solid var(--border); }
@media (max-width: 1100px) { .metrics { grid-template-columns: repeat(2, minmax(0,1fr)); } }
@media (max-width: 720px) { .trace-grid { grid-template-columns: 1fr; } .policy label { flex: 1; } }
</style>
