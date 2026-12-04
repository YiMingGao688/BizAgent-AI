<script setup lang="ts">
import { ChevronDown } from 'lucide-vue-next'
import { computed } from 'vue'
import AnswerFacts from '../AnswerFacts.vue'
import type { AgentAnswer } from '../contracts'
import { alternateFormat, resolveLayout, type PresentationFormat } from './contracts'
import { componentRegistry } from './registry'

const props = defineProps<{ answer: AgentAnswer; latest: boolean; presenting: boolean }>()
const emit = defineEmits<{ present: [format: PresentationFormat] }>()
const layout = computed(() => resolveLayout(props.answer.ui, props.answer.evidence, !!props.answer.advice))
const hasSummary = computed(() => layout.value?.some(group => group.leaves.some(leaf => leaf.node.type === 'text')))
const alternate = computed(() => alternateFormat(layout.value))
</script>

<template>
  <p v-if="!hasSummary" class="plain-summary">{{ answer.summary }}</p>
  <slot />
  <div v-if="layout" class="schema-layout" :data-ui-version="answer.ui?.version">
    <div v-for="(group, index) in layout" :key="index" class="schema-row" :class="{ paired: group.columns === 2 }">
      <section v-for="(block, position) in group.leaves" :key="position" class="schema-block"
        :data-ui-component="block.node.type" :class="{ 'text-block': block.node.type === 'text' }">
        <h3 v-if="block.node.type !== 'text'">{{ block.node.title }}</h3>
        <component :is="componentRegistry[block.node.type]" :block="block" :answer="answer" />
      </section>
    </div>
  </div>
  <button v-if="alternate" class="presentation-switch" type="button" :disabled="presenting"
    title="沿用本条答复的数据和统计周期" @click="emit('present', alternate)">
    {{ alternate === 'TABLE' ? '显示为表格' : '显示为柱状图' }}
  </button>
  <details v-if="answer.evidence.length" class="result-details" :open="latest && !layout">
    <summary><ChevronDown :size="15" aria-hidden="true" />查询明细与工具记录</summary>
    <AnswerFacts :answer="answer" />
  </details>
</template>

<style scoped>
.plain-summary, .text-block { font-weight: 580; overflow-wrap: anywhere; }
.schema-layout { display: grid; gap: 12px; margin-top: 6px; container-type: inline-size; }
.schema-row { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; }
.schema-block { min-width: 0; padding: 14px; border: 1px solid var(--line); border-radius: 16px; background: var(--surface); }
.schema-block h3 { margin-bottom: 5px; color: var(--ink); font-size: 1rem; font-weight: 675; }
.text-block { padding: 3px 0; border: none; }
.presentation-switch { margin-top: 8px; min-height: 28px; padding: 2px 9px; border: 1px solid var(--line); border-radius: 6px;
  color: var(--brand-text); background: var(--surface); font-size: var(--type-small); }
.presentation-switch:hover:not(:disabled) { border-color: var(--line-strong); }
.presentation-switch:disabled { opacity: .6; }
.result-details { min-width: 0; }
.result-details > summary {
  display: flex; align-items: center; gap: 5px; font-size: var(--type-small); color: var(--brand-text);
  width: fit-content; min-height: 28px; cursor: pointer;
}
.result-details:not([open]) > summary svg { transform: rotate(-90deg); }
.result-details .answer-facts { margin-top: 4px; }
@container (min-width: 580px) {
  .schema-row.paired { grid-template-columns: repeat(2, minmax(0, 1fr)); align-items: start; }
}
</style>
