import { useCallback, useEffect, useRef, useState } from 'react';
import { forgetLink, linkToken, session, type HeldPayment, type Transfer } from './api';
import { announce } from './components/Activity';
import { Admin } from './components/Admin';
import { Auth } from './components/Auth';
import { announceHeld } from './components/HeldPayments';
import { Home } from './components/Home';
import { LinkPage, type Entry } from './components/LinkPage';
import { Button, ThemeButton, Toast, type ToastMessage } from './components/ui';
import { useGlide, useReducedMotion } from './motion';
import { Coin, type CoinEvent } from './stage/Coin';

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
  const [event, setEvent] = useState<CoinEvent | null>(null);
  const [toast, setToast] = useState<ToastMessage | null>(null);
  const closeToast = useCallback(() => setToast(null), []);
  const still = useReducedMotion();
  const page = useRef<HTMLElement>(null);
  useGlide(page);

  const leave = useCallback((why: string | null) => {
    session.end();
    setLoggedIn(false);
    setNotice(why);
    setEntry(why ? 'login' : 'register');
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
    setEvent({ id, type: t.kind === 'SENT' ? 'send' : 'top-up' });
  }

  /** Nothing moved, so the coin stays where it is. The person must not send it again, so the message stays. */
  const onHeld = (payment: HeldPayment) => setToast({ id: nextId(), text: announceHeld(payment), stays: true, failed: true });

  const person = loggedIn ? session.person() : null;
  const admin = person?.isAdmin === true;
  const adminPage = admin && atAdmin;
  const inPageToast = <Toast inPage message={toast?.stays ? toast : null} onDone={closeToast} />;

  return (
    <div className="app">
      <div className="stage">
        <Coin event={event} still={still} />
      </div>
      <div className="side">
        <header>
          <span className="wordmark">Qirsh</span>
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
          <main ref={page}>
            {adminPage
              ? <Admin message={inPageToast} onDone={(text) => setToast({ id: nextId(), text, stays: false })}
                  onFailed={(text) => setToast({ id: nextId(), text, stays: true, failed: true })} />
              : loggedIn
              ? <Home entered={entered} onMoved={onMoved} onHeld={onHeld} message={inPageToast}
                  onCancelled={(text) => setToast({ id: nextId(), text, stays: false })}
                  onTooLate={(text) => setToast({ id: nextId(), text, stays: true, failed: true })} />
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
