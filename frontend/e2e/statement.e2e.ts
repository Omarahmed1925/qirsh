/** Downloading a month's statement. Runs in all three browsers, because each saves files in its own way. */
import { readFile } from 'node:fs/promises';
import type { Page } from '@playwright/test';
import {
  addMoney, button, expect, inWallet, logIn, openWallet, quiet, says, sendMoney, test, type Person,
} from './support';
import { sql } from './stack';

const FILE = /\/api\/statements\/.+/;
const MONTHS = /\/api\/statements$/;
const HEADER = 'Date,Time,Description,Money in (EGP),Money out (EGP),Balance (EGP)\r\n';
const NO_CONNECTION = "Can't reach Qirsh. Check your connection and try again.";

const month = (page: Page) => page.getByLabel('Month', { exact: true });
const openButton = (page: Page) => button(page, 'Download statement');
async function openForm(page: Page, person: Person) {
  await openWallet(page, person);
  await openButton(page).click();
  await expect(month(page)).toBeFocused();
}

/** "2026-12" and "December 2026", so many months ago in Cairo. */
function monthsAgo(count: number) {
  const [year, number] = new Date().toLocaleDateString('en-CA', { timeZone: 'Africa/Cairo' }).split('-').map(Number);
  const date = new Date(Date.UTC(year!, number! - 1 - count, 1));
  return {
    value: date.toISOString().slice(0, 7),
    name: date.toLocaleDateString('en-GB', { month: 'long', year: 'numeric', timeZone: 'UTC' }),
  };
}

/** Money added at a time in the past, in Cairo. The API can't do this, so it's the rows that the API would write. */
const addedMoneyAt = (person: Person, pounds: number, time: string, times = 1) => sql(`
  with moved as (
      insert into transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)
      select s.id, w.id, ${pounds * 100}, gen_random_uuid(), timestamp '${time}' at time zone 'Africa/Cairo'
      from generate_series(1, ${times}), wallets s, wallets w join users u on u.id = w.user_id
      where s.type = 'SYSTEM' and u.email = '${person.email}'
      returning *),
    entries as (
      insert into ledger_entries (transfer_id, wallet_id, direction, amount, created_at)
      select id, from_wallet_id, 'DEBIT', amount, created_at from moved
      union all select id, to_wallet_id, 'CREDIT', amount, created_at from moved)
  update wallets w set balance = balance + case when w.id = from_wallet_id then -total else total end
  from (select from_wallet_id, to_wallet_id, sum(amount) total from moved group by 1, 2) sums
  where w.id in (from_wallet_id, to_wallet_id)`);

/** What this page asks for and what it saves. */
function watch(page: Page) {
  const seen = { requests: [] as string[], files: [] as string[] };
  page.on('request', (request) => { if (FILE.test(request.url())) seen.requests.push(request.url().split('/api')[1]!); });
  page.on('download', (file) => seen.files.push(file.suggestedFilename()));
  return seen;
}

/** Holds back the file until the function it returns is called. */
async function holdFile(page: Page): Promise<() => Promise<void>> {
  let release!: () => void;
  const released = new Promise<void>((resolve) => { release = resolve; });
  await page.route(FILE, async (route) => {
    await released;
    await route.continue().catch(() => {}); // The page may have cancelled it.
  });
  return async () => {
    release();
    await page.unroute(FILE);
  };
}

test('a month as a CSV and as a PDF', async ({ page, alice, bob }) => {
  const now = monthsAgo(0), between = monthsAgo(1), first = monthsAgo(2);
  await addedMoneyAt(alice, 1250, `${first.value}-05 14:30`);
  await sendMoney(alice, bob, 200);
  const seen = watch(page);
  await openForm(page, alice);
  await expect(month(page).locator('option')).toHaveText([`${now.name} so far`, between.name, first.name]);
  await expect(month(page)).toHaveValue(now.value);
  const region = await page.locator('.statement [role=status]').elementHandle();

  await month(page).selectOption(first.value);
  const csv = page.waitForEvent('download');
  await button(page, 'Download CSV').click();
  expect((await csv).suggestedFilename()).toBe(`qirsh-statement-${first.value}.csv`);
  expect(await readFile(await (await csv).path(), 'utf8'))
    .toBe(`${HEADER}${first.value}-05,14:30,Added money,1250.00,,1250.00\r\n`);
  await says(page, `Downloaded ${first.name} as a CSV.`);
  expect(await region!.textContent(), 'in a region that was there before, so it is announced')
    .toContain(`Downloaded ${first.name} as a CSV.`);

  const pdf = page.waitForEvent('download');
  await button(page, 'Download PDF').click();
  expect((await pdf).suggestedFilename()).toBe(`qirsh-statement-${first.value}.pdf`);
  const bytes = await readFile(await (await pdf).path());
  expect(bytes.subarray(0, 5).toString('latin1')).toBe('%PDF-');
  expect(bytes.subarray(-8).toString('latin1'), 'the end of the file').toContain('%%EOF');
  await says(page, `Downloaded ${first.name} as a PDF.`);
  expect(seen.requests).toEqual([`/statements/${first.value}?format=csv`, `/statements/${first.value}?format=pdf`]);
});

