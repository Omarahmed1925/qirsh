import { describe, expect, it } from 'vitest';
import { PIECES, asCash, cashInWords } from './cash';

describe('an amount in notes and coins', () => {
  it.each([
    [14_000, '1 × 100 EGP, 2 × 20 EGP'],
    [0, ''],
    [38_685, '1 × 200 EGP, 1 × 100 EGP, 1 × 50 EGP, 1 × 20 EGP, 1 × 10 EGP, 1 × 5 EGP, 1 × 1 EGP, 1 × 50 piasters, 1 × 25 piasters, 1 × 10 piasters'],
    [103, '1 × 1 EGP, 3 more piasters'],
    [1, '1 more piaster'],
    [100_000_000, '5,000 × 200 EGP'],
  ])('%i is %s', (piasters, words) => expect(cashInWords(piasters)).toBe(words));

  it('always adds up to the amount exactly', () => {
    for (let amount = 0; amount < 60_000; amount += 7) {
      const { pieces, rest } = asCash(amount);
      expect(pieces.reduce((sum, { piece, count }) => sum + piece * count, rest)).toBe(amount);
      expect(rest).toBeLessThan(5);
    }
  });

  it('goes from the largest to the smallest', () => expect([...PIECES].sort((a, b) => b - a)).toEqual([...PIECES]));
});
