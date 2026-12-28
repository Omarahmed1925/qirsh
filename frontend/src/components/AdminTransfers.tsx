import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type FormEvent, type KeyboardEvent, type MouseEvent } from 'react';
import { ApiError, api, session, type AdminTransfer } from '../api';
import { formatAmount } from '../money';
import { reasonProblem } from './AdminWallets';
import { AlertIcon, Button, DoneIcon, Field, breakable } from './ui';
import { LOCALE, t as tr } from '../i18n';

const egp = (t: AdminTransfer) => tr('{amount} EGP', { amount: formatAmount(t.amount) });

export const title = (t: AdminTransfer) =>
  t.jar ? (t.from === null ? tr('A savings jar to its owner, {to}', { to: t.to ?? '' }) : tr('{from} to a savings jar of theirs', { from: t.from })) :
  t.from === null ? tr('Added money to {to}', { to: t.to ?? '' })
    : t.to === null ? tr('Added money, taken back from {from}', { from: t.from })
      : tr('{from} to {to}', { from: t.from, to: t.to ?? '' });

export const question = (t: AdminTransfer) =>
  t.from === null ? tr('Take back the {amount} that {to} added?', { amount: egp(t), to: t.to ?? '' }) : tr('Move {amount} from {to} back to {from}?', { amount: egp(t), to: t.to ?? '', from: t.from });

export const reversed = (t: AdminTransfer) =>
  t.from === null ? tr('Reversed. {amount} was taken back from {to}.', { amount: egp(t), to: t.to ?? '' }) : tr('Reversed. {amount} went back to {from}.', { amount: egp(t), from: t.from });

/** The API refuses it too, and decides. This only keeps the button away. */
const CAN_BE_REVERSED_FOR = 30 * 24 * 60 * 60 * 1000;
export const isTooOld = (t: AdminTransfer, now = Date.now()) => now - Date.parse(t.createdAt) > CAN_BE_REVERSED_FOR;

/**
 * The list after a reversal: it's on top, and the transfer it moved back points to it. A list that doesn't have that
 * transfer, or already has the reversal, was loaded for something else meanwhile, and stays as it is.
 */
export function withReversal(list: AdminTransfer[], reversal: AdminTransfer) {
  const isFirst = (t: AdminTransfer) => t.id === reversal.reversesTransferId && t.reversalId === null;
  if (!list.some(isFirst)) return list;
  return [reversal, ...list.map((t) => (isFirst(t) ? { ...t, reversalId: reversal.id } : t))];
}

const time = new Intl.DateTimeFormat(LOCALE, {
  day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit', hour12: true,
});
/** "pm" never goes to a line of its own. */
export const shownTime = (iso: string) => time.format(new Date(iso)).replace(/\s(?=[ap]m$)/, '\u00a0');

