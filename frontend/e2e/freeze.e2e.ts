/** Freezing a wallet on the admin page, and what its owner sees. Runs in all three browsers. */
import type { Page } from '@playwright/test';
import {
  addMoney, balanceOf, button, expect, fillIn, form, heading, inWallet, openWallet, pay, quiet, reload, says, sendMoney,
  setRole, submitButton, test, toast, type Person,
} from './support';
import { sql } from './stack';

const CHANGE = /\/api\/admin\/wallets\/\d+\/(freeze|unfreeze)$/;
const LOOKUP = /\/api\/admin\/wallets\?/;
const LOST = "We didn't hear back. Check the wallet before you try again.";
const BANNER = "Your wallet is frozen. You can't send, add or receive money until an admin unfreezes it.";

const section = (page: Page) => page.locator('.wallets');
const state = (page: Page) => page.locator('.wallet .state');
const changes = (page: Page) => page.locator('.wallet li');
const reason = (page: Page) => page.getByLabel('Reason', { exact: true });
const reasonNote = (page: Page) => page.locator('.wallet .field .note');
const refusal = (page: Page) => page.locator('.wallet .refusal[role=alert]');
/** The form's own button. The one that opens the form has the same words, and is gone while the form is open. */
const submit = (page: Page) => page.locator('.wallet form button[type=submit]');
const banner = (page: Page) => page.locator('main .banner', { hasText: BANNER });

async function findWallet(page: Page, email: string) {
  await page.getByLabel("Owner's email", { exact: true }).fill(email);
  await button(page, 'Find wallet').click();
}
async function openWalletOf(page: Page, admin: Person, owner: Person) {
  await openWallet(page, admin);
  await button(page, 'Admin').click();
  await findWallet(page, owner.email);
  await expect(state(page)).toBeVisible();
}
/** Opens the form, fills it in and submits it. */
async function change(page: Page, action: 'Freeze wallet' | 'Unfreeze wallet', why: string) {
  await button(page, action).click();
  await reason(page).fill(why);
  await submit(page).click();
}
const walletIs = (owner: Person, status: 'FROZEN' | 'ACTIVE') => sql(
  `update wallets set status = '${status}' where user_id = (select id from users where email = '${owner.email}')`);
const recorded = async (owner: Person) => Number(await sql(`select count(*) from wallet_status_changes c
  join wallets w on w.id = c.wallet_id join users u on u.id = w.user_id where u.email = '${owner.email}'`));

test('an admin freezes a wallet and unfreezes it, and the owner sees both', async ({ page, otherContext, admin, bob }) => {
  await addMoney(bob, 100);
  const theirs = await otherContext.newPage();
  await openWallet(theirs, bob);

  await openWalletOf(page, admin, { ...bob, email: ` ${bob.email.toUpperCase()} ` });
  await expect(page.locator('.wallet .who')).toContainText(bob.email);
  await expect(state(page)).toHaveText('Active');
  await expect(state(page).locator('svg')).toBeVisible();
  await says(page, 'No freezes recorded.');
  await button(page, 'Freeze wallet').click();
  await expect(reasonNote(page)).toHaveText('Only admins see this.');
  await expect(page.locator('.wallet form').getByRole('button')).toHaveText(['Freeze wallet', 'Cancel']);
  await reason(page).fill('  Reported stolen ');
  await submit(page).click();
  await expect(toast(page)).toHaveText(`Froze ${bob.email}'s wallet.`);
  await expect(state(page)).toHaveText('Frozen');
  await expect(state(page).locator('svg')).toBeVisible();
  await expect(changes(page)).toHaveCount(1);
  await expect(changes(page).locator('.what')).toHaveText('Frozen');
  await expect(changes(page).locator('.when')).toContainText(`, by ${admin.email}`);
  await expect(changes(page).locator('.reason')).toHaveText('Reported stolen');

  await reload(theirs);
  await expect(banner(theirs)).toBeVisible();
  await expect(button(theirs, 'Send money')).toBeDisabled();
  await expect(button(theirs, 'Add money')).toBeDisabled();
  await expect(theirs.locator('.activity li')).toHaveCount(1);
  await expect(theirs.locator('body')).not.toContainText('Reported stolen');
  await expect(theirs.locator('body')).not.toContainText(admin.email);

  await change(page, 'Unfreeze wallet', 'It was found again');
  await expect(toast(page)).toHaveText(`Unfroze ${bob.email}'s wallet.`);
  await expect(state(page)).toHaveText('Active');
  await expect(changes(page).locator('.what')).toHaveText(['Unfrozen', 'Frozen']);
  await expect(changes(page).locator('.reason')).toHaveText(['It was found again', 'Reported stolen']);

  await reload(theirs);
  await expect(banner(theirs)).toHaveCount(0);
  await expect(button(theirs, 'Send money')).toBeEnabled();
  await expect(button(theirs, 'Add money')).toBeEnabled();
});

