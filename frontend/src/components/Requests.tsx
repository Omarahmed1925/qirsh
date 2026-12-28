import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { ApiError, api, type MoneyRequest } from '../api';
import { ignoreHeldKey } from '../keys';
import { formatAmount } from '../money';
import type { Outcome, WalletState } from '../useWallet';
import { shownTime } from './AdminTransfers';
import { QuickForm } from './QuickForm';
import { SplitForm } from './SplitForm';
import { AlertIcon, Button, Heading, breakable } from './ui';

const egp = (r: MoneyRequest) => `${formatAmount(r.amount)} EGP`;

export const requestState = (r: MoneyRequest, toPay: boolean) => ({
  PENDING: toPay ? 'Waiting for you' : 'Waiting for them',
  CHECKING: 'Paid, waiting for a check',
  PAID: 'Paid',
  DECLINED: toPay ? 'You declined' : 'They declined',
  CANCELLED: toPay ? 'They took it back' : 'You took it back',
  EXPIRED: 'Ended after 30 days',
})[r.status];

type Action = 'pay' | 'decline' | 'cancel';

/** What others ask you for, and what you ask of others. */
export function Requests({ you, state, message, say, onOutcome }: {
  /** The email of this wallet's owner. */
  you: string;
  state: WalletState;
  message: ReactNode;
  say: (text: string) => void;
  /** A request was paid, as any other payment. */
  onOutcome: (outcome: Outcome) => void;
}) {
  const { wallet, requests, people, failure } = state;
  const [asking, setAsking] = useState<'one' | 'split' | null>(null);
  const opener = useRef<HTMLDivElement>(null);
  const wasAsking = useRef<typeof asking>(null);
  useLayoutEffect(() => {
    if (wasAsking.current && !asking) opener.current?.querySelectorAll('button')[wasAsking.current === 'one' ? 0 : 1]?.focus();
    wasAsking.current = asking;
  }, [asking]);
  const frozen = wallet?.status === 'FROZEN';
  /** The new ones first. One that was open already is in the list once. */
  const addAsked = (added: MoneyRequest[]) => state.setRequests({
    ...requests, asked: [...added, ...requests.asked.filter((r) => !added.some((a) => a.id === r.id))],
  });

  return (
    <div className="titled requests">
      <Heading>Requests</Heading>
      <p className="lede">Ask someone for money. They get an email, and nothing moves until they pay.</p>
      {message}
      {failure && (
        <div className="failed">
          <p className="banner danger" role="alert"><AlertIcon /> {wallet ? 'This may be out of date.' : "Your requests didn't load."} {failure}</p>
          <Button kind="secondary" onClick={() => void state.load()}>Try again</Button>
        </div>
      )}
      {frozen && <p className="banner"><AlertIcon /> Your wallet is frozen, so you can't ask or pay.</p>}
      {!wallet && !failure && <div className="skeleton" role="status" aria-label="Loading your requests"><i /><i /><i /></div>}
      {wallet && (asking === 'split' ? (
        <SplitForm you={you} people={people} onCheck={state.load} onCancel={() => setAsking(null)} onSplit={(asked, share) => {
          addAsked(asked);
          setAsking(null);
          say(`Asked ${asked.length === 1 ? asked[0]!.counterparty : `${asked.length} people`} for ${formatAmount(share)} EGP${asked.length === 1 ? '' : ' each'}`);
        }} />
      ) : asking ? (
        <QuickForm title="Ask for money" fields={{ email: 'From', amount: 'Amount', note: 'Note' }} people={people} submit="Ask for" busyLabel="Asking"
          errorsAt={{ RECIPIENT_NOT_FOUND: 'email', SAME_WALLET: 'email', TOO_MANY_OPEN: 'email' }} onCheck={state.load} onCancel={() => setAsking(null)}
          onSubmit={async ({ email, amount, note }) => {
            const request = await api.ask(email, amount, note);
            addAsked([request]);
            setAsking(null);
            say(`Asked ${request.counterparty} for ${egp(request)}`);
          }} />
      ) : (
        <div className="row" ref={opener}>
          <Button kind={requests.toPay.some((r) => r.status === 'PENDING') ? 'secondary' : 'primary'} disabled={frozen} onClick={() => setAsking('one')}>Ask for money</Button>
          <Button kind="secondary" disabled={frozen} onClick={() => setAsking('split')}>Split a bill</Button>
        </div>
      ))}
      {wallet && ([['To pay', true, requests.toPay, 'Nobody asks you for money.'], ['You asked for', false, requests.asked, "You haven't asked for any."]] as const)
        .map(([title, toPay, list, none]) => (
          <section key={title} className="held" aria-label={title}>
            <h2 tabIndex={-1}>{title}</h2>
            {list.length === 0 ? <p className="empty">{none}</p> : (
              <ul>
                {list.map((r) => <Row key={r.id} request={r} toPay={toPay} frozen={frozen} state={state} say={say} onOutcome={onOutcome} />)}
              </ul>
            )}
          </section>
        ))}
    </div>
  );
}

const WORDS: Record<Action, { name: string; busy: string; keep: string; question: (r: MoneyRequest) => string }> = {
  pay: { name: 'Pay', busy: 'Paying', keep: 'Not now', question: (r) => `Send ${egp(r)} to ${r.counterparty}? Only pay people you know.` },
  decline: { name: 'Decline', busy: 'Declining', keep: 'Keep it', question: (r) => `Decline this request? ${r.counterparty} will see it.` },
  cancel: { name: 'Take back', busy: 'Taking it back', keep: 'Keep it', question: (r) => `Take back this request to ${r.counterparty}?` },
};

function Row({ request: r, toPay, frozen, state, say, onOutcome }: {
  request: MoneyRequest;
  toPay: boolean;
  frozen: boolean;
  state: WalletState;
  say: (text: string) => void;
  onOutcome: (outcome: Outcome) => void;
}) {
  const [asking, setAsking] = useState<Action | null>(null);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState<string | null>(null);
  const question = useRef<HTMLParagraphElement>(null);
  const row = useRef<HTMLLIElement>(null);
  const wasAsking = useRef<Action | null>(null);
  // On the question and not on its button, so one long press never pays.
  useLayoutEffect(() => {
    if (asking) question.current?.focus();
    else if (wasAsking.current) (row.current?.querySelector<HTMLElement>(`[data-action=${wasAsking.current}] button`) ?? row.current)?.focus();
    wasAsking.current = asking;
  }, [asking]);

  async function act(action: Action) {
    if (busy) return;
    setBusy(true);
    setFailed(null);
    try {
      if (action === 'pay') {
        const outcome = state.settle(await api.payRequest(r.id));
        state.setRequest({ ...r, status: 'held' in outcome ? 'CHECKING' : 'PAID' });
        onOutcome(outcome);
      } else {
        state.setRequest(await (action === 'decline' ? api.declineRequest(r.id) : api.cancelRequest(r.id)));
        say(action === 'decline' ? `Declined. Nothing was sent to ${r.counterparty}.` : 'Taken back');
      }
      setAsking(null);
    } catch (error) {
      const { code, message } = error as ApiError;
      setFailed(code === 'OFFLINE' ? `We didn't hear back. Try again${action === 'pay' ? ": it can't be paid twice" : ''}.` : message);
      if (code === 'REQUEST_ENDED' || code === 'BEING_CHECKED' || code === 'WALLET_FROZEN') void state.load();
    }
    setBusy(false);
  }

  const open = r.status === 'PENDING';
  return (
    <li ref={row} tabIndex={-1}>
      <span className="who">{breakable(r.counterparty)}</span>
      <span className="amount">{formatAmount(r.amount)}</span>
      {r.note && <span className="message"><bdi>{r.note}</bdi></span>}
      <span className="status">{requestState(r, toPay)}</span>
      <time dateTime={r.createdAt}>{shownTime(r.createdAt)}</time>
      {asking ? (
        <div className="question" onKeyDown={ignoreHeldKey}>
          <p ref={question} tabIndex={-1}>{breakable(WORDS[asking].question(r))}</p>
          <div className="row">
            <Button busy={busy} busyLabel={WORDS[asking].busy} onClick={() => void act(asking)}>
              {asking === 'pay' ? `Pay ${egp(r)}` : `${WORDS[asking].name}${asking === 'decline' ? ' request' : ''}`}
            </Button>
            <Button kind="secondary" disabled={busy} onClick={() => { setFailed(null); setAsking(null); }}>{WORDS[asking].keep}</Button>
          </div>
          <div className="refusal" role="alert">{failed && <p className="note error"><AlertIcon /> {failed}</p>}</div>
        </div>
      ) : open && (
        <div className="row choices">
          {(toPay ? ['pay', 'decline'] as const : ['cancel'] as const).map((action) => (
            <span key={action} data-action={action}>
              <Button kind={action === 'pay' ? 'primary' : 'quiet'} disabled={action === 'pay' && frozen} onClick={() => setAsking(action)}>
                {WORDS[action].name}<span className="sr-only"> {egp(r)}, {r.counterparty}</span>
              </Button>
            </span>
          ))}
        </div>
      )}
    </li>
  );
}
