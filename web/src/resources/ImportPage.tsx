import { useState } from 'react'
import { startImport, useGetImport, useListImportRows, type ImportLine, type ImportLinePage, type ImportMode, type ImportProgress, type ListImportRowsOutcome } from '../../target/generated/inventory'
import { Amount, asFailure, Button, ConfirmAction, DataTable, Facts, FilePick, Flex, IdText, PageHeader, StateView, useAddress, type Column, type Filter, type StateMap } from '../ui'
import { useSendOnce } from './network'
import { ROWS } from './words'

const NAMES = 'dn,kind,name,role,vendor,model,serial,lifecycle,parent_dn,mgmt_address,mgmt_port,powered_by'
const LARGEST = 10 * 1024 * 1024
const LOOK_AGAIN = 1_000
const ALL = 'ALL'

const OUTCOMES: StateMap = {
  CREATE: { word: 'Add', tone: 'good' },
  UPDATE: { word: 'Change', tone: 'waiting' },
  SAME: { word: 'The same', tone: 'quiet' },
  ERROR: { word: 'Wrong', tone: 'danger' },
  LEFT: { word: 'Not reached', tone: 'quiet' },
}

const COLUMNS: Column<ImportLine>[] = [
  { name: 'row', title: 'Row', type: 'amount', width: 80, value: (line) => line.row },
  { name: 'outcome', title: 'Result', type: 'state', width: 130, states: OUTCOMES, value: (line) => line.outcome ?? 'LEFT' },
  { name: 'dn', title: 'Whole name', type: 'text', width: 380, value: (line) => line.dn },
  { name: 'column', title: 'Column', type: 'text', width: 130, value: (line) => line.fault?.column },
  { name: 'fault', title: 'What is wrong', type: 'text', value: (line) => line.fault?.detail },
]

interface Sent {
  file: File
  mode: ImportMode
}

function isMoving(progress: ImportProgress | undefined) {
  return progress?.state === 'WAITING' || progress?.state === 'RUNNING'
}

function sentName({ name }: File) {
  const plain = name.replace(/[^A-Za-z0-9 ._()-]/g, '_').replace(/^[^A-Za-z0-9]+/, '')
  return plain.slice(0, 200) || 'network.csv'
}

function faultOf({ size }: File) {
  if (size === 0) return 'The file is empty.'
  return size > LARGEST ? 'The file may have 10 MiB at most. Import it in parts.' : undefined
}

function Rows({ count }: { count: number }) {
  return (
    <>
      <Amount value={count} /> {count === 1 ? 'row' : 'rows'}
    </>
  )
}

function Verdict({ progress }: { progress: ImportProgress }) {
  const { mode, state, rowsDone, rows, failed } = progress
  const isDry = mode === 'DRY_RUN'
  if (isMoving(progress)) {
    return (
      <>
        <p role="status">
          {isDry ? 'Checking' : 'Importing'}: <Amount value={rowsDone} /> of <Rows count={rows} /> done.
        </p>
        <progress className="fl-progress" aria-label="Rows done" value={rowsDone} max={rows} />
      </>
    )
  }
  if (state === 'STUCK') {
    return (
      <StateView kind="empty" title="The import does not move on">
        <p>Nothing happened for 15 minutes. What is done stays done. Import the file again; if it stops again, tell the people who run Faultline.</p>
      </StateView>
    )
  }
  if (state === 'STOPPED') {
    return (
      <p role="status" className="fl-danger">
        Stopped at a wrong row. <Rows count={rowsDone} /> are in the network, nothing after them is. Repair the file and import it again; what is already there stays as it is.
      </p>
    )
  }
  if (!isDry) {
    return (
      <p role="status" className="fl-tone-good">
        Imported, <Rows count={rows} /> are in the network.
      </p>
    )
  }
  return (
    <p role="status" className={failed ? 'fl-danger' : 'fl-tone-good'}>
      {failed ? (
        <>
          Checked, <Rows count={failed} /> wrong. Nothing is changed yet.
        </>
      ) : (
        'Checked, no row is wrong. Nothing is changed yet.'
      )}
    </p>
  )
}

function Lines({ progress: { id, failed } }: { progress: ImportProgress }) {
  const { read } = useAddress()
  const standard = failed ? 'ERROR' : ALL
  const outcome = read('outcome') ?? standard
  const cursor = read('cursor')
  const filters: Filter[] = [
    {
      type: 'choice',
      name: 'outcome',
      label: 'Rows',
      standard,
      options: [
        { value: ALL, label: 'All rows' },
        { value: 'ERROR', label: 'Wrong' },
        { value: 'CREATE', label: 'Add' },
        { value: 'UPDATE', label: 'Change' },
        { value: 'SAME', label: 'The same' },
      ],
    },
  ]
  const { data, ...answer } = useListImportRows<ImportLinePage, Error>(id, {
    limit: ROWS,
    ...(outcome === ALL ? {} : { outcome: outcome as ListImportRowsOutcome }),
    ...(cursor ? { cursor } : {}),
  })
  return (
    <DataTable
      name="import"
      label="Rows of the file"
      answer={{ data: data?.items, ...answer }}
      columns={COLUMNS}
      filters={filters}
      rowId={(line) => String(line.row)}
      next={data?.nextCursor ?? undefined}
      empty={{ title: 'No row has this result' }}
    />
  )
}

