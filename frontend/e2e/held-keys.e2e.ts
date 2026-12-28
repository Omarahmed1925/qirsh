/** A key that is held down never sends money that nobody meant to send. Runs in all three browsers. */
import type { Locator, Page } from '@playwright/test';
import {
  KEY_REJECTED, NO_ANSWER, PAYMENT, addMoney, alreadyAdded, alreadySent, button, expect, field, fillIn, form, losing, openWallet, pay,
  quiet, reload, says, submitButton, test as base, toast, type Person,
} from './support';

declare global {
  interface Window { keydowns: [key: string, repeat: boolean][]; keyups: number }
}

type Key = 'Enter' | 'Space';

/** Whether the browser marks a held key as repeating. The three tested here do, and the form must not depend on it. */
const test = base.extend<{ marksRepeats: boolean }>({ marksRepeats: [true, { option: true }] });

// Without this, a test would prove nothing: it must know what the form gets to hear.
test.beforeEach('the browser marks a held key as repeating, or never does', async ({ page, alice, marksRepeats }) => {
  await page.addInitScript((marks) => {
    if (!marks) Object.defineProperty(KeyboardEvent.prototype, 'repeat', { get: () => false });
    window.keydowns = [];
    addEventListener('keydown', (e) => window.keydowns.push([e.code, e.repeat]), { capture: true });
  }, marksRepeats);
  await addMoney(alice, 200);
  await openWallet(page, alice);
  await page.evaluate(() => { (document.activeElement as HTMLElement).blur(); window.keydowns = []; });
  for (const key of ['Enter', 'Space']) {
    for (let i = 0; i < 3; i++) await page.keyboard.down(key);
    await page.keyboard.up(key);
  }
  expect(await page.evaluate(() => window.keydowns)).toEqual(['Enter', 'Space'].flatMap(
    (key) => [[key, false], [key, marksRepeats], [key, marksRepeats]]));
});

/** Holds a key as a keyboard does: after a moment it repeats, about 30 times a second. */
async function hold(page: Page, key: Key, until: () => Promise<unknown> = async () => {}) {
  await page.keyboard.down(key);
  await until();
  await page.waitForTimeout(250);
  for (let i = 0; i < 10; i++) {
    await page.keyboard.down(key);
    await page.waitForTimeout(33);
  }
  await page.keyboard.up(key);
  await quiet(page);
}
/** Holds a key at least until the payment it sends has been answered, so the repeats come after that. */
async function holdWhilePaying(page: Page, key: Key) {
  const answer = page.waitForResponse(PAYMENT);
  await hold(page, key, () => answer);
}
async function press(page: Page, key: Key) {
  await page.keyboard.press(key);
  await quiet(page);
}
async function formIsOpen(page: Page, focused: Locator) {
  await expect(focused).toBeFocused();
  await expect(form(page)).toBeVisible();
  await expect(page.locator('[aria-invalid=true]')).toHaveCount(0);
}
async function formIsClosed(page: Page) {
  await expect(form(page)).toHaveCount(0);
  await expect(button(page, 'Send money')).toBeFocused();
}

for (const key of ['Enter', 'Space'] as const) {
  test(`${key} held on "Dismiss" sends nothing, and Enter in a field then sends once`, async ({ page, keys, bob }) => {
    await losing(page, 'the answer', () => pay(page, 2, bob));
    await reload(page);
    await pay(page, 2, bob);
    await says(page, alreadySent(2));
    const before = keys.length;
    await fillIn(page, 3, bob);
    await button(page, 'Dismiss').focus();
    await hold(page, key);
    await expect(toast(page)).toHaveCount(0);
    expect(keys).toHaveLength(before);
    await formIsOpen(page, field(page, 'To'));

    await field(page, 'Amount').focus();
    await press(page, 'Enter');
    await formIsClosed(page);
    expect(keys).toHaveLength(before + 1);
  });
}

