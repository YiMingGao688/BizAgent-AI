<script setup lang="ts">
import { ArrowRight, Boxes, ChartNoAxesColumnIncreasing, Sparkles } from 'lucide-vue-next'
import { computed } from 'vue'
import { useAuthStore } from '@/features/iam/authStore'

const auth = useAuthStore()
const enabled = computed(() => auth.mode === 'local' && !!auth.session?.permissions.includes('dashboard:read'))
const prompts = [
  { icon: ChartNoAxesColumnIncreasing, label: '分析近七天经营情况', id: 'overview' },
  { icon: Boxes, label: '查询 SKU-A 库存覆盖', id: 'coverage' },
]
</script>

<template>
  <section id="ai-assistant" class="surface-card assistant-card" aria-labelledby="assistant-title" tabindex="-1">
    <header class="card-heading">
      <h2 id="assistant-title"><Sparkles :size="16" />AI 业务助手</h2>
    </header>
    <ul v-if="enabled" class="assistant-prompts" aria-label="经营助手推荐提问">
      <li v-for="prompt in prompts" :key="prompt.label">
        <RouterLink class="prompt-row" :to="{ name: 'assistant', query: { prompt: prompt.id } }">
          <component :is="prompt.icon" :size="14" />{{ prompt.label }}
        </RouterLink>
      </li>
    </ul>
    <RouterLink v-if="enabled" class="assistant-entry" :to="{ name: 'assistant' }">
      打开 AI 对话 <ArrowRight :size="15" aria-hidden="true" />
    </RouterLink>
    <p v-else class="card-empty">使用具备经营数据权限的账号登录后可查询。</p>
  </section>
</template>

<style scoped>
.assistant-entry { display: inline-flex; align-items: center; gap: 6px; width: fit-content; color: var(--brand-text); font-weight: 600; margin-top: auto; }
.prompt-row:hover { background: var(--brand-soft); color: var(--brand-text); }
</style>
