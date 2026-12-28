import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { ApiError, KEY_REUSED, api, isUnconfirmed, type HeldPayment, type Transfer } from '../api';
import { amountProblem, formatAmount, parseAmount, refusedForBalance } from '../money';
import { AlertIcon, Button, Field, breakable } from './ui';

interface Errors { to?: string; amount?: string; note?: string; form?: string }

/** As many as the server takes. An emoji is one. */
const LONGEST_NOTE = 140;

const ABOUT_THE_RECIPIENT = ['RECIPIENT_NOT_FOUND', 'SAME_WALLET', 'RECIPIENT_UNAVAILABLE'];

export function MoneyForm({ kind, balance, people, onDone, onCheckActivity, onCancel }: {
  kind: 'send' | 'top-up';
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
  const [to, setTo] = useState('');
  const [amount, setAmount] = useState('');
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

  const person = to.trim().toLowerCase();
  const value = parseAmount(amount);
  const aboveBalance = sending && value !== null && value > balance;
  const unconfirmed = repeat?.person === person && repeat.value === value;

  useEffect(() => (sending ? toInput : amountInput).current?.focus(), [sending]);
  // Closing the form counts too: the next login's wallet must not pay for this one.
  useEffect(() => () => { edits.current++; }, []);

  useEffect(() => { balanceNow.current = balance; }, [balance]);

  // One press never does two things, even in a browser that doesn't mark repeats. A key that went down outside the form
  // was pressed for something else, so it does nothing in here until it's let go. Enter that went down in the form has
  // submitted it, so it doesn't submit it again: the person may not have read what came of it yet. The window hears a key
  // wherever the focus is.
  useEffect(() => {
    /** The keys that are down, and whether they went down in the form. */
    const held = new Map<string, 'inside' | 'outside'>();
    const onDown = (e: globalThis.KeyboardEvent) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      const inside = form.current?.contains(e.target as Node);
      if (!inside) held.set(e.code, 'outside');
      else if (held.get(e.code) === 'outside' || (held.has(e.code) && e.key === 'Enter')) e.preventDefault();
      else held.set(e.code, 'inside');
    };
    // Letting go of Space is what presses a button.
    const onUp = (e: globalThis.KeyboardEvent) => {
      const pressedOutside = held.get(e.code) === 'outside';
      held.delete(e.code);
      if (pressedOutside && form.current?.contains(e.target as Node)) e.preventDefault();
    };
    // Another window has the keyboard now, so this one may never hear that the key was let go.
    const onBlur = () => held.clear();
    window.addEventListener('keydown', onDown, true);
    window.addEventListener('keyup', onUp, true);
    window.addEventListener('blur', onBlur);
    return () => {
      window.removeEventListener('keydown', onDown, true);
      window.removeEventListener('keyup', onUp, true);
      window.removeEventListener('blur', onBlur);
    };
  }, []);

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
    const tooLong = [...note.trim()].length - LONGEST_NOTE;
    const noteError = sending && tooLong > 0 && `Make the note shorter by ${tooLong}.`;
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

  // The focus can land here while a key is still down, from "Dismiss" for example. A key that repeats was pressed for
  // something else, or has submitted already, so it must not send money. In a field, a space is just text.
  const ignoreHeldKey = (e: KeyboardEvent) => {
    const presses = e.key === 'Enter' || (e.key === ' ' && e.target instanceof HTMLButtonElement);
    if (e.repeat && presses) e.preventDefault();
  };

  const edited = () => {
    edits.current++;
    setAnswer(null);
  };
  const usable = value !== null && amountProblem(amount, sending ? balance : undefined, unconfirmed) === null;

  return (
    <form className="money-form" ref={form} onSubmit={submit} onKeyDown={ignoreHeldKey} noValidate aria-labelledby="money-form-title">
      <h2 id="money-form-title">{sending ? 'Send money' : 'Add money'}</h2>
      {sending && (
        <Field label="To" name="to" type="email" inputMode="email" autoComplete="off" ref={toInput} value={to}
          hint="Their email on Qirsh." error={errors.to} onValue={(v) => { setTo(v); edited(); }} />
      )}
      {sending && people.length > 0 && (
        <div className="people" role="group" aria-label="People you pay often">
          {people.map((email) => (
            <button key={email} type="button" aria-pressed={email === person}
              onClick={() => { setTo(email); edited(); amountInput.current?.focus(); }}>{breakable(email)}</button>
          ))}
        </div>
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
