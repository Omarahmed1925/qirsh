/**
 * A link that opens the wallet with a payment filled in, for a QR code. It never pays by itself. What it holds comes after
 * the "#", so it's never sent to a server and isn't in any log.
 */
import { MAX_AMOUNT } from './money';

export interface PayLink { email: string; amount: number | null }

export const isEmail = (text: string) => /^\S+@\S+\.\S+$/.test(text);

export function payLinkTo(email: string, amount: number | null, address = location.origin + location.pathname): string {
  // A "." after the amount would be lost when a chat app makes the text a link, so the amount is in piasters.
  return `${address}#pay=${encodeURIComponent(email)}${amount ? `&amount=${amount}` : ''}`;
}

/** Null if this isn't one. Anyone can make one, so nothing in it is trusted: an amount that can't be sent is left out. */
export function readPayLink(hash: string): PayLink | null {
  if (!hash.startsWith('#pay=')) return null;
  const values = new URLSearchParams(hash.slice(1));
  const email = values.get('pay')!.trim().toLowerCase();
  if (!isEmail(email) || email.length > 254) return null;
  const amount = /^[1-9]\d{0,8}$/.test(values.get('amount') ?? '') ? Number(values.get('amount')) : null;
  return { email, amount: amount !== null && amount <= MAX_AMOUNT ? amount : null };
}
