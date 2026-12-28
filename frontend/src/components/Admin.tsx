import type { ReactNode } from 'react';
import { AdminHeldTransfers } from './AdminHeldTransfers';
import { AdminTransfers } from './AdminTransfers';
import { AdminWallets } from './AdminWallets';
import { Heading } from './ui';
import { t } from '../i18n';

/** The admin page. Each feature adds one section here and brings its own component. */
export function Admin({ message, onDone, onFailed }: {
  /** A message that stays. It sits above the sections, so it covers none. */
  message: ReactNode;
  /** Something was done. Says what, in a toast. */
  onDone: (message: string) => void;
  /** Something wasn't done, and the place on the page that would say why is gone. Says it in a message that stays. */
  onFailed: (message: string) => void;
}) {
  return (
    <div className="titled admin">
      <Heading>{t('Admin')}</Heading>
      {message}
      <AdminHeldTransfers onDone={onDone} onFailed={onFailed} />
      <AdminWallets onDone={onDone} onFailed={onFailed} />
      <AdminTransfers onDone={onDone} onFailed={onFailed} />
    </div>
  );
}
