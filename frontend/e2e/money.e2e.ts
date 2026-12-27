/** Paying, and paying again after an answer got lost. Runs in all three browsers. */
import type { Page } from '@playwright/test';
import {
  KEY_REJECTED, PASSWORD, PAYMENT, TRANSFER_LIST, activity, addMoney, alreadyAdded, alreadySent, alreadySentAddFirst,
  amountNote, balanceOf, blockSaving, button, damageKeys, expect, field, fillIn, form, heading, holdBack, inWallet, linkTo,
  logIn, logOutAndIn, losing, newAddress, openWallet, pay, quiet, reload, says, sendMoney, showsBalance, storedKeys,
  submitButton, test, toast, type Person,
} from './support';

declare global {
  interface Window {
    /** The next lookup of an unconfirmed payment waits until it is released. */
    holdNextLookup: () => void;
    releaseLookup?: () => void;
    /** React's renders wait this many ms. */
    renderLate: number;
    regions: Element[];
    removeItem: Storage['removeItem'];
  }
}

test.describe('with the 3D coin, if the browser can draw it', () => {
  test.use({ webgl: true });

  test('a new wallet opens from the email, and money can be added', async ({ page }) => {
    const email = newAddress('dina');
    await page.goto('/');
    await expect(page.locator('.stage canvas, .stage .flat-coin'), 'headless Firefox on Linux has no 3D').toBeVisible();
    await field(page, 'Email').fill(email);
    await button(page, 'Email me a link').click();
    await expect(heading(page, 'Check your email')).toBeVisible();
    await page.goto(await linkTo(email));
    await field(page, 'Password').fill(PASSWORD);
    await button(page, 'Open wallet').click();
    await inWallet(page);
    await expect(button(page, 'Send money'), 'nothing to send, and nothing unconfirmed').toBeDisabled();
    await pay(page, 900);
    await says(page, 'Added 900.00 EGP');
    await showsBalance(page, '900.00');
  });
});