test('Enter held while adding money: nothing from "Dismiss", once from a field', async ({ page, keys }) => {
  await pay(page, 1);
  await says(page, 'Added 1.00 EGP');
  await fillIn(page, 4);
  await button(page, 'Dismiss').focus();
  await hold(page, 'Enter');
  await expect(toast(page)).toHaveCount(0);
  expect(keys).toHaveLength(1);
  await formIsOpen(page, field(page, 'Amount'));

  await holdWhilePaying(page, 'Enter');
  expect(keys).toHaveLength(2);
  await formIsOpen(page, field(page, 'Amount')); // The held key pressed the button that opens the form. It's empty.
  await expect(field(page, 'Amount')).toHaveValue('');
});

test('Enter held in a field sends once', async ({ page, keys, bob }) => {
  await fillIn(page, 3, bob);
  await field(page, 'Amount').focus();
  await holdWhilePaying(page, 'Enter');
  expect(keys).toHaveLength(1);
  await formIsOpen(page, field(page, 'To'));
  await expect(field(page, 'To')).toHaveValue('');
});

for (const key of ['Enter', 'Space'] as const) {
  test(`${key} on the form's button sends once, pressed or held`, async ({ page, keys, bob }) => {
    await fillIn(page, 3, bob);
    await submitButton(page).focus();
    await press(page, key);
    await formIsClosed(page);
    expect(keys).toHaveLength(1);

    await fillIn(page, 3, bob);
    await submitButton(page).focus();
    if (key === 'Enter') {
      await holdWhilePaying(page, key);
      await formIsOpen(page, field(page, 'To'));
    } else {
      await hold(page, key); // A button is pressed when Space is let go, so the payment comes last.
      await formIsClosed(page);
    }
    expect(keys).toHaveLength(2);
  });
}

test('Enter held while the network is down tries once', async ({ page, keys, bob }) => {
  await fillIn(page, 3, bob);
  await page.route(PAYMENT, (route) => route.abort());
  await field(page, 'Amount').focus();
  await hold(page, 'Enter', () => says(page, NO_ANSWER));
  expect(keys, 'from a field').toHaveLength(1);
  await formIsOpen(page, field(page, 'Amount'));
  await submitButton(page).focus();
  await hold(page, 'Enter');
  expect(keys, "from the form's button").toHaveLength(2);
  await formIsOpen(page, submitButton(page));
  await page.unroute(PAYMENT);
  await press(page, 'Enter');
  await formIsClosed(page);
  expect(keys, 'pressed again').toHaveLength(3);
});

test('a key held on a button that opens or closes the form sends nothing', async ({ page, keys, bob }) => {
  await fillIn(page, 3, bob);
  await button(page, 'Cancel').focus();
  await hold(page, 'Space');
  await formIsClosed(page);
  await fillIn(page, 3, bob);
  await button(page, 'Cancel').focus();
  await hold(page, 'Enter');
  await formIsOpen(page, field(page, 'To')); // Opened again by the held key, and empty.
  await button(page, 'Cancel').click();
  await button(page, 'Send money').focus();
  await hold(page, 'Enter');
  await formIsOpen(page, field(page, 'To'));
  expect(keys).toEqual([]);
});

test("Space pressed outside the form and let go on its button sends nothing", async ({ page, keys, bob }) => {
  await fillIn(page, 3, bob);
  await button(page, 'Log out').focus();
  await page.keyboard.down('Space');
  await submitButton(page).focus();
  await page.waitForTimeout(500);
  await page.keyboard.down('Space');
  await page.keyboard.up('Space');
  await quiet(page);
  expect(keys).toEqual([]);
  await formIsOpen(page, submitButton(page));
});

