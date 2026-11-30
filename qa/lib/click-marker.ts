import { Page } from '@playwright/test'

export async function installClickMarker(page: Page): Promise<void> {
  await page.addInitScript(() => {
    addEventListener(
      'pointerdown',
      (e) => {
        const base: Partial<CSSStyleDeclaration> = {
          position: 'fixed',
          left: `${e.clientX}px`,
          top: `${e.clientY}px`,
          borderRadius: '50%',
          zIndex: '2147483646',
          pointerEvents: 'none',
        }
        const dot = document.createElement('div')
        Object.assign(dot.style, base, {
          width: '16px',
          height: '16px',
          marginLeft: '-8px',
          marginTop: '-8px',
          background: 'rgba(255, 87, 34, 0.95)',
          boxShadow: '0 0 0 2px rgba(255,255,255,0.9)',
        } as CSSStyleDeclaration)
        const ring = document.createElement('div')
        Object.assign(ring.style, base, {
          width: '16px',
          height: '16px',
          marginLeft: '-8px',
          marginTop: '-8px',
          border: '3px solid rgba(255, 87, 34, 0.9)',
        } as CSSStyleDeclaration)
        document.documentElement.append(dot, ring)
        const opts: KeyframeAnimationOptions = { duration: 650, easing: 'ease-out' }
        ring.animate(
          [
            { transform: 'scale(1)', opacity: 0.9 },
            { transform: 'scale(2.6)', opacity: 0 },
          ],
          opts,
        )
        dot.animate(
          [
            { transform: 'scale(0.6)', opacity: 1, offset: 0 },
            { transform: 'scale(1)', opacity: 1, offset: 0.4 },
            { transform: 'scale(1)', opacity: 0, offset: 1 },
          ],
          opts,
        ).onfinish = () => { dot.remove(); ring.remove() }
      },
      true,
    )
  })
}
