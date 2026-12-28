/** Reversing a transfer on the admin page. Runs in all three browsers. */
import type { Page, Route } from '@playwright/test';
import {
  PASSWORD, REVERSAL, activity, addMoney, balanceOf, button, expect, field, findTransfers, heading, inWallet, openAdmin,
  openWallet, quiet, confirmReversal, reverseButton, row, says, sendMoney, setRole, test, toast,
} from './support';
import { sql } from './stack';

const newestId = async () => Number(await sql('select max(id) from transfers'));
const reversalOf = async (id: number) => Number(await sql(`select id from transfers where reverses_transfer_id = ${id}`));
const lines = (page: Page) => activity(page).locator('li');

/** The reversals this page asks for. */
function countReversals(page: Page): string[] {
  const asked: string[] = [];
  page.on('request', (request) => { if (REVERSAL.test(request.url())) asked.push(request.url()); });
  return asked;
}

test('an admin moves a payment back, and both people see it', async ({ page, otherContext, admin, alice, bob }) => {
  await addMoney(alice, 500);
  const payment = await sendMoney(alice, bob, 150);
  await openAdmin(page, admin, alice);
  await expect(row(page, payment)).toContainText(`${alice.email} to ${bob.email}`);
  await reverseButton(page, payment).click();
  const question = row(page, payment).getByRole('group', { name: `Move 150.00 EGP from ${bob.email} back to ${alice.email}?` });
  await expect(question.getByRole('button')).toHaveText(['Reverse 150.00 EGP', 'Cancel']);
  await button(page, 'Reverse 150.00 EGP').click();
  await says(page, 'Enter a reason.');
  await expect(field(page, 'Reason')).toBeFocused();
  await confirmReversal(page, '150.00');

  await expect(toast(page)).toHaveText(`Reversed. 150.00 EGP went back to ${alice.email}.`);
  const reversal = await reversalOf(payment);
  const bothRowsSaySo = async () => {
    await expect(row(page, payment).locator('.status')).toHaveText(`Reversed by #${reversal}`);
    await expect(row(page, reversal).locator('.status')).toHaveText(`Reversal of #${payment}, by ${admin.email}`);
    await expect(row(page, reversal).locator('.reason')).toHaveText('Sent twice by mistake');
    await expect(row(page, payment).getByRole('button')).toHaveCount(0);
    await expect(row(page, reversal).getByRole('button')).toHaveCount(0);
  };
  await bothRowsSaySo();
  await expect(page.locator('.transfers li').first()).toContainText(`${bob.email} to ${alice.email}`);
  expect([await balanceOf(alice), await balanceOf(bob)]).toEqual([500_00, 0]);

  await page.reload();
  await expect(heading(page, 'Admin'), 'still the admin page').toBeVisible();
  await expect(page.locator('.account')).toHaveText(admin.email);
  await findTransfers(page, ` ${bob.email.toUpperCase()} `);
  await expect(page.locator('.transfers li')).toHaveCount(2);
  await bothRowsSaySo();
  await button(page, 'Your wallet').click();
  await inWallet(page);
  await page.goBack();
  await expect(heading(page, 'Admin')).toBeVisible();

  const theirs = await otherContext.newPage();
  await openWallet(theirs, alice);
  await expect(lines(theirs).nth(0)).toContainText(`Reversal: payment to ${bob.email}+150.00`);
  await expect(lines(theirs).nth(1)).toContainText(`To ${bob.email}−150.00`);
  await button(theirs, 'Log out').click();
  await openWallet(theirs, bob);
  await expect(lines(theirs).nth(0)).toContainText(`Reversal: payment from ${alice.email}−150.00`);
  await expect(lines(theirs).nth(1)).toContainText(`From ${alice.email}+150.00`);
  await expect(theirs.locator('body')).not.toContainText(admin.email);
});

test('an admin takes added money back', async ({ page, otherContext, admin, alice }) => {
  await addMoney(alice, 50);
  const added = await newestId();
  await openAdmin(page, admin, alice);
  await expect(row(page, added)).toContainText(`Added money to ${alice.email}`);
  await reverseButton(page, added).click();
  await says(page, `Take back the 50.00 EGP that ${alice.email} added?`);
  await confirmReversal(page, '50.00');
  await expect(toast(page)).toHaveText(`Reversed. 50.00 EGP was taken back from ${alice.email}.`);
  expect(await balanceOf(alice)).toBe(0);
  const theirs = await otherContext.newPage();
  await openWallet(theirs, alice);
  await expect(lines(theirs).nth(0)).toContainText('Reversal: added money−50.00');
});

