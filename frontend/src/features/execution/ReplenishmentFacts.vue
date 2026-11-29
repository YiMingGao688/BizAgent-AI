<script setup lang="ts">
import { ArrowUpRight } from 'lucide-vue-next'
import { pdfLink } from '@/features/knowledge/contracts'
import { dateTime } from '@/features/business/ledger'
import { quantity } from '@/components/business/format'
import type { Draft, Scope } from './contracts'

defineProps<{ draft: Draft; scope: Scope }>()
</script>

<template>
  <div class="proposal">
    <div class="proposal-metrics">
      <div><span>建议补货</span><strong>{{ quantity(draft.proposal.quantity) }} 件</strong></div>
      <div><span>可售库存</span><strong>{{ quantity(draft.proposal.available) }} 件</strong></div>
      <div><span>预计可覆盖</span><strong>{{ draft.proposal.coverageDays }} 天</strong></div>
    </div>
    <dl class="proposal-facts">
      <div><dt>SKU 与快照</dt><dd>{{ draft.proposal.sku }} · {{ dateTime(draft.proposal.snapshot) }}</dd></div>
      <div><dt>本期支付销量</dt><dd>{{ draft.proposal.currentRange.start }} 至 {{ draft.proposal.currentRange.end }} · {{ draft.proposal.paidUnits }} 件</dd></div>
      <div><dt>对照期销量</dt><dd>{{ draft.proposal.previousRange.start }} 至 {{ draft.proposal.previousRange.end }} · {{ draft.proposal.previousPaidUnits }} 件</dd></div>
      <div><dt>政策版本</dt><dd>{{ draft.proposal.policyVersion }}</dd></div>
      <div><dt>制度依据</dt><dd>
        <a v-if="draft.citation" :href="pdfLink(scope, draft.citation.versionId, draft.citation)" target="_blank" rel="noopener noreferrer">
          {{ draft.citation.documentName }} · 版本 {{ draft.citation.version }} · 第 {{ draft.citation.page }} 页 <ArrowUpRight :size="14" />
        </a>
        <span v-else>当前制度原件不可见</span>
      </dd></div>
    </dl>
  </div>
</template>

<style scoped>
.proposal { display: grid; gap: 14px; }
.proposal-metrics { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.proposal-metrics div { display: grid; gap: 2px; padding: 8px 11px; background: #f4f7fe; border-radius: 10px; }
.proposal-metrics span, dt { color: var(--muted); font-size: var(--type-small); }
.proposal-metrics strong { color: var(--ink); font-size: 1.14rem; font-variant-numeric: tabular-nums; }
.proposal-facts { display: grid; gap: 7px; }
.proposal-facts div { display: grid; grid-template-columns: 92px minmax(0, 1fr); gap: 10px; }
dd { overflow-wrap: anywhere; }
a { color: var(--brand-text); display: inline-flex; gap: 4px; align-items: center; }
@media (max-width: 470px) { .proposal-facts div { grid-template-columns: 1fr; gap: 0; } }
</style>
