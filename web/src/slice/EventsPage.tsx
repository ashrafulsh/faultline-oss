import { Alert, Button, Empty, Flex, Skeleton, Table, Typography } from 'antd'
import { useState } from 'react'
import { useListSliceEvents, type SliceEventItem, type SliceEventPage } from '../../target/generated/fault'

const BETWEEN_READS = 2_000

function LoadFailure({ message, onRetry }: { message: string; onRetry: () => void }) {
  return <Alert type="error" showIcon title="Events cannot be loaded" description={message} action={<Button onClick={onRetry}>Retry</Button>} />
}

function Events() {
  const { data, error, refetch } = useListSliceEvents<SliceEventPage, Error>(
    { limit: 20 },
    { query: { refetchInterval: BETWEEN_READS, retry: false } },
  )
  const [failure, setFailure] = useState<Error | null>(null)
  if (error && error !== failure) setFailure(error)
  const shown = error ?? (data ? null : failure)
  if (shown) {
    return <LoadFailure message={shown.message} onRetry={() => void refetch()} />
  }
  if (!data) {
    return (
      <div role="status" aria-label="Loading events">
        <Skeleton active paragraph={{ rows: 8 }} />
      </div>
    )
  }
  return (
    <Table<SliceEventItem>
      rowKey="id"
      size="small"
      pagination={false}
      dataSource={data.items}
      locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No events yet. Send a syslog line to port 21131." /> }}
      columns={[
        { title: 'Received', dataIndex: 'receivedAt', width: 220, render: (receivedAt: string) => receivedAt.replace('T', ' ').slice(0, 19) + ' UTC' },
        { title: 'Text', dataIndex: 'body', render: (body: string) => <span style={{ overflowWrap: 'anywhere' }}>{body}</span> },
      ]}
    />
  )
}

export function EventsPage() {
  return (
    <Flex vertical gap="middle">
      <Typography.Title level={1}>Received events</Typography.Title>
      <Events />
    </Flex>
  )
}
