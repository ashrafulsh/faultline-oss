import type { Problem } from '../../target/generated/fault'

const TIME_LIMIT = 15_000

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
  const traceId = randomHex(16)
  const timeLimit = AbortSignal.timeout(TIME_LIMIT)
  const signal = options.signal ? AbortSignal.any([options.signal, timeLimit]) : timeLimit
  const response = await fetch(url, { ...options, signal, headers: { ...options.headers, traceparent: `00-${traceId}-${randomHex(8)}-01` } }).catch((failure: unknown) => {
    if (options.signal?.aborted) throw failure
    throw new RequestFailed('The server cannot be reached. Try again in a moment.', traceId)
  })
  const isJson = response.headers.get('content-type')?.includes('json') ?? false
  const content: unknown = isJson ? await response.json() : undefined
  if (!response.ok) {
    const problem = content as Problem | undefined
    throw new RequestFailed(problem?.detail ?? `The server answered ${String(response.status)}.`, traceId, response.status, problem?.errors)
  }
  return content as T
}
