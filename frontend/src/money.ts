/** Amounts are whole piasters everywhere. They are parsed and printed as text, never through decimals. */

import type { Transfer } from './api';
import { isArabic, t } from './i18n';

/** Between Arabic words, a sign would go to the other side of its number. */
const LEFT_TO_RIGHT = isArabic ? '\u200e' : '';

export const MAX_AMOUNT = 100_000_000; // 1,000,000 EGP, the API's limit per transfer

/** "1,250.75" → 125075. Returns null if it isn't an amount. Arabic digits work too. */
export function parseAmount(input: string): number | null {
  const text = input
    .trim()
    .replace(/[٠-٩]/g, (d) => String(d.charCodeAt(0) - 0x0660))
    .replace(/٫/g, '.')
    .replace(/٬/g, ',');
  const match = /^(\d+|\d{1,3}(?:,\d{3})+)(?:\.(\d{1,2}))?$/.exec(text);
  if (!match) return null;
  const pounds = Number(match[1]!.replace(/,/g, ''));
  const piasters = pounds * 100 + Number((match[2] ?? '').padEnd(2, '0'));
  return Number.isSafeInteger(piasters) ? piasters : null;
}

/** 125075 → "1,250.75" */
export function formatAmount(piasters: number): string {
  const digits = String(Math.abs(piasters)).padStart(3, '0');
  const pounds = digits.slice(0, -2).replace(/\B(?=(\d{3})+$)/g, ',');
  return `${piasters < 0 ? `${LEFT_TO_RIGHT}−` : ''}${pounds}.${digits.slice(-2)}`;
}

/**
 * What's wrong with an amount someone typed, or null if it can be used. An unconfirmed payment may be above the balance:
 * it may be what brought the balance down, and only the server knows.
 */
export function amountProblem(input: string, balance?: number, unconfirmed = false): string | null {
  if (!input.trim()) return t('Enter an amount.');
  const amount = parseAmount(input);
  if (amount === null) return t('Enter an amount like 150 or 150.50.');
  if (amount === 0) return t('The amount must be more than zero.');
  if (amount > MAX_AMOUNT) return t('You can move at most 1,000,000 EGP at a time.');
  if (balance !== undefined && !unconfirmed && amount > balance) {
    return t('You have {amount} EGP. {more}', { amount: formatAmount(balance), more: balance === 0 ? t('Choose Cancel, then Add money.') : t('Enter that or less.') });
  }
  return null;
}

/** A bill split equally between you and others. The piasters that can't be shared are yours. The server does the same. */
export function sharesOf(total: number, others: number): { theirs: number; yours: number } {
  const theirs = Math.floor(total / (others + 1));
  return { theirs, yours: total - theirs * others };
}

/** Whether a transfer took money out of the balance. */
export const isOut = (kind: Transfer['kind']) => kind === 'SENT' || kind === 'TO_JAR';

/** An amount in a list, from the owner's side. */
export const signed = (kind: Transfer['kind'], amount: number) =>
  `${LEFT_TO_RIGHT}${isOut(kind) ? '−' : '+'}${formatAmount(amount)}`;

/** What to say when the server refuses a payment for the balance. `balance` is the one on the page, which may be old. */
export const refusedForBalance = (balance: number) => t('Your balance is too low for this transfer. {more}', { more: balance === 0 ? t('Choose Cancel, then Add money.') : t('Enter less, or choose Cancel, then Add money.') });
