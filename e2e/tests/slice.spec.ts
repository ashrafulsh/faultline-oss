import { AxeBuilder } from '@axe-core/playwright'
import { expect, test } from '@playwright/test'
import { createSocket } from 'node:dgram'

function sendSyslog(line: string | Buffer) {
  const socket = createSocket('udp4')
  return new Promise<void>((resolve, reject) => {
    socket.send(line, 21131, '127.0.0.1', (failure) => {
      socket.close()
      if (failure) reject(failure)
      else resolve()
    })
  })
}

test('F00 T-04: a syslog line shows on the page within five seconds', async ({ page }) => {
  const errors: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error') errors.push(message.text())
  })
  const mark = `hello ${String(Date.now())}`
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Received events' })).toBeVisible()

  await sendSyslog(`<34>1 2027-01-01T00:00:00Z demo app - - - ${mark}`)

  await expect(page.getByText(mark)).toBeVisible({ timeout: 5_000 })
  const { violations } = await new AxeBuilder({ page }).analyze()
  expect(violations.filter(({ impact }) => impact === 'serious' || impact === 'critical')).toEqual([])
  expect(errors).toEqual([])
})

test('text that looks like a page element stays text', async ({ page }) => {
  const mark = `<img src=x onerror=alert(1)> ${String(Date.now())}`
  await page.goto('/')
  await sendSyslog(mark)

  await expect(page.getByText(mark)).toBeVisible({ timeout: 5_000 })
  await expect(page.locator('img[src=x]')).toHaveCount(0)
})
