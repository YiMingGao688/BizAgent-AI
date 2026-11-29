export type LedgerKind = 'products' | 'orders' | 'inventory'

export const ledgers = {
  products: {
    title: '商品管理', permission: 'product:read', placeholder: '搜索商品名称、SPU 或 SKU',
    columns: ['商品名称', '商品编码', '分类', '状态', 'SKU 数'],
    states: ['ON_SALE', 'OFF_SALE'],
  },
  orders: {
    title: '订单管理', permission: 'order:read', placeholder: '搜索订单号前缀',
    columns: ['订单号', '状态', '下单时间'],
    states: ['PENDING', 'PAID', 'SHIPPED', 'COMPLETED', 'CANCELLED', 'REFUNDED'],
  },
  inventory: {
    title: '库存管理', permission: 'inventory:read', placeholder: '搜索 SKU 或商品名称',
    columns: ['SKU', '商品名称', '可售数量', '七日销量', '覆盖天数', '库存状态'],
    states: ['NORMAL', 'AT_RISK', 'OUT_OF_STOCK', 'NO_SALES', 'UNKNOWN'],
  },
} as const

export const labels: Record<string, string> = {
  ON_SALE: '在售', OFF_SALE: '下架',
  PENDING: '待支付', PAID: '已支付', SHIPPED: '已发货', COMPLETED: '已完成',
  CANCELLED: '已取消', REFUNDED: '已退款',
  NORMAL: '正常', AT_RISK: '低于预警线', OUT_OF_STOCK: '无库存', NO_SALES: '近七日无销量', UNKNOWN: '数据缺失',
}

export function badgeTone(state: string) {
  if (state === 'AT_RISK' || state === 'OUT_OF_STOCK') return 'risk'
  if (state === 'PENDING') return 'pending'
  if (state === 'NORMAL' || state === 'ON_SALE' || state === 'COMPLETED' || state === 'PAID') return 'positive'
  return 'neutral'
}

export interface Page<T> { items: T[]; total: number; page: number; size: number }
export interface Category { id: number; name: string }
export interface Product {
  id: number; code: string; name: string; categoryName: string; status: string; skuCount: number
}
export interface ProductDetail {
  product: Product
  skus: { id: number; code: string; specification: string; listPrice: number; status: string }[]
}
export interface Order { id: number; number: string; status: string; orderedAt: string }
export interface OrderDetail {
  order: Order
  payment: { paidAt: string | null; amount: number | null } | null
  items: { line: number; sku: string; name: string; quantity: number; unitPrice: number; amount: number }[]
}
export interface Inventory {
  id: number; sku: string; product: string; specification: string
  available: number | null; snapshotAt: string | null; paidUnits: number | null
  coverageDays: number | null; state: string
}
export type LedgerRow = Product | Order | Inventory
export type LedgerDetail = ProductDetail | Order | OrderDetail | Inventory

export function dateTime(date: string | null) {
  return date ? date.replace('T', ' ').slice(0, 19) : '—'
}
