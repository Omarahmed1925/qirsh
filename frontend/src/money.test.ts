import { expect, it } from 'vitest';
import { amountProblem, formatAmount, parseAmount, refusedForBalance } from './money';

it.each([
  ['150', 15_000], ['150.5', 15_050], ['150.05', 15_005], ['0.01', 1], ['1,250.75', 125_075], [' 7 ', 700],
  ['1000000', 100_000_000], ['١٥٠٫٥', 15_050],
  // Going through a double gives 114.99999999999999 here.
  ['1.15', 115],
])('reads %s as %i piasters', (text, piasters) => expect(parseAmount(text)).toBe(piasters));

it.each(['', 'abc', '-5', '1.234', '1,25', '1e3', '.', '5.', '99999999999999999999'])(
  'refuses %j', (text) => expect(parseAmount(text)).toBeNull());

it.each([
  [0, '0.00'], [5, '0.05'], [15_050, '150.50'], [125_075, '1,250.75'], [123_456_789_00, '123,456,789.00'],
  [-500, '−5.00'],
])('prints %i as %s', (piasters, text) => expect(formatAmount(piasters)).toBe(text));

it('explains what is wrong with an amount', () => {
  expect(amountProblem('')).toBe('Enter an amount.');
  expect(amountProblem('0')).toMatch('more than zero');
  expect(amountProblem('1000000.01')).toMatch('at most');
  expect(amountProblem('10.01', 1_000)).toBe('You have 10.00 EGP. Enter that or less.');
  expect(amountProblem('10', 1_000)).toBeNull();
});

it('says what to do when there is nothing to send (003, note 2)', () => {
  expect(amountProblem('0.01', 0)).toBe('You have 0.00 EGP. Choose Cancel, then Add money.');
  expect(amountProblem('0', 0)).toBe('The amount must be more than zero.');
});

it('says what to do when the server refuses a payment for the balance', () => {
  expect(refusedForBalance(0)).toBe('Your balance is too low for this transfer. Choose Cancel, then Add money.');
  for (const balance of [1, 20_000]) {
    expect(refusedForBalance(balance)).toBe(
      'Your balance is too low for this transfer. Enter less, or choose Cancel, then Add money.');
  }
});

it('lets an unconfirmed payment through above the balance, and nothing else (003: 4)', () => {
  expect(amountProblem('700', 20_000)).toBe('You have 200.00 EGP. Enter that or less.');
  expect(amountProblem('700', 20_000, true)).toBeNull();
  expect(amountProblem('700', 0, true)).toBeNull();
  for (const text of ['', '  ', 'abc', '1.234', '0', '1000000.01']) {
    expect(amountProblem(text, 20_000, true)).not.toBeNull();
    expect(amountProblem(text, 20_000, true)).toBe(amountProblem(text, 20_000));
  }
});
