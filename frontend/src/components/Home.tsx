import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { hasUnconfirmed } from '../api';
import { useReducedMotion } from '../motion';
import { formatAmount } from '../money';
import type { PayLink } from '../payLink';
import type { Outcome, WalletState } from '../useWallet';
import { Activity } from './Activity';
import { HeldPayments } from './HeldPayments';
import { MoneyForm } from './MoneyForm';
import { MyCode } from './MyCode';
import { PlanForm, PlannedPayments } from './Planned';
import { AlertIcon, Button } from './ui';
import { Rosette } from '../stage/Rosette';
import { t } from '../i18n';

const icon = (path: string) => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d={path} fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);
const SEND = icon('M5 15 15 5M7 5h8v8');
const ADD = icon('M10 4v12M4 10h12');
const CODE = icon('M3.5 3.5h5v5h-5zM11.5 3.5h5v5h-5zM3.5 11.5h5v5h-5zM12 12h.01M16 12h.01M14 14h.01M12 16h.01M16 16h.01');
const PLAN = icon('M3.5 5h13v11.5h-13zM3.5 8.5h13M7 3v3.5M13 3v3.5');

/** How many of the newest transfers the wallet page shows. The activity page has them all. */
const NEWEST = 6;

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
      <span className="sr-only">{t('You have {amount} EGP', { amount: formatAmount(piasters) })}</span>
      <span aria-hidden="true">{formatAmount(shown)} <small>{t('EGP')}</small></span>
    </p>
  );
}

