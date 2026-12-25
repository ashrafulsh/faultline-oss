import type { Problem } from '../../target/generated/fault'
import { live } from '../session/live'

const TIME_LIMIT = 15_000
export const SIGNED_OUT = 401

export class RequestFailed extends Error {
  readonly traceId: string
  readonly status: number | undefined
  readonly faults: Problem['errors']

  constructor(message: string, traceId: string, status?: number, faults?: Problem['errors']) {
    super(message)
    this.traceId = traceId
    this.status = status
    this.faults = faults
  }
}

function randomHex(bytes: number) {
  return Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (byte) => byte.toString(16).padStart(2, '0')).join('')
}

export async function request<T>(url: string, options: RequestInit): Promise<T> {
  return (await requestVersion<T>(url, options)).content
}

export interface Version<T> {
  content: T
  tag: string
}

export async function requestVersion<T>(url: string, options: RequestInit): Promise<Version<T>> {
  const traceId = randomHex(16)
  const timeLimit = AbortSignal.timeout(TIME_LIMIT)
  const signal = options.signal ? AbortSignal.any([options.signal, timeLimit]) : timeLimit
  const headers = new Headers(options.headers)
  headers.set('traceparent', `00-${traceId}-${randomHex(8)}-01`)
  if ((options.method ?? 'GET') !== 'GET') headers.set('X-CSRF-Token', live.csrfToken)
  const response = await fetch(url, { ...options, signal, headers }).catch((failure: unknown) => {
    if (options.signal?.aborted) throw failure
    throw new RequestFailed('The server cannot be reached. Try again in a moment.', traceId)
  })
  if (response.status < 500 && response.status !== SIGNED_OUT) live.answeredAt = Date.now()
  const isJson = response.headers.get('content-type')?.includes('json') ?? false
  const content: unknown = isJson ? await response.json() : undefined
  if (!response.ok) {
    const problem = content as Problem | undefined
    throw new RequestFailed(problem?.detail ?? `The server answered ${String(response.status)}.`, traceId, response.status, problem?.errors)
  }
  return { content: content as T, tag: response.headers.get('etag') ?? '' }
}