test.describe('paying again after the answer got lost moves the money once', () => {
  test('after logging out and in', async ({ page, keys, alice, bob }) => {
    await addMoney(alice, 900);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 150, bob));
    expect(await balanceOf(bob), 'the server moved it').toBe(150_00);
    const stored = await storedKeys(page);
    expect(stored).toHaveLength(1);
    for (const secret of ['@', alice.email.split('@')[0]!, bob.email.split('@')[0]!]) {
      expect(JSON.stringify(stored), 'what is stored names nobody').not.toContain(secret);
    }

    await logOutAndIn(page, alice);
    await showsBalance(page, '750.00');
    await pay(page, 150, bob);
    await says(page, alreadySent(150));
    await showsBalance(page, '750.00');
    expect(await balanceOf(bob)).toBe(150_00);
    expect(keys).toHaveLength(2);
    expect(keys[1], 'the same key').toBe(keys[0]);
    expect(await storedKeys(page)).toEqual([]);

    await pay(page, 150, bob);
    await says(page, `Sent 150.00 EGP to ${bob.email}`);
    expect(await balanceOf(bob), 'once more is a new payment').toBe(300_00);
    expect(keys[2]).not.toBe(keys[1]);
  });

  test('after opening an email link in a new tab', async ({ page, context, keys, alice, bob }) => {
    await addMoney(alice, 900);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 100, bob));
    expect(await balanceOf(bob), 'the server moved it').toBe(100_00);

    const second = await context.newPage();
    await second.goto(alice.link);
    await expect(heading(second, 'This link was already used')).toBeVisible();
    await logIn(second, alice);
    await pay(second, 100, bob);
    await says(second, alreadySent(100));
    expect(await balanceOf(bob)).toBe(100_00);
    expect(keys).toHaveLength(2);
    expect(keys[1], 'the same key from both tabs').toBe(keys[0]);

    await pay(second, 100, bob);
    await says(second, `Sent 100.00 EGP to ${bob.email}`);
    expect(await balanceOf(bob), 'once more is a new payment').toBe(200_00);
  });

  test('when adding money', async ({ page, alice }) => {
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 50));
    expect(await balanceOf(alice), 'the server moved it').toBe(50_00);
    await logOutAndIn(page, alice);
    await pay(page, 50);
    await says(page, alreadyAdded(50));
    expect(await balanceOf(alice)).toBe(50_00);
    await button(page, 'Dismiss').focus();
    await page.keyboard.press('Enter');
    await expect(toast(page)).toHaveCount(0);
    await expect(button(page, 'Send money'), 'closed with the keyboard, in the wallet').toBeFocused();
  });

  test('when the first try never arrived', async ({ page, alice, bob }) => {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await losing(page, 'the request', () => pay(page, 20, bob));
    expect(await balanceOf(bob)).toBe(0);
    await logOutAndIn(page, alice);
    await pay(page, 20, bob);
    await says(page, `Sent 20.00 EGP to ${bob.email}`);
    expect(await balanceOf(bob)).toBe(20_00);
  });

  test('when the first try is older than the transfers on the page', async ({ page, alice, bob }) => {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 30, bob));
    for (let i = 1; i <= 13; i++) await addMoney(alice, i);
    await logOutAndIn(page, alice);
    await showsBalance(page, '161.00');
    await expect(activity(page).locator('li')).toHaveCount(12);
    await expect(activity(page)).not.toContainText('−30.00');
    await pay(page, 30, bob);
    await says(page, alreadySent(30));
    await showsBalance(page, '161.00');
    expect(await balanceOf(bob)).toBe(30_00);
  });

  test('from two tabs at the same time', async ({ page, context, keys, alice, bob }) => {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await losing(page, 'the request', () => pay(page, 40, bob));
    const second = await context.newPage();
    await openWallet(second, alice);
    await fillIn(second, 40, bob);

    // Neither request goes on until both have left, so they reach the server together.
    let waiting = 0;
    let letGo = () => {};
    const bothLeft = new Promise<void>((resolve) => { letGo = resolve; });
    await context.route(PAYMENT, async (route) => {
      if (++waiting === 2) letGo();
      await bothLeft;
      await route.continue();
    });
    await Promise.all([submitButton(page).click(), submitButton(second).click()]);
    await expect(form(page)).toHaveCount(0);
    await expect(form(second)).toHaveCount(0);
    expect(keys).toHaveLength(3);
    expect(new Set(keys).size, 'one key for all three tries').toBe(1);
    expect(await balanceOf(bob)).toBe(40_00);
    expect(await balanceOf(alice)).toBe(60_00);
  });
});

