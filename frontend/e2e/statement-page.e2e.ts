/** The statement form with only the keyboard, and in every size. */
import type { Locator, Page } from '@playwright/test';
import { fitsEverywhere, setLook } from './looks';
import { addMoney, button, expect, openActivity, quiet, says, test } from './support';

const TOO_LONG = 'This month has more than 10,000 transfers, which is too many for one file.';
const FILE = /\/api\/statements\/.+/;
const MONTHS = /\/api\/statements$/;
const month = (page: Page) => page.getByLabel('Month', { exact: true });
const statement = (page: Page) => page.getByRole('group', { name: 'Download statement' });

async function holdEnter(page: Page) {
  await page.keyboard.down('Enter');
  for (let i = 0; i < 10; i++) {
    await page.waitForTimeout(40);
    await page.keyboard.down('Enter'); // The key is held, so the browser repeats it.
  }
  await page.keyboard.up('Enter');
}

/** Where the text of an element starts, without its padding. */
const textLeft = (element: Element) => {
  const text = document.createRange();
  text.selectNodeContents(element);
  return text.getBoundingClientRect().x;
};

test('with only the keyboard', async ({ page, alice }) => {
  await addMoney(alice, 10);
  await openActivity(page, alice);
  await button(page, 'Download statement').focus();
  await page.keyboard.press('Enter');
  await expect(month(page)).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(button(page, 'Download PDF')).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(button(page, 'Download CSV')).toBeFocused();

  const files: string[] = [];
  page.on('download', (file) => files.push(file.suggestedFilename()));
  await holdEnter(page);
  await says(page, 'as a CSV.');
  await quiet(page);
  expect(files, 'one file for one long press').toHaveLength(1);
  await expect(button(page, 'Download CSV')).toBeFocused();

  await page.keyboard.press('Tab');
  await expect(button(page, 'Close')).toBeFocused();
  await holdEnter(page);
  await expect(button(page, 'Download statement'), 'one long press closes the form and leaves it closed').toBeFocused();
  await expect(statement(page)).toHaveCount(0);
});

test('"Month" shows that it has the focus', async ({ page, alice }) => {
  await addMoney(alice, 10);
  await openActivity(page, alice);
  await button(page, 'Download statement').click();
  await expect(month(page)).toBeFocused();
  // The browser's own dropdown is unseen, so a ring on it wouldn't show. It has to be on the box around it.
  const box = page.locator('.statement .dropdown');
  await expect(box).toHaveCSS('outline-style', 'solid');
  await expect(box).toHaveCSS('outline-width', '3px');
  await page.keyboard.press('Tab');
  await expect(box).toHaveCSS('outline-style', 'none');
  await page.keyboard.press('Shift+Tab');
  await expect(month(page)).toBeFocused();
  await expect(box).toHaveCSS('outline-style', 'solid');
});

test('what came of a download scrolls into view', async ({ page, alice }) => {
  await addMoney(alice, 10);
  await openActivity(page, alice);
  await page.setViewportSize({ width: 390, height: 844 });
  await button(page, 'Download statement').click();
  const pdf = button(page, 'Download PDF'), result = page.locator('.statement .result');
  const bar = page.getByRole('navigation');
  const bottomOf = async (what: Locator) => { const { y, height } = (await what.boundingBox())!; return y + height; };
  /** On a screen that ends just below the button, the message is under the navigation. */
  const pdfAtTheBottom = async () => {
    await page.evaluate(() => scrollTo(0, 0));
    await page.setViewportSize({ width: 390, height: Math.ceil(await bottomOf(pdf) + (await bar.boundingBox())!.height) });
    expect(await bottomOf(result)).toBeGreaterThan((await bar.boundingBox())!.y + 4);
  };
  const canBeRead = () => expect.poll(async () => await bottomOf(result) - (await bar.boundingBox())!.y).toBeLessThanOrEqual(1);
  await page.route(FILE, (route) => route.abort());
  await pdfAtTheBottom();
  await pdf.click();
  await says(page, "Your statement didn't download.");
  await canBeRead();
  await expect(result).toBeInViewport({ ratio: 1 });
  await page.unroute(FILE);

  await pdfAtTheBottom();
  await pdf.click();
  await says(page, 'as a PDF.');
  await canBeRead();
  await expect(result).toBeInViewport({ ratio: 1 });
});

