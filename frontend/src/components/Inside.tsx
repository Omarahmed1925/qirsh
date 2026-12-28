import { useEffect, useRef, type CSSProperties, type ReactNode } from 'react';
import type { HeldPayment } from '../api';
import { useGlide } from '../motion';
import type { PayLink } from '../payLink';
import { useNotifications } from '../useNotifications';
import { useWallet, type Outcome } from '../useWallet';
import { Account } from './Account';
import { ActivityPage } from './ActivityPage';
import { Admin } from './Admin';
import { announceHeld } from './HeldPayments';
import { Home } from './Home';
import { Jars } from './Jars';
import { Notifications, tell } from './Notifications';
import { Requests } from './Requests';
import { BellIcon, Button, LanguageButton, ThemeButton, Toast, type ToastMessage } from './ui';
import { t } from '../i18n';

const icon = (path: string) => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d={path} fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

const PERSON = icon('M10 10a3.2 3.2 0 1 0 0-6.4A3.2 3.2 0 0 0 10 10Zm-6 7c.4-3 2.8-4.7 6-4.7s5.6 1.7 6 4.7');

/** The pages after the login, in the order of the navigation. Each one's address is `#` and its name here. */
const PAGES = {
  wallet: { name: t('Wallet'), icon: icon('M3 6.5v9h14v-9H3Zm0 0L13 3v3.5M13.5 11h.01') },
  activity: { name: t('Activity'), icon: icon('M4 7h11m-3-3 3 3-3 3M16 13H5m3-3-3 3 3 3') },
  requests: { name: t('Requests'), icon: icon('M3 4h14v10H9l-4 3v-3H3V4Zm7 2.5V11m-2.2-2.2L10 11l2.2-2.2') },
  jars: { name: t('Jars'), icon: icon('M6 2.5h8V6H6zM6 6C4.5 7 4 8 4 9.5V16a1.5 1.5 0 0 0 1.5 1.5h9A1.5 1.5 0 0 0 16 16V9.5C16 8 15.5 7 14 6M4 11.5h12') },
  admin: { name: t('Admin'), icon: icon('M10 2.5 16.5 5v4.5c0 4-2.7 6.8-6.5 8-3.8-1.2-6.5-4-6.5-8V5L10 2.5Z') },
};
/** Reached from the top of the page, and not from the navigation. */
type OtherPage = 'notifications' | 'account';
export type PageName = keyof typeof PAGES | OtherPage;

/** The page an address stands for. An unknown one is the wallet, and so is "#admin" for someone who isn't one. */
export function pageOf(hash: string, isAdmin: boolean): PageName {
  const name = hash.slice(1);
  if (name === 'notifications' || name === 'account') return name;
  if (!Object.hasOwn(PAGES, name) || (name === 'admin' && !isAdmin)) return 'wallet';
  return name as PageName;
}

