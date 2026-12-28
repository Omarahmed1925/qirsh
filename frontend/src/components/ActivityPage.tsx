import type { ReactNode } from 'react';
import type { WalletState } from '../useWallet';
import { Activity } from './Activity';
import { Spending } from './Spending';
import { Statement } from './Statement';
import { AlertIcon, Button, Heading } from './ui';
import { t } from '../i18n';

/** Everything that moved, and the monthly statements. */
export function ActivityPage({ state, message }: { state: WalletState; message: ReactNode }) {
  const { wallet, transfers, older, failure } = state;
  return (
    <>
    <div className="titled activity">
      <div className="activity-head">
        <Heading>{t('Activity')}</Heading>
        {transfers.length > 0 && <Statement />}
      </div>
      {message}
      {failure && (
        <div className="failed">
          <p className="banner danger" role="alert"><AlertIcon /> {wallet ? t('This may be out of date.') : t("Your activity didn't load.")} {failure}</p>
          <Button kind="secondary" onClick={() => void state.load()}>{t('Try again')}</Button>
        </div>
      )}
      {!wallet && !failure && (
        <div className="skeleton" role="status" aria-label={t('Loading your activity')}><i /><i /><i /><i /></div>
      )}
      {transfers.length > 0 && <Activity transfers={transfers} dayLevel="h2" />}
      {wallet && transfers.length === 0 && <p className="empty">{t('Nothing has moved yet. What you send, add and receive shows up here.')}</p>}
      {state.hasOlder && (
        <div className="older">
          {older === 'failed' && <p className="note error"><AlertIcon /> {t("Older transfers didn't load.")}</p>}
          <Button kind="secondary" busy={older === 'loading'} busyLabel={t('Loading')} onClick={() => { if (older !== 'loading') void state.loadOlder(); }}>
            {older === 'failed' ? t('Try again') : t('Show older')}
          </Button>
        </div>
      )}
    </div>
    {wallet && transfers.length > 0 && <Spending newest={transfers[0]!.id} />}
    </>
  );
}
