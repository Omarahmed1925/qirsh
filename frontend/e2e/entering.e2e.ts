/** The way into the wallet: where the focus goes, the password field, the placeholder and the pages that say no. */
import type { Page } from '@playwright/test';
import {
  PASSWORD, button, expect, field, heading, inWallet, linkTo, newAddress, openWallet, quiet, says, test, type Person, openPage,
} from './support';

const WALLET = '**/api/wallets/me';
const LINK_CHECK = '**/api/auth/link';
const FAILED = "Your wallet didn't load";

async function newLink(page: Page, address: string) {
  await page.goto('/');
  await field(page, 'Email').fill(address);
  await button(page, 'Email me a link').click();
  await expect(heading(page, 'Check your email')).toBeVisible();
  return linkTo(address);
}
/** Presses "Log in" and doesn't wait for the wallet. */
async function enter(page: Page, { email }: Person) {
  await page.goto('/');
  await button(page, 'Log in').click();
  await field(page, 'Email').fill(email);
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Log in').click();
}
const nothingFocused = async (page: Page) => {
  await quiet(page);
  expect(await page.evaluate(() => document.activeElement === document.body), 'nothing has the focus').toBe(true);
};

// ---------- focus ----------

test('the focus goes to the balance after opening a wallet, and after logging in', async ({ page, alice }) => {
  await page.goto(await newLink(page, newAddress('first')));
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Open wallet').click();
  await expect(heading(page, 'Your balance')).toBeFocused();
  await button(page, 'Log out').click();
  await openWallet(page, alice);
  await expect(heading(page, 'Your balance')).toBeFocused();
});

test("the focus goes to the title when the wallet doesn't load, and to the balance when it does", async ({ page, alice }) => {
  await page.route(WALLET, (route) => route.abort());
  await enter(page, alice);
  await expect(heading(page, FAILED)).toBeFocused();
  await button(page, 'Try again').click();
  await expect(heading(page, FAILED), 'and again').toBeFocused();
  await page.unroute(WALLET);
  await button(page, 'Try again').click();
  await expect(heading(page, 'Your balance')).toBeFocused();
});

test("the focus isn't taken from what the person chose, or after a reload or a refresh", async ({ page, admin }) => {
  let show = () => {};
  const held = new Promise<void>((resolve) => { show = resolve; });
  await page.route(WALLET, async (route) => { await held; await route.continue(); });
  await enter(page, admin);
  await expect(page.getByRole('status', { name: 'Loading your wallet' })).toBeVisible();
  await button(page, 'Dark theme').focus();
  show();
  await inWallet(page);
  await quiet(page);
  await expect(button(page, 'Dark theme')).toBeFocused();
  await page.unroute(WALLET);

  const comeBack = () => Promise.all([
    page.waitForResponse(WALLET), page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))]);
  await page.reload();
  await inWallet(page);
  await nothingFocused(page);
  await comeBack();
  await nothingFocused(page);
  await button(page, 'Add money').focus();
  await comeBack();
  await quiet(page);
  await expect(button(page, 'Add money')).toBeFocused();

  // Back from the admin page is not entering.
  await openPage(page, 'Admin');
  await expect(heading(page, 'Admin')).toBeFocused();
  await page.goBack();
  await inWallet(page);
  await nothingFocused(page);
});

// ---------- the password field ----------

async function showsAndHides(page: Page, path: string, autocomplete: string) {
  const password = field(page, 'Password');
  const toggle = page.locator('.input button');
  const requests: string[] = [];
  page.on('request', (request) => { if (request.url().includes(path)) requests.push(request.url()); });
  await password.fill('S3cret words');
  await expect(password).toHaveAttribute('type', 'password');
  await expect(toggle).toHaveAccessibleName('Show password');
  await expect(toggle).toHaveText('Show');

  await toggle.click();
  await expect(password).toHaveAttribute('type', 'text');
  await expect(password).toHaveValue('S3cret words');
  await expect(password).toHaveAttribute('autocomplete', autocomplete);
  expect(await password.evaluate((input: HTMLInputElement) => [input.spellcheck, input.autocapitalize])).toEqual([false, 'none']);
  await expect(toggle).toHaveAccessibleName('Hide password');
  await expect(toggle).toHaveText('Hide');
  await toggle.click();
  await expect(password).toHaveAttribute('type', 'password');
  await toggle.focus();
  await page.keyboard.press('Enter');
  await expect(password, 'with the keyboard').toHaveAttribute('type', 'text');
  expect(requests, 'nothing was submitted').toEqual([]);

  let whileSending: string | null = null;
  await page.route(`**${path}`, async (route) => {
    whileSending = await password.getAttribute('type');
    await route.abort();
  });
  await password.press('Enter');
  await says(page, "Can't reach Qirsh.");
  expect(whileSending, 'hidden while it is sent').toBe('password');
  await expect(password).toHaveAttribute('type', 'password');
  await expect(password).toHaveValue('S3cret words');
}

