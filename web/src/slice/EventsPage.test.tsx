import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App, routes } from '../App'
import { signedIn } from '../session/testing'

const server = vi.fn<typeof fetch>()
const line = { id: '019430c2-7a00-7000-8000-000000000001', receivedAt: '2027-01-01T00:00:00.123Z', body: '<34>1 hello' }

function answer(status: number, content: unknown) {
  const type = status < 400 ? 'application/json' : 'application/problem+json'
  return Promise.resolve(new Response(JSON.stringify(content), { status, headers: { 'content-type': type } }))
}

beforeEach(() => {
  vi.stubGlobal('fetch', signedIn(server))
})

afterEach(() => {
  cleanup()
  server.mockReset()
})

test('shows each line with the time it was received', async () => {
  server.mockImplementation(() => new Promise((resolve) => setTimeout(resolve, 200)).then(() => answer(200, { items: [line], nextCursor: null })))
  render(<App router={createMemoryRouter(routes)} />)

  expect(await screen.findByRole('status', { name: 'Loading events' })).toBeTruthy()
  expect(await screen.findByRole('row', { name: '2027-01-01 00:00:00 UTC <34>1 hello' })).toBeTruthy()
  expect(server.mock.calls[0]?.[0]).toBe('/api/fault/v1/slice-events?limit=20')
})

test('asks again after two seconds and shows the new line', async () => {
  server.mockImplementationOnce(() => answer(200, { items: [], nextCursor: null }))
  server.mockImplementation(() => answer(200, { items: [line], nextCursor: null }))
  render(<App router={createMemoryRouter(routes)} />)

  expect(await screen.findByText('No events yet')).toBeTruthy()
  expect(await screen.findByText('<34>1 hello', undefined, { timeout: 4_000 })).toBeTruthy()
})

test('shows what is wrong and loads again on request', async () => {
  server.mockImplementationOnce(() => answer(503, { status: 503, detail: 'The database cannot be reached.' }))
  server.mockImplementation(() => answer(200, { items: [line], nextCursor: null }))
  render(<App router={createMemoryRouter(routes)} />)

  expect(await screen.findByText('The database cannot be reached.')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Retry' }))
  expect(await screen.findByText('<34>1 hello')).toBeTruthy()
})

test('keeps the message on the page while it tries again, and shows the lines when the server is back', async () => {
  server.mockImplementationOnce(() => answer(503, { status: 503, detail: 'The database cannot be reached.' }))
  server.mockImplementationOnce(() => new Promise((resolve) => setTimeout(resolve, 600)).then(() => answer(503, { status: 503, detail: 'The database cannot be reached.' })))
  server.mockImplementation(() => answer(200, { items: [line], nextCursor: null }))
  render(<App router={createMemoryRouter(routes)} />)
  await screen.findByText('The database cannot be reached.')

  await vi.waitFor(() => { expect(server).toHaveBeenCalledTimes(2) }, { timeout: 3_000 })
  expect(screen.queryByRole('status', { name: 'Loading events' })).toBeNull()
  expect(screen.getByText('The database cannot be reached.')).toBeTruthy()

  expect(await screen.findByText('<34>1 hello', undefined, { timeout: 5_000 })).toBeTruthy()
  expect(screen.queryByText('The database cannot be reached.')).toBeNull()
}, 10_000)

test('explains a server that does not answer', async () => {
  server.mockImplementation(() => Promise.reject(new TypeError('Failed to fetch')))
  render(<App router={createMemoryRouter(routes)} />)

  expect(await screen.findByText('The server cannot be reached. Try again in a moment.')).toBeTruthy()
})

test('signs that a page would hide are written out', async () => {
  server.mockImplementation(() => answer(200, { items: [{ ...line, body: 'paid\u202Egpj.exe \u001B[2J' }], nextCursor: null }))
  render(<App router={createMemoryRouter(routes)} />)

  expect(await screen.findByText('paid<U+202E>gpj.exe ␛[2J')).toBeTruthy()
})

test('a line that is too long for its row can be read whole', async () => {
  const body = `<34>1 ${'x'.repeat(200)}`
  server.mockImplementation(() => answer(200, { items: [{ ...line, body }], nextCursor: null }))
  render(<App router={createMemoryRouter(routes)} />)

  await userEvent.click(await screen.findByText(body))
  const drawer = await screen.findByRole('dialog')
  expect(drawer.textContent).toContain(body)
  expect(drawer.textContent).toContain('2027-01-01 00:00:00 UTC')
})
