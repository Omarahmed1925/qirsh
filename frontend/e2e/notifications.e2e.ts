/** What the app tells someone while they look at it, without a reload. */
import type { Page } from '@playwright/test';
import { fitsEverywhere } from './looks';
import { sql } from './stack';
import {
  activity, addMoney, askFor, expect, fillIn, field, heading, inWallet, openWallet, pageLink, reload, says, sendMoney, showsBalance, test, toast,
} from './support';

const bell = (page: Page) => page.getByRole('link', { name: /^Notifications/ });
const news = (page: Page) => page.locator('.news li');
/** The app asks every 10 seconds. */
const SOON = { timeout: 20_000 };

test('money that arrives shows up by itself', async ({ page, alice, bob }) => {
  await addMoney(alice, 100);
  await openWallet(page, bob);
  await expect(bell(page)).toHaveAccessibleName('Notifications');
  await sendMoney(alice, bob, 40);
  await expect(toast(page)).toContainText(`${alice.email} sent you 40.00 EGP`, SOON);
  await showsBalance(page, '40.00');
  await expect(activity(page).locator('li')).toHaveCount(1);
  await expect(bell(page)).toHaveAccessibleName('Notifications, 1 new');

  await bell(page).click();
  await expect(heading(page, 'Notifications')).toBeFocused();
  await expect(news(page)).toHaveCount(1);
  await expect(news(page)).toContainText('New:');
  await expect(bell(page)).toHaveAccessibleName('Notifications');
  await page.reload();
  await expect(news(page)).toContainText(`${alice.email} sent you 40.00 EGP`);
  await expect(news(page)).not.toContainText('New:');
  await page.goBack();
  await inWallet(page);
});

test('a request can be paid from its notification, and an open form keeps what was typed', async ({ page, alice, bob }) => {
  await addMoney(bob, 100);
  await openWallet(page, bob);
  await fillIn(page, 12, alice);
  await askFor(alice, bob, 25);
  await expect(toast(page)).toContainText(`${alice.email} asks you for 25.00 EGP`, SOON);
  await expect(field(page, 'Amount')).toHaveValue('12');
  await expect(pageLink(page, 'Requests')).toContainText('1 to pay');
  await bell(page).click();
  await page.getByRole('link', { name: 'Pay or decline' }).click();
  await expect(heading(page, 'Requests')).toBeFocused();
  await expect(page.getByRole('region', { name: 'To pay' })).toContainText(alice.email);
});

test('what was there before the login is counted, and not announced', async ({ page, alice, bob }) => {
  await addMoney(alice, 100);
  await sendMoney(alice, bob, 10);
  await sendMoney(alice, bob, 20);
  await openWallet(page, bob);
  await expect(bell(page)).toHaveAccessibleName('Notifications, 2 new');
  await expect(toast(page)).toHaveCount(0);
  await reload(page);
  await expect(bell(page)).toHaveAccessibleName('Notifications, 2 new');
});

test('every kind of notification in every size', async ({ page, alice, bob }) => {
  const wallet = (email: string) => `(select w.id from wallets w join users u on u.id = w.user_id where u.email = '${email}')`;
  await sql(`insert into notifications (wallet_id, kind, other_wallet_id, amount)
    select ${wallet(bob.email)}, kind, case when kind like '%FROZEN' then null else ${wallet(alice.email)} end,
      case when kind like '%FROZEN' then null else 100000000 end
    from unnest(array['RECEIVED', 'REQUESTED', 'REQUEST_DECLINED', 'PLANNED_SENT', 'PLANNED_HELD', 'PLANNED_MISSED', 'HELD_RELEASED',
      'HELD_DECLINED', 'HELD_EXPIRED', 'TAKEN_BACK', 'CAME_BACK', 'FROZEN', 'UNFROZEN']) kind`);
  await openWallet(page, bob);
  await fitsEverywhere(page);
  await bell(page).click();
  await expect(news(page)).toHaveCount(13);
  await says(page, 'Your wallet works again');
  await fitsEverywhere(page);
});

test('someone without notifications sees what comes here', async ({ page, alice }) => {
  await openWallet(page, alice);
  await bell(page).click();
  await says(page, 'Nothing yet. When someone pays you or asks you for money, you see it here.');
});