/** The wallet page: the balance beside the coin, then what the person can do, then what happened last. */
export function Home({ you, payLink, onLinkUsed, state, entered, message, coin, shown, onOutcome, onCancelled, onTooLate }: {
  /** The email of this wallet's owner. */
  you: string;
  /** The payment that the page's address asks for. It's only filled in, and never sent by itself. */
  payLink: PayLink | null;
  onLinkUsed: () => void;
  state: WalletState;
  /** The person just logged in or opened the wallet, and didn't reload the page. */
  entered: boolean;
  /** Sits above the buttons and the form, so it's seen and covers neither. */
  message: ReactNode;
  coin: ReactNode;
  /** Whether this is the page that is open. If not, only the coin stays, unseen, so it doesn't have to be made again. */
  shown: boolean;
  onOutcome: (outcome: Outcome) => void;
  /** A held payment was cancelled, or had ended before it could be. */
  onCancelled: (message: string) => void;
  onTooLate: (message: string) => void;
}) {
  const still = useReducedMotion();
  const { wallet, transfers, held, people, jars, failure, load } = state;
  const aside = jars.reduce((sum, jar) => sum + jar.balance, 0);
  const frozen = wallet?.status === 'FROZEN';
  const [form, setForm] = useState<'send' | 'top-up' | 'code' | 'plan' | null>(null);
  /** What is open. A link that was just opened comes before a form that already was. */
  const opened = payLink && !frozen ? 'send' : form;
  const sendButton = useRef<HTMLButtonElement>(null);
  const topUpButton = useRef<HTMLButtonElement>(null);
  const codeButton = useRef<HTMLButtonElement>(null);
  const planButton = useRef<HTMLButtonElement>(null);
  /** The form that was just closed. Its button takes the focus. */
  const closed = useRef<typeof opened>(null);
  const frozenBanner = useRef<HTMLParagraphElement>(null);
  const title = useRef<HTMLHeadingElement>(null);
  /** The button that was pressed is gone, so the title takes the focus when the wallet appears or fails to. */
  const takeFocus = useRef(entered);

  function close() {
    closed.current = opened;
    setForm(null);
    if (payLink) onLinkUsed();
  }

  // Another page was opened over the form. It's closed when the person comes back.
  useEffect(() => { if (!shown) setForm(null); }, [shown]);

  // In an effect, because the buttons are back on the page only once React has rendered. After a payment, that can be
  // later than the next frame.
  useLayoutEffect(() => {
    if (opened || !closed.current) return;
    const opener = { send: sendButton, 'top-up': topUpButton, code: codeButton, plan: planButton }[closed.current];
    closed.current = null;
    // Sending the whole balance disables "Send money", and a disabled button can't take the focus. A freeze disables both.
    (frozenBanner.current ?? (opener.current?.disabled ? topUpButton : opener).current)?.focus();
  }, [opened]);

  const loaded = wallet !== null;
  useLayoutEffect(() => {
    if (!takeFocus.current || !title.current) return;
    if (document.activeElement === document.body) title.current.focus();
    if (loaded) takeFocus.current = false;
  }, [loaded, failure]);

  const failed = !wallet && failure !== null;
  const empty = wallet?.balance === 0;
  // An unconfirmed payment may be what emptied the wallet, so it can still be repeated. The form stops any other.
  const canSend = !frozen && (!empty || hasUnconfirmed());
  return (
    <>
      <div className="band" hidden={!shown || failed}>
        {shown && !failed && <Rosette still={still} />}
        {wallet && shown && (
          <div className="money">
            <h1 className="balance-label" ref={title} tabIndex={-1}>{t('Your balance')}</h1>
            <Balance piasters={wallet.balance} />
            {aside > 0 && <a className="link aside" href="#jars">{t('{amount} EGP in savings jars', { amount: formatAmount(aside) })}</a>}
          </div>
        )}
        {!wallet && <div className="skeleton money"><i style={{ width: '7rem' }} /><i className="tall" /></div>}
        <div className="stage">{coin}</div>
      </div>
      {shown && failed && (
        <div className="failed">
          <AlertIcon />
          <h1 ref={title} tabIndex={-1}>{t("Your wallet didn't load")}</h1>
          <p role="alert">{failure}</p>
          <Button onClick={() => { takeFocus.current = true; void load(); }}>{t('Try again')}</Button>
        </div>
      )}
      {shown && !wallet && !failed && <Skeleton />}
      {shown && wallet && (
        <div className="columns">
          <div className="actions">
            {failure && <p className="banner danger" role="alert"><AlertIcon /> {t('This may be out of date.')} {failure}</p>}
            {/* Always on the page, because a screen reader reads out only what changes in a region it already knows. */}
            <div role="status">
              {frozen && (
                <p className="banner" ref={frozenBanner} tabIndex={-1}>
                  <AlertIcon /> {t("Your wallet is frozen. You can't send, add or receive money until an admin unfreezes it.")}
                </p>
              )}
            </div>
            {message}
            {opened === 'code' ? <MyCode email={you} onClose={close} />
              : opened === 'plan' ? <PlanForm state={state} onCancel={close} onPlanned={(text) => { close(); onCancelled(text); }} /> : opened ? (
              <MoneyForm key={payLink ? `${payLink.email} ${payLink.amount}` : opened} kind={opened} link={payLink} balance={wallet.balance} people={people} onCheckActivity={load} onCancel={close} onDone={(answer) => {
                close();
                onOutcome(state.settle(answer));
              }} />
            ) : (
              <div className="row tiles">
                <Button ref={sendButton} kind={empty ? 'secondary' : 'primary'} disabled={!canSend} onClick={() => setForm('send')}>{SEND}{t('Send money')}</Button>
                <Button ref={topUpButton} kind={empty ? 'primary' : 'secondary'} disabled={frozen} onClick={() => setForm('top-up')}>{ADD}{t('Add money')}</Button>
                <Button ref={codeButton} kind="secondary" disabled={frozen} onClick={() => setForm('code')}>{CODE}{t('Show my code')}</Button>
                <Button ref={planButton} kind="secondary" disabled={frozen} onClick={() => setForm('plan')}>{PLAN}{t('Plan a payment')}</Button>
              </div>
            )}
            <HeldPayments list={held}
              onCancelled={(payment, text) => {
                if (held.items.length === 1) title.current?.focus(); // the whole list is about to go
                state.dropHeld(payment.id);
                onCancelled(text);
              }}
              onTooLate={(text) => { onTooLate(text); void load(); }} />
            <PlannedPayments state={state} onStopped={(text, last) => {
              if (last) title.current?.focus(); // the whole list is about to go
              onCancelled(text);
            }} />
          </div>
          <section className="activity" aria-labelledby="activity-title">
            <div className="activity-head">
              <h2 id="activity-title">{t('Activity')}</h2>
              {(transfers.length > NEWEST || state.hasOlder) && <a className="link" href="#activity">{t('See all')}</a>}
            </div>
            {transfers.length ? <Activity transfers={transfers.slice(0, NEWEST)} />
              : <p className="empty">{t("Nothing has moved yet. Add money, then send some to a friend's email.")}</p>}
          </section>
        </div>
      )}
    </>
  );
}

function Skeleton() {
  return (
    <div className="skeleton" role="status" aria-label={t('Loading your wallet')}>
      <i className="buttons" /><i style={{ width: '6rem' }} /><i /><i /><i />
    </div>
  );
}
