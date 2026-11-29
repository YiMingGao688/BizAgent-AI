<script setup lang="ts">
import { CalendarDays, ChartNoAxesColumnIncreasing, ChevronDown, Database, RefreshCw } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import ActivityList from '@/components/business/ActivityList.vue'
import AiAssistantPanel from '@/components/business/AiAssistantPanel.vue'
import AlertList from '@/components/business/AlertList.vue'
import ChartCard from '@/components/business/ChartCard.vue'
import MetricCard from '@/components/business/MetricCard.vue'
import ProductRanking from '@/components/business/ProductRanking.vue'
import SalesCompositionChart from '@/components/business/SalesCompositionChart.vue'
import SalesTrendChart from '@/components/business/SalesTrendChart.vue'
import { quantity, signedChange } from '@/components/business/format'
import { Button } from '@/components/ui/button'
import DropdownMenu from '@/components/ui/dropdown-menu/DropdownMenu.vue'
import DropdownMenuContent from '@/components/ui/dropdown-menu/DropdownMenuContent.vue'
import DropdownMenuItem from '@/components/ui/dropdown-menu/DropdownMenuItem.vue'
import DropdownMenuTrigger from '@/components/ui/dropdown-menu/DropdownMenuTrigger.vue'
import { useAuthStore } from '@/features/iam/authStore'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import QuickActions from './QuickActions.vue'
import { periods } from './contracts'
import { useDashboardStore } from './dashboardStore'

const dashboard = useDashboardStore()
const route = useRoute()
const auth = useAuthStore()
const collapsed = ref(false)
const activePeriod = computed(() => periods.find((option) => option.value === dashboard.period))
const shop = computed(() => auth.mode === 'local'
  ? auth.session?.shop?.name ?? '未选店铺'
  : dashboard.snapshot?.shop.name ?? '演示店铺')
const sourceDetails = computed(() => dashboard.snapshot?.sourceDetails)
const facts = computed(() => sourceDetails.value?.summary)
const topDecline = computed(() => sourceDetails.value?.contributions.find(entry => entry.delta < 0))

function missingDays(days: string[]) {
  return days.length <= 4 ? days.join('、') : days.length + ' 日（' + days[0] + ' 至 ' + days.at(-1) + '）'
}

const activeScope = computed(() => auth.mode === 'demo' ? 'demo' : auth.session
  ? [auth.session.userId, auth.session.tenant?.id, auth.session.shop?.id, auth.session.permissions.includes('dashboard:read')].join('/')
  : null)

const hits = computed(() => [
  { id: 'overview', label: '经营指标', detail: '销售额、订单数、客户数、库存预警', target: 'dashboard-metrics' },
  { id: 'trend', label: '销售趋势', detail: '本期与对照期', target: 'sales-trend' },
  { id: 'mix', label: '销售构成', detail: '分类支付金额', target: 'sales-composition' },
  { id: 'ranking', label: '热销商品排行', detail: '按支付销量', target: 'product-ranking' },
  { id: 'alerts', label: '模拟异常提醒', detail: '库存、售后、报告', target: 'dashboard-alerts' },
  { id: 'activity', label: '最近活动', detail: '演示数据记录', target: 'dashboard-activity' },
  ...(dashboard.snapshot?.products.map((product) => ({
    id: product.sku, label: product.name, detail: product.sku, target: 'product-' + product.sku,
  })) ?? []),
])

function focusSection(id: string) {
  const target = document.getElementById(id)
  if (!target) return
  const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  target.focus({ preventScroll: true })
  target.scrollIntoView({ block: 'start', behavior: reduced ? 'instant' : 'smooth' })
}

onMounted(async () => {
  await dashboard.load()
  // 从台账工具栏跳转时，等待授权快照渲染后再定位对应区块。
  if (route.name === 'dashboard' && ['#dashboard-alerts', '#dashboard-source'].includes(route.hash)) {
    await nextTick()
    focusSection(route.hash.slice(1))
  }
})
watch(activeScope, (scope) => {
  dashboard.reset()
  if (scope) void dashboard.load()
}, { flush: 'sync' })
onBeforeUnmount(() => dashboard.reset())
</script>

