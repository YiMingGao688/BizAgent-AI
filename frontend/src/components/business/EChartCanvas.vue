<script setup lang="ts">
import type { EChartsOption } from 'echarts'
import { init, use, type EChartsType } from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

use([BarChart, LineChart, PieChart, GridComponent, TooltipComponent, CanvasRenderer])

const props = defineProps<{ options: EChartsOption }>()
const surface = ref<HTMLElement | null>(null)
let chart: EChartsType | undefined
let observer: ResizeObserver | undefined

// Canvas 不继承页面字体。图表轴和提示框使用与页面正文相同的中文字体栈。
function draw(options: EChartsOption) {
  if (!surface.value || !chart) return
  const textStyle = { ...options.textStyle, fontFamily: getComputedStyle(surface.value).fontFamily }
  chart.setOption({ ...options, textStyle }, { notMerge: true })
}

onMounted(() => {
  const node = surface.value
  if (!node) return
  const paint = () => {
    if (!node.clientWidth || !node.clientHeight) return
    if (!chart) {
      chart = init(node, undefined, { renderer: 'canvas' })
      draw(props.options)
    } else {
      chart.resize()
    }
  }
  paint()
  observer = new ResizeObserver(paint)
  observer.observe(node)
})

watch(() => props.options, draw)

onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
})
</script>

<template>
  <div ref="surface" class="echart-surface" aria-hidden="true"></div>
</template>
