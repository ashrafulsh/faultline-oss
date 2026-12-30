interface GaugeProps {
  label: string
  value: number
  most: number
  text: string
}

const NEARLY_FULL = 0.8

export function Gauge({ label, value, most, text }: GaugeProps) {
  const share = most > 0 ? Math.min(1, value / most) : 0
  return (
    <div className="fl-gauge">
      <span>{text}</span>
      <div role="meter" aria-label={label} aria-valuemin={0} aria-valuemax={most} aria-valuenow={value} aria-valuetext={text}>
        <span className={share > NEARLY_FULL ? 'fl-ink-danger' : 'fl-ink-warn'} style={{ width: `${String(share * 100)}%` }} />
      </div>
    </div>
  )
}
