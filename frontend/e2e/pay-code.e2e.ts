/** Paying someone by a QR code or a link. */
import type { Page } from '@playwright/test';
import jsQR from 'jsqr';
import { addMoney, balanceOf, button, expect, field, openWallet, PASSWORD, says, showsBalance, test } from './support';
import { sql } from './stack';

const title = (page: Page, name: string) => page.getByRole('heading', { level: 2, name, exact: true });

/** What a camera reads from the code on the page. */
async function read(page: Page): Promise<string | undefined> {
  const picture = (await page.locator('.qr').screenshot()).toString('base64');
  const { data, width, height } = await page.evaluate(async (png) => {
    const bytes = Uint8Array.from(atob(png), (c) => c.charCodeAt(0));
    const image = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
    const context = Object.assign(document.createElement('canvas'), { width: image.width, height: image.height }).getContext('2d')!;
    context.drawImage(image, 0, 0);
    return { data: [...context.getImageData(0, 0, image.width, image.height).data], width: image.width, height: image.height };
  }, picture);
  return jsQR(new Uint8ClampedArray(data), width, height)?.data;
}

test('someone reads the code and pays', async ({ page, browser, alice, bob }) => {
  await addMoney(bob, 100);
  await openWallet(page, alice);
  await button(page, 'Show my code').click();
  await expect(title(page, 'Your code')).toBeFocused();
  const open = await read(page);
  expect(open).toContain(encodeURIComponent(alice.email));
  await field(page, 'Amount').fill('25.50');
  await expect.poll(() => read(page)).toContain('amount=2550');
  const link = (await read(page))!;
  await button(page, 'Done').click();
  await expect(button(page, 'Show my code')).toBeFocused();

  const other = await browser.newContext({ reducedMotion: 'reduce' });
  const phone = await other.newPage();
  await phone.goto(link);
  await says(phone, `Log in to pay ${alice.email} 25.50 EGP.`);
  // The form to log in is open already, because the link says that they have an account.
  await field(phone, 'Email').fill(bob.email);
  await field(phone, 'Password').fill(PASSWORD);
  await button(phone, 'Log in').click();
  await expect(title(phone, 'Send money')).toBeFocused();
  await expect(field(phone, 'To')).toHaveValue(alice.email);
  await expect(field(phone, 'Amount')).toHaveValue('25.50');
  await says(phone, 'Check who gets the money');
  expect(await balanceOf(alice), 'nothing is sent by itself').toBe(0);
  await button(phone, 'Send 25.50 EGP').click();
  await says(phone, `Sent 25.50 EGP to ${alice.email}`);
  await showsBalance(phone, '74.50');
  expect(new URL(phone.url()).hash, 'the link is used up').toBe('');
  await phone.reload();
  await expect(button(phone, 'Send money')).toBeVisible();
  expect(await balanceOf(alice)).toBe(2550);
  await other.close();
});

test('a link without an amount, or with one nobody can send, asks for it', async ({ page, alice, bob }) => {
  await addMoney(alice, 10);
  await openWallet(page, alice);
  for (const amount of ['', '&amount=-500', '&amount=1e9']) {
    await page.evaluate((hash) => { location.hash = hash; }, `pay=${encodeURIComponent(bob.email)}${amount}`);
    await expect(field(page, 'To')).toHaveValue(bob.email);
    await expect(field(page, 'Amount')).toHaveValue('');
    await expect(field(page, 'Amount')).toBeFocused();
    await button(page, 'Cancel').click();
    await expect(button(page, 'Send money')).toBeFocused();
  }
  await page.evaluate(() => { location.hash = 'pay=not-an-email'; });
  await expect(button(page, 'Send money')).toBeVisible();
});

test('a frozen wallet opens no payment from a link', async ({ page, alice, bob }) => {
  await sql(`update wallets set status = 'FROZEN' where user_id = (select id from users where email = '${alice.email}')`);
  await openWallet(page, alice);
  await page.evaluate((hash) => { location.hash = hash; }, `pay=${encodeURIComponent(bob.email)}&amount=100`);
  await says(page, 'Your wallet is frozen.');
  await expect(field(page, 'To')).toHaveCount(0);
});
