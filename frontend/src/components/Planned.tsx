import { useRef, useState } from 'react';
import { ApiError, api, type PlannedPayment, type Repeats } from '../api';
import { dayName, plusDays, plusYear, todayInCairo, weekday } from '../days';
import { formatAmount } from '../money';
import type { WalletState } from '../useWallet';
import { Face } from './Face';
import { QuickForm } from './QuickForm';
import { AlertIcon, Button, Field, breakable } from './ui';
import { isArabic, t } from '../i18n';

const paymentOf = (p: PlannedPayment) => t('{amount} EGP to {counterparty}', { amount: formatAmount(p.amount), counterparty: p.counterparty });
const OFTEN: Record<Repeats, string> = { ONCE: t('Once'), WEEKLY: t('Every week'), MONTHLY: t('Every month') };

/** How often a payment that starts on this day is made. */
function howOften(repeats: Repeats, day: string): string {
  const date = Number(day.slice(8));
  switch (repeats) {
    case 'ONCE': return t('Paid once, on {dayName}.', { dayName: dayName(day) });
    case 'WEEKLY': return t('Paid every {weekday}, from {dayName}.', { weekday: weekday(day), dayName: dayName(day) });
    case 'MONTHLY': return t('Paid every month, from {dayName}.', { dayName: dayName(day) })
      + (date > 28 ? ` ${t('In a month without a {date}, on its last day.', { date: isArabic ? date : `${date}${date === 31 ? 'st' : 'th'}` })}` : '');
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
    <QuickForm title={t('Plan a payment')} fields={{ email: t('To'), amount: t('Amount'), note: t('Note') }} people={state.people} submit={t('Plan')} busyLabel={t('Planning')}
      emailMissing={t("Enter the email of the person you're paying.")} errorsAt={{ RECIPIENT_NOT_FOUND: 'email', SAME_WALLET: 'email' }}
      onCheck={state.load} onCancel={onCancel} onSubmit={async ({ email, amount, note }) => {
        if (!possible) {
          setProblem(day ? t('Choose a day from tomorrow to a year from now.') : t('Choose a day.'));
          field.current?.focus();
          return false;
        }
        const plan = await api.plan(email, amount, note, repeats, day);
        state.setPlanned([...state.planned.filter((p) => p.id !== plan.id), plan].sort((a, b) => a.nextOn.localeCompare(b.nextOn) || a.id - b.id));
        onPlanned(t('Planned {payment}', { payment: paymentOf(plan) }));
      }}>
      <fieldset className="choice">
        <legend>{t('How often')}</legend>
        {(Object.keys(OFTEN) as Repeats[]).map((how) => (
          <label key={how}><input type="radio" name="repeats" checked={repeats === how} onChange={() => setRepeats(how)} /><span>{OFTEN[how]}</span></label>
        ))}
      </fieldset>
      <Field label={repeats === 'ONCE' ? t('Day') : t('First day')} name="day" type="date" min={tomorrow} max={latest} ref={field} value={day} error={problem}
        hint={possible ? howOften(repeats, day) : t('From tomorrow to a year from now.')} onValue={(v) => { setDay(v); setProblem(null); }} />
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
      onStopped(t("Stopped. {payment} won't be sent.", { payment: paymentOf(p) }), planned.length === 1);
      state.setPlanned(planned.filter((other) => other.id !== p.id));
    } catch (error) {
      const { code, message } = error as ApiError;
      setFailed({ id: p.id, why: code === 'OFFLINE' ? t("We didn't hear back. Try again.") : message });
    }
    setStopping(null);
  }

  return (
    <section className="held planned" aria-labelledby="planned-title">
      <h2 id="planned-title" ref={title} tabIndex={-1}>{t('Planned payments')}</h2>
      <ul>
        {planned.map((p) => (
          <li key={p.id}>
            <Face email={p.counterparty} />
            <span className="who">{breakable(t('To {counterparty}', { counterparty: p.counterparty }))}</span>
            <span className="amount">{formatAmount(p.amount)}</span>
            {p.note && <span className="message"><bdi>{p.note}</bdi></span>}
            <span className="status">{p.repeats === 'ONCE' ? dayName(p.nextOn) : t('{often}, next on {dayName}', { often: OFTEN[p.repeats], dayName: dayName(p.nextOn) })}</span>
            {p.lastMissedOn && <p className="note error"><AlertIcon /> {t('Not sent on {day}. We emailed you why.', { day: dayName(p.lastMissedOn) })}</p>}
            <Button kind="quiet" busy={stopping === p.id} busyLabel={t('Stopping')} onClick={() => void stop(p)}>
              {t('Stop')}<span className="sr-only"> {paymentOf(p)}</span>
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
