import type { DateRange, TrendPoint } from '@/features/dashboard/contracts'
import type { KnowledgeSearch } from '@/features/knowledge/contracts'
import type { Inventory } from '@/features/business/ledger'
import type { UiLayout } from './ui/contracts'

export const prompts = [
  { id: 'overview', question: '帮我分析最近七天的店铺经营情况。' },
  { id: 'amount', question: '最近七天销售额是多少？' },
  { id: 'units', question: '最近七天卖出了多少件商品？' },
  { id: 'contribution', question: '哪些商品销量下降最严重？' },
  { id: 'inventory', question: 'SKU-A 还有多少库存？' },
  { id: 'coverage', question: 'SKU-A 的库存可以支撑多少天？' },
]

export interface ModelState {
  /** 应用已配置的模型模式 */
  mode: 'CONTROLLED' | 'DASHSCOPE' | 'DEEPSEEK' | 'UNAVAILABLE'
  /** 实际模型标识 */
  name: string | null
}

/** 两期使用同一支付口径。缺少覆盖时整期合计为空。 */
export interface SalesSummary {
  currentRange: DateRange
  previousRange: DateRange
  current: Totals | null
  previous: Totals | null
  unitsDelta: number | null
  unitsChangePercent: number | null
}

interface Totals { amount: number; orders: number; units: number; customers: number }
interface SkuContribution {
  sku: string
  product: string
  currentUnits: number
  previousUnits: number
  delta: number
}
type Arguments = { days: number; sku?: string } | { sku: string } | { query: string; topK: number }
export type ToolName = 'querySalesStatistics' | 'queryInventory' | 'querySalesTrend' | 'querySkuContribution' | 'searchKnowledge' | 'querySupplierLeadTime'
/** 应用只交付核验后的模拟供应商字段，暂无记录和调用失败均不显示数字。 */
interface SupplierQuote {
  status: 'AVAILABLE' | 'EMPTY' | 'UNAVAILABLE'
  source: 'SIMULATED_SUPPLIER_V1'
  sku: string
  supplierCode: string | null
  leadTimeDays: number | null
  weeklyCapacity: number | null
}
export type Evidence = {
  ref: string
  arguments: Arguments
} & (
  { tool: 'querySalesStatistics'; data: { statistics: SalesSummary } }
  | { tool: 'queryInventory'; data: { inventory: Inventory } }
  | { tool: 'querySalesTrend'; data: { trend: TrendPoint[] } }
  | { tool: 'querySkuContribution'; data: { contribution: { summary: SalesSummary; rows: SkuContribution[] } } }
  | { tool: 'searchKnowledge'; data: { knowledge: KnowledgeSearch } }
  | { tool: 'querySupplierLeadTime'; data: { supplier: SupplierQuote } }
)

/** 页面只渲染服务端已核验的事实。 */
export interface AgentAnswer {
  requestId: string
  status: 'ANSWER' | 'CLARIFY' | 'UNSUPPORTED'
  summary: string
  model: ModelState
  scope: { tenantId: number; tenantName: string; shopId: number; shopName: string }
  dataSource: 'SIMULATED_DB'
  analysisDate: string
  evidence: Evidence[]
  executions: { tool: ToolName; arguments: Arguments; evidenceRef: string }[]
  advice?: { status: string; quantity: number | null; message: string } | null
  /** 服务端已绑定的只读布局。旧答复和安全降级答复可以缺省。 */
  ui?: UiLayout | null
}

export const toolLabels: Record<ToolName, string> = {
  querySalesStatistics: '经营统计',
  queryInventory: 'SKU 库存',
  querySalesTrend: '销售趋势',
  querySkuContribution: '销量下降贡献',
  searchKnowledge: '企业知识检索',
  querySupplierLeadTime: '供应商交期 · MCP',
}

/** 当前主体与店铺范围内持久化的对话条目。 */
export interface Conversation {
  id: string
  title: string
  updatedAt: string
}

export type TaskStatus = 'ACCEPTED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'TIMED_OUT' | 'CANCELLED' | 'INTERRUPTED'

/** SSE 只交付工具名称、调用序号和完成状态。 */
export interface ToolStep {
  invocation: number
  tool: ToolName
  completed: boolean
}

/** 一条已受理任务及其用户消息、公开进度与已校验结果。 */
export interface AgentTask {
  id: string
  conversationId: string
  status: TaskStatus
  model: ModelState
  question: string
  steps: ToolStep[]
  result: AgentAnswer | null
  error: string | null
  sequence: number
}

export interface TaskEvent {
  taskId: string
  step: ToolStep | null
  result: AgentAnswer | null
  error: string | null
}

export function activeTask(task: AgentTask) {
  return task.status === 'ACCEPTED' || task.status === 'RUNNING'
}