test("someone who isn't an admin sees their wallet at #admin", async ({ page, alice }) => {
  await openWallet(page, alice);
  await page.goto('/#admin');
  await page.reload();
  await inWallet(page);
  await expect(button(page, 'Admin')).toHaveCount(0);
});

test('a removed admin is logged out on their next request', async ({ page, admin, alice }) => {
  await openAdmin(page, admin, alice);
  await says(page, 'No transfers for this email.');
  await setRole(admin, 'USER');
  await button(page, 'Find transfers').click();
  await says(page, 'Your login ended. Log in again to continue.');
  await field(page, 'Email').fill(admin.email);
  await field(page, 'Password').fill(PASSWORD);
  await button(page, 'Log in').click();
  await inWallet(page);
  await expect(button(page, 'Admin')).toHaveCount(0);
});

test('trying again after the answer got lost moves the money once', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 100);
  const payment = await sendMoney(alice, bob, 33);
  await openAdmin(page, admin, alice);
  await page.route(REVERSAL, async (route) => {
    await route.fetch();
    await route.abort();
  });
  await reverseButton(page, payment).click();
  await confirmReversal(page, '33.00');
  await says(page, "We didn't hear back. Try again: it can't be reversed twice.");
  expect(await balanceOf(bob), 'the server moved it').toBe(0);
  await page.unroute(REVERSAL);
  await confirmReversal(page, '33.00');
  await expect(row(page, payment).locator('.refusal')).toHaveText('This transfer was already reversed, so nothing more was moved.');
  await expect(row(page, payment).locator('.status')).toHaveText(`Reversed by #${await reversalOf(payment)}`);
  expect([await balanceOf(alice), await balanceOf(bob)]).toEqual([100_00, 0]);
});

test('another admin was first, and many transfers came after', async ({ page, otherContext, admin, alice, bob, carol }) => {
  await setRole(carol, 'ADMIN');
  await addMoney(alice, 100);
  const payment = await sendMoney(alice, bob, 44);
  await openAdmin(page, admin, alice);
  await expect(reverseButton(page, payment)).toBeVisible();

  const theirs = await otherContext.newPage();
  await openAdmin(theirs, carol, alice);
  await reverseButton(theirs, payment).click();
  await confirmReversal(theirs, '44.00');
  await expect(toast(theirs)).toBeVisible();
  for (let i = 1; i <= 25; i++) await addMoney(alice, i); // The payment is now on the second page.

  await reverseButton(page, payment).click();
  await confirmReversal(page, '44.00');
  await expect(row(page, payment).locator('.refusal')).toHaveText('This transfer was already reversed, so nothing more was moved.');
  const reversal = await reversalOf(payment);
  await expect(row(page, payment).locator('.status')).toHaveText(`Reversed by #${reversal}`);
  await expect(row(page, reversal).locator('.status')).toHaveText(`Reversal of #${payment}, by ${carol.email}`);

  await findTransfers(page, alice.email);
  await expect(page.locator('.transfers li')).toHaveCount(20);
  await button(page, 'Show older').click();
  await expect(page.locator('.transfers li')).toHaveCount(28);
  await expect(button(page, 'Show older')).toHaveCount(0);
});

/** The next reversal's answer waits until it's let go, and is then what `answer` makes of it. */
async function holdReversal(page: Page, answer: (route: Route) => Promise<void>): Promise<() => void> {
  let letGo = () => {};
  const held = new Promise<void>((resolve) => { letGo = resolve; });
  await page.route(REVERSAL, async (route) => {
    await held;
    await answer(route);
  });
  return letGo;
}

