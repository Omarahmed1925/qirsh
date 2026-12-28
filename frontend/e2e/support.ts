/** What the browser tests share: people with wallets, their emails, the money forms, and checks after every test. */
import { randomUUID } from 'node:crypto';
import { expect, test as base, type BrowserContext, type Page } from '@playwright/test';
import { API, MAILPIT, sql } from './stack';

export { expect };
export const PASSWORD = 'correct horse';

// ---------- people ----------

export interface Person {
  email: string;
  /** The link that opened the account. It's used up. */
  link: string;
  token: string;
}

/** An address nobody has used. The API sends one address at most one email a minute, so no two tests share one. */
export const newAddress = (name: string) => `${name}.${randomUUID().slice(0, 8)}@example.com`;

interface Email { Text: string }

/** Newest first. */
export async function emailsTo(address: string): Promise<Email[]> {
  const search = await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${address}"`)}`);
  const { messages } = await search.json() as { messages: { ID: string }[] };
  return Promise.all(messages.map(async ({ ID }) => (await fetch(`${MAILPIT}/api/v1/message/${ID}`)).json() as Promise<Email>));
}

export async function linkTo(address: string): Promise<string> {
  const [newest] = await emailsTo(address);
  const link = /http\S+#verify=\S+/.exec(newest?.Text ?? '')?.[0];
  if (!link) throw new Error(`No link was sent to ${address}`);
  return link;
}

