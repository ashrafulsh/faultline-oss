import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { getGetTenantSettingsUrl, getReplaceTenantSettingsUrl, type TenantSetting, type TenantSettings, type TenantSettingValues } from '../../target/generated/inventory'
import { requestVersion, type Version } from '../api/request'
import { useSession } from '../session/session'
import { AmountInput, asFailure, FormField, FormPage, PageHeader, StateView, Toggle, useSettings } from '../ui'

const KEY = ['tenant-settings']

function read(signal?: AbortSignal) {
  return requestVersion<TenantSettings>(getGetTenantSettingsUrl(), signal ? { signal } : {})
}

function valuesOf({ content }: Version<TenantSettings>): TenantSettingValues {
  return { settings: Object.fromEntries(content.items.map(({ key, value }) => [key, value])) }
}

function Field({ setting }: { setting: TenantSetting }) {
  const { locale } = useSettings()
  const { key, type, title, help, standard, unit } = setting
  const name = ['settings', key]
  if (type === 'boolean') {
    return (
      <FormField name={name} label={title} help={`${help} Normally ${standard === true ? 'on' : 'off'}.`}>
        <Toggle />
      </FormField>
    )
  }
  const minimum = setting.minimum ?? 0
  const maximum = setting.maximum ?? 0
  const show = (amount: number) => amount.toLocaleString(locale)
  const range = `${show(minimum)} to ${show(maximum)}`
  const check = (value: unknown) =>
    typeof value === 'number' && Number.isInteger(value) && value >= minimum && value <= maximum ? undefined : `Write a whole number from ${range}.`
  return (
    <FormField name={name} label={title} help={`${help} From ${range}, normally ${show(Number(standard))}.`} check={check}>
      <AmountInput unit={unit ?? undefined} />
    </FormField>
  )
}

function Settings() {
  const client = useQueryClient()
  const { data, error, refetch } = useQuery<Version<TenantSettings>, Error>({ queryKey: KEY, queryFn: ({ signal }) => read(signal), staleTime: Infinity, gcTime: 0 })
  const save = useMutation({
    mutationFn: ({ tag, values }: { tag: string; values: TenantSettingValues }) =>
      requestVersion<TenantSettings>(getReplaceTenantSettingsUrl(), {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json', 'If-Match': tag },
        body: JSON.stringify(values),
      }),
    onSuccess: (saved) => {
      client.setQueryData(KEY, saved)
    },
  })
  if (error && !data) return <StateView kind="error" title="The settings cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
  if (!data) return <StateView kind="loading" label="Loading the settings" />
  return (
    <FormPage<TenantSettingValues>
      submit="Save settings"
      saved="Settings saved."
      initial={valuesOf(data)}
      onSave={(values) => save.mutateAsync({ tag: data.tag, values })}
      onLoadNewer={async () => valuesOf(await client.fetchQuery({ queryKey: KEY, queryFn: () => read(), staleTime: 0 }))}
    >
      {data.content.items.map((setting) => (
        <Field key={setting.key} setting={setting} />
      ))}
    </FormPage>
  )
}

export function SettingsPage() {
  const { tenant } = useSession()
  return (
    <>
      <PageHeader title="Settings">
        <p className="fl-muted fl-under-title">How Faultline works for {tenant?.name ?? 'your network'}. Every part of it has a change within seconds.</p>
      </PageHeader>
      <section aria-label="Settings">
        <Settings />
      </section>
    </>
  )
}