test.describe('a repeat above the balance', () => {
  test('can be sent, says how to pay again, and then is stopped', async ({ page, keys, alice, bob }) => {
    await addMoney(alice, 900);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 700, bob));
    await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange'))); // Back from another tab: the wallet loads again.
    await showsBalance(page, '200.00');
    await expect(submitButton(page)).toHaveText('Send 700.00 EGP');

    await reload(page);
    await showsBalance(page, '200.00');
    await fillIn(page, 700, bob);
    await expect(submitButton(page)).toHaveText('Send 700.00 EGP');
    await expect(amountNote(page)).toHaveText('You have 200.00 EGP.');

    await page.evaluate(() => { window.regions = [...document.querySelectorAll('[role=status]')]; });
    await submitButton(page).click();
    await says(page, alreadySentAddFirst(700));
    expect(await balanceOf(bob)).toBe(700_00);
    expect(keys).toHaveLength(2);
    expect(keys[1], 'the same key').toBe(keys[0]);
    await expect(button(page, 'Send money')).toBeFocused();
    expect(await page.evaluate((text) => window.regions.some((r) => r.isConnected && r.textContent.includes(text)), alreadySentAddFirst(700)),
      'the message is in a status region that was there before it').toBe(true);
    await page.waitForTimeout(7000); // Other messages go after 6 seconds.
    await says(page, alreadySentAddFirst(700));

    await pay(page, 700, bob);
    await says(page, 'You have 200.00 EGP. Enter that or less.');
    await quiet(page);
    expect(keys, 'nothing more was sent').toHaveLength(2);
    await says(page, alreadySentAddFirst(700)); // Nothing replaced it.
    await button(page, 'Dismiss').focus();
    await page.keyboard.press('Enter');
    await expect(toast(page)).toHaveCount(0);
    await expect(field(page, 'To'), 'closed with the keyboard, in the form').toBeFocused();
  });

  test('that emptied the wallet can be sent, and nothing else can', async ({ page, keys, alice, bob }) => {
    await addMoney(alice, 50);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 50, bob));
    await reload(page);
    await showsBalance(page, '0.00');
    await expect(button(page, 'Send money')).toBeEnabled();
    await pay(page, 60, bob);
    await says(page, 'You have 0.00 EGP. Choose Cancel, then Add money.');
    await quiet(page);
    expect(keys, 'the new payment was not sent').toHaveLength(1);

    await pay(page, 50, bob);
    await says(page, alreadySentAddFirst(50));
    expect(await balanceOf(bob)).toBe(50_00);
    await expect(button(page, 'Send money')).toBeDisabled();
    await expect(button(page, 'Add money')).toBeFocused();
    await button(page, 'Dismiss').focus();
    await page.keyboard.press('Enter');
    await expect(toast(page)).toHaveCount(0);
    await expect(button(page, 'Add money'), 'closed with the keyboard, with "Send money" disabled').toBeFocused();
  });
});

test('a repeat says to send it once more as long as the balance covers it', async ({ page, alice, bob }) => {
  await addMoney(alice, 140);
  await openWallet(page, alice);
  await losing(page, 'the answer', () => pay(page, 70, bob));
  await reload(page);
  await showsBalance(page, '70.00');
  await pay(page, 70, bob);
  await says(page, alreadySent(70));
  expect(await balanceOf(bob)).toBe(70_00);
});

test.describe('a balance that is too low says how to add money, and both steps work', () => {
  const REFUSED = 'Your balance is too low for this transfer.';

  async function addMoneyInstead(page: Page) {
    await button(page, 'Cancel').click();
    await expect(button(page, 'Add money')).toBeVisible();
    await pay(page, 5);
    await says(page, 'Added 5.00 EGP');
  }

  test('at zero, before anything is sent', async ({ page, keys, alice, bob }) => {
    await addMoney(alice, 50);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 50, bob)); // Only a repeat makes "Send money" work at zero.
    await reload(page);
    await pay(page, 60, bob);
    await expect(amountNote(page)).toHaveText('You have 0.00 EGP. Choose Cancel, then Add money.');
    expect(keys).toHaveLength(1);
    await addMoneyInstead(page);
  });

  test('at zero, when the server refuses', async ({ page, keys, alice, bob }) => {
    await addMoney(alice, 50);
    await openWallet(page, alice);
    await losing(page, 'the request', () => pay(page, 50, bob));
    await sendMoney(alice, bob, 50);
    await reload(page);
    await showsBalance(page, '0.00');
    await pay(page, 50, bob);
    await expect(amountNote(page)).toHaveText(`${REFUSED} Choose Cancel, then Add money.`);
    expect(keys).toHaveLength(2);
    expect(await balanceOf(bob)).toBe(50_00);
    await addMoneyInstead(page);
  });

  test('above zero, when the server refuses', async ({ page, alice, bob }) => {
    await addMoney(alice, 200);
    await openWallet(page, alice);
    await sendMoney(alice, bob, 100); // The page still shows 200.00.
    await pay(page, 150, bob);
    await expect(amountNote(page)).toHaveText(`${REFUSED} Enter less, or choose Cancel, then Add money.`);
    expect(await balanceOf(bob)).toBe(100_00);
    await addMoneyInstead(page);
  });

  test('that became zero on the page while the payment was on its way', async ({ page, alice, bob }) => {
    await addMoney(alice, 200);
    await openWallet(page, alice);
    const end = await holdBack(page, PAYMENT);
    await pay(page, 150, bob);
    await expect(submitButton(page)).toHaveText('Sending');
    await sendMoney(alice, bob, 200);
    await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange'))); // Back from another tab: the wallet loads again.
    await showsBalance(page, '0.00');
    end('continue');
    await expect(amountNote(page)).toHaveText(`${REFUSED} Choose Cancel, then Add money.`);
  });
});