test('two quick presses are one request', async ({ page, alice }) => {
  await addMoney(alice, 10);
  const seen = watch(page);
  await openForm(page, alice);
  await button(page, 'Download PDF').dblclick();
  await says(page, 'as a PDF.');
  await quiet(page);
  expect([seen.requests.length, seen.files.length], 'a double click').toEqual([1, 1]);

  const release = await holdFile(page);
  await button(page, 'Download CSV').click();
  await expect(button(page, 'Preparing CSV')).toBeVisible();
  await expect(button(page, 'Download PDF')).toBeDisabled();
  await button(page, 'Preparing CSV').click({ force: true });
  await button(page, 'Preparing CSV').press('Enter');
  await release();
  await says(page, 'as a CSV.');
  await quiet(page);
  expect([seen.requests.length, seen.files.length], 'pressed again while it was prepared').toEqual([2, 2]);
});

test.describe('nothing is saved', () => {
  const ways: [string, (page: Page, bob: Person) => Promise<unknown>][] = [
    ['when the form is closed first', (page) => button(page, 'Close').click()],
    ['when the person logs out first', (page) => button(page, 'Log out').click()],
    ['when someone else logs in meanwhile', async (page, bob) => {
      await button(page, 'Log out').click();
      await logIn(page, bob);
    }],
  ];
  for (const [when, act] of ways) {
    test(when, async ({ page, alice, bob }) => {
      await addMoney(alice, 10);
      const seen = watch(page);
      await openForm(page, alice);
      const release = await holdFile(page);
      await button(page, 'Download PDF').click();
      await expect(button(page, 'Preparing PDF')).toBeVisible();
      await act(page, bob);
      await release();
      await quiet(page);
      expect([seen.requests.length, seen.files.length]).toEqual([1, 0]);
    });
  }

  test('when the login has ended, and the login page opens', async ({ page, alice }) => {
    await addMoney(alice, 10);
    const seen = watch(page);
    await openForm(page, alice);
    await sql(`update users set status = 'SUSPENDED' where email = '${alice.email}'`);
    await button(page, 'Download PDF').click();
    await says(page, 'Your login ended. Log in again to continue.');
    expect(seen.files).toEqual([]);
  });
});

test('what fails can be tried again', async ({ page, alice }) => {
  await addMoney(alice, 10);
  const seen = watch(page);
  await openWallet(page, alice);
  await page.route(MONTHS, (route) => route.abort());
  await openButton(page).click();
  await says(page, `Your months didn't load. ${NO_CONNECTION}`);
  await page.unroute(MONTHS);
  await button(page, 'Try again').click();
  await expect(month(page)).toBeFocused();

  await page.route(FILE, (route) => route.abort());
  await button(page, 'Download CSV').click();
  await expect(page.locator('.statement [role=alert]')).toHaveText(`Your statement didn't download. ${NO_CONNECTION}`);
  expect(seen.files).toEqual([]);
  await page.unroute(FILE);
  await button(page, 'Download CSV').click();
  await says(page, `Downloaded ${monthsAgo(0).name} as a CSV.`);
  await expect(page.locator('.statement [role=alert]')).toBeEmpty();
});

test('a refusal says why in the form, and the next try can work', async ({ page, alice }) => {
  const last = monthsAgo(1);
  await addedMoneyAt(alice, 0.01, `${last.value}-05 14:30`, 10_001);
  await addMoney(alice, 10);
  const seen = watch(page);
  await openForm(page, alice);
  await month(page).selectOption(last.value);
  await button(page, 'Download PDF').click();
  const alert = page.locator('.statement [role=alert]');
  await expect(alert).toHaveText("Your statement didn't download. "
    + 'This month has more than 10,000 transfers, which is too many for one file.');
  expect(seen.files).toEqual([]);

  await month(page).selectOption(monthsAgo(0).value);
  await expect(alert).toBeEmpty();
  await button(page, 'Download PDF').click();
  await says(page, `Downloaded ${monthsAgo(0).name} as a PDF.`);
});

test("there's nothing to download until something has moved", async ({ page, alice }) => {
  await openWallet(page, alice);
  await says(page, 'Nothing has moved yet.');
  await expect(openButton(page)).toHaveCount(0);
  await addMoney(alice, 10);
  await page.reload();
  await inWallet(page);
  await expect(openButton(page)).toBeVisible();
});
