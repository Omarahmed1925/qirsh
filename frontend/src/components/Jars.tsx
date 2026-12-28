import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { ApiError, api, type Jar } from '../api';
import { ignoreHeldKey } from '../keys';
import { formatAmount } from '../money';
import type { WalletState } from '../useWallet';
import { Cash, JarPicture } from './Cash';
import { QuickForm } from './QuickForm';
import { AlertIcon, Button, Heading } from './ui';

type Doing = 'in' | 'out' | 'close';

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
      <Heading>Savings jars</Heading>
      <p className="lede">
        {jars.length === 0 ? 'Put money aside for something. It leaves your balance, and you can take it back at any time.'
          : `You put ${formatAmount(total)} EGP aside. It isn't part of your balance.`}
      </p>
      {message}
      {failure && (
        <div className="failed">
          <p className="banner danger" role="alert"><AlertIcon /> {wallet ? 'This may be out of date.' : "Your jars didn't load."} {failure}</p>
          <Button kind="secondary" onClick={() => void state.load()}>Try again</Button>
        </div>
      )}
      {frozen && <p className="banner"><AlertIcon /> Your wallet is frozen, so no money can go in or out.</p>}
      {!wallet && !failure && <div className="skeleton" role="status" aria-label="Loading your jars"><i className="tall" /><i className="tall" /></div>}
      {wallet && (starting ? (
        <QuickForm title="Start a jar" fields={{ name: 'Name' }} submit="Start jar" busyLabel="Starting"
          errorsAt={{ JAR_EXISTS: 'name' }} onCheck={state.load} onCancel={() => close('start')}
          onSubmit={async ({ name }) => {
            const jar = await api.createJar(name);
            state.setJars([...jars, jar]);
            back.current = `in-${jar.id}`; // the next thing to do
            setStarting(false);
            say(`Started ${jar.name}`);
          }} />
      ) : (
        <div className="row" data-opener="start">
          <Button kind={jars.length ? 'secondary' : 'primary'} disabled={frozen} onClick={() => { setDoing(null); setStarting(true); }}>Start a jar</Button>
        </div>
      ))}
      {jars.length > 0 && (
        <ul className="jar-list">
          {jars.map((jar) => (
            <li key={jar.id}>
              <JarPicture amount={jar.balance} />
              <div className="jar-money">
                <h2><bdi>{jar.name}</bdi></h2>
                <p className="jar-amount">{formatAmount(jar.balance)} <small>EGP</small></p>
                <Cash amount={jar.balance} />
                {jar.balance === 0 && <p className="note">Empty for now.</p>}
              </div>
              <div className="jar-actions">
                {doing?.id === jar.id
                  ? <JarForm jar={jar} what={doing.what} state={state} onCancel={() => close(`${doing.what}-${jar.id}`)}
                      onDone={(text, gone) => { close(gone ? 'start' : `${doing.what}-${jar.id}`); say(text); }} />
                  : (
                    <div className="row">
                      {([['in', 'Put money in'], ['out', 'Take money out'], ['close', 'Close jar']] as const)
                        .filter(([what]) => what !== 'out' || jar.balance > 0).map(([what, name]) => (
                          <span key={what} data-opener={`${what}-${jar.id}`}>
                            <Button kind={what === 'close' ? 'quiet' : 'secondary'} disabled={frozen}
                              onClick={() => { setStarting(false); setDoing({ id: jar.id, what }); }}>
                              {name}<span className="sr-only"> {what === 'in' ? 'to ' : what === 'out' ? 'of ' : ''}{jar.name}</span>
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

function JarForm({ jar, what, state, onDone, onCancel }: {
  jar: Jar;
  what: Doing;
  state: WalletState;
  onDone: (message: string, gone: boolean) => void;
  onCancel: () => void;
}) {
  const balance = state.wallet?.balance ?? 0;
  if (what === 'close') return <CloseJar jar={jar} state={state} onDone={(text) => onDone(text, true)} onCancel={onCancel} />;
  const putting = what === 'in';
  const most = putting ? balance : jar.balance;
  const have = `${putting ? 'You have' : 'This jar has'} ${formatAmount(most)} EGP.`;
  return (
    <QuickForm title={putting ? 'Put money in' : 'Take money out'} fields={{ amount: 'Amount' }} most={{ amount: most, problem: `${have} Enter that or less.` }}
      submit={putting ? 'Put in' : 'Take out'} busyLabel="Moving"
      hint={(amount) => (amount === null ? have : `The jar will have ${formatAmount(jar.balance + (putting ? amount : -amount))} EGP.`)}
      errorsAt={{ INSUFFICIENT_BALANCE: 'amount', NOT_ENOUGH_IN_JAR: 'amount' }} onCheck={state.load} onCancel={onCancel}
      onSubmit={async ({ amount }) => {
        const answer = await (putting ? api.putIn(jar.id, amount) : api.takeOut(jar.id, amount));
        state.setJars(answer.jars);
        void state.load();
        onDone(putting ? `Put ${formatAmount(amount)} EGP in ${jar.name}` : `Took ${formatAmount(amount)} EGP out of ${jar.name}`, false);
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
      onDone(jar.balance > 0 ? `Closed ${jar.name}. ${formatAmount(jar.balance)} EGP is back in your balance.` : `Closed ${jar.name}`);
    } catch (error) {
      const { code, message } = error as ApiError;
      setFailed(code === 'OFFLINE' ? "We didn't hear back. Try again." : message);
      setBusy(false);
    }
  }

  return (
    <div className="question" onKeyDown={ignoreHeldKey}>
      <p ref={question} tabIndex={-1}>
        Close this jar?{jar.balance > 0 && ` ${formatAmount(jar.balance)} EGP goes back to your balance.`}
      </p>
      <div className="row">
        <Button busy={busy} busyLabel="Closing" onClick={() => void close()}>Close jar</Button>
        <Button kind="secondary" disabled={busy} onClick={onCancel}>Keep it</Button>
      </div>
      <div className="refusal" role="alert">{failed && <p className="note error"><AlertIcon /> {failed}</p>}</div>
    </div>
  );
}