test.describe('the form checks the payment that is in it now', () => {
  const TOO_MUCH = 'You have 50.00 EGP. Enter that or less.';
  const REPEAT = 'You have 50.00 EGP.';

  /** The form holds a repeat of 150.00 to bob, which is above the balance. */
  async function repeatInForm(page: Page, alice: Person, bob: Person) {
    await page.addInitScript(() => {
      let hold = false;
      window.holdNextLookup = () => { hold = true; };
      const digest = SubtleCrypto.prototype.digest;
      SubtleCrypto.prototype.digest = async function (...args) {
        if (hold) {
          hold = false;
          await new Promise<void>((resolve) => { window.releaseLookup = resolve; });
          delete window.releaseLookup;
        }
        return digest.apply(this, args);
      };
    });
    await addMoney(alice, 200);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 150, bob));
    await reload(page);
    await fillIn(page, 150, bob);
    await expect(submitButton(page)).toHaveText('Send 150.00 EGP');
  }
  /** Does something that looks up a payment, and keeps that lookup waiting. */
  async function holdLookup(page: Page, action: () => Promise<void>) {
    await page.evaluate(() => window.holdNextLookup());
    await action();
    await page.waitForFunction(() => window.releaseLookup);
  }
  async function releaseLookup(page: Page) {
    await page.evaluate(() => window.releaseLookup!());
    await quiet(page);
  }

  test('when the wrong recipient is corrected', async ({ page, keys, alice, bob, carol }) => {
    await repeatInForm(page, alice, bob);
    await pay(page, 150, carol);
    await expect(amountNote(page)).toHaveText(TOO_MUCH);
    await quiet(page);
    expect(keys, 'nothing was sent to carol').toHaveLength(1);
    await field(page, 'To').fill(bob.email);
    await expect(amountNote(page)).toHaveText(REPEAT);
    await expect(submitButton(page)).toHaveText('Send 150.00 EGP');
    await field(page, 'To').fill(carol.email);
    await expect(amountNote(page)).toHaveText(TOO_MUCH);

    // A slow answer about text that has changed since is dropped.
    await holdLookup(page, () => field(page, 'To').fill(bob.email));
    await field(page, 'To').fill(`x${carol.email}`);
    await expect(amountNote(page)).toHaveText(TOO_MUCH);
    await releaseLookup(page);
    await expect(amountNote(page), 'a repeat changed to a new payment').toHaveText(TOO_MUCH);
    await holdLookup(page, () => field(page, 'To').fill(carol.email));
    await field(page, 'To').fill(bob.email);
    await expect(amountNote(page)).toHaveText(REPEAT);
    await releaseLookup(page);
    await expect(amountNote(page), 'a new payment changed to a repeat').toHaveText(REPEAT);
  });

  test('when the text changes while a submit looks up the payment', async ({ page, keys, alice, bob }) => {
    await repeatInForm(page, alice, bob);
    await holdLookup(page, () => submitButton(page).click());
    await field(page, 'Amount').fill('160');
    await releaseLookup(page);
    expect(keys, 'nothing was sent').toHaveLength(1);
    await expect(amountNote(page)).toHaveText(TOO_MUCH);
    await field(page, 'Amount').fill('150');
    await expect(submitButton(page)).toHaveText('Send 150.00 EGP');
  });

  test('when someone else logs in while a submit looks up the payment', async ({ page, keys, alice, bob, carol }) => {
    await repeatInForm(page, alice, bob);
    await holdLookup(page, () => submitButton(page).click());
    await logOutAndIn(page, carol);
    await releaseLookup(page);
    expect(keys, 'nothing was sent').toHaveLength(1);
  });

  test('when another tab has confirmed it meanwhile', async ({ page, context, keys, alice, bob }) => {
    await repeatInForm(page, alice, bob);
    const other = await context.newPage();
    await openWallet(other, alice);
    await pay(other, 150, bob);
    await says(other, alreadySentAddFirst(150));
    await submitButton(page).click();
    await expect(amountNote(page)).toHaveText(TOO_MUCH);
    await expect(submitButton(page)).toHaveText('Send money');
    await quiet(page);
    expect(keys, 'the first try and the other tab').toHaveLength(2);
    expect(await balanceOf(bob)).toBe(150_00);
  });
});

