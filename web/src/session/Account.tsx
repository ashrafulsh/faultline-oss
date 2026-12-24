import { useMutation } from '@tanstack/react-query'
import { request, RequestFailed, SIGNED_OUT } from '../api/request'
import { Button } from '../ui'
import { leave } from './leave'
import { tellOtherPages, type Session } from './session'

const ENDED = '/sign-in/ended'

export function Account({ session }: { session: Session }) {
  const signOut = useMutation({
    mutationFn: () => request('/logout', { method: 'POST' }),
    onSuccess: () => {
      tellOtherPages()
      leave.to(ENDED)
    },
    onError: (failure) => {
      if (failure instanceof RequestFailed && failure.status === SIGNED_OUT) leave.to(ENDED)
    },
  })
  return (
    <div className="fl-account">
      <strong>{session.user.name}</strong>
      <span className="fl-muted">{session.tenant?.name ?? 'Platform'}</span>
      <Button
        type="text"
        size="small"
        loading={signOut.isPending}
        onClick={() => {
          signOut.mutate()
        }}
      >
        Sign out
      </Button>
      {signOut.isError ? (
        <span role="alert" className="fl-danger">
          You are still signed in. {signOut.error.message}
        </span>
      ) : null}
    </div>
  )
}