test('the password can be shown when logging in', async ({ page, alice }) => {
  await page.goto('/');
  await button(page, 'Log in').click();
  await field(page, 'Email').fill(alice.email);
  await showsAndHides(page, '/api/auth/login', 'current-password');
});

test('the password can be shown when choosing one', async ({ page }) => {
  await page.goto(await newLink(page, newAddress('eye')));
  await expect(heading(page, 'Choose a password')).toBeVisible();
  await showsAndHides(page, '/api/auth/verify', 'new-password');
});

// ---------- the placeholder ----------

test('nothing jumps when "Choose a password" takes the place of its placeholder', async ({ page }) => {
  // Short, so that it fits on one line on a phone.
  const link = await newLink(page, `${Date.now().toString(36).slice(-5)}@a.example`);
  const boxes = (...selectors: string[]) => Promise.all(selectors.map(async (s) => (await page.locator(s).boundingBox())!));
  for (const width of [390, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    let answer = () => {};
    const held = new Promise<void>((resolve) => { answer = resolve; });
    await page.route(LINK_CHECK, async (route) => { await held; await route.continue(); });
    await page.goto('/');
    await page.goto(link);
    await expect(page.getByRole('status', { name: 'Checking your link' })).toBeVisible();
    const shapes = await boxes('.skeleton .title', '.skeleton .input', '.skeleton .button');
    answer();
    await expect(heading(page, 'Choose a password')).toBeVisible();
    const real = await boxes('main h1', 'main .input', 'main [type=submit]');
    for (const [i, what] of ['title', 'field', 'button'].entries()) {
      const [shape, box] = [shapes[i]!, real[i]!];
      const off = [shape.x - box.x, shape.y - box.y, shape.y + shape.height - box.y - box.height];
      if (what !== 'title') off.push(shape.width - box.width);
      expect(Math.max(...off.map(Math.abs)), `${what} at ${width} px`).toBeLessThanOrEqual(8);
    }
    await page.unroute(LINK_CHECK);
  }
});

// ---------- the pages that say no ----------

/** One icon, above the title, that screen readers skip. */
async function hasOneIcon(page: Page, title: string, token: '--danger' | '--primary') {
  await expect(heading(page, title)).toBeVisible();
  const icon = page.locator('main svg');
  await expect(icon).toHaveCount(1);
  await expect(icon).toHaveAttribute('aria-hidden', 'true');
  expect(await icon.evaluate((e) => e.getBoundingClientRect().bottom <= document.querySelector('main h1')!.getBoundingClientRect().top)).toBe(true);
  const color = await page.evaluate((name) => {
    const probe = document.body.appendChild(document.createElement('i'));
    probe.style.color = `var(${name})`;
    const seen = getComputedStyle(probe).color;
    probe.remove();
    return seen;
  }, token);
  await expect(icon).toHaveCSS('color', color);
}

test('every error page has one icon, and only the used link has a friendly one', async ({ page, alice }) => {
  await page.goto(alice.link);
  await hasOneIcon(page, 'This link was already used', '--primary');
  await page.goto(alice.link.slice(0, -10));
  await hasOneIcon(page, "This link doesn't work", '--danger');
  for (const [code, title] of [['LINK_EXPIRED', 'This link has expired'], ['ACCOUNT_SUSPENDED', "You can't use this account"]] as const) {
    await page.route(LINK_CHECK, (route) => route.fulfill({ status: 422, json: { code } }));
    await page.reload();
    await hasOneIcon(page, title, '--danger');
    await page.unroute(LINK_CHECK);
  }
  await page.route(LINK_CHECK, (route) => route.abort());
  await page.reload();
  await hasOneIcon(page, "We couldn't check your link", '--danger');
  await page.route(WALLET, (route) => route.abort());
  await enter(page, alice);
  await hasOneIcon(page, FAILED, '--danger');
});
