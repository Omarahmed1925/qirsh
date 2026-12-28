/** The pages after the login: getting around, on a computer and on a phone. */
import { fitsEverywhere, setLook } from './looks';
import {
  activity, addMoney, button, expect, fillIn, form, heading, inWallet, logOutAndIn, openPage, openWallet, pageLink, says, test,
} from './support';

test('the navigation opens a page, says which one is open, and Back works', async ({ page, alice }) => {
  await addMoney(alice, 20);
  await openWallet(page, alice);
  await expect(pageLink(page, 'Wallet')).toHaveAttribute('aria-current', 'page');
  await openPage(page, 'Activity');
  await expect(heading(page, 'Activity')).toBeFocused();
  await expect(pageLink(page, 'Activity')).toHaveAttribute('aria-current', 'page');
  await expect(pageLink(page, 'Wallet')).not.toHaveAttribute('aria-current');
  await expect(activity(page).locator('li')).toHaveCount(1);
  await expect(page.locator('.stage'), 'the coin is only in the wallet').toBeHidden();
  await page.reload();
  await expect(heading(page, 'Activity'), 'the page has an address of its own').toBeVisible();
  await page.goBack();
  await inWallet(page);
  await expect(page.locator('.stage')).toBeVisible();
  await expect(pageLink(page, 'Admin')).toHaveCount(0);
});

test('a form that was left open is closed when the person comes back', async ({ page, alice, bob }) => {
  await addMoney(alice, 20);
  await openWallet(page, alice);
  await fillIn(page, 5, bob);
  await openPage(page, 'Activity');
  await expect(form(page)).toHaveCount(0);
  await openPage(page, 'Wallet');
  await expect(form(page)).toHaveCount(0);
  await expect(button(page, 'Send money')).toBeVisible();
});

test('the next person starts in their wallet', async ({ page, alice, bob }) => {
  await openWallet(page, alice);
  await openPage(page, 'Activity');
  await logOutAndIn(page, bob);
  await expect(pageLink(page, 'Wallet')).toHaveAttribute('aria-current', 'page');
});

test('the wallet shows the newest transfers, and the activity page all of them', async ({ page, alice }) => {
  for (let i = 1; i <= 14; i++) await addMoney(alice, i);
  await openWallet(page, alice);
  await expect(activity(page).locator('li')).toHaveCount(6);
  await page.getByRole('link', { name: 'See all' }).click();
  await expect(activity(page).locator('li')).toHaveCount(12);
  await page.route(/\/api\/transfers\?page=1/, (route) => route.abort());
  await button(page, 'Show older').click();
  await says(page, "Older transfers didn't load.");
  await page.unroute(/\/api\/transfers\?page=1/);
  await button(page, 'Try again').click();
  await expect(activity(page).locator('li')).toHaveCount(14);
  await expect(button(page, 'Show older')).toHaveCount(0);
});

test('the pages in every size', async ({ page, admin }) => {
  await openWallet(page, admin);
  await fitsEverywhere(page);
  await openPage(page, 'Activity');
  await says(page, 'Nothing has moved yet.');
  await fitsEverywhere(page);
  await openPage(page, 'Wallet');
  await expect(page.locator('.balance')).toBeVisible();
  await page.evaluate(() => { document.querySelector('.balance')!.lastElementChild!.firstChild!.textContent = '9,999,999.00'; });
  await fitsEverywhere(page, page.locator('.balance'));
});

test('on a phone, the navigation is at the bottom and covers nothing at the end of a page', async ({ page, alice }) => {
  for (let i = 1; i <= 12; i++) await addMoney(alice, i);
  await openWallet(page, alice);
  await openPage(page, 'Activity');
  for (const text of [100, 200] as const) {
    await setLook(page, { width: 390, theme: 'light', text });
    await page.evaluate(() => scrollTo(0, document.documentElement.scrollHeight));
    const bar = (await page.getByRole('navigation').boundingBox())!;
    const last = (await activity(page).locator('li').last().boundingBox())!;
    expect(Math.round(bar.y + bar.height), 'at the bottom').toBe(844);
    expect(last.y + last.height).toBeLessThanOrEqual(bar.y);
  }
});
