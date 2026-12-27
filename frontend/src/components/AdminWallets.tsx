import { useCallback, useEffect, useLayoutEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { ApiError, api, session, type AdminWallet, type WalletChange } from '../api';
import { shownTime } from './AdminTransfers';
import { AlertIcon, Button, DoneIcon, Field, breakable } from './ui';

type Status = AdminWallet['status'];

/** What to call a change, by the status it leads to. */
const WORDS = {
  FROZEN: { action: 'Freeze wallet', busy: 'Freezing', done: 'Froze', was: 'Frozen' },
  ACTIVE: { action: 'Unfreeze wallet', busy: 'Unfreezing', done: 'Unfroze', was: 'Unfrozen' },
} as const;

const LOST = "We didn't hear back. Check the wallet before you try again.";
/** Another admin was first. */
const CHANGED_SINCE = ['ALREADY_FROZEN', 'NOT_FROZEN'];
const MAX_REASON = 500;

/** What's wrong with a reason, or null. The API checks it again, and also refuses control characters. */
export function reasonProblem(reason: string): string | null {
  const text = reason.trim();
  if (!text) return 'Enter a reason.';
  return [...text].length > MAX_REASON ? `Use at most ${MAX_REASON} characters.` : null;
}

/** Of two answers about one wallet, the one with the newer history. A late answer never hides a later change. */
export function newer(known: AdminWallet, next: AdminWallet): AdminWallet {
  if (known.id !== next.id) return known;
  return (next.history[0]?.id ?? 0) >= (known.history[0]?.id ?? 0) ? next : known;
}

export function AdminWallets({ onDone, onFailed }: {
  onDone: (message: string) => void;
  onFailed: (message: string) => void;
}) {
  const [typed, setTyped] = useState('');
  const [emailProblem, setEmailProblem] = useState<string | null>(null);
  /** Whose wallet was searched for last. */
  const [email, setEmail] = useState('');
  const [wallet, setWallet] = useState<AdminWallet | null>(null);
  const [loading, setLoading] = useState(false);
  /** Nobody has this email. */
  const [noMatch, setNoMatch] = useState<string | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  /** Counts searches, so a late answer never replaces a newer one. */
  const searches = useRef(0);
  const heading = useRef<HTMLHeadingElement>(null);
  const input = useRef<HTMLInputElement>(null);

  useEffect(() => () => { searches.current++; }, []);

  async function load(who: string) {
    const turn = ++searches.current;
    setEmail(who);
    setWallet(null);
    setNoMatch(null);
    setFailure(null);
    setLoading(true);
    try {
      const found = await api.adminWallet(who);
      if (turn === searches.current) setWallet(found);
    } catch (error) {
      const { code, message } = error as ApiError;
      if (turn !== searches.current || !session.exists()) return;
      (code === 'WALLET_NOT_FOUND' ? setNoMatch : setFailure)(message);
    }
    if (turn === searches.current) setLoading(false);
  }

  function find(e: FormEvent) {
    e.preventDefault();
    const who = typed.trim();
    setEmailProblem(who ? null : "Enter the owner's email.");
    if (who) void load(who);
    else input.current?.focus();
  }

  const show = useCallback((next: AdminWallet) => setWallet((known) => known && newer(known, next)), []);

  return (
    <section className="wallets" aria-labelledby="wallets-title">
      <h2 id="wallets-title" ref={heading} tabIndex={-1}>Wallets</h2>
      <form className="find" onSubmit={find} noValidate>
        <Field label="Owner's email" name="owner" type="email" inputMode="email" autoComplete="off" ref={input} value={typed}
          hint="Find a wallet to freeze or unfreeze it." error={emailProblem} onValue={(v) => { setTyped(v); setEmailProblem(null); }} />
        <Button type="submit" kind="secondary">Find wallet</Button>
      </form>
      {failure && (
        <div className="failed" role="alert">
          <p className="banner danger"><AlertIcon /> The wallet didn't load. {failure}</p>
          <Button onClick={() => {
            heading.current?.focus(); // this button is about to go
            void load(email);
          }}>Try again</Button>
        </div>
      )}
      {loading && <Skeleton />}
      {/* Always on the page, because a screen reader reads out only what changes in a region it already knows. */}
      <div role="status">
        {noMatch && <p className="empty">{noMatch}</p>}
        {wallet && <p className="sr-only">Found the wallet of {wallet.email}</p>}
      </div>
      {wallet && (
        <Wallet key={wallet.id} wallet={wallet} yours={session.person()?.email === wallet.email}
          onLoaded={show} onDone={onDone} onFailed={onFailed} />
      )}
    </section>
  );
}

function Wallet({ wallet: w, yours, onLoaded, onDone, onFailed }: {
  wallet: AdminWallet;
  /** Only another admin can freeze or unfreeze it. The API refuses it too. */
  yours: boolean;
  onLoaded: (wallet: AdminWallet) => void;
  onDone: (message: string) => void;
  /** Nothing was changed, as far as we know, and this wallet is no longer on the page to say why. */
  onFailed: (message: string) => void;
}) {
  const next: Status = w.status === 'ACTIVE' ? 'FROZEN' : 'ACTIVE';
  const words = WORDS[next];
  /** What the open form makes of the wallet. If the wallet turns out to be that already, the form closes. */
  const [asking, setAsking] = useState<Status | null>(null);
  const [reason, setReason] = useState('');
  const [submitted, setSubmitted] = useState(false);
  /** What the server said about the reason, until something is typed. */
  const [answer, setAnswer] = useState<string | null>(null);
  /** What the button says while it's busy, or null. */
  const [busy, setBusy] = useState<string | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  /** We don't know what the wallet is now, so it has to be looked up before anything else. */
  const [mustCheck, setMustCheck] = useState(false);
  /** It was looked up again, and is as it was. */
  const [unchanged, setUnchanged] = useState(false);
  const card = useRef<HTMLDivElement>(null);
  const opener = useRef<HTMLButtonElement>(null);
  const status = useRef<HTMLParagraphElement>(null);
  const input = useRef<HTMLInputElement>(null);
  /** The focus was in the form, which is about to go. This gets it. */
  const focusNext = useRef<typeof opener | typeof status | null>(null);
  const open = asking === next;

  // In effects, because the elements are on the page only once React has rendered.
  useLayoutEffect(() => { if (open) input.current?.focus(); }, [open]);
  useLayoutEffect(() => {
    if (open || !focusNext.current) return;
    focusNext.current.current?.focus();
    focusNext.current = null;
  });
  const leave = () => { focusNext.current = card.current?.contains(document.activeElement) ? status : null; };

  function ask(change: Status | null) {
    setAsking(change);
    setReason('');
    setSubmitted(false);
    setAnswer(null);
    setRefusal(null);
    setMustCheck(false);
    setUnchanged(false);
  }

  /** Loads the wallet again. Returns why that failed, or null. */
  async function reload(): Promise<string | null> {
    try {
      const now = await api.adminWallet(w.email);
      leave();
      setMustCheck(false);
      onLoaded(now);
      return null;
    } catch (error) {
      return (error as ApiError).message;
    }
  }

  async function check() {
    setBusy('Checking');
    const why = await reload();
    setRefusal(why && `The wallet didn't load. ${why}`);
    setUnchanged(why === null);
    setBusy(null);
  }

  async function change() {
    setBusy(words.busy);
    setRefusal(null);
    setUnchanged(false);
    try {
      const changed = await (next === 'FROZEN' ? api.freeze : api.unfreeze)(w.id, reason.trim());
      leave();
      onLoaded(changed);
      onDone(`${words.done} ${w.email}'s wallet.`);
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      const why = code === 'OFFLINE' ? LOST : message;
      if (!card.current) {
        // The admin searched for someone else, or left the page. So only say it: to the person who asked, and not after
        // a new login.
        if (session.exists() && code !== 'LOGIN_CHANGED') onFailed(`${w.email}'s wallet: ${why}`);
        return;
      }
      if (fields.reason) {
        setAnswer(fields.reason);
        input.current?.focus();
      } else {
        const changedSince = CHANGED_SINCE.includes(code);
        setRefusal(why);
        setMustCheck(changedSince || code === 'OFFLINE');
        // Still busy, so nobody can try again while they look at the old state.
        if (changedSince) await reload();
      }
    }
    setBusy(null);
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    if (mustCheck) return void check();
    setSubmitted(true);
    setAnswer(null);
    if (reasonProblem(reason)) input.current?.focus();
    else void change();
  }

  // The key that opened the form may still be down. A key that repeats was pressed for something else.
  const ignoreHeldKey = (e: KeyboardEvent) => {
    if (e.repeat && (e.key === 'Enter' || (e.key === ' ' && e.target instanceof HTMLButtonElement))) e.preventDefault();
  };

  return (
    <div className="wallet" ref={card}>
      <p className="who">{breakable(w.email)}</p>
      <div className="line">
        <p className="state" ref={status} tabIndex={-1}>
          {w.status === 'FROZEN' ? <FrozenIcon /> : <DoneIcon />} {w.status === 'FROZEN' ? 'Frozen' : 'Active'}
        </p>
        {!yours && !open && <Button ref={opener} kind="secondary" onClick={() => ask(next)}>{words.action}</Button>}
      </div>
      {yours && <p className="status">You can't freeze or unfreeze your own wallet. Ask another admin.</p>}
      {open && (
        <form className="question" onSubmit={submit} onKeyDown={ignoreHeldKey} noValidate aria-label={words.action}>
          <Field label="Reason" name="reason" autoComplete="off" ref={input} value={reason} hint="Only admins see this."
            error={busy ? null : answer ?? (submitted ? reasonProblem(reason) : null)}
            onValue={(v) => { setReason(v); setAnswer(null); }} />
          <div className="row">
            <Button type="submit" busy={busy !== null} busyLabel={busy ?? undefined}>{mustCheck ? 'Check wallet' : words.action}</Button>
            <Button kind="secondary" disabled={busy !== null} onClick={() => { focusNext.current = opener; ask(null); }}>Cancel</Button>
          </div>
        </form>
      )}
      <div className="refusal" role="alert">{refusal && <p className="note error"><AlertIcon /> {refusal}</p>}</div>
      <div className="refusal" role="status">
        {open && unchanged && <p className="note">This wallet is {w.status === 'FROZEN' ? 'frozen' : 'active'}. You can try again.</p>}
      </div>
      <h3>History</h3>
      {w.history.length ? <ul>{w.history.map((c) => <Change key={c.id} change={c} />)}</ul>
        : <p className="empty">No freezes recorded.</p>}
      {w.hasOlder && <p className="note">These are the newest {w.history.length}. Older ones aren't shown.</p>}
    </div>
  );
}

const Change = ({ change: c }: { change: WalletChange }) => (
  <li>
    <p className="what">{WORDS[c.status].was}</p>
    <p className="when"><time dateTime={c.createdAt}>{shownTime(c.createdAt)}</time>, by {breakable(c.admin)}</p>
    {/* Any admin wrote this, in any language. bdi keeps its direction out of the text around it. */}
    <p className="reason"><bdi>{c.reason}</bdi></p>
  </li>
);

const FrozenIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="M10 2v16M3.1 6l13.8 8M3.1 14l13.8-8M7.8 3 10 5.2 12.2 3M7.8 17l2.2-2.2 2.2 2.2" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

function Skeleton() {
  return (
    <div className="skeleton" role="status" aria-label="Loading the wallet">
      <i style={{ width: '60%' }} /><i style={{ width: '25%' }} /><i style={{ width: '40%' }} /><i />
    </div>
  );
}
