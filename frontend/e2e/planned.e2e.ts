/** Payments that are planned ahead. */
import type { Page } from '@playwright/test';
import { addMoney, balanceOf, button, emailsTo, expect, field, openWallet, says, test, type Person } from './support';
import { sql } from './stack';

const planned = (page: Page) => page.getByRole('region', { name: 'Planned payments' });
const day = (page: Page) => page.locator('[name=day]');
const submit = (page: Page) => page.locator('.money-form button[type=submit]');

async function plan(page: Page, person: Person, pounds: string, often: 'Once' | 'Every week' | 'Every month') {
  await button(page, 'Plan a payment').click();
  await field(page, 'To').fill(person.email);
  await field(page, 'Amount').fill(pounds);
  await page.getByRole('radio', { name: often }).check();
  await submit(page).click();
}

test('a payment is planned, sent on its day, and goes on to the next', async ({ page, alice, bob }) => {
  await addMoney(alice, 1000);
  await openWallet(page, alice);
  await plan(page, bob, '150', 'Every week');
  await says(page, `Planned 150.00 EGP to ${bob.email}`);
  await expect(button(page, 'Plan a payment')).toBeFocused();
  await expect(planned(page)).toContainText('Every week, next on');
  expect(await balanceOf(bob), 'not before its day').toBe(0);

  await sql(`update scheduled_payments set starts_on = current_date - 2, next_on = current_date - 2
    where from_wallet_id = (select w.id from wallets w join users u on u.id = w.user_id where u.email = '${alice.email}')`);
  await expect.poll(() => balanceOf(bob), { timeout: 20_000 }).toBe(15_000);
  await expect.poll(async () => (await emailsTo(alice.email))[0]?.Text, { timeout: 20_000 }).toContain(`We sent 150.00 EGP to ${bob.email}`);
  await page.reload();
  await expect(planned(page)).toContainText('Every week, next on');

  await planned(page).getByRole('button', { name: /^Stop/ }).click();
  await says(page, `Stopped. 150.00 EGP to ${bob.email} won't be sent.`);
  await expect(planned(page)).toHaveCount(0);
});

test('one that could not be sent says so', async ({ page, alice, bob }) => {
  await openWallet(page, alice);
  await plan(page, bob, '20', 'Every month');
  await sql(`update scheduled_payments set starts_on = current_date - 2, next_on = current_date - 2
    where from_wallet_id = (select w.id from wallets w join users u on u.id = w.user_id where u.email = '${alice.email}')`);
  await expect.poll(async () => (await emailsTo(alice.email))[0]?.Text, { timeout: 20_000 }).toContain("We couldn't send 20.00 EGP");
  await page.reload();
  await expect(planned(page)).toContainText('Not sent on');
  expect(await balanceOf(bob)).toBe(0);
});

test('what is wrong is said at its field', async ({ page, alice, bob }) => {
  await openWallet(page, alice);
  await plan(page, bob, '', 'Once');
  await says(page, 'Enter an amount.');
  await field(page, 'Amount').fill('5');
  await day(page).fill('');
  await submit(page).click();
  await says(page, 'Choose a day.');
  await expect(day(page)).toBeFocused();
  await day(page).fill('2020-01-01');
  await submit(page).click();
  await says(page, 'Choose a day from tomorrow to a year from now.');
  await button(page, 'Cancel').click();
  await expect(planned(page)).toHaveCount(0);
});
