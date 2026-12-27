import { WarningOutlined } from '@ant-design/icons'
import { Button, Form } from 'antd'
import { useEffect, useEffectEvent, useRef, useState, type ReactNode } from 'react'
import { useLocation } from 'react-router'
import { asFailure, type Failure } from './failure'
import { Trace } from './StateView'

type Values = Record<string, unknown>
type Check = (value: unknown, all: Values) => string | undefined

interface FormPageProps<V extends object> {
  submit: string
  saved: string
  initial?: Partial<V>
  onSave: (values: V) => Promise<unknown>
  onLoadNewer?: () => Promise<Partial<V>>
  children: ReactNode
}

const NEWER_EXISTS = 412
const NEAREST = { focus: true, block: 'nearest', scrollMode: 'if-needed' } as const

function pathOf(pointer: string) {
  return pointer
    .replace(/^#?\//, '')
    .split('/')
    .map((part) => part.replaceAll('~1', '/').replaceAll('~0', '~'))
    .map((part) => (/^\d+$/.test(part) ? Number(part) : part))
}

function elementOf(field: unknown) {
  const element = field && typeof field === 'object' && 'nativeElement' in field ? field.nativeElement : field
  return element instanceof HTMLElement ? element : undefined
}

interface FormFieldProps {
  name: string | string[]
  label: string
  help?: string
  check?: Check
  hidden?: boolean
  children: ReactNode
}

export function FormField({ name, label, help, check, hidden = false, children }: FormFieldProps) {
  const form = Form.useFormInstance<Values>()
  const validator = (_rule: unknown, value: unknown) => {
    const fault = check?.(value, form.getFieldsValue())
    return fault ? Promise.reject(new Error(fault)) : Promise.resolve()
  }
  return (
    <Form.Item name={name} label={label} extra={help} hidden={hidden} rules={[{ validator }]}>
      {children}
    </Form.Item>
  )
}

export function FormPage<V extends object>(props: FormPageProps<V>) {
  const { pathname } = useLocation()
  return <Fields key={pathname} {...props} />
}

function Fields<V extends object>(props: FormPageProps<V>) {
  const { submit, saved, initial, onSave, onLoadNewer, children } = props
  const [form] = Form.useForm<Values>()
  const busy = useRef(false)
  const typed = useRef(false)
  const [phase, setPhase] = useState<'open' | 'saving' | 'saved'>('open')
  const [failure, setFailure] = useState<Failure>()
  const known = JSON.stringify(initial)
  const seen = useRef(known)

  function fill(values: Values) {
    const empty = Object.fromEntries(Object.keys(form.getFieldsValue()).map((name) => [name, undefined]))
    form.setFieldsValue({ ...empty, ...values })
    typed.current = false
  }

  const takeOver = useEffectEvent(() => {
    if (busy.current || seen.current === known) return
    seen.current = known
    if (initial && !typed.current) fill(initial as Values)
  })
  useEffect(() => {
    takeOver()
  }, [known, phase])

  function showFaults(refused: Failure) {
    const byField = Object.groupBy(refused.faults ?? [], ({ pointer }) => pointer)
    const faults = Object.entries(byField).map(([pointer, ofField = []]) => ({ name: pathOf(pointer), errors: ofField.map(({ detail }) => detail) }))
    const shown = faults
      .flatMap((fault) => {
        const element = elementOf(form.getFieldInstance(fault.name))
        return element ? [{ ...fault, element }] : []
      })
      .toSorted((one, other) => (one.element.compareDocumentPosition(other.element) & Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1))
    form.setFields(shown.map(({ name, errors }) => ({ name, errors })))
    const [first] = shown
    if (first) form.scrollToField(first.name, NEAREST)
    const unknown = faults.filter(({ name }) => !shown.some((fault) => fault.name === name)).flatMap(({ errors }) => errors)
    setFailure({ ...refused, message: [refused.message, ...unknown].join(' ') })
  }

  async function save(values: Values) {
    if (busy.current) return
    busy.current = true
    typed.current = false
    setPhase('saving')
    setFailure(undefined)
    try {
      await onSave(values as V)
      setPhase(typed.current ? 'open' : 'saved')
    } catch (thrown) {
      typed.current = true
      setPhase('open')
      const { message, status, traceId, faults } = asFailure(thrown)
      showFaults({ message, status, traceId, faults })
    } finally {
      busy.current = false
    }
  }

  async function loadNewer(load: () => Promise<Partial<V>>, whole: HTMLFormElement | null) {
    if (busy.current) return
    busy.current = true
    try {
      fill((await load()) as Values)
      setFailure(undefined)
      whole?.querySelector<HTMLElement>('.ant-form-item :is(input, textarea, [role=switch])')?.focus()
    } catch (thrown) {
      setFailure({ status: NEWER_EXISTS, message: asFailure(thrown).message })
    } finally {
      busy.current = false
    }
  }

  return (
    <Form
      className="fl-form"
      form={form}
      layout="vertical"
      requiredMark={false}
      initialValues={initial}
      scrollToFirstError={NEAREST}
      onFinish={(values) => void save(values)}
      onValuesChange={() => {
        typed.current = true
        setPhase((before) => (before === 'saved' ? 'open' : before))
      }}
    >
      {failure ? (
        <div role="alert" className="fl-form-failure">
          <p className="fl-state-title fl-danger">
            <WarningOutlined aria-hidden /> {failure.status === NEWER_EXISTS ? 'Somebody changed this in the meantime' : 'Not saved'}
          </p>
          <p>{failure.message}</p>
          {failure.status === NEWER_EXISTS && onLoadNewer ? (
            <Button onClick={(event) => void loadNewer(onLoadNewer, event.currentTarget.closest('form'))}>Load the newer version</Button>
          ) : null}
          <Trace id={failure.traceId} />
        </div>
      ) : null}
      {children}
      <div className="fl-form-end">
        <Button type="primary" htmlType="submit" loading={phase === 'saving'}>
          {submit}
        </Button>
        <span role="status">{phase === 'saved' ? saved : ''}</span>
      </div>
    </Form>
  )
}
