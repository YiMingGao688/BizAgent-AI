<script setup lang="ts">
import { computed } from 'vue'
import { pdfLink, type KnowledgeScope, type SearchDebug } from './contracts'

const props = defineProps<{ details: SearchDebug; scope: KnowledgeScope }>()
const stages = computed(() => [
  { key: 'dense', title: '向量召回', hits: props.details.vectorRanks },
  { key: 'keyword', title: '关键词召回', hits: props.details.keywordRanks },
  { key: 'fusion', title: '融合排名', hits: props.details.fusedRanks },
  { key: 'rerank', title: '模型重排', hits: props.details.rerankRanks },
])
const labels: Record<string, string> = {
  total: '总计', embedding: '嵌入', dense: '向量通道', keyword: '关键词通道', fusion: '融合', rewrite: '重写', rerank: '重排',
}
const status: Record<string, string> = {
  KEYWORD_INDEX_PENDING: '部分生效版本待建立关键词索引',
  KEYWORD_ANALYZER_FAILED: '关键词分词暂不可用',
  DENSE_EVIDENCE_INSUFFICIENT: '稠密候选缺少编号或关键词佐证，未交付引用',
  KEYWORD_SEARCH_FAILED: '关键词索引暂时不可用',
  EMBEDDING_UNCONFIGURED: '向量通道未启用',
  EMBEDDING_BUDGET_EXHAUSTED: '嵌入请求额度已用完',
  VECTOR_SEARCH_FAILED: '向量索引暂时不可用',
  RERANK_DISABLED: '重排未启用，沿用已核验的召回顺序',
  RERANK_BUDGET_EXHAUSTED: '重排额度已用完，沿用已核验的召回顺序',
  RERANK_BELOW_THRESHOLD: '候选相关性不足，未交付引用',
  REWRITE_DISABLED: '重写未启用，沿用原问',
  REWRITE_LOCAL_CONTEXT: '已尝试本地上下文补充',
  REWRITE_REJECTED: '改写未通过条件校验，沿用原问',
  REWRITE_EMPTY: '模型未提供补充词，沿用原问',
}
function notice(code: string) {
  if (status[code]) return status[code]
  if (code.startsWith('RERANK_')) return '重排暂不可用，沿用已核验的召回顺序 · ' + code
  if (code.startsWith('REWRITE_')) return '重写暂不可用，沿用原问 · ' + code
  return code
}
</script>

<template>
  <div class="retrieval-trace" aria-label="检索调试结果">
    <dl class="trace-queries">
      <div><dt>原始查询</dt><dd>{{ details.originalQuery }}</dd></div>
      <div><dt>重写查询</dt><dd>{{ details.rewrittenQuery ?? '沿用原问' }}</dd></div>
    </dl>
    <ul v-if="details.result.notices?.length" class="trace-notices" aria-label="执行状态">
      <li v-for="code in details.result.notices" :key="code">{{ notice(code) }}</li>
    </ul>
    <div class="trace-time" aria-label="阶段用时">
      <span v-for="(ms, phase) in details.stageMs" :key="phase">{{ labels[phase] ?? phase }} {{ ms }} ms</span>
    </div>
    <details v-for="stage in stages" :key="stage.key" class="trace-stage" :open="stage.key === 'fusion' && !!stage.hits.length">
      <summary>{{ stage.title }} <span>{{ stage.hits.length }} 条</span></summary>
      <ol v-if="stage.hits.length">
        <li v-for="hit in stage.hits" :key="hit.chunkId">
          <span class="trace-rank">{{ hit.rank }}</span>
          <div>
            <a :href="pdfLink(scope, hit.versionId, hit)" target="_blank" rel="noopener noreferrer">{{ hit.documentName }}</a>
            <small>v{{ hit.version }} · 第 {{ hit.page }} 页 · {{ hit.score.toFixed(3) }} · {{ hit.sources.map(source => source === 'DENSE' ? '向量' : '关键词').join(' / ') }}</small>
          </div>
        </li>
      </ol>
      <p v-else>该阶段没有可展示候选。</p>
    </details>
    <p v-if="details.modelCalls.length" class="trace-models">
      {{ details.modelCalls.map(call => `${labels[call.stage] ?? call.stage} ${call.model} · ${call.elapsedMs} ms`).join(' / ') }}
    </p>
  </div>
</template>

<style scoped>
.retrieval-trace { font-size: var(--type-small); display: grid; gap: 7px; margin-bottom: 12px; }
.trace-queries { display: grid; gap: 5px; padding: 8px; background: var(--surface-muted, #f4f6fa); border-radius: 8px; }
.trace-queries dt, .trace-stage span, .trace-stage small, .trace-models { color: var(--muted); }
.trace-queries dd { overflow-wrap: anywhere; margin: 1px 0 0; }
.trace-notices { background: #fff6de; padding: 7px 8px; border-radius: 8px; color: #664710; list-style: none; }
.trace-time { display: flex; flex-wrap: wrap; gap: 4px; }
.trace-time span { padding: 2px 5px; border-radius: 5px; border: 1px solid var(--line); }
.trace-stage { border: 1px solid var(--line); border-radius: 8px; overflow: hidden; }
.trace-stage summary { cursor: pointer; padding: 6px 8px; font-weight: 650; }
.trace-stage summary span { float: right; font-weight: normal; }
.trace-stage ol { list-style: none; margin: 0; padding: 0 8px 4px; max-height: 190px; overflow: auto; }
.trace-stage li { display: flex; gap: 6px; padding: 4px 0; border-top: 1px solid var(--line); }
.trace-rank { min-width: 17px; font-variant-numeric: tabular-nums; }
.trace-stage a { color: var(--brand-text); overflow-wrap: anywhere; }
.trace-stage small { display: block; }
.trace-stage p { padding: 4px 8px; color: var(--muted); }
</style>
