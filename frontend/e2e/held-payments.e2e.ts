/** Unusual payments: they wait, and an admin releases or declines them. Runs in all three browsers. */
import type { Page } from '@playwright/test';
import {
  activity, addMoney, balanceOf, button, expect, fillIn, form, heading, inWallet, logIn, losing, openWallet, pay, quiet, reload,
  says, sendMoney, setRole, showsBalance, storedKeys, submitButton, test, toast, type Person,
} from './support';
import { sql } from './stack';

const DECISION = /\/api\/admin\/held-transfers\/\d+\/(release|decline)$/;
const LIST = /\/api\/admin\/held-transfers\?/;

const held = (page: Page) => page.locator('.held');
const waiting = (page: Page) => page.locator('.held-transfers');
const rows = (page: Page) => waiting(page).locator('li');
const isWaiting = (pounds: string, to: Person) =>
  `${pounds} EGP to ${to.email} is waiting for a check. It hasn't left your wallet, so don't send it again.`;

/** The button that opens the question. A screen reader hears which payment it is about. */
const opener = (page: Page, decision: 'Release' | 'Decline', pounds: string, from: Person, to: Person) =>
  button(page, `${decision} ${pounds} EGP from ${from.email} to ${to.email}`);

async function openAdminPage(page: Page, admin: Person) {
  await openWallet(page, admin);
  await button(page, 'Admin').click();
  await expect(heading(page, 'Admin')).toBeVisible();
}

function countDecisions(page: Page): string[] {
  const asked: string[] = [];
  page.on('request', (request) => { if (DECISION.test(request.url())) asked.push(request.url()); });
  return asked;
}

/** The admins' list is about everyone, so nothing from another test may be in it. */
test.beforeEach(() => sql('delete from held_transfers'));
test.afterEach(() => sql('delete from held_transfers'));

test('the sender cancels a held payment', async ({ page, alice, bob }) => {
  await addMoney(alice, 9000);
  await openWallet(page, alice);
  await pay(page, 6000, bob);
  await expect(page.locator('.held .status')).toHaveText('Waiting for a check');
  const cancel = page.getByRole('button', { name: `Cancel payment of 6,000.00 EGP to ${bob.email}` });
  await page.route(/\/cancel$/, (route) => route.abort());
  await cancel.click();
  await says(page, "We didn't hear back. Try again.");
  await page.unroute(/\/cancel$/);
  await cancel.click();
  await says(page, `Cancelled. 6,000.00 EGP to ${bob.email} won't be sent.`);
  await expect(page.locator('.held')).toHaveCount(0);
  await expect(page.locator('h1')).toBeFocused();
  await showsBalance(page, '9,000.00');

  await pay(page, 6000, bob);
  await expect(page.locator('.held .status')).toHaveText('Waiting for a check');
  await sql(`update held_transfers set status = 'EXPIRED', decided_at = now() where amount = 600000 and status = 'HELD'
    and from_wallet_id = (select w.id from wallets w join users u on u.id = w.user_id where u.email = '${alice.email}')`);
  await cancel.click();
  await says(page, 'This payment had already ended. No money moved.');
  await says(page, 'Not sent: nobody checked it within 7 days');
  await expect(cancel).toHaveCount(0);
});

