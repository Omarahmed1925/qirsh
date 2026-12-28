/** What moves, and that it ends where it should. All other tests ask for reduced motion, so they don't wait for this. */
import type { Page } from '@playwright/test';
import { addMoney, balanceOf, button, expect, openWallet, pay, says, submitButton, test } from './support';

/** Counts the coins that fly over the page, from now on. */
const watchCoins = (page: Page) => page.evaluate(() => {
  const seen: string[] = [];
  new MutationObserver((changes) => {
    for (const { addedNodes } of changes) for (const node of addedNodes) if ((node as Element).className === 'flying') seen.push('coin');
  }).observe(document.body, { childList: true });
  Object.assign(window, { coins: seen });
});
const coinsSeen = (page: Page) => page.evaluate(() => (window as unknown as { coins: string[] }).coins.length);
const moving = (page: Page) => page.evaluate(() => document.getAnimations().filter((a) => a.playState === 'running').length);
/** Which side of the flat coin is up. */
const angle = (page: Page) => page.locator('.flat-coin > span').evaluate((e: HTMLElement) => getComputedStyle(e).rotate);
const coin = (page: Page) => button(page, 'Turn the coin over');

test.describe('with motion', () => {
  test.use({ contextOptions: { reducedMotion: 'no-preference' } });

  test('a payment sends one coin to its line, and everything comes to rest', async ({ page, alice, bob }) => {
    await addMoney(alice, 500);
    await openWallet(page, alice);
    await watchCoins(page);
    await pay(page, 150, bob);
    await says(page, `Sent 150.00 EGP to ${bob.email}`);
    await expect(page.locator('.flying')).toHaveCount(1);
    await expect(page.locator('.activity li').first(), 'its line is there before the coin is').toContainText(bob.email);
    await expect(page.locator('.flying')).toHaveCount(0);
    await expect(page.locator('.activity li')).toHaveCount(2);
    await expect(page.locator('.balance')).toContainText('350.00 EGP');
    await expect.poll(() => moving(page)).toBe(0);
    const left = await page.locator('main > *, .activity li').evaluateAll((all) =>
      all.map((e) => getComputedStyle(e)).filter((s) => s.translate !== 'none' || s.opacity !== '1').length);
    expect(left, 'nothing stays moved or faded').toBe(0);

    await pay(page, 20);
    await says(page, 'Added 20.00 EGP');
    await expect(page.locator('.flying')).toHaveCount(0);
    expect(await coinsSeen(page)).toBe(2);
    expect(await balanceOf(alice)).toBe(37_000);
  });

  test("a payment that is held moves no coin, because no money moved", async ({ page, alice, bob }) => {
    await addMoney(alice, 9000);
    await openWallet(page, alice);
    await watchCoins(page);
    await pay(page, 6000, bob);
    await says(page, 'is waiting for a check');
    expect(await coinsSeen(page)).toBe(0);
  });

  test('what is below a form glides to its place, and the form can be used at once', async ({ page, alice }) => {
    await page.setViewportSize({ width: 390, height: 844 }); // Wider, the activity is beside the form.
    await openWallet(page, alice);
    await expect.poll(() => moving(page)).toBe(0);
    const title = page.getByRole('heading', { name: 'Activity' });
    const before = (await title.boundingBox())!.y;
    const at = await page.evaluate(async () => {
      const heading = document.querySelector('#activity-title')!;
      [...document.querySelectorAll('button')].find((b) => b.textContent === 'Add money')!.click();
      const places: number[] = [];
      for (let i = 0; i < 60; i++) {
        await new Promise(requestAnimationFrame);
        places.push(heading.getBoundingClientRect().top);
      }
      return places;
    });
    const after = at.at(-1)!;
    expect(after).toBeGreaterThan(before + 50);
    expect(at.some((y) => y > before + 5 && y < after - 5), 'it is seen on the way').toBe(true);
    await expect(page.locator('[name=amount]')).toBeFocused();
    await button(page, 'Cancel').click();
    await expect.poll(async () => (await title.boundingBox())!.y).toBe(before);
  });

  test('the coin turns over, with the mouse and with the keyboard', async ({ page }) => {
    await page.goto('/');
    await expect.poll(() => angle(page)).toBe('y 0deg');
    await coin(page).click();
    await expect.poll(() => angle(page)).toBe('y 180deg');
    await coin(page).focus();
    await page.keyboard.press('Enter');
    await expect.poll(() => angle(page)).toBe('y 360deg');
  });
});

test('with reduced motion, nothing moves', async ({ page, alice, bob }) => {
  await addMoney(alice, 500);
  await openWallet(page, alice);
  await watchCoins(page);
  await button(page, 'Send money').click();
  expect(await moving(page)).toBe(0);
  await page.locator('[name=to]').fill(bob.email);
  await page.locator('[name=amount]').fill('150');
  await submitButton(page).click();
  await says(page, `Sent 150.00 EGP to ${bob.email}`);
  expect(await moving(page)).toBe(0);
  expect(await coinsSeen(page)).toBe(0);
  await coin(page).click();
  await expect.poll(() => angle(page)).toBe('y 180deg');
  expect(await moving(page)).toBe(0);
});
