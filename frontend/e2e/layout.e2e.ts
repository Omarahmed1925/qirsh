/** The wallet's messages and forms: nothing sticks out or is covered, and screen readers get the message. */
import type { Page } from '@playwright/test';
import { fitsEverywhere, resetLook, setLook } from './looks';
import {
  KEY_REJECTED, TRANSFER_LIST, addMoney, alreadyAdded, alreadySentAddFirst, amountNote, blockSaving, button, damageKeys,
  expect, fillIn, findTransfers, form, holdBack, logOutAndIn, losing, openWallet, pay, reload, reverseButton, row, says, sendMoney,
  submitButton, test, toast, type Person,
} from './support';
import { sql } from './stack';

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
  await says(page, alreadySentAddFirst(700));
  await expect(toast(page)).toBeInViewport({ ratio: 1 });
  const { nodes } = await (await context.newCDPSession(page)).send('Accessibility.getFullAXTree');
  const regions = nodes.filter((node) => node.role?.value === 'status');
  expect(regions.length).toBeGreaterThan(0);
  for (const region of regions) {
    expect(region.properties, 'a polite live region').toContainEqual(
      expect.objectContaining({ name: 'live', value: expect.objectContaining({ value: 'polite' }) }));
  }
  expect(nodes.filter((node) => node.role?.value === 'StaticText').map((node) => node.name?.value)).toContain(alreadySentAddFirst(700));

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
  await says(page, 'You have 0.00 EGP. Choose Cancel, then Add money.');
  await fitsEverywhere(page, form(page));
});

test('a payment the server refuses for the balance', async ({ page, alice, bob }) => {
  await addMoney(alice, 200);
  await openWallet(page, alice);
  await sendMoney(alice, bob, 100);
  await pay(page, 150, bob);
  await expect(amountNote(page)).toContainText('Enter less, or choose Cancel, then Add money.');
  await fitsEverywhere(page, form(page));
});

for (const kind of ['sending', 'adding'] as const) {
  test(`the button while the activity loads, ${kind}`, async ({ page, alice, bob }) => {
    await addMoney(alice, 100);
    await openWallet(page, alice);
    await losing(page, 'the request', () => pay(page, 20, kind === 'sending' ? bob : undefined));
    await damageKeys(page);
    const end = await holdBack(page, TRANSFER_LIST);
    await submitButton(page).click();
    await expect(submitButton(page)).toHaveText('Checking');
    await fitsEverywhere(page, form(page));
    await expect(submitButton(page)).toHaveText('Checking');
    end('continue');
    await says(page, KEY_REJECTED);
  });
}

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

  test('a held payment moves nothing on the card', async ({ page, alice, bob }) => {
    await addMoney(alice, 9000);
    await openWallet(page, alice);
    await button(page, 'Show latest entries').click();
    await pay(page, 6000, bob);
    await says(page, 'is waiting for a check');
    await expect(button(page, 'Show the front'), 'a payment that moves money turns the card to its front').toBeVisible();
    await pay(page, 5, bob);
    await says(page, `Sent 5.00 EGP to ${bob.email}`);
    await expect(button(page, 'Show latest entries')).toBeVisible();
  });

  test('the card can be turned back on the admin page, before the wallet has loaded', async ({ page, admin }) => {
    await openWallet(page, admin);
    await page.route('**/api/wallets/me', () => {}); // never answered
    await page.reload();
    await button(page, 'Show latest entries').click();
    await button(page, 'Admin').click();
    await expect(page.getByRole('heading', { level: 1, name: 'Admin' })).toBeVisible();
    await button(page, 'Show the front').focus();
    await page.keyboard.press('Enter');
    await expect(button(page, 'Show the front')).toHaveCount(0);
    await expect(button(page, 'Show latest entries'), 'its back would say "Nothing yet"').toHaveCount(0);
    await expect(page.getByRole('heading', { level: 1, name: 'Admin' }), "the focus isn't lost").toBeFocused();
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

test('the admin page', async ({ page, admin, alice, bob, carol }) => {
  await addMoney(alice, 1000);
  const spent = await sendMoney(alice, bob, 75);
  await sendMoney(bob, carol, 1);
  const payment = await sendMoney(alice, carol, 150);
  await openWallet(page, admin);
  await fitsEverywhere(page, page.locator('header'));
  await button(page, 'Admin').click();
  await fitsEverywhere(page, page.locator('header'));
  await findTransfers(page, alice.email);
  await reverseButton(page, spent).click();
  await button(page, 'Reverse 75.00 EGP').click();
  await expect(row(page, spent)).toContainText("doesn't have enough money left");
  await fitsEverywhere(page, row(page, spent));

  await reverseButton(page, payment).click();
  await fitsEverywhere(page, row(page, payment));
  await button(page, 'Reverse 150.00 EGP').click();
  await expect(row(page, payment)).toContainText('Reversed by #');
  await fitsEverywhere(page, row(page, payment));
  await fitsEverywhere(page, page.locator('.transfers li').first());

  for (let i = 1; i <= 20; i++) await addMoney(alice, i);
  await findTransfers(page, alice.email);
  await page.route(/\/api\/admin\/transfers\?.*page=1/, (route) => route.abort());
  await button(page, 'Show older').click();
  await says(page, "Older transfers didn't load.");
  await fitsEverywhere(page, page.locator('.older'));

  await findTransfers(page, 'nobody@example.com');
  await says(page, 'No transfers for this email.');
  await fitsEverywhere(page, page.locator('.transfers .empty'));
});

test('held payments in the wallet', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 9000);
  await openWallet(page, alice);
  await pay(page, 6000, bob);
  await says(page, 'is waiting for a check');
  await fitsEverywhere(page, toast(page));
  await coversNothing(page, 100);
  await coversNothing(page, 200);
  await sendMoney(alice, bob, 7000);
  await sql(`update held_transfers set status = 'DECLINED', decided_at = now(),
    decided_by_user_id = (select id from users where email = '${admin.email}') where amount = 600000`);
  await reload(page);
  await says(page, 'Not sent: declined after a check');
  await fitsEverywhere(page, page.locator('.held'));
  for (let i = 0; i < 4; i++) await sendMoney(alice, bob, 6000);
  await pay(page, 6000, bob);
  await says(page, 'You already have 5 payments waiting for a check.');
  await fitsEverywhere(page, form(page));
});