/** Everything after the login: the navigation and the page that is open. */
export function Inside({ person, payLink, onLinkUsed, page, entered, coin, toast, say, closeToast, onMoved, onReceived, onLeave }: {
  person: { email: string; isAdmin: boolean };
  payLink: PayLink | null;
  onLinkUsed: () => void;
  page: PageName;
  /** The person just logged in or opened the wallet: no reload, and no other page in between. */
  entered: boolean;
  coin: ReactNode;
  toast: ToastMessage | null;
  /** Shows a message. One that stays is something the person may need to act on. */
  say: (text: string, how?: { stays?: boolean; failed?: boolean; news?: boolean }) => void;
  closeToast: () => void;
  onMoved: (outcome: Exclude<Outcome, { held: HeldPayment }>) => void;
  /** Money arrived from someone. */
  onReceived: () => void;
  onLeave: () => void;
}) {
  const state = useWallet();
  const news = useNotifications(page === 'notifications', (fresh) => {
    void state.load();
    if (fresh.some((n) => n.kind === 'RECEIVED')) onReceived();
    // A message that stays is one the person may still have to act on. The bell has the news all the same.
    if (page === 'notifications' || toast?.stays) return;
    say(fresh.length === 1 ? tell(fresh[0]!) : t('{count} new notifications', { count: fresh.length }), { news: true });
  });
  const main = useRef<HTMLElement>(null);
  useGlide(main);
  const message = <Toast inPage message={toast?.stays ? toast : null} onDone={closeToast} />;
  const onDone = (text: string) => say(text);
  const onFailed = (text: string) => say(text, { stays: true, failed: true });

  const toPay = state.requests.toPay.filter((r) => r.status === 'PENDING').length;
  const onOutcome = (outcome: Outcome) => {
    // Nothing moved, so the coin stays where it is. The person must not send it again, so the message stays.
    if ('held' in outcome) onFailed(announceHeld(outcome.held));
    else onMoved(outcome);
  };

  // A new page starts at its top. The first one stays where the browser put it.
  const last = useRef(page);
  useEffect(() => {
    if (last.current !== page) scrollTo(0, 0);
    last.current = page;
  }, [page]);

  const pages = (Object.keys(PAGES) as (keyof typeof PAGES)[]).filter((name) => name !== 'admin' || person.isAdmin);
  return (
    <div className="app inside">
      <div className="side">
        <header>
          <div className="top">
            <span className="wordmark">{t('Qirsh')}</span>
            <a className="bell" href="#notifications" aria-label={news.unread ? t('Notifications, {count} new', { count: news.unread }) : t('Notifications')}
              aria-current={page === 'notifications' ? 'page' : undefined}>
              {/* A new key, so it rings again. */}
              <i key={news.unread}><BellIcon /></i>
              {news.unread > 0 && <span className="count" aria-hidden="true">{news.unread > 99 ? '99+' : news.unread}</span>}
            </a>
          </div>
          <nav aria-label={t('Pages')}>
            {/* Glides to the page that is open. */}
            {page in PAGES && <i className="here" style={{ '--at': pages.indexOf(page as keyof typeof PAGES) } as CSSProperties} />}
            {pages.map((name) => (
              <a key={name} href={name === 'wallet' ? '#' : `#${name}`} aria-current={name === page ? 'page' : undefined}>
                {PAGES[name].icon}<span>{PAGES[name].name}</span>
                {name === 'requests' && toPay > 0 && <span className="count">{toPay}<span className="sr-only"> {t('to pay')}</span></span>}
              </a>
            ))}
          </nav>
          <a className="account" href="#account" aria-current={page === 'account' ? 'page' : undefined} aria-label={t('Account and security, {email}', { email: person.email })}>{PERSON}{person.email}</a>
          <ThemeButton />
          <LanguageButton />
          <Button kind="quiet" onClick={onLeave}>{t('Log out')}</Button>
        </header>
        {/* The message that passes sticks to this box, so it never covers the header. */}
        <div className="below-header">
          <main ref={main}>
            <Home you={person.email} payLink={payLink} onLinkUsed={onLinkUsed} state={state} entered={entered} coin={coin} shown={page === 'wallet'} message={message}
              onCancelled={onDone} onTooLate={onFailed} onOutcome={onOutcome} />
            {page === 'activity' && <ActivityPage state={state} message={message} />}
            {page === 'requests' && <Requests you={person.email} state={state} message={message} say={onDone} onOutcome={onOutcome} />}
            {page === 'jars' && <Jars state={state} message={message} say={onDone} />}
            {page === 'account' && <Account email={person.email} message={message} say={onDone} />}
            {page === 'notifications' && <Notifications list={news} message={message} />}
            {page === 'admin' && <Admin message={message} onDone={onDone} onFailed={onFailed} />}
          </main>
          <Toast message={toast?.stays ? null : toast} onDone={closeToast} />
        </div>
      </div>
    </div>
  );
}