test.describe('a key that belongs to another transfer', () => {
  /** The browser holds the key of a payment of 30.00 for the payment of 20.00 in the form too. Returns the stored 30.00. */
  async function swapKeys(page: Page) {
    await losing(page, 'the request', () => submitButton(page).click());
    return page.evaluate(() => {
      const thirty = sessionStorage.getItem('thirty')!;
      for (const name of Object.keys(localStorage)) {
        if (name.startsWith('qirsh.') && name !== thirty) localStorage.setItem(name, localStorage.getItem(thirty)!);
      }
    });
  }
  async function thirtyIsLost(page: Page, alice: Person, bob: Person) {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await losing(page, 'the answer', () => pay(page, 30, bob));
    const [thirty] = await storedKeys(page);
    await page.evaluate((name) => sessionStorage.setItem('thirty', name), thirty![0]);
    await fillIn(page, 20, bob);
    return thirty!;
  }

  test('is dropped after the activity has loaded again', async ({ page, keys, alice, bob }) => {
    const thirty = await thirtyIsLost(page, alice, bob);
    await swapKeys(page);
    await expect(activity(page)).not.toContainText('−30.00');

    let load = () => {};
    const mayLoad = new Promise<void>((resolve) => { load = resolve; });
    await page.route(TRANSFER_LIST, async (route) => { await mayLoad; await route.continue(); });
    const loading = page.waitForRequest(TRANSFER_LIST);
    await submitButton(page).click();
    await loading;
    await quiet(page);
    await expect(submitButton(page), 'busy while the activity loads').toHaveText('Checking');
    await expect(page.getByText(KEY_REJECTED)).toHaveCount(0);
    load();
    await says(page, KEY_REJECTED);
    expect(await activity(page).innerText(), 'up to date when the message shows').toContain('−30.00');
    expect(await balanceOf(bob), 'nothing moved').toBe(30_00);
    expect(await storedKeys(page), 'the other key stays').toEqual([thirty]);

    await submitButton(page).click();
    await says(page, `Sent 20.00 EGP to ${bob.email}`);
    expect(keys.slice(0, -1), 'a new key').not.toContain(keys.at(-1));
    expect(await balanceOf(bob)).toBe(50_00);
  });

  test('is dropped although the activity does not load', async ({ page, alice, bob }) => {
    await thirtyIsLost(page, alice, bob);
    await swapKeys(page);
    await page.route(TRANSFER_LIST, (route) => route.abort());
    await submitButton(page).click();
    await says(page, KEY_REJECTED);
    await says(page, 'This may be out of date.');
    await expect(submitButton(page)).toHaveText('Send 20.00 EGP');
    await page.unroute(TRANSFER_LIST);
    await submitButton(page).click();
    await says(page, `Sent 20.00 EGP to ${bob.email}`);
    expect(await balanceOf(bob)).toBe(50_00);
  });
});

