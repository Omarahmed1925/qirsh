import { useRef, useState } from 'react';
import { ApiError, api, type PlannedPayment, type Repeats } from '../api';
import { dayName, plusDays, plusYear, todayInCairo, weekday } from '../days';
import { formatAmount } from '../money';
import type { WalletState } from '../useWallet';
import { QuickForm } from './QuickForm';
import { AlertIcon, Button, Field, breakable } from './ui';

const paymentOf = (p: PlannedPayment) => `${formatAmount(p.amount)} EGP to ${p.counterparty}`;
const OFTEN: Record<Repeats, string> = { ONCE: 'Once', WEEKLY: 'Every week', MONTHLY: 'Every month' };

/** How often a payment that starts on this day is made. */
function howOften(repeats: Repeats, day: string): string {
  const date = Number(day.slice(8));
  switch (repeats) {
    case 'ONCE': return `Paid once, on ${dayName(day)}.`;
    case 'WEEKLY': return `Paid every ${weekday(day)}, from ${dayName(day)}.`;
    case 'MONTHLY': return `Paid every month, from ${dayName(day)}.${date > 28 ? ` In a month without a ${date}${date === 31 ? 'st' : 'th'}, on its last day.` : ''}`;
  }
}

/** Plans a payment for a later day. */
export function PlanForm({ state, onPlanned, onCancel }: {
  state: WalletState;
  onPlanned: (message: string) => void;
  onCancel: () => void;
}) {
  const [tomorrow] = useState(() => plusDays(todayInCairo(), 1));
  const latest = plusYear(plusDays(tomorrow, -1));
  const [repeats, setRepeats] = useState<Repeats>('MONTHLY');
  const [day, setDay] = useState(tomorrow);
  const [problem, setProblem] = useState<string | null>(null);
  const field = useRef<HTMLInputElement>(null);
  const possible = day >= tomorrow && day <= latest;

  return (
    <QuickForm title="Plan a payment" fields={{ email: 'To', amount: 'Amount', note: 'Note' }} people={state.people} submit="Plan" busyLabel="Planning"
      emailMissing="Enter the email of the person you're paying." errorsAt={{ RECIPIENT_NOT_FOUND: 'email', SAME_WALLET: 'email' }}
      onCheck={state.load} onCancel={onCancel} onSubmit={async ({ email, amount, note }) => {
        if (!possible) {
          setProblem(day ? 'Choose a day from tomorrow to a year from now.' : 'Choose a day.');
          field.current?.focus();
          return false;
        }
        const plan = await api.plan(email, amount, note, repeats, day);
        state.setPlanned([...state.planned.filter((p) => p.id !== plan.id), plan].sort((a, b) => a.nextOn.localeCompare(b.nextOn) || a.id - b.id));
        onPlanned(`Planned ${paymentOf(plan)}`);
      }}>
      <fieldset className="choice">
        <legend>How often</legend>
        {(Object.keys(OFTEN) as Repeats[]).map((how) => (
          <label key={how}><input type="radio" name="repeats" checked={repeats === how} onChange={() => setRepeats(how)} /><span>{OFTEN[how]}</span></label>
        ))}
      </fieldset>
      <Field label={repeats === 'ONCE' ? 'Day' : 'First day'} name="day" type="date" min={tomorrow} max={latest} ref={field} value={day} error={problem}
        hint={possible ? howOften(repeats, day) : 'From tomorrow to a year from now.'} onValue={(v) => { setDay(v); setProblem(null); }} />
    </QuickForm>
  );
}

/** What is planned, the next one first. Hidden when nothing is. */
export function PlannedPayments({ state, onStopped }: { state: WalletState; onStopped: (message: string, last: boolean) => void }) {
  const { planned } = state;
  const [stopping, setStopping] = useState<number | null>(null);
  const [failed, setFailed] = useState<{ id: number; why: string } | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  if (planned.length === 0) return null;

  async function stop(p: PlannedPayment) {
    if (stopping !== null) return;
    setStopping(p.id);
    setFailed(null);
    try {
      await api.stopPlanned(p.id);
      title.current?.focus(); // the button is about to go
      onStopped(`Stopped. ${paymentOf(p)} won't be sent.`, planned.length === 1);
      state.setPlanned(planned.filter((other) => other.id !== p.id));
    } catch (error) {
      const { code, message } = error as ApiError;
      setFailed({ id: p.id, why: code === 'OFFLINE' ? "We didn't hear back. Try again." : message });
    }
    setStopping(null);
  }

  return (
    <section className="held planned" aria-labelledby="planned-title">
      <h2 id="planned-title" ref={title} tabIndex={-1}>Planned payments</h2>
      <ul>
        {planned.map((p) => (
          <li key={p.id}>
            <span className="who">{breakable(`To ${p.counterparty}`)}</span>
            <span className="amount">{formatAmount(p.amount)}</span>
            {p.note && <span className="message"><bdi>{p.note}</bdi></span>}
            <span className="status">{p.repeats === 'ONCE' ? dayName(p.nextOn) : `${OFTEN[p.repeats]}, next on ${dayName(p.nextOn)}`}</span>
            {p.lastMissedOn && <p className="note error"><AlertIcon /> Not sent on {dayName(p.lastMissedOn)}. We emailed you why.</p>}
            <Button kind="quiet" busy={stopping === p.id} busyLabel="Stopping" onClick={() => void stop(p)}>
              Stop<span className="sr-only"> {paymentOf(p)}</span>
            </Button>
            <div className="refusal" role="alert">
              {failed?.id === p.id && <p className="note error"><AlertIcon /> {failed.why}</p>}
            </div>
          </li>
        ))}
      </ul>
    </section>
  );
}
