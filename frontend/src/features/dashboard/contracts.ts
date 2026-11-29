export type Period = '7d' | '30d' | 'month'
export type MetricKey = 'sales' | 'orders' | 'customers' | 'stockWarnings'

export interface DateRange {
  start: string
  end: string
}

export interface DashboardMetric {
  key: MetricKey
  value: number | null
  change: number | null
  changeKind: 'PERCENT' | 'COUNT'
}

export interface TrendPoint {
  date: string
  amount: number | null
  previousDate: string
  previousAmount: number | null
}

export interface CategoryShare {
  category: string
  amount: number
  percentage: number
}

export interface RankedProduct {
  sku: string
  name: string
  icon: 'headphones' | 'keyboard' | 'speaker' | 'mouse' | 'cable' | 'package'
  units: number
  amount: number
  change: number | null
}

export interface DashboardAlert {
  title: string
  detail: string
  severity: 'critical' | 'warning' | 'neutral'
}

export interface DashboardActivity {
  title: string
  date: string
  type: 'data' | 'inventory' | 'report'
}

interface SalesTotals { amount: number; orders: number; units: number; customers: number }

interface SourceDetails {
  summary: {
    analysisDate: string
    currentRange: DateRange
    previousRange: DateRange
    current: SalesTotals | null
    previous: SalesTotals | null
    unitsDelta: number | null
    unitsChangePercent: number | null
    missingCurrent: string[]
    missingPrevious: string[]
  }
  datasetRange: DateRange | null
  contributions: { sku: string; product: string; currentUnits: number; previousUnits: number; delta: number }[]
}

export interface DashboardSnapshot {
  source: 'DEMO' | 'SIMULATED_DB'
  shop: { code: string; name: string }
  period: Period
  currentRange: DateRange
  previousRange: DateRange
  inventoryAsOf: string | null
  metrics: DashboardMetric[]
  trend: TrendPoint[]
  composition: CategoryShare[]
  products: RankedProduct[]
  alerts: DashboardAlert[]
  activity: DashboardActivity[]
  sourceDetails?: SourceDetails | null
}

export const periods: { value: Period; label: string; short: string }[] = [
  { value: '7d', label: '近 7 天', short: '7 天' },
  { value: '30d', label: '近 30 天', short: '30 天' },
  { value: 'month', label: '本月', short: '本月' },
]
