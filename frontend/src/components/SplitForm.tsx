import { useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, type MoneyRequest, api } from '../api';
import { ignoreHeldKey, useFreshKeys } from '../keys';
import { amountProblem, formatAmount, parseAmount, sharesOf } from '../money';
import { isEmail } from '../payLink';
import { Frequent, noteProblem } from './MoneyForm';
import { AlertIcon, Button, Field, breakable } from './ui';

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

  const personProblem = (email: string) => (!isEmail(email) ? "This doesn't look like an email address."
    : email === you ? 'You are already counted. Add the others.'
    : others.includes(email) ? 'This person is already on the list.'
    : others.length >= MOST_PEOPLE ? `You can split with at most ${MOST_PEOPLE} people.` : null);

  /** Puts someone on the list. Says whether it could. */
  function add(typed: string): string[] | null {
    const email = typed.trim().toLowerCase();
    const problem = email ? personProblem(email) : "Enter someone's email.";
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
      total: amountProblem(total) ?? (sharesOf(value!, all.length).theirs === 0 ? 'This is too little to split between so many people.' : undefined),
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
      if (code === 'OFFLINE') show({ form: "We didn't hear back. Try again: nobody is asked twice." });
      else if (['RECIPIENT_NOT_FOUND', 'SAME_WALLET', 'TOO_MANY_OPEN'].includes(code)) show({ person: `${message} Nobody was asked yet.` });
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
    <form className="money-form split" ref={form} onSubmit={submit} onKeyDown={ignoreHeldKey} noValidate aria-label="Split a bill">
      <h2>Split a bill</h2>
      <Field label="Whole bill" name="total" inputMode="decimal" autoComplete="off" suffix="EGP" value={total} error={errors.total}
        hint="What you paid for everyone." onValue={(v) => { setTotal(v); edited(); }} />
      <div className="add-person">
        <Field label="Split with" name="person" type="email" inputMode="email" autoComplete="off" value={person} error={errors.person}
          hint="Their email on Qirsh. You are counted already." onValue={(v) => { setPerson(v); edited(); }} />
        <Button kind="secondary" disabled={busy} onClick={() => { if (add(person)) input('person')?.focus(); }}>Add person</Button>
      </div>
      <Frequent people={people.filter((email) => !others.includes(email))} chosen="" onChoose={(email) => { if (add(email)) input('person')?.focus(); }} />
      {others.length > 0 && (
        <ul className="others" aria-label="Splitting with">
          {others.map((email) => (
            <li key={email}>
              <span>{breakable(email)}</span>
              <Button kind="quiet" disabled={busy} onClick={() => {
                setOthers(others.filter((other) => other !== email));
                edited();
                input('person')?.focus();
              }}>Remove<span className="sr-only"> {email}</span></Button>
            </li>
          ))}
        </ul>
      )}
      <Field label="Note" name="note" autoComplete="off" dir="auto" value={note} error={errors.note} hint="Optional. Everyone sees it."
        onValue={(v) => { setNote(v); edited(); }} />
      <p className="shares" role="status">
        {shares && shares.theirs > 0 && (
          <><strong>{others.length === 1 ? 'They pay' : 'Each of them pays'} {formatAmount(shares.theirs)} EGP.</strong> Your share is {formatAmount(shares.yours)} EGP.</>
        )}
      </p>
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy} busyLabel="Asking">{others.length > 1 ? `Ask ${others.length} people` : 'Ask them'}</Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>Cancel</Button>
      </div>
    </form>
  );
}
