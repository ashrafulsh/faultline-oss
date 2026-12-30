import { useState, type ReactNode } from 'react'
import { useParams } from 'react-router'
import {
  Amount,
  AmountInput,
  AppFrame,
  Button,
  Choice,
  ConfirmAction,
  DataTable,
  Difference,
  Facts,
  FilePick,
  Flex,
  FormField,
  FormPage,
  Gauge,
  IdText,
  Input,
  Notice,
  PageHeader,
  PartBoundary,
  SplitPage,
  StackedBars,
  StateView,
  StatusTag,
  Tabs,
  Toggle,
  SearchPick,
  TopologyMap,
  Tree,
  TreeItem,
  UiProvider,
  useAddress,
  When,
  type Area,
  type Bar,
  type ListAnswer,
  type Series,
} from '../ui'
import { ALARM_COLUMNS, ALARM_FILTERS, ALARM_STATES, ALARMS, MANY_ALARMS, RAISED_AT, WIDE_COLUMNS, type Alarm } from './alarms'

const FAILURE = { message: 'The fault service did not answer within 10 seconds.', traceId: '4bf92f3577b34da6a3ce929d0e0e4736' }

class Refused extends Error {
  readonly status: number
  readonly faults: { pointer: string; detail: string }[]

  constructor(status: number, message: string, faults: { pointer: string; detail: string }[] = []) {
    super(message)
    this.status = status
    this.faults = faults
  }
}

function nothing() {
  return undefined
}

function Alarms({ name, given, more }: { name: string; given: Partial<ListAnswer<Alarm>>; more?: Partial<Parameters<typeof DataTable<Alarm>>[0]> }) {
  return (
    <DataTable
      name={name}
      label="Alarms"
      answer={{ data: undefined, error: null, isPending: false, dataUpdatedAt: Date.parse(RAISED_AT), refetch: nothing, ...given }}
      columns={ALARM_COLUMNS}
      rowId={(alarm) => alarm.id}
      empty={{ title: 'No alarms', next: <p>An alarm appears here when a device reports a problem or stops answering.</p> }}
      {...more}
    />
  )
}

function Case({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section aria-label={title}>
      <h2>{title}</h2>
      {children}
    </section>
  )
}

function AlarmDetail({ alarm }: { alarm: Alarm }) {
  return (
    <Flex vertical align="start" gap="middle">
      <span className="fl-long-text">{alarm.problem}</span>
      <StatusTag state={alarm.state} states={ALARM_STATES} />
      <span>
        Raised <When at={alarm.raised} />
      </span>
      <span>
        Reported <Amount value={alarm.repeats} /> times from {alarm.site}
      </span>
      <ConfirmAction
        action="Terminate alarm"
        object={alarm.id}
        effect="The alarm leaves the list although the device has not reported the end of the problem. This cannot be undone."
        askReason
        onConfirm={() => Promise.resolve()}
      />
    </Flex>
  )
}

function useFound(alarms: Alarm[]) {
  const { read } = useAddress()
  const search = (read('q') ?? '').toLowerCase()
  const state = read('state')
  return alarms.filter(({ problem, resource, state: own }) => `${problem} ${resource}`.toLowerCase().includes(search) && (!state || own === state))
}

const DETAIL = { title: (alarm: Alarm) => `${alarm.resource}: ${alarm.id}`, body: (alarm: Alarm) => <AlarmDetail alarm={alarm} /> }

function AlarmList() {
  return (
    <>
      <PageHeader title="Active alarms" action={<Button type="primary">Acknowledge selected</Button>} />
      <Alarms name="alarms" given={{ data: useFound(MANY_ALARMS.slice(0, 50)) }} more={{ next: 'AL-004051', filters: ALARM_FILTERS, detail: DETAIL }} />
    </>
  )
}

function DifficultRows() {
  return (
    <>
      <PageHeader title={`Interface${'GigabitEthernet'.repeat(13)}`} />
      <Alarms name="difficult" given={{ data: useFound(ALARMS) }} more={{ columns: WIDE_COLUMNS, next: 'AL-000008', filters: ALARM_FILTERS, detail: DETAIL }} />
    </>
  )
}

function TableStates() {
  return (
    <>
      <PageHeader title="States of a table" />
      <Case title="Loading">
        <Alarms name="loading" given={{ isPending: true }} />
      </Case>
      <Case title="Empty">
        <Alarms name="empty" given={{ data: [] }} />
      </Case>
      <Case title="One row">
        <Alarms name="one" given={{ data: MANY_ALARMS.slice(0, 1) }} />
      </Case>
      <Case title="Failed">
        <Alarms name="failed" given={{ error: new Error(FAILURE.message) }} />
      </Case>
      <Case title="Old rows after a failure">
        <Alarms name="old" given={{ data: MANY_ALARMS.slice(0, 2), error: new Error(FAILURE.message) }} />
      </Case>
    </>
  )
}