for (const kind of ['send', 'add'] as const) {
  test(`the owner had the form to ${kind} money open when the wallet was frozen`, async ({ page, alice, bob }) => {
    await addMoney(bob, 100);
    await openWallet(page, bob);
    await fillIn(page, 10, kind === 'send' ? alice : undefined);
    await walletIs(bob, 'FROZEN');
    await submitButton(page).click();
    await expect(form(page).getByRole('alert')).toHaveText(kind === 'send'
      ? "Your wallet is frozen, so it can't send money." : "Your wallet is frozen, so you can't add money.");
    await expect(banner(page)).toBeVisible();
    expect(await balanceOf(bob)).toBe(100_00);
    await button(page, 'Cancel').focus();
    await page.keyboard.press('Enter');
    await expect(banner(page)).toBeFocused();
    await expect(button(page, 'Send money')).toBeDisabled();
    await expect(button(page, 'Add money')).toBeDisabled();
  });
}

test('someone who pays a frozen wallet hears it under "To", and their own page stays as it was', async ({ page, alice, bob }) => {
  await addMoney(alice, 100);
  await walletIs(bob, 'FROZEN');
  await openWallet(page, alice);
  await pay(page, 10, bob);
  await expect(form(page).locator('.field').first().locator('.note')).toHaveText("This wallet can't receive money right now.");
  await expect(banner(page)).toHaveCount(0);
});

test("after a freeze that nobody heard back from, checking shows what's true", async ({ page, admin, bob }) => {
  const sent: string[] = [];
  page.on('request', (request) => { if (CHANGE.test(request.url())) sent.push(request.url()); });
  await openWalletOf(page, admin, bob);

  // The first try never arrives.
  await page.route(CHANGE, (route) => route.abort());
  await change(page, 'Freeze wallet', 'Reported stolen');
  await expect(refusal(page)).toHaveText(LOST);
  await expect(reason(page)).toHaveValue('Reported stolen');
  await expect(submit(page)).toHaveText('Check wallet');
  await page.unroute(CHANGE);
  // Looking it up can fail as well.
  await page.route(LOOKUP, (route) => route.abort());
  await submit(page).click();
  await expect(refusal(page)).toContainText("The wallet didn't load.");
  await page.unroute(LOOKUP);
  await submit(page).click();
  await says(page, 'This wallet is active. You can try again.');
  await expect(refusal(page)).toHaveText('');
  await expect(state(page)).toHaveText('Active');
  await expect(reason(page)).toHaveValue('Reported stolen');

  // The second one does, but its answer is lost.
  await page.route(CHANGE, async (route) => {
    await route.fetch();
    await route.abort();
  });
  await expect(submit(page)).toHaveText('Freeze wallet');
  await submit(page).click();
  await expect(refusal(page)).toHaveText(LOST);
  await quiet(page);
  expect(sent, 'nothing is tried again by itself').toHaveLength(2);
  await reason(page).press('Enter');
  await expect(state(page)).toHaveText('Frozen');
  await expect(state(page)).toBeFocused();
  await expect(reason(page)).toHaveCount(0);
  await expect(refusal(page)).toHaveText('');
  await expect(changes(page)).toHaveCount(1);
  expect(sent).toHaveLength(2);
  expect(await recorded(bob)).toBe(1);
});

test('another admin was first', async ({ page, otherContext, admin, bob, carol }) => {
  await setRole(carol, 'ADMIN');
  await openWalletOf(page, admin, bob);
  const theirs = await otherContext.newPage();
  await openWalletOf(theirs, carol, bob);
  await change(theirs, 'Freeze wallet', 'Seen by Carol');
  await expect(state(theirs)).toHaveText('Frozen');

  await change(page, 'Freeze wallet', 'Seen by Mona');
  await expect(refusal(page)).toHaveText('This wallet is already frozen.');
  await expect(state(page)).toHaveText('Frozen');
  await expect(changes(page).locator('.when')).toContainText(`by ${carol.email}`);
  await expect(button(page, 'Unfreeze wallet')).toBeVisible();

  await change(theirs, 'Unfreeze wallet', 'Fine again');
  await expect(state(theirs)).toHaveText('Active');
  await change(page, 'Unfreeze wallet', 'Fine again');
  await expect(refusal(page)).toHaveText("This wallet isn't frozen.");
  await expect(state(page)).toHaveText('Active');
  expect(await recorded(bob)).toBe(2);
});

