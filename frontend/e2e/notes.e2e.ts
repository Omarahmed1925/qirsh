/** Notes on payments, and the people you pay often. */
import { fitsEverywhere } from './looks';
import {
  activity, addMoney, balanceOf, button, expect, field, fillIn, form, openPage, openWallet, pay, reload, says, sendMoney, submitButton, test,
} from './support';

const NOTE = 'إيجار ديسمبر, thanks! 🏠';

test('both people see the note, and it stays plain text', async ({ page, browser, alice, bob }) => {
  await addMoney(alice, 100);
  await openWallet(page, alice);
  await fillIn(page, 20, bob);
  await field(page, 'Note').fill(`  ${NOTE} <b>bold</b> `);
  await submitButton(page).click();
  await says(page, `Sent 20.00 EGP to ${bob.email}`);
  const shown = `${NOTE} <b>bold</b>`;
  await expect(activity(page).locator('li').first().locator('.message')).toHaveText(shown);
  await fitsEverywhere(page, activity(page).locator('li').first());
  const theirs = await (await browser.newContext()).newPage();
  await openWallet(theirs, bob);
  await expect(activity(theirs).locator('.message')).toHaveText(shown);
  await openPage(theirs, 'Activity');
  await expect(activity(theirs).locator('.message')).toHaveText(shown);
  await theirs.context().close();
});

test('a note that is too long is refused before anything is sent', async ({ page, alice, bob }) => {
  await addMoney(alice, 100);
  await openWallet(page, alice);
  await fillIn(page, 20, bob);
  await field(page, 'Note').fill('🏠'.repeat(143));
  await submitButton(page).click();
  await says(page, 'Make the note shorter by 3.');
  await expect(field(page, 'Note')).toBeFocused();
  await fitsEverywhere(page, form(page));
  await field(page, 'Note').fill('🏠'.repeat(140));
  await submitButton(page).click();
  await says(page, `Sent 20.00 EGP to ${bob.email}`);
  expect(await balanceOf(bob)).toBe(2000);
});

test('a held payment shows its note', async ({ page, alice, bob }) => {
  await addMoney(alice, 9000);
  await openWallet(page, alice);
  await fillIn(page, 6000, bob);
  await field(page, 'Note').fill('A car');
  await submitButton(page).click();
  await says(page, 'is waiting for a check');
  await expect(page.locator('.held .message')).toHaveText('A car');
});

test('people you pay often are one tap away', async ({ page, alice, bob, carol }) => {
  await addMoney(alice, 100);
  await sendMoney(alice, carol, 1);
  await sendMoney(alice, bob, 1);
  await openWallet(page, alice);
  await button(page, 'Send money').click();
  await expect(page.getByRole('group', { name: 'People you pay often' }), 'one payment is not often').toHaveCount(0);
  await button(page, 'Cancel').click();
  await pay(page, 1, bob);
  await says(page, `Sent 1.00 EGP to ${bob.email}`);
  await reload(page);
  await button(page, 'Send money').click();
  const people = page.getByRole('group', { name: 'People you pay often' });
  await expect(people.getByRole('button')).toHaveCount(1);
  await fitsEverywhere(page, form(page));
  await people.getByRole('button', { name: bob.email }).click();
  await expect(field(page, 'To')).toHaveValue(bob.email);
  await expect(field(page, 'Amount')).toBeFocused();
  await field(page, 'Amount').fill('5');
  await submitButton(page).click();
  await says(page, `Sent 5.00 EGP to ${bob.email}`);
  expect(await balanceOf(bob)).toBe(700);
});