test.describe('an answer that comes after a new search', () => {
  const answers: [string, (route: Route) => Promise<void>, string][] = [
    ['already reversed', async (route) => {
      await route.fetch(); // someone else was first
      await route.fulfill({ response: await route.fetch() });
    }, 'This transfer was already reversed, so nothing more was moved.'],
    ['lost', (route) => route.abort(), "We didn't hear back. Try again: it can't be reversed twice."],
  ];
  for (const [what, answer, message] of answers) {
    test(`${what}: the admin hears it, and the list stays the one searched for`, async ({ page, admin, alice, bob, carol }) => {
      await addMoney(alice, 100);
      const payment = await sendMoney(alice, bob, 33);
      await addMoney(carol, 7);
      const carols = await newestId();
      await openAdmin(page, admin, alice);
      const letGo = await holdReversal(page, answer);
      await reverseButton(page, payment).click();
      await confirmReversal(page, '33.00');
      await findTransfers(page, carol.email);
      await expect(row(page, carols)).toBeVisible();
      await expect(page.locator('.transfers li')).toHaveCount(1);

      letGo();
      await quiet(page);
      // Not the inner text: WebKit leaves out the space where a line breaks.
      expect(await page.locator('.transfers .who').allTextContents()).toEqual([`Added money to ${carol.email}`]);
      await expect(toast(page)).toHaveText(`Transfer #${payment}: ${message}`);
      await page.waitForTimeout(6000);
      await expect(toast(page), 'it stays, because the admin may need to act').toBeVisible();
    });
  }

  test('refused: the admin hears it in the wallet too', async ({ page, admin, alice, bob, carol }) => {
    await addMoney(alice, 100);
    const payment = await sendMoney(alice, bob, 33);
    await sendMoney(bob, carol, 1);
    await openAdmin(page, admin, alice);
    const letGo = await holdReversal(page, (route) => route.continue());
    await reverseButton(page, payment).click();
    await confirmReversal(page, '33.00');
    await button(page, 'Your wallet').click();
    await inWallet(page);
    letGo();
    await expect(toast(page)).toHaveText(`Transfer #${payment}: ${bob.email} doesn't have enough money left, so nothing was moved.`);
  });

  test('done: the toast says so, and the list stays', async ({ page, admin, alice, bob, carol }) => {
    await addMoney(alice, 100);
    const payment = await sendMoney(alice, bob, 33);
    await addMoney(carol, 7);
    await openAdmin(page, admin, alice);
    const letGo = await holdReversal(page, (route) => route.continue());
    await reverseButton(page, payment).click();
    await confirmReversal(page, '33.00');
    await findTransfers(page, carol.email);
    await expect(page.locator('.transfers li')).toHaveCount(1);
    letGo();
    await expect(toast(page)).toHaveText(`Reversed. 33.00 EGP went back to ${alice.email}.`);
    await expect(page.locator('.transfers li')).toHaveCount(1);
  });
});

test('a transfer from more than 30 days ago stays as it is', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 100);
  const payment = await sendMoney(alice, bob, 12);
  await openAdmin(page, admin, alice);
  await reverseButton(page, payment).click();
  await sql(`update transfers set created_at = now() - interval '31 days' where id = ${payment}`);
  await confirmReversal(page, '12.00');
  await expect(row(page, payment).locator('.refusal')).toContainText("more than 30 days old, so it can't be reversed any more");
  await findTransfers(page, alice.email);
  await expect(row(page, payment).locator('.status')).toHaveText('Too old to reverse');
  await expect(reverseButton(page, payment)).toHaveCount(0);
});

test("the admin's own transfers can't be reversed", async ({ page, admin, alice, bob }) => {
  await setRole(admin, 'USER'); // so the token from before works
  await addMoney(admin, 50);
  const added = await newestId();
  const sent = await sendMoney(admin, bob, 20);
  await addMoney(alice, 50);
  const received = await sendMoney(alice, admin, 5);
  const theirs = await sendMoney(alice, bob, 5);
  await setRole(admin, 'ADMIN');
  await openAdmin(page, admin, admin);
  for (const id of [added, sent, received]) {
    await expect(row(page, id).locator('.status')).toHaveText('Yours');
    await expect(row(page, id).getByRole('button')).toHaveCount(0);
  }
  await findTransfers(page, bob.email);
  await expect(reverseButton(page, theirs)).toBeVisible();
  await expect(row(page, sent).locator('.status')).toHaveText('Yours');
});

