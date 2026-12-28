/** Asking for money, and paying what someone asks for. */
import type { Page } from '@playwright/test';
import {
  addMoney, balanceOf, button, emailsTo, expect, field, logOutAndIn, losing, openPage, openWallet, pageLink, says, test, toast, type Person,
} from './support';

const toPay = (page: Page) => page.getByRole('region', { name: 'To pay' });
const asked = (page: Page) => page.getByRole('region', { name: 'You asked for' });

async function ask(page: Page, person: Person, pounds: number, note = '') {
  await openPage(page, 'Requests');
  await button(page, 'Ask for money').click();
  await field(page, 'From').fill(person.email);
  await field(page, 'Amount').fill(String(pounds));
  await field(page, 'Note').fill(note);
  await page.locator('.money-form button[type=submit]').click();
  await expect(asked(page)).toContainText(person.email);
}

test('someone asks, the other pays, and both see it', async ({ page, alice, bob }) => {
  await addMoney(bob, 100);
  await openWallet(page, alice);
  await ask(page, bob, 60, 'عشاء 🍲');
  await says(page, `Asked ${bob.email} for 60.00 EGP`);
  await expect(asked(page)).toContainText('Waiting for them');
  await expect(button(page, 'Ask for money')).toBeFocused();
  await expect.poll(async () => (await emailsTo(bob.email))[0]?.Text, { timeout: 20_000 }).toContain(`${alice.email} asks you for 60.00 EGP`);

  await logOutAndIn(page, bob);
  await expect(pageLink(page, 'Requests')).toContainText('1 to pay');
  await openPage(page, 'Requests');
  await expect(toPay(page)).toContainText('عشاء 🍲');
  await toPay(page).getByRole('button', { name: /^Pay/ }).click();
  await expect(toPay(page).getByText(`Send 60.00 EGP to ${alice.email}?`)).toBeFocused();
  await button(page, 'Pay 60.00 EGP').click();
  await says(page, `Sent 60.00 EGP to ${alice.email}`);
  await expect(toPay(page)).toContainText('Paid');
  await expect(pageLink(page, 'Requests')).not.toContainText('to pay');
  expect([await balanceOf(alice), await balanceOf(bob)]).toEqual([6000, 4000]);
});

test('paying again after the answer got lost moves the money once', async ({ page, alice, bob }) => {
  await addMoney(bob, 100);
  await openWallet(page, alice);
  await ask(page, bob, 30);
  await logOutAndIn(page, bob);
  await openPage(page, 'Requests');
  await toPay(page).getByRole('button', { name: /^Pay/ }).click();
  await losing(page, 'the answer', () => button(page, 'Pay 30.00 EGP').click(), /\/pay$/);
  await says(page, "it can't be paid twice");
  await button(page, 'Pay 30.00 EGP').click();
  await expect(toPay(page)).toContainText('Paid');
  expect(await balanceOf(alice)).toBe(3000);
});

test('a request can be declined and taken back', async ({ page, alice, bob }) => {
  await openWallet(page, alice);
  await ask(page, bob, 10);
  await ask(page, bob, 20);
  await asked(page).getByRole('listitem').filter({ hasText: '10.00' }).getByRole('button', { name: /^Take back/ }).click();
  await button(page, 'Take back').click();
  await expect(asked(page)).toContainText('You took it back');
  await logOutAndIn(page, bob);
  await openPage(page, 'Requests');
  await toPay(page).getByRole('button', { name: /^Decline/ }).click();
  await button(page, 'Decline request').click();
  await expect(toPay(page)).toContainText('You declined');
  await expect(toPay(page)).toContainText('They took it back');
  await logOutAndIn(page, alice);
  await openPage(page, 'Requests');
  await expect(asked(page)).toContainText('They declined');
});

test('a large one waits for a check', async ({ page, alice, bob }) => {
  await addMoney(bob, 9000);
  await openWallet(page, alice);
  await ask(page, bob, 6000);
  await logOutAndIn(page, bob);
  await openPage(page, 'Requests');
  await toPay(page).getByRole('button', { name: /^Pay/ }).click();
  await button(page, 'Pay 6,000.00 EGP').click();
  await expect(toast(page)).toContainText('is waiting for a check');
  await expect(toPay(page)).toContainText('Paid, waiting for a check');
  expect(await balanceOf(alice)).toBe(0);
});
