import { InputNumber, Select, Switch } from 'antd'
import { useEffect, useRef, type ComponentProps } from 'react'
import { SETTLE_MILLIS } from './settings'

interface ToggleProps extends Omit<ComponentProps<typeof Switch>, 'value' | 'checked' | 'onChange'> {
  value?: boolean
  onChange?: (value: boolean) => void
}

export function Toggle({ value = false, ...rest }: ToggleProps) {
  return <Switch checked={value} checkedChildren="On" unCheckedChildren="Off" {...rest} />
}

interface AmountInputProps extends Omit<ComponentProps<typeof InputNumber<number>>, 'suffix' | 'controls'> {
  unit?: string | undefined
}

export function AmountInput({ unit, ...rest }: AmountInputProps) {
  return <InputNumber<number> controls={false} suffix={unit} className="fl-amount-input" {...rest} />
}

interface ChoiceProps extends Omit<ComponentProps<typeof Select<string>>, 'options' | 'showSearch'> {
  options: readonly (string | { value: string; label: string })[]
}

export function Choice({ options, ...rest }: ChoiceProps) {
  return <Select<string> showSearch={{ optionFilterProp: 'label' }} options={options.map((option) => (typeof option === 'string' ? { value: option, label: option } : option))} {...rest} />
}

interface SearchPickProps {
  label: string
  options: readonly { value: string; label: string }[]
  isLoading?: boolean
  onSearch?: (text: string) => void
  onPick: (value: string) => void
}

export function SearchPick({ label, options, isLoading = false, onSearch, onPick }: SearchPickProps) {
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  useEffect(
    () => () => {
      clearTimeout(timer.current)
    },
    [],
  )
  const settle = (text: string) => {
    clearTimeout(timer.current)
    timer.current = setTimeout(() => onSearch?.(text), SETTLE_MILLIS)
  }
  return (
    <Select<string>
      aria-label={label}
      placeholder={label}
      className="fl-search-pick"
      value={null}
      showSearch={onSearch ? { filterOption: false, onSearch: settle } : { optionFilterProp: 'label' }}
      loading={isLoading}
      notFoundContent={isLoading ? 'Searching' : 'Nothing found'}
      options={[...options]}
      onChange={onPick}
    />
  )
}
