import { useSettings } from './settings'

export function showAmount(value: number, locale: string, unit?: string) {
  const digits = new Intl.NumberFormat(locale, { maximumFractionDigits: 2, signDisplay: 'negative' }).format(value)
  return unit ? `${digits} ${unit}` : digits
}

export function Amount({ value, unit }: { value: number; unit?: string | undefined }) {
  return <span className="fl-figures fl-amount">{showAmount(value, useSettings().locale, unit)}</span>
}