function WideTable() {
  return (
    <>
      <PageHeader title="Long and wide table" />
      <Alarms name="wide" given={{ data: MANY_ALARMS }} more={{ columns: WIDE_COLUMNS }} />
    </>
  )
}

function Broken(): ReactNode {
  throw new Error('This part stops on purpose.')
}

function States() {
  return (
    <>
      <PageHeader title="States of a page" />
      <Case title="Loading">
        <StateView kind="loading" label="Loading the resource" />
      </Case>
      <Case title="Loading a form">
        <StateView kind="loading" shape="form" label="Loading the site" />
      </Case>
      <Case title="Empty">
        <StateView kind="empty" title="No resource has this address">
          <p>Check the address, or search by name.</p>
        </StateView>
      </Case>
      <Case title="Failed">
        <StateView kind="error" title="The resource cannot be loaded" failure={FAILURE} onRetry={nothing} />
      </Case>
      <Case title="Not allowed">
        <StateView kind="forbidden" permission="alarm.read" />
      </Case>
      <Case title="Old data">
        <StateView kind="old" since={RAISED_AT} failure={FAILURE} onRetry={nothing} />
      </Case>
      <Case title="Something ends soon">
        <Notice action={<Button>Stay signed in</Button>}>Session ends in 2 minutes, because this page was not used.</Notice>
      </Case>
      <Case title="A part that stopped">
        <PartBoundary>
          <Broken />
        </PartBoundary>
      </Case>
    </>
  )
}

interface Site {
  name: string
  address: string
}

function SiteForm({ onSave }: { onSave: () => Promise<unknown> }) {
  return (
    <FormPage<Site>
      submit="Save site"
      saved="Site saved."
      initial={{ name: 'Halberg tower', address: '10.44.19.0/33' }}
      onSave={onSave}
      onLoadNewer={() => Promise.resolve({ name: 'Halberg tower, north mast', address: '10.44.19.0/24' })}
    >
      <FormField name="name" label="Name">
        <Input />
      </FormField>
      <FormField name="address" label="Address range" help="Devices of the site have addresses in it.">
        <Input />
      </FormField>
    </FormPage>
  )
}

function Forms() {
  return (
    <>
      <PageHeader title="Form" />
      <Case title="Refused fields">
        <SiteForm
          onSave={() =>
            Promise.reject(
              new Refused(422, 'Two fields need a change.', [
                { pointer: '#/name', detail: 'Another site has this name.' },
                { pointer: '#/address', detail: 'A range ends in /0 to /32.' },
              ]),
            )
          }
        />
      </Case>
      <Case title="Changed by somebody else">
        <SiteForm onSave={() => Promise.reject(new Refused(412, 'The site was saved at 02:41:50 by the field team. Your text is still here.'))} />
      </Case>
      <Case title="Saved">
        <SiteForm onSave={() => Promise.resolve()} />
      </Case>
      <Case title="Kinds of fields">
        <FormPage submit="Save rules" saved="Rules saved." initial={{ quiet: true, loud: false, hold: 3600, room: 'Halberg tower' }} onSave={() => Promise.resolve()}>
          <FormField name="quiet" label="Keep quiet at night" help="A critical alarm still calls somebody. Normally on.">
            <Toggle />
          </FormField>
          <FormField name="loud" label="Ring in the control room">
            <Toggle />
          </FormField>
          <FormField name="hold" label="Hold a page for" help="From 0 to 3,600, normally 15.">
            <AmountInput unit="seconds" />
          </FormField>
          <FormField name="room" label="Site">
            <Choice options={['Halberg tower', 'Ostrel exchange']} />
          </FormField>
          <FormField name="nothing" label="Second site">
            <Choice options={[]} />
          </FormField>
        </FormPage>
      </Case>
    </>
  )
}

