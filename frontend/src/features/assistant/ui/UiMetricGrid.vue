<script setup lang="ts">
import { computed } from 'vue'
import MetricCard from '@/components/business/MetricCard.vue'
import type { SalesSummary } from '../contracts'

const props = defineProps<{ sales: SalesSummary }>()
const metrics = computed(() => {
  const fields = [
    ['sales', 'amount'], ['orders', 'orders'], ['units', 'units'], ['customers', 'customers'],
  ] as const
  return fields.map(([key, field]) => ({
    key, value: props.sales.current?.[field] ?? null, previous: props.sales.previous?.[field] ?? null,
    change: null, changeKind: 'COUNT' as const,
  }))
})
</script>

<template>
  <p class="periods">本期 {{ sales.currentRange.start }} 至 {{ sales.currentRange.end }}<br>
    对照期 {{ sales.previousRange.start }} 至 {{ sales.previousRange.end }}</p>
  <div class="kpi-grid">
    <MetricCard v-for="metric in metrics" :key="metric.key" :metric="metric" :previous-value="metric.previous" />
  </div>
</template>

<style scoped>
.periods { color: var(--muted); font-size: var(--type-small); line-height: 1.55; margin-bottom: 10px; }
.kpi-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(135px, 100%), 1fr)); gap: 8px; }
.kpi-grid :deep(.metric-card) { padding: 10px; border: 1px solid var(--line); border-radius: 10px; background: #fafbfe; }
.kpi-grid :deep(.metric-amount) { font-size: clamp(1.16rem, 2vw, 1.55rem); }
</style>
