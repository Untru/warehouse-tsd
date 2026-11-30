import { Page, Locator, expect } from '@playwright/test'
import { test } from './fixtures'
import { Captioner } from './caption'
import { screensEnabled, nextStepIndex, shotStep } from './screens'

const STEP_HOLD_MS = Number(process.env.STEP_HOLD_MS ?? 4000)

function isVideoMode(): boolean {
  try { return test.info().project.name === 'video' } catch { return false }
}

export function step(cap: Captioner, text: string, body: () => Promise<void>): Promise<void> {
  return test.step(text, async () => {
    const info = test.info()
    const shots = screensEnabled(info)
    const idx = shots ? nextStepIndex(info) : 0
    const t0 = Date.now()
    await cap.say(text)
    if (shots && idx > 1) await shotStep(cap.page, info, idx, 'before', text)
    await body()
    if (shots) await shotStep(cap.page, info, idx, 'after', text)
    if (isVideoMode()) {
      const need = Math.max(STEP_HOLD_MS, text.length * 55)
      await cap.hold(need - (Date.now() - t0))
    }
  })
}

export async function openApp(
  page: Page,
  urlPath: string,
  ready: string | Locator,
): Promise<void> {
  await page.goto(urlPath)
  const loc = typeof ready === 'string' ? page.locator(ready) : ready
  await expect(loc.first()).toBeVisible()
}
