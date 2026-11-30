import { test as base } from '@playwright/test'
import { Captioner } from './caption'
import { installClickMarker } from './click-marker'
import { finalizeVideo } from './record'

export const test = base.extend<{ cap: Captioner }>({
  cap: async ({ page }, use, testInfo) => {
    const video = testInfo.project.name === 'video'
    if (video) await installClickMarker(page)
    const cap = new Captioner(page, video)
    await use(cap)
    if (video) await finalizeVideo(page, cap, testInfo)
  },
})

export { expect } from '@playwright/test'
