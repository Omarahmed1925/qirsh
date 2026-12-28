import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { ApiError, api, type Jar } from '../api';
import { ignoreHeldKey } from '../keys';
import { amountProblem, formatAmount, parseAmount } from '../money';
import type { WalletState } from '../useWallet';
import { Cash, JarPicture } from './Cash';
import { QuickForm } from './QuickForm';
import { AlertIcon, Button, DoneIcon, Field, Heading } from './ui';
import { t } from '../i18n';

/** The largest goal, like the largest amount that moves at a time. */
const MOST = 100_000_000;

type Doing = 'in' | 'out' | 'goal' | 'close';

/** The field for a goal, in both forms. `read` gives undefined when it's wrong, and then the field says so. */
function useGoal(before: number | null) {
  const [text, setText] = useState(before ? formatAmount(before) : '');
  const [problem, setProblem] = useState<string | null>(null);
  const read = () => {
    const wrong = !text.trim() ? null : parseAmount(text)! > MOST ? t('A goal can be at most 1,000,000 EGP.') : amountProblem(text);
    setProblem(wrong);
    return wrong ? undefined : parseAmount(text);
  };
  const field = (
    <Field name="goal" label={t('Goal')} inputMode="decimal" suffix={t('EGP')} autoComplete="off" value={text} error={problem}
      hint={before ? t('Leave it empty to have no goal.') : t('Optional. How much do you want to save?')}
      onValue={(value) => { setText(value); setProblem(null); }} />
  );
  return { field, read };
}

/** How far a jar is. The bar fills up again only when the amount changes. */
function Goal({ balance, goal }: { balance: number; goal: number }) {
  const reached = balance >= goal;
  // Rounded down, so it says 100% only when it's true.
  const percent = Math.min(100, Math.floor((balance / goal) * 100));
  return (
    <div className="goal" data-reached={reached}>
      <div className="track" aria-hidden="true"><i style={{ inlineSize: `${percent}%` }} /></div>
      <p>{reached ? <><DoneIcon /> <span>{t('You reached your goal of {amount} EGP.', { amount: formatAmount(goal) })}</span></>
        : <span>{t('{percent}% of {goal} EGP. {left} EGP to go.', { percent, goal: formatAmount(goal), left: formatAmount(goal - balance) })}</span>}</p>
    </div>
  );
}

