import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import {
  ApiError, alreadyWentThrough, api, hasUnconfirmed, isHeld, session, type HeldPayment, type HeldPaymentList, type Transfer,
  type Wallet,
} from '../api';
import { useReducedMotion } from '../motion';
import { formatAmount } from '../money';
import { Activity } from './Activity';
import { HeldPayments } from './HeldPayments';
import { MoneyForm } from './MoneyForm';
import { Statement } from './Statement';
import { AlertIcon, Button } from './ui';

/** Counts from the old balance to the new one, so a change is seen and not just replaced. */
function Balance({ piasters }: { piasters: number }) {
  const [shown, setShown] = useState(piasters);
  const current = useRef(piasters);
  const reduced = useReducedMotion();
  useEffect(() => {
    const from = current.current;
    let frame = 0;
    let start: number | null = null;
    const step = (now: number) => {
      start ??= now;
      const t = reduced ? 1 : Math.min(1, (now - start) / 1000);
      current.current = Math.round(from + (piasters - from) * (1 - (1 - t) ** 4));
      setShown(current.current);
      if (t < 1) frame = requestAnimationFrame(step);
    };
    if (from !== piasters) frame = requestAnimationFrame(step);
    return () => cancelAnimationFrame(frame);
  }, [piasters, reduced]);
  return (
    <p className="balance">
      <span className="sr-only">You have {formatAmount(piasters)} EGP</span>
      <span aria-hidden="true">{formatAmount(shown)} <small>EGP</small></span>
    </p>
  );
}

