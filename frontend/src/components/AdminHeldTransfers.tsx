import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState, type KeyboardEvent, type MouseEvent } from 'react';
import { ApiError, api, session, type AdminHeldPayment } from '../api';
import { formatAmount } from '../money';
import { shownTime } from './AdminTransfers';
import { AlertIcon, Button, breakable } from './ui';
import { t } from '../i18n';

type Decision = 'release' | 'decline';

const egp = (p: AdminHeldPayment) => t('{amount} EGP', { amount: formatAmount(p.amount) });

export const REASONS: Record<AdminHeldPayment['reasons'][number], string> = {
  NEW_RECIPIENT: t('Large amount to someone new'),
  DAILY_TOTAL: t('Large total in 24 hours'),
};

type Words = Record<'question' | 'confirm' | 'done', (p: AdminHeldPayment) => string> & Record<'name' | 'busy', string>;

/** What the admin reads before, while and after deciding. */
export const DECISIONS: Record<Decision, Words> = {
  release: {
    name: t('Release'),
    question: (p: AdminHeldPayment) => t('Send {amount} from {from} to {to}?', { amount: egp(p), from: p.from, to: p.to }),
    confirm: (p: AdminHeldPayment) => t('Release {amount}', { amount: egp(p) }),
    busy: t('Releasing'),
    done: (p: AdminHeldPayment) => t('Released. {amount} went to {to}.', { amount: egp(p), to: p.to }),
  },
  decline: {
    name: t('Decline'),
    question: (p: AdminHeldPayment) => t("Decline this payment? {from} will see that it wasn't sent.", { from: p.from }),
    confirm: () => t('Decline payment'),
    busy: t('Declining'),
    done: () => t('Declined. No money moved.'),
  },
};

/** `settled` says why this admin's decision came too late. The payment stays on the page to say so, until it's opened again. */
type Item = AdminHeldPayment & { settled?: string };

