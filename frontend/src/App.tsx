import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { forgetLink, linkToken, session } from './api';
import { announce } from './components/Activity';
import { Auth } from './components/Auth';
import { Inside, pageOf } from './components/Inside';
import { LinkPage, type Entry } from './components/LinkPage';
import { LanguageButton, ThemeButton, Toast, type ToastMessage } from './components/ui';
import { useGlide, useReducedMotion } from './motion';
import { formatAmount } from './money';
import { readPayLink } from './payLink';
import { Coin, type CoinEvent } from './stage/Coin';
import { Rosette } from './stage/Rosette';
import { t } from './i18n';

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
  const [hash, setHash] = useState(() => location.hash);
  /** The person just logged in or opened the wallet: no reload, and no other page in between. */
  const [entered, setEntered] = useState(false);
  const payLink = useMemo(() => readPayLink(hash), [hash]);
  // Whoever opens a link to pay someone most likely has an account.
  const [entry, setEntry] = useState<Entry>(payLink ? 'login' : 'register');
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
    // The next person starts in the wallet. But a login that ended by itself was about to pay, and still wants to.
    if (why && readPayLink(location.hash)) return;
    if (linkToken() === null) history.replaceState(null, '', location.pathname + location.search);
    setHash('');
  }, []);

  useEffect(() => session.onEnded(() => leave(t('Your login ended. Log in again to continue.'))), [leave]);

  // A link pasted into a tab that already shows Qirsh doesn't load the page again.
  useEffect(() => {
    const onHash = () => {
      const token = openLink();
      if (token !== null) leave(null);
      setLink(token);
      setHash(location.hash);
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

  const coin = <Coin event={event} still={still} />;
  const person = loggedIn ? session.person() : null;
  if (person) {
    return (
      <Inside person={person} payLink={payLink}
        onLinkUsed={() => {
          history.replaceState(null, '', location.pathname + location.search);
          setHash('');
        }} page={pageOf(hash, person.isAdmin)} entered={entered} coin={coin} toast={toast} closeToast={closeToast}
        say={(text, { stays = false, failed = false, news = false } = {}) => setToast({ id: nextId(), text, stays, failed, news })}
        onReceived={() => setEvent({ id: nextId(), type: 'top-up' })}
        onLeave={() => { session.leave(); leave(null); }}
        onMoved={({ transfer, alreadyKnown, balance }) => {
          const id = nextId();
          setToast({ id, text: announce(transfer, alreadyKnown, balance), stays: alreadyKnown });
          if (!alreadyKnown) setEvent({ id, type: transfer.kind === 'SENT' ? 'send' : 'top-up' });
        }} />
    );
  }

  return (
    <div className="app">
      <div className="stage">
        <Rosette still={still} />
        {coin}
      </div>
      <div className="side">
        <header>
          <span className="wordmark">{t('Qirsh')}</span>
          <LanguageButton />
          <ThemeButton />
        </header>
        {/* The message that passes sticks to this box, so it never covers the header. */}
        <div className="below-header">
          <main ref={page}>
            {link !== null
                ? <LinkPage key={link} token={link} onEmail={setDraftEmail} onEnter={onEnter} onLeave={(to) => {
                    forgetLink();
                    setLink(null);
                    setEntry(to);
                    requestAnimationFrame(() => document.querySelector<HTMLInputElement>('main input')?.focus());
                  }} />
                : <Auth start={entry} notice={notice ?? (payLink && (payLink.amount ? t('Log in to pay {email} {amount} EGP.', { email: payLink.email, amount: formatAmount(payLink.amount) }) : t('Log in to pay {email}.', { email: payLink.email })))} email={draftEmail} onEmail={setDraftEmail} onEnter={onEnter} />}
          </main>
          <Toast message={toast} onDone={closeToast} />
        </div>
      </div>
    </div>
  );
}
