import { useRef, useState } from 'react';
import { ApiError, api, type HeldPayment, type HeldPaymentList } from '../api';
import { formatAmount } from '../money';
import { shownTime } from './AdminTransfers';
import { AlertIcon, Button, breakable } from './ui';

const paymentOf = (p: HeldPayment) => `${formatAmount(p.amount)} EGP to ${p.counterparty}`;

/** What to say right after sending. Either way the money is still in the wallet. */
export function announceHeld(p: HeldPayment) {
  const payment = paymentOf(p);
  switch (p.status) {
    case 'HELD': return `${payment} is waiting for a check. It hasn't left your wallet, so don't send it again.`;
    case 'DECLINED': return `${payment} wasn't sent. It was declined after a check, and no money moved.`;
    case 'CANCELLED': return `${payment} wasn't sent. You cancelled it, and no money moved.`;
    case 'EXPIRED': return `${payment} wasn't sent. Nobody checked it within 7 days, and no money moved.`;
  }
}

export const stateOf = (p: HeldPayment) => ({
  HELD: 'Waiting for a check',
  DECLINED: 'Not sent: declined after a check',
  CANCELLED: 'Not sent: you cancelled it',
  EXPIRED: 'Not sent: nobody checked it within 7 days',
})[p.status];

/** Payments that didn't move any money, so they aren't in "Activity" and have no sign. Hidden when there are none. */
export function HeldPayments({ list, onCancelled, onTooLate }: {
  list: HeldPaymentList;
  /** This payment is about to go. */
  onCancelled: (payment: HeldPayment, message: string) => void;
  /** It ended in another way first, so the wallet on the page is out of date. */
  onTooLate: (message: string) => void;
}) {
  const [cancelling, setCancelling] = useState<number | null>(null);
  const [failed, setFailed] = useState<{ id: number; why: string } | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  if (list.items.length === 0) return null;

  async function cancel(p: HeldPayment) {
    if (cancelling !== null) return;
    setCancelling(p.id);
    setFailed(null);
    try {
      await api.cancelHeld(p.id);
      title.current?.focus(); // the button is about to go
      onCancelled(p, `Cancelled. ${paymentOf(p)} won't be sent.`);
    } catch (error) {
      const { code, message } = error as ApiError;
      if (code === 'ALREADY_DECIDED') {
        title.current?.focus();
        onTooLate(message);
      } else setFailed({ id: p.id, why: code === 'OFFLINE' ? "We didn't hear back. Try again." : message });
    }
    setCancelling(null);
  }

  return (
    <section className="held" aria-labelledby="held-title">
      <h2 id="held-title" ref={title} tabIndex={-1}>Held payments</h2>
      <ul>
        {list.items.map((p) => (
          <li key={p.id}>
            <span className="who">{breakable(`To ${p.counterparty}`)}</span>
            <span className="amount">{formatAmount(p.amount)}</span>
            {p.note && <span className="message"><bdi>{p.note}</bdi></span>}
            <span className="status">{stateOf(p)}</span>
            <time dateTime={p.createdAt}>{shownTime(p.createdAt)}</time>
            {p.status === 'HELD' && (
              <Button kind="quiet" busy={cancelling === p.id} busyLabel="Cancelling" onClick={() => void cancel(p)}>
                Cancel payment<span className="sr-only"> of {paymentOf(p)}</span>
              </Button>
            )}
            <div className="refusal" role="alert">
              {failed?.id === p.id && <p className="note error"><AlertIcon /> {failed.why}</p>}
            </div>
          </li>
        ))}
      </ul>
      {list.hasMore && <p className="note">Only the newest {list.items.length} are shown.</p>}
    </section>
  );
}