function Values() {
  return (
    <>
      <PageHeader title="Values" />
      <Case title="Amounts">
        <Flex vertical align="end" style={{ width: 200 }}>
          {[11111, 88888, -27.35, -0, 0, 99999999999999].map((value, place) => (
            <Amount key={place} value={value} />
          ))}
          <Amount value={93.4} unit="%" />
        </Flex>
      </Case>
      <Case title="Times and days">
        <Flex vertical align="start" gap="small">
          <When at="2027-01-14T02:47:09.318Z" />
          <When at="2027-07-01T09:30:00Z" />
          <When at="2027-01-14" />
          <When at="next Tuesday" />
        </Flex>
      </Case>
      <Case title="Numbers of things">
        <Flex vertical gap="small">
          <IdText id="AL-004112" />
          <IdText id="019430c2-7a00-7000-8000-00000000beef" />
          <IdText id="scripts/people.py admin halberg-regional-exchange" whole />
        </Flex>
      </Case>
      <Case title="Facts of a thing">
        <Facts facts={{ Site: 'Halberg tower, north mast', 'Time zone': 'Europe/Copenhagen', Repeats: <Amount value={0} /> }} />
      </Case>
      <Case title="What a change did">
        <Difference
          before={{ name: 'Halberg tower', status: 'ACTIVE', contacts: ['field team'] }}
          after={{ name: 'Halberg tower', status: 'SUSPENDED', contacts: ['field team', 'night shift'], reason: 'The mast is taken down' }}
        />
      </Case>
      <Case title="States of an alarm">
        <Flex vertical gap="small">
          {[...Object.keys(ALARM_STATES), 'SOMETHING_NEW'].map((state) => (
            <StatusTag key={state} state={state} states={ALARM_STATES} />
          ))}
        </Flex>
      </Case>
    </>
  )
}

function Actions() {
  return (
    <>
      <PageHeader title="Actions" action={<Button type="primary">Open incident</Button>}>
        <span>A page has one main action</span>
      </PageHeader>
      <Case title="Buttons">
        <Flex wrap gap="small">
          <Button>Retry</Button>
          <Button type="link">Clear filters</Button>
          <Button disabled>Not possible now</Button>
        </Flex>
      </Case>
      <Case title="Can be undone">
        <ConfirmAction action="Shelve alarm" object="AL-004005" effect="It leaves the list for one hour." harmless onConfirm={() => Promise.resolve()} />
      </Case>
      <Case title="Cannot be undone">
        <ConfirmAction
          action="Terminate alarm"
          object="AL-004112"
          effect="The alarm on dst-core-02 leaves the list although the device has not reported the end of the problem. This cannot be undone."
          askReason
          onConfirm={() => Promise.reject(new Error('The device reported the end of the problem a moment ago, so the alarm is already cleared.'))}
        />
      </Case>
    </>
  )
}

const PLACES = ['Halberg', 'محطة الشمال', 'สถานีกลาง', `Interface${'GigabitEthernet'.repeat(6)}`]

function Places() {
  const [chosen, setChosen] = useState('Halberg')
  const item = (name: string, below?: () => ReactNode) => (
    <TreeItem
      key={name}
      name={name}
      about="Site"
      chosen={chosen === name}
      onChoose={() => {
        setChosen(name)
      }}
      {...(below ? { below } : {})}
    />
  )
  const [first = '', ...others] = PLACES
  return (
    <>
      <PageHeader title="Places" />
      <SplitPage
        label="Places"
        side={
          <Tree>
            {item(first, () => (
              <Tree>{others.map((name) => item(name))}</Tree>
            ))}
            {item('Ostrel exchange', () => (
              <StateView kind="error" title="This place cannot be loaded" failure={FAILURE} onRetry={nothing} />
            ))}
            {item('Whole network')}
          </Tree>
        }
      >
        <Alarms name="places" given={{ data: MANY_ALARMS.slice(0, 12) }} />
      </SplitPage>
    </>
  )
}

function Files() {
  return (
    <>
      <PageHeader title="Files and tabs" />
      <Case title="No file yet">
        <FilePick label="Choose file" accept=".csv" file={undefined} nothing="No file chosen" onPick={nothing} />
      </Case>
      <Case title="A file with a long name">
        <FilePick label="Choose another file" accept=".csv" file={new File(['x'], `${'halberg-'.repeat(20)}.csv`)} nothing="No file chosen" onPick={nothing} />
      </Case>
      <Case title="While it is read">
        <FilePick label="Choose a file later" accept=".csv" file={new File(['x'], 'halberg.csv')} nothing="No file chosen" disabled onPick={nothing} />
      </Case>
      <Case title="Tabs">
        <Tabs
          items={[
            { key: 'planned', label: 'Planned', children: <p>What people planned.</p> },
            { key: 'observed', label: 'Observed', children: <p>What the network says.</p> },
          ]}
        />
      </Case>
    </>
  )
}

