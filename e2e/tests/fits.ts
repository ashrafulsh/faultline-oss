import { expect, type Page } from '@playwright/test'
import { seriousFindings } from './axe.ts'

async function fits(page: Page, width: number) {
  await page.setViewportSize({ width, height: 900 })
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBe(0)
}

export async function fitsEverywhere(page: Page) {
  await fits(page, 1440)
  await fits(page, 1280)
  await fits(page, 768)
  await fits(page, 390)
  await page.setViewportSize({ width: 1440, height: 900 })
  expect(await seriousFindings(page)).toEqual([])
}
