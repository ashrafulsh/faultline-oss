import { MutationCache, QueryCache, QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { useEffect, useState, type ComponentType } from 'react'
import { Navigate, Outlet, RouterProvider, useRouteError, type createBrowserRouter, type RouteObject } from 'react-router'
import { RequestFailed, SIGNED_OUT } from './api/request'
import { LossStrip } from './intake/LossStrip'
import { Account } from './session/Account'
import type { Permission } from './session/permissions'
import { SESSION, useSession, useSessionAnswer, whenAnotherPageChangesIt, whoIs, type Session } from './session/session'
import { SessionEnds } from './session/SessionEnds'
import { Needs, SignedIn } from './session/SignedIn'
import { SignInPage } from './session/SignInPage'
import { AppFrame, asFailure, PageHeader, StateView, UiProvider } from './ui'

interface Page {
  to: string
  label: string
  permission: Permission
  or?: Permission
  load: () => Promise<ComponentType>
}

const AREAS: { label: string; pages: Page[] }[] = [
  { label: 'Alarms', pages: [{ to: '/events', label: 'Events', permission: 'alarm:read', load: async () => (await import('./slice/EventsPage')).EventsPage }] },
  {
    label: 'Network',
    pages: [
      { to: '/inventory/resources', label: 'Resources', permission: 'inventory:read', load: async () => (await import('./resources/ResourcesPage')).ResourcesPage },
      { to: '/inventory/services', label: 'Services', permission: 'service:read', load: async () => (await import('./services/ServicesPage')).ServicesPage },
      { to: '/noc/map', label: 'Map', permission: 'inventory:read', load: async () => (await import('./map/MapPage')).MapPage },
      { to: '/inventory/import', label: 'Import', permission: 'inventory:write', load: async () => (await import('./resources/ImportPage')).ImportPage },
    ],
  },
  {
    label: 'Administration',
    pages: [
      { to: '/admin/tenants', label: 'Operators', permission: 'tenant:manage', load: async () => (await import('./tenants/TenantsPage')).TenantsPage },
      { to: '/admin/intake', label: 'Intake', permission: 'alarm:read', or: 'quarantine:manage', load: async () => (await import('./intake/IntakePage')).IntakePage },
      { to: '/admin/quarantine', label: 'Quarantine', permission: 'quarantine:manage', load: async () => (await import('./quarantine/QuarantinePage')).QuarantinePage },
      { to: '/admin/sources', label: 'Event sources', permission: 'source:manage', load: async () => (await import('./sources/SourcesPage')).SourcesPage },
      { to: '/admin/credentials', label: 'Credentials', permission: 'credential:manage', load: async () => (await import('./credentials/CredentialsPage')).CredentialsPage },
      { to: '/admin/settings', label: 'Settings', permission: 'tenant-setting:manage', load: async () => (await import('./tenants/SettingsPage')).SettingsPage },
      { to: '/admin/audit', label: 'Audit', permission: 'audit:read', load: async () => (await import('./audit/AuditPage')).AuditPage },
      { to: '/admin/access', label: 'Access', permission: 'tenant-setting:manage', load: async () => (await import('./access/AccessPage')).AccessPage },
    ],
  },
]
const PAGES = AREAS.flatMap(({ pages }) => pages)

const gallery: RouteObject[] =
  import.meta.env.MODE === 'production' ? [] : [{ path: '/dev/ui/:part?', lazy: async () => ({ Component: (await import('./gallery/Gallery')).Gallery }) }]

function useAreas() {
  const { permissions } = useSession()
  return AREAS.map(({ label, pages }) => ({ label, pages: pages.filter((page) => permissions.includes(page.permission) || (page.or && permissions.includes(page.or))) })).filter(({ pages }) => pages.length > 0)
}

function Frame() {
  const session = useSession()
  const { refetch, error } = useSessionAnswer()
  return (
    <AppFrame areas={useAreas()} account={<Account session={session} />} notice={
        error && isSignedOut(error) ? null : (
          <>
            {session.permissions.includes('alarm:read') ? <LossStrip /> : null}
            <SessionEnds session={session} onRenew={refetch} />
          </>
        )
      }
    >
      <Outlet />
    </AppFrame>
  )
}

function Shell() {
  return (
    <SignedIn>
      <Frame />
    </SignedIn>
  )
}

function FirstPage() {
  const first = useAreas()[0]?.pages[0]
  if (first) return <Navigate to={first.to} replace />
  return (
    <>
      <PageHeader title="Faultline" />
      <StateView kind="empty" title="There is no page for your role yet" />
    </>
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
  { path: '/sign-in/:reason', element: <SignInPage /> },
  {
    element: <Shell />,
    HydrateFallback: () => <StateView kind="loading" label="Loading the page" />,
    children: [
      {
        ErrorBoundary: PageFault,
        children: [
          { path: '/', element: <FirstPage /> },
          { path: '/index.html', element: <Navigate to="/" replace /> },
          ...PAGES.map(({ to, permission, or, load }) => ({
            path: to,
            lazy: async () => {
              const Page = await load()
              return {
                element: (
                  <Needs permission={permission} or={or}>
                    <Page />
                  </Needs>
                ),
              }
            },
          })),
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

const REFUSED = 403

function isSignedOut(failure: Error) {
  return failure instanceof RequestFailed && failure.status === SIGNED_OUT
}

function newClient() {
  let shown: string | undefined
  const lookAgain = () => client.invalidateQueries({ queryKey: SESSION })
  const client = new QueryClient({
    queryCache: new QueryCache({
      onError: (failure, asked) => {
        if (isSignedOut(failure) && asked.queryKey[0] !== SESSION[0]) void lookAgain()
      },
      onSuccess: (content, asked) => {
        if (asked.queryKey[0] !== SESSION[0]) return
        const person = whoIs(content as Session)
        if (shown !== undefined && shown !== person) void client.resetQueries({ predicate: ({ queryKey }) => queryKey[0] !== SESSION[0] })
        shown = person
      },
    }),
    mutationCache: new MutationCache({
      onError: (failure) => {
        if (isSignedOut(failure) || (failure instanceof RequestFailed && failure.status === REFUSED)) void lookAgain()
      },
    }),
    defaultOptions: { queries: { retry: askAgain, staleTime: 5_000 } },
  })
  return client
}

export function App({ router }: { router: ReturnType<typeof createBrowserRouter> }) {
  const [client] = useState(newClient)
  useEffect(() => whenAnotherPageChangesIt(() => void client.invalidateQueries({ queryKey: SESSION })), [client])
  return (
    <QueryClientProvider client={client}>
      <UiProvider>
        <RouterProvider router={router} />
      </UiProvider>
    </QueryClientProvider>
  )
}
