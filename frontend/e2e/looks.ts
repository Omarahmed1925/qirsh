/** How a page looks in every size. Uses Chrome's own protocol, so only for tests that run in Chromium. */
import type { CDPSession, Locator, Page } from '@playwright/test';
import { expect } from './support';

export interface Look { width: 390 | 1440; theme: 'light' | 'dark'; text: 100 | 200 }

const sessions = new WeakMap<Page, CDPSession>();

/** `text` is the browser's own text size setting, in percent. */
export async function setLook(page: Page, { width, theme, text }: Look) {
  await page.setViewportSize({ width, height: width === 390 ? 844 : 900 });
  if (await page.locator('html').getAttribute('data-theme') !== theme) {
    // Through the app's own button, so its label is right. A script's click leaves the focus where it was.
    await page.locator('header').getByRole('button', { name: / theme$|^الوضع / }).evaluate((b: HTMLElement) => b.click());
  }
  const session = sessions.get(page) ?? await page.context().newCDPSession(page);
  sessions.set(page, session);
  await session.send('Page.setFontSizes', { fontSizes: { standard: 16 * text / 100, fixed: 13 * text / 100 } });
  await expect.poll(() => page.evaluate(() => {
    const root = document.documentElement;
    return { width: innerWidth, theme: root.dataset.theme, text: parseFloat(getComputedStyle(root).fontSize) / 16 * 100 };
  })).toEqual({ width, theme, text });
}
export const resetLook = (page: Page) => setLook(page, { width: 1440, theme: 'light', text: 100 });

/** Whatever sticks out sideways, or is cut off, while `target` is in the middle of the screen. */
const whatSticksOut = (target: Locator) => target.evaluate((element) => {
  element.scrollIntoView({ block: 'center' });
  const box = element.getBoundingClientRect();
  const found = [...document.querySelectorAll('html, .side, .side *')]
    .filter((e) => !e.matches('.sr-only, .account, input, .stage, .stage *, .rosette, .rosette *, svg *') && e.scrollWidth > e.clientWidth + 1 && getComputedStyle(e).display !== 'inline')
    .map((e) => `${e.tagName}.${e.className}`);
  if (document.documentElement.scrollWidth > innerWidth) found.push('the page');
  if (element.scrollWidth > element.clientWidth || box.left < 0 || box.right > innerWidth) found.push('the target');
  return found;
});

/** Light and dark, on a phone and a desktop, at 100% and 200% text. Also: the page never shows a code. #412 is a transfer. */
export async function fitsEverywhere(page: Page, target: Locator = page.locator('main')) {
  expect(await page.locator('main').innerText(), 'no status number and no code').not.toMatch(/(?<!#)\b[45]\d\d\b|[A-Z]+_[A-Z]+/);
  for (const text of [100, 200] as const) {
    for (const width of [390, 1440] as const) {
      for (const theme of ['light', 'dark'] as const) {
        await setLook(page, { width, theme, text });
        // Polled, because the coin's canvas follows the new width a moment later.
        await expect.poll(() => whatSticksOut(target), { message: `sticks out: ${theme}, ${width} px, ${text}% text` }).toEqual([]);
      }
    }
  }
  await resetLook(page);
}
