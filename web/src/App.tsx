import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ConfigProvider, Layout, Typography } from 'antd'
import { useState } from 'react'
import { EventsPage } from './slice/EventsPage'

const COLOURS = { colorPrimary: '#1f5f8b', colorInfo: '#1f5f8b', colorLink: '#1f5f8b', colorError: '#b3261e', colorBgLayout: '#f2f5f7' }

export function App() {
  const [client] = useState(() => new QueryClient())
  return (
    <QueryClientProvider client={client}>
      <ConfigProvider theme={{ token: COLOURS }}>
        <Layout style={{ minHeight: '100vh' }}>
          <Layout.Header style={{ background: '#ffffff' }}>
            <Typography.Text strong>Faultline</Typography.Text>
          </Layout.Header>
          <Layout.Content style={{ padding: 24 }}>
            <EventsPage />
          </Layout.Content>
        </Layout>
      </ConfigProvider>
    </QueryClientProvider>
  )
}
