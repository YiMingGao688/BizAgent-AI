import type { Evidence, ToolName } from '../contracts'

export type LeafType = 'text' | 'kpi' | 'bar' | 'line' | 'pie' | 'table' | 'inventory' | 'citations' | 'advice'
export type View = 'summary' | 'salesTotals' | 'periodUnits' | 'dailyAmount' | 'skuUnits' | 'skuMix' | 'stock' | 'sources' | 'suggestion'
/** 用户显式选择的只读格式。不携带原证据编号或查询参数。 */
export type PresentationFormat = 'BAR' | 'TABLE'

export interface UiLeaf {
  /** 服务端白名单组件和展示口径 */
  type: LeafType
  view: View
  /** 服务端按展示口径生成的标题 */
  title: string
  /** 当前答复内的证据、摘要或建议引用 */
  dataRef: string
}

interface UiGroup {
  type: 'group'
  /** 宽屏列数，窄屏纵向排列 */
  columns: 1 | 2
  children: UiLeaf[]
}

export interface UiLayout {
  version: 1
  nodes: (UiLeaf | UiGroup)[]
}

export interface BoundLeaf {
  node: UiLeaf
  /** 已在同一答复中解析的证据，摘要及建议由答复自身提供 */
  fact?: Evidence
}

interface BoundGroup { columns: 1 | 2; leaves: BoundLeaf[] }

const views: Record<View, { types: readonly LeafType[]; source: ToolName | 'summary' | 'advice' }> = {
  summary: { types: ['text'], source: 'summary' },
  salesTotals: { types: ['kpi', 'table'], source: 'querySalesStatistics' },
  periodUnits: { types: ['bar', 'table'], source: 'querySalesStatistics' },
  dailyAmount: { types: ['bar', 'line', 'table'], source: 'querySalesTrend' },
  skuUnits: { types: ['bar', 'table'], source: 'querySkuContribution' },
  skuMix: { types: ['pie'], source: 'querySkuContribution' },
  stock: { types: ['inventory'], source: 'queryInventory' },
  sources: { types: ['citations'], source: 'searchKnowledge' },
  suggestion: { types: ['advice'], source: 'advice' },
}

/** 只从本答复解析服务端绑定。未知版本、组件或来源走固定答复视图。 */
export function resolveLayout(layout: UiLayout | null | undefined, facts: Evidence[], hasAdvice: boolean) {
  if (layout?.version !== 1 || !Array.isArray(layout.nodes) || !layout.nodes.length || layout.nodes.length > 12) return null
  const evidence = new Map(facts.map(fact => [fact.ref, fact]))
  const groups: BoundGroup[] = []
  let count = 0
  for (const node of layout.nodes) {
    if (!node || typeof node !== 'object') return null
    const group = node.type === 'group'
    const columns = group ? node.columns : 1
    const children = group ? node.children : [node]
    if ((columns !== 1 && columns !== 2) || !Array.isArray(children) || children.length < 1 || children.length > 4) return null
    count += children.length + Number(group)
    if (count > 12) return null
    const leaves: BoundLeaf[] = []
    for (const leaf of children) {
      if (!leaf || !Object.hasOwn(views, leaf.view) || typeof leaf.title !== 'string' || leaf.title.length > 80
          || typeof leaf.dataRef !== 'string' || leaf.dataRef.length > 80) return null
      const view = views[leaf.view]
      if (!view.types.includes(leaf.type)) return null
      if (view.source === 'summary' || view.source === 'advice') {
        if (view.source !== leaf.dataRef || (view.source === 'advice' && !hasAdvice)) return null
        leaves.push({ node: leaf })
      } else {
        const fact = evidence.get(leaf.dataRef)
        if (fact?.tool !== view.source) return null
        leaves.push({ node: leaf, fact })
      }
    }
    groups.push({ columns, leaves })
  }
  return groups
}

/** 仅当答复中存在唯一兼容图表时提供明确的原口径切换入口。 */
export function alternateFormat(layout: BoundGroup[] | null): PresentationFormat | null {
  const candidates = layout?.flatMap(group => group.leaves).filter(({ node }) => {
    const types = views[node.view].types
    return (node.type === 'bar' || node.type === 'table') && types.includes('bar') && types.includes('table')
  })
  if (candidates?.length !== 1) return null
  return candidates[0]?.node.type === 'bar' ? 'TABLE' : 'BAR'
}