test('an answer that comes after a new search', async ({ page, admin, alice, bob }) => {
  await openWalletOf(page, admin, bob);
  let letGo = () => {};
  const held = new Promise<void>((resolve) => { letGo = resolve; });
  await page.route(CHANGE, async (route) => { await held; await route.abort(); });
  await change(page, 'Freeze wallet', 'Reported stolen');
  await expect(submit(page)).toHaveText('Freezing');
  await findWallet(page, alice.email);
  await expect(page.locator('.wallet .who')).toContainText(alice.email);
  letGo();
  await expect(toast(page)).toHaveText(`${bob.email}'s wallet: ${LOST}`);
  await expect(page.locator('.wallet .who')).toContainText(alice.email);
  await expect(refusal(page)).toHaveText('');
});

test('searches that find nothing, or fail', async ({ page, admin, bob }) => {
  await openWallet(page, admin);
  await button(page, 'Admin').click();
  await button(page, 'Find wallet').click();
  await says(page, "Enter the owner's email.");
  await expect(page.getByLabel("Owner's email")).toBeFocused();
  await findWallet(page, 'nobody@example.com');
  await expect(section(page).getByRole('status').first()).toHaveText('Nobody has an account with this email.');

  await page.route(LOOKUP, (route) => route.abort());
  await findWallet(page, bob.email);
  await says(page, "The wallet didn't load.");
  await page.unroute(LOOKUP);
  await section(page).getByRole('button', { name: 'Try again' }).focus();
  await page.keyboard.press('Enter');
  await expect(state(page)).toHaveText('Active');
  await expect(page.getByRole('heading', { name: 'Wallets' }), 'the focus stays near').toBeFocused();

  await findWallet(page, admin.email);
  await says(page, "You can't freeze or unfreeze your own wallet. Ask another admin.");
  await expect(page.locator('.wallet').getByRole('button')).toHaveCount(0);
});

test('a reason that is refused', async ({ page, admin, bob }) => {
  await openWalletOf(page, admin, bob);
  await change(page, 'Freeze wallet', '   ');
  await expect(reasonNote(page)).toHaveText('Enter a reason.');
  await expect(reason(page)).toBeFocused();
  await reason(page).fill('x'.repeat(501));
  await expect(reasonNote(page)).toHaveText('Use at most 500 characters.');
  await reason(page).fill('a\ttab');
  await submit(page).click();
  await expect(reasonNote(page)).toHaveText('Use plain text, without tabs or line breaks.');
  await expect(reason(page)).toBeFocused();
  expect(await recorded(bob)).toBe(0);
  await reason(page).fill('x'.repeat(500));
  await submit(page).click();
  await expect(state(page)).toHaveText('Frozen');
});

test('with only the keyboard', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 20);
  await sendMoney(alice, bob, 5);
  await openWalletOf(page, admin, bob);
  await button(page, 'Freeze wallet').focus();
  for (let i = 0; i < 3; i++) await page.keyboard.down('Enter'); // held
  await page.keyboard.up('Enter');
  await expect(reason(page)).toBeFocused();
  await expect(reasonNote(page), 'the held key submitted nothing').toHaveText('Only admins see this.');
  await page.keyboard.press('Tab');
  await expect(submit(page)).toBeFocused();
  await page.keyboard.press('Tab');
  await page.keyboard.press('Enter');
  await expect(button(page, 'Freeze wallet'), 'after "Cancel"').toBeFocused();
  await expect(reason(page)).toHaveCount(0);

  await page.keyboard.press('Enter');
  await page.keyboard.type('Reported stolen');
  await page.keyboard.press('Enter');
  await expect(state(page)).toHaveText('Frozen');
  await expect(state(page)).toBeFocused();
  await button(page, 'Unfreeze wallet').focus();
  await page.keyboard.press('Enter');
  await page.keyboard.type('Found again');
  await page.keyboard.press('Tab');
  await page.keyboard.press('Space');
  await expect(state(page)).toHaveText('Active');
  await expect(state(page)).toBeFocused();
  await button(page, 'Dismiss').focus();
  await page.keyboard.press('Enter');
  await expect(heading(page, 'Admin')).toBeFocused();
  expect(await recorded(bob)).toBe(2);
});

test('in a frozen wallet, closing a message that stays moves the focus to the banner', async ({ page, alice, bob }) => {
  await addMoney(bob, 100);
  await openWallet(page, bob);
  await page.route(/\/api\/transfers$/, async (route) => { await route.fetch(); await route.abort(); });
  await pay(page, 10, alice);
  await says(page, "We didn't hear back.");
  await page.unroute(/\/api\/transfers$/);
  await reload(page);
  await pay(page, 10, alice);
  await says(page, 'had already gone through');
  await walletIs(bob, 'FROZEN');
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  await expect(banner(page)).toBeVisible();
  await button(page, 'Dismiss').focus();
  await page.keyboard.press('Enter');
  await expect(banner(page)).toBeFocused();
  await inWallet(page);
});
