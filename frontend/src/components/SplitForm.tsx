import { useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, type MoneyRequest, api } from '../api';
import { ignoreHeldKey, useFreshKeys } from '../keys';
import { amountProblem, formatAmount, parseAmount, sharesOf } from '../money';
import { isEmail } from '../payLink';
import { Frequent, noteProblem } from './MoneyForm';
import { AlertIcon, Button, Field, breakable } from './ui';
import { t } from '../i18n';

const MOST_PEOPLE = 10;
interface Errors { total?: string; person?: string; note?: string; form?: string }
const ORDER = ['total', 'person', 'note'] as const;

/** Splits a bill: everyone gets a request for the same share. */
export function SplitForm({ you, people, onSplit, onCheck, onCancel }: {
  /** The email of whoever splits it. */
  you: string;
  people: string[];
  onSplit: (asked: MoneyRequest[], share: number) => void;
  onCheck: () => Promise<void>;
  onCancel: () => void;
}) {
  const [total, setTotal] = useState('');
  const [person, setPerson] = useState('');
  const [others, setOthers] = useState<string[]>([]);
  const [note, setNote] = useState('');
  const [errors, setErrors] = useState<Errors>({});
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

  function show(found: Errors) {
    setErrors(found);
    const first = ORDER.find((name) => found[name]);
    if (first) input(first)?.focus();
  }

  const personProblem = (email: string) => (!isEmail(email) ? t("This doesn't look like an email address.")
    : email === you ? t('You are already counted. Add the others.')
    : others.includes(email) ? t('This person is already on the list.')
    : others.length >= MOST_PEOPLE ? t('You can split with at most {most} people.', { most: MOST_PEOPLE }) : null);

  /** Puts someone on the list. Says whether it could. */
  function add(typed: string): string[] | null {
    const email = typed.trim().toLowerCase();
    const problem = email ? personProblem(email) : t("Enter someone's email.");
    if (problem) {
      show({ person: problem });
      return null;
    }
    const next = [...others, email];
    setOthers(next);
    setPerson('');
    setErrors({});
    return next;
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    // An email that was typed and not added yet counts, or the bill would be split without that person.
    let all: string[] | null = others;
    if (person.trim() || others.length === 0) all = add(person);
    if (!all) return;
    const value = parseAmount(total);
    const found: Errors = {
      total: amountProblem(total) ?? (sharesOf(value!, all.length).theirs === 0 ? t('This is too little to split between so many people.') : undefined),
      note: noteProblem(note) ?? undefined,
    };
    if (found.total || found.note) return show(found);
    setErrors({});
    setBusy(true);
    try {
      const { asked } = await api.split(all, value!, note.trim());
      onSplit(asked, asked[0]!.amount);
      return;
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      if (code === 'WALLET_FROZEN') await onCheck();
      if (!open.current) return;
      if (code === 'OFFLINE') show({ form: t("We didn't hear back. Try again: nobody is asked twice.") });
      else if (['RECIPIENT_NOT_FOUND', 'SAME_WALLET', 'TOO_MANY_OPEN'].includes(code)) show({ person: t('{message} Nobody was asked yet.', { message }) });
      else if (code === 'AMOUNT_TOO_SMALL') show({ total: message });
      else if (fields?.total || fields?.fromEmails || fields?.note) show({ total: fields.total, person: fields.fromEmails, note: fields.note });
      else show({ form: message });
    }
    setBusy(false);
  }

  const value = amountProblem(total) ? null : parseAmount(total);
  const shares = value !== null && others.length > 0 ? sharesOf(value, others.length) : null;
  const edited = () => setErrors({});
  return (
    <form className="money-form split" ref={form} onSubmit={submit} onKeyDown={ignoreHeldKey} noValidate aria-label={t('Split a bill')}>
      <h2>{t('Split a bill')}</h2>
      <Field label={t('Whole bill')} name="total" inputMode="decimal" autoComplete="off" suffix={t('EGP')} value={total} error={errors.total}
        hint={t('What you paid for everyone.')} onValue={(v) => { setTotal(v); edited(); }} />
      <div className="add-person">
        <Field label={t('Split with')} name="person" type="email" inputMode="email" autoComplete="off" value={person} error={errors.person}
          hint={t('Their email on Qirsh. You are counted already.')} onValue={(v) => { setPerson(v); edited(); }} />
        <Button kind="secondary" disabled={busy} onClick={() => { if (add(person)) input('person')?.focus(); }}>{t('Add person')}</Button>
      </div>
      <Frequent people={people.filter((email) => !others.includes(email))} chosen="" onChoose={(email) => { if (add(email)) input('person')?.focus(); }} />
      {others.length > 0 && (
        <ul className="others" aria-label={t('Splitting with')}>
          {others.map((email) => (
            <li key={email}>
              <span>{breakable(email)}</span>
              <Button kind="quiet" disabled={busy} onClick={() => {
                setOthers(others.filter((other) => other !== email));
                edited();
                input('person')?.focus();
              }}>{t('Remove')}<span className="sr-only"> {email}</span></Button>
            </li>
          ))}
        </ul>
      )}
      <Field label={t('Note')} name="note" autoComplete="off" dir="auto" value={note} error={errors.note} hint={t('Optional. Everyone sees it.')}
        onValue={(v) => { setNote(v); edited(); }} />
      <p className="shares" role="status">
        {shares && shares.theirs > 0 && (
          <><strong>{t(others.length === 1 ? 'They pay {amount} EGP.' : 'Each of them pays {amount} EGP.', { amount: formatAmount(shares.theirs) })}</strong> {t('Your share is {amount} EGP.', { amount: formatAmount(shares.yours) })}</>
        )}
      </p>
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy} busyLabel={t('Asking')}>{others.length > 1 ? t('Ask {count} people', { count: others.length }) : t('Ask them')}</Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>{t('Cancel')}</Button>
      </div>
    </form>
  );
}
