<script setup lang="ts">
import type { EChartsOption } from 'echarts'
import { computed } from 'vue'
import EChartCanvas from '@/components/business/EChartCanvas.vue'
import SalesCompositionChart from '@/components/business/SalesCompositionChart.vue'
import SalesTrendChart from '@/components/business/SalesTrendChart.vue'
import { currency, quantity, signedChange } from '@/components/business/format'
import type { BoundLeaf } from './contracts'

const props = defineProps<{ block: BoundLeaf }>()
const source = computed(() => props.block.fact)
const totals = computed(() => source.value?.tool === 'querySalesStatistics' ? source.value.data.statistics : null)
const contribution = computed(() => source.value?.tool === 'querySkuContribution' ? source.value.data.contribution : null)
const daily = computed(() => source.value?.tool === 'querySalesTrend' ? source.value.data.trend : [])

const periodLabel = computed(() => {
  const summary = totals.value ?? contribution.value?.summary
  if (summary) return [
    '本期 ' + summary.currentRange.start + ' 至 ' + summary.currentRange.end,
    '对照期 ' + summary.previousRange.start + ' 至 ' + summary.previousRange.end,
  ]
  const first = daily.value[0]
  const last = daily.value.at(-1)
  return first && last ? ['本期 ' + first.date + ' 至 ' + last.date,
    '对照期 ' + first.previousDate + ' 至 ' + last.previousDate] : []
})

/** 只格式化同一证据绑定的两期数值，空值与实际零值使用不同文本。 */
function cell(value: number | null | undefined, unit: '元' | '件' | '单' | '人') {
  if (value == null) return '数据缺失'
  return unit === '元' ? currency(value, true) : quantity(value) + ' ' + unit
}

const comparison = computed(() => {
  if (contribution.value) return contribution.value.rows.map(row => ({
    label: row.sku, detail: row.product, current: row.currentUnits, previous: row.previousUnits, delta: row.delta,
  }))
  if (!totals.value) return []
  return [{ label: '支付销量', detail: null, current: totals.value.current?.units ?? null,
    previous: totals.value.previous?.units ?? null, delta: totals.value.unitsDelta }]
})

const table = computed(() => {
  if (props.block.node.view === 'dailyAmount') return {
    headers: ['本期日期', '本期支付金额', '对照日期', '对照期支付金额'],
    rows: daily.value.map(day => ({
      label: day.date, detail: null, values: [cell(day.amount, '元'), day.previousDate, cell(day.previousAmount, '元')],
    })),
  }
  if (props.block.node.view === 'salesTotals' && totals.value) {
    const { current, previous } = totals.value
    const fields = [['原实付销售额', 'amount', '元'], ['支付订单数', 'orders', '单'],
      ['支付销量', 'units', '件'], ['去重支付客户数', 'customers', '人']] as const
    return { headers: ['支付指标', '本期', '对照期'], rows: fields.map(([label, field, unit]) => ({
      label, detail: null, values: [cell(current?.[field], unit), cell(previous?.[field], unit)],
    })) }
  }
  return { headers: ['指标 / SKU', '本期', '对照期', '变化（件）'], rows: comparison.value.map(item => ({
    label: item.label, detail: item.detail,
    values: [cell(item.current, '件'), cell(item.previous, '件'), item.delta === null ? '不可比' : signedChange(item.delta, false)],
  })) }
})

const empty = computed(() => (contribution.value && (!contribution.value.summary.current || !contribution.value.summary.previous))
  ? '经营记录覆盖不足，暂无可核验的两期销量。' : '这两个周期没有可展示的 SKU 销量记录。')
