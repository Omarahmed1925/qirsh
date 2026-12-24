import { useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, api, type Transfer } from '../api';
import { amountProblem, formatAmount, parseAmount } from '../money';
import { AlertIcon, Button, Field } from './ui';

const ABOUT_THE_RECIPIENT = ['RECIPIENT_NOT_FOUND', 'SAME_WALLET', 'RECIPIENT_UNAVAILABLE'];

export function MoneyForm({ kind, balance, onDone, onCancel }: {
  kind: 'send' | 'top-up';
  balance: number;
  onDone: (transfer: Transfer) => void;
  onCancel: () => void;
}) {
  const sending = kind === 'send';
  const [to, setTo] = useState('');
  const [amount, setAmount] = useState('');
  const [errors, setErrors] = useState<{ to?: string; amount?: string; form?: string }>({});
  const [checked, setChecked] = useState(false);
  const [busy, setBusy] = useState(false);
  const toInput = useRef<HTMLInputElement>(null);
  const amountInput = useRef<HTMLInputElement>(null);
  // One key per payment, kept for retries. If an answer got lost on the way, trying again can't pay twice.
  const attempt = useRef<{ to: string; amount: number; key: string } | null>(null);

  useEffect(() => (sending ? toInput : amountInput).current?.focus(), [sending]);

  const check = (person: string, text: string) => {
    const amountError = amountProblem(text, sending ? balance : undefined);
    const toError = !sending ? null : !person.trim() ? "Enter the email of the person you're paying."
      : /^\S+@\S+\.\S+$/.test(person.trim()) ? null : "This doesn't look like an email address.";
    return { ...(toError && { to: toError }), ...(amountError && { amount: amountError }) };
  };

  const show = (found: typeof errors) => {
    setErrors(found);
    if (found.to) toInput.current?.focus();
    else if (found.amount) amountInput.current?.focus();
  };

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setChecked(true);
    const found = check(to, amount);
    if (Object.keys(found).length) return show(found);

    const payment = { to: to.trim().toLowerCase(), amount: parseAmount(amount)! };
    const last = attempt.current;
    const key = last?.to === payment.to && last.amount === payment.amount ? last.key : crypto.randomUUID();
    attempt.current = { ...payment, key };

    setBusy(true);
    setErrors({});
    try {
      onDone(await (sending ? api.send(payment.to, payment.amount, key) : api.topUp(payment.amount, key)));
    } catch (error) {
      const { code, message, fields } = error as ApiError;
      setBusy(false);
      if (code === 'OFFLINE') {
        show({ form: `We didn't hear back. Try again: even if it went through, it won't be ${sending ? 'sent' : 'added'} twice.` });
      } else if (ABOUT_THE_RECIPIENT.includes(code)) show({ to: message });
      else if (code === 'INSUFFICIENT_BALANCE') show({ amount: message });
      else if (fields?.toEmail || fields?.amount) show({ to: fields.toEmail, amount: fields.amount });
      else show({ form: message });
    }
  }

  const change = (person: string, text: string) => { if (checked) setErrors(check(person, text)); };
  const value = parseAmount(amount);
  const usable = value !== null && amountProblem(amount, sending ? balance : undefined) === null;

  return (
    <form className="money-form" onSubmit={submit} noValidate aria-labelledby="money-form-title">
      <h2 id="money-form-title">{sending ? 'Send money' : 'Add money'}</h2>
      {sending && (
        <Field label="To" name="to" type="email" inputMode="email" autoComplete="off" ref={toInput} value={to}
          hint="Their email on Qirsh." error={errors.to} onValue={(v) => { setTo(v); change(v, amount); }} />
      )}
      <Field label="Amount" name="amount" inputMode="decimal" autoComplete="off" suffix="EGP" ref={amountInput}
        value={amount} error={errors.amount}
        hint={usable ? `You'll have ${formatAmount(sending ? balance - value : balance + value)} EGP.`
          : sending ? `You have ${formatAmount(balance)} EGP.` : 'This is play money. Nothing is charged.'}
        onValue={(v) => { setAmount(v); change(to, v); }} />
      <div role="alert">{errors.form && <p className="banner danger"><AlertIcon /> {errors.form}</p>}</div>
      <div className="row">
        <Button type="submit" busy={busy} busyLabel={sending ? 'Sending' : 'Adding'}>
          {sending ? 'Send' : 'Add'}{usable ? ` ${formatAmount(value)} EGP` : ' money'}
        </Button>
        <Button kind="secondary" onClick={onCancel}>Cancel</Button>
      </div>
    </form>
  );
}
