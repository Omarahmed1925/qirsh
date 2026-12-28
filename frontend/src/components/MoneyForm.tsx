import { useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, KEY_REUSED, api, isUnconfirmed, type HeldPayment, type Transfer } from '../api';
import { ignoreHeldKey, useFreshKeys } from '../keys';
import { amountProblem, formatAmount, parseAmount, refusedForBalance } from '../money';
import type { PayLink } from '../payLink';
import { AlertIcon, Button, Field, breakable } from './ui';

interface Errors { to?: string; amount?: string; note?: string; form?: string }

/** As many as the server takes. An emoji is one. */
const LONGEST_NOTE = 140;
export function noteProblem(note: string): string | null {
  const tooLong = [...note.trim()].length - LONGEST_NOTE;
  return tooLong > 0 ? `Make the note shorter by ${tooLong}.` : null;
}

/** The people that are paid often. One tap fills one in. */
export function Frequent({ people, chosen, onChoose }: { people: string[]; chosen: string; onChoose: (email: string) => void }) {
  if (people.length === 0) return null;
  return (
    <div className="people" role="group" aria-label="People you pay often">
      {people.map((email) => (
        <button key={email} type="button" aria-pressed={email === chosen} onClick={() => onChoose(email)}>{breakable(email)}</button>
      ))}
    </div>
  );
}

const ABOUT_THE_RECIPIENT = ['RECIPIENT_NOT_FOUND', 'SAME_WALLET', 'RECIPIENT_UNAVAILABLE'];

