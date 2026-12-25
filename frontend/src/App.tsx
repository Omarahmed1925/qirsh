import { Component, Suspense, lazy, useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import { forgetLink, linkToken, session, type Transfer, type Wallet } from './api';
import { describe } from './components/Activity';
import { Auth } from './components/Auth';
import { Home } from './components/Home';
import { LinkPage, type Entry } from './components/LinkPage';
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

/** A link may be for someone else than the login in this tab, so opening one ends that login. */
function openLink() {
  const token = linkToken();
  if (token !== null) session.end();
  return token;
}

export function App() {
  const [link, setLink] = useState(openLink); // before loggedIn, which it can end
  const [loggedIn, setLoggedIn] = useState(session.exists);
  const [entry, setEntry] = useState<Entry>('register');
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
    setEntry(why ? 'login' : 'register');
    setWallet(null);
    setRecent([]);
    setFlipped(false);
    setEvent(null);
    setToast(null);
  }, []);

  useEffect(() => session.onEnded(() => leave('Your login ended. Log in again to continue.')), [leave]);

  // A link pasted into a tab that already shows Qirsh doesn't load the page again.
  useEffect(() => {
    const onHash = () => {
      const token = openLink();
      if (token !== null) leave(null);
      setLink(token);
    };
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, [leave]);

  const onLoaded = useCallback((next: Wallet, transfers: Transfer[]) => {
    setWallet(next);
    setRecent(transfers.slice(0, 5));
  }, []);

  function onEnter() {
    forgetLink();
    setLink(null);
    setNotice(null);
    setLoggedIn(true);
    setEvent({ id: nextId(), type: 'welcome' });
  }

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
            : link !== null
              ? <LinkPage key={link} token={link} onEmail={setDraftEmail} onEnter={onEnter} onLeave={(to) => {
                  forgetLink();
                  setLink(null);
                  setEntry(to);
                  requestAnimationFrame(() => document.querySelector<HTMLInputElement>('main input')?.focus());
                }} />
              : <Auth start={entry} notice={notice} email={draftEmail} onEmail={setDraftEmail} onEnter={onEnter} />}
        </main>
        <Toast message={toast} onDone={useCallback(() => setToast(null), [])} />
      </div>
    </div>
  );
}
