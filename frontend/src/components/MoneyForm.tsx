import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { ApiError, KEY_REUSED, api, isUnconfirmed, type Transfer } from '../api';
import { amountProblem, formatAmount, parseAmount } from '../money';
import { AlertIcon, Button, Field } from './ui';

interface Errors { to?: string; amount?: string; form?: string }

const ABOUT_THE_RECIPIENT = ['RECIPIENT_NOT_FOUND', 'SAME_WALLET', 'RECIPIENT_UNAVAILABLE'];

export function MoneyForm({ kind, balance, onDone, onCheckActivity, onCancel }: {
  kind: 'send' | 'top-up';
  balance: number;
  onDone: (transfer: Transfer) => void;
  /** Loads the activity again, before the person is told to check it. */
  onCheckActivity: () => Promise<void>;
  onCancel: () => void;
}) {
  const sending = kind === 'send';
  const [to, setTo] = useState('');
  const [amount, setAmount] = useState('');
  /** What the server said about the last try, until something is typed. */
  const [answer, setAnswer] = useState<Errors | null>(null);
  const [checked, setChecked] = useState(false);
  /** The payment last found to be unconfirmed. It counts only while it's still the one in the form. */
  const [repeat, setRepeat] = useState<{ person: string; value: number } | null>(null);
  const [busy, setBusy] = useState(false);
  const toInput = useRef<HTMLInputElement>(null);
  const amountInput = useRef<HTMLInputElement>(null);
  /** Counts changes to the text, so a submit can tell that the form is no longer the one that was submitted. */
  const edits = useRef(0);

  const person = to.trim().toLowerCase();
  const value = parseAmount(amount);
  const aboveBalance = sending && value !== null && value > balance;
  const unconfirmed = repeat?.person === person && repeat.value === value;

  useEffect(() => (sending ? toInput : amountInput).current?.focus(), [sending]);
  // Closing the form counts too: the next login's wallet must not pay for this one.
  useEffect(() => () => { edits.current++; }, []);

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
    return { ...(toError && { to: toError }), ...(amountError && { amount: amountError }) };
  };
  const errors = busy ? {} : answer ?? (checked ? check(unconfirmed) : {});

  const focusOn = (found: Errors) => {
    if (found.to) toInput.current?.focus();
    else if (found.amount) amountInput.current?.focus();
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
    setBusy(true);
    const edit = edits.current;
    // Looked up again, because another tab may have confirmed it since.
    const isRepeat = aboveBalance && await isUnconfirmed(person, value);
    // Never pay for text that is no longer in the form.
    if (edits.current !== edit) return setBusy(false);
    setRepeat(isRepeat ? { person, value } : null);
    const found = check(isRepeat);
    if (Object.keys(found).length) {
      setBusy(false);
      return focusOn(found);
    }

    try {
      onDone(await (sending ? api.send(person, value!) : api.topUp(value!)));
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      if (code === KEY_REUSED) {
        setRepeat(null);
        // Still busy, so nobody can try again while they look at an old list.
        await onCheckActivity();
      }
      setBusy(false);
      if (code === 'OFFLINE') {
        show({ form: `We didn't hear back. Try again: even if it went through, it won't be ${sending ? 'sent' : 'added'} twice.` });
      } else if (ABOUT_THE_RECIPIENT.includes(code)) show({ to: message });
      else if (code === 'INSUFFICIENT_BALANCE') show({ amount: message });
      else if (fields?.toEmail || fields?.amount) show({ to: fields.toEmail, amount: fields.amount });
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
    <form className="money-form" onSubmit={submit} onKeyDown={ignoreHeldKey} noValidate aria-labelledby="money-form-title">
      <h2 id="money-form-title">{sending ? 'Send money' : 'Add money'}</h2>
      {sending && (
        <Field label="To" name="to" type="email" inputMode="email" autoComplete="off" ref={toInput} value={to}
          hint="Their email on Qirsh." error={errors.to} onValue={(v) => { setTo(v); edited(); }} />
      )}
      <Field label="Amount" name="amount" inputMode="decimal" autoComplete="off" suffix="EGP" ref={amountInput}
        value={amount} error={errors.amount}
        hint={usable && !aboveBalance ? `You'll have ${formatAmount(sending ? balance - value : balance + value)} EGP.`
          : sending ? `You have ${formatAmount(balance)} EGP.` : 'This is play money. Nothing is charged.'}
        onValue={(v) => { setAmount(v); edited(); }} />
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy} busyLabel={sending ? 'Sending' : 'Adding'}>
          {sending ? 'Send' : 'Add'}{usable ? ` ${formatAmount(value)} EGP` : ' money'}
        </Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>Cancel</Button>
      </div>
    </form>
  );
}
