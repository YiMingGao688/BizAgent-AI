<script setup lang="ts">
import { badgeTone, dateTime, labels, type Inventory } from '@/features/business/ledger'
import { quantity } from '@/components/business/format'
import type { AgentAnswer } from '../contracts'

defineProps<{ stock?: Inventory; advice?: NonNullable<AgentAnswer['advice']> }>()

function stockValue(value: number | null, unit: string) {
  return value === null ? '数据缺失' : quantity(value) + ' ' + unit
}
</script>

<template>
  <div v-if="stock" class="read-card">
    <p class="stock-heading">
      <strong>{{ stock.sku }} · {{ stock.product }}</strong>
      <span class="stock-status" :class="badgeTone(stock.state)">{{ labels[stock.state] ?? '状态未知' }}</span>
    </p>
    <dl class="stock-readings">
      <div><dt>可售库存</dt><dd>{{ stockValue(stock.available, '件') }}</dd></div>
      <div><dt>预计可覆盖</dt><dd>{{ stock.coverageDays === null ? '暂无核验值' : stock.coverageDays + ' 天' }}</dd></div>
      <div><dt>近七日支付销量</dt><dd>{{ stockValue(stock.paidUnits, '件') }}</dd></div>
    </dl>
    <p class="card-note">快照 {{ stock.snapshotAt ? dateTime(stock.snapshotAt) + '（北京时间）' : '缺失' }}</p>
  </div>
  <div v-else-if="advice" class="read-card">
    <strong v-if="advice.quantity !== null" class="advice-quantity">{{ quantity(advice.quantity) }} 件</strong>
    <p>{{ advice.message }}</p>
    <p class="card-note">模拟建议 · 建单前由独立主管审批</p>
  </div>
</template>

<style scoped>
.read-card { display: grid; gap: 10px; }
.stock-heading { display: flex; align-items: center; justify-content: space-between; gap: 7px; flex-wrap: wrap; }
.stock-status { font-size: var(--type-small); color: var(--muted); background: #f1f4f9; border-radius: 6px; padding: 2px 7px; }
.stock-status.risk { color: #9c411c; background: #fff2e6; }
.stock-status.positive { color: #1d6e56; background: #eefaf6; }
.stock-readings { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(91px, 100%), 1fr)); gap: 8px; }
.stock-readings dt, .card-note { font-size: var(--type-small); color: var(--muted); }
.stock-readings dd { font-weight: 670; font-variant-numeric: tabular-nums; }
.advice-quantity { font-size: 1.53rem; color: var(--brand-text); font-variant-numeric: tabular-nums; }
</style>
