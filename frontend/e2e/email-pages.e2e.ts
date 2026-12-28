/** Opening a wallet with an emailed link, and everything that can go wrong on the way. */
import type { Page } from '@playwright/test';
import { fitsEverywhere } from './looks';
import {
  PASSWORD, button, emailsTo, expect, field, heading, inWallet, later, linkTo, newAddress, openWallet,
  says, test,
} from './support';
import { APP, compose, sql } from './stack';

const HOME = `${APP}/`;
const LINK_CHECK = '**/api/auth/link';
const loginToken = (page: Page) => page.evaluate(() => sessionStorage.getItem('qirsh.token'));

async function register(page: Page, address: string) {
  await page.goto('/');
  await field(page, 'Email').fill(address);
  await button(page, 'Email me a link').click();
}
/** Asks for a link and returns it, unused. */
async function newLink(page: Page, address: string) {
  await register(page, address);
  await expect(heading(page, 'Check your email')).toBeVisible();
  return linkTo(address);
}

test('from the email address to the wallet', async ({ page, otherContext }) => {
  const omar = newAddress('omar');
  await page.goto('/');
  await expect(heading(page, 'Open your wallet')).toBeVisible();
  await expect(page.locator('main input'), 'asks only for an email').toHaveCount(1);
  await fitsEverywhere(page);
  await field(page, 'Email').fill(omar);
  await page.keyboard.press('Enter');
  await expect(heading(page, 'Check your email')).toBeFocused();
  await expect(page.locator('main')).toContainText(omar);
  await fitsEverywhere(page);

  const link = await linkTo(omar);
  const tab = await otherContext.newPage();
  await tab.goto(link);
  await expect(heading(tab, 'Choose a password')).toBeVisible();
  await expect(tab.locator('main')).toContainText(omar);
  expect(await sql(`select count(*) from users where email = '${omar}'`), 'opening the link creates nothing').toBe('0');
  await fitsEverywhere(tab);
  await tab.reload();
  await expect(heading(tab, 'Choose a password')).toBeVisible();
  expect(tab.url(), 'reloading keeps the link').toBe(link);

  await button(tab, 'Open wallet').click();
  await says(tab, 'Choose a password.');
  await field(tab, 'Password').fill('short');
  await says(tab, 'Use at least 8 characters.');
  await fitsEverywhere(tab);
  await field(tab, 'Password').fill(PASSWORD);
  await tab.keyboard.press('Enter');
  await inWallet(tab);
  await expect(tab.locator('header')).toContainText(omar);
  expect(tab.url(), 'the link is gone from the address bar').toBe(HOME);
  await tab.goBack();
  expect(tab.url(), 'and from the history').not.toContain('verify');
  await tab.goto('/');
  await inWallet(tab);
});

test('opening a link ends the login in that tab', async ({ page, otherContext, alice }) => {
  const mona = newAddress('mona');
  const monasLink = await newLink(await otherContext.newPage(), mona);
  await openWallet(page, alice);
  const alicesLogin = await loginToken(page);
  expect(alicesLogin).not.toBeNull();

  await page.goto(monasLink); // Only the part after # changes, so the page isn't loaded again.
  await expect(heading(page, 'Choose a password')).toBeVisible();
  expect(await loginToken(page), 'pasted into the tab').toBeNull();
  await expect(page.locator('#root')).toContainText(mona);
  await expect(page.locator('#root')).not.toContainText(alice.email);

  await page.evaluate((token) => sessionStorage.setItem('qirsh.token', token!), alicesLogin);
  await page.reload();
  await expect(heading(page, 'Choose a password')).toBeVisible();
  expect(await loginToken(page), 'loaded with a login').toBeNull();
});

test('logging in before the address was checked sends a link, and it can be sent again', async ({ page, alice }) => {
  await sql(`update users set email_verified_at = null where email = '${alice.email}'`);
  await later(alice.email, '2 minutes');
  await page.goto('/');
  await button(page, 'Log in').click();
  await field(page, 'Email').fill(alice.email);
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Log in').click();
  await says(page, 'We need to check that this email is yours');
  await fitsEverywhere(page);
  await button(page, 'Email me a link').click();
  await expect(heading(page, 'Check your email')).toBeVisible();
  expect(await emailsTo(alice.email)).toHaveLength(2);

  await later(alice.email, '2 minutes');
  const status = page.locator('main [role=status]');
  await expect(status, 'the live region is there before it speaks').toHaveCount(1);
  await expect(status).toBeEmpty();
  await button(page, 'Send it again').click();
  await expect(status).toHaveText('We sent it again.');
  expect(await emailsTo(alice.email)).toHaveLength(3);
  await fitsEverywhere(page);
});

test('asking for emails too often', async ({ page }) => {
  await newLink(page, newAddress('often'));
  await button(page, 'Send it again').click();
  await says(page, 'We already sent an email. Check your inbox and spam, or try again in 1 minute.');
  await fitsEverywhere(page);
  await button(page, 'Use a different email').click();
  await expect(heading(page, 'Open your wallet')).toBeVisible();
  await expect(field(page, 'Email')).toBeFocused();
  await button(page, 'Email me a link').click();
  await says(page, 'We already sent an email.');
  await fitsEverywhere(page);
});

