import { useEffect, useEffectEvent, useState } from 'react'
import { Button, Notice } from '../ui'
import { loginAddress } from './leave'
import { live } from './live'
import type { Session } from './session'

const BETWEEN_LOOKS = 5_000
const WARN_BEFORE = 120_000
const MINUTE = 60_000

export function SessionEnds({ session, onRenew }: { session: Session; onRenew: () => unknown }) {
  const [left, setLeft] = useState({ rest: Infinity, whole: Infinity })
  const look = useEffectEvent(() => {
    const now = Date.now()
    const next = { rest: live.answeredAt + session.idleSeconds * 1000 - now, whole: session.endsAt - now }
    setLeft(next)
    if (Math.min(next.rest, next.whole) <= 0) onRenew()
  })
  useEffect(() => {
    const looks = setInterval(look, BETWEEN_LOOKS)
    return () => {
      clearInterval(looks)
    }
  }, [])

  const soonest = Math.min(left.rest, left.whole)
  if (soonest > WARN_BEFORE) return null
  const signInAgain = <Button href={loginAddress(location.pathname + location.search)}>Sign in again</Button>
  if (soonest <= 0) return <Notice action={signInAgain}>The time of this session is over.</Notice>
  const minutes = Math.ceil(soonest / MINUTE)
  const time = `${String(minutes)} ${minutes === 1 ? 'minute' : 'minutes'}`
  if (left.whole <= left.rest) {
    return <Notice action={signInAgain}>Session ends in {time}. Save your work first.</Notice>
  }
  return (
    <Notice
      action={
        <Button
          onClick={() => {
            onRenew()
          }}
        >
          Stay signed in
        </Button>
      }
    >
      Session ends in {time}, because this page was not used.
    </Notice>
  )
}
