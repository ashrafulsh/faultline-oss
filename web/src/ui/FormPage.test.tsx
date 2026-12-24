import { act, cleanup, fireEvent, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { Link } from 'react-router'
import { afterEach, expect, test, vi } from 'vitest'
import type { Failure } from './failure'
import { FormField, FormPage, Input } from './index'
import { show } from './testing'

interface Address {
  street: string
  city: string
}

class Refused extends Error implements Failure {
  readonly status: number
  readonly faults: Failure['faults']

  constructor(status: number, faults?: Failure['faults']) {
    super('The address was refused.')
    this.status = status
    this.faults = faults
  }
}

const save = vi.fn<(values: Address) => Promise<unknown>>()
const loadNewer = vi.fn<() => Promise<Partial<Address>>>()

function form() {
  return (
    <FormPage<Address> submit="Save address" saved="Address saved." onSave={save} onLoadNewer={loadNewer}>
      <FormField name="street" label="Street">
        <Input />
      </FormField>
      <FormField name="city" label="City" check={(city) => (city ? undefined : 'Write the city.')}>
        <Input />
      </FormField>
    </FormPage>
  )
}

function field(label: string) {
  return screen.getByLabelText<HTMLInputElement>(label)
}

async function fillAndSave() {
  await userEvent.type(field('Street'), 'Long Lane 5')
  await userEvent.type(field('City'), 'Duluth')
  await userEvent.click(screen.getByRole('button', { name: 'Save address' }))
}

afterEach(() => {
  cleanup()
  save.mockReset()
  loadNewer.mockReset()
})

test('two refused fields show their reason, the first has the focus and the text is still there', async () => {
  save.mockRejectedValue(
    new Refused(422, [
      { pointer: '#/street', detail: 'No such street.' },
      { pointer: '#/city', detail: 'No such city.' },
    ]),
  )
  show(form())
  await fillAndSave()
  expect(await screen.findByText('No such street.')).toBeTruthy()
  expect(screen.getByText('No such city.')).toBeTruthy()
  expect(document.activeElement).toBe(field('Street'))
  expect([field('Street').value, field('City').value]).toEqual(['Long Lane 5', 'Duluth'])
})

test('two faults of one field are both shown, and the topmost field has the focus', async () => {
  save.mockRejectedValue(
    new Refused(422, [
      { pointer: '#/city', detail: 'No such city.' },
      { pointer: '#/street', detail: 'No such street.' },
      { pointer: '#/city', detail: 'Write it in full.' },
    ]),
  )
  show(form())
  await fillAndSave()
  expect(await screen.findByText('No such city.')).toBeTruthy()
  expect(screen.getByText('Write it in full.')).toBeTruthy()
  expect(document.activeElement).toBe(field('Street'))
})

test('a failure shows the trace id that support asks for', async () => {
  save.mockRejectedValue(Object.assign(new Refused(500), { traceId: '4bf92f35' }))
  show(form())
  await fillAndSave()
  expect((await screen.findByRole('alert')).textContent).toContain('Trace id: 4bf92f35')
})

test('a fault of a field that the form does not have is not lost', async () => {
  save.mockRejectedValue(new Refused(422, [{ pointer: '#/country', detail: 'Give a country.' }]))
  show(form())
  await fillAndSave()
  expect((await screen.findByRole('alert')).textContent).toContain('The address was refused. Give a country.')
})

test('a double click saves once', async () => {
  let finish: (value: unknown) => void = () => undefined
  save.mockReturnValue(new Promise((resolve) => (finish = resolve)))
  show(form())
  await userEvent.type(field('City'), 'Duluth')
  await userEvent.dblClick(screen.getByRole('button', { name: 'Save address' }))
  await userEvent.type(field('City'), '{Enter}')
  expect(save).toHaveBeenCalledOnce()
  finish(undefined)
  expect(await screen.findByText('Address saved.')).toBeTruthy()
})

test('a second submit past the button does not save again', async () => {
  save.mockReturnValue(new Promise(() => undefined))
  show(form())
  await userEvent.type(field('City'), 'Duluth')
  const whole = field('City').form as HTMLFormElement
  fireEvent.submit(whole)
  await vi.waitFor(() => {
    expect(save).toHaveBeenCalled()
  })
  fireEvent.submit(whole)
  await act(() => new Promise((done) => setTimeout(done, 20)))
  expect(save).toHaveBeenCalledOnce()
})

test('a newer version can be loaded, and until then the typed text stays', async () => {
  save.mockRejectedValue(new Refused(412))
  loadNewer.mockResolvedValue({ street: 'New Lane 6', city: 'Fargo' })
  show(form())
  await fillAndSave()
  expect(await screen.findByText('Somebody changed this in the meantime')).toBeTruthy()
  expect(field('City').value).toBe('Duluth')
  await userEvent.click(screen.getByRole('button', { name: 'Load the newer version' }))
  await vi.waitFor(() => {
    expect(field('City').value).toBe('Fargo')
  })
  expect(screen.queryByRole('alert')).toBeNull()
  expect(document.activeElement).toBe(field('Street'))
})

test('a field that the newer version leaves empty is emptied', async () => {
  save.mockRejectedValue(new Refused(412))
  loadNewer.mockResolvedValue({ city: 'Fargo' })
  show(form())
  await fillAndSave()
  await userEvent.click(await screen.findByRole('button', { name: 'Load the newer version' }))
  await vi.waitFor(() => {
    expect([field('City').value, field('Street').value]).toEqual(['Fargo', ''])
  })
})

test('the newer version can be asked for again when it did not come', async () => {
  save.mockRejectedValue(new Refused(412))
  loadNewer.mockRejectedValue(new Error('The server cannot be reached.'))
  show(form())
  await fillAndSave()
  await userEvent.click(await screen.findByRole('button', { name: 'Load the newer version' }))
  expect(await screen.findByText('The server cannot be reached.')).toBeTruthy()
  expect(screen.getByRole('button', { name: 'Load the newer version' })).toBeTruthy()
  expect(field('City').value).toBe('Duluth')
})

test('text typed while the last one is saved stays in the form', async () => {
  let finish: (value: unknown) => void = () => undefined
  save.mockReturnValue(new Promise((resolve) => (finish = resolve)))
  show(form())
  await fillAndSave()
  await userEvent.type(field('City'), ' next')
  finish(undefined)
  await vi.waitFor(() => {
    expect(screen.getByRole('button', { name: /Save address$/ }).className).not.toContain('ant-btn-loading')
  })
  expect(field('City').value).toBe('Duluth next')
  expect(screen.queryByText('Address saved.')).toBeNull()
})

function Fetched({ first, later }: { first: Partial<Address>; later: Partial<Address> }) {
  const [known, setKnown] = useState(first)
  return (
    <>
      <button
        onClick={() => {
          setKnown(later)
        }}
      >
        Fetch again
      </button>
      <FormPage<Address> submit="Save address" saved="Address saved." initial={known} onSave={save}>
        <FormField name="street" label="Street">
          <Input />
        </FormField>
        <FormField name="city" label="City">
          <Input />
        </FormField>
      </FormPage>
    </>
  )
}

test('a newer answer of the server fills a form that nobody touched', async () => {
  show(<Fetched first={{ street: 'Long Lane 5', city: 'Duluth' }} later={{ city: 'Fargo' }} />)
  await userEvent.click(screen.getByRole('button', { name: 'Fetch again' }))
  expect([field('Street').value, field('City').value]).toEqual(['', 'Fargo'])
})

test('a newer answer of the server never replaces typed text', async () => {
  show(<Fetched first={{ street: 'Long Lane 5', city: 'Duluth' }} later={{ street: 'Long Lane 5', city: 'Fargo' }} />)
  await userEvent.type(field('Street'), 'a')
  await userEvent.click(screen.getByRole('button', { name: 'Fetch again' }))
  expect([field('Street').value, field('City').value]).toEqual(['Long Lane 5a', 'Duluth'])
})

test('after a refused save a newer answer still does not replace the text', async () => {
  save.mockRejectedValue(new Refused(422))
  show(<Fetched first={{ city: 'Duluth' }} later={{ city: 'Fargo' }} />)
  await fillAndSave()
  await screen.findByRole('alert')
  await userEvent.click(screen.getByRole('button', { name: 'Fetch again' }))
  expect(field('Street').value).toBe('Long Lane 5')
})

test('an initial value keeps its type', async () => {
  const born = new Date('2026-12-01T00:00:00Z')
  save.mockResolvedValue(undefined)
  show(
    <FormPage<{ born: Date }> submit="Save" saved="Saved." initial={{ born }} onSave={save as never}>
      <FormField name="born" label="Born">
        <input readOnly />
      </FormField>
    </FormPage>,
  )
  await userEvent.click(screen.getByRole('button', { name: 'Save' }))
  await vi.waitFor(() => {
    expect(save).toHaveBeenCalledWith({ born })
  })
})

test('a fault found in the browser sends nothing and moves the focus there', async () => {
  show(form())
  await userEvent.click(screen.getByRole('button', { name: 'Save address' }))
  expect(await screen.findByText('Write the city.')).toBeTruthy()
  await vi.waitFor(() => {
    expect(document.activeElement).toBe(field('City'))
  })
  expect(save).not.toHaveBeenCalled()
})

test('what was typed for one object is never saved into another one', async () => {
  show(
    <>
      <Link to="/sites/2">Other site</Link>
      {form()}
    </>,
    '/sites/1',
  )
  await userEvent.type(field('Street'), 'Long Lane 5')
  await userEvent.click(screen.getByRole('link', { name: 'Other site' }))
  expect(field('Street').value).toBe('')
})

test('what the server made of the text is shown after the save, and an old answer never undoes it', async () => {
  function Site({ later }: { later: Partial<Address> }) {
    const [initial, setInitial] = useState<Partial<Address>>({ street: 'Long Lane 5' })
    return (
      <FormPage<Address>
        submit="Save address"
        saved="Address saved."
        initial={initial}
        onSave={async () => {
          setInitial(later)
          await new Promise((resolve) => setTimeout(resolve, 50))
        }}
      >
        <FormField name="street" label="Street">
          <Input />
        </FormField>
      </FormPage>
    )
  }
  show(<Site later={{ street: 'LONG LANE 55' }} />)
  await userEvent.type(field('Street'), '5')
  await userEvent.click(screen.getByRole('button', { name: 'Save address' }))
  await screen.findByText('Address saved.')
  await vi.waitFor(() => {
    expect(field('Street').value).toBe('LONG LANE 55')
  })
  cleanup()

  show(<Site later={{ street: 'Long Lane 5' }} />)
  await userEvent.type(field('Street'), '5')
  await userEvent.click(screen.getByRole('button', { name: 'Save address' }))
  await screen.findByText('Address saved.')
  expect(field('Street').value).toBe('Long Lane 55')
})
