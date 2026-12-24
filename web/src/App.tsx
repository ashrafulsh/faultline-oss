import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { useState } from 'react'
import { Navigate, Outlet, RouterProvider, useRouteError, type createBrowserRouter, type RouteObject } from 'react-router'
import { RequestFailed } from './api/request'
import { AppFrame, asFailure, PageHeader, StateView, UiProvider, type Area } from './ui'

const AREAS: Area[] = [{ label: 'Alarms', pages: [{ to: '/events', label: 'Events' }] }]

const gallery: RouteObject[] =
  import.meta.env.MODE === 'production' ? [] : [{ path: '/dev/ui/:part?', lazy: async () => ({ Component: (await import('./gallery/Gallery')).Gallery }) }]

function Shell() {
  return (
    <AppFrame areas={AREAS}>
      <Outlet />
    </AppFrame>
  )
}

function PageFault() {
  return (
    <StateView
      kind="error"
      title="This page could not be shown"
      failure={asFailure(useRouteError())}
      onRetry={() => {
        location.reload()
      }}
    />
  )
}

function PageNotFound() {
  return (
    <>
      <PageHeader title="Page not found" />
      <p>Check the address, or pick a page from the menu.</p>
    </>
  )
}

export const routes: RouteObject[] = [
  ...gallery,
  {
    element: <Shell />,
    HydrateFallback: () => <StateView kind="loading" label="Loading the page" />,
    children: [
      {
        ErrorBoundary: PageFault,
        children: [
          { path: '/', element: <Navigate to="/events" replace /> },
          { path: '/events', lazy: async () => ({ Component: (await import('./slice/EventsPage')).EventsPage }) },
          { path: '/index.html', element: <Navigate to="/events" replace /> },
          { path: '*', element: <PageNotFound /> },
        ],
      },
    ],
  },
]

const TRIES = 2
const TOO_MANY_REQUESTS = 429

export function askAgain(tries: number, failure: Error) {
  const refused = failure instanceof RequestFailed && failure.status !== undefined && failure.status < 500 && failure.status !== TOO_MANY_REQUESTS
  return !refused && tries < TRIES
}

export function App({ router }: { router: ReturnType<typeof createBrowserRouter> }) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: askAgain, staleTime: 5_000 } } }))
  return (
    <QueryClientProvider client={client}>
      <UiProvider>
        <RouterProvider router={router} />
      </UiProvider>
    </QueryClientProvider>
  )
}