test('one payment is released and one declined, and everyone sees what they should', async ({ page, otherContext, admin, alice, bob }) => {
  await addMoney(alice, 20_000);
  await openWallet(page, alice);
  await expect(held(page), 'hidden while there are none').toHaveCount(0);
  await pay(page, 6000, bob);
  await expect(toast(page)).toHaveText(isWaiting('6,000.00', bob));
  await expect(form(page)).toHaveCount(0);
  await expect(button(page, 'Send money')).toBeFocused();
  await pay(page, 7000, bob);
  await expect(toast(page)).toHaveText(isWaiting('7,000.00', bob));
  await showsBalance(page, '20,000.00');
  await expect(held(page).getByRole('heading')).toHaveText('Held payments');
  await expect(held(page).locator('li')).toHaveCount(2);
  await expect(held(page).locator('li').nth(1)).toContainText(`To ${bob.email}6,000.00Waiting for a check`);
  await expect(activity(page).locator('li')).toHaveCount(1);
  expect(await storedKeys(page), 'nothing is unconfirmed').toEqual([]);
  await page.waitForTimeout(6500);
  await expect(toast(page), 'it stays').toBeVisible();

  const theirs = await otherContext.newPage();
  await openWallet(theirs, bob);
  await showsBalance(theirs, '0.00');
  await expect(held(theirs)).toHaveCount(0);
  await expect(theirs.locator('main')).not.toContainText(alice.email);

  const office = await otherContext.newPage(); // each tab has its own login
  await openAdminPage(office, admin);
  await expect(rows(office)).toHaveCount(2);
  await expect(rows(office).nth(0)).toContainText(`${alice.email} to ${bob.email}6,000.00 EGPLarge amount to someone new`);
  await opener(office, 'Release', '6,000.00', alice, bob).click();
  const question = office.getByRole('group', { name: `Send 6,000.00 EGP from ${alice.email} to ${bob.email}?` });
  await expect(question.getByRole('button')).toHaveText(['Release 6,000.00 EGP', 'Cancel']);
  await button(office, 'Release 6,000.00 EGP').click();
  await expect(toast(office)).toHaveText(`Released. 6,000.00 EGP went to ${bob.email}.`);
  await expect(rows(office)).toHaveCount(1);
  expect([await balanceOf(alice), await balanceOf(bob)]).toEqual([14_000_00, 6_000_00]);

  await opener(office, 'Decline', '7,000.00', alice, bob).click();
  const second = office.getByRole('group', { name: `Decline this payment? ${alice.email} will see that it wasn't sent.` });
  await expect(second.getByRole('button')).toHaveText(['Decline payment', 'Cancel']);
  await button(office, 'Decline payment').click();
  await expect(toast(office)).toHaveText('Declined. No money moved.');
  await expect(waiting(office)).toContainText('Nothing is waiting.');
  expect([await balanceOf(alice), await balanceOf(bob)]).toEqual([14_000_00, 6_000_00]);

  await reload(page);
  await showsBalance(page, '14,000.00');
  await expect(held(page).locator('li')).toHaveCount(1);
  await expect(held(page)).toContainText('7,000.00Not sent: declined after a check');
  await expect(activity(page).locator('li').first()).toContainText(`To ${bob.email}−6,000.00`);
  await expect(page.locator('body')).not.toContainText(admin.email);
  await reload(theirs);
  await showsBalance(theirs, '6,000.00');
  await expect(activity(theirs).locator('li')).toHaveText([new RegExp(`From ${alice.email}\\+6,000.00`)]);
  await expect(held(theirs)).toHaveCount(0);
});

test('a sixth payment is refused in the form, and goes through once one is decided', async ({ page, keys, admin, alice, bob }) => {
  await addMoney(alice, 60_000);
  for (let i = 0; i < 5; i++) await sendMoney(alice, bob, 6000);
  await openWallet(page, alice);
  await expect(held(page).locator('li')).toHaveCount(5);
  await pay(page, 7000, bob);
  await says(page, 'You already have 5 payments waiting for a check. Try again when one has been decided.');
  await expect(form(page), 'what was typed is still there').toBeVisible();
  await expect(toast(page)).toHaveCount(0);
  await expect(held(page).locator('li')).toHaveCount(5);

  await sql(`update held_transfers set status = 'DECLINED', decided_at = now(),
    decided_by_user_id = (select id from users where email = '${admin.email}') where id = (select min(id) from held_transfers)`);
  await submitButton(page).click();
  await expect(toast(page)).toHaveText(isWaiting('7,000.00', bob));
  expect(keys[1], 'the same key, as after every refusal').toBe(keys[0]);
  expect(await storedKeys(page), 'nothing is unconfirmed').toEqual([]);
});

test('a payment whose answer got lost is held once, and trying again says what became of it', async ({ page, keys, admin, alice, bob }) => {
  await addMoney(alice, 10_000);
  await openWallet(page, alice);
  await losing(page, 'the answer', () => pay(page, 9000, bob));
  await submitButton(page).click();
  await expect(toast(page)).toHaveText(isWaiting('9,000.00', bob));
  expect(await sql('select count(*) from held_transfers')).toBe('1');

  await losing(page, 'the request', () => pay(page, 8000, bob));
  await submitButton(page).click();
  await expect(toast(page)).toHaveText(isWaiting('8,000.00', bob));
  expect(keys[3], 'the same key').toBe(keys[2]);

  await losing(page, 'the answer', () => pay(page, 9000, bob));
  await sql(`update held_transfers set status = 'DECLINED', decided_at = now(),
    decided_by_user_id = (select id from users where email = '${admin.email}')`);
  await submitButton(page).click();
  await expect(toast(page)).toHaveText(
    `9,000.00 EGP to ${bob.email} wasn't sent. It was declined after a check, and no money moved.`);
  expect(await storedKeys(page), 'the next one is a new payment').toEqual([]);
  await expect(held(page).locator('li')).toHaveCount(3);
  await showsBalance(page, '10,000.00');
  expect(await balanceOf(bob)).toBe(0);
});