/** Payments that wait for a check. It works like the transfers below it, so the two look and behave the same. */
export function AdminHeldTransfers({ onDone, onFailed }: {
  onDone: (message: string) => void;
  onFailed: (message: string) => void;
}) {
  /** Oldest first. Null until the first page is here. */
  const [items, setItems] = useState<Item[] | null>(null);
  const [hasMore, setHasMore] = useState(false);
  const [more, setMore] = useState<'idle' | 'loading' | 'failed'>('idle');
  const [failure, setFailure] = useState<string | null>(null);
  /** The payment whose question is open, and which one. */
  const [asking, setAsking] = useState<{ id: number; decision: Decision } | null>(null);
  /** Counts loads, so a late answer never replaces a newer one. */
  const loads = useRef(0);
  /** What was decided here. A list that was asked for before that can still have it. */
  const decided = useRef(new Set<number>());
  const heading = useRef<HTMLHeadingElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const moreButton = useRef<HTMLButtonElement>(null);
  /** What had the focus is about to go. The first payment after this one gets it. */
  const focusAfter = useRef<number | null>(null);
  const me = session.person()?.email;

  /**
   * Loads from the oldest on until there are this many. It never asks for one page alone: the pages move up whenever a
   * payment is decided, so that would skip some. Throws if it fails, unless a newer load has started.
   */
  const load = useCallback(async (atLeast: number) => {
    const turn = ++loads.current;
    setFailure(null);
    try {
      const found = new Map<number, Item>();
      let next = true;
      for (let page = 0; next && found.size < atLeast; page++) {
        const answer = await api.adminHeldPayments(page);
        for (const p of answer.items) if (!decided.current.has(p.id)) found.set(p.id, p);
        next = answer.hasMore;
      }
      if (turn !== loads.current) return;
      if (!next && moreButton.current && moreButton.current === document.activeElement) {
        focusAfter.current = Number(list.current?.lastElementChild?.getAttribute('data-id'));
      }
      setItems((known) => {
        const settled = (known ?? []).filter((p) => p.settled);
        return [...found.values()].filter((p) => !settled.some((s) => s.id === p.id)).concat(settled).sort((a, b) => a.id - b.id);
      });
      setHasMore(next);
      setMore('idle');
    } catch (error) {
      if (turn === loads.current && session.exists()) throw error;
    }
  }, []);

  const reload = useCallback(async (atLeast: number) => {
    setMore('idle');
    await load(atLeast).catch((error: ApiError) => setFailure(error.message));
  }, [load]);

  async function loadMore() {
    setMore('loading');
    await load(items!.length + 1).catch(() => setMore('failed'));
  }

  useEffect(() => {
    void reload(1);
    return () => { loads.current++; };
  }, [reload]);

  // Every payment on the page was decided, and more are waiting.
  const nextOnes = items?.length === 0 && hasMore;
  useEffect(() => { if (nextOnes) void reload(1); }, [nextOnes, reload]);

  // In an effect, because the list is as it will be only once React has rendered.
  useLayoutEffect(() => {
    const after = focusAfter.current;
    if (after === null) return;
    focusAfter.current = null;
    const rows = [...(list.current?.children ?? [])] as HTMLElement[];
    (rows.find((row) => Number(row.dataset.id) > after) ?? rows.at(-1) ?? heading.current)?.focus();
  }, [items]);

  return (
    <section className="held-transfers" aria-labelledby="held-transfers-title">
      <h2 id="held-transfers-title" ref={heading} tabIndex={-1}>{t('Waiting for a check')}</h2>
      {failure && (
        <div className="failed" role="alert">
          <p className="banner danger"><AlertIcon /> {t("The held payments didn't load.")} {failure}</p>
          <Button onClick={() => {
            heading.current?.focus(); // this button is about to go
            void reload(items?.length || 1);
          }}>{t('Try again')}</Button>
        </div>
      )}
      {(!items || nextOnes) && !failure && <Skeleton />}
      {/* Always on the page, because a screen reader reads out only what changes in a region it already knows. */}
      <div role="status">{items?.length === 0 && !hasMore && <p className="empty">{t('Nothing is waiting.')}</p>}</div>
      {items && items.length > 0 && (
        <ul ref={list}>
          {items.map((p) => (
            <Row key={p.id} payment={p} yours={me === p.from || me === p.to} asking={asking?.id === p.id ? asking.decision : null}
              onAsk={(decision) => setAsking(decision && { id: p.id, decision })}
              onDecided={(message, hadFocus) => {
                decided.current.add(p.id);
                if (hadFocus) focusAfter.current = p.id;
                setItems((known) => known && known.filter((k) => k.id !== p.id));
                onDone(message);
              }}
              onTooLate={(why) => {
                setItems((known) => known && known.map((k) => (k.id === p.id ? { ...k, settled: why } : k)));
                void reload(items.length);
              }}
              onFailed={onFailed} />
          ))}
        </ul>
      )}
      {items && items.length > 0 && hasMore && (
        <div className="older">
          {more === 'failed' && <p className="note error"><AlertIcon /> {t("More payments didn't load.")}</p>}
          <Button ref={moreButton} kind="secondary" busy={more === 'loading'} busyLabel={t('Loading')} onClick={() => { if (more !== 'loading') void loadMore(); }}>
            {more === 'failed' ? t('Try again') : t('Show more')}
          </Button>
        </div>
      )}
    </section>
  );
}

