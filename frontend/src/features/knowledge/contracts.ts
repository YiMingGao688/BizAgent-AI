export interface Library {
  id: number
  name: string
  adminOnly: boolean
}

export interface Version {
  id: number
  version: number
  status: 'UPLOADING' | 'PROCESSING' | 'READY' | 'FAILED' | 'RETIRED'
  stage: string
  pages: number | null
  chunks: number | null
  attempts: number
  error: string | null
  vectorSpace: string | null
  createdAt: string
  /** 只有相同范围的管理会话可见队列详情。 */
  traceId?: string | null
  retryAt?: string | null
  deliveryError?: string | null
  retryAllowed?: boolean
  paidReviewRequired?: boolean
}

export interface KnowledgeDocument {
  id: number
  libraryId: number
  name: string
  activeVersionId: number | null
  policyRegistered: boolean
  cleanupPending: boolean
  versions: Version[]
}

export interface KnowledgeReference {
  chunkId: string
  libraryId: number
  documentId: number
  versionId: number
  documentName: string
  version: number
  page: number
  excerpt: string
  score: number
  policyCode: string | null
  sources?: ('DENSE' | 'KEYWORD')[]
}

export interface KnowledgeSearch {
  status: 'MATCHED' | 'EMPTY' | 'UNAVAILABLE'
  vectorSpace: string | null
  references: KnowledgeReference[]
  strategy?: SearchStrategy
  notices?: string[]
}

export const searchStrategies = [
  { id: 'DENSE', label: '向量' },
  { id: 'KEYWORD', label: '关键词' },
  { id: 'HYBRID', label: '混合' },
  { id: 'HYBRID_RERANK', label: '混合 + 重排' },
  { id: 'REWRITE_HYBRID_RERANK', label: '重写 + 混合 + 重排' },
] as const
export type SearchStrategy = typeof searchStrategies[number]['id']

export interface RetrievalRank {
  rank: number
  chunkId: string
  documentName: string
  versionId: number
  version: number
  page: number
  score: number
  sources: string[]
}

export interface SearchDebug {
  result: KnowledgeSearch
  originalQuery: string
  rewrittenQuery: string | null
  vectorRanks: RetrievalRank[]
  keywordRanks: RetrievalRank[]
  fusedRanks: RetrievalRank[]
  rerankRanks: RetrievalRank[]
  stageMs: Record<string, number>
  modelCalls: { stage: string; model: string; inputTokens: number | null; outputTokens: number | null; elapsedMs: number; outcome: string }[]
}

export interface KnowledgeScope {
  tenantId: number
  shopId: number
}

export function pdfLink(scope: KnowledgeScope, versionId: number, ref?: Pick<KnowledgeReference, 'chunkId' | 'page'>) {
  const query = new URLSearchParams({ tenantId: String(scope.tenantId), shopId: String(scope.shopId) })
  if (ref) query.set('chunkId', ref.chunkId)
  return '/api/knowledge/versions/' + versionId + '/file?' + query + (ref ? '#page=' + ref.page : '')
}

export function vectorLabel(space: string | null) {
  if (space === 'TEST_128') return '测试向量 · Milvus'
  if (space === 'QWEN3_V4_1024') return 'Qwen3-Embedding · Milvus'
  return ''
}
