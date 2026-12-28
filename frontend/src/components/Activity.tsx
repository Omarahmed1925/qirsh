import type { Transfer } from '../api';
import { formatAmount, isOut, signed } from '../money';

export function describe(t: Transfer) {
  if (t.reversesTransferId) {
    // The money went back, so whoever sends it now had received it before.
    return `Reversal: ${t.counterparty === null ? 'added money' : `payment ${t.kind === 'SENT' ? 'from' : 'to'} ${t.counterparty}`}`;
  }
  if (t.kind === 'TO_JAR') return `Into your jar ${t.jar}`;
  if (t.kind === 'FROM_JAR') return `Out of your jar ${t.jar}`;
  return t.kind === 'TOP_UP' ? 'Added money' : `${t.kind === 'SENT' ? 'To' : 'From'} ${t.counterparty}`;
}

/**
 * What to say after a payment. `alreadyKnown` means an earlier try had gone through, so nothing moved just now. `balance`
 * decides how to pay again, so it must already include that earlier payment.
 */
export function announce(t: Transfer, alreadyKnown: boolean, balance: number) {
  const amount = `${formatAmount(t.amount)} EGP`;
  const sent = t.kind === 'SENT';
  if (alreadyKnown) {
    return `Your earlier ${amount} had already gone through, so nothing more was moved. ${
      !sent ? 'To add more, add it once more.'
        : balance < t.amount ? 'To pay again, add money first, then send it once more.'
          : 'To pay again, send it once more.'}`;
  }
  return sent ? `Sent ${amount} to ${t.counterparty}` : `Added ${amount}`;
}

const time = new Intl.DateTimeFormat('en-GB', { hour: 'numeric', minute: '2-digit', hour12: true });
const day = new Intl.DateTimeFormat('en-GB', { weekday: 'long', day: 'numeric', month: 'long' });

function dayName(iso: string) {
  const date = new Date(iso);
  const today = new Date();
  const yesterday = new Date(today);
  yesterday.setDate(today.getDate() - 1);
  if (date.toDateString() === today.toDateString()) return 'Today';
  return date.toDateString() === yesterday.toDateString() ? 'Yesterday' : day.format(date);
}

/** `dayLevel` is the heading level of a day: one below the title above the list. */
export function Activity({ transfers, dayLevel: Day = 'h3' }: { transfers: Transfer[]; dayLevel?: 'h2' | 'h3' }) {
  const days: { name: string; items: Transfer[] }[] = [];
  for (const transfer of transfers) {
    const name = dayName(transfer.createdAt);
    if (days.at(-1)?.name !== name) days.push({ name, items: [] });
    days.at(-1)!.items.push(transfer);
  }
  return days.map(({ name, items }) => (
    <section key={name} className="day">
      <Day>{name}</Day>
      <ul>
        {items.map((t) => (
          <li key={t.id}>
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