test('trying again after the answer got lost moves the money once', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 20_000);
  await sendMoney(alice, bob, 6000);
  await sendMoney(alice, bob, 6100);
  await openAdminPage(page, admin);
  await page.route(DECISION, async (route) => {
    await route.fetch();
    await route.abort();
  });
  await opener(page, 'Release', '6,000.00', alice, bob).click();
  await button(page, 'Release 6,000.00 EGP').click();
  await expect(rows(page).nth(0).locator('.refusal')).toHaveText("We didn't hear back. Try again: it can't be decided twice.");
  expect(await balanceOf(bob), 'the server moved it').toBe(6_000_00);
  await page.unroute(DECISION);
  await button(page, 'Release 6,000.00 EGP').focus();
  await page.keyboard.press('Enter');
  const said = rows(page).nth(0).locator('.refusal');
  await expect(said).toHaveText('Someone already decided about this payment, so nothing more was done.');
  await expect(said.locator('p'), "the focus isn't lost").toBeFocused();
  await quiet(page);
  await expect(rows(page), 'the list was loaded again, and the row stays to say why').toHaveCount(2);
  await expect(rows(page).nth(0).getByRole('button')).toHaveCount(0);
  await expect(opener(page, 'Release', '6,100.00', alice, bob)).toBeVisible();
  expect([await balanceOf(alice), await balanceOf(bob)]).toEqual([14_000_00, 6_000_00]);
});

test('a refused release says why, and the payment still waits', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 6000);
  await sendMoney(alice, bob, 6000);
  await sendMoney(alice, bob, 1);
  await openAdminPage(page, admin);
  await opener(page, 'Release', '6,000.00', alice, bob).click();
  await button(page, 'Release 6,000.00 EGP').click();
  await expect(rows(page).locator('.refusal')).toHaveText(
    `${alice.email} doesn't have enough money now, so nothing was moved. It's still waiting.`);
  await button(page, 'Cancel').click();
  await expect(rows(page).locator('.refusal')).toHaveText('');
  await opener(page, 'Decline', '6,000.00', alice, bob).click();
  await button(page, 'Decline payment').click();
  await says(page, 'Nothing is waiting.');
  expect(await balanceOf(bob)).toBe(1_00);
});

test("the admin's own payments can't be decided", async ({ page, admin, alice, bob }) => {
  await setRole(admin, 'USER'); // so the token from before works
  await addMoney(admin, 6000);
  await sendMoney(admin, bob, 6000);
  await addMoney(alice, 14_000);
  await sendMoney(alice, admin, 6000);
  await sendMoney(alice, bob, 6000);
  await setRole(admin, 'ADMIN');
  await openAdminPage(page, admin);
  for (const i of [0, 1]) {
    await expect(rows(page).nth(i)).toContainText('Yours');
    await expect(rows(page).nth(i).getByRole('button')).toHaveCount(0);
  }
  await expect(rows(page).nth(2).getByRole('button')).toHaveCount(2);
});

test('an answer that comes after the admin left the page is still heard', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 6000);
  await sendMoney(alice, bob, 6000);
  await openAdminPage(page, admin);
  let answer = () => {};
  const late = new Promise<void>((resolve) => { answer = resolve; });
  await page.route(DECISION, async (route) => { await late; await route.abort(); });
  await opener(page, 'Release', '6,000.00', alice, bob).click();
  await button(page, 'Release 6,000.00 EGP').click();
  await expect(button(page, 'Releasing')).toBeVisible();
  await button(page, 'Your wallet').click();
  await inWallet(page);
  answer();
  await expect(toast(page)).toHaveText(
    `6,000.00 EGP from ${alice.email} to ${bob.email}: We didn't hear back. Try again: it can't be decided twice.`);
});

