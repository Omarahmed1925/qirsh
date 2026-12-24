import { useRef, useState, type FormEvent } from 'react';
import { ApiError, api } from '../api';
import { AlertIcon, Button, Field } from './ui';

export function Auth({ notice, email, onEmail, onEnter }: {
  notice: string | null;
  email: string;
  onEmail: (email: string) => void;
  onEnter: () => void;
}) {
  const [mode, setMode] = useState<'register' | 'login'>(notice ? 'login' : 'register');
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<{ email?: string; password?: string; form?: string }>({});
  const [checked, setChecked] = useState(false);
  const [busy, setBusy] = useState(false);
  const emailInput = useRef<HTMLInputElement>(null);
  const passwordInput = useRef<HTMLInputElement>(null);
  const registering = mode === 'register';

  const check = (mail: string, pass: string) => ({
    ...(/^\S+@\S+\.\S+$/.test(mail.trim()) ? {} : { email: mail.trim() ? "This doesn't look like an email address." : 'Enter your email.' }),
    ...(!pass ? { password: registering ? 'Choose a password.' : 'Enter your password.' }
      : registering && pass.length < 8 ? { password: 'Use at least 8 characters.' } : {}),
  });

  const show = (found: typeof errors) => {
    setErrors(found);
    if (found.email) emailInput.current?.focus();
    else if (found.password) passwordInput.current?.focus();
  };

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setChecked(true);
    const found = check(email, password);
    if (Object.keys(found).length) return show(found);
    setBusy(true);
    setErrors({});
    try {
      await api[mode](email.trim(), password);
      onEnter();
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      setBusy(false);
      if (code === 'EMAIL_TAKEN') show({ email: 'This email already has an account. Log in instead.' });
      else if (code === 'PASSWORD_TOO_LONG') show({ password: message });
      else if (fields && Object.keys(fields).length) show(fields);
      else show({ form: message });
    }
  }

  const change = (mail: string, pass: string) => { if (checked) setErrors(check(mail, pass)); };

  return (
    <form className="auth" onSubmit={submit} noValidate>
      <h1>{registering ? 'Open your wallet' : 'Log in to your wallet'}</h1>
      <p className="lede">
        {registering ? 'Hold money and send it to anyone who has a Qirsh account.' : 'Your money is where you left it.'}
      </p>
      {notice && !errors.form && <p className="banner"><AlertIcon /> {notice}</p>}
      <Field label="Email" name="email" type="email" inputMode="email" autoComplete="email" ref={emailInput}
        value={email} error={errors.email} onValue={(v) => { onEmail(v); change(v, password); }} />
      <Field label="Password" name="password" type="password" autoComplete={registering ? 'new-password' : 'current-password'}
        ref={passwordInput} value={password} error={errors.password}
        hint={registering ? 'At least 8 characters.' : undefined}
        onValue={(v) => { setPassword(v); change(email, v); }} />
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <Button type="submit" busy={busy} busyLabel={registering ? 'Opening your wallet' : 'Logging in'}>
        {registering ? 'Open wallet' : 'Log in'}
      </Button>
      <p className="swap">
        {registering ? 'Already have one?' : 'New to Qirsh?'}{' '}
        <button type="button" className="link" onClick={() => {
          setMode(registering ? 'login' : 'register');
          setErrors({});
          setChecked(false);
        }}>{registering ? 'Log in' : 'Open a wallet'}</button>
      </p>
    </form>
  );
}