test.describe('in a browser that never marks a repeat', () => {
  test.use({ marksRepeats: false });

  /** A message that stays, and a form with 3.00 under it. "Dismiss" has the focus. */
  async function formUnderMessage(page: Page, to?: Person) {
    await losing(page, 'the answer', () => pay(page, 2));
    await reload(page);
    await pay(page, 2);
    await says(page, alreadyAdded(2));
    await fillIn(page, 3, to);
    await button(page, 'Dismiss').focus();
  }

  test('Enter held in the form sends once, whatever comes of it', async ({ page, keys, bob }) => {
    await fillIn(page, 3, bob);
    await field(page, 'Amount').focus();
    await holdWhilePaying(page, 'Enter');
    expect(keys, 'sent').toHaveLength(1);

    if (!await form(page).isVisible()) await button(page, 'Send money').click();
    await fillIn(page, 4, bob);
    await page.route(PAYMENT, (route) => route.abort());
    await field(page, 'Amount').focus();
    await hold(page, 'Enter', () => says(page, NO_ANSWER));
    expect(keys, 'no answer').toHaveLength(2);
    await page.unroute(PAYMENT);

    // The server knows this key from another payment, so the next try would have a new one.
    await page.route(PAYMENT, (route) => route.fulfill({ status: 409, contentType: 'application/problem+json',
      body: JSON.stringify({ code: 'IDEMPOTENCY_KEY_REUSED', detail: 'x' }) }));
    await hold(page, 'Enter', () => says(page, KEY_REJECTED));
    expect(keys, 'the key was refused').toHaveLength(3);
    await page.unroute(PAYMENT);
    await press(page, 'Enter');
    await formIsClosed(page);
    expect(keys, 'pressed again').toHaveLength(4);
  });

  for (const kind of ['sending', 'adding'] as const) {
    test(`Enter or Space held on "Dismiss" does nothing in the form, ${kind}`, async ({ page, keys, bob }) => {
      const first = field(page, kind === 'sending' ? 'To' : 'Amount');
      for (const key of ['Enter', 'Space'] as const) {
        await formUnderMessage(page, kind === 'sending' ? bob : undefined);
        const before = keys.length;
        await hold(page, key);
        await expect(toast(page), key).toHaveCount(0);
        expect(keys, key).toHaveLength(before);
        await formIsOpen(page, first);
        await expect(first, `${key} typed nothing`).toHaveValue(kind === 'sending' ? bob.email : '3');

        await field(page, 'Amount').press('Enter');
        await expect(form(page)).toHaveCount(0);
        expect(keys, `${key} let go, then Enter pressed`).toHaveLength(before + 1);
      }
    });

    test(`Enter works again if the window lost the focus while it was down, ${kind}`, async ({ page, keys, bob }) => {
      await formUnderMessage(page, kind === 'sending' ? bob : undefined);
      const before = keys.length;
      await page.keyboard.down('Enter');
      await expect(toast(page)).toHaveCount(0);
      // Another document takes the keyboard, so the key is let go over there.
      await page.evaluate(() => {
        window.keyups = 0;
        addEventListener('keyup', () => { window.keyups++; }, { capture: true });
        const other = document.body.appendChild(document.createElement('iframe'));
        other.contentWindow!.focus();
        other.focus();
      });
      await expect(page.locator('iframe')).toBeFocused();
      await page.keyboard.up('Enter');
      expect(await page.evaluate(() => window.keyups), 'the page never saw it let go').toBe(0);
      expect(keys).toHaveLength(before);

      await field(page, 'Amount').press('Enter');
      await expect(form(page)).toHaveCount(0);
      expect(keys).toHaveLength(before + 1);
    });
  }

  test("Space pressed outside the form and let go on its button sends nothing", async ({ page, keys, bob }) => {
    await fillIn(page, 3, bob);
    await button(page, 'Log out').focus();
    await page.keyboard.down('Space');
    await submitButton(page).focus();
    await page.keyboard.down('Space');
    await page.keyboard.up('Space');
    await quiet(page);
    expect(keys).toEqual([]);
    await formIsOpen(page, submitButton(page));
    await press(page, 'Space');
    await formIsClosed(page);
    expect(keys, 'pressed again').toHaveLength(1);
  });
});
