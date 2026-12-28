import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { ApiError, KEY_REUSED } from '../api';
import { ignoreHeldKey, useFreshKeys } from '../keys';
import { amountProblem, formatAmount, parseAmount } from '../money';
import { Frequent, noteProblem } from './MoneyForm';
import { AlertIcon, Button, Field } from './ui';
import { t } from '../i18n';

export interface Values { email: string; name: string; amount: number; note: string }
type FieldName = 'email' | 'name' | 'amount' | 'note';
type Errors = Partial<Record<FieldName | 'form', string>>;

/**
 * A short form that opens in place of the button for it: asking for money, a new jar, money in and out of a jar. Sending
 * and adding money have a form of their own.
 */
export function QuickForm({ title, fields, people = [], most, submit, busyLabel, hint, errorsAt = {}, emailMissing = t("Enter the email of the person you're asking."), children, onSubmit, onCheck, onCancel }: {
  title: string;
  /** Its fields, and the label of each. */
  fields: Partial<Record<FieldName, string>>;
  people?: string[];
  /** The largest amount that can move, and what to say if it's more. */
  most?: { amount: number; problem: string };
  /** The button. It gets " 150.00 EGP" once there is an amount. */
  submit: string;
  busyLabel: string;
  hint?: (amount: number | null) => string;
  /** Codes of refusals that are about one field. */
  errorsAt?: Record<string, FieldName>;
  /** What to say when there is no email. */
  emailMissing?: string;
  /** More fields. The page that opens the form keeps their values. */
  children?: ReactNode;
  /** Throws what the server says. False when one of the page's own fields is wrong. */
  onSubmit: (values: Values) => Promise<void | false>;
  /** Loads the page's data again, for when it may be out of date. */
  onCheck?: () => Promise<void>;
  onCancel: () => void;
}) {
  const [text, setText] = useState({ email: '', name: '', amount: '', note: '' });
  const [answer, setAnswer] = useState<Errors | null>(null);
  const [checked, setChecked] = useState(false);
  const [busy, setBusy] = useState(false);
  const form = useRef<HTMLFormElement>(null);
  const open = useRef(true);
  useFreshKeys(form);

  const input = (name: string) => form.current?.querySelector<HTMLInputElement>(`[name=${name}]`);
  useEffect(() => {
    open.current = true;
    form.current?.querySelector('input')?.focus();
    return () => { open.current = false; };
  }, []);

  const email = text.email.trim().toLowerCase();
  const amount = parseAmount(text.amount);

  function check(): Errors {
    const found: Errors = {};
    if (fields.email && !email) found.email = emailMissing;
    else if (fields.email && !/^\S+@\S+\.\S+$/.test(email)) found.email = t("This doesn't look like an email address.");
    if (fields.name && !text.name.trim()) found.name = t('Give the jar a name.');
    else if (fields.name && [...text.name.trim()].length > 40) found.name = t('Use at most 40 characters.');
    if (fields.amount) {
      const problem = amountProblem(text.amount) ?? (most && amount! > most.amount ? most.problem : null);
      if (problem) found.amount = problem;
    }
    const long = fields.note && noteProblem(text.note);
    if (long) found.note = long;
    return found;
  }
  const errors = busy ? {} : answer ?? (checked ? check() : {});

  function show(found: Errors) {
    setAnswer(found);
    const first = (['email', 'name', 'amount', 'note'] as const).find((name) => found[name]);
    if (first) input(first)?.focus();
  }

  async function send(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setChecked(true);
    const found = check();
    if (Object.keys(found).length) return show(found);
    setAnswer(null);
    setBusy(true);
    try {
      if (await onSubmit({ email, name: text.name.trim(), amount: amount ?? 0, note: text.note.trim() }) !== false) return;
    } catch (error) {
      const { code, message, fields: about } = error as ApiError;
      if (code === KEY_REUSED || code === 'WALLET_FROZEN') await onCheck?.();
      if (!open.current) return;
      const at = errorsAt[code];
      if (at) show({ [at]: message });
      else if (code === 'OFFLINE') show({ form: t("We didn't hear back. Try again: it won't happen twice.") });
      else if (about) show({ email: about.fromEmail ?? about.toEmail, name: about.name, amount: about.amount, note: about.note });
      else show({ form: message });
    }
    setBusy(false);
  }

  const usable = fields.amount && amount !== null && !amountProblem(text.amount) && !(most && amount > most.amount);
  const props = (name: FieldName) => ({
    name, label: fields[name]!, value: text[name], error: errors[name], autoComplete: 'off',
    onValue: (value: string) => { setText({ ...text, [name]: value }); setAnswer(null); },
  });

  return (
    <form className="money-form" ref={form} onSubmit={send} onKeyDown={ignoreHeldKey} noValidate aria-label={title}>
      <h2>{title}</h2>
      {fields.email && <Field {...props('email')} type="email" inputMode="email" hint={t('Their email on Qirsh.')} />}
      {fields.email && (
        <Frequent people={people} chosen={email} onChoose={(person) => {
          setText({ ...text, email: person });
          setAnswer(null);
          input('amount')?.focus();
        }} />
      )}
      {fields.name && <Field {...props('name')} dir="auto" hint={t('What are you saving for?')} />}
      {fields.amount && <Field {...props('amount')} inputMode="decimal" suffix={t('EGP')} hint={hint?.(usable ? amount : null)} />}
      {children}
      {fields.note && <Field {...props('note')} dir="auto" hint={t('Optional. They see it too.')} />}
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy} busyLabel={busyLabel}>{submit}{usable ? ` ${t('{amount} EGP', { amount: formatAmount(amount) })}` : ''}</Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>{t('Cancel')}</Button>
      </div>
    </form>
  );
}
