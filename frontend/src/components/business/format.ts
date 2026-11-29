const integer = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 0 })
const preciseMoney = new Intl.NumberFormat('zh-CN', {
  maximumFractionDigits: 2,
  minimumFractionDigits: 2,
})
const percent = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 1 })

export function quantity(value: number) {
  return integer.format(value)
}

export function currency(value: number, precise = false) {
  return '¥' + (precise ? preciseMoney : integer).format(value)
}

export function signedChange(value: number | null, rate = true) {
  if (value === null) return '无可比基期'
  const sign = value > 0 ? '+' : value < 0 ? '−' : ''
  return sign + percent.format(Math.abs(value)) + (rate ? '%' : '')
}
