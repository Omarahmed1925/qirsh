import { useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, api } from '../api';
import { CodeField } from './CodeField';
import type { Entry } from './LinkPage';
import { Banner, Button, Field, Heading, Outcome } from './ui';
import { rich, t } from '../i18n';

type Errors = { email?: string; password?: string; code?: string; form?: string };

const WORDS = {
  register: { title: t('Open your wallet'), lede: t('Hold money and send it to anyone who has a Qirsh account.'), ask: t('Already have one?'), other: t('Log in') },
  login: { title: t('Log in to your wallet'), lede: t('Your money is where you left it.'), ask: t('New to Qirsh?'), other: t('Open a wallet') },
  forgot: { title: t('Get a new password'), lede: t("We'll email you a link to choose a new one."), ask: t('Remembered it?'), other: t('Log in') },
} as const;

export function Auth({ start, notice, email, onEmail, onEnter }: {
  start: Entry;
  notice: string | null;
  email: string;
  onEmail: (email: string) => void;
  onEnter: () => void;
}) {
  const [mode, setMode] = useState<keyof typeof WORDS>(start);
  const [sentTo, setSentTo] = useState<string | null>(null);
  // The account exists, but nobody has shown that this address is theirs.
  const [unverified, setUnverified] = useState<string | null>(null);
  const [password, setPassword] = useState('');
  /** Null until the server asks for one: the password was right, and this account has two-step login. */
  const [code, setCode] = useState<string | null>(null);
  const [errors, setErrors] = useState<Errors>({});
  const [checked, setChecked] = useState(false);
  const [busy, setBusy] = useState<'form' | 'link' | null>(null);
  const emailInput = useRef<HTMLInputElement>(null);
  const passwordInput = useRef<HTMLInputElement>(null);
  const codeInput = useRef<HTMLInputElement>(null);
  const needsCode = code !== null;
  // The field for it has just appeared.
  useEffect(() => { if (needsCode) codeInput.current?.focus(); }, [needsCode]);
  /** The other two only ask for an email, and send a link to it. */
  const loggingIn = mode === 'login';
  const words = WORDS[mode];

  const check = (mail: string, pass: string): Errors => ({
    ...(/^\S+@\S+\.\S+$/.test(mail.trim()) ? {} : { email: mail.trim() ? t("This doesn't look like an email address.") : t('Enter your email.') }),
    ...(!loggingIn || pass ? {} : { password: t('Enter your password.') }),
  });

  const show = (found: Errors) => {
    setErrors(found);
    if (found.email) emailInput.current?.focus();
    else if (found.password) passwordInput.current?.focus();
    else if (found.code) codeInput.current?.focus();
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
      } else if (code === 'CODE_NEEDED') {
        setCode('');
        setErrors({});
      } else if (code === 'CODE_WRONG' || code === 'TOO_MANY_CODES') show({ code: message });
      else if (Object.keys(fields).length) show(fields);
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
    if (code !== null && !code.trim()) return show({ code: t('Enter the code from your authenticator app.') });
    void run('form', async () => {
      if (!loggingIn) return sendLink();
      await api.login(email.trim(), password, code ?? '');
      onEnter();
    });
  }

  function change(mail: string, pass: string) {
    if (mail !== email) setUnverified(null);
    if (checked) setErrors(check(mail, pass));
  }

  function open(next: typeof mode) {
    setMode(next);
    setSentTo(null);
    setUnverified(null);
    setErrors({});
    setChecked(false);
    setCode(null);
  }

  if (sentTo) {
    return <CheckEmail email={sentTo} onChange={() => {
      open(loggingIn ? 'register' : mode);
      requestAnimationFrame(() => emailInput.current?.focus());
    }} />;
  }

  if (code !== null) {
    return (
      <form className="auth" key="code" onSubmit={submit} noValidate>
        <h1>{t('Enter your code')}</h1>
        <p className="lede">{t('Your password is right. This is the second step.')}</p>
        <CodeField ref={codeInput} value={code} error={errors.code} onValue={(v) => { setCode(v); setErrors({}); }} />
        <Button type="submit" busy={busy === 'form'} busyLabel={t('Logging in')}>{t('Log in')}</Button>
        <p className="swap"><button type="button" className="link" onClick={() => { setPassword(''); open('login'); }}>{t('Use a different account')}</button></p>
        <div className="outcomes"><Outcome kind="danger" waiting={busy !== null} text={errors.form} /></div>
      </form>
    );
  }

  return (
    <form className="auth" onSubmit={submit} noValidate>
      <h1 key={mode}>{words.title}</h1>
      <p className="lede" key={`${mode} lede`}>{words.lede}</p>
      {notice && <Banner>{notice}</Banner>}
      <Field label={t('Email')} name="email" type="email" inputMode="email" autoComplete="email" ref={emailInput}
        value={email} error={errors.email} hint={mode === 'register' ? t("We'll send a link to check that it's yours.") : undefined}
        onValue={(v) => { onEmail(v); change(v, password); }} />
      {loggingIn && (
        <Field label={t('Password')} name="password" type="password" autoComplete="current-password"
          ref={passwordInput} value={password} error={errors.password}
          onValue={(v) => { setPassword(v); change(email, v); }} />
      )}
      <Button type="submit" kind={unverified ? 'secondary' : 'primary'} busy={busy === 'form'}
        busyLabel={loggingIn ? t('Logging in') : t('Sending')}>
        {loggingIn ? t('Log in') : t('Email me a link')}
      </Button>
      <p className="swap">
        {words.ask}{' '}
        <button type="button" className="link" onClick={() => open(loggingIn ? 'register' : 'login')}>{words.other}</button>
        {loggingIn && <><br /><button type="button" className="link" onClick={() => open('forgot')}>{t('Forgot your password?')}</button></>}
      </p>
      <div className="outcomes">
        <Outcome waiting={busy === 'form'}
          text={unverified && t('We need to check that this email is yours. Open the link we send you, then choose a new password.')}>
          <Button busy={busy === 'link'} busyLabel={t('Sending')} onClick={() => void run('link', sendLink)}>{t('Email me a link')}</Button>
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
      <Heading>{t('Check your email')}</Heading>
      <p>{rich('We sent an email to {email}. Open the link in it to continue. The link works for 24 hours.', { email: <b>{email}</b> })}</p>
      <p className="lede">{t("Can't find it? Look in your spam folder.")}</p>
      <div className="row">
        <Button kind="secondary" busy={busy} busyLabel={t('Sending')} onClick={sendAgain}>{t('Send it again')}</Button>
        <Button kind="quiet" onClick={onChange}>{t('Use a different email')}</Button>
      </div>
      <div className="outcomes">
        <Outcome kind="done" waiting={busy} text={sentAgain && t('We sent it again.')} />
        <Outcome kind="danger" waiting={busy} text={error} />
      </div>
    </div>
  );
}
