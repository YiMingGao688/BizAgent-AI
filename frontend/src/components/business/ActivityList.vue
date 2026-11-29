<script setup lang="ts">
import { ChartNoAxesColumnIncreasing, Database, PackageCheck } from 'lucide-vue-next'
import type { DashboardActivity } from '@/features/dashboard/contracts'

defineProps<{ activity: DashboardActivity[] }>()
const icons = { data: Database, inventory: PackageCheck, report: ChartNoAxesColumnIncreasing }

function shortDate(date: string) {
  return Number(date.slice(5, 7)) + ' 月 ' + Number(date.slice(8, 10)) + ' 日'
}
</script>

<template>
  <section id="dashboard-activity" class="surface-card activity-card" aria-labelledby="activity-title" tabindex="-1">
    <header class="card-heading">
      <h2 id="activity-title">最近活动</h2>
    </header>
    <ul v-if="activity.length" class="compact-list">
      <li v-for="entry in activity" :key="entry.title" class="activity-row">
        <component :is="icons[entry.type]" :size="17" />
        <span>{{ entry.title }}</span>
        <time :datetime="entry.date">{{ shortDate(entry.date) }}</time>
      </li>
    </ul>
    <p v-else class="card-empty">暂无演示活动。</p>
  </section>
</template>
