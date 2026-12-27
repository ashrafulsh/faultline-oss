import type { Problem } from '../../target/generated/fault'
import { live } from '../session/live'

const TIME_LIMIT = 15_000
const TIME_FOR_A_FILE = 60_000
export const SIGNED_OUT = 401

export class RequestFailed extends Error {
  readonly traceId: string
  readonly status: number | undefined
  readonly faults: Problem['errors']
  readonly code: string | undefined

  constructor(message: string, traceId: string, status?: number, faults?: Problem['errors'], code?: string) {
    super(message)
    this.traceId = traceId
    this.status = status
    this.faults = faults
    this.code = code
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

async function answered(url: string, options: RequestInit) {
  const traceId = randomHex(16)
  const timeLimit = AbortSignal.timeout(options.body instanceof Blob ? TIME_FOR_A_FILE : TIME_LIMIT)
  const signal = options.signal ? AbortSignal.any([options.signal, timeLimit]) : timeLimit
  const headers = new Headers(options.headers)
  headers.set('traceparent', `00-${traceId}-${randomHex(8)}-01`)
  if ((options.method ?? 'GET') !== 'GET') headers.set('X-CSRF-Token', live.csrfToken)
  const response = await fetch(url, { ...options, signal, headers }).catch((failure: unknown) => {
    if (options.signal?.aborted) throw failure
    throw new RequestFailed('The server cannot be reached. Try again in a moment.', traceId)
  })
  if (response.status < 500 && response.status !== SIGNED_OUT) live.answeredAt = Date.now()
  if (!response.ok) {
    const problem = (await json(response)) as Problem | undefined
    throw new RequestFailed(problem?.detail ?? `The server answered ${String(response.status)}.`, traceId, response.status, problem?.errors, problem?.code)
  }
  return response
}

async function json(response: Response): Promise<unknown> {
  return response.headers.get('content-type')?.includes('json') ? response.json() : undefined
}

export async function requestVersion<T>(url: string, options: RequestInit): Promise<Version<T>> {
  const response = await answered(url, options)
  return { content: (await json(response)) as T, tag: response.headers.get('etag') ?? '' }
}

export async function download(url: string, name: string) {
  const address = URL.createObjectURL(await (await answered(url, {})).blob())
  const link = document.createElement('a')
  link.href = address
  link.download = name
  link.click()
  URL.revokeObjectURL(address)
}
