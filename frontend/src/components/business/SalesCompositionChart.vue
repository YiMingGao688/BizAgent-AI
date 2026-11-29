<script setup lang="ts">
import type { EChartsOption } from 'echarts'
import { computed } from 'vue'
import type { CategoryShare } from '@/features/dashboard/contracts'
import EChartCanvas from './EChartCanvas.vue'
import { currency, quantity } from './format'

type CompositionItem = Pick<CategoryShare, 'category' | 'amount'> & { percentage?: number }
const props = defineProps<{ categories: CompositionItem[]; unit?: 'units' }>()
const palette = ['#3465ff', '#238479', '#d18b38', '#7585ac', '#835bb5']
const total = computed(() => props.categories.reduce((value, category) => value + category.amount, 0))

function displayValue(value: number, precise = false) {
  return props.unit === 'units' ? quantity(value) + ' 件' : currency(value, precise)
}

// 扇区直接使用事实数值，零合计不填充扇区。
const options = computed<EChartsOption>(() => ({
  animation: false, color: palette, textStyle: { fontSize: 13 },
  tooltip: {
    trigger: 'item', confine: true, renderMode: 'richText', textStyle: { fontSize: 14 },
    valueFormatter: value => typeof value === 'number' ? displayValue(value, true) : '数据缺失',
  },
  series: [{
    type: 'pie', center: ['50%', '50%'], radius: ['77%', '91%'],
    label: { show: false }, labelLine: { show: false }, stillShowZeroSum: false,
    itemStyle: { borderColor: '#fff', borderWidth: props.categories.length > 1 ? 3 : 0 },
    emphasis: { scale: false },
    data: props.categories.map(category => ({ name: category.category, value: category.amount })),
  }],
}))
</script>

<template>
  <div class="composition-layout">
    <div class="donut-wrap">
      <EChartCanvas class="composition-chart" :options="options" />
      <div class="composition-summary">
        <span>{{ unit === 'units' ? '所列 SKU 销量' : '本期支付金额' }}</span>
        <strong>{{ displayValue(total, !Number.isInteger(total)) }}</strong>
      </div>
    </div>
    <ul class="composition-list" :class="{ 'unit-list': unit === 'units' }"
      :aria-label="unit === 'units' ? '所列 SKU 支付销量' : '各商品分类销售占比'">
      <li v-for="(category, index) in categories" :key="category.category">
        <i :style="{ backgroundColor: palette[index % palette.length] }" aria-hidden="true"></i>
        <span>{{ category.category }}</span>
        <span class="category-amount">{{ displayValue(category.amount, !Number.isInteger(category.amount)) }}</span>
        <strong v-if="category.percentage !== undefined">{{ category.percentage }}%</strong>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.unit-list li { grid-template-columns: 9px minmax(4em, 1fr) auto; }
</style>