<template>
  <div class="app-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="focusSection('dashboard-intro')" />
    <div class="app-main">
      <AppHeader :shop="shop" :results="hits" @navigate="focusSection" />
      <main class="dashboard">
        <div id="dashboard-intro" class="dashboard-intro" tabindex="-1">
          <div>
            <h1>经营工作台</h1>
            <p>{{ shop }}<span class="meta-divider" aria-hidden="true">/</span>按支付成功时间统计</p>
          </div>
          <div class="dashboard-period">
            <span class="status-pill demo-badge"><Database :size="14" aria-hidden="true" />{{ auth.mode === 'local' ? '数据库模拟数据' : '模拟数据' }}</span>
            <DropdownMenu :modal="false">
              <DropdownMenuTrigger as-child>
                <Button type="button" variant="outline" class="period-button" aria-label="选择统计周期">
                  <CalendarDays :size="16" />
                  <span>{{ activePeriod?.label }}</span>
                  <span v-if="dashboard.snapshot?.period === dashboard.period" class="date-window">{{ dashboard.snapshot.currentRange.start }} ～ {{ dashboard.snapshot.currentRange.end }}</span>
                  <ChevronDown :size="15" />
                </Button>
              </DropdownMenuTrigger>
              <DropdownMenuContent align="end" class="toolbar-menu">
                <DropdownMenuItem v-for="option in periods" :key="option.value" :class="{ 'selected-period': dashboard.period === option.value }"
                  @select="dashboard.load(option.value)">{{ option.label }}</DropdownMenuItem>
              </DropdownMenuContent>
            </DropdownMenu>
          </div>
        </div>

        <div v-if="dashboard.phase === 'forbidden'" class="surface-card dashboard-state" role="alert">
          <Database :size="22" />
          <p>当前账号或店铺没有经营数据权限。请选择已获授权的范围。</p>
        </div>
        <div v-else-if="dashboard.phase === 'error'" class="surface-card dashboard-state" role="alert">
          <Database :size="22" />
          <p>暂时无法读取模拟数据，请确认后端已启动。</p>
          <Button type="button" size="sm" @click="dashboard.load()"><RefreshCw :size="15" />重新加载</Button>
        </div>
        <div v-else-if="!dashboard.snapshot" class="loading-dashboard" role="status" aria-live="polite">
          <p>正在加载模拟经营数据…</p>
          <div class="surface-card metrics-grid" aria-hidden="true">
            <div v-for="index in 4" :key="index" class="metric-card skeleton-card"><span></span><span></span></div>
          </div>
        </div>

        <div v-if="dashboard.snapshot" class="dashboard-grid" :aria-busy="dashboard.phase === 'loading'">
          <section id="dashboard-metrics" class="surface-card overview-card" aria-label="经营指标" tabindex="-1">
            <div class="metrics-grid">
              <MetricCard v-for="metric in dashboard.snapshot.metrics" :key="metric.key" :metric="metric"
                :inventory-as-of="metric.key === 'stockWarnings' ? dashboard.snapshot.inventoryAsOf : undefined" />
            </div>

            <div v-if="facts" class="database-facts" aria-label="本期支付销量和覆盖信息">
              <div class="volume-comparison">
                <span class="volume-label"><ChartNoAxesColumnIncreasing :size="17" aria-hidden="true" />支付销量</span>
                <strong>{{ facts.current ? quantity(facts.current.units) + ' 件' : '数据缺失' }}</strong>
                <span v-if="facts.unitsDelta !== null">较对照期 {{ signedChange(facts.unitsDelta, false) }} 件<span v-if="facts.unitsChangePercent !== null">（{{ signedChange(facts.unitsChangePercent) }}）</span></span>
                <span v-if="facts.previous?.units === 0">无可比基期</span>
                <span v-if="topDecline" class="contribution-note">最大下降贡献 <b>{{ topDecline.sku }}</b> {{ signedChange(topDecline.delta, false) }} 件</span>
              </div>
              <p v-if="facts.missingCurrent.length || facts.missingPrevious.length" class="coverage-note">
                <span v-if="facts.missingCurrent.length" :title="facts.missingCurrent.join('、')">本期缺失 {{ missingDays(facts.missingCurrent) }}</span>
                <span v-if="facts.missingPrevious.length" :title="facts.missingPrevious.join('、')">对照期缺失 {{ missingDays(facts.missingPrevious) }}</span>
                <span>趋势空点表示缺失。已覆盖但无支付的日期显示零。</span>
              </p>
            </div>
          </section>

          <div class="chart-grid">
            <ChartCard id="sales-trend" title="销售趋势">
              <template #action>
                <div class="period-segments" role="group" aria-label="趋势周期">
                  <button v-for="option in periods" :key="option.value" type="button" :aria-pressed="dashboard.period === option.value"
                    @click="dashboard.load(option.value)">{{ option.short }}</button>
                </div>
              </template>
              <SalesTrendChart v-if="dashboard.snapshot.trend.length" :points="dashboard.snapshot.trend" />
              <p v-else class="card-empty">暂无支付趋势数据。</p>
            </ChartCard>

            <ChartCard id="sales-composition" title="销售构成">
              <template #action><span class="card-meta">按商品分类</span></template>
              <SalesCompositionChart v-if="dashboard.snapshot.composition.length" :categories="dashboard.snapshot.composition" />
              <p v-else class="card-empty">暂无商品分类数据。</p>
            </ChartCard>
          </div>

          <div class="details-grid">
            <ProductRanking :products="dashboard.snapshot.products" :show-sku="auth.mode === 'local'" />
            <div class="surface-card operations-feed">
              <AlertList :alerts="dashboard.snapshot.alerts" />
              <ActivityList :activity="dashboard.snapshot.activity" />
            </div>
          </div>

          <div class="utility-grid">
            <QuickActions @navigate="focusSection" />
            <AiAssistantPanel />
          </div>

          <section id="dashboard-source" class="source-strip" aria-label="统计口径" tabindex="-1">
            <Database :size="14" />
            <span v-if="facts">基准日 {{ facts.analysisDate }} · 业务时区 Asia/Shanghai</span>
            <span v-else>固定模拟数据 · 业务时区 Asia/Shanghai</span>
            <span v-if="sourceDetails?.datasetRange">模拟覆盖 {{ sourceDetails.datasetRange.start }} ～ {{ sourceDetails.datasetRange.end }}</span>
            <span class="comparison-dates">对照期 {{ dashboard.snapshot.previousRange.start }} ～ {{ dashboard.snapshot.previousRange.end }}</span>
          </section>
        </div>
      </main>
    </div>
  </div>
</template>
