<script setup lang="ts">
import { CircleAlert } from 'lucide-vue-next'
import type { DashboardAlert } from '@/features/dashboard/contracts'

defineProps<{ alerts: DashboardAlert[] }>()
</script>

<template>
  <section id="dashboard-alerts" class="surface-card alert-card" aria-labelledby="alert-title" tabindex="-1">
    <header class="card-heading">
      <h2 id="alert-title">异常提醒</h2>
    </header>
    <ul v-if="alerts.length" class="compact-list">
      <li v-for="alert in alerts" :key="alert.title" class="alert-row">
        <span class="alert-icon" :class="'alert-icon--' + alert.severity" aria-hidden="true"><CircleAlert :size="17" /></span>
        <div>
          <strong>{{ alert.title }}</strong>
          <span>{{ alert.detail }}</span>
        </div>
      </li>
    </ul>
    <p v-else class="card-empty">暂无模拟异常提醒。</p>
  </section>
</template>
