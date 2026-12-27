import { useRef, useState, type FormEvent } from 'react';
import { ApiError, api } from '../api';
import type { Entry } from './LinkPage';
import { Banner, Button, Field, Heading, Outcome } from './ui';

type Errors = { email?: string; password?: string; form?: string };

export function Auth({ start, notice, email, onEmail, onEnter }: {
  start: Entry;
  notice: string | null;
  email: string;
  onEmail: (email: string) => void;
  onEnter: () => void;
}) {
  const [mode, setMode] = useState<Entry>(start);
  const [sentTo, setSentTo] = useState<string | null>(null);
  // The account exists, but nobody has shown that this address is theirs.
  const [unverified, setUnverified] = useState<string | null>(null);
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<Errors>({});
  const [checked, setChecked] = useState(false);
  const [busy, setBusy] = useState<'form' | 'link' | null>(null);
  const emailInput = useRef<HTMLInputElement>(null);
  const passwordInput = useRef<HTMLInputElement>(null);
  const registering = mode === 'register';

  const check = (mail: string, pass: string): Errors => ({
    ...(/^\S+@\S+\.\S+$/.test(mail.trim()) ? {} : { email: mail.trim() ? "This doesn't look like an email address." : 'Enter your email.' }),
    ...(registering || pass ? {} : { password: 'Enter your password.' }),
  });

  const show = (found: Errors) => {
    setErrors(found);
    if (found.email) emailInput.current?.focus();
    else if (found.password) passwordInput.current?.focus();
  };

  async function run(what: 'form' | 'link', action: () => Promise<void>) {
    if (busy) return;
    setBusy(what);
    try {
      await action();
      setErrors({});
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      if (code === 'EMAIL_NOT_VERIFIED') {
        setUnverified(email.trim());
        setErrors({});
      } else if (Object.keys(fields).length) show(fields);
      else show({ form: message });
    }
    setBusy(null);
  }

  async function sendLink() {
    await api.register(email.trim());
    setSentTo(email.trim());
    setUnverified(null);
    setPassword('');
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    setChecked(true);
    const found = check(email, password);
    if (Object.keys(found).length) return show(found);
    void run('form', async () => {
      if (registering) return sendLink();
      await api.login(email.trim(), password);
      onEnter();
    });
  }

  function change(mail: string, pass: string) {
    if (mail !== email) setUnverified(null);
    if (checked) setErrors(check(mail, pass));
  }

  function open(next: Entry) {
    setMode(next);
    setSentTo(null);
    setUnverified(null);
    setErrors({});
    setChecked(false);
  }

  if (sentTo) {
    return <CheckEmail email={sentTo} onChange={() => {
      open('register');
      requestAnimationFrame(() => emailInput.current?.focus());
    }} />;
  }

  return (
    <form className="auth" onSubmit={submit} noValidate>
      <h1 key={mode}>{registering ? 'Open your wallet' : 'Log in to your wallet'}</h1>
      <p className="lede" key={`${mode} lede`}>
        {registering ? 'Hold money and send it to anyone who has a Qirsh account.' : 'Your money is where you left it.'}
      </p>
      {notice && <Banner>{notice}</Banner>}
      <Field label="Email" name="email" type="email" inputMode="email" autoComplete="email" ref={emailInput}
        value={email} error={errors.email} hint={registering ? "We'll send a link to check that it's yours." : undefined}
        onValue={(v) => { onEmail(v); change(v, password); }} />
      {!registering && (
        <Field label="Password" name="password" type="password" autoComplete="current-password"
          ref={passwordInput} value={password} error={errors.password}
          onValue={(v) => { setPassword(v); change(email, v); }} />
      )}
      <Button type="submit" kind={unverified ? 'secondary' : 'primary'} busy={busy === 'form'}
        busyLabel={registering ? 'Sending' : 'Logging in'}>
        {registering ? 'Email me a link' : 'Log in'}
      </Button>
      <p className="swap">
        {registering ? 'Already have one?' : 'New to Qirsh?'}{' '}
        <button type="button" className="link" onClick={() => open(registering ? 'login' : 'register')}>
          {registering ? 'Log in' : 'Open a wallet'}
        </button>
      </p>
      <div className="outcomes">
        <Outcome waiting={busy === 'form'}
          text={unverified && 'We need to check that this email is yours. Open the link we send you, then choose a new password.'}>
          <Button busy={busy === 'link'} busyLabel="Sending" onClick={() => void run('link', sendLink)}>Email me a link</Button>
        </Outcome>
        <Outcome kind="danger" waiting={busy !== null} text={errors.form} />
      </div>
    </form>
  );
}

/** The same words whether or not the address has an account, so this page doesn't give that away. */
function CheckEmail({ email, onChange }: { email: string; onChange: () => void }) {
  const [busy, setBusy] = useState(false);
  const [sentAgain, setSentAgain] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function sendAgain() {
    if (busy) return;
    setBusy(true);
    try {
      await api.register(email);
      setSentAgain(true);
      setError(null);
    } catch (e) {
      setSentAgain(false);
      setError((e as ApiError).message);
    }
    setBusy(false);
  }

  return (
    <div className="auth">
      <Heading>Check your email</Heading>
      <p>We sent an email to <b>{email}</b>. Open the link in it to continue. The link works for 24 hours.</p>
      <p className="lede">Can't find it? Look in your spam folder.</p>
      <div className="row">
        <Button kind="secondary" busy={busy} busyLabel="Sending" onClick={sendAgain}>Send it again</Button>
        <Button kind="quiet" onClick={onChange}>Use a different email</Button>
      </div>
      <div className="outcomes">
        <Outcome kind="done" waiting={busy} text={sentAgain && 'We sent it again.'} />
        <Outcome kind="danger" waiting={busy} text={error} />
      </div>
    </div>
  );
}
