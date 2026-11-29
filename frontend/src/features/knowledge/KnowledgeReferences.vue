<script setup lang="ts">
import { ArrowUpRight, FileText } from 'lucide-vue-next'
import { pdfLink, vectorLabel, type KnowledgeScope, type KnowledgeSearch } from './contracts'

defineProps<{ result: KnowledgeSearch; scope: KnowledgeScope }>()
</script>

<template>
  <div class="kb-references">
    <p v-if="result.vectorSpace" class="kb-vector">{{ vectorLabel(result.vectorSpace) }}</p>
    <p v-if="result.status === 'UNAVAILABLE'" role="status">知识检索暂不可用。</p>
    <p v-else-if="result.status === 'EMPTY'" role="status">当前授权范围内缺少匹配的有效知识证据。</p>
    <ol v-else aria-label="核验通过的文档引用">
      <li v-for="item in result.references" :key="item.chunkId">
        <div class="reference-title"><FileText :size="16" /><strong>{{ item.documentName }}</strong></div>
        <div class="reference-meta">
          <span>版本 {{ item.version }} · 第 {{ item.page }} 页</span>
          <a :href="pdfLink(scope, item.versionId, item)" target="_blank" rel="noopener noreferrer">查看原页 <ArrowUpRight :size="13" /></a>
        </div>
        <p class="reference-excerpt">{{ item.excerpt }}</p>
      </li>
    </ol>
  </div>
</template>

<style scoped>
.kb-references { display: grid; gap: 8px; min-width: 0; color: var(--text); }
.kb-vector { color: var(--muted); font-size: var(--type-small); }
ol { display: grid; gap: 8px; list-style: none; padding: 0; margin: 0; }
li { display: grid; gap: 5px; padding: 12px; border: 1px solid var(--line); border-radius: 9px; background: #fafbff; }
.reference-title { display: flex; align-items: flex-start; gap: 7px; color: var(--ink); overflow-wrap: anywhere; }
.reference-title svg { flex: none; color: var(--brand-text); margin-top: 4px; }
.reference-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px; color: var(--muted); font-size: var(--type-small); }
.reference-meta a { display: inline-flex; align-items: center; gap: 3px; color: var(--brand-text); font-weight: 550; }
.reference-excerpt { color: var(--text); font-size: var(--type-small); white-space: pre-line; overflow-wrap: anywhere; }
.reference-excerpt { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 5; overflow: hidden; }
</style>