function Row({ payment: p, yours, asking, onAsk, onDecided, onTooLate, onFailed }: {
  payment: Item;
  /** The admin sends or receives it, so only another admin can decide. The API refuses it too. */
  yours: boolean;
  /** The question that is open. */
  asking: Decision | null;
  onAsk: (decision: Decision | null) => void;
  /** This row is about to go. `hadFocus` says whether it takes the focus with it. */
  onDecided: (message: string, hadFocus: boolean) => void;
  /** Someone else had decided. Says so in this row, and loads the others again. */
  onTooLate: (why: string) => void;
  /** Nothing was decided, as far as we know, and this row is no longer there to say why. */
  onFailed: (message: string) => void;
}) {
  /** The decision that waits for its answer. */
  const [running, setRunning] = useState<Decision | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  const row = useRef<HTMLLIElement>(null);
  const openers = { release: useRef<HTMLButtonElement>(null), decline: useRef<HTMLButtonElement>(null) };
  const text = useRef<HTMLParagraphElement>(null);
  const why = useRef<HTMLParagraphElement>(null);
  /** The question that just closed while it had the focus. The button that opened it gets it back. */
  const closed = useRef<Decision | null>(null);
  const textId = useId();

  const canDecide = !yours && !p.settled;
  // Another row's question can open while this one waits for its answer. This one stays until the answer is here.
  const open = canDecide ? running ?? asking : null;
  const question = open && DECISIONS[open];

  // In effects, because the elements are on the page only once React has rendered.
  useLayoutEffect(() => { if (open) text.current?.focus(); }, [open]);
  useLayoutEffect(() => {
    if (open || !closed.current) return;
    (openers[closed.current].current ?? why.current)?.focus();
    closed.current = null;
  });

  async function decide(decision: Decision) {
    if (running) return;
    setRunning(decision);
    setRefusal(null);
    const hasFocus = () => row.current?.contains(document.activeElement) ?? false;
    try {
      await api.decide(p.id, decision);
      onDecided(DECISIONS[decision].done(p), hasFocus());
      return;
    } catch (error) {
      const { code, message } = error as ApiError;
      const reason = code === 'OFFLINE' ? t("We didn't hear back. Try again: it can't be decided twice.") : message;
      if (!row.current) {
        // The admin left the page, or the list was loaded again without this payment. Only say it: to the person who
        // asked, and not after a new login.
        if (session.exists() && code !== 'LOGIN_CHANGED') onFailed(`${t('{amount} from {from} to {to}', { amount: egp(p), from: p.from, to: p.to })}: ${reason}`);
        return;
      }
      if (code === 'ALREADY_DECIDED') {
        if (hasFocus()) closed.current = decision;
        onTooLate(reason);
      } else setRefusal(reason);
    }
    setRunning(null);
  }

  // The key that opened the question may still be down. A key that repeats was pressed for something else, so it must
  // not decide anything. The second click of a double click on "Release" can land here too.
  const ignoreHeldKey = (e: KeyboardEvent) => { if (e.repeat && (e.key === 'Enter' || e.key === ' ')) e.preventDefault(); };
  const ignoreDoubleClick = (e: MouseEvent) => { if (e.detail > 1) e.stopPropagation(); };
  const said = p.settled ?? refusal;

  return (
    <li ref={row} tabIndex={-1} data-id={p.id}>
      <div className="line">
        <span className="who">{breakable(t('{from} to {to}', { from: p.from, to: p.to }))}</span>
        <span className="amount">{egp(p)}</span>
      </div>
      {p.reasons.map((reason) => <p key={reason} className="status">{REASONS[reason]}</p>)}
      <div className="line">
        <time className="when" dateTime={p.createdAt}>{shownTime(p.createdAt)}</time>
        {yours && <p className="status">{t('Yours')}</p>}
        {canDecide && !open && (
          <div className="decisions">
            {(['release', 'decline'] as const).map((decision) => (
              <Button key={decision} ref={openers[decision]} kind="quiet" onClick={() => { setRefusal(null); onAsk(decision); }}>
                {DECISIONS[decision].name}<span className="sr-only"> {t('{amount} from {from} to {to}', { amount: egp(p), from: p.from, to: p.to })}</span>
              </Button>
            ))}
          </div>
        )}
      </div>
      {question && (
        <div className="question" role="group" aria-labelledby={textId} onKeyDown={ignoreHeldKey} onClickCapture={ignoreDoubleClick}>
          <p id={textId} ref={text} tabIndex={-1}>{breakable(question.question(p))}</p>
          <div className="row">
            <Button busy={running !== null} busyLabel={question.busy} onClick={() => void decide(open)}>{question.confirm(p)}</Button>
            <Button kind="secondary" disabled={running !== null} onClick={() => { closed.current = open; setRefusal(null); onAsk(null); }}>{t('Cancel')}</Button>
          </div>
        </div>
      )}
      <div className="refusal" role="alert">{said && <p className="note error" ref={why} tabIndex={-1}><AlertIcon /> {said}</p>}</div>
    </li>
  );
}

function Skeleton() {
  return (
    <div className="skeleton" role="status" aria-label={t('Loading the held payments')}>
      <i /><i style={{ width: '60%' }} /><i /><i style={{ width: '60%' }} />
    </div>
  );
}
