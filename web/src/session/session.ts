import { useQuery } from '@tanstack/react-query'
import { createContext, use } from 'react'
import { request } from '../api/request'
import { live } from './live'
import type { Permission } from './permissions'

interface SessionAnswer {
  user: { id: string; name: string; roles: string[] }
  tenant: { id: string; slug: string; name: string; zone: string } | null
  permissions: Permission[]
  csrfToken: string
  idleSeconds: number
  endsInSeconds: number
}

export interface Session extends SessionAnswer {
  endsAt: number
}

export const SESSION = ['session']

const pages = new BroadcastChannel('faultline-session')

export function tellOtherPages() {
  pages.postMessage('changed')
}

export function whenAnotherPageChangesIt(look: () => void) {
  pages.addEventListener('message', look)
  return () => {
    pages.removeEventListener('message', look)
  }
}

export function whoIs({ user, tenant }: Session) {
  return `${user.id} ${tenant?.id ?? ''}`
}

async function readSession(): Promise<Session> {
  const answer = await request<SessionAnswer>('/api/session', {})
  if (answer.csrfToken !== live.csrfToken) {
    live.csrfToken = answer.csrfToken
    tellOtherPages()
  }
  return { ...answer, endsAt: Date.now() + answer.endsInSeconds * 1000 }
}

export function useSessionAnswer() {
  return useQuery<Session>({ queryKey: SESSION, queryFn: readSession, staleTime: Infinity, gcTime: Infinity, refetchOnWindowFocus: 'always' })
}

export const SessionContext = createContext<Session | null>(null)

export function useSession(): Session {
  const session = use(SessionContext)
  if (!session) throw new Error('This page needs a signed-in person.')
  return session
}
