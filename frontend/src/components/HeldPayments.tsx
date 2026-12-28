import { useRef, useState } from 'react';
import { ApiError, api, type HeldPayment, type HeldPaymentList } from '../api';
import { formatAmount } from '../money';
import { Face } from './Face';
import { shownTime } from './AdminTransfers';
import { AlertIcon, Button, breakable } from './ui';
import { t } from '../i18n';

const paymentOf = (p: HeldPayment) => t('{amount} EGP to {counterparty}', { amount: formatAmount(p.amount), counterparty: p.counterparty });

/** What to say right after sending. Either way the money is still in the wallet. */
export function announceHeld(p: HeldPayment) {
  const payment = paymentOf(p);
  switch (p.status) {
    case 'HELD': return t("{payment} is waiting for a check. It hasn't left your wallet, so don't send it again.", { payment });
    case 'DECLINED': return t("{payment} wasn't sent. It was declined after a check, and no money moved.", { payment });
    case 'CANCELLED': return t("{payment} wasn't sent. You cancelled it, and no money moved.", { payment });
    case 'EXPIRED': return t("{payment} wasn't sent. Nobody checked it within 7 days, and no money moved.", { payment });
  }
}

export const stateOf = (p: HeldPayment) => ({
  HELD: t('Waiting for a check'),
  DECLINED: t('Not sent: declined after a check'),
  CANCELLED: t('Not sent: you cancelled it'),
  EXPIRED: t('Not sent: nobody checked it within 7 days'),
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
      onCancelled(p, t("Cancelled. {payment} won't be sent.", { payment: paymentOf(p) }));
    } catch (error) {
      const { code, message } = error as ApiError;
      if (code === 'ALREADY_DECIDED') {
        title.current?.focus();
        onTooLate(message);
      } else setFailed({ id: p.id, why: code === 'OFFLINE' ? t("We didn't hear back. Try again.") : message });
    }
    setCancelling(null);
  }

  return (
    <section className="held" aria-labelledby="held-title">
      <h2 id="held-title" ref={title} tabIndex={-1}>{t('Held payments')}</h2>
      <ul>
        {list.items.map((p) => (
          <li key={p.id}>
            <Face email={p.counterparty} />
            <span className="who">{breakable(t('To {counterparty}', { counterparty: p.counterparty }))}</span>
            <span className="amount">{formatAmount(p.amount)}</span>
            {p.note && <span className="message"><bdi>{p.note}</bdi></span>}
            <span className="status">{stateOf(p)}</span>
            <time dateTime={p.createdAt}>{shownTime(p.createdAt)}</time>
            {p.status === 'HELD' && (
              <Button kind="quiet" busy={cancelling === p.id} busyLabel={t('Cancelling')} onClick={() => void cancel(p)}>
                {t('Cancel payment')}<span className="sr-only"> {t('of {payment}', { payment: paymentOf(p) })}</span>
              </Button>
            )}
            <div className="refusal" role="alert">
              {failed?.id === p.id && <p className="note error"><AlertIcon /> {failed.why}</p>}
            </div>
          </li>
        ))}
      </ul>
      {list.hasMore && <p className="note">{t('Only the newest {count} are shown.', { count: list.items.length })}</p>}
    </section>
  );
}
