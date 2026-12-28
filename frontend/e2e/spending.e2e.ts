/** The spending overview on the activity page. */
import type { Page } from '@playwright/test';
import { addMoney, expect, openActivity, sendMoney, test } from './support';
import { sql } from './stack';

const spending = (page: Page) => page.getByRole('region', { name: 'Spending' });

test('shows whom the money of a month went to', async ({ page, alice, bob, carol }) => {
  await addMoney(alice, 500);
  await openActivity(page, alice);
  await expect(page.locator('.activity li')).toHaveCount(1);
  await expect(spending(page), 'adding money is not spending').toHaveCount(0);
  await sendMoney(alice, bob, 100);
  await sendMoney(alice, carol, 25);
  const old = await sendMoney(alice, carol, 40);
  await sql(`update transfers set created_at = date_trunc('month', now()) - interval '10 days' where id = ${old}`);
  await page.reload();
  await expect(spending(page)).toContainText('125.00 EGP sent in');
  const rows = spending(page).locator('tbody tr');
  await expect(rows).toHaveCount(2);
  await expect(rows.first()).toContainText(bob.email);
  await expect(rows.first()).toContainText('100.00');
  await spending(page).getByRole('button').nth(4).click();
  await expect(spending(page).getByRole('button').nth(4)).toHaveAttribute('aria-pressed', 'true');
  await expect(spending(page)).toContainText('40.00 EGP sent in');
  await expect(rows).toHaveCount(1);
});
