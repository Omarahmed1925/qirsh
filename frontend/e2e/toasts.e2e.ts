/** Messages in the wallet: short ones stay small at large text, and none covers the header. */
import type { Locator, Page } from '@playwright/test';
import { setLook } from './looks';
import {
  REVERSAL, addMoney, alreadySentAddFirst, button, expect, findTransfers, losing, openAdmin, openWallet, pay, quiet, reload, confirmReversal, reverseButton, says, sendMoney,
  test, toast,
} from './support';

const onPhone = (page: Page, text: 100 | 200) => setLook(page, { width: 390, theme: 'light', text });

/** How far the icon's middle is from the middle of the first line. */
const iconOff = (page: Page) => toast(page).evaluate((message) => {
  const icon = message.querySelector('p svg')!.getBoundingClientRect();
  const text = document.createRange();
  text.selectNodeContents(message.querySelector('p span')!);
  const line = text.getClientRects()[0]!;
  return Math.abs((icon.top + icon.bottom) / 2 - (line.top + line.bottom) / 2);
});

/** For each email in `inside`: how many lines the part after the "@" takes. */
const domainLines = (inside: Locator) => inside.locator('.email').evaluateAll((emails) => emails.map((email) => {
  const domain = document.createRange();
  domain.selectNode(email.lastChild!);
  return domain.getClientRects().length;
}));

/**
 * The parts of the header that are under the message at any scroll position. On a phone the navigation is at the bottom, and
 * a message that is part of the page goes under it like the rest of the page.
 */
const coveredHeader = (page: Page) => page.evaluate(async () => {
  const found = new Set<string>();
  for (let y = 0; y <= document.documentElement.scrollHeight; y += 40) {
    scrollTo(0, y);
    await new Promise(requestAnimationFrame);
    const message = document.querySelector('.toast')!.getBoundingClientRect();
    const inPage = document.querySelector('.toast')!.closest('.toast-in-page') !== null;
    for (const part of document.querySelectorAll('.side > header, .side > header *')) {
      if (inPage && part.closest('nav')) continue;
      const box = part.getBoundingClientRect();
      if (!box.height) continue; // hidden on a phone, such as the theme button's words
      if (message.top < box.bottom && message.bottom > box.top) found.add(`${part.textContent} at ${y}`);
    }
  }
  return [...found];
});

test('messages that pass, on a phone', async ({ page, alice, bob }) => {
  await addMoney(alice, 1000);
  await openWallet(page, alice);
  for (const text of [200, 100] as const) {
    await onPhone(page, text);
    for (const [message, to, pounds] of [
      ['Added 1.00 EGP', undefined, 1], ['Added 1,000.00 EGP', undefined, 1000], [`Sent 150.00 EGP to ${bob.email}`, bob, 150],
    ] as const) {
      await test.step(`${message}, at ${text}% text`, async () => {
        await pay(page, pounds, to);
        await expect(toast(page)).toHaveText(message);
        await expect(toast(page), 'all of it is in view').toBeInViewport({ ratio: 1 });
        const box = (await toast(page).boundingBox())!;
        if (!to) {
          const words = (await toast(page).locator('span').boundingBox())!;
          const dismiss = (await button(page, 'Dismiss').boundingBox())!;
          expect(dismiss.x, '"Dismiss" is beside the text').toBeGreaterThanOrEqual(words.x + words.width);
          expect(dismiss.y).toBeLessThan(words.y + words.height);
        } else {
          expect(await domainLines(toast(page)), 'the part after the "@" is in one piece').toEqual([1]);
        }
        if (pounds === 1) expect(box.height).toBeLessThanOrEqual(176);
        expect(await iconOff(page), 'the tick is level with the first line').toBeLessThanOrEqual(4);
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'nothing sticks out').toBe(true);
        expect(await coveredHeader(page)).toEqual([]);
        await button(page, 'Dismiss').click();
      });
    }
  }
});

test("a message that passes doesn't scroll the page when there is room for it", async ({ page, alice }) => {
  for (let i = 1; i <= 12; i++) await addMoney(alice, i);
  await openWallet(page, alice);
  await pay(page, 1);
  await says(page, 'Added 1.00 EGP');
  await expect(toast(page)).toBeInViewport({ ratio: 1 });
  await quiet(page);
  expect(await page.evaluate(() => scrollY)).toBe(0);
});

test('a message that stays: its icon is level with the first line, and all of it can be reached', async ({ page, alice, bob, admin }) => {
  await addMoney(alice, 100);
  await openWallet(page, alice);
  await losing(page, 'the answer', () => pay(page, 70, bob));
  await reload(page);
  await pay(page, 70, bob);
  await says(page, alreadySentAddFirst(70)); // the longest message there is
  for (const text of [100, 200] as const) {
    await onPhone(page, text);
    expect(await iconOff(page), `the tick at ${text}% text`).toBeLessThanOrEqual(4);
    expect(await coveredHeader(page)).toEqual([]);
    const [top, bottom] = await toast(page).evaluate((message) => {
      message.scrollIntoView({ block: 'start' });
      const start = message.getBoundingClientRect().top;
      message.scrollIntoView({ block: 'end' });
      return [start, message.getBoundingClientRect().bottom - innerHeight];
    });
    expect(top, 'its first line can be reached').toBeGreaterThanOrEqual(-1);
    expect(bottom, 'and its last').toBeLessThanOrEqual(1);
    await expect(button(page, 'Dismiss'), 'and "Dismiss"').toBeInViewport({ ratio: 1 });
  }
  await onPhone(page, 100);

  // The admin page's own message, with the warning triangle.
  const payment = await sendMoney(alice, bob, 5);
  await button(page, 'Log out').click();
  await openAdmin(page, admin, alice);
  await expect(reverseButton(page, payment)).toBeVisible();
  await onPhone(page, 200);
  const list = await domainLines(page.locator('.transfers .who'));
  expect(list.length).toBeGreaterThan(0);
  expect(new Set(list), 'emails in the list break the same way').toEqual(new Set([1]));
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await onPhone(page, 100);
  let answer = () => {};
  const held = new Promise<void>((resolve) => { answer = resolve; });
  await page.route(REVERSAL, async (route) => { await held; await route.abort(); });
  await reverseButton(page, payment).click();
  await confirmReversal(page, '5.00');
  await findTransfers(page, 'nobody@example.com');
  await says(page, 'No transfers for this email.');
  answer();
  await expect(toast(page)).toContainText(`Transfer #${payment}:`);
  for (const text of [100, 200] as const) {
    await onPhone(page, text);
    expect(await iconOff(page), `the triangle at ${text}% text`).toBeLessThanOrEqual(4);
  }
});
