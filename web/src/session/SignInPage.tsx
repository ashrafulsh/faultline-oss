import { useParams, useSearchParams } from 'react-router'
import { Button, PlainPage } from '../ui'
import { loginAddress } from './leave'

const REASONS: Record<string, { title: string; text: string; action: string } | undefined> = {
  ended: { title: 'You are signed out', text: 'Close the browser window when others use this computer.', action: 'Sign in' },
  failed: { title: 'Sign-in did not work', text: 'It was cancelled, took too long, or was begun in another window.', action: 'Try again' },
  limited: { title: 'Too many sign-ins', text: 'There were too many tries from this address. Wait a minute, then try again.', action: 'Try again' },
  away: { title: 'Sign-in is away', text: 'The sign-in service does not answer. Try again in a moment.', action: 'Try again' },
}

export function SignInPage() {
  const { reason = '' } = useParams()
  const [address] = useSearchParams()
  const shown = REASONS[reason]
  return (
    <PlainPage title={shown?.title ?? 'Page not found'}>
      <p>{shown?.text ?? 'Check the address.'}</p>
      <Button type="primary" href={shown ? loginAddress(address.get('returnTo') ?? '/') : '/'}>
        {shown?.action ?? 'Open Faultline'}
      </Button>
    </PlainPage>
  )
}
