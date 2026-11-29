import { h, type FunctionalComponent } from 'vue'
import KnowledgeReferences from '@/features/knowledge/KnowledgeReferences.vue'
import type { AgentAnswer } from '../contracts'
import type { BoundLeaf, LeafType } from './contracts'
import UiComparison from './UiComparison.vue'
import UiMetricGrid from './UiMetricGrid.vue'
import UiReadOnlyCard from './UiReadOnlyCard.vue'

interface BlockProps { block: BoundLeaf; answer: AgentAnswer }

const comparison: FunctionalComponent<BlockProps> = ({ block }) => h(UiComparison, { block })

/** 组件只接收本轮绑定。类型和渲染实现均由前端注册，布局无法引入模板或动作。 */
export const componentRegistry: Readonly<Record<LeafType, FunctionalComponent<BlockProps>>> = Object.freeze({
  text: ({ answer }) => h('p', answer.summary),
  kpi: ({ block }) => block.fact?.tool === 'querySalesStatistics'
    ? h(UiMetricGrid, { sales: block.fact.data.statistics }) : null,
  bar: comparison,
  line: comparison,
  pie: comparison,
  table: comparison,
  inventory: ({ block }) => block.fact?.tool === 'queryInventory'
    ? h(UiReadOnlyCard, { stock: block.fact.data.inventory }) : null,
  citations: ({ block, answer }) => block.fact?.tool === 'searchKnowledge'
    ? h(KnowledgeReferences, { result: block.fact.data.knowledge, scope: answer.scope }) : null,
  advice: ({ answer }) => answer.advice ? h(UiReadOnlyCard, { advice: answer.advice }) : null,
})