test('held payments on the admin page', async ({ page, admin, alice, bob }) => {
  await sql('delete from held_transfers');
  await addMoney(alice, 21_000);
  await openWallet(page, admin);
  await button(page, 'Admin').click();
  const section = page.locator('.held-transfers');
  await says(page, 'Nothing is waiting.');
  await fitsEverywhere(page, section);
  await sendMoney(alice, bob, 20_001);
  await button(page, 'Your wallet').click();
  await button(page, 'Admin').click();
  await expect(section).toContainText('Large amount to someone newLarge total in 24 hours');
  await fitsEverywhere(page, section);
  await section.getByRole('button', { name: /^Decline / }).click();
  await fitsEverywhere(page, section);
  await button(page, 'Cancel').click();
  await section.getByRole('button', { name: /^Release / }).click();
  await fitsEverywhere(page, section);
  await sendMoney(alice, bob, 1000);
  await button(page, 'Release 20,001.00 EGP').click();
  await says(page, "It's still waiting.");
  await fitsEverywhere(page, section);
  const end = await holdBack(page, /\/decline$/);
  await button(page, 'Cancel').click();
  await section.getByRole('button', { name: /^Decline / }).click();
  await button(page, 'Decline payment').click();
  await expect(button(page, 'Declining')).toBeVisible();
  await fitsEverywhere(page, section);
  end('continue');
  await says(page, 'Nothing is waiting.');
});

test("a wallet on the admin page, and its owner's page while it's frozen", async ({ page, admin, alice }) => {
  const wallet = page.locator('.wallet');
  const submit = wallet.locator('form button[type=submit]');
  await openWallet(page, admin);
  await button(page, 'Admin').click();
  await fitsEverywhere(page, page.locator('.wallets'));
  await page.getByLabel("Owner's email").fill('nobody@example.com');
  await button(page, 'Find wallet').click();
  await says(page, 'Nobody has an account with this email.');
  await fitsEverywhere(page, page.locator('.wallets'));
  await page.getByLabel("Owner's email").fill(alice.email);
  await button(page, 'Find wallet').click();
  await button(page, 'Freeze wallet').click();
  await submit.click();
  await says(page, 'Enter a reason.');
  await fitsEverywhere(page, submit);

  await page.getByLabel('Reason').fill('x'.repeat(500));
  await page.route(/\/freeze$/, async (route) => { await route.fetch(); await route.abort(); });
  await submit.click();
  await says(page, 'Check the wallet before you try again.');
  await fitsEverywhere(page, submit);
  await submit.click();
  await expect(wallet.locator('.state')).toHaveText('Frozen');
  await fitsEverywhere(page, wallet.locator('.state'));
  await fitsEverywhere(page, wallet.locator('.reason'));

  await logOutAndIn(page, alice);
  await says(page, 'Your wallet is frozen.');
  await fitsEverywhere(page, page.locator('main .banner'));
});
