<script setup lang="ts">
import { CheckCircle2, ChevronDown } from 'lucide-vue-next'
import { computed } from 'vue'
import SalesTrendChart from '@/components/business/SalesTrendChart.vue'
import { currency, quantity, signedChange } from '@/components/business/format'
import { dateTime } from '@/features/business/ledger'
import KnowledgeReferences from '@/features/knowledge/KnowledgeReferences.vue'
import { toolLabels, type AgentAnswer } from './contracts'

const props = defineProps<{ answer: AgentAnswer }>()
const facts = computed(() => props.answer.advice
  ? [...props.answer.evidence.filter(fact => fact.tool === 'searchKnowledge'),
    ...props.answer.evidence.filter(fact => fact.tool !== 'searchKnowledge')]
  : props.answer.evidence)

function amount(value: number | undefined) {
  return value === undefined ? '数据缺失' : currency(value, true)
}

function count(value: number | null | undefined) {
  return value == null ? '数据缺失' : quantity(value)
}
</script>

<template>
  <div class="answer-facts">
    <section v-for="fact in facts" :key="fact.ref" class="answer-fact">
      <h3>{{ fact.tool === 'querySkuContribution' && 'sku' in fact.arguments ? '单品销量变化' : toolLabels[fact.tool] }}</h3>
      <template v-if="fact.tool === 'querySalesStatistics'">
        <div v-for="stats in [fact.data.statistics]" :key="fact.ref">
          <p class="fact-period">本期 {{ stats.currentRange.start }} ～ {{ stats.currentRange.end }}</p>
          <p class="fact-period">对照期 {{ stats.previousRange.start }} ～ {{ stats.previousRange.end }}</p>
          <div class="table-scroll">
            <table>
              <thead><tr><th scope="col">支付指标</th><th scope="col">本期</th><th scope="col">对照期</th></tr></thead>
              <tbody>
                <tr><th scope="row">原实付金额</th><td>{{ amount(stats.current?.amount) }}</td><td>{{ amount(stats.previous?.amount) }}</td></tr>
                <tr><th scope="row">支付订单数</th><td>{{ count(stats.current?.orders) }}</td><td>{{ count(stats.previous?.orders) }}</td></tr>
                <tr><th scope="row">支付销量（件）</th><td>{{ count(stats.current?.units) }}</td><td>{{ count(stats.previous?.units) }}</td></tr>
                <tr><th scope="row">去重支付客户数</th><td>{{ count(stats.current?.customers) }}</td><td>{{ count(stats.previous?.customers) }}</td></tr>
              </tbody>
            </table>
          </div>
          <p v-if="stats.unitsDelta !== null" class="fact-period">
            销量变化 {{ signedChange(stats.unitsDelta, false) }} 件（{{ signedChange(stats.unitsChangePercent) }}）
          </p>
        </div>
      </template>
      <KnowledgeReferences v-else-if="fact.tool === 'searchKnowledge'" :result="fact.data.knowledge" :scope="answer.scope" />
      <template v-else-if="fact.tool === 'querySupplierLeadTime'">
        <div v-for="quote in [fact.data.supplier]" :key="fact.ref">
          <p class="fact-period">模拟供应商目录 · {{ quote.sku }}</p>
          <dl v-if="quote.status === 'AVAILABLE'" class="stock-grid">
            <div><dt>供应商编号</dt><dd>{{ quote.supplierCode }}</dd></div>
            <div><dt>交付周期</dt><dd>{{ quote.leadTimeDays }} 个自然日</dd></div>
            <div><dt>每周供应能力</dt><dd>{{ count(quote.weeklyCapacity) }} 件</dd></div>
          </dl>
          <p v-else class="fact-period">{{ quote.status === 'EMPTY' ? '当前店铺暂无该 SKU 的供货记录。' : '供货工具暂不可用。' }}</p>
        </div>
      </template>
      <template v-else-if="fact.tool === 'queryInventory'">
        <div v-for="stock in [fact.data.inventory]" :key="stock.sku">
          <p>{{ stock.sku }} · {{ stock.product }}</p>
          <dl class="stock-grid">
            <div><dt>可售件数</dt><dd>{{ count(stock.available) }}</dd></div>
            <div><dt>覆盖天数</dt><dd>{{ stock.coverageDays ?? '暂无可核验值' }}</dd></div>
            <div><dt>近七日支付销量</dt><dd>{{ count(stock.paidUnits) }}</dd></div>
          </dl>
          <p class="fact-period">库存快照 {{ stock.snapshotAt ? dateTime(stock.snapshotAt) : '数据缺失' }}（北京时间）</p>
        </div>
      </template>
      <SalesTrendChart v-else-if="fact.tool === 'querySalesTrend'" :points="fact.data.trend" />
      <template v-else-if="fact.tool === 'querySkuContribution'">
        <div v-for="contribution in [fact.data.contribution]" :key="fact.ref">
          <p class="fact-period">
            本期 {{ contribution.summary.currentRange.start }} ～ {{ contribution.summary.currentRange.end }}，
            对照期 {{ contribution.summary.previousRange.start }} ～ {{ contribution.summary.previousRange.end }}
          </p>
          <div v-if="contribution.rows.length" class="table-scroll">
            <table>
              <thead><tr><th scope="col">商品与 SKU</th><th scope="col">本期（件）</th><th scope="col">对照期（件）</th><th scope="col">变化（件）</th></tr></thead>
              <tbody>
                <tr v-for="row in contribution.rows" :key="row.sku">
                  <th scope="row">{{ row.product }}<small>{{ row.sku }}</small></th>
                  <td>{{ quantity(row.currentUnits) }}</td><td>{{ quantity(row.previousUnits) }}</td>
                  <td :class="{ unfavorable: row.delta < 0 }">{{ signedChange(row.delta, false) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else class="fact-period">
            {{ !contribution.summary.current || !contribution.summary.previous ? '周期覆盖不足，暂无可核验的销量变化。'
              : 'sku' in fact.arguments ? '暂无可核验的单品销量记录。' : '两期没有销量下降项。' }}
          </p>
        </div>
      </template>
    </section>

    <details v-if="answer.executions.length" class="assistant-executions">
      <summary><CheckCircle2 :size="16" aria-hidden="true" />已完成 {{ answer.executions.length }} 项工具查询<ChevronDown :size="15" aria-hidden="true" /></summary>
      <ul>
        <li v-for="run in answer.executions" :key="run.evidenceRef">
          <strong>{{ toolLabels[run.tool] }}</strong>
          <span>{{ 'sku' in run.arguments ? run.arguments.sku : 'query' in run.arguments ? run.arguments.query
            : '最近 ' + run.arguments.days + ' 个完整自然日' }}</span>
          <code>{{ run.tool }}</code>
        </li>
      </ul>
    </details>
  </div>
</template>

<style scoped>
.answer-facts { display: grid; gap: 14px; min-width: 0; }
.answer-fact { min-width: 0; padding: 15px; border: 1px solid var(--line); border-radius: 12px; }
.answer-fact h3 { font-size: 1rem; margin-bottom: 6px; font-weight: 650; }
.fact-period { font-size: var(--type-small); color: var(--muted); }
.table-scroll { width: 100%; overflow-x: auto; margin-block: 9px; }
table { border-collapse: collapse; width: 100%; min-width: 290px; font-variant-numeric: tabular-nums; }
th, td { padding: 8px 9px; border-bottom: 1px solid var(--line); text-align: right; white-space: nowrap; }
th:first-child { text-align: left; }
th { font-weight: 550; }
thead { background: #f2f5fa; color: var(--muted); }
th small { display: block; color: var(--subtle); font-weight: 400; }
.stock-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-block: 12px; }
.stock-grid dt { color: var(--muted); font-size: var(--type-small); }
.stock-grid dd { font-weight: 640; font-variant-numeric: tabular-nums; }
.assistant-executions { background: #f4f7fb; border-radius: 10px; color: var(--muted); padding: 10px 12px; }
.assistant-executions summary { display: flex; gap: 7px; align-items: center; width: fit-content; color: var(--text); cursor: pointer; }
.assistant-executions ul { margin-top: 8px; }
.assistant-executions li { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; padding: 6px 0; font-size: var(--type-small); }
.assistant-executions code { overflow-wrap: anywhere; }
@media (max-width: 465px) { .stock-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
</style>
