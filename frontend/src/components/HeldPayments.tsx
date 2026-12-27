import type { HeldPayment, HeldPaymentList } from '../api';
import { formatAmount } from '../money';
import { shownTime } from './AdminTransfers';
import { breakable } from './ui';

/** What to say right after sending. Either way the money is still in the wallet. */
export function announceHeld(p: HeldPayment) {
  const payment = `${formatAmount(p.amount)} EGP to ${p.counterparty}`;
  return p.status === 'HELD'
    ? `${payment} is waiting for a check. It hasn't left your wallet, so don't send it again.`
    : `${payment} wasn't sent. It was declined after a check, and no money moved.`;
}

export const stateOf = (p: HeldPayment) => (p.status === 'HELD' ? 'Waiting for a check' : 'Not sent: declined after a check');

/** Payments that didn't move any money, so they aren't in "Activity" and have no sign. Hidden when there are none. */
export function HeldPayments({ list }: { list: HeldPaymentList }) {
  if (list.items.length === 0) return null;
  return (
    <section className="held" aria-labelledby="held-title">
      <h2 id="held-title">Held payments</h2>
      <ul>
        {list.items.map((p) => (
          <li key={p.id}>
            <span className="who">{breakable(`To ${p.counterparty}`)}</span>
            <span className="amount">{formatAmount(p.amount)}</span>
            <span className="status">{stateOf(p)}</span>
            <time dateTime={p.createdAt}>{shownTime(p.createdAt)}</time>
          </li>
        ))}
      </ul>
      {list.hasMore && <p className="note">Only the newest {list.items.length} are shown.</p>}
    </section>
  );
}