function Result({ progress }: { progress: ImportProgress }) {
  const { created, updated, same, failed, mode } = progress
  const [add, change] = mode === 'DRY_RUN' ? ['To add', 'To change'] : ['Added', 'Changed']
  return (
    <>
      <section aria-label="Result">
        <h2 className="fl-long-text">{progress.fileName}</h2>
        <Verdict progress={progress} />
        {isMoving(progress) ? null : (
          <Facts facts={{ [add]: <Amount value={created} />, [change]: <Amount value={updated} />, 'The same': <Amount value={same} />, Wrong: <Amount value={failed} /> }} />
        )}
      </section>
      {isMoving(progress) ? null : <Lines progress={progress} />}
    </>
  )
}

function Apply({ progress: { failed, created, updated, fileName }, onApply }: { progress: ImportProgress; onApply: () => Promise<unknown> }) {
  if (created + updated === 0) return null
  const effect = failed
    ? 'The file has wrong rows. The import goes on 500 rows at a time and stops before the first part with a wrong row.'
    : 'What the file says is written into the planned network, in your name.'
  return <ConfirmAction action="Import file" object={fileName} effect={effect} harmless={failed === 0} onConfirm={onApply} />
}

export function ImportPage() {
  const { read, change } = useAddress()
  const id = read('import')
  const [file, setFile] = useState<File>()
  const [sent, setSent] = useState<Sent & { id: string }>()
  const { data: progress, error, refetch, dataUpdatedAt } = useGetImport<ImportProgress, Error>(id ?? '', {
    query: { enabled: id !== null, refetchInterval: ({ state }) => (isMoving(state.data) ? LOOK_AGAIN : false) },
  })
  const send = useSendOnce(
    (wanted: Sent, headers) => startImport({ fileName: sentName(wanted.file), mode: wanted.mode }, wanted.file, { headers }),
    ({ file: { name, size, lastModified }, mode }) => `${mode} ${name} ${String(size)} ${String(lastModified)}`,
  )
  const start = async (wanted: Sent) => {
    const taken = await send.mutateAsync(wanted)
    setSent({ ...wanted, id: taken.id })
    change({ import: taken.id, outcome: undefined })
  }
  const fault = file ? faultOf(file) : undefined
  const isBusy = send.isPending || isMoving(progress)
  const isChecked = progress?.state === 'DONE' && progress.mode === 'DRY_RUN' && sent?.id === progress.id && sent.file === file
  return (
    <>
      <PageHeader title="Import">
        <p className="fl-muted fl-under-title">Brings planned resources from a CSV file with up to 50,000 rows. The file is checked first, and nothing changes until you import it.</p>
      </PageHeader>
      <section aria-label="File">
        <Flex wrap gap="middle" align="center">
          <FilePick
            label="Choose file"
            accept=".csv,text/csv"
            file={file}
            nothing="No file chosen"
            disabled={isBusy}
            onPick={(picked) => {
              setFile(picked)
              send.reset()
              change({ import: undefined, outcome: undefined })
            }}
          />
          {file && !fault && !isChecked && !id ? (
            <Button
              type="primary"
              loading={isBusy}
              onClick={() => {
                start({ file, mode: 'DRY_RUN' }).catch(() => undefined)
              }}
            >
              Check file
            </Button>
          ) : null}
          {file && isChecked ? <Apply progress={progress} onApply={() => start({ file, mode: 'APPLY' })} /> : null}
        </Flex>
        {fault ? (
          <p role="alert" className="fl-danger">
            {fault}
          </p>
        ) : null}
        {send.error && send.variables.mode === 'DRY_RUN' ? <StateView kind="error" title="The file was not taken" failure={asFailure(send.error)} /> : null}
        {id ? null : (
          <p className="fl-muted">
            Its first row holds these names of the columns: <IdText id={NAMES} whole />. One more, <IdText id="depends_on" whole />, may say what a row needs: distinguished names, divided by semicolons. An empty cell takes all needs of the row away; leave the column out to keep them.
          </p>
        )}
      </section>
      {progress && error ? <StateView kind="old" since={new Date(dataUpdatedAt).toISOString()} failure={asFailure(error)} onRetry={refetch} /> : null}
      {id === null ? null : progress ? (
        <Result key={id} progress={progress} />
      ) : error ? (
        <StateView kind="error" title="This import cannot be loaded" failure={asFailure(error)} onRetry={refetch} />
      ) : (
        <StateView kind="loading" label="Loading the import" />
      )}
    </>
  )
}
