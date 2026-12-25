import { InputNumber, Select, Switch } from 'antd'
import type { ComponentProps } from 'react'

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
