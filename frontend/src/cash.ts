/** The Egyptian notes and coins in use, in piasters, largest first. */
import { t } from './i18n';
export const PIECES = [20_000, 10_000, 5_000, 2_000, 1_000, 500, 100, 50, 25, 10, 5] as const;
export type Piece = (typeof PIECES)[number];

/** What is worth less than this is a coin. The pound is one too: its note is hardly seen any more. */
export const isNote = (piece: Piece) => piece >= 500;

/** An amount as the fewest notes and coins, largest first. `rest` is what no coin can pay: 0 to 4 piasters. */
export function asCash(piasters: number): { pieces: { piece: Piece; count: number }[]; rest: number } {
  let rest = piasters;
  const pieces = PIECES.map((piece) => {
    const count = Math.floor(rest / piece);
    rest -= count * piece;
    return { piece, count };
  }).filter(({ count }) => count > 0);
  return { pieces, rest };
}

/** What no coin can pay. */
export const restInWords = (rest: number) => (rest === 1 ? t('1 more piaster') : t('{count} more piasters', { count: rest }));

/** "100 EGP" or "25 piasters" */
export const pieceName = (piece: Piece) => (piece >= 100 ? t('{amount} EGP', { amount: piece / 100 }) : t('{count} piasters', { count: piece }));

/** "one 100 EGP note, two 1 EGP coins" is too long to hear for each jar, so: "1 × 100 EGP, 2 × 1 EGP". */
export const cashInWords = (piasters: number) => {
  const { pieces, rest } = asCash(piasters);
  return [
    ...pieces.map(({ piece, count }) => `${count.toLocaleString('en')} × ${pieceName(piece)}`),
    ...(rest ? [restInWords(rest)] : []),
  ].join(', ');
};