export function Home({ entered, message, onMoved, onHeld, onCancelled, onTooLate }: {
  /** The person just logged in or opened the wallet, and didn't reload the page. */
  entered: boolean;
  /** Sits above the buttons and the form, so it's seen and covers neither. */
  message: ReactNode;
  /** `balance` was loaded together with the known transfers, so it includes a payment that is among them. */
  onMoved: (transfer: Transfer, alreadyKnown: boolean, balance: number) => void;
  /** The payment waits for a check, or was declined. No money moved. */
  onHeld: (payment: HeldPayment) => void;
  /** A held payment was cancelled, or had ended before it could be. */
  onCancelled: (message: string) => void;
  onTooLate: (message: string) => void;
}) {
  const [wallet, setWallet] = useState<Wallet | null>(null);
  const [transfers, setTransfers] = useState<Transfer[]>([]);
  const [held, setHeld] = useState<HeldPaymentList>({ items: [], hasMore: false });
  const [pages, setPages] = useState({ loaded: 0, hasMore: false });
  const [older, setOlder] = useState<'idle' | 'loading' | 'failed'>('idle');
  const [failure, setFailure] = useState<string | null>(null);
  const [form, setForm] = useState<'send' | 'top-up' | null>(null);
  const sendButton = useRef<HTMLButtonElement>(null);
  const topUpButton = useRef<HTMLButtonElement>(null);
  /** The form that was just closed. Its button takes the focus. */
  const closed = useRef<typeof form>(null);
  const frozenBanner = useRef<HTMLParagraphElement>(null);
  const title = useRef<HTMLHeadingElement>(null);
  /** The button that was pressed is gone, so the title takes the focus when the wallet appears or fails to. */
  const takeFocus = useRef(entered);

  const load = useCallback(async () => {
    setFailure(null);
    try {
      const [nextWallet, page, nextHeld] = await Promise.all([api.wallet(), api.transfers(), api.heldPayments()]);
      setWallet(nextWallet);
      setTransfers(page.items);
      setHeld(nextHeld);
      setPages({ loaded: 1, hasMore: page.hasMore });
    } catch (error) {
      if (session.exists()) setFailure((error as ApiError).message);
    }
  }, []);

  useEffect(() => { void load(); }, [load]);

  // Someone may have paid you while you were in another tab.
  useEffect(() => {
    const refresh = () => { if (document.visibilityState === 'visible') void load(); };
    document.addEventListener('visibilitychange', refresh);
    return () => document.removeEventListener('visibilitychange', refresh);
  }, [load]);

  async function loadOlder() {
    setOlder('loading');
    try {
      const page = await api.transfers(pages.loaded);
      // New transfers push old ones to the next page, so one can arrive twice.
      setTransfers((known) => [...known, ...page.items.filter((t) => !known.some((k) => k.id === t.id))]);
      setPages({ loaded: pages.loaded + 1, hasMore: page.hasMore });
      setOlder('idle');
    } catch {
      setOlder('failed');
    }
  }

  function close() {
    closed.current = form;
    setForm(null);
  }

  // In an effect, because the buttons are back on the page only once React has rendered. After a payment, that can be
  // later than the next frame.
  useLayoutEffect(() => {
    if (form || !closed.current) return;
    const opener = closed.current === 'send' ? sendButton : topUpButton;
    closed.current = null;
    // Sending the whole balance disables "Send money", and a disabled button can't take the focus. A freeze disables both.
    (frozenBanner.current ?? (opener.current?.disabled ? topUpButton : opener).current)?.focus();
  }, [form]);

  const loaded = wallet !== null;
  useLayoutEffect(() => {
    if (!takeFocus.current || !title.current) return;
    if (document.activeElement === document.body) title.current.focus();
    if (loaded) takeFocus.current = false;
  }, [loaded, failure]);

  if (!wallet && failure) {
    return (
      <div className="failed">
        <AlertIcon />
        <h1 ref={title} tabIndex={-1}>Your wallet didn't load</h1>
        <p role="alert">{failure}</p>
        <Button onClick={() => { takeFocus.current = true; void load(); }}>Try again</Button>
      </div>
    );
  }
  if (!wallet) return <Skeleton />;

  const frozen = wallet.status === 'FROZEN';
  const empty = wallet.balance === 0;
  // An unconfirmed payment may be what emptied the wallet, so it can still be repeated. The form stops any other.
  const canSend = !frozen && (!empty || hasUnconfirmed());
  return (
    <>
      <h1 className="balance-label" ref={title} tabIndex={-1}>Your balance</h1>
      <Balance piasters={wallet.balance} />
      {failure && <p className="banner danger" role="alert"><AlertIcon /> This may be out of date. {failure}</p>}
      {/* Always on the page, because a screen reader reads out only what changes in a region it already knows. */}
      <div role="status">
        {frozen && (
          <p className="banner" ref={frozenBanner} tabIndex={-1}>
            <AlertIcon /> Your wallet is frozen. You can't send, add or receive money until an admin unfreezes it.
          </p>
        )}
      </div>
      {message}
      {form ? (
        <MoneyForm key={form} kind={form} balance={wallet.balance} onCheckActivity={load} onCancel={close} onDone={(outcome) => {
          close();
          if (isHeld(outcome)) {
            setHeld({ ...held, items: [outcome, ...held.items.filter((p) => p.id !== outcome.id)] });
            onHeld(outcome);
            void load();
            return;
          }
          const transfer = outcome;
          const alreadyKnown = alreadyWentThrough(transfer, transfers);
          if (!alreadyKnown) {
            // Show the result now, then let the server confirm it.
            setWallet({ ...wallet, balance: wallet.balance + (transfer.kind === 'SENT' ? -transfer.amount : transfer.amount) });
            setTransfers([transfer, ...transfers]);
          }
          onMoved(transfer, alreadyKnown, wallet.balance);
          void load();
        }} />
      ) : (
        <div className="row">
          <Button ref={sendButton} kind={empty ? 'secondary' : 'primary'} disabled={!canSend} onClick={() => setForm('send')}>Send money</Button>
          <Button ref={topUpButton} kind={empty ? 'primary' : 'secondary'} disabled={frozen} onClick={() => setForm('top-up')}>Add money</Button>
        </div>
      )}
      <HeldPayments list={held}
        onCancelled={(payment, text) => {
          const left = held.items.filter((p) => p.id !== payment.id);
          if (left.length === 0) title.current?.focus(); // the whole list is about to go
          setHeld({ ...held, items: left });
          onCancelled(text);
        }}
        onTooLate={(text) => { onTooLate(text); void load(); }} />
      <section className="activity" aria-labelledby="activity-title">
        <div className="activity-head">
          <h2 id="activity-title">Activity</h2>
          {transfers.length > 0 && <Statement />}
        </div>
        {transfers.length ? <Activity transfers={transfers} />
          : <p className="empty">Nothing has moved yet. Add money, then send some to a friend's email.</p>}
        {pages.hasMore && (
          <div className="older">
            {older === 'failed' && <p className="note error"><AlertIcon /> Older transfers didn't load.</p>}
            <Button kind="secondary" busy={older === 'loading'} busyLabel="Loading" onClick={() => { if (older !== 'loading') void loadOlder(); }}>
              {older === 'failed' ? 'Try again' : 'Show older'}
            </Button>
          </div>
        )}
      </section>
    </>
  );
}

function Skeleton() {
  return (
    <div className="skeleton" role="status" aria-label="Loading your wallet">
      <i style={{ width: '7rem' }} /><i className="tall" /><i className="buttons" />
      <i style={{ width: '6rem' }} /><i /><i /><i />
    </div>
  );
}