/** The savings jars: money that is put aside, shown as the notes and coins it would be. */
export function Jars({ state, message, say }: { state: WalletState; message: ReactNode; say: (text: string) => void }) {
  const { wallet, jars, failure } = state;
  const [starting, setStarting] = useState(false);
  const [doing, setDoing] = useState<{ id: number; what: Doing } | null>(null);
  /** The button of the form that was just closed takes the focus. */
  const back = useRef<string | null>(null);
  const page = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (!back.current) return;
    (page.current?.querySelector<HTMLElement>(`[data-opener="${back.current}"] button`) ?? page.current?.querySelector('h1'))?.focus();
    back.current = null;
  });

  const close = (opener: string) => {
    back.current = opener;
    setStarting(false);
    setDoing(null);
  };
  const frozen = wallet?.status === 'FROZEN';
  const total = jars.reduce((sum, jar) => sum + jar.balance, 0);

  return (
    <div className="titled jars" ref={page}>
      <Heading>{t('Savings jars')}</Heading>
      <p className="lede">
        {jars.length === 0 ? t('Put money aside for something. It leaves your balance, and you can take it back at any time.')
          : t("You put {amount} EGP aside. It isn't part of your balance.", { amount: formatAmount(total) })}
      </p>
      {message}
      {failure && (
        <div className="failed">
          <p className="banner danger" role="alert"><AlertIcon /> {wallet ? t('This may be out of date.') : t("Your jars didn't load.")} {failure}</p>
          <Button kind="secondary" onClick={() => void state.load()}>{t('Try again')}</Button>
        </div>
      )}
      {frozen && <p className="banner"><AlertIcon /> {t('Your wallet is frozen, so no money can go in or out.')}</p>}
      {!wallet && !failure && <div className="skeleton" role="status" aria-label={t('Loading your jars')}><i className="tall" /><i className="tall" /></div>}
      {wallet && (starting ? (
        <NewJar state={state} onCancel={() => close('start')} onDone={(jar) => {
          back.current = `in-${jar.id}`; // the next thing to do
          setStarting(false);
          say(t('Started {name}', { name: jar.name }));
        }} />
      ) : (
        <div className="row" data-opener="start">
          <Button kind={jars.length ? 'secondary' : 'primary'} disabled={frozen} onClick={() => { setDoing(null); setStarting(true); }}>{t('Start a jar')}</Button>
        </div>
      ))}
      {jars.length > 0 && (
        <ul className="jar-list">
          {jars.map((jar) => (
            <li key={jar.id}>
              <JarPicture amount={jar.balance} />
              <div className="jar-money">
                <h2><bdi>{jar.name}</bdi></h2>
                <p className="jar-amount">{formatAmount(jar.balance)} <small>{t('EGP')}</small></p>
                <Cash amount={jar.balance} />
                {jar.goal && <Goal balance={jar.balance} goal={jar.goal} />}
                {jar.balance === 0 && <p className="note">{t('Empty for now.')}</p>}
              </div>
              <div className="jar-actions">
                {doing?.id === jar.id
                  ? <JarForm jar={jar} what={doing.what} state={state} onCancel={() => close(`${doing.what}-${jar.id}`)}
                      onDone={(text, gone) => { close(gone ? 'start' : `${doing.what}-${jar.id}`); say(text); }} />
                  : (
                    <div className="row">
                      {([['in', t('Put money in')], ['out', t('Take money out')], ['goal', jar.goal ? t('Change goal') : t('Set a goal')], ['close', t('Close jar')]] as const)
                        .filter(([what]) => what !== 'out' || jar.balance > 0).map(([what, name]) => (
                          <span key={what} data-opener={`${what}-${jar.id}`}>
                            <Button kind={what === 'close' || what === 'goal' ? 'quiet' : 'secondary'} disabled={frozen}
                              onClick={() => { setStarting(false); setDoing({ id: jar.id, what }); }}>
                              {name}<span className="sr-only"> {what === 'in' || what === 'goal' ? t('to {name}', { name: jar.name }) : what === 'out' ? t('of {name}', { name: jar.name }) : jar.name}</span>
                            </Button>
                          </span>
                        ))}
                    </div>
                  )}
              </div>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

function NewJar({ state, onDone, onCancel }: { state: WalletState; onDone: (jar: Jar) => void; onCancel: () => void }) {
  const goal = useGoal(null);
  return (
    <QuickForm title={t('Start a jar')} fields={{ name: t('Name') }} submit={t('Start jar')} busyLabel={t('Starting')}
      errorsAt={{ JAR_EXISTS: 'name' }} onCheck={state.load} onCancel={onCancel}
      onSubmit={async ({ name }) => {
        const amount = goal.read();
        if (amount === undefined) return false;
        const jar = await api.createJar(name, amount);
        state.setJars([...state.jars, jar]);
        onDone(jar);
      }}>
      {goal.field}
    </QuickForm>
  );
}

function GoalForm({ jar, state, onDone, onCancel }: { jar: Jar; state: WalletState; onDone: (text: string) => void; onCancel: () => void }) {
  const goal = useGoal(jar.goal);
  return (
    <QuickForm title={jar.goal ? t('Change goal') : t('Set a goal')} fields={{}} submit={t('Save goal')} busyLabel={t('Saving')} onCancel={onCancel}
      onSubmit={async () => {
        const amount = goal.read();
        if (amount === undefined) return false;
        state.setJars(await api.setGoal(jar.id, amount));
        onDone(amount === null ? t('{name} has no goal now', { name: jar.name }) : t('The goal of {name} is {amount} EGP', { name: jar.name, amount: formatAmount(amount) }));
      }}>
      {goal.field}
    </QuickForm>
  );
}

function JarForm({ jar, what, state, onDone, onCancel }: {
  jar: Jar;
  what: Doing;
  state: WalletState;
  onDone: (message: string, gone: boolean) => void;
  onCancel: () => void;
}) {
  const balance = state.wallet?.balance ?? 0;
  if (what === 'close') return <CloseJar jar={jar} state={state} onDone={(text) => onDone(text, true)} onCancel={onCancel} />;
  if (what === 'goal') return <GoalForm jar={jar} state={state} onDone={(text) => onDone(text, false)} onCancel={onCancel} />;
  const putting = what === 'in';
  const most = putting ? balance : jar.balance;
  const have = putting ? t('You have {amount} EGP.', { amount: formatAmount(most) }) : t('This jar has {amount} EGP.', { amount: formatAmount(most) });
  return (
    <QuickForm title={putting ? t('Put money in') : t('Take money out')} fields={{ amount: t('Amount') }} most={{ amount: most, problem: t('{have} Enter that or less.', { have }) }}
      submit={putting ? t('Put in') : t('Take out')} busyLabel={t('Moving')}
      hint={(amount) => (amount === null ? have : t('The jar will have {amount} EGP.', { amount: formatAmount(jar.balance + (putting ? amount : -amount)) }))}
      errorsAt={{ INSUFFICIENT_BALANCE: 'amount', NOT_ENOUGH_IN_JAR: 'amount' }} onCheck={state.load} onCancel={onCancel}
      onSubmit={async ({ amount }) => {
        const answer = await (putting ? api.putIn(jar.id, amount) : api.takeOut(jar.id, amount));
        state.setJars(answer.jars);
        void state.load();
        const reached = putting && jar.goal && jar.balance < jar.goal && jar.balance + amount >= jar.goal;
        onDone(reached ? t('You reached your goal for {name}', { name: jar.name }) : putting ? t('Put {amount} EGP in {name}', { amount: formatAmount(amount), name: jar.name }) : t('Took {amount} EGP out of {name}', { amount: formatAmount(amount), name: jar.name }), false);
      }} />
  );
}

function CloseJar({ jar, state, onDone, onCancel }: { jar: Jar; state: WalletState; onDone: (text: string) => void; onCancel: () => void }) {
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState<string | null>(null);
  const question = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => question.current?.focus(), []);

  async function close() {
    if (busy) return;
    setBusy(true);
    setFailed(null);
    try {
      await api.closeJar(jar.id);
      state.setJars(state.jars.filter((j) => j.id !== jar.id));
      void state.load();
      onDone(jar.balance > 0 ? t('Closed {name}. {amount} EGP is back in your balance.', { name: jar.name, amount: formatAmount(jar.balance) }) : t('Closed {name}', { name: jar.name }));
    } catch (error) {
      const { code, message } = error as ApiError;
      setFailed(code === 'OFFLINE' ? t("We didn't hear back. Try again.") : message);
      setBusy(false);
    }
  }

  return (
    <div className="question" onKeyDown={ignoreHeldKey}>
      <p ref={question} tabIndex={-1}>
        {t('Close this jar?')}{jar.balance > 0 && ` ${t('{amount} EGP goes back to your balance.', { amount: formatAmount(jar.balance) })}`}
      </p>
      <div className="row">
        <Button busy={busy} busyLabel={t('Closing')} onClick={() => void close()}>{t('Close jar')}</Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>{t('Keep it')}</Button>
      </div>
      <div className="refusal" role="alert">{failed && <p className="note error"><AlertIcon /> {failed}</p>}</div>
    </div>
  );
}
