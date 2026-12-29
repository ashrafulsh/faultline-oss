import { useEffect, type ReactNode } from 'react'
import { RequestFailed, SIGNED_OUT } from '../api/request'
import { asFailure, Barrier, Button, PageHeader, PlainPage, StateView, UiFor } from '../ui'
import { leave, loginAddress } from './leave'
import type { Permission } from './permissions'
import { SessionContext, useSession, useSessionAnswer, whoIs } from './session'

const REFUSED = 403

function here() {
  return location.pathname + location.search + location.hash
}

function ToTheLogin() {
  useEffect(() => {
    leave.to(loginAddress(here()))
  }, [])
  return <StateView kind="loading" label="Opening the sign-in page" />
}

export function SignedIn({ children }: { children: ReactNode }) {
  const { data: session, error, refetch } = useSessionAnswer()
  const status = error instanceof RequestFailed ? error.status : undefined
  useEffect(() => {
    const comeBack = ({ persisted }: PageTransitionEvent) => {
      if (persisted) leave.again()
    }
    addEventListener('pageshow', comeBack)
    return () => {
      removeEventListener('pageshow', comeBack)
    }
  }, [])
  if (!session) {
    if (!error) return <StateView kind="loading" label="Loading the page" />
    if (status === SIGNED_OUT) return <ToTheLogin />
    return (
      <PlainPage title={status === REFUSED ? 'This login cannot be used' : 'Sign-in is away'}>
        <StateView kind="error" title={status === REFUSED ? 'The sign-in worked, but Faultline refuses it' : 'Your session cannot be checked'} failure={asFailure(error)} onRetry={refetch} />
        {status === REFUSED ? <Button href={loginAddress('/')}>Sign in as somebody else</Button> : null}
      </PlainPage>
    )
  }
  return (
    <SessionContext value={session}>
      <UiFor key={whoIs(session)} user={session.user.id} {...(session.tenant ? { zone: session.tenant.zone } : {})}>
        {children}
        {status === SIGNED_OUT ? (
          <Barrier
            title="Your session has ended"
            action={
              <Button type="primary" href={loginAddress(here())}>
                Sign in again
              </Button>
            }
          >
            Copy what you have not saved yet. You come back to this page.
          </Barrier>
        ) : null}
      </UiFor>
    </SessionContext>
  )
}

export function Needs({ permission, or, children }: { permission: Permission; or?: Permission | undefined; children: ReactNode }) {
  const { permissions } = useSession()
  if (permissions.includes(permission) || (or && permissions.includes(or))) return children
  return (
    <>
      <PageHeader title="No access" />
      <StateView kind="forbidden" permission={permission} />
    </>
  )
}
