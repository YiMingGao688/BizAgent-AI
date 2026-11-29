<script setup lang="ts">
import { ChevronDown } from 'lucide-vue-next'
import type { EChartsOption } from 'echarts'
import { computed } from 'vue'
import type { TrendPoint } from '@/features/dashboard/contracts'
import EChartCanvas from './EChartCanvas.vue'
import { currency, quantity } from './format'

const props = defineProps<{ points: TrendPoint[]; variant?: 'bar' | 'line' }>()
const options = computed<EChartsOption>(() => ({
  animation: false,
  color: ['#3465ff', '#677993'],
  grid: { left: 55, right: 14, top: 14, bottom: 32 },
  textStyle: { fontSize: 13, color: '#485970' },
  xAxis: {
    type: 'category', data: props.points.map(point => point.date.slice(5)),
    axisLine: { lineStyle: { color: '#dbe2eb' } }, axisTick: { show: false },
    axisLabel: { color: '#495a70', margin: 12, hideOverlap: true, fontSize: 13 },
  },
  yAxis: {
    type: 'value', min: 0, splitNumber: 4, minInterval: 1,
    axisLabel: { color: '#495a70', margin: 9, fontSize: 13, formatter: (value: number) => quantity(value) },
    splitLine: { lineStyle: { color: '#e3e8f0', type: 'dashed' } },
  },
  tooltip: {
    trigger: 'axis', confine: true, renderMode: 'richText',
    axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(52,101,255,.06)' } },
    backgroundColor: '#fff', borderColor: '#ccd5e1', textStyle: { color: '#1c2b45', fontSize: 14 },
    valueFormatter: value => typeof value === 'number' ? currency(value, true) : '数据缺失',
  },
  // 两期按自然日对齐；ECharts 的空点不会补零，虚线也不会跨过缺失日期。
  series: [
    props.variant === 'line'
      ? { name: '本期', type: 'line', data: props.points.map(point => point.amount ?? '-'),
          connectNulls: false, symbol: 'circle', symbolSize: 5, showSymbol: props.points.length <= 7,
          lineStyle: { width: 2.5 } }
      : { name: '本期', type: 'bar', data: props.points.map(point => point.amount ?? '-'),
          barMaxWidth: 36, barMinHeight: 0, itemStyle: { borderRadius: [5, 5, 0, 0] } },
    props.variant === 'bar'
      ? { name: '对照期', type: 'bar', data: props.points.map(point => point.previousAmount ?? '-'),
          barMaxWidth: 36, barMinHeight: 0, itemStyle: { color: '#95a4bb', borderRadius: [5, 5, 0, 0] } }
      : { name: '对照期', type: 'line', data: props.points.map(point => point.previousAmount ?? '-'),
          connectNulls: false, symbol: 'circle', symbolSize: 5, showSymbol: props.points.length <= 7,
          lineStyle: { color: '#677993', width: 2, type: 'dashed' },
          itemStyle: { color: '#fff', borderColor: '#677993', borderWidth: 2 } },
  ],
}))

function amountText(value: number | null) {
  return value === null ? '数据缺失' : currency(value, true)
}
</script>

<template>
  <figure class="trend-figure" aria-label="销售趋势，本期与等长对照期按自然日对齐">
    <figcaption class="trend-legend">
      <span><i :class="{ 'current-line': variant === 'line' }"></i>本期</span>
      <span><i :class="variant === 'bar' ? 'comparison-bar' : 'comparison'"></i>对照期</span>
      <span class="chart-unit">单位：元</span>
    </figcaption>
    <EChartCanvas class="trend-chart" :options="options" />
    <details class="trend-values">
      <summary>按日查看金额<ChevronDown :size="14" aria-hidden="true" /></summary>
      <div class="table-scroll">
        <table>
          <caption class="sr-only">每日支付金额，以人民币元计</caption>
          <thead><tr><th scope="col">本期日期</th><th scope="col">支付金额</th><th scope="col">对照日期</th><th scope="col">支付金额</th></tr></thead>
          <tbody><tr v-for="point in points" :key="point.date">
            <td>{{ point.date }}</td><td>{{ amountText(point.amount) }}</td>
            <td>{{ point.previousDate }}</td><td>{{ amountText(point.previousAmount) }}</td>
          </tr></tbody>
        </table>
      </div>
    </details>
  </figure>
</template>

<style scoped>
.trend-legend i.current-line { width: 16px; height: 2px; }
.trend-legend i.comparison-bar { background: #95a4bb; }
</style>
