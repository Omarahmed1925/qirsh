/** Two-step login with an authenticator app, and logging out other devices. */
import { createHmac } from 'node:crypto';
import type { Page } from '@playwright/test';
import { fitsEverywhere } from './looks';
import { sql } from './stack';
import {
  PASSWORD, button, expect, field, heading, inWallet, later, linkTo, openWallet, says, test, toast, type Person,
} from './support';

/** What an authenticator app shows for this key, now or `later` steps of 30 seconds from now (RFC 6238). */
function codeOf(key: string, later = 0) {
  const bits = [...key.replace(/\s/g, '')].map((c) => 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(c).toString(2).padStart(5, '0')).join('');
  const secret = Buffer.from(bits.match(/.{8}/g)!.map((byte) => parseInt(byte, 2)));
  const step = Buffer.alloc(8);
  step.writeBigInt64BE(BigInt(Math.floor(Date.now() / 30_000) + later));
  const hash = createHmac('sha1', secret).update(step).digest();
  return String((hash.readUInt32BE(hash[19]! & 15) & 0x7fffffff) % 1_000_000).padStart(6, '0');
}

const codeField = (page: Page) => page.getByLabel('Code', { exact: true });
const openAccount = async (page: Page) => {
  await page.locator('a.account').click();
  await expect(heading(page, 'Your account')).toBeFocused();
};

/** Returns the app's key and the recovery codes. */
async function turnOn(page: Page) {
  await openAccount(page);
  await button(page, 'Turn on').click();
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Continue').click();
  await expect(page.getByRole('heading', { name: 'Add Qirsh to your app' })).toBeFocused();
  const key = await page.locator('.key').innerText();
  await codeField(page).fill(codeOf(key));
  await button(page, 'Turn on').click();
  await expect(page.getByRole('heading', { name: 'Save your recovery codes' })).toBeFocused();
  const codes = await page.locator('.codes li').allInnerTexts();
  expect(codes).toHaveLength(10);
  return { key, codes };
}

async function enterPassword(page: Page, person: Person) {
  await field(page, 'Email').fill(person.email);
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Log in').click();
}

test('turned on, a login takes a code from the app', async ({ page, alice }) => {
  await openWallet(page, alice);
  const { key } = await turnOn(page);
  await button(page, 'I saved them').click();
  await expect(toast(page)).toContainText('Two-step login is on');
  await says(page, 'Recovery codes left: 10');

  await button(page, 'Log out').first().click();
  await button(page, 'Log in').click();
  await enterPassword(page, alice);
  await expect(codeField(page)).toBeFocused();
  await button(page, 'Log in').click();
  await says(page, 'Enter the code from your authenticator app.');
  await codeField(page).fill('000 000 0');
  await button(page, 'Log in').click();
  await says(page, 'This code is wrong or was already used. Enter the newest one.');
  await expect(codeField(page)).toBeFocused();
  await fitsEverywhere(page);
  await codeField(page).fill(codeOf(key, 1));
  await page.keyboard.press('Enter');
  await inWallet(page);
});

test('without the phone, a recovery code opens the wallet, and two-step login can be turned off', async ({ page, alice }) => {
  await openWallet(page, alice);
  const { codes } = await turnOn(page);
  await button(page, 'I saved them').click();
  await button(page, 'Log out').first().click();
  await button(page, 'Log in').click();
  await enterPassword(page, alice);
  await button(page, "Don't have your phone?").click();
  await page.getByLabel('Recovery code').fill(codes[0]!);
  await button(page, 'Log in').click();
  await inWallet(page);

  await openAccount(page);
  await says(page, 'Recovery codes left: 9');
  await button(page, 'Turn off').click();
  await field(page, 'Password').fill('not my password');
  await button(page, "Don't have your phone?").click();
  await page.getByLabel('Recovery code').fill(codes[1]!);
  await button(page, 'Turn off').click();
  await says(page, "This isn't your password.");
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Turn off').click();
  await expect(toast(page)).toContainText('Two-step login is off');
  await expect(button(page, 'Turn on')).toBeVisible();
});

test('a new password by email takes a code too', async ({ page, alice }) => {
  await openWallet(page, alice);
  const { key } = await turnOn(page);
  await sql(`update two_step set confirmed_at = confirmed_at - interval '4 days'
    where user_id = (select id from users where email = '${alice.email}')`);
  await button(page, 'Log out').first().click();
  await later(alice.email, '2 minutes');
  await field(page, 'Email').fill(alice.email);
  await button(page, 'Email me a link').click();
  await expect(heading(page, 'Check your email')).toBeVisible();
  await expect.poll(() => linkTo(alice.email)).not.toBe(alice.link);
  await page.goto(await linkTo(alice.email));
  await expect(heading(page, 'Choose a new password')).toBeVisible();
  await field(page, 'Password').fill('battery staple');
  await button(page, 'Save and open wallet').click();
  await says(page, 'Enter the code from your authenticator app.');
  await fitsEverywhere(page);
  await codeField(page).fill(codeOf(key, 1));
  await button(page, 'Save and open wallet').click();
  await inWallet(page);
});

test('another device can be logged out, and hears of it by itself', async ({ page, otherContext, alice }) => {
  const other = await otherContext.newPage();
  await openWallet(other, alice);
  await openWallet(page, alice);
  await openAccount(page);
  const devices = page.locator('.devices li');
  await expect(devices).toHaveCount(3); // the third one is from opening the account
  await expect(devices.first()).toContainText('This device');
  await devices.nth(1).getByRole('button').click();
  await expect(devices).toHaveCount(2);
  await expect(toast(page)).toContainText('Logged out');
  // It asks for news every 10 seconds.
  await expect(other.getByText('Your login ended. Log in again to continue.')).toBeVisible({ timeout: 20_000 });
});

test('logging out ends the login on the server too', async ({ page, alice }) => {
  await openWallet(page, alice);
  await openAccount(page);
  const open = () => sql(`select count(*) from logins l join users u on u.id = l.user_id where u.email = '${alice.email}' and ended_at is null`);
  expect(await open()).toBe('2');
  await button(page, 'Log out').first().click();
  await expect.poll(open).toBe('1');
});

test('the account page in every size', async ({ page, alice }) => {
  await openWallet(page, alice);
  await openAccount(page);
  await fitsEverywhere(page);
  await button(page, 'Turn on').click();
  await button(page, 'Continue').click();
  await says(page, 'Enter your password.');
  await fitsEverywhere(page, page.locator('.check'));
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Continue').click();
  const key = await page.locator('.key').innerText();
  await fitsEverywhere(page, page.locator('.key'));
  await codeField(page).fill(codeOf(key));
  await button(page, 'Turn on').click();
  await fitsEverywhere(page, page.locator('.codes'));
  await button(page, 'I saved them').click();
  await button(page, 'Turn off').click();
  await fitsEverywhere(page, page.locator('.check'));
});