const hasPairedValues = computed(() => comparison.value.some(row => row.current !== null || row.previous !== null))
const pie = computed(() => contribution.value?.rows.map(row => ({ category: row.sku, amount: row.currentUnits })) ?? [])
const values = computed<EChartsOption>(() => ({
  animation: false,
  color: ['#3465ff', '#99a9c3'],
  grid: { left: 56, right: 16, top: 10, bottom: 29 },
  xAxis: { type: 'category', data: comparison.value.map(item => item.label),
    axisLabel: { hideOverlap: true, color: '#53647b' }, axisTick: { show: false } },
  yAxis: { type: 'value', min: 0, minInterval: 1, splitNumber: 4,
    axisLabel: { formatter: (value: number) => quantity(value), color: '#53647b' },
    splitLine: { lineStyle: { color: '#e3e8f0', type: 'dashed' } } },
  tooltip: { trigger: 'axis', confine: true, renderMode: 'richText',
    valueFormatter: value => typeof value === 'number' ? cell(value, '件') : '数据缺失' },
  series: [
    { type: 'bar', name: '本期', barMaxWidth: 32, itemStyle: { borderRadius: [4, 4, 0, 0] },
      data: comparison.value.map(item => item.current ?? '-') },
    { type: 'bar', name: '对照期', barMaxWidth: 32, itemStyle: { borderRadius: [4, 4, 0, 0] },
      data: comparison.value.map(item => item.previous ?? '-') },
  ],
}))
</script>

<template>
  <div class="comparison">
    <p v-if="periodLabel.length" class="periods">{{ periodLabel.join(' · ') }}</p>
    <SalesCompositionChart v-if="block.node.type === 'pie' && pie.length" :categories="pie" unit="units" />
    <p v-else-if="block.node.type === 'pie'" class="periods">{{ empty }}</p>
    <template v-else-if="block.node.type !== 'table' && block.node.view === 'dailyAmount'">
      <SalesTrendChart v-if="daily.length" :points="daily" :variant="block.node.type === 'line' ? 'line' : 'bar'" />
      <p v-else class="periods">暂无按日支付金额。</p>
    </template>
    <template v-else>
      <template v-if="block.node.type === 'bar' && hasPairedValues">
        <p class="axis-legend"><span><i></i>本期</span><span><i></i>对照期</span><span>单位为件</span></p>
        <EChartCanvas class="comparison-chart" :options="values" />
      </template>
      <component v-if="table.rows.length" :is="block.node.type === 'bar' ? 'details' : 'div'"
        :open="block.node.type === 'bar' && !hasPairedValues ? true : undefined">
        <summary v-if="block.node.type === 'bar'">查看两期数值</summary>
        <div class="table-scroll">
          <table>
            <caption class="sr-only">{{ block.node.title }}数值</caption>
            <thead><tr><th v-for="heading in table.headers" :key="heading" scope="col">{{ heading }}</th></tr></thead>
            <tbody>
              <tr v-for="row in table.rows" :key="row.label">
                <th scope="row">{{ row.label }}<small v-if="row.detail">{{ row.detail }}</small></th>
                <td v-for="(value, index) in row.values" :key="index">{{ value }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </component>
      <p v-else class="periods">{{ empty }}</p>
    </template>
  </div>
</template>

<style scoped>
.comparison { min-width: 0; }
.periods, .axis-legend { font-size: var(--type-small); color: var(--muted); }
.axis-legend { display: flex; gap: 12px; flex-wrap: wrap; margin: 8px 0 5px; }
.axis-legend i { display: inline-block; width: 8px; height: 8px; border-radius: 2px; margin-right: 5px; background: var(--brand); }
.axis-legend span:nth-child(2) i { background: #99a9c3; }
.comparison-chart { height: clamp(160px, 19vw, 235px); }
.table-scroll { width: 100%; overflow-x: auto; }
table { width: 100%; min-width: 275px; border-collapse: collapse; font-variant-numeric: tabular-nums; margin-top: 8px; }
th, td { padding: 7px 8px; border-bottom: 1px solid var(--line); text-align: right; white-space: nowrap; }
th { font-weight: 550; }
th:first-child { text-align: left; }
thead { color: var(--muted); background: #f4f7fc; }
small { display: block; color: var(--muted); font-weight: 400; }
summary { cursor: pointer; width: fit-content; color: var(--brand-text); font-size: var(--type-small); }
</style>
