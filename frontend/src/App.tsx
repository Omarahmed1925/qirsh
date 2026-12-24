import { Component, Suspense, lazy, useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import { session, type Transfer, type Wallet } from './api';
import { describe } from './components/Activity';
import { Auth } from './components/Auth';
import { Home } from './components/Home';
import { Button, ThemeButton, Toast, useReducedMotion } from './components/ui';
import { formatAmount } from './money';
import type { StageEvent } from './stage/Stage';
import { signed } from './stage/format';

const Stage = lazy(() => import('./stage/Stage'));

/** No WebGL, or it crashed: a plain card, and everything else keeps working. */
class CardFallback extends Component<{ email: string; children: ReactNode }, { failed: boolean }> {
  override state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  override render() {
    return this.state.failed
      ? <div className="flat-card"><b>Qirsh</b><span>{this.props.email || 'your@email.com'}</span></div>
      : this.props.children;
  }
}

let eventId = 0;
const nextId = () => ++eventId;

export function App() {
  const [loggedIn, setLoggedIn] = useState(session.exists);
  const [notice, setNotice] = useState<string | null>(null);
  const [draftEmail, setDraftEmail] = useState('');
  const [wallet, setWallet] = useState<Wallet | null>(null);
  const [recent, setRecent] = useState<Transfer[]>([]);
  const [flipped, setFlipped] = useState(false);
  const [event, setEvent] = useState<StageEvent | null>(null);
  const [toast, setToast] = useState<{ id: number; text: string } | null>(null);
  const still = useReducedMotion();

  const leave = useCallback((why: string | null) => {
    session.end();
    setLoggedIn(false);
    setNotice(why);
    setWallet(null);
    setRecent([]);
    setFlipped(false);
    setEvent(null);
    setToast(null);
  }, []);

  useEffect(() => session.onEnded(() => leave('Your login ended. Log in again to continue.')), [leave]);

  const onLoaded = useCallback((next: Wallet, transfers: Transfer[]) => {
    setWallet(next);
    setRecent(transfers.slice(0, 5));
  }, []);

  function onMoved(t: Transfer, alreadyKnown: boolean) {
    const id = nextId();
    if (alreadyKnown) {
      setToast({ id, text: `Your earlier ${formatAmount(t.amount)} EGP had already gone through, so nothing more was moved.` });
      return;
    }
    setFlipped(false);
    setEvent(t.kind === 'SENT' ? { id, type: 'send', toEmail: t.counterparty ?? '' } : { id, type: 'top-up' });
    setToast({
      id,
      text: t.kind === 'SENT' ? `Sent ${formatAmount(t.amount)} EGP to ${t.counterparty}` : `Added ${formatAmount(t.amount)} EGP`,
    });
  }

  const entries = useMemo(
    () => recent.map((t) => ({ label: describe(t), amount: signed(t.kind, t.amount) })), [recent]);
  const email = wallet?.email ?? draftEmail;
  const flip = () => { if (loggedIn) setFlipped((f) => !f); };

  return (
    <div className="app">
      <div className="stage">
        <CardFallback email={email}>
          <Suspense fallback={null}>
            <Stage email={email} walletId={wallet?.id ?? null} entries={entries} flipped={flipped} onFlip={flip}
              event={event} still={still} />
          </Suspense>
          {loggedIn && (
            <Button kind="quiet" onClick={flip}>{flipped ? 'Show the front' : 'Show latest entries'}</Button>
          )}
        </CardFallback>
      </div>
      <div className="side">
        <header>
          <span className="account">{wallet?.email}</span>
          <ThemeButton />
          {loggedIn && <Button kind="quiet" onClick={() => leave(null)}>Log out</Button>}
        </header>
        <main>
          {loggedIn
            ? <Home onLoaded={onLoaded} onMoved={onMoved} />
            : <Auth notice={notice} email={draftEmail} onEmail={setDraftEmail} onEnter={() => {
                setNotice(null);
                setLoggedIn(true);
                setEvent({ id: nextId(), type: 'welcome' });
              }} />}
        </main>
        <Toast message={toast} onDone={useCallback(() => setToast(null), [])} />
      </div>
    </div>
  );
}
