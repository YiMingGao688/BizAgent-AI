<script setup lang="ts">
import axios from 'axios'
import { ChevronLeft, ChevronRight, Database, Search, X } from 'lucide-vue-next'
import { computed, onBeforeUnmount, reactive, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { AcceptableValue } from 'reka-ui'
import { currency, quantity } from '@/components/business/format'
import { Button } from '@/components/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select'
import { useAuthStore } from '@/features/iam/authStore'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import { http } from '@/shared/http'
import { badgeTone, dateTime, labels, ledgers,
  type Category, type LedgerDetail, type LedgerKind, type LedgerRow, type Page } from './ledger'

const props = defineProps<{ kind: LedgerKind }>()
const auth = useAuthStore()
const router = useRouter()
const meta = computed(() => ledgers[props.kind])
const shop = computed(() => auth.session?.shop?.name ?? '未选店铺')
const scope = computed(() => {
  const session = auth.session
  return auth.mode === 'local' && session?.tenant && session.shop
    ? { tenantId: session.tenant.id, shopId: session.shop.id, userId: session.userId }
    : null
})
const scopeKey = computed(() => {
  const saved = scope.value
  return props.kind + '/' + (saved ? [saved.userId, saved.tenantId, saved.shopId].join('/') : '')
})
const collapsed = ref(false)
const page = ref(1)
const size = 10
const total = ref(0)
const items = shallowRef<LedgerRow[]>([])
const categories = shallowRef<Category[]>([])
const phase = ref<'loading' | 'ready' | 'forbidden' | 'error'>('loading')
const filters = reactive({ keyword: '', state: '', categoryId: '', from: '', to: '' })
const applied = shallowRef({ ...filters })
const filterError = ref('')
const pages = computed(() => Math.max(1, Math.ceil(total.value / size)))

/** 下拉以哨兵值表示“不筛选”，查询参数仍按空字符串省略，避免空 value 在列表中被当作未选中。 */
const ALL = 'all'

function setCategory(value: AcceptableValue) {
  filters.categoryId = value === ALL || value == null ? '' : String(value)
}

function setState(value: AcceptableValue) {
  filters.state = value === ALL || value == null ? '' : String(value)
}

const drawer = ref<HTMLDialogElement | null>(null)
const detail = shallowRef<LedgerDetail | null>(null)
const detailPhase = ref<'loading' | 'ready' | 'error' | 'forbidden' | 'missing'>('loading')
const headerResults = computed(() => [
  { id: 'ledger-search', label: meta.value.title, detail: meta.value.placeholder, target: 'ledger-keyword' },
  { id: 'dashboard', label: '经营工作台', detail: '查看经营指标和异常提醒', target: 'dashboard-intro' },
])
let listRequest: AbortController | undefined
let detailRequest: AbortController | undefined

function authorizedScope() {
  return auth.session?.permissions.includes(meta.value.permission) ? scope.value : null
}

/** 切换店铺或页面后立即清空旧结果。迟到的响应只能写入它所属的请求。 */
async function load(includeCategories = false) {
  listRequest?.abort()
  listRequest = undefined
  items.value = []
  const current = authorizedScope()
  if (!current) {
    phase.value = 'forbidden'
    total.value = 0
    return
  }
  const request = new AbortController()
  listRequest = request
  const kind = props.kind
  const { tenantId, shopId } = current
  const search = applied.value
  phase.value = 'loading'
  try {
    const [listing, options] = await Promise.all([
      http.get<Page<LedgerRow>>('/business/' + kind, {
        params: {
          tenantId, shopId, page: page.value, size,
          keyword: search.keyword || undefined, state: search.state || undefined,
          categoryId: kind === 'products' && search.categoryId ? search.categoryId : undefined,
          from: kind === 'orders' && search.from ? search.from : undefined,
          to: kind === 'orders' && search.to ? search.to : undefined,
        },
        signal: request.signal,
      }),
      includeCategories && kind === 'products'
        ? http.get<Category[]>('/business/categories', { params: { tenantId, shopId }, signal: request.signal })
        : null,
    ])
    if (listRequest !== request) return
    items.value = listing.data.items
    total.value = listing.data.total
    if (options) categories.value = options.data
    phase.value = 'ready'
  } catch (error) {
    if (listRequest !== request) return
    total.value = 0
    phase.value = responseStatus(error) === 403 ? 'forbidden' : 'error'
  } finally {
    if (listRequest === request) listRequest = undefined
  }
}

function responseStatus(error: unknown) {
  return axios.isAxiosError(error) ? error.response?.status : undefined
}

function search() {
  filterError.value = ''
  if (props.kind === 'orders' && filters.from && filters.to && filters.from > filters.to) {
    filterError.value = '开始日期不能晚于结束日期。'
    return
  }
  page.value = 1
  applied.value = { ...filters, keyword: filters.keyword.trim() }
  void load()
}

function resetFilters() {
  Object.assign(filters, { keyword: '', state: '', categoryId: '', from: '', to: '' })
  search()
}

function move(to: number) {
  if (phase.value !== 'ready' || to < 1 || to > pages.value) return
  page.value = to
  void load()
}

async function openDetail(id: number) {
  const current = authorizedScope()
  if (!current || !drawer.value) return
  detailRequest?.abort()
  const request = new AbortController()
  detailRequest = request
  detail.value = null
  detailPhase.value = 'loading'
  const { tenantId, shopId } = current
  drawer.value.showModal()
  try {
    const { data } = await http.get<LedgerDetail>('/business/' + props.kind + '/' + id, {
      params: { tenantId, shopId }, signal: request.signal,
    })
    if (detailRequest !== request) return
    detail.value = data
    detailPhase.value = 'ready'
  } catch (error) {
    if (detailRequest !== request) return
    const status = responseStatus(error)
    detailPhase.value = status === 403 ? 'forbidden' : status === 404 ? 'missing' : 'error'
  } finally {
    if (detailRequest === request) detailRequest = undefined
  }
}

function clearDetail() {
  detailRequest?.abort()
  detailRequest = undefined
  detail.value = null
}

function displayNumber(value: number | null) {
  return value === null ? '—' : quantity(value)
}

function displayCoverage(value: number | null) {
  return value === null ? '—' : value.toFixed(2) + ' 天'
}

function stateOf(row: LedgerRow) {
  return 'state' in row ? row.state : row.status
}

function cells(row: LedgerRow) {
  if ('skuCount' in row) return [row.name, row.code, row.categoryName, row.status, quantity(row.skuCount)]
  if ('number' in row) return [row.number, row.status, dateTime(row.orderedAt)]
  return [row.sku, row.product, displayNumber(row.available), displayNumber(row.paidUnits),
    displayCoverage(row.coverageDays), row.state]
}

function isStatusColumn(index: number) {
  return index === (props.kind === 'products' ? 3 : props.kind === 'orders' ? 1 : 5)
}

// 仅数量、销量和覆盖天数右对齐，便于在同一列比较。
function numericColumn(index: number) {
  return (props.kind === 'inventory' && index >= 2 && index <= 4) || (props.kind === 'products' && index === 4)
}

function navigate(target: string) {
  if (target === 'ledger-keyword') {
    document.getElementById(target)?.focus()
  } else {
    void router.push({ name: 'dashboard', hash: target === 'dashboard-intro' ? '' : '#' + target })
  }
}

watch(scopeKey, () => {
  clearDetail()
  if (drawer.value?.open) drawer.value.close()
  categories.value = []
  total.value = 0
  page.value = 1
  filterError.value = ''
  Object.assign(filters, { keyword: '', state: '', categoryId: '', from: '', to: '' })
  applied.value = { ...filters }
  void load(true)
}, { immediate: true, flush: 'sync' })

onBeforeUnmount(() => {
  listRequest?.abort()
  listRequest = undefined
  clearDetail()
})
</script>

<template>
  <div class="app-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="navigate('dashboard-intro')" />
    <div class="app-main">
      <AppHeader :title="meta.title" :shop="shop" :results="headerResults" @navigate="navigate" />
      <main class="dashboard ledger-page" :data-ledger="kind">
        <header class="dashboard-intro ledger-intro">
          <div>
            <h1>{{ meta.title }}</h1>
            <p>{{ shop }}<span class="meta-divider" aria-hidden="true">/</span>{{ kind === 'inventory' ? '按近七个完整自然日的支付销量核算库存风险' : kind === 'products' ? '商品资料与 SKU' : '订单状态与下单记录' }}</p>
          </div>
          <span class="status-pill demo-badge"><Database :size="14" aria-hidden="true" />数据库模拟数据</span>
        </header>

        <section v-if="phase === 'forbidden'" class="surface-card ledger-message" role="alert">
          <strong>当前范围没有{{ meta.title }}权限</strong>
          <p>请选择已获授权的店铺，或返回工作台。</p>
          <Button type="button" variant="outline" size="sm" @click="navigate('dashboard-intro')">返回工作台</Button>
        </section>

        <section v-else class="surface-card ledger-panel" :aria-busy="phase === 'loading'">
          <form class="ledger-filters" @submit.prevent="search">
            <label class="ledger-search" for="ledger-keyword">
              <span>关键词</span>
              <span class="keyword-box"><Search :size="15" /><input id="ledger-keyword" v-model="filters.keyword" maxlength="80" :placeholder="meta.placeholder"></span>
            </label>
            <div v-if="kind === 'products'" class="filter-field">
              <label for="ledger-category">分类</label>
              <Select :model-value="filters.categoryId || ALL" @update:model-value="setCategory">
                <SelectTrigger id="ledger-category" class="ledger-select">
                  <SelectValue placeholder="全部分类" />
                </SelectTrigger>
                <SelectContent class="min-w-[var(--reka-select-trigger-width)]">
                  <SelectItem :value="ALL">全部分类</SelectItem>
                  <SelectItem v-for="entry in categories" :key="entry.id" :value="String(entry.id)">{{ entry.name }}</SelectItem>
                </SelectContent>
              </Select>
            </div>
            <div class="filter-field">
              <label for="ledger-state">状态</label>
              <Select :model-value="filters.state || ALL" @update:model-value="setState">
                <SelectTrigger id="ledger-state" class="ledger-select">
                  <SelectValue placeholder="全部状态" />
                </SelectTrigger>
                <SelectContent class="min-w-[var(--reka-select-trigger-width)]">
                  <SelectItem :value="ALL">全部状态</SelectItem>
                  <SelectItem v-for="state in meta.states" :key="state" :value="state">{{ labels[state] }}</SelectItem>
                </SelectContent>
              </Select>
            </div>
            <template v-if="kind === 'orders'">
              <label>下单起始日<input v-model="filters.from" type="date"></label>
              <label>下单结束日<input v-model="filters.to" type="date"></label>
            </template>
            <div class="filter-actions">
              <Button type="submit" size="sm">查询</Button>
              <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
            </div>
          </form>
          <p v-if="filterError" class="ledger-filter-error" role="alert">{{ filterError }}</p>
          <div v-if="phase === 'loading'" class="ledger-message" role="status">正在加载{{ meta.title }}…</div>
          <div v-else-if="phase === 'error'" class="ledger-message" role="alert">
            <strong>查询暂未完成</strong><p>请重试，或检查本地服务。</p>
            <Button type="button" variant="outline" size="sm" @click="load(true)">重试</Button>
          </div>
          <div v-else-if="!items.length" class="ledger-message" role="status">
            <Database :size="22" /><strong>没有匹配记录</strong><p>可调整搜索和筛选条件。</p>
          </div>
          <div v-else class="table-scroll" tabindex="0" role="region" :aria-label="meta.title + '数据表格'">
            <table class="ledger-table">
              <caption class="sr-only">{{ meta.title }}列表</caption>
              <thead><tr>
                <th v-for="(column, index) in meta.columns" :key="column" scope="col" :class="{ numeric: numericColumn(index) }">{{ column }}</th>
                <th scope="col">详情</th>
              </tr></thead>
              <tbody><tr v-for="row in items" :key="row.id">
                <td v-for="(text, index) in cells(row)" :key="index" :class="{ numeric: numericColumn(index) }">
                  <button v-if="index === 0" type="button" class="ledger-primary-link" :aria-label="'查看' + text + '详情'"
                    @click="openDetail(row.id)">{{ text }}</button>
                  <span v-else-if="isStatusColumn(index)" class="ledger-badge" :class="badgeTone(stateOf(row))">{{ labels[text] ?? text }}</span>
                  <span v-else>{{ text }}</span>
                </td>
                <td><Button type="button" variant="ghost" size="sm" class="ledger-detail-link" @click="openDetail(row.id)">查看<ChevronRight :size="15" aria-hidden="true" /></Button></td>
              </tr></tbody>
            </table>
          </div>
          <footer v-if="phase === 'ready'" class="ledger-footer">
            <span>共 {{ quantity(total) }} 条 · 第 {{ page }} / {{ pages }} 页</span>
            <nav aria-label="列表分页">
              <Button type="button" variant="outline" size="icon-sm" aria-label="上一页" :disabled="page <= 1" @click="move(page - 1)"><ChevronLeft :size="15" /></Button>
              <Button type="button" variant="outline" size="icon-sm" aria-label="下一页" :disabled="page >= pages" @click="move(page + 1)"><ChevronRight :size="15" /></Button>
            </nav>
          </footer>
        </section>

        <dialog ref="drawer" class="ledger-drawer" aria-labelledby="ledger-detail-title" @close="clearDetail">
          <header><h2 id="ledger-detail-title">{{ meta.title.replace('管理', '') }}详情</h2>
            <Button type="button" variant="ghost" size="icon-sm" aria-label="关闭详情" @click="drawer?.close()"><X :size="17" /></Button>
          </header>
          <div v-if="detailPhase !== 'ready'" class="ledger-message" role="status">
            {{ detailPhase === 'loading' ? '正在加载详情…' : detailPhase === 'forbidden' ? '当前范围没有查看权限。' : detailPhase === 'missing' ? '当前店铺下没有这条记录。' : '详情暂不可用。' }}
          </div>
          <div v-else-if="detail" class="drawer-content">
            <template v-if="'product' in detail && 'skus' in detail">
              <dl><dt>商品</dt><dd>{{ detail.product.name }}</dd><dt>SPU</dt><dd>{{ detail.product.code }}</dd>
                <dt>分类</dt><dd>{{ detail.product.categoryName }}</dd><dt>状态</dt><dd>{{ labels[detail.product.status] }}</dd></dl>
              <h3>SKU 明细</h3>
              <table class="ledger-table drawer-table">
                <thead><tr><th>SKU</th><th>规格</th><th>标价</th><th>状态</th></tr></thead>
                <tbody><tr v-for="sku in detail.skus" :key="sku.id"><td>{{ sku.code }}</td><td>{{ sku.specification }}</td>
                  <td>{{ currency(sku.listPrice, true) }}</td><td>{{ labels[sku.status] }}</td></tr></tbody>
              </table>
            </template>
            <template v-else-if="'sku' in detail">
              <dl><dt>SKU</dt><dd>{{ detail.sku }}</dd><dt>商品</dt><dd>{{ detail.product }} · {{ detail.specification }}</dd>
                <dt>快照时间</dt><dd>{{ dateTime(detail.snapshotAt) }}</dd><dt>可售数量</dt><dd>{{ displayNumber(detail.available) }}</dd>
                <dt>七日销量</dt><dd>{{ displayNumber(detail.paidUnits) }}</dd><dt>覆盖天数</dt><dd>{{ displayCoverage(detail.coverageDays) }}</dd>
                <dt>库存状态</dt><dd>{{ labels[detail.state] }}</dd></dl>
            </template>
            <template v-else-if="'order' in detail">
              <dl><dt>订单号</dt><dd>{{ detail.order.number }}</dd><dt>状态</dt><dd>{{ labels[detail.order.status] }}</dd>
                <dt>下单时间</dt><dd>{{ dateTime(detail.order.orderedAt) }}</dd><dt>原支付时间</dt><dd>{{ dateTime(detail.payment?.paidAt ?? null) }}</dd>
                <dt>原实付金额</dt><dd>{{ detail.payment?.amount != null ? currency(detail.payment.amount, true) : '—' }}</dd></dl>
              <h3>订单明细</h3>
              <table class="ledger-table drawer-table">
                <thead><tr><th>SKU</th><th>商品</th><th>件数</th><th>行金额</th></tr></thead>
                <tbody><tr v-for="item in detail.items" :key="item.line"><td>{{ item.sku }}</td><td>{{ item.name }}</td>
                  <td>{{ quantity(item.quantity) }}</td><td>{{ currency(item.amount, true) }}</td></tr></tbody>
              </table>
            </template>
            <dl v-else-if="'number' in detail"><dt>订单号</dt><dd>{{ detail.number }}</dd><dt>状态</dt><dd>{{ labels[detail.status] }}</dd>
              <dt>下单时间</dt><dd>{{ dateTime(detail.orderedAt) }}</dd></dl>
          </div>
        </dialog>
      </main>
    </div>
  </div>
</template>

<style scoped>
.ledger-panel { overflow: hidden; }
.ledger-filters { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 12px; padding: clamp(16px, 1.8vw, 26px); border-bottom: 1px solid var(--line); }
.ledger-filters label, .ledger-filters .filter-field { display: grid; gap: 6px; min-width: 0; color: var(--text); font-size: var(--type-small); font-weight: 550; }
.ledger-search { min-width: min(245px, 100%); flex: 1 1 224px; max-width: 340px; }
.ledger-filters input, .ledger-filters .ledger-select, .keyword-box { height: 40px; min-width: 0; padding: 0 10px; border: 1px solid var(--line-strong); background: white; color: var(--ink); border-radius: 8px; font: 400 var(--type-body)/1.5 var(--font-ui); }
.ledger-filters .ledger-select { min-width: 115px; cursor: pointer; }
.ledger-filters input::placeholder { color: var(--subtle); opacity: 1; }
.ledger-filters input:focus-visible, .ledger-filters .ledger-select:focus-visible,
.ledger-filters .ledger-select[data-state="open"], .keyword-box:focus-within { border-color: var(--brand); outline: 2px solid var(--brand-soft); outline-offset: 1px; }
.keyword-box { display: flex; align-items: center; gap: 7px; color: var(--muted); }
.keyword-box input { width: 100%; height: 36px; padding: 0; border: 0; background: transparent; }
.keyword-box input:focus-visible { outline: 0; }
.filter-actions { display: flex; gap: 8px; }
.filter-actions button { height: 40px; min-width: 60px; padding-inline: 15px; font-size: var(--type-body); border-radius: 8px; }
.filter-actions button[type="button"], .ledger-footer nav button { border-color: var(--line-strong); background: #fff; }
.ledger-filter-error { padding: 12px 20px; color: var(--negative); font-size: var(--type-small); }
.ledger-table { width: 100%; border-collapse: collapse; color: var(--text); text-align: left; font-size: var(--type-body); white-space: nowrap; font-variant-numeric: tabular-nums; }
.ledger-table th, .ledger-table td { padding: 10px 16px; text-align: start; }
.ledger-table th { background: #f6f8fb; color: var(--muted); font-weight: 550; font-size: var(--type-small); }
.ledger-table td { border-top: 1px solid #e6ebf1; }
.ledger-table .numeric { text-align: end; }
.table-scroll .ledger-table :is(th,td):first-child { padding-left: clamp(16px, 1.8vw, 26px); }
.table-scroll .ledger-table :is(th,td):last-child { width: 1%; text-align: end; padding-right: clamp(16px, 1.8vw, 26px); }
.ledger-table td:first-child { color: var(--ink); font-weight: 550; }
.ledger-table tbody tr:hover, .ledger-table tbody tr:focus-within { background: #f3f7ff; }
.ledger-detail-link { color: var(--brand-text); font-size: var(--type-small); font-weight: 550; gap: 2px; border-radius: 6px; }
.ledger-primary-link { min-height: 32px; border-radius: 4px; color: var(--brand-text); font-weight: 550; text-align: start; }
.ledger-primary-link:hover { text-decoration: underline; text-underline-offset: 3px; }
.ledger-badge { display: inline-flex; align-items: center; gap: 6px; padding: 2px 8px; border-radius: 6px; font-size: var(--type-caption); line-height: 1.65; color: #4c5a70; background: #edf1f6; }
.ledger-badge::before { display: inline-block; width: 6px; height: 6px; flex: none; border-radius: 50%; background: currentColor; content: ""; }
.ledger-badge.positive { color: #176244; background: #e9f5ee; }
.ledger-badge.risk { color: #a33345; background: #fbecef; }
.ledger-badge.pending { color: #80551a; background: #fbf1dd; }
.ledger-footer { padding: 14px clamp(16px, 1.8vw, 26px); display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; align-items: center; border-top: 1px solid var(--line); color: var(--muted); font-size: var(--type-small); }
.ledger-footer nav { display: flex; gap: 8px; }
.ledger-footer nav button { width: 36px; height: 36px; border-radius: 8px; }
.ledger-message { min-height: 180px; padding: 24px; display: grid; place-content: center; justify-items: center; gap: 8px; color: var(--muted); text-align: center; }
.ledger-message strong { color: var(--ink); font-size: var(--type-section); font-weight: 600; }
.ledger-drawer { position: fixed; inset: 0 0 0 auto; margin: 0; height: 100dvh; max-height: 100dvh; width: min(530px, 100vw); max-width: 100%; border: 0; border-left: 1px solid var(--line); background: #fff; color: var(--ink); box-shadow: -8px 0 32px rgb(28 43 68 / 10%); }
.ledger-drawer::backdrop { background: rgb(22 36 57 / 38%); }
.ledger-drawer header { display: flex; justify-content: space-between; align-items: center; padding: 20px 24px; border-bottom: 1px solid var(--line); }
.ledger-drawer h2 { font-size: 1.35rem; font-weight: 650; }
.drawer-content { padding: 20px 24px; overflow-x: auto; }
.drawer-content dl { display: grid; grid-template-columns: minmax(84px, auto) minmax(0, 1fr); align-items: baseline; margin: 0 0 22px; }
.drawer-content dt, .drawer-content dd { padding-block: 10px; border-bottom: 1px solid #e8edf3; }
.drawer-content dt { color: var(--muted); padding-right: 14px; }
.drawer-content dd { margin: 0; color: var(--text); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.drawer-content h3 { margin-block: 0 10px; font-size: var(--type-section); font-weight: 600; }
.drawer-table th, .drawer-table td { padding-inline: 7px; }
@media (max-width: 735px) {
  .ledger-filters { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); padding: 15px; gap: 12px 9px; }
  .ledger-search { max-width: none; grid-column: 1 / -1; }
  .ledger-filters .ledger-select, .keyword-box { width: 100%; min-width: 0; }
  .ledger-filters input, .ledger-filters .ledger-select { font-size: 1rem; }
  .filter-actions { grid-column: 1 / -1; }
  .ledger-table th, .ledger-table td { padding-inline: 12px; }
  .table-scroll .ledger-table tr > :last-child { display: none; }
  .ledger-footer { padding: 12px 14px; }
  .drawer-content, .ledger-drawer header { padding: 16px; }
}
</style>
