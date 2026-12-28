import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, api } from '../api';
import { AlertIcon, Button, DoneIcon, Field, Heading, Outcome } from './ui';

export type Entry = 'register' | 'login';

/** Why a link can't be used, and what to do instead. */
const DEAD_ENDS: Record<string, { title: string; text: string; next: Entry; action: string }> = {
  LINK_EXPIRED: { title: 'This link has expired', text: 'Links work for 24 hours. Get a new one to continue.', next: 'register', action: 'Get a new link' },
  LINK_USED: { title: 'This link was already used', text: 'Log in with the password you chose.', next: 'login', action: 'Log in' },
  LINK_INVALID: { title: "This link doesn't work", text: 'Part of it may be missing. Open it from the email again, or get a new one.', next: 'register', action: 'Get a new link' },
  ACCOUNT_SUSPENDED: { title: "You can't use this account", text: "It is suspended. Your new password is saved, but it won't work until the suspension ends.", next: 'login', action: 'Go to log in' },
};

type State =
  | { step: 'checking' }
  | { step: 'failed'; message: string }
  | { step: 'dead-end'; code: string }
  | { step: 'ready'; email: string; hasWallet: boolean };

/** Where an emailed link leads: choose a password, or a new one, and the wallet opens. */
export function LinkPage({ token, onEmail, onEnter, onLeave }: {
  token: string;
  onEmail: (email: string) => void;
  onEnter: () => void;
  onLeave: (to: Entry) => void;
}) {
  const [state, setState] = useState<State>({ step: 'checking' });
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<{ password?: string; form?: string }>({});
  const [checked, setChecked] = useState(false);
  const [busy, setBusy] = useState(false);
  const input = useRef<HTMLInputElement>(null);

  const load = useCallback(async () => {
    setState({ step: 'checking' });
    try {
      const { email, hasWallet } = await api.checkLink(token);
      setState({ step: 'ready', email, hasWallet });
      onEmail(email);
    } catch (error) {
      const { code, message } = error as ApiError;
      setState(code in DEAD_ENDS ? { step: 'dead-end', code } : { step: 'failed', message });
    }
  }, [token, onEmail]);

  useEffect(() => { void load(); }, [load]);

  const check = (value: string) =>
    !value ? 'Choose a password.' : value.length < 8 ? 'Use at least 8 characters.' : undefined;

  const show = (found: typeof errors) => {
    setErrors(found);
    if (found.password) input.current?.focus();
  };

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setChecked(true);
    const problem = check(password);
    if (problem) return show({ password: problem });
    setBusy(true);
    try {
      await api.verify(token, password);
      onEnter();
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      setBusy(false);
      if (code in DEAD_ENDS) setState({ step: 'dead-end', code });
      else if (code === 'PASSWORD_TOO_LONG') show({ password: message });
      else if (fields.password) show({ password: fields.password });
      else show({ form: message });
    }
  }

  if (state.step === 'checking') {
    return (
      // The shapes of the form below, so nothing moves when it arrives.
      <div className="auth skeleton" role="status" aria-label="Checking your link">
        <i className="title" /><i className="line lede" />
        <div className="field"><i className="line" /><i className="input" /><i className="note" /></div>
        <i className="button" />
      </div>
    );
  }
  if (state.step === 'failed') {
    return (
      <div className="failed">
        <AlertIcon />
        <Heading>We couldn't check your link</Heading>
        <p role="alert">{state.message}</p>
        <Button onClick={load}>Try again</Button>
      </div>
    );
  }
  if (state.step === 'dead-end') {
    const { title, text, next, action } = DEAD_ENDS[state.code]!;
    return (
      // A used link is good news: its wallet is open.
      <div className={state.code === 'LINK_USED' ? 'failed fine' : 'failed'}>
        {state.code === 'LINK_USED' ? <DoneIcon /> : <AlertIcon />}
        <Heading>{title}</Heading>
        <p>{text}</p>
        <Button onClick={() => onLeave(next)}>{action}</Button>
      </div>
    );
  }
  return (
    <form className="auth" onSubmit={submit} noValidate>
      <Heading>{state.hasWallet ? 'Choose a new password' : 'Choose a password'}</Heading>
      <p className="lede">
        You'll use it to log in as <b>{state.email}</b>.{state.hasWallet && ' You\'ll be logged out everywhere else.'}
      </p>
      {/* Tells password managers which account the new password is for. */}
      <input type="email" name="email" autoComplete="username" value={state.email} readOnly hidden />
      <Field label="Password" name="password" type="password" autoComplete="new-password" ref={input}
        value={password} error={errors.password} hint="At least 8 characters."
        onValue={(v) => { setPassword(v); if (checked) setErrors({ password: check(v) }); }} />
      <Button type="submit" busy={busy} busyLabel="Opening your wallet">
        {state.hasWallet ? 'Save and open wallet' : 'Open wallet'}
      </Button>
      <div className="outcomes"><Outcome kind="danger" waiting={busy} text={errors.form} /></div>
    </form>
  );
}