for (const kind of ['sending', 'adding'] as const) {
  test.describe(`a damaged key, ${kind}`, () => {
    const NAMED = `${kind === 'sending' ? 'Send' : 'Add'} 20.00 EGP`;
    /** The form holds a payment of 20.00 that never reached the server, and its key was changed since. */
    async function damagedInForm(page: Page, alice: Person, to?: Person) {
      await addMoney(alice, 100);
      await openWallet(page, alice);
      await losing(page, 'the request', () => pay(page, 20, to));
      await damageKeys(page);
    }
    async function triesAgain(page: Page, keys: string[], alice: Person, bob: Person) {
      await submitButton(page).click();
      await says(page, kind === 'sending' ? `Sent 20.00 EGP to ${bob.email}` : 'Added 20.00 EGP');
      expect(keys, 'one new payment').toHaveLength(2);
      expect(keys[1], 'with a new key').not.toBe(keys[0]);
      expect(await balanceOf(bob), 'it moved once').toBe(kind === 'sending' ? 20_00 : 0);
      expect(await balanceOf(alice), 'it moved once').toBe(kind === 'sending' ? 80_00 : 121_00);
    }

    test('sends nothing, and says so once the activity has loaded again', async ({ page, keys, alice, bob }) => {
      await damagedInForm(page, alice, kind === 'sending' ? bob : undefined);
      if (kind === 'adding') await addMoney(alice, 1); // The page doesn't know about it yet.
      const end = await holdBack(page, TRANSFER_LIST);
      await submitButton(page).click();
      await expect(submitButton(page)).toHaveText('Checking');
      await submitButton(page).click({ force: true });
      await submitButton(page).press('Enter');
      await field(page, 'Amount').press('Enter');
      await quiet(page);
      await expect(submitButton(page)).toHaveText('Checking');
      await expect(page.getByText(KEY_REJECTED)).toHaveCount(0);
      end('continue');
      await says(page, KEY_REJECTED);
      if (kind === 'adding') expect(await activity(page).innerText(), 'up to date when the message shows').toContain('+1.00');
      await expect(submitButton(page)).toHaveText(NAMED);
      expect(keys, 'only the first try has left').toHaveLength(1);
      expect(await storedKeys(page)).toEqual([]);
      await triesAgain(page, keys, alice, bob);
    });

    test('sends nothing, and says so although the activity does not load', async ({ page, keys, alice, bob }) => {
      await damagedInForm(page, alice, kind === 'sending' ? bob : undefined);
      if (kind === 'adding') await addMoney(alice, 1);
      const end = await holdBack(page, TRANSFER_LIST);
      await submitButton(page).click();
      await expect(submitButton(page)).toHaveText('Checking');
      end('abort');
      await says(page, KEY_REJECTED);
      await says(page, 'This may be out of date.');
      await expect(submitButton(page)).toHaveText(NAMED);
      expect(keys, 'only the first try has left').toHaveLength(1);
      await page.unroute(TRANSFER_LIST);
      await triesAgain(page, keys, alice, bob);
    });
  });
}

test.describe('when the browser fails to store data', () => {
  for (const kind of ['sending', 'adding'] as const) {
    test(`nothing is sent if the key can't be saved, ${kind}`, async ({ page, keys, alice, bob }) => {
      await addMoney(alice, 100);
      await openWallet(page, alice);
      await blockSaving(page);
      await pay(page, 40, kind === 'sending' ? bob : undefined);
      await says(page, kind === 'sending'
        ? "Your browser couldn't save this payment, so we didn't send it. Allow Qirsh to store data, then try again."
        : "Your browser couldn't save this, so we didn't add the money. Allow Qirsh to store data, then try again.");
      await quiet(page);
      expect(keys).toEqual([]);
      expect(await balanceOf(alice)).toBe(100_00);
      expect(await balanceOf(bob)).toBe(0);
    });
  }

  test("a confirmed payment shows as sent although its key can't be deleted", async ({ page, alice, bob }) => {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await page.evaluate(() => {
      window.removeItem = Storage.prototype.removeItem;
      Storage.prototype.removeItem = () => { throw new DOMException('denied', 'SecurityError'); };
    });
    await pay(page, 5, bob);
    await says(page, `Sent 5.00 EGP to ${bob.email}`);
    await page.evaluate(() => { Storage.prototype.removeItem = window.removeItem; });
    await expect(activity(page)).toContainText('−5.00');
    await pay(page, 5, bob);
    await says(page, alreadySent(5));
    expect(await balanceOf(bob)).toBe(5_00);
  });

  test('logging out keeps the keys and deletes what an older version stored', async ({ page, alice }) => {
    await openWallet(page, alice);
    await losing(page, 'the request', () => pay(page, 1));
    await page.evaluate(() => sessionStorage.setItem('qirsh.unconfirmed', '{"send bob@example.com 15000":"a key"}'));
    const before = await storedKeys(page);
    expect(before).toHaveLength(1);
    await button(page, 'Log out').click();
    await expect(heading(page, 'Open your wallet')).toBeVisible();
    expect(await page.evaluate(() => Object.keys(sessionStorage))).toEqual([]);
    expect(await storedKeys(page)).toEqual(before);
  });
});