export function AdminTransfers({ onDone, onFailed }: {
  onDone: (message: string) => void;
  onFailed: (message: string) => void;
}) {
  const [typed, setTyped] = useState('');
  /** Whose transfers the list shows. Empty for everyone's. */
  const [email, setEmail] = useState('');
  /** Null until the first page is here. */
  const [items, setItems] = useState<AdminTransfer[] | null>(null);
  const [pages, setPages] = useState({ loaded: 0, hasMore: false });
  const [older, setOlder] = useState<'idle' | 'loading' | 'failed'>('idle');
  const [failure, setFailure] = useState<string | null>(null);
  /** The transfer whose question is open. */
  const [asking, setAsking] = useState<number | null>(null);
  /** Counts loads, so a late answer never replaces a newer one. */
  const loads = useRef(0);
  const heading = useRef<HTMLHeadingElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const olderButton = useRef<HTMLButtonElement>(null);
  /** "Show older" had the focus and is about to go. This transfer gets it. */
  const focusNext = useRef<number | null>(null);
  const me = session.person()?.email;

  /** Loads the newest transfers, down to the one with the id `downTo` if there is one. Returns whether it worked. */
  const load = useCallback(async (who: string, downTo = Infinity) => {
    const turn = ++loads.current;
    setFailure(null);
    setOlder('idle');
    try {
      const found = new Map<number, AdminTransfer>();
      let loaded = 0;
      let hasMore = true;
      do {
        const page = await api.adminTransfers(who, loaded++);
        for (const t of page.items) found.set(t.id, t);
        hasMore = page.hasMore;
      } while (hasMore && Math.min(...found.keys()) > downTo);
      if (turn !== loads.current) return false;
      setItems([...found.values()]);
      setPages({ loaded, hasMore });
      return true;
    } catch (error) {
      if (turn === loads.current && session.exists()) setFailure((error as ApiError).message);
      return false;
    }
  }, []);

  useEffect(() => {
    void load('');
    return () => { loads.current++; };
  }, [load]);

  // In an effect, because the new transfers are on the page only once React has rendered.
  useLayoutEffect(() => {
    const index = items?.findIndex((t) => t.id === focusNext.current) ?? -1;
    if (index < 0) return;
    focusNext.current = null;
    (list.current?.children[index] as HTMLElement | undefined)?.focus();
  }, [items]);

  function find(e: FormEvent) {
    e.preventDefault();
    const who = typed.trim();
    setEmail(who);
    setAsking(null);
    setItems(null);
    void load(who);
  }

  async function loadOlder() {
    const turn = loads.current;
    setOlder('loading');
    try {
      const page = await api.adminTransfers(email, pages.loaded);
      if (turn !== loads.current) return;
      if (!page.hasMore && olderButton.current === document.activeElement) {
        // If it brought nothing new, the last one that was there.
        focusNext.current = (page.items.find((t) => !items!.some((k) => k.id === t.id)) ?? items!.at(-1)!).id;
      }
      // New transfers push old ones to the next page, so one can arrive twice.
      setItems((known) => [...known!, ...page.items.filter((t) => !known!.some((k) => k.id === t.id))]);
      setPages({ loaded: pages.loaded + 1, hasMore: page.hasMore });
      setOlder('idle');
    } catch {
      if (turn === loads.current) setOlder('failed');
    }
  }

  return (
    <section className="transfers" aria-labelledby="transfers-title">
      <h2 id="transfers-title" ref={heading} tabIndex={-1}>{tr('Transfers')}</h2>
      <form className="find" onSubmit={find} noValidate>
        <Field label={tr('Email')} name="email" type="email" inputMode="email" autoComplete="off" value={typed}
          hint={tr("Leave it empty to see everyone's.")} onValue={setTyped} />
        <Button type="submit" kind="secondary">{tr('Find transfers')}</Button>
      </form>
      {failure && (
        <div className="failed" role="alert">
          <p className="banner danger"><AlertIcon /> {tr("The transfers didn't load.")} {failure}</p>
          <Button onClick={() => {
            heading.current?.focus(); // this button is about to go
            void load(email, items?.at(-1)?.id);
          }}>{tr('Try again')}</Button>
        </div>
      )}
      {!items && !failure && <Skeleton />}
      {/* Always on the page, because a screen reader reads out only what changes in a region it already knows. */}
      <div role="status">
        {items?.length === 0 && <p className="empty">{email ? tr('No transfers for this email.') : tr('Nothing has moved yet.')}</p>}
      </div>
      {items && items.length > 0 && (
        <ul ref={list}>
          {items.map((t) => (
            <Row key={t.id} transfer={t} yours={me === t.from || me === t.to} asking={asking === t.id} onAsk={(open) => setAsking(open ? t.id : null)}
              onReversed={(reversal) => {
                setItems((known) => known && withReversal(known, reversal));
                onDone(reversed(t));
              }}
              onFailed={onFailed} onAlreadyReversed={() => load(email, items.at(-1)!.id)} />
          ))}
        </ul>
      )}
      {items && pages.hasMore && (
        <div className="older">
          {older === 'failed' && <p className="note error"><AlertIcon /> {tr("Older transfers didn't load.")}</p>}
          <Button ref={olderButton} kind="secondary" busy={older === 'loading'} busyLabel={tr('Loading')} onClick={() => { if (older !== 'loading') void loadOlder(); }}>
            {older === 'failed' ? tr('Try again') : tr('Show older')}
          </Button>
        </div>
      )}
    </section>
  );
}