const EXCHANGES = Array.from({ length: 9 }, (_, index) => ({
  id: `exchange-${String(index)}`,
  label: PLACES[index] ?? `Exchange ${String(index)}`,
  x: 400 * Math.cos((index * Math.PI * 2) / 9),
  y: 400 * Math.sin((index * Math.PI * 2) / 9),
  looks: { shape: 'round-rectangle' as const, size: 44, isNamed: index % 2 === 0 },
}))
const CENTRE = { id: 'centre', label: 'Halberg core', x: 0, y: 0, looks: { shape: 'diamond' as const, size: 64, isNamed: true } }
const DRAWN = [CENTRE, ...EXCHANGES]
const JOINED = EXCHANGES.map(({ id }) => ({ from: 'centre', to: id }))

function Maps() {
  const [chosen, setChosen] = useState<string | undefined>()
  return (
    <>
      <PageHeader
        title="Map"
        action={
          <SearchPick
            label="Find on the map"
            options={DRAWN.map(({ id, label }) => ({ value: id, label }))}
            onPick={(id) => {
              setChosen(id)
            }}
          />
        }
      />
      <TopologyMap label="Map of the exchanges" parts={DRAWN} lines={JOINED} chosen={chosen ?? null} onChoose={setChosen} />
    </>
  )
}

const SERIES: Series[] = [
  { name: 'published', title: 'Delivered', ink: 'primary' },
  { name: 'folded', title: 'Counted as repeats', ink: 'primary-soft' },
  { name: 'spooled', title: 'Waiting on the disk', ink: 'warn' },
  { name: 'rejected', title: 'Refused', ink: 'edge' },
  { name: 'dropped', title: 'Lost', ink: 'danger' },
]
const STORM = 40

function storm(length: number): Bar[] {
  return Array.from({ length }, (_, place) => {
    const isStorm = place >= STORM && place < STORM + 5
    return {
      at: new Date(Date.parse(RAISED_AT) + place * 60_000).toISOString(),
      values: { published: 800 + ((place * 37) % 190), folded: isStorm ? 5_200 : (place * 7) % 60, spooled: isStorm ? 1_900 : 0, rejected: place % 9, dropped: place === STORM + 2 ? 12 : 0 },
    }
  })
}

function Charts() {
  return (
    <>
      <PageHeader title="Charts" />
      <Case title="A storm in an hour">
        <StackedBars label="Messages by what became of them" series={SERIES} bars={storm(60).map((bar, place) => ({ ...bar, isUnsure: place > 48 && place < 52 }))} minutes={1} alarming="dropped" />
      </Case>
      <Case title="Nothing at all">
        <StackedBars label="Messages of a calm night" series={SERIES.slice(0, 1)} bars={storm(60).map(({ at }) => ({ at, values: {} }))} minutes={1} alarming="dropped" />
      </Case>
      <Case title="A disk that fills">
        <Gauge label="Half full" value={512} most={1024} text="512 MiB of 1,024 MiB used" />
        <Gauge label="Nearly full" value={1000} most={1024} text="1,000 MiB of 1,024 MiB used" />
      </Case>
      <Case title="Something was lost">
        <Notice danger action={<Button type="link">See details</Button>}>
          1,204 events from 3 sources were lost between 10:02:10 and 10:03:31.
        </Notice>
      </Case>
    </>
  )
}

const PAGES: Record<string, { area: string; label: string; Page: () => ReactNode }> = {
  alarms: { area: 'Lists', label: 'Alarms', Page: AlarmList },
  'difficult-rows': { area: 'Lists', label: 'Difficult rows', Page: DifficultRows },
  'table-states': { area: 'Lists', label: 'Table states', Page: TableStates },
  'wide-table': { area: 'Lists', label: 'Wide table', Page: WideTable },
  places: { area: 'Lists', label: 'Places', Page: Places },
  map: { area: 'Lists', label: 'Map', Page: Maps },
  charts: { area: 'Values', label: 'Charts', Page: Charts },
  states: { area: 'Pages', label: 'Page states', Page: States },
  form: { area: 'Pages', label: 'Form', Page: Forms },
  files: { area: 'Pages', label: 'Files and tabs', Page: Files },
  actions: { area: 'Pages', label: 'Actions', Page: Actions },
  values: { area: 'Values', label: 'Values', Page: Values },
}

const AREAS: Area[] = ['Lists', 'Pages', 'Values'].map((label) => ({
  label,
  pages: Object.entries(PAGES).flatMap(([name, page]) => (page.area === label ? [{ to: `/dev/ui/${name}`, label: page.label }] : [])),
}))

export function Gallery() {
  const { part = 'alarms' } = useParams()
  const Page = PAGES[part]?.Page ?? AlarmList
  return (
    <UiProvider locale="en-GB" zone="Europe/Oslo" user="gallery">
      <AppFrame areas={AREAS} account={<span>Ingrid Solbakken</span>}>
        <Page key={part} />
      </AppFrame>
    </UiProvider>
  )
}
