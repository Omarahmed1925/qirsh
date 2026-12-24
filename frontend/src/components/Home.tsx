import { useCallback, useEffect, useRef, useState } from 'react';
import { ApiError, api, session, type Transfer, type Wallet } from '../api';
import { formatAmount } from '../money';
import { Activity } from './Activity';
import { MoneyForm } from './MoneyForm';
import { AlertIcon, Button, useReducedMotion } from './ui';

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
      const t = reduced ? 1 : Math.min(1, (now - start) / 700);
      current.current = Math.round(from + (piasters - from) * (1 - (1 - t) ** 3));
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

export function Home({ onLoaded, onMoved }: {
  onLoaded: (wallet: Wallet, transfers: Transfer[]) => void;
  onMoved: (transfer: Transfer, alreadyKnown: boolean) => void;
}) {
  const [wallet, setWallet] = useState<Wallet | null>(null);
  const [transfers, setTransfers] = useState<Transfer[]>([]);
  const [pages, setPages] = useState({ loaded: 0, hasMore: false });
  const [older, setOlder] = useState<'idle' | 'loading' | 'failed'>('idle');
  const [failure, setFailure] = useState<string | null>(null);
  const [form, setForm] = useState<'send' | 'top-up' | null>(null);
  const sendButton = useRef<HTMLButtonElement>(null);
  const topUpButton = useRef<HTMLButtonElement>(null);

  const load = useCallback(async () => {
    setFailure(null);
    try {
      const [nextWallet, page] = await Promise.all([api.wallet(), api.transfers()]);
      setWallet(nextWallet);
      setTransfers(page.items);
      setPages({ loaded: 1, hasMore: page.hasMore });
      onLoaded(nextWallet, page.items);
    } catch (error) {
      if (session.exists()) setFailure((error as ApiError).message);
    }
  }, [onLoaded]);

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
    const opener = form === 'send' ? sendButton : topUpButton;
    setForm(null);
    requestAnimationFrame(() => opener.current?.focus());
  }

  if (!wallet && failure) {
    return (
      <div className="failed" role="alert">
        <h1>Your wallet didn't load</h1>
        <p>{failure}</p>
        <Button onClick={load}>Try again</Button>
      </div>
    );
  }
  if (!wallet) return <Skeleton />;

  const frozen = wallet.status === 'FROZEN';
  const empty = wallet.balance === 0;
  return (
    <>
      <h1 className="balance-label">Your balance</h1>
      <Balance piasters={wallet.balance} />
      {failure && <p className="banner danger" role="alert"><AlertIcon /> This may be out of date. {failure}</p>}
      {frozen && <p className="banner"><AlertIcon /> Your wallet is frozen, so money can't move in or out.</p>}
      {form ? (
        <MoneyForm key={form} kind={form} balance={wallet.balance} onCancel={close} onDone={(transfer) => {
          close();
          // A retry returns the first transfer. If it's in the list already, nothing moved just now.
          const alreadyKnown = transfers.some((t) => t.id === transfer.id);
          if (!alreadyKnown) {
            // Show the result now, then let the server confirm it.
            setWallet({ ...wallet, balance: wallet.balance + (transfer.kind === 'SENT' ? -transfer.amount : transfer.amount) });
          }
          onMoved(transfer, alreadyKnown);
          void load();
        }} />
      ) : (
        <div className="row">
          <Button ref={sendButton} kind={empty ? 'secondary' : 'primary'} disabled={frozen || empty} onClick={() => setForm('send')}>Send money</Button>
          <Button ref={topUpButton} kind={empty ? 'primary' : 'secondary'} disabled={frozen} onClick={() => setForm('top-up')}>Add money</Button>
        </div>
      )}
      <section className="activity" aria-labelledby="activity-title">
        <h2 id="activity-title">Activity</h2>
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
