/** Splitting a bill. */
import type { Page } from '@playwright/test';
import { balanceOf, addMoney, button, expect, field, logOutAndIn, openPage, openWallet, says, test, type Person } from './support';

const others = (page: Page) => page.getByRole('list', { name: 'Splitting with' }).getByRole('listitem');
const asked = (page: Page) => page.getByRole('region', { name: 'You asked for' }).getByRole('listitem');
const submit = (page: Page) => page.locator('.split button[type=submit]');

async function openSplit(page: Page, person: Person) {
  await openWallet(page, person);
  await openPage(page, 'Requests');
  await button(page, 'Split a bill').click();
}
async function add(page: Page, email: string) {
  await field(page, 'Split with').fill(email);
  await button(page, 'Add person').click();
}

test('a bill is split, and each of the others pays their share', async ({ page, alice, bob, carol }) => {
  await addMoney(bob, 100);
  await openSplit(page, alice);
  await field(page, 'Whole bill').fill('100');
  await add(page, bob.email);
  await expect(field(page, 'Split with'), 'ready for the next person').toBeFocused();
  await says(page, 'They pay 50.00 EGP. Your share is 50.00 EGP.');
  // Typed and not added: it counts too.
  await field(page, 'Split with').fill(carol.email);
  await field(page, 'Note').fill('Dinner');
  await submit(page).click();
  await says(page, 'Asked 2 people for 33.33 EGP each');
  await expect(asked(page)).toHaveCount(2);
  await expect(asked(page).first()).toContainText('33.33');
  await expect(button(page, 'Split a bill')).toBeFocused();

  await logOutAndIn(page, bob);
  await openPage(page, 'Requests');
  await page.getByRole('region', { name: 'To pay' }).getByRole('button', { name: /^Pay/ }).click();
  await button(page, 'Pay 33.33 EGP').click();
  await says(page, `Sent 33.33 EGP to ${alice.email}`);
  expect(await balanceOf(alice)).toBe(3333);
});

test('what is wrong is said at its field, and nobody is asked', async ({ page, alice, bob }) => {
  await openSplit(page, alice);
  await submit(page).click();
  await says(page, "Enter someone's email.");
  await add(page, alice.email);
  await says(page, 'You are already counted.');
  await add(page, bob.email);
  await add(page, bob.email);
  await says(page, 'already on the list');
  await field(page, 'Split with').fill('');
  await submit(page).click();
  await says(page, 'Enter an amount.');
  await expect(field(page, 'Whole bill')).toBeFocused();
  await field(page, 'Whole bill').fill('0.01');
  await submit(page).click();
  await says(page, 'too little to split');
  await field(page, 'Whole bill').fill('30');
  await add(page, 'nobody@example.com');
  await submit(page).click();
  await says(page, 'Nobody has an account with the email nobody@example.com. Nobody was asked yet.');
  await others(page).filter({ hasText: 'nobody@example.com' }).getByRole('button').click();
  await expect(others(page)).toHaveCount(1);
  await button(page, 'Cancel').click();
  await expect(asked(page)).toHaveCount(0);
});

test('trying again after the answer got lost asks nobody twice', async ({ page, alice, bob }) => {
  await openSplit(page, alice);
  await field(page, 'Whole bill').fill('30');
  await add(page, bob.email);
  await page.route(/\/requests\/split$/, async (route) => { await route.fetch(); await route.abort(); }, { times: 1 });
  await submit(page).click();
  await says(page, "We didn't hear back.");
  await submit(page).click();
  await says(page, `Asked ${bob.email} for 15.00 EGP`);
  await expect(asked(page)).toHaveCount(1);
});