test.describe('focus', () => {
  test('goes to a button that works after the form closes, however late React renders', async ({ page, alice, bob }) => {
    // The browser then always draws a frame before React renders. React schedules its renders with a MessageChannel.
    await page.addInitScript(() => {
      window.renderLate = 0;
      const post = MessagePort.prototype.postMessage;
      MessagePort.prototype.postMessage = function (...args: unknown[]) {
        const send = () => Reflect.apply(post, this, args);
        if (window.renderLate) setTimeout(send, window.renderLate);
        else send();
      };
    });
    await addMoney(alice, 45);
    await openWallet(page, alice);
    await page.evaluate(() => { window.renderLate = 100; });
    const focusAfter = async (what: string, action: () => Promise<void>, expected: string) => {
      await action();
      await expect(form(page)).toHaveCount(0);
      await expect(button(page, expected), `after ${what}`).toBeFocused();
    };
    await focusAfter('sending the whole balance', () => pay(page, 45, bob), 'Add money');
    await expect(button(page, 'Send money')).toBeDisabled();
    await focusAfter('adding', () => pay(page, 50), 'Add money');
    await focusAfter('sending', () => pay(page, 10, bob), 'Send money');
    await focusAfter('Cancel in "Send money"', async () => {
      await fillIn(page, 1, bob);
      await button(page, 'Cancel').click();
    }, 'Send money');
    await focusAfter('Cancel in "Add money"', async () => {
      await fillIn(page, 1);
      await button(page, 'Cancel').click();
    }, 'Add money');
  });

  test('stays in the form when a message goes', async ({ page, alice }) => {
    await openWallet(page, alice);
    /** Pays, then types another payment while the message about the first one shows. */
    const typeUnderAMessage = async () => {
      await pay(page, 1);
      await says(page, 'Added 1.00 EGP');
      await fillIn(page, 2);
    };
    await typeUnderAMessage();
    await button(page, 'Dismiss').click();
    await expect(toast(page)).toHaveCount(0);
    await expect(field(page, 'Amount'), 'closed with the mouse').toBeFocused();
    await button(page, 'Cancel').click();
    await typeUnderAMessage();
    await expect(toast(page), 'it goes by itself after 6 seconds').toHaveCount(0);
    await expect(field(page, 'Amount'), 'gone by itself').toBeFocused();
  });

  test('goes to a button when a message goes while "Dismiss" has it', async ({ page, alice }) => {
    await openWallet(page, alice);
    await pay(page, 1);
    await says(page, 'Added 1.00 EGP');
    await button(page, 'Dismiss').focus();
    await expect(toast(page), 'it goes by itself after 6 seconds').toHaveCount(0);
    await expect(button(page, 'Send money')).toBeFocused();
  });
});

// Checks the check: this passes only if the test fails.
test.fail('expected to fail: an uncaught error in the page, although nothing else goes wrong', async ({ page }) => {
  await page.goto('/');
  const thrown = page.context().waitForEvent('weberror');
  await page.evaluate(() => { setTimeout(() => { throw new Error('on purpose'); }); });
  await thrown;
});
