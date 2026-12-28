/** The forms and lists of the newer pages, in every size and theme. Only Chromium can change the size of the text, so these are in a file of their own. */
import type { Page } from '@playwright/test';
import { fitsEverywhere } from './looks';
import { sql } from './stack';
import { addMoney, button, expect, field, logOutAndIn, openPage, openWallet, says, sendMoney, test, type Person } from './support';

const jar = (page: Page, name: string) => page.locator('.jar-list > li').filter({ has: page.getByRole('heading', { name, exact: true }) });
/** The label under each kind of note and coin. */
const cash = (page: Page, name: string) => jar(page, name).locator('.cash li > span:last-child, .cash .rest');
const act = (page: Page, name: string, what: string) => jar(page, name).getByRole('button', { name: new RegExp(`^${what}`) }).click();

async function openJars(page: Page, person: Person) {
  await openWallet(page, person);
  await openPage(page, 'Jars');
}
async function start(page: Page, name: string) {
  await button(page, 'Start a jar').click();
  await field(page, 'Name').fill(name);
  await button(page, 'Start jar').click();
  await expect(jar(page, name)).toBeVisible();
}
async function move(page: Page, name: string, way: 'in' | 'out', pounds: string) {
  await act(page, name, way === 'in' ? 'Put money in' : 'Take money out');
  await field(page, 'Amount').fill(pounds);
  await page.locator('.money-form button[type=submit]').click();
}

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

test('jars in every size, with every note and coin', async ({ page, alice }) => {
  await addMoney(alice, 3000);
  await openJars(page, alice);
  await fitsEverywhere(page);
  await start(page, 'إجازة الساحل مع العائلة كلها');
  const name = 'إجازة الساحل مع العائلة كلها';
  await move(page, name, 'in', '2386.87');
  await expect(cash(page, name)).toHaveCount(11);
  await expect(cash(page, name).last()).toHaveText('2 more piasters');
  await expect(jar(page, name).locator('.pile').first().locator('.drawn'), 'a large pile is not drawn whole').toHaveCount(5);
  await act(page, name, 'Set a goal');
  await fitsEverywhere(page, page.locator('.money-form'));
  await field(page, 'Goal').fill('1000000');
  await button(page, 'Save goal').click();
  await fitsEverywhere(page, jar(page, name));
  await act(page, name, 'Close jar');
  await fitsEverywhere(page, page.locator('.question'));
  await sql(`update wallets set status = 'FROZEN' where user_id = (select id from users where email = '${alice.email}')`);
  await page.reload();
  await says(page, 'no money can go in or out');
  await expect(jar(page, name).getByRole('button').first()).toBeDisabled();
});

test('requests in every size', async ({ page, alice, bob, carol }) => {
  await openWallet(page, alice);
  await openPage(page, 'Requests');
  await fitsEverywhere(page);
  await button(page, 'Ask for money').click();
  await field(page, 'From').fill('nobody@example.com');
  await field(page, 'Amount').fill('5');
  await page.locator('.money-form button[type=submit]').click();
  await says(page, 'Nobody has an account with this email.');
  await fitsEverywhere(page, page.locator('.money-form'));
  await button(page, 'Cancel').click();
  await ask(page, bob, 10, 'x'.repeat(140));
  await fitsEverywhere(page, asked(page));
  await logOutAndIn(page, carol);
  await ask(page, bob, 999_999.99);
  await logOutAndIn(page, bob);
  await openPage(page, 'Requests');
  await fitsEverywhere(page, toPay(page));
  await toPay(page).getByRole('button', { name: /^Pay/ }).first().click();
  await button(page, 'Pay 999,999.99 EGP').click();
  await says(page, 'Your balance is too low');
  await fitsEverywhere(page, page.locator('.question'));
});

test('the code, and a payment from a link, in every size', async ({ page, alice, bob }) => {
  await openWallet(page, alice);
  await button(page, 'Show my code').click();
  await fitsEverywhere(page, page.locator('.my-code'));
  await button(page, 'Done').click();
  await page.evaluate((hash) => { location.hash = hash; }, `pay=${encodeURIComponent(bob.email)}&amount=100000000`);
  await fitsEverywhere(page, page.locator('.money-form'));
});

test('splitting a bill, in every size', async ({ page, alice, bob, carol }) => {
  await openWallet(page, alice);
  await openPage(page, 'Requests');
  await button(page, 'Split a bill').click();
  await field(page, 'Whole bill').fill('1000000');
  for (const person of [bob, carol]) {
    await field(page, 'Split with').fill(person.email);
    await button(page, 'Add person').click();
  }
  await field(page, 'Split with').fill('nobody@example.com');
  await page.locator('.split button[type=submit]').click();
  await says(page, 'Nobody has an account with the email nobody@example.com.');
  await fitsEverywhere(page, page.locator('.split'));
});

test('planning a payment, planned ones and spending, in every size', async ({ page, alice, bob }) => {
  await addMoney(alice, 2000);
  await sendMoney(alice, bob, 1234.5);
  await openWallet(page, alice);
  await button(page, 'Plan a payment').click();
  await field(page, 'To').fill(bob.email);
  await field(page, 'Amount').fill('1000000');
  await field(page, 'Note').fill('x'.repeat(140));
  await fitsEverywhere(page, page.locator('.money-form'));
  await page.locator('.money-form button[type=submit]').click();
  await says(page, 'Planned 1,000,000.00 EGP');
  await sql(`update scheduled_payments set last_missed_on = current_date where note like 'xxx%'`);
  await page.reload();
  await fitsEverywhere(page, page.locator('.planned'));
  await openPage(page, 'Activity');
  await expect(page.locator('.spending tbody tr')).toHaveCount(1);
  await fitsEverywhere(page, page.locator('.spending'));
});