test('an address with a letter that only looks right', async ({ page }) => {
  await register(page, 'omar.g\u0131za@example.com'); // A Turkish letter that looks like an i.
  await says(page, 'Enter one plain email address');
  await expect(field(page, 'Email')).toBeFocused();
  await fitsEverywhere(page);
});

test('the mail server is down, and then it works again', async ({ page }) => {
  const sara = newAddress('sara');
  try {
    await compose('stop --timeout 1 mailpit');
    await register(page, sara);
    await says(page, "We couldn't send the email. Try again.");
    await fitsEverywhere(page);
  } finally {
    await compose('up --detach --wait mailpit');
  }
  await button(page, 'Email me a link').click();
  await expect(heading(page, 'Check your email'), 'trying again straight away works').toBeVisible();
  expect(await emailsTo(sara)).toHaveLength(1);
});

test('the link opens while the network is down, and is slow to check', async ({ page }) => {
  const link = await newLink(page, newAddress('offline'));
  await page.route(LINK_CHECK, (route) => route.abort());
  await page.goto(link);
  await expect(heading(page, "We couldn't check your link")).toBeVisible();
  await says(page, "Can't reach Qirsh. Check your connection and try again.");
  await fitsEverywhere(page);
  await page.unroute(LINK_CHECK);
  await button(page, 'Try again').click();
  await expect(heading(page, 'Choose a password')).toBeVisible();

  await page.route(LINK_CHECK, () => {}); // Never answers.
  await page.reload();
  await expect(page.getByRole('status', { name: 'Checking your link' })).toBeVisible();
  await fitsEverywhere(page);
});

test('an expired link', async ({ page }) => {
  const address = newAddress('late');
  const link = await newLink(page, address);
  await later(address, '25 hours');
  await page.goto(link);
  await expect(heading(page, 'This link has expired')).toBeVisible();
  await fitsEverywhere(page);
  await button(page, 'Get a new link').click();
  await expect(heading(page, 'Open your wallet')).toBeVisible();
  expect(page.url(), 'the old link is gone').toBe(HOME);
  await expect(field(page, 'Email')).toBeFocused();
});

test('a used link', async ({ page, alice }) => {
  await page.goto(alice.link);
  await expect(heading(page, 'This link was already used')).toBeVisible();
  await fitsEverywhere(page);
  await button(page, 'Log in').click();
  await expect(heading(page, 'Log in to your wallet')).toBeVisible();
  expect(page.url()).toBe(HOME);
});

test('a link with a part missing', async ({ page, alice }) => {
  await page.goto(alice.link.slice(0, -10));
  await expect(heading(page, "This link doesn't work")).toBeVisible();
  await fitsEverywhere(page);
  await button(page, 'Get a new link').click();
  await expect(heading(page, 'Open your wallet')).toBeVisible();
});

test('a suspended account', async ({ page }) => {
  const blocked = newAddress('blocked');
  const link = await newLink(page, blocked);
  await sql(`insert into users (email, password_hash, status) values ('${blocked}', 'x', 'SUSPENDED')`);
  await page.goto(link);
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Open wallet').click();
  await expect(heading(page, "You can't use this account")).toBeVisible();
  await fitsEverywhere(page);
});

test('a forgotten password: a new one from an emailed link', async ({ page, otherContext, alice }) => {
  const elsewhere = await otherContext.newPage();
  await openWallet(elsewhere, alice);
  await later(alice.email, '2 minutes');
  await page.goto('/');
  await button(page, 'Log in').click();
  await field(page, 'Email').fill(alice.email);
  await button(page, 'Forgot your password?').click();
  await expect(heading(page, 'Get a new password')).toBeVisible();
  await expect(field(page, 'Email'), 'keeps what was typed').toHaveValue(alice.email);
  await expect(page.locator('main input'), 'asks only for the email').toHaveCount(1);
  await fitsEverywhere(page);
  await button(page, 'Email me a link').click();
  await expect(heading(page, 'Check your email')).toBeVisible();

  await page.goto(await linkTo(alice.email));
  await expect(heading(page, 'Choose a new password')).toBeVisible();
  await says(page, "You'll be logged out everywhere else.");
  await fitsEverywhere(page);
  await field(page, 'Password').fill('battery staple');
  await button(page, 'Save and open wallet').click();
  await inWallet(page);
  await elsewhere.reload();
  await says(elsewhere, 'Your login ended. Log in again to continue.');
});

test('signing up twice leads back into the wallet', async ({ page, alice }) => {
  await later(alice.email, '2 minutes');
  await register(page, alice.email);
  await expect(heading(page, 'Check your email')).toBeVisible();
  const [newest] = await emailsTo(alice.email);
  expect(newest!.Text).toContain('You already have a wallet.');
  await page.goto(await linkTo(alice.email));
  await expect(heading(page, 'Choose a new password')).toBeVisible();
});
