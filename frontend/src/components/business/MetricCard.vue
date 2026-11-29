<script setup lang="ts">
import { computed } from 'vue'
import { ArrowDownRight, ArrowUpRight, Boxes, ReceiptText, UsersRound, Wallet } from 'lucide-vue-next'
import type { DashboardMetric, MetricKey } from '@/features/dashboard/contracts'
import { currency, quantity, signedChange } from './format'

type Metric = Omit<DashboardMetric, 'key'> & { key: MetricKey | 'units' }
const props = defineProps<{ metric: Metric; inventoryAsOf?: string | null; previousValue?: number | null }>()
const titles: Record<Metric['key'], string> = {
  sales: '支付销售额',
  orders: '支付订单数',
  customers: '支付客户数',
  stockWarnings: '库存预警',
  units: '支付销量',
}
const isWarning = computed(() => props.metric.key === 'stockWarnings')
const icons = { sales: Wallet, orders: ReceiptText, customers: UsersRound, stockWarnings: Boxes, units: Boxes }
function displayValue(value: number | null) {
  if (value === null) return '数据缺失'
  if (props.metric.key === 'sales') return currency(value, !Number.isInteger(value))
  return quantity(value) + (props.metric.key === 'units' ? ' 件' : '')
}
const amount = computed(() => props.metric.value === null ? '—' : displayValue(props.metric.value))
const changeLabel = computed(() => {
  if (props.metric.value === null) return '数据缺失'
  if (isWarning.value && props.metric.change === null) return '当前快照'
  return signedChange(props.metric.change, props.metric.changeKind === 'PERCENT')
})
const changeStyle = computed(() => {
  const change = props.metric.change
  if (change === null || change === 0) return 'stable'
  return (change > 0) !== isWarning.value ? 'favorable' : 'unfavorable'
})
</script>

<template>
  <article class="metric-card" :class="'metric-' + metric.key">
    <h2 class="metric-label" :title="inventoryAsOf ? '库存快照 ' + inventoryAsOf : undefined">
      <span class="metric-icon" aria-hidden="true"><component :is="icons[metric.key]" :size="17" /></span>{{ titles[metric.key] }}
    </h2>
    <div class="metric-reading">
      <strong class="metric-amount">{{ amount }}</strong>
    </div>
    <div class="metric-comparison">
      <span v-if="previousValue !== undefined">对照期 {{ displayValue(previousValue) }}</span>
      <span v-else class="metric-delta" :class="changeStyle">
        <component v-if="metric.change !== null && metric.change !== 0" :is="metric.change > 0 ? ArrowUpRight : ArrowDownRight"
          :size="14" aria-hidden="true" />{{ changeLabel }}
      </span>
      <span v-if="previousValue === undefined && metric.change !== null">较对照期</span>
      <time v-else-if="previousValue === undefined && isWarning && inventoryAsOf" :datetime="inventoryAsOf">{{ inventoryAsOf }}</time>
    </div>
  </article>
</template>
