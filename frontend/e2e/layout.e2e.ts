/** The wallet's messages and forms: nothing sticks out or is covered, and screen readers get the message. */
import type { Page } from '@playwright/test';
import { fitsEverywhere, resetLook, setLook } from './looks';
import {
  KEY_REJECTED, addMoney, alreadyAdded, alreadySent, blockSaving, button, expect, fillIn, form, losing, openWallet, pay,
  reload, says, submitButton, test, toast, type Person,
} from './support';

/** On a phone, while a message stays and wherever the page is scrolled: no control, and no note, is under it. */
async function coversNothing(page: Page, text: 100 | 200) {
  await setLook(page, { width: 390, theme: 'light', text });
  const [edge, textEdge] = await toast(page).evaluate((message) =>
    [message, message.querySelector('span')!].map((e) => e.getBoundingClientRect().right));
  expect(edge! - textEdge!, "the message's text keeps clear of its edge").toBeGreaterThanOrEqual(16 * text / 100 - 1);
  const covered = await page.evaluate(async () => {
    const found = new Set<string>();
    for (let y = 0; y <= document.documentElement.scrollHeight; y += 50) {
      scrollTo(0, y);
      await new Promise(requestAnimationFrame);
      const message = document.querySelector('.toast')!.getBoundingClientRect();
      for (const control of document.querySelectorAll('.side button, .side input, .side .note')) {
        const box = control.getBoundingClientRect();
        if (!control.closest('.toast') && box.top < message.bottom && box.bottom > message.top
          && box.left < message.right && box.right > message.left) found.add(control.outerHTML);
      }
    }
    return [...found];
  });
  expect(covered, `covered by the message at ${text}% text`).toEqual([]);
  await resetLook(page);
}

/** A payment to bob that got through without an answer, and the wallet loaded again. */
async function unconfirmed(page: Page, alice: Person, bob: Person, balance: number, pounds: number) {
  await addMoney(alice, balance);
  await openWallet(page, alice);
  await losing(page, 'the answer', () => pay(page, pounds, bob));
  await reload(page);
}

test('the message about an earlier payment', async ({ page, context, alice, bob }) => {
  await unconfirmed(page, alice, bob, 900, 700);
  await fillIn(page, 700, bob);
  await expect(submitButton(page)).toHaveText('Send 700.00 EGP');
  await fitsEverywhere(page, form(page));

  await submitButton(page).click();
  await says(page, alreadySent(700));
  await expect(toast(page)).toBeInViewport({ ratio: 1 });
  const { nodes } = await (await context.newCDPSession(page)).send('Accessibility.getFullAXTree');
  const regions = nodes.filter((node) => node.role?.value === 'status');
  expect(regions.length).toBeGreaterThan(0);
  for (const region of regions) {
    expect(region.properties, 'a polite live region').toContainEqual(
      expect.objectContaining({ name: 'live', value: expect.objectContaining({ value: 'polite' }) }));
  }
  expect(nodes.filter((node) => node.role?.value === 'StaticText').map((node) => node.name?.value)).toContain(alreadySent(700));

  await fitsEverywhere(page, toast(page));
  await coversNothing(page, 100);
  await coversNothing(page, 200);
  await button(page, 'Send money').click();
  await coversNothing(page, 100);
  await coversNothing(page, 200);
  await fitsEverywhere(page, toast(page));
});

test('an empty wallet with an unconfirmed payment', async ({ page, alice, bob }) => {
  await unconfirmed(page, alice, bob, 50, 50);
  await expect(button(page, 'Send money')).toBeEnabled();
  await fitsEverywhere(page, page.locator('main > .row'));
  await pay(page, 60, bob);
  await says(page, 'You have 0.00 EGP. Add money first.');
  await fitsEverywhere(page, form(page));
});

test.describe('with the 3D card', () => {
  test.use({ webgl: true });

  test('the message about money that was already added', async ({ page, alice }) => {
    await openWallet(page, alice);
    await expect(page.locator('.stage canvas')).toBeVisible();
    await losing(page, 'the answer', () => pay(page, 100));
    await reload(page);
    await pay(page, 100);
    await says(page, alreadyAdded(100));
    await fitsEverywhere(page, toast(page));
  });
});

test('a short message is one line on a phone, with "Dismiss" beside it', async ({ page, alice }) => {
  await openWallet(page, alice);
  await setLook(page, { width: 390, theme: 'light', text: 100 });
  await pay(page, 1);
  await says(page, 'Added 1.00 EGP');
  const message = (await toast(page).boundingBox())!;
  const dismiss = (await button(page, 'Dismiss').boundingBox())!;
  expect(message.height).toBeLessThan(70);
  expect(dismiss.x).toBeGreaterThan(message.x + 100);
});

test("a key that can't be used", async ({ page, alice, bob }) => {
  await addMoney(alice, 100);
  await openWallet(page, alice);
  await losing(page, 'the answer', () => pay(page, 30, bob));
  await losing(page, 'the request', () => pay(page, 20, bob));
  // One of the two now has a key that paid for the other.
  await page.evaluate(() => {
    const [first, second] = Object.keys(localStorage).filter((name) => name.startsWith('qirsh.'));
    const key = localStorage.getItem(first!)!;
    localStorage.setItem(first!, localStorage.getItem(second!)!);
    localStorage.setItem(second!, key);
  });
  await submitButton(page).click();
  await says(page, KEY_REJECTED);
  await fitsEverywhere(page, form(page).locator('.banner'));
});

for (const kind of ['sending', 'adding'] as const) {
  test(`a key that can't be saved, ${kind}`, async ({ page, alice, bob }) => {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await blockSaving(page);
    await pay(page, 40, kind === 'sending' ? bob : undefined);
    await says(page, "Your browser couldn't save this");
    await fitsEverywhere(page, form(page).locator('.banner'));
  });
}
