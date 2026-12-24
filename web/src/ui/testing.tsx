import { render } from '@testing-library/react'
import type { ReactNode } from 'react'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { UiProvider } from './UiProvider'

export function show(part: ReactNode, path = '/', before: string[] = []) {
  const router = createMemoryRouter([{ path: '*', element: part }], { initialEntries: [...before, path] })
  const view = render(
    <UiProvider locale="en-US" zone="America/Chicago" user="ingrid">
      <RouterProvider router={router} />
    </UiProvider>,
  )
  return { ...view, address: () => router.state.location.search, back: () => router.navigate(-1) }
}
