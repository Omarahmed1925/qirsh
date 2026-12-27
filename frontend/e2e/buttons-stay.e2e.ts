/** A message about the last try never moves a button or a link, and it's in view. */
import type { Page } from '@playwright/test';
import { APP, compose, sql } from './stack';
import {
  PASSWORD, button, expect, field, heading, later, linkTo, newAddress, says, test, type Person,
} from './support';

// A computer's scrollbar takes room, so one that appears can move the buttons too. Playwright hides it.
test.use({ launchOptions: { ignoreDefaultArgs: ['--hide-scrollbars'] } });

const OFFLINE = "Can't reach Qirsh. Check your connection and try again.";
const TOO_MANY_EMAILS = 'We already sent an email. Check your inbox and spam, or try again in 1 minute.';
const TOO_MANY_LOGINS = 'Too many wrong passwords. Try again in 15 minutes.';
const NOT_SENT = "We couldn't send the email. Try again.";
const WRONG = 'The email or password is wrong.';
const UNCHECKED = 'We need to check that this email is yours. Open the link we send you, then choose a new password.';

/** Where every button and link is on the page, whatever the scroll position. New ones don't count. */
const positions = (page: Page) => page.locator('.side button').evaluateAll((all) => all.map((e) => {
  const { x, y } = e.getBoundingClientRect();
  return `${e.textContent} at ${Math.round(x + scrollX)}, ${Math.round(y + scrollY)}`;
}));

async function staysPut(page: Page, message: string, action: () => Promise<void>) {
  const before = await positions(page);
  await action();
  const shown = page.locator('main .banner', { hasText: message });
  await expect(shown).toBeVisible();
  await expect(shown).toHaveText(message);
  await expect(page.locator('main [aria-disabled]')).toHaveCount(0);
  expect(await positions(page), `where they were before "${message}"`).toEqual(expect.arrayContaining(before));
  await expect(shown).toBeInViewport({ ratio: 1 });
}
async function offline(page: Page, path: string, action: () => Promise<void>) {
  await page.route(`**/api/auth/${path}`, (route) => route.abort());
  await staysPut(page, OFFLINE, action);
  await page.unroute(`**/api/auth/${path}`);
}
async function openLogin(page: Page) {
  await page.goto('/');
  await button(page, 'Log in').click();
  await expect(heading(page, 'Log in to your wallet')).toBeVisible();
}
async function tryToLogIn(page: Page, { email }: Person, password: string) {
  await field(page, 'Email').fill(email);
  await field(page, 'Password').fill(password);
  await button(page, 'Log in').click();
}

for (const width of [390, 1440]) {
  test.describe(`at ${width} px`, () => {
    test.use(width === 390 ? { viewport: { width, height: 844 }, isMobile: true, hasTouch: true } : { viewport: { width, height: 900 } });

    test('logging in', async ({ page, alice }) => {
      await openLogin(page);
      await staysPut(page, WRONG, () => tryToLogIn(page, alice, 'wrong password'));
      await offline(page, 'login', () => button(page, 'Log in').click());
      for (let tries = 2; tries <= 4; tries++) {
        await staysPut(page, WRONG, () => button(page, 'Log in').click());
      }
      await staysPut(page, TOO_MANY_LOGINS, () => button(page, 'Log in').click());
    });

    test('logging in after the login ended', async ({ page, alice }) => {
      await page.goto('/');
      await page.evaluate((token) => sessionStorage.setItem('qirsh.token', token), `${alice.token}x`); // The server refuses it.
      await page.goto('/');
      const ended = page.getByText('Your login ended. Log in again to continue.');
      await expect(ended).toBeVisible();
      await staysPut(page, WRONG, () => tryToLogIn(page, alice, 'wrong password'));
      await expect(ended, 'it stays at the top').toBeVisible();
      expect((await ended.boundingBox())!.y).toBeLessThan((await field(page, 'Email').boundingBox())!.y);
    });

    test('logging in before the address was checked', async ({ page, alice }) => {
      await sql(`update users set email_verified_at = null where email = '${alice.email}'`);
      await openLogin(page);
      await staysPut(page, UNCHECKED, () => tryToLogIn(page, alice, PASSWORD));
      const link = button(page, 'Email me a link');
      await expect(link, 'its button comes with it').toBeInViewport({ ratio: 1 });
      await offline(page, 'register', () => link.click());
      await staysPut(page, TOO_MANY_EMAILS, () => link.click());
      await says(page, UNCHECKED);
    });

    test('asking for an email', async ({ page }) => {
      const address = newAddress('sara');
      await page.goto('/');
      await field(page, 'Email').fill(address);
      await offline(page, 'register', () => button(page, 'Email me a link').click());
      await button(page, 'Email me a link').click();
      await expect(heading(page, 'Check your email')).toBeVisible();

      await staysPut(page, TOO_MANY_EMAILS, () => button(page, 'Send it again').click());
      await offline(page, 'register', () => button(page, 'Send it again').click());
      await later(address, '2 minutes');
      await staysPut(page, 'We sent it again.', () => button(page, 'Send it again').click());
      await later(address, '2 minutes');
      try {
        await compose('stop --timeout 1 mailpit');
        await staysPut(page, NOT_SENT, () => button(page, 'Send it again').click());
        await button(page, 'Use a different email').click();
        await staysPut(page, NOT_SENT, () => button(page, 'Email me a link').click());
      } finally {
        await compose('up --detach --wait mailpit');
      }
      // The last one that was sent is two minutes old, so this sends one, and the next is too soon.
      await button(page, 'Email me a link').click();
      await expect(heading(page, 'Check your email')).toBeVisible();
      await button(page, 'Use a different email').click();
      await staysPut(page, TOO_MANY_EMAILS, () => button(page, 'Email me a link').click());
    });

    test('choosing a password', async ({ page }) => {
      const address = newAddress('lina');
      await page.goto('/');
      await field(page, 'Email').fill(address);
      await button(page, 'Email me a link').click();
      await expect(heading(page, 'Check your email')).toBeVisible();
      const link = await linkTo(address);
      expect(link).toContain(APP);
      await page.goto(link);
      await field(page, 'Password').fill(PASSWORD);
      await offline(page, 'verify', () => button(page, 'Open wallet').click());
    });
  });
}
