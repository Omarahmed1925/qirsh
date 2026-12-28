import { useCallback, useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { ApiError, api, type OpenLogin, type Security, type TwoStepSetup } from '../api';
import { dayName, time } from './Activity';
import { CodeField } from './CodeField';
import { Qr } from './Qr';
import { AlertIcon, Button, DoneIcon, Field, Heading, breakable } from './ui';
import { t } from '../i18n';

type Problems = { password?: string | undefined; code?: string | undefined; form?: string | undefined };

/** Which field a refusal is about. */
function problemsOf(error: unknown): Problems {
  const { code, message, fields } = error as ApiError;
  if (code === 'PASSWORD_WRONG' || code === 'TOO_MANY_LOGINS') return { password: message };
  if (code === 'CODE_WRONG' || code === 'CODE_NEEDED' || code === 'TOO_MANY_CODES') return { code: message };
  return fields?.password || fields?.code ? { password: fields.password, code: fields.code } : { form: message };
}

/** What the person has to type before something changes: the password, the code, or both. */
function Check({ title, children, password, code, submit, busyLabel, onSubmit, onCancel }: {
  title: string;
  children?: ReactNode;
  password?: boolean;
  code?: boolean;
  submit: string;
  busyLabel: string;
  /** Throws what the server says. */
  onSubmit: (password: string, code: string) => Promise<void>;
  onCancel: () => void;
}) {
  const [text, setText] = useState({ password: '', code: '' });
  const [problems, setProblems] = useState<Problems>({});
  const [busy, setBusy] = useState(false);
  const form = useRef<HTMLFormElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const here = useRef(true);
  useEffect(() => {
    here.current = true;
    heading.current?.focus();
    return () => { here.current = false; };
  }, []);

  function show(found: Problems) {
    setProblems(found);
    const first = found.password ? 'password' : found.code ? 'code' : null;
    if (first) form.current?.querySelector<HTMLInputElement>(`[name=${first}]`)?.focus();
  }

  async function send(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    const missing: Problems = {
      password: password && !text.password ? t('Enter your password.') : undefined,
      code: code && !text.code.trim() ? t('Enter the code from your authenticator app.') : undefined,
    };
    if (missing.password || missing.code) return show(missing);
    setBusy(true);
    try {
      await onSubmit(text.password, text.code);
    } catch (error) {
      if (here.current) show(problemsOf(error));
    }
    if (here.current) setBusy(false);
  }

  return (
    <form className="check" ref={form} onSubmit={send} noValidate>
      <h3 ref={heading} tabIndex={-1}>{title}</h3>
      {children}
      {password && <Field label={t('Password')} name="password" type="password" autoComplete="current-password" value={text.password} error={problems.password}
        onValue={(value) => { setText({ ...text, password: value }); setProblems({}); }} />}
      {code && <CodeField appOnly={!password} value={text.code} error={problems.code} onValue={(value) => { setText({ ...text, code: value }); setProblems({}); }} />}
      <div role="alert">{problems.form && <p className="banner danger"><AlertIcon /> {problems.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy} busyLabel={busyLabel}>{submit}</Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>{t('Cancel')}</Button>
      </div>
    </form>
  );
}

/** Shown once. The server keeps only what it needs to recognize them. */
function RecoveryCodes({ codes, onDone }: { codes: string[]; onDone: () => void }) {
  const heading = useRef<HTMLHeadingElement>(null);
  const [copied, setCopied] = useState<'yes' | 'failed' | null>(null);
  useEffect(() => heading.current?.focus(), []);
  return (
    <div className="check">
      <h3 ref={heading} tabIndex={-1}>{t('Save your recovery codes')}</h3>
      <p>{t("If you lose your phone, each of these lets you in once. Without them and without your phone, nobody can open your wallet, and that includes us. You won't see them again.")}</p>
      <ul className="codes" dir="ltr">{codes.map((code) => <li key={code}>{code}</li>)}</ul>
      <div className="row">
        <Button kind="secondary" onClick={() => void navigator.clipboard.writeText(codes.join('\n')).then(() => setCopied('yes'), () => setCopied('failed'))}>{t('Copy all')}</Button>
        <Button onClick={onDone}>{t('I saved them')}</Button>
      </div>
      <div role="status">
        {copied === 'yes' && <p>{t('Copied. Put them somewhere safe, and not only on this phone or computer.')}</p>}
        {copied === 'failed' && <p>{t("Your browser didn't copy them. Write them down instead.")}</p>}
      </div>
    </div>
  );
}

type Step =
  | { name: 'password' | 'stop' | 'renew' }
  | { name: 'scan'; setup: TwoStepSetup }
  | { name: 'codes'; codes: string[] };

function TwoStep({ security, onChanged, say }: { security: Security; onChanged: () => Promise<void>; say: (text: string) => void }) {
  const [step, setStep] = useState<Step | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  /** The button that was pressed is gone, so the title takes the focus. */
  const close = () => { setStep(null); title.current?.focus(); };

  async function showCodes(codes: string[]) {
    setStep({ name: 'codes', codes });
    await onChanged();
  }

  return (
    <section className="part" aria-labelledby="two-step-title">
      <h2 id="two-step-title" ref={title} tabIndex={-1}>{t('Two-step login')}</h2>
      {step === null && (security.twoStep ? (
        <>
          <p className="on"><DoneIcon /> <span>{t('On. Logging in takes your password and a code from your app.')}</span></p>
          <p className={security.recoveryCodesLeft < 3 ? 'note error' : 'note'}>
            {security.recoveryCodesLeft < 3 && <AlertIcon />} <span>{t('Recovery codes left: {count}', { count: security.recoveryCodesLeft })}</span>
          </p>
          <div className="row">
            <Button kind="secondary" onClick={() => setStep({ name: 'renew' })}>{t('Get new recovery codes')}</Button>
            <Button kind="secondary" onClick={() => setStep({ name: 'stop' })}>{t('Turn off')}</Button>
          </div>
        </>
      ) : (
        <>
          <p>{t("After your password, Qirsh also asks for a code from an app on your phone. So someone who finds out your password still can't get in.")}</p>
          <div className="row"><Button onClick={() => setStep({ name: 'password' })}>{t('Turn on')}</Button></div>
        </>
      ))}
      {step?.name === 'password' && (
        <Check title={t("First, check that it's you")} password submit={t('Continue')} busyLabel={t('Checking')} onCancel={close}
          onSubmit={async (password) => setStep({ name: 'scan', setup: await api.startTwoStep(password) })} />
      )}
      {step?.name === 'scan' && (
        <Check key="scan" title={t('Add Qirsh to your app')} code submit={t('Turn on')} busyLabel={t('Turning on')} onCancel={close}
          onSubmit={async (_, code) => showCodes(await api.confirmTwoStep(code))}>
          <p>{t('Open an authenticator app, such as Google Authenticator or Microsoft Authenticator, and scan this code. Then enter the 6 digits it shows.')}</p>
          <Qr text={step.setup.link} label={t('Code for your authenticator app')} />
          <p>{t("Can't scan it? Type this key into the app:")}</p>
          <p className="key" dir="ltr">{step.setup.secret.replace(/(.{4})(?=.)/g, '$1 ')}</p>
        </Check>
      )}
      {step?.name === 'renew' && (
        <Check key="renew" title={t('Get new recovery codes')} password code submit={t('Get new codes')} busyLabel={t('Checking')} onCancel={close}
          onSubmit={async (password, code) => showCodes(await api.newRecoveryCodes(password, code))}>
          <p>{t('The old ones stop working.')}</p>
        </Check>
      )}
      {step?.name === 'stop' && (
        <Check key="stop" title={t('Turn off two-step login')} password code submit={t('Turn off')} busyLabel={t('Turning off')} onCancel={close}
          onSubmit={async (password, code) => {
            await api.stopTwoStep(password, code);
            await onChanged();
            close();
            say(t('Two-step login is off'));
          }}>
          <p>{t('After this, your password alone opens your wallet.')}</p>
        </Check>
      )}
      {step?.name === 'codes' && <RecoveryCodes codes={step.codes} onDone={() => { close(); say(t('Two-step login is on')); }} />}
    </section>
  );
}

const nameOf = (device: string) => {
  const [browser, system] = device.split(' on ');
  return system ? t('{browser} on {system}', { browser: browser!, system }) : t('Unknown device');
};

function Devices({ logins, onChanged, say }: { logins: OpenLogin[]; onChanged: () => Promise<void>; say: (text: string) => void }) {
  const [busy, setBusy] = useState<string | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const title = useRef<HTMLHeadingElement>(null);

  async function end(which: string, action: () => Promise<void>, done: string) {
    if (busy) return;
    setBusy(which);
    setProblem(null);
    try {
      await action();
      title.current?.focus(); // the button is about to go
      await onChanged();
      say(done);
    } catch (error) {
      setProblem((error as ApiError).message);
    }
    setBusy(null);
  }

  return (
    <section className="part" aria-labelledby="devices-title">
      <h2 id="devices-title" ref={title} tabIndex={-1}>{t("Where you're logged in")}</h2>
      <p>{t("A login ends by itself after an hour. If you don't know one of these, log it out and choose a new password.")}</p>
      <ul className="devices">
        {logins.map((login) => {
          const name = nameOf(login.device);
          const at = new Date(login.createdAt);
          return (
            <li key={login.id}>
              <div>
                <span className="who">{name}</span>
                <time dateTime={login.createdAt}>{t('{day}, {time}', { day: dayName(login.createdAt), time: time.format(at) })}</time>
              </div>
              {login.current ? <span className="status">{t('This device')}</span> : (
                <Button kind="secondary" busy={busy === login.id} busyLabel={t('Logging out')}
                  onClick={() => void end(login.id, () => api.endLogin(login.id), t('Logged out {device}', { device: name }))}>
                  {t('Log out')}<span className="sr-only"> {name}</span>
                </Button>
              )}
            </li>
          );
        })}
      </ul>
      <div role="alert">{problem && <p className="banner danger"><AlertIcon /> {problem}</p>}</div>
      {logins.length > 2 && (
        <div className="row">
          <Button kind="secondary" busy={busy === 'others'} busyLabel={t('Logging out')}
            onClick={() => void end('others', api.endOtherLogins, t('Logged out everywhere else'))}>{t('Log out everywhere else')}</Button>
        </div>
      )}
    </section>
  );
}

/** Who is logged in and where, and what protects the account. */
export function Account({ email, message, say }: { email: string; message: ReactNode; say: (text: string) => void }) {
  const [security, setSecurity] = useState<Security | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  const load = useCallback(async () => {
    try {
      setSecurity(await api.security());
      setFailure(null);
    } catch (error) {
      setFailure((error as ApiError).message);
    }
  }, []);
  useEffect(() => { void load(); }, [load]);

  return (
    <div className="titled security">
      <Heading>{t('Your account')}</Heading>
      <p className="lede">{breakable(email)}</p>
      {message}
      {failure && (
        <div className="failed">
          <p className="banner danger" role="alert"><AlertIcon /> {security ? t('This may be out of date.') : t("Your account didn't load.")} {failure}</p>
          <Button kind="secondary" onClick={() => void load()}>{t('Try again')}</Button>
        </div>
      )}
      {!security && !failure && <div className="skeleton" role="status" aria-label={t('Loading your account')}><i /><i /><i /><i /></div>}
      {security && <TwoStep security={security} onChanged={load} say={say} />}
      {security && <Devices logins={security.logins} onChanged={load} say={say} />}
    </div>
  );
}