async function post<T>(path: string, body: unknown, headers: Record<string, string> = {}): Promise<T> {
  const response = await fetch(API + path, {
    method: 'POST', headers: { 'Content-Type': 'application/json', ...headers }, body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error(`${path} answered ${response.status}: ${await response.text()}`);
  return response.json() as Promise<T>;
}

/** Opens an account and its wallet through the API, for tests that are about something else. */
async function openAccount(name: string): Promise<Person> {
  const email = newAddress(name);
  await post('/auth/register', { email });
  const link = await linkTo(email);
  const { accessToken } = await post<{ accessToken: string }>('/auth/verify',
    { token: link.split('#verify=')[1], password: PASSWORD });
  return { email, link, token: accessToken };
}

/** Adds money through the API, as the app does. */
export async function addMoney(person: Person, pounds: number) {
  await post('/wallets/me/top-up', { amount: pounds * 100 },
    { Authorization: `Bearer ${person.token}`, 'Idempotency-Key': randomUUID() });
}

/** Pays through the API. Returns the transfer's number. */
export async function sendMoney(from: Person, to: Person, pounds: number): Promise<number> {
  const { id } = await post<{ id: number }>('/transfers', { toEmail: to.email, amount: pounds * 100 },
    { Authorization: `Bearer ${from.token}`, 'Idempotency-Key': randomUUID() });
  return id;
}

/** Asks through the API. */
export const askFor = (from: Person, payer: Person, pounds: number) =>
  post('/requests', { fromEmail: payer.email, amount: pounds * 100 }, { Authorization: `Bearer ${from.token}` });

/** The only way to become an admin, or to stop being one. It ends the login, so the person's `token` no longer works. */
export const setRole = (person: Person, role: 'ADMIN' | 'USER') =>
  sql(`update users set role = '${role}' where email = '${person.email}'`);

/** In whole piasters, from the database. */
export const balanceOf = async (person: Person) => Number(await sql(
  `select w.balance from wallets w join users u on u.id = w.user_id where u.email = '${person.email}'`));

/** Makes time pass for the emails sent to an address. */
export const later = (address: string, time: string) =>
  sql(`update sent_emails set sent_at = sent_at - interval '${time}' where email = '${address}'`);

// ---------- every test ----------

interface Options {
  /**
   * Whether the browser may draw the 3D coin. If not, the app shows a flat picture of it, and all else is the same. Off in
   * most tests, because CI has no graphics card, and drawing it there takes up to 10 seconds each time a page opens.
   */
  webgl: boolean;
}

interface Fixtures {
  /** Checked after every test, passed or failed: all balances add up to zero. */
  books: void;
  /** Uncaught errors in any page. One is enough to fail the test. */
  pageErrors: string[];
  /** The Idempotency-Key of every payment that left the browser, from any tab. */
  keys: string[];
  /** Another browser session, with its own storage and logins. */
  otherContext: BrowserContext;
  alice: Person;
  bob: Person;
  carol: Person;
  /** Has a wallet too. The `token` is from before the role changed. */
  admin: Person;
}

async function prepare(context: BrowserContext, pageErrors: string[], webgl: boolean) {
  context.on('weberror', (e) => pageErrors.push(e.error().message));
  if (!webgl) {
    await context.addInitScript(() => {
      const getContext = HTMLCanvasElement.prototype.getContext;
      HTMLCanvasElement.prototype.getContext = function (this: HTMLCanvasElement, type: string, ...rest: unknown[]) {
        return type.startsWith('webgl') ? null : Reflect.apply(getContext, this, [type, ...rest]);
      } as typeof getContext;
    });
  }
  return context;
}

export const test = base.extend<Options & Fixtures>({
  webgl: [false, { option: true }],
  books: [async ({}, use) => {
    await use();
    expect(await sql('select sum(balance) from wallets'), 'the sum of all balances').toBe('0');
  }, { auto: true }],
  pageErrors: [async ({}, use) => {
    const errors: string[] = [];
    await use(errors);
    expect(errors, 'uncaught errors in the page').toEqual([]);
  }, { auto: true }],
  context: async ({ context, pageErrors, webgl }, use) => use(await prepare(context, pageErrors, webgl)),
  otherContext: async ({ browser, pageErrors, webgl }, use) => {
    const context = await prepare(await browser.newContext(), pageErrors, webgl);
    await use(context);
    await context.close();
  },
  keys: async ({ context }, use) => {
    const keys: string[] = [];
    context.on('request', (request) => {
      const key = request.headers()['idempotency-key'];
      if (key) keys.push(key);
    });
    await use(keys);
  },
  alice: async ({}, use) => use(await openAccount('alice')),
  bob: async ({}, use) => use(await openAccount('bob')),
  carol: async ({}, use) => use(await openAccount('carol')),
  admin: async ({}, use) => {
    const admin = await openAccount('mona');
    await setRole(admin, 'ADMIN');
    await use(admin);
  },
});

// ---------- the app ----------

export const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
export const field = (page: Page, label: 'Email' | 'Password' | 'To' | 'Amount' | 'Reason' | 'Note' | 'From' | 'Name' | 'Split with' | 'Whole bill' | 'Goal') => page.getByLabel(label, { exact: true });
export const heading = (page: Page, name: string) => page.getByRole('heading', { level: 1, name, exact: true });
type AppPage = 'Wallet' | 'Activity' | 'Requests' | 'Jars' | 'Admin';
export const pageLink = (page: Page, name: AppPage) => page.getByRole('navigation').getByRole('link', { name: new RegExp(`^${name}`) });
/** Opens another page with the navigation. */
export const openPage = (page: Page, name: AppPage) => pageLink(page, name).click();
export const form = (page: Page) => page.locator('.money-form');
export const submitButton = (page: Page) => page.locator('.money-form button[type=submit]');
export const toast = (page: Page) => page.locator('.toast');
export const activity = (page: Page) => page.locator('.activity');
/** The line under the amount: a hint or an error. */
export const amountNote = (page: Page) => page.locator('.money-form .field', { has: page.locator('[name=amount]') }).locator('.note');

export const says = (page: Page, text: string) => expect(page.getByText(text)).toBeVisible();
export const inWallet = (page: Page) => expect(heading(page, 'Your balance')).toBeVisible();
export const showsBalance = (page: Page, amount: string) =>
  expect(page.locator('.balance .sr-only')).toHaveText(`You have ${amount} EGP`);

export async function reload(page: Page) {
  await page.reload();
  await inWallet(page);
}

/** From the page that opens for someone who isn't logged in. */
export async function logIn(page: Page, person: Person) {
  await button(page, 'Log in').click();
  await field(page, 'Email').fill(person.email);
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Log in').click();
  await inWallet(page);
}
export async function openWallet(page: Page, person: Person) {
  await page.goto('/');
  await logIn(page, person);
}
/** With the statements and everything that moved. */
export async function openActivity(page: Page, person: Person) {
  await openWallet(page, person);
  await openPage(page, 'Activity');
  await expect(heading(page, 'Activity')).toBeFocused();
}
export async function logOutAndIn(page: Page, person: Person) {
  await button(page, 'Log out').click();
  await logIn(page, person);
}

/** Opens the form if it's closed and fills it in. Without `to`, it's the one that adds money. */
export async function fillIn(page: Page, pounds: number, to?: Person) {
  if (!await form(page).isVisible()) await button(page, to ? 'Send money' : 'Add money').click();
  if (to) await field(page, 'To').fill(to.email);
  await field(page, 'Amount').fill(String(pounds));
}
export async function pay(page: Page, pounds: number, to?: Person) {
  await fillIn(page, pounds, to);
  await submitButton(page).click();
}

/** Logs in as an admin and opens the admin page, with only one person's transfers. */
export async function openAdmin(page: Page, admin: Person, about: Person) {
  await openWallet(page, admin);
  await openPage(page, 'Admin');
  await expect(heading(page, 'Admin')).toBeVisible();
  await findTransfers(page, about.email);
}
export async function findTransfers(page: Page, email: string) {
  await field(page, 'Email').fill(email);
  await button(page, 'Find transfers').click();
}
/** A transfer on the admin page. */
export const row = (page: Page, id: number) =>
  page.locator('.transfers li', { has: page.locator('.when', { hasText: new RegExp(`^#${id},`) }) });
export const reverseButton = (page: Page, id: number) => button(page, `Reverse #${id}`);
/** Says why and reverses, in the question that is open. */
export async function confirmReversal(page: Page, pounds: string) {
  await field(page, 'Reason').fill('Sent twice by mistake');
  await button(page, `Reverse ${pounds} EGP`).click();
}
export const REVERSAL = /\/api\/admin\/transfers\/\d+\/reverse$/;

export const NO_ANSWER = "We didn't hear back. Try again";
export const alreadySent = (pounds: number) =>
  `Your earlier ${pounds}.00 EGP had already gone through, so nothing more was moved. To pay again, send it once more.`;
/** The same, when the balance no longer covers it. */
export const alreadySentAddFirst = (pounds: number) =>
  `Your earlier ${pounds}.00 EGP had already gone through, so nothing more was moved. To pay again, add money first, then send it once more.`;
export const alreadyAdded = (pounds: number) =>
  `Your earlier ${pounds}.00 EGP had already gone through, so nothing more was moved. To add more, add it once more.`;
export const KEY_REJECTED =
  "We couldn't repeat your earlier try, and nothing was moved just now. Check your activity, then try again.";

/** Both ways to pay. Nothing else the app asks for ends like this, except the list of transfers, which is a GET. */
export const PAYMENT = /\/api\/(transfers|wallets\/me\/top-up)$/;
export const TRANSFER_LIST = /\/api\/transfers\?/;

/** The payment that `action` makes either never arrives, or arrives and its answer never comes back. */
export async function losing(page: Page, lost: 'the answer' | 'the request', action: () => Promise<void>, path = PAYMENT) {
  await page.route(path, async (route) => {
    if (lost === 'the answer') await route.fetch();
    await route.abort();
  });
  await action();
  await says(page, path === PAYMENT ? NO_ANSWER : "We didn't hear back.");
  await page.unroute(path);
}

/** Holds back every request like this one. The function it returns lets them all go on, or makes them all fail. */
export async function holdBack(page: Page, path: RegExp): Promise<(how: 'continue' | 'abort') => void> {
  let end!: (how: 'continue' | 'abort') => void;
  const ended = new Promise<'continue' | 'abort'>((resolve) => { end = resolve; });
  await page.route(path, async (route) => route[await ended]());
  return end;
}

/** What the app keeps in this browser about unconfirmed payments: names and keys. */
export const storedKeys = (page: Page) =>
  page.evaluate(() => Object.entries(localStorage).filter(([name]) => name.startsWith('qirsh.')).sort());

/** Replaces every stored key with text that isn't one. */
export const damageKeys = (page: Page) => page.evaluate(() => {
  for (const name of Object.keys(localStorage)) if (name.startsWith('qirsh.unconfirmed.')) localStorage.setItem(name, 'abc');
});

/** From now on, until the page is loaded again, the browser can't save a payment's key. */
export const blockSaving = (page: Page) => page.evaluate(() => {
  const save = Storage.prototype.setItem;
  Storage.prototype.setItem = function (name, value) {
    if (name.startsWith('qirsh.unconfirmed')) throw new DOMException('full', 'QuotaExceededError');
    save.call(this, name, value);
  };
});

/** Long enough to see that nothing happens. To wait for something that does happen, expect it instead. */
export const quiet = (page: Page) => page.waitForTimeout(500);