test('a long list: none is skipped after a decision, and what fails can be tried again', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 6000);
  await sendMoney(alice, bob, 6000);
  await sql(`insert into held_transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, new_recipient, daily_total)
    select from_wallet_id, to_wallet_id, amount + n * 100, gen_random_uuid(), true, n % 2 = 0
    from held_transfers, generate_series(1, 24) n order by n`);
  await openWallet(page, admin);
  await page.route(LIST, (route) => route.abort());
  await button(page, 'Admin').click();
  await says(page, "The held payments didn't load.");
  await page.unroute(LIST);
  await waiting(page).getByRole('button', { name: 'Try again' }).focus();
  await page.keyboard.press('Enter');
  await expect(rows(page)).toHaveCount(20);
  await expect(page.getByRole('heading', { name: 'Waiting for a check' }), 'the focus stays near').toBeFocused();

  // The first of the second page is now the last of the first.
  await opener(page, 'Decline', '6,000.00', alice, bob).click();
  await button(page, 'Decline payment').click();
  await expect(rows(page)).toHaveCount(19);
  await page.route(LIST, (route) => route.abort());
  await button(page, 'Show more').click();
  await says(page, "More payments didn't load.");
  await page.unroute(LIST);
  await waiting(page).getByRole('button', { name: 'Try again' }).focus();
  await page.keyboard.press('Enter');
  await expect(rows(page)).toHaveCount(20);
  await button(page, 'Show more').focus();
  await page.keyboard.press('Enter');
  await expect(rows(page)).toHaveCount(24);
  await expect(rows(page).nth(20), 'the first one it brought').toBeFocused();
  expect(await rows(page).locator('.amount').allInnerTexts())
    .toEqual(Array.from({ length: 24 }, (_, i) => `6,0${String(i + 1).padStart(2, '0')}.00 EGP`));
  await expect(button(page, 'Show more')).toHaveCount(0);
});

test('with only the keyboard', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 20_000);
  for (const pounds of [6000, 6100]) await sendMoney(alice, bob, pounds);
  const asked = countDecisions(page);
  await openAdminPage(page, admin);
  for (const [decision, question] of [['Release', 'Send 6,000.00 EGP from'], ['Decline', 'Decline this payment?']] as const) {
    await opener(page, decision, '6,000.00', alice, bob).focus();
    await page.keyboard.press('Enter');
    await expect(page.getByText(question)).toBeFocused();
    await button(page, 'Cancel').focus();
    await page.keyboard.press('Enter');
    await expect(opener(page, decision, '6,000.00', alice, bob), 'after "Cancel"').toBeFocused();
  }
  expect(asked).toEqual([]);

  await opener(page, 'Release', '6,000.00', alice, bob).focus();
  await page.keyboard.press('Enter');
  await page.keyboard.press('Tab');
  await page.keyboard.press('Enter');
  await expect(rows(page)).toHaveCount(1);
  await expect(rows(page), 'the next payment').toBeFocused();
  await opener(page, 'Decline', '6,100.00', alice, bob).focus();
  await page.keyboard.press('Enter');
  await page.keyboard.press('Tab');
  await page.keyboard.press('Enter');
  await says(page, 'Nothing is waiting.');
  await expect(page.getByRole('heading', { name: 'Waiting for a check' })).toBeFocused();
  expect(asked).toHaveLength(2);
});

for (const key of ['Enter', 'Space'] as const) {
  test(`${key} held since the question opened decides nothing, and nor does a double click`, async ({ page, admin, alice, bob }) => {
    await addMoney(alice, 6000);
    await sendMoney(alice, bob, 6000);
    const asked = countDecisions(page);
    await openAdminPage(page, admin);
    for (const [decision, confirm] of [['Release', 'Release 6,000.00 EGP'], ['Decline', 'Decline payment']] as const) {
      const opens = opener(page, decision, '6,000.00', alice, bob);
      await opens.focus();
      if (key === 'Space') await page.keyboard.press('Enter'); // Space presses a button when it's let go.
      for (let i = 0; i < 5; i++) await page.keyboard.down(key);
      await button(page, confirm).focus(); // the worst case: the key is still down here
      for (let i = 0; i < 5; i++) await page.keyboard.down(key);
      await page.keyboard.up(key);
      await quiet(page);
      expect(asked).toEqual([]);
      await button(page, 'Cancel').click();

      await opens.dblclick();
      await quiet(page);
      expect(asked).toEqual([]);
      if (decision === 'Release') await button(page, 'Cancel').click();
    }
    await button(page, 'Decline payment').focus();
    await page.keyboard.press(key);
    await says(page, 'Nothing is waiting.');
    expect(asked, 'pressed again').toHaveLength(1);
    expect(await balanceOf(bob)).toBe(0);
  });
}

test('the wallet opens again after a held payment, also for someone else', async ({ page, alice, bob }) => {
  await addMoney(alice, 6000);
  await openWallet(page, alice);
  await fillIn(page, 6000, bob);
  await submitButton(page).click();
  await expect(held(page)).toBeVisible();
  await button(page, 'Log out').click();
  await expect(toast(page), 'the message is gone with the login').toHaveCount(0);
  await logIn(page, bob);
  await expect(held(page)).toHaveCount(0);
});
