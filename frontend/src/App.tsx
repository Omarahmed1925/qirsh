import { Component, Suspense, lazy, useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import { forgetLink, linkToken, session, type HeldPayment, type Transfer, type Wallet } from './api';
import { announce, describe } from './components/Activity';
import { Admin } from './components/Admin';
import { Auth } from './components/Auth';
import { announceHeld } from './components/HeldPayments';
import { Home } from './components/Home';
import { LinkPage, type Entry } from './components/LinkPage';
import { Button, ThemeButton, Toast, useReducedMotion, type ToastMessage } from './components/ui';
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

const ADMIN = '#admin';

export function App() {
  const [link, setLink] = useState(openLink); // before loggedIn, which it can end
  const [loggedIn, setLoggedIn] = useState(session.exists);
  const [atAdmin, setAtAdmin] = useState(() => location.hash === ADMIN);
  /** The person just logged in or opened the wallet: no reload, and no other page in between. */
  const [entered, setEntered] = useState(false);
  const [entry, setEntry] = useState<Entry>('register');
  const [notice, setNotice] = useState<string | null>(null);
  const [draftEmail, setDraftEmail] = useState('');
  const [wallet, setWallet] = useState<Wallet | null>(null);
  const [recent, setRecent] = useState<Transfer[]>([]);
  const [flipped, setFlipped] = useState(false);
  const [event, setEvent] = useState<StageEvent | null>(null);
  const [toast, setToast] = useState<ToastMessage | null>(null);
  const closeToast = useCallback(() => setToast(null), []);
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
      setAtAdmin(location.hash === ADMIN);
      setEntered(false);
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
    setEntered(true);
    setEvent({ id: nextId(), type: 'welcome' });
  }

  function onMoved(t: Transfer, alreadyKnown: boolean, balance: number) {
    const id = nextId();
    setToast({ id, text: announce(t, alreadyKnown, balance), stays: alreadyKnown });
    if (alreadyKnown) return;
    setFlipped(false);
    setEvent(t.kind === 'SENT' ? { id, type: 'send', toEmail: t.counterparty ?? '' } : { id, type: 'top-up' });
  }

  /** Nothing moved, so the card and the coin stay where they are. The person must not send it again, so the message stays. */
  const onHeld = (payment: HeldPayment) => setToast({ id: nextId(), text: announceHeld(payment), stays: true, failed: true });

  const entries = useMemo(
    () => recent.map((t) => ({ label: describe(t), amount: signed(t.kind, t.amount) })), [recent]);
  const person = loggedIn ? session.person() : null;
  const admin = person?.isAdmin === true;
  const adminPage = admin && atAdmin;
  const email = person?.email ?? draftEmail;
  // The back of the card shows the wallet's entries. The admin page can open before the wallet has loaded, and then the
  // card can only be turned to its front.
  const canFlip = loggedIn && (!adminPage || wallet !== null || flipped);
  const flip = () => {
    if (!canFlip) return;
    setFlipped((f) => !f);
    // The button is about to go. If it has the focus, the page's title gets it.
    if (adminPage && !wallet && document.activeElement?.matches('.stage .button')) {
      document.querySelector<HTMLElement>('.admin h1')?.focus({ preventScroll: true });
    }
  };
  const inPageToast = <Toast inPage message={toast?.stays ? toast : null} onDone={closeToast} />;

  return (
    <div className="app">
      <div className="stage">
        <CardFallback email={email}>
          <Suspense fallback={null}>
            <Stage email={email} walletId={wallet?.id ?? null} entries={entries} flipped={flipped} onFlip={flip}
              event={event} still={still} />
          </Suspense>
          {canFlip && (
            <Button kind="quiet" onClick={flip}>{flipped ? 'Show the front' : 'Show latest entries'}</Button>
          )}
        </CardFallback>
      </div>
      <div className="side">
        <header>
          <span className="account">{person?.email}</span>
          {/* Changing the hash runs onHash above, and so does the browser's Back button. */}
          {admin && (
            <Button kind="quiet" onClick={() => { location.hash = adminPage ? '' : ADMIN; }}>
              {adminPage ? 'Your wallet' : 'Admin'}
            </Button>
          )}
          <ThemeButton />
          {loggedIn && <Button kind="quiet" onClick={() => leave(null)}>Log out</Button>}
        </header>
        {/* The message that passes sticks to this box, so it never covers the header. */}
        <div className="below-header">
          <main>
            {adminPage
              ? <Admin message={inPageToast} onDone={(text) => setToast({ id: nextId(), text, stays: false })}
                  onFailed={(text) => setToast({ id: nextId(), text, stays: true, failed: true })} />
              : loggedIn
              ? <Home entered={entered} onLoaded={onLoaded} onMoved={onMoved} onHeld={onHeld} message={inPageToast} />
              : link !== null
                ? <LinkPage key={link} token={link} onEmail={setDraftEmail} onEnter={onEnter} onLeave={(to) => {
                    forgetLink();
                    setLink(null);
                    setEntry(to);
                    requestAnimationFrame(() => document.querySelector<HTMLInputElement>('main input')?.focus());
                  }} />
                : <Auth start={entry} notice={notice} email={draftEmail} onEmail={setDraftEmail} onEnter={onEnter} />}
          </main>
          <Toast message={toast?.stays ? null : toast} onDone={closeToast} />
        </div>
      </div>
    </div>
  );
}