export function MoneyForm({ kind, link = null, balance, people, onDone, onCheckActivity, onCancel }: {
  kind: 'send' | 'top-up';
  /** A payment to fill in, from a code or a link that someone else may have made. */
  link?: PayLink | null;
  balance: number;
  /** The emails of the people that are paid often. */
  people: string[];
  /** The server's answer: the money moved, or an admin checks the payment first. */
  onDone: (outcome: Transfer | HeldPayment) => void;
  /** Loads the activity again, before the person is told to check it. */
  onCheckActivity: () => Promise<void>;
  onCancel: () => void;
}) {
  const sending = kind === 'send';
  const [to, setTo] = useState(link?.email ?? '');
  const [amount, setAmount] = useState(link?.amount ? formatAmount(link.amount) : '');
  const [note, setNote] = useState('');
  /** What the server said about the last try, until something is typed. */
  const [answer, setAnswer] = useState<Errors | null>(null);
  const [checked, setChecked] = useState(false);
  /** The payment last found to be unconfirmed. It counts only while it's still the one in the form. */
  const [repeat, setRepeat] = useState<{ person: string; value: number } | null>(null);
  /** What the button says while it's busy, or null. */
  const [busy, setBusy] = useState<string | null>(null);
  const toInput = useRef<HTMLInputElement>(null);
  const amountInput = useRef<HTMLInputElement>(null);
  const noteInput = useRef<HTMLInputElement>(null);
  /** Counts changes to the text, so a submit can tell that the form is no longer the one that was submitted. */
  const edits = useRef(0);
  /** The balance on the page now. A submit still has the one from when it started. */
  const balanceNow = useRef(balance);
  const form = useRef<HTMLFormElement>(null);
  const title = useRef<HTMLHeadingElement>(null);

  const person = to.trim().toLowerCase();
  const value = parseAmount(amount);
  const aboveBalance = sending && value !== null && value > balance;
  const unconfirmed = repeat?.person === person && repeat.value === value;

  // With a link, on the first field that is still empty, or on the title to read what the link asks for. Never on the button.
  const start = !sending || (link && !link.amount) ? amountInput : link ? title : toInput;
  useEffect(() => start.current?.focus(), []);
  // Closing the form counts too: the next login's wallet must not pay for this one.
  useEffect(() => () => { edits.current++; }, []);

  useEffect(() => { balanceNow.current = balance; }, [balance]);

  useFreshKeys(form);

  // Looking up a payment takes a moment. An answer for text that has changed since is dropped.
  useEffect(() => {
    if (!aboveBalance) return;
    let current = true;
    void isUnconfirmed(person, value).then((found) => { if (current) setRepeat(found ? { person, value } : null); });
    return () => { current = false; };
  }, [aboveBalance, person, value]);

  const check = (isRepeat: boolean): Errors => {
    const amountError = amountProblem(amount, sending ? balance : undefined, isRepeat);
    const toError = !sending ? null : !person ? "Enter the email of the person you're paying."
      : /^\S+@\S+\.\S+$/.test(person) ? null : "This doesn't look like an email address.";
    const noteError = sending && noteProblem(note);
    return { ...(toError && { to: toError }), ...(amountError && { amount: amountError }), ...(noteError && { note: noteError }) };
  };
  const errors = busy ? {} : answer ?? (checked ? check(unconfirmed) : {});

  const focusOn = (found: Errors) => {
    if (found.to) toInput.current?.focus();
    else if (found.amount) amountInput.current?.focus();
    else if (found.note) noteInput.current?.focus();
  };
  const show = (found: Errors) => {
    setAnswer(found);
    focusOn(found);
  };

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setChecked(true);
    setAnswer(null);
    setBusy(sending ? 'Sending' : 'Adding');
    const edit = edits.current;
    // Looked up again, because another tab may have confirmed it since.
    const isRepeat = aboveBalance && await isUnconfirmed(person, value);
    // Never pay for text that is no longer in the form.
    if (edits.current !== edit) return setBusy(null);
    setRepeat(isRepeat ? { person, value } : null);
    const found = check(isRepeat);
    if (Object.keys(found).length) {
      setBusy(null);
      return focusOn(found);
    }

    try {
      onDone(await (sending ? api.send(person, value!, note.trim()) : api.topUp(value!)));
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      const frozen = code === 'WALLET_FROZEN' || (!sending && code === 'RECIPIENT_UNAVAILABLE');
      if (code === KEY_REUSED || frozen) {
        if (!frozen) setRepeat(null);
        // Still busy, so nobody can try again while they look at an old list, or before the page says it's frozen.
        setBusy('Checking');
        await onCheckActivity();
      }
      setBusy(null);
      if (code === 'OFFLINE') {
        show({ form: `We didn't hear back. Try again: even if it went through, it won't be ${sending ? 'sent' : 'added'} twice.` });
      } else if (frozen && !sending) show({ form: "Your wallet is frozen, so you can't add money." });
      else if (ABOUT_THE_RECIPIENT.includes(code)) show({ to: message });
      else if (code === 'INSUFFICIENT_BALANCE') show({ amount: refusedForBalance(balanceNow.current) });
      else if (fields?.toEmail || fields?.amount || fields?.note) show({ to: fields.toEmail, amount: fields.amount, note: fields.note });
      else show({ form: message });
    }
  }

  const edited = () => {
    edits.current++;
    setAnswer(null);
  };
  const usable = value !== null && amountProblem(amount, sending ? balance : undefined, unconfirmed) === null;

  return (
    <form className="money-form" ref={form} onSubmit={submit} onKeyDown={ignoreHeldKey} noValidate aria-labelledby="money-form-title">
      <h2 id="money-form-title" ref={title} tabIndex={-1}>{sending ? 'Send money' : 'Add money'}</h2>
      {link && <p className="banner"><AlertIcon /> A code or link filled this in. Check who gets the money. Only pay people you know.</p>}
      {sending && (
        <Field label="To" name="to" type="email" inputMode="email" autoComplete="off" ref={toInput} value={to}
          hint="Their email on Qirsh." error={errors.to} onValue={(v) => { setTo(v); edited(); }} />
      )}
      {sending && (
        <Frequent people={link ? [] : people} chosen={person} onChoose={(email) => { setTo(email); edited(); amountInput.current?.focus(); }} />
      )}
      <Field label="Amount" name="amount" inputMode="decimal" autoComplete="off" suffix="EGP" ref={amountInput}
        value={amount} error={errors.amount}
        hint={usable && !aboveBalance ? `You'll have ${formatAmount(sending ? balance - value : balance + value)} EGP.`
          : sending ? `You have ${formatAmount(balance)} EGP.` : 'This is play money. Nothing is charged.'}
        onValue={(v) => { setAmount(v); edited(); }} />
      {sending && (
        <Field label="Note" name="note" autoComplete="off" dir="auto" ref={noteInput} value={note} error={errors.note}
          hint="Optional. They see it too." onValue={(v) => { setNote(v); edited(); }} />
      )}
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy !== null} busyLabel={busy ?? undefined}>
          {sending ? 'Send' : 'Add'}{usable ? ` ${formatAmount(value)} EGP` : ' money'}
        </Button>
        <Button kind="secondary" disabled={busy !== null} onClick={onCancel}>Cancel</Button>
      </div>
    </form>
  );
}