test('nothing moves while a file is prepared', async ({ page, alice }) => {
  await addMoney(alice, 10);
  await openActivity(page, alice);
  await page.route(FILE, () => {}); // never answered
  for (const width of [390, 1440] as const) {
    await setLook(page, { width, theme: 'light', text: 100 });
    await button(page, 'Download statement').click();
    await expect(month(page)).toBeVisible();
    const places = () => statement(page).evaluate((form) => [...form.querySelectorAll('button')]
      .map((b) => { const { x, y, width, height } = b.getBoundingClientRect(); return [x, y + scrollY, width, height]; }));
    const before = await places();
    expect(before[0]![1], 'PDF and CSV are side by side').toBe(before[1]![1]);
    for (const format of ['PDF', 'CSV']) {
      await button(page, `Download ${format}`).click();
      await expect(button(page, `Preparing ${format}`)).toBeVisible();
      expect(await places(), `${format} at ${width} px`).toEqual(before);
      await button(page, 'Close').click();
      await button(page, 'Download statement').click();
      await expect(month(page)).toBeVisible();
    }
    // "Close" has no border, so it's the text that lines up.
    const [close, first] = await Promise.all([button(page, 'Close').evaluate(textLeft), button(page, 'Download PDF').boundingBox()]);
    expect(Math.abs(close - first!.x)).toBeLessThan(2);
    await button(page, 'Close').click();
  }
});

test("a month that ends while the form is open isn't \"so far\" any more", async ({ page, alice }) => {
  await addMoney(alice, 10);
  await openActivity(page, alice);
  await button(page, 'Download statement').click();
  await expect(month(page).locator('option')).toHaveText(/ so far$/);
  await page.clock.setFixedTime(Date.now() + 32 * 24 * 60 * 60 * 1000);
  await expect(month(page).locator('option')).toHaveText(/ \d{4}$/, { timeout: 15_000 });
  await expect(statement(page)).not.toContainText('so far');
});

test('in every size and state', async ({ page, alice }) => {
  await addMoney(alice, 10);
  await openActivity(page, alice);
  await fitsEverywhere(page, button(page, 'Download statement'));

  await page.route(MONTHS, () => {}); // never answered
  await button(page, 'Download statement').click();
  await expect(page.getByRole('status', { name: 'Loading your months' })).toBeVisible();
  await fitsEverywhere(page, statement(page));
  await page.unroute(MONTHS);

  await page.route(MONTHS, (route) => route.abort());
  await page.reload();
  await button(page, 'Download statement').click();
  await says(page, "Your months didn't load.");
  await fitsEverywhere(page, statement(page));
  await page.unroute(MONTHS);
  await button(page, 'Try again').click();
  await expect(month(page)).toBeVisible();
  await fitsEverywhere(page, statement(page));

  await page.route(FILE, (route) => route.abort());
  await button(page, 'Download PDF').click();
  await says(page, "Your statement didn't download.");
  await fitsEverywhere(page, statement(page));
  await page.unroute(FILE);

  // As after a very busy month, which takes too long to make here.
  await page.route(FILE, (route) => route.fulfill({ status: 422, contentType: 'application/problem+json',
    json: { code: 'STATEMENT_TOO_LONG', detail: TOO_LONG } }));
  await button(page, 'Download PDF').click();
  await says(page, `Your statement didn't download. ${TOO_LONG}`);
  await fitsEverywhere(page, statement(page));
  await page.unroute(FILE);

  await button(page, 'Download PDF').click();
  await says(page, 'as a PDF.');
  await fitsEverywhere(page, statement(page));

  await page.route(MONTHS, (route) => route.fulfill({ json: { months: [] } }));
  await button(page, 'Close').click();
  await button(page, 'Download statement').click();
  await says(page, "No money has moved yet, so there's no statement.");
  await fitsEverywhere(page, statement(page));
  await page.unroute(MONTHS);
  await button(page, 'Close').click();
  await button(page, 'Download statement').click();

  await page.route(FILE, () => {}); // never answered
  await button(page, 'Download PDF').click();
  await expect(button(page, 'Preparing PDF')).toBeVisible();
  await fitsEverywhere(page, statement(page));
});
