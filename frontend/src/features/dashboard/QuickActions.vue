<script setup lang="ts">
import { BarChart3, ChevronRight, CircleAlert, Package, ReceiptText, Warehouse } from 'lucide-vue-next'
import { computed } from 'vue'
import { ledgers, type LedgerKind } from '@/features/business/ledger'
import { useAuthStore } from '@/features/iam/authStore'

defineEmits<{ navigate: [target: string] }>()
const auth = useAuthStore()
const sections = [
  { label: '销售趋势', target: 'sales-trend', icon: BarChart3 },
  { label: '库存预警', target: 'dashboard-alerts', icon: CircleAlert },
]
const pages = [
  { kind: 'products', icon: Package }, { kind: 'orders', icon: ReceiptText }, { kind: 'inventory', icon: Warehouse },
] satisfies { kind: LedgerKind; icon: typeof Package }[]
// 快捷入口与侧栏使用相同的权限项，演示模式只提供当前工作台内可用的定位。
const availablePages = computed(() => pages.filter(page =>
  auth.mode === 'local' && auth.session?.permissions.includes(ledgers[page.kind].permission)))
</script>

<template>
  <section id="dashboard-quick-actions" class="surface-card quick-card" aria-labelledby="quick-title" tabindex="-1">
    <header class="card-heading"><h2 id="quick-title">常用功能</h2></header>
    <div class="quick-grid">
      <RouterLink v-for="page in availablePages" :key="page.kind" class="quick-tile" :to="{ name: page.kind }">
        <component :is="page.icon" :size="18" /><span>{{ ledgers[page.kind].title }}</span><ChevronRight :size="15" />
      </RouterLink>
      <button v-for="section in sections" :key="section.target" type="button" class="quick-tile" @click="$emit('navigate', section.target)">
        <component :is="section.icon" :size="18" /><span>{{ section.label }}</span><ChevronRight :size="15" />
      </button>
    </div>
  </section>
</template>
