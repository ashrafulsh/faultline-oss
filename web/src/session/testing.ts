export const MIRA = {
  user: { id: '019430c2-7a00-7000-8000-00000000a001', name: 'Mira Holt', roles: ['noc_operator'] },
  tenant: { id: '11111111-1111-7111-8111-111111111111', slug: 'veldmark', name: 'Veldmark Telecom', zone: 'UTC' },
  permissions: ['alarm:read', 'alarm:ack'],
  csrfToken: 'token-of-the-page',
  idleSeconds: 1800,
  endsInSeconds: 28_800,
}

const LOSSES = '/api/intake/v1/losses?'

export function answer(status: number, content: unknown) {
  if (status === 204) return Promise.resolve(new Response(null, { status }))
  const type = status < 400 ? 'application/json' : 'application/problem+json'
  return Promise.resolve(new Response(JSON.stringify(content), { status, headers: { 'content-type': type } }))
}

export function signedIn(rest: typeof fetch, session: object = MIRA): typeof fetch {
  return (url, options) => {
    if (url === '/api/session') return answer(200, session)
    return String(url).startsWith(LOSSES) ? answer(200, []) : rest(url, options)
  }
}