function Row({ transfer: t, yours, asking, onAsk, onReversed, onFailed, onAlreadyReversed }: {
  transfer: AdminTransfer;
  /** The admin sent or received it, so only another admin can reverse it. The API refuses it too. */
  yours: boolean;
  asking: boolean;
  onAsk: (open: boolean) => void;
  onReversed: (reversal: AdminTransfer) => void;
  /** Nothing was reversed, as far as we know, and this row is no longer there to say why. */
  onFailed: (message: string) => void;
  /** Loads the list again, so it shows the reversal and who made it. */
  onAlreadyReversed: () => Promise<boolean>;
}) {
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  const [submitted, setSubmitted] = useState(false);
  /** What the server said about the reason, until something is typed. */
  const [answer, setAnswer] = useState<string | null>(null);
  const row = useRef<HTMLLIElement>(null);
  const opener = useRef<HTMLButtonElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const status = useRef<HTMLParagraphElement>(null);
  /** The focus was in the question, which is about to go. */
  const focusLeft = useRef(false);
  const textId = useId();

  // Someone's own savings jar has nothing to give back.
  const normal = t.reversesTransferId === null && t.reversalId === null && !t.jar;
  const tooOld = isTooOld(t);
  const canReverse = normal && !yours && !tooOld;
  // Another row's question can open while this one waits for its answer. This one stays until the answer is here.
  const open = canReverse && (asking || busy);

  // In effects, because the elements are on the page only once React has rendered.
  useLayoutEffect(() => { if (open) input.current?.focus(); }, [open]);
  useLayoutEffect(() => {
    if (open || !focusLeft.current) return;
    focusLeft.current = false;
    (opener.current ?? status.current)?.focus();
  });

  function ask(opening: boolean) {
    setReason('');
    setSubmitted(false);
    setAnswer(null);
    setRefusal(null);
    onAsk(opening);
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setSubmitted(true);
    setAnswer(null);
    if (reasonProblem(reason)) input.current?.focus();
    else void reverse();
  }

  async function reverse() {
    setBusy(true);
    setRefusal(null);
    const leave = () => { focusLeft.current = row.current?.contains(document.activeElement) ?? false; };
    try {
      const reversal = await api.reverse(t.id, reason.trim());
      leave();
      onReversed(reversal);
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      const why = code === 'OFFLINE' ? tr("We didn't hear back. Try again: it can't be reversed twice.") : message;
      if (!row.current) {
        // The admin searched for someone else, or left the page. The list isn't ours to change any more, so only say it:
        // to the person who asked, and not after a new login.
        if (session.exists() && code !== 'LOGIN_CHANGED') onFailed(tr('Transfer #{id}: {why}', { id: t.id, why }));
        return;
      }
      if (fields.reason) {
        setAnswer(fields.reason);
        input.current?.focus();
      } else setRefusal(why);
      if (code === 'ALREADY_REVERSED') {
        leave();
        // Still busy, so nobody can try again while they look at an old list.
        if (!await onAlreadyReversed()) focusLeft.current = false; // the question is still there
      }
    }
    setBusy(false);
  }

  // The key that opened the question may still be down. A key that repeats was pressed for something else, so it must
  // not move money. The second click of a double click on "Reverse" can land here too.
  const ignoreHeldKey = (e: KeyboardEvent) => {
    if (e.repeat && (e.key === 'Enter' || (e.key === ' ' && e.target instanceof HTMLButtonElement))) e.preventDefault();
  };
  const ignoreDoubleClick = (e: MouseEvent) => {
    if (e.detail < 2 || !(e.target instanceof HTMLButtonElement)) return;
    e.stopPropagation();
    e.preventDefault();
  };

  return (
    <li ref={row} tabIndex={-1}>
      <div className="line">
        <span className="who">{breakable(title(t))}</span>
        <span className="amount">{egp(t)}</span>
      </div>
      <div className="line">
        <span className="when">#{t.id}, <time dateTime={t.createdAt}>{shownTime(t.createdAt)}</time></span>
        {t.reversalId !== null && <p className="status" ref={status} tabIndex={-1}><DoneIcon /> {tr('Reversed by #{id}', { id: t.reversalId })}</p>}
        {normal && yours && <p className="status">{tr('Yours')}</p>}
        {normal && !yours && tooOld && <p className="status">{tr('Too old to reverse')}</p>}
        {canReverse && !open && (
          <Button ref={opener} kind="quiet" onClick={() => ask(true)}>
            {tr('Reverse')}<span className="sr-only"> #{t.id}</span>
          </Button>
        )}
      </div>
      {t.reversesTransferId !== null && <p className="status">{tr('Reversal of #{id}, by {admin}', { id: t.reversesTransferId, admin: t.admin ?? '' })}</p>}
      {t.reason !== null && <p className="reason"><bdi>{t.reason}</bdi></p>}
      {open && (
        <form className="question" role="group" aria-labelledby={textId} onSubmit={submit} noValidate
          onKeyDown={ignoreHeldKey} onClickCapture={ignoreDoubleClick}>
          <p id={textId}>{breakable(question(t))}</p>
          <Field label={tr('Reason')} name="reason" autoComplete="off" ref={input} value={reason}
            hint={breakable(tr('{to} gets this in an email.', { to: t.to ?? '' }))}
            error={busy ? null : answer ?? (submitted ? reasonProblem(reason) : null)}
            onValue={(v) => { setReason(v); setAnswer(null); }} />
          <div className="row">
            <Button type="submit" busy={busy} busyLabel={tr('Reversing')}>{tr('Reverse {amount}', { amount: egp(t) })}</Button>
            <Button kind="secondary" disabled={busy} onClick={() => { focusLeft.current = true; ask(false); }}>{tr('Cancel')}</Button>
          </div>
        </form>
      )}
      <div className="refusal" role="alert">{refusal && <p className="note error"><AlertIcon /> {refusal}</p>}</div>
    </li>
  );
}

function Skeleton() {
  return (
    <div className="skeleton" role="status" aria-label={tr('Loading the transfers')}>
      <i /><i style={{ width: '60%' }} /><i /><i style={{ width: '60%' }} /><i /><i style={{ width: '60%' }} />
    </div>
  );
}
