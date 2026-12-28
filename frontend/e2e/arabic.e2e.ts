/** The whole app in Arabic, from right to left. In a file of its own, because only Chromium can change the size of the text. */
import type { Page } from '@playwright/test';
import { fitsEverywhere } from './looks';
import { sql } from './stack';
import { addMoney, balanceOf, expect, openWallet, says, sendMoney, test, type Person } from './support';

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
const box = (page: Page, name: string) => page.locator(`.money-form [name=${name}]`);
const submit = (page: Page) => page.locator('.money-form button[type=submit]').click();
const goTo = (page: Page, name: string) => page.locator(`nav a[href="#${name}"]`).click();

/** Nothing on the page is still in English. Emails and the names of file types are the same in every language. */
async function isArabic(page: Page) {
  const texts = await page.evaluate(() => {
    const labels = [...document.querySelectorAll('[aria-label]')].map((e) => e.getAttribute('aria-label')!);
    return [document.title, document.body.innerText, ...labels].join('\n');
  });
  expect(texts.replace(/\S+@\S*/g, '').replace(/\b(English|PDF|CSV|example\.com)\b/g, '').match(/[A-Za-z]{2,}.*/g) ?? []).toEqual([]);
}

/** Logs in while the page is still in English, and then changes the language. */
async function openInArabic(page: Page, person: Person) {
  await openWallet(page, person);
  await button(page, 'العربية').click();
  await expect(page.locator('html')).toHaveAttribute('dir', 'rtl');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('رصيدك');
}

test('the language changes and stays, and the person stays logged in', async ({ page, alice }) => {
  await openInArabic(page, alice);
  const ofEmails = () => sql(`select language from users where email = '${alice.email}'`);
  expect(await ofEmails(), 'the emails follow').toBe('AR');
  await page.reload();
  await expect(page.locator('html')).toHaveAttribute('lang', 'ar');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('رصيدك');
  await button(page, 'English').click();
  await expect(page.locator('html')).toHaveAttribute('lang', 'en');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Your balance');
  expect(await ofEmails()).toBe('EN');
});

test.describe('in a browser that is in Arabic', () => {
  test.use({ locale: 'ar-EG' });
  test('the login page starts in Arabic, and what the server says is Arabic too', async ({ page, alice }) => {
    await page.goto('/');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('افتح محفظتك');
    await fitsEverywhere(page);
    await isArabic(page);
    await button(page, 'تسجيل الدخول').click();
    await page.locator('[name=email]').fill(alice.email);
    await page.locator('[name=password]').fill('not the password');
    await page.locator('form button[type=submit]').click();
    await says(page, 'البريد أو كلمة المرور غير صحيحة.');
    await isArabic(page);
  });
});

test('money is sent, and every page is Arabic in every size', async ({ page, alice, bob }) => {
  await addMoney(alice, 1000);
  await openInArabic(page, alice);
  await button(page, 'إرسال المال').click();
  await box(page, 'to').fill('nobody@example.com');
  await box(page, 'amount').fill('٢٥٠');
  await submit(page);
  await says(page, 'لا يوجد حساب بهذا البريد.');
  await fitsEverywhere(page);
  await isArabic(page);
  await box(page, 'to').fill(bob.email);
  await submit(page);
  await says(page, `تم إرسال 250.00 ج.م إلى ${bob.email}`);
  expect(await balanceOf(bob)).toBe(25_000);

  await button(page, 'جدولة دفعة').click();
  await box(page, 'email').fill(bob.email);
  await box(page, 'amount').fill('100');
  await fitsEverywhere(page);
  await isArabic(page);
  await submit(page);
  await expect(page.locator('.planned li')).toHaveCount(1);
  await fitsEverywhere(page);
  await isArabic(page);

  await goTo(page, 'activity');
  await expect(page.locator('.spending tbody tr')).toHaveCount(1);
  await fitsEverywhere(page);
  await isArabic(page);

  await goTo(page, 'requests');
  await button(page, 'طلب المال').click();
  await box(page, 'email').fill(bob.email);
  await box(page, 'amount').fill('50');
  await submit(page);
  await expect(page.locator('.requests li')).toHaveCount(1);
  await button(page, 'تقسيم فاتورة').click();
  await fitsEverywhere(page);
  await isArabic(page);

  await goTo(page, 'jars');
  await button(page, 'حصالة جديدة').click();
  await box(page, 'name').fill('سفر');
  await submit(page);
  await page.locator('.jar-list').getByRole('button', { name: /^إيداع/ }).click();
  await box(page, 'amount').fill('140');
  await submit(page);
  await expect(page.locator('.cash li > span:last-child')).toHaveText(['1 × 100 ج.م', '2 × 20 ج.م']);
  await fitsEverywhere(page);
  await isArabic(page);
});

test('the admin page is Arabic in every size', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 1000);
  const id = await sendMoney(alice, bob, 100);
  await openInArabic(page, admin);
  await goTo(page, 'admin');
  await page.locator('[name=owner]').fill(alice.email);
  await button(page, 'بحث عن المحفظة').click();
  await expect(page.locator('.wallet')).toBeVisible();
  await page.locator('.transfers li').filter({ hasText: `#${id}` }).getByRole('button').click();
  await expect(page.locator('.transfers .question')).toBeVisible();
  // Other tests' transfers are in the list too, with reasons that were typed in English.
  await expect(page.locator('.transfers h2')).toHaveText('التحويلات');
  await fitsEverywhere(page);
  expect(await sql(`select count(*) from transfers where reverses_transfer_id = ${id}`)).toBe('0');
});