test('after the last page, the focus moves to the first transfer it brought', async ({ page, admin, alice }) => {
  for (let i = 1; i <= 22; i++) await addMoney(alice, i);
  await openAdmin(page, admin, alice);
  await expect(page.locator('.transfers li')).toHaveCount(20);
  await button(page, 'Show older').focus();
  await page.keyboard.press('Enter');
  await expect(page.locator('.transfers li')).toHaveCount(22);
  await expect(button(page, 'Show older')).toHaveCount(0);
  await expect(page.locator('.transfers li').nth(20)).toBeFocused();
});

test('a screen reader hears that a search found nothing', async ({ page, admin, alice }) => {
  await addMoney(alice, 5);
  await openAdmin(page, admin, alice);
  await expect(page.locator('.transfers li')).toHaveCount(1);
  // A message is read out only if its live region was there before it.
  const region = page.locator('.transfers').getByRole('status');
  await region.evaluate((e) => e.setAttribute('data-was-here', ''));
  await findTransfers(page, 'nobody@example.com');
  await expect(page.locator('.transfers [data-was-here]')).toHaveText('No transfers for this email.');
});

test("a list that doesn't load can be tried again", async ({ page, admin, alice }) => {
  await addMoney(alice, 5);
  await openWallet(page, admin);
  await page.route(/\/api\/admin\/transfers\?/, (route) => route.abort());
  await button(page, 'Admin').click();
  await says(page, "The transfers didn't load.");
  await page.unroute(/\/api\/admin\/transfers\?/);
  await button(page, 'Try again').focus();
  await page.keyboard.press('Enter');
  await expect(page.locator('.transfers li').first()).toContainText(alice.email);
  await expect(page.getByRole('heading', { name: 'Transfers' }), 'the focus stays near').toBeFocused();
});

test('with only the keyboard', async ({ page, admin, alice, bob }) => {
  await addMoney(alice, 100);
  const payment = await sendMoney(alice, bob, 12);
  const asked = countReversals(page);
  await openAdmin(page, admin, alice);
  await reverseButton(page, payment).focus();
  await page.keyboard.press('Enter');
  await expect(field(page, 'Reason')).toBeFocused();
  await page.keyboard.type('Sent twice');
  await page.keyboard.press('Tab');
  await expect(button(page, 'Reverse 12.00 EGP')).toBeFocused();
  await page.keyboard.press('Tab');
  await page.keyboard.press('Enter');
  await expect(reverseButton(page, payment), 'after "Cancel"').toBeFocused();
  expect(asked).toEqual([]);

  await page.keyboard.press('Enter');
  await expect(field(page, 'Reason')).toHaveValue('');
  await page.keyboard.type('Sent twice');
  await page.keyboard.press('Enter');
  await expect(row(page, payment).locator('.status')).toBeFocused();
  expect(asked).toHaveLength(1);
  await button(page, 'Dismiss').focus();
  await page.keyboard.press('Enter');
  await expect(heading(page, 'Admin'), 'not a button that moves money').toBeFocused();
});

for (const key of ['Enter', 'Space'] as const) {
  test(`${key} held since the question opened reverses nothing, and nor does a double click`, async ({ page, admin, alice, bob }) => {
    await addMoney(alice, 100);
    const payment = await sendMoney(alice, bob, 12);
    const asked = countReversals(page);
    await openAdmin(page, admin, alice);
    await reverseButton(page, payment).focus();
    if (key === 'Space') await page.keyboard.press('Enter'); // Space presses a button when it's let go.
    for (let i = 0; i < 5; i++) await page.keyboard.down(key);
    await expect(field(page, 'Reason')).toBeFocused();
    await field(page, 'Reason').fill('Sent twice');
    await button(page, 'Reverse 12.00 EGP').focus(); // the worst case: the key is still down here
    for (let i = 0; i < 5; i++) await page.keyboard.down(key);
    await page.keyboard.up(key);
    await quiet(page);
    expect(asked).toEqual([]);
    await button(page, 'Cancel').click();

    await reverseButton(page, payment).dblclick();
    await quiet(page);
    expect(asked).toEqual([]);
    expect(await balanceOf(bob)).toBe(12_00);
    await field(page, 'Reason').fill('Sent twice');
    await button(page, 'Reverse 12.00 EGP').focus();
    await page.keyboard.press(key);
    await expect(row(page, payment).locator('.status')).toBeVisible();
    expect(asked, 'pressed again').toHaveLength(1);
  });
}
