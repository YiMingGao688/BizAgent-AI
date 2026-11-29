import axios from 'axios'
import type { DateRange } from '@/features/dashboard/contracts'
import type { KnowledgeScope } from '@/features/knowledge/contracts'
import { csrfHeaders } from '@/features/iam/authStore'
import { http } from '@/shared/http'

export type Scope = KnowledgeScope
export type State = 'PREVIEW' | 'PENDING' | 'APPROVED' | 'EXECUTING' | 'EXECUTED'
  | 'REJECTED' | 'INVALIDATED' | 'RETRYABLE' | 'VERIFYING'
type Action = 'SUBMIT' | 'APPROVE' | 'REJECT' | 'RECOVER' | 'RETRY'

export const stages: Record<State, string> = {
  PREVIEW: '预览', PENDING: '待审批', APPROVED: '已批准待执行', EXECUTING: '执行中', EXECUTED: '已建单',
  REJECTED: '已驳回', INVALIDATED: '已失效', RETRYABLE: '已核对无单', VERIFYING: '结果待核对',
}

export const auditActions: Record<string, string> = {
  SUBMITTED: '发起人确认', APPROVED: '主管批准', REJECTED: '主管驳回', INVALIDATED: '业务条件失效',
  CLAIMED: '领取执行', EXECUTED: '成功建单', DENIED: '拦截请求', RETRIED: '主管确认重试',
  ROLLED_BACK: '确认原事务未建单', VERIFYING: '待核对原结果', RECONCILED: '核对原补货单',
}

/** 只展示服务端冻结的事实和支持的动作，数量不进入客户端审批请求。 */
export interface Draft {
  id: string
  analysisId: string
  proposal: {
    sku: string
    available: number
    snapshot: string
    coverageDays: number
    paidUnits: number
    previousPaidUnits: number
    analysisDate: string
    currentRange: DateRange
    previousRange: DateRange
    policyVersion: string
    quantity: number
  }
  citation: { documentName: string; version: number; page: number; chunkId: string; versionId: number } | null
  state: State
  revision: number
  ownerId: number
  approvedBy: number | null
  approvedVersion: number | null
  attempts: number
  expiresAt: string | null
  reason: string | null
  actions: Action[]
  receipt: { number: string; status: 'PENDING_RECEIPT'; quantity: number; createdAt: string } | null
  audit: { actorId: number; actionCode: string; note: string | null; createdAt: string }[]
}

export const executionPath = '/execution/replenishments'

/** 所有写操作由网页显式发起并使用当前同源 CSRF 凭据。 */
export async function mutateDraft(path: string, scope: Scope, parameters: Record<string, string | number | boolean>) {
  const headers = await csrfHeaders()
  const { data } = await http.post<Draft>(executionPath + path, { ...scope, ...parameters }, { headers, timeout: 30_000 })
  return data
}

export function executionError(error: unknown, fallback: string) {
  if (!axios.isAxiosError(error)) return fallback
  const response = error.response
  if (response?.status === 401 || response?.status === 403) return '当前账号或店铺范围不可执行此操作。'
  return typeof response?.data?.message === 'string' ? response.data.message : fallback
}

const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
})
export function timeLabel(instant: string | null) {
  return instant ? clock.format(new Date(instant)) : '—'
}
