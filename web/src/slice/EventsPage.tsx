import { useListSliceEvents, type SliceEventItem, type SliceEventPage } from '../../target/generated/fault'
import { DataTable, PageHeader, plain, When, type Column } from '../ui'

const BETWEEN_READS = 2_000

const COLUMNS: Column<SliceEventItem>[] = [
  { name: 'received', title: 'Received', type: 'time', width: 210, value: (event) => event.receivedAt },
  { name: 'text', title: 'Text', type: 'text', value: (event) => plain(event.body) },
]

export function EventsPage() {
  const { data, ...answer } = useListSliceEvents<SliceEventPage, Error>({ limit: 20 }, { query: { refetchInterval: BETWEEN_READS, retry: false } })
  return (
    <>
      <PageHeader title="Received events" />
      <DataTable
        name="events"
        label="Events"
        answer={{ data: data?.items, ...answer }}
        columns={COLUMNS}
        rowId={(event) => event.id}
        detail={{
          title: () => 'Received event',
          body: (event) => (
            <>
              <p>
                <When at={event.receivedAt} />
              </p>
              <p>{plain(event.body)}</p>
            </>
          ),
        }}
        empty={{ title: 'No events yet', next: <p>The syslog lines of registered sources show here.</p> }}
      />
    </>
  )
}
