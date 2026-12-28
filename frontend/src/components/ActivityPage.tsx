import type { ReactNode } from 'react';
import type { WalletState } from '../useWallet';
import { Activity } from './Activity';
import { Spending } from './Spending';
import { Statement } from './Statement';
import { AlertIcon, Button, Heading } from './ui';

/** Everything that moved, and the monthly statements. */
export function ActivityPage({ state, message }: { state: WalletState; message: ReactNode }) {
  const { wallet, transfers, older, failure } = state;
  return (
    <>
    <div className="titled activity">
      <div className="activity-head">
        <Heading>Activity</Heading>
        {transfers.length > 0 && <Statement />}
      </div>
      {message}
      {failure && (
        <div className="failed">
          <p className="banner danger" role="alert"><AlertIcon /> {wallet ? 'This may be out of date.' : "Your activity didn't load."} {failure}</p>
          <Button kind="secondary" onClick={() => void state.load()}>Try again</Button>
        </div>
      )}
      {!wallet && !failure && (
        <div className="skeleton" role="status" aria-label="Loading your activity"><i /><i /><i /><i /></div>
      )}
      {transfers.length > 0 && <Activity transfers={transfers} dayLevel="h2" />}
      {wallet && transfers.length === 0 && <p className="empty">Nothing has moved yet. What you send, add and receive shows up here.</p>}
      {state.hasOlder && (
        <div className="older">
          {older === 'failed' && <p className="note error"><AlertIcon /> Older transfers didn't load.</p>}
          <Button kind="secondary" busy={older === 'loading'} busyLabel="Loading" onClick={() => { if (older !== 'loading') void state.loadOlder(); }}>
            {older === 'failed' ? 'Try again' : 'Show older'}
          </Button>
        </div>
      )}
    </div>
    {wallet && transfers.length > 0 && <Spending newest={transfers[0]!.id} />}
    </>
  );
}
