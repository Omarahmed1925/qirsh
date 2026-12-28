import type { Transfer } from '../api';
import { formatAmount, isOut, signed } from '../money';
import { Face } from './Face';
import { LOCALE, t as tr } from '../i18n';

export function describe(t: Transfer) {
  if (t.reversesTransferId) {
    // The money went back, so whoever sends it now had received it before.
    return t.counterparty === null ? tr('Reversal: added money')
      : tr(t.kind === 'SENT' ? 'Reversal: payment from {email}' : 'Reversal: payment to {email}', { email: t.counterparty });
  }
  if (t.kind === 'TO_JAR') return tr('Into your jar {jar}', { jar: t.jar ?? '' });
  if (t.kind === 'FROM_JAR') return tr('Out of your jar {jar}', { jar: t.jar ?? '' });
  return t.kind === 'TOP_UP' ? tr('Added money') : tr(t.kind === 'SENT' ? 'To {counterparty}' : 'From {counterparty}', { counterparty: t.counterparty ?? '' });
}

/**
 * What to say after a payment. `alreadyKnown` means an earlier try had gone through, so nothing moved just now. `balance`
 * decides how to pay again, so it must already include that earlier payment.
 */
export function announce(t: Transfer, alreadyKnown: boolean, balance: number) {
  const amount = tr('{amount} EGP', { amount: formatAmount(t.amount) });
  const sent = t.kind === 'SENT';
  if (alreadyKnown) {
    return tr('Your earlier {amount} had already gone through, so nothing more was moved. {more}', { amount, more: !sent ? tr('To add more, add it once more.')
        : balance < t.amount ? tr('To pay again, add money first, then send it once more.')
          : tr('To pay again, send it once more.') });
  }
  return sent ? tr('Sent {amount} to {counterparty}', { amount, counterparty: t.counterparty ?? '' }) : tr('Added {amount}', { amount });
}

export const time = new Intl.DateTimeFormat(LOCALE, { hour: 'numeric', minute: '2-digit', hour12: true });
const day = new Intl.DateTimeFormat(LOCALE, { weekday: 'long', day: 'numeric', month: 'long' });

export function dayName(iso: string) {
  const date = new Date(iso);
  const today = new Date();
  const yesterday = new Date(today);
  yesterday.setDate(today.getDate() - 1);
  if (date.toDateString() === today.toDateString()) return tr('Today');
  return date.toDateString() === yesterday.toDateString() ? tr('Yesterday') : day.format(date);
}

/** Puts what comes newest first under the days it happened on. */
export function byDay<T extends { createdAt: string }>(all: T[]) {
  const days: { name: string; items: T[] }[] = [];
  for (const item of all) {
    const name = dayName(item.createdAt);
    if (days.at(-1)?.name !== name) days.push({ name, items: [] });
    days.at(-1)!.items.push(item);
  }
  return days;
}

/** `dayLevel` is the heading level of a day: one below the title above the list. */
export function Activity({ transfers, dayLevel: Day = 'h3' }: { transfers: Transfer[]; dayLevel?: 'h2' | 'h3' }) {
  return byDay(transfers).map(({ name, items }) => (
    <section key={name} className="day">
      <Day>{name}</Day>
      <ul>
        {items.map((t) => (
          <li key={t.id}>
            <Face email={t.counterparty} jar={t.jar !== null} />
            <span className="who">{describe(t)}</span>
            <span className={isOut(t.kind) ? 'amount' : 'amount in'}>{signed(t.kind, t.amount)}</span>
            {t.note && <span className="message"><bdi>{t.note}</bdi></span>}
            <time dateTime={t.createdAt}>{time.format(new Date(t.createdAt))}</time>
          </li>
        ))}
      </ul>
    </section>
  ));
}
