/** Savings jars, and the notes and coins that show what is in them. */
import type { Page } from '@playwright/test';
import {
  activity, addMoney, balanceOf, button, expect, field, losing, openPage, openWallet, says, showsBalance, test, type Person,
} from './support';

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

test('140 pounds are one 100 and two 20s, and the money goes in and out', async ({ page, alice }) => {
  await addMoney(alice, 500);
  await openJars(page, alice);
  await says(page, 'Put money aside for something.');
  await start(page, 'Laptop');
  await expect(jar(page, 'Laptop').getByRole('button', { name: /^Put money in/ }), 'the next step').toBeFocused();
  await says(page, 'Empty for now.');

  await move(page, 'Laptop', 'in', '140');
  await says(page, 'Put 140.00 EGP in Laptop');
  await expect(cash(page, 'Laptop')).toHaveText(['1 × 100 EGP', '2 × 20 EGP']);
  await expect(jar(page, 'Laptop').locator('.drawn')).toHaveCount(3);
  expect(await balanceOf(alice)).toBe(36_000);

  await move(page, 'Laptop', 'out', '33.75');
  await says(page, 'Took 33.75 EGP out of Laptop');
  await expect(cash(page, 'Laptop')).toHaveText(['1 × 100 EGP', '1 × 5 EGP', '1 × 1 EGP', '1 × 25 piasters']);

  await openPage(page, 'Wallet');
  await showsBalance(page, '393.75');
  await expect(activity(page).locator('li').first()).toContainText('Out of your jar Laptop');
  await expect(activity(page).locator('li').first()).toContainText('+33.75');
  await expect(activity(page).locator('li').nth(1)).toContainText('−140.00');
  await page.getByRole('link', { name: '106.25 EGP in savings jars' }).click();
  await act(page, 'Laptop', 'Close jar');
  await says(page, '106.25 EGP goes back to your balance.');
  await button(page, 'Close jar').click();
  await says(page, 'Closed Laptop. 106.25 EGP is back in your balance.');
  await expect(jar(page, 'Laptop')).toHaveCount(0);
  await expect(button(page, 'Start a jar')).toBeFocused();
  expect(await balanceOf(alice)).toBe(50_000);
});

test('money goes in once, also when the answer got lost', async ({ page, alice }) => {
  await addMoney(alice, 100);
  await openJars(page, alice);
  await start(page, 'Trip');
  await losing(page, 'the answer', () => move(page, 'Trip', 'in', '30'), /\/put-in$/);
  await says(page, "We didn't hear back.");
  await page.locator('.money-form button[type=submit]').click();
  await says(page, 'Put 30.00 EGP in Trip');
  expect(await balanceOf(alice)).toBe(7000);
});

test('what is wrong is said at its field', async ({ page, alice }) => {
  await addMoney(alice, 50);
  await openJars(page, alice);
  await button(page, 'Start a jar').click();
  await button(page, 'Start jar').click();
  await says(page, 'Give the jar a name.');
  await expect(field(page, 'Name')).toBeFocused();
  await button(page, 'Cancel').click();
  await start(page, 'Trip');
  await button(page, 'Start a jar').click();
  await field(page, 'Name').fill('trip');
  await button(page, 'Start jar').click();
  await says(page, 'You already have a jar with this name.');
  await button(page, 'Cancel').click();
  await move(page, 'Trip', 'in', '51');
  await says(page, 'You have 50.00 EGP. Enter that or less.');
});

test('a jar shows how far its goal is', async ({ page, alice }) => {
  await addMoney(alice, 500);
  await openJars(page, alice);
  await button(page, 'Start a jar').click();
  await field(page, 'Name').fill('Laptop');
  await field(page, 'Goal').fill('0');
  await button(page, 'Start jar').click();
  await says(page, 'The amount must be more than zero.');
  await field(page, 'Goal').fill('200');
  await button(page, 'Start jar').click();
  await says(page, '0% of 200.00 EGP. 200.00 EGP to go.');
  await move(page, 'Laptop', 'in', '199.99');
  await says(page, '99% of 200.00 EGP. 0.01 EGP to go.');
  await move(page, 'Laptop', 'in', '10');
  await says(page, 'You reached your goal for Laptop');
  await says(page, 'You reached your goal of 200.00 EGP.');
  await act(page, 'Laptop', 'Change goal');
  await expect(field(page, 'Goal')).toHaveValue('200.00');
  await field(page, 'Goal').fill('');
  await button(page, 'Save goal').click();
  await says(page, 'Laptop has no goal now');
  await expect(jar(page, 'Laptop').getByRole('button', { name: /^Set a goal/ })).toBeFocused();
  await expect(jar(page, 'Laptop').locator('.goal')).toHaveCount(0);
});

test.describe('with motion', () => {
  test.use({ contextOptions: { reducedMotion: 'no-preference' } });

  test('new notes drop in, and everything comes to rest', async ({ page, alice }) => {
    await addMoney(alice, 500);
    await openJars(page, alice);
    await start(page, 'Laptop');
    await move(page, 'Laptop', 'in', '100');
    await expect(cash(page, 'Laptop')).toHaveText(['1 × 100 EGP']);
    const rest = () => page.evaluate(() => document.getAnimations().filter((a) => a.playState === 'running').length);
    await expect.poll(rest).toBe(0);
    await page.evaluate(() => {
      const dropped: string[] = [];
      document.addEventListener('animationstart', (e) => { if (e.animationName === 'drop') dropped.push(e.animationName); });
      Object.assign(window, { dropped });
    });
    await move(page, 'Laptop', 'in', '40');
    await expect(cash(page, 'Laptop')).toHaveText(['1 × 100 EGP', '2 × 20 EGP']);
    await expect.poll(rest).toBe(0);
    expect(await page.evaluate(() => (window as unknown as { dropped: string[] }).dropped.length), 'only the two new ones').toBe(2);
  });
});
