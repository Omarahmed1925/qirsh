import type { ReactNode } from 'react';
import type { News, NewsList } from '../api';
import { formatAmount } from '../money';
import { byDay, time } from './Activity';
import { Face } from './Face';
import { BellIcon, breakable, Heading } from './ui';
import { t } from '../i18n';

/** What happened, in one sentence. */
export function tell({ kind, counterparty, amount }: News): string {
  const values = { email: counterparty ?? '', amount: formatAmount(amount ?? 0) };
  switch (kind) {
    case 'RECEIVED': return t('{email} sent you {amount} EGP', values);
    case 'REQUESTED': return t('{email} asks you for {amount} EGP', values);
    case 'REQUEST_DECLINED': return t('{email} declined your request for {amount} EGP', values);
    case 'PLANNED_SENT': return t('We sent {amount} EGP to {email}, as you planned', values);
    case 'PLANNED_HELD': return t('Your planned {amount} EGP to {email} waits for a check', values);
    case 'PLANNED_MISSED': return t("We couldn't send your planned {amount} EGP to {email}. No money moved.", values);
    case 'HELD_RELEASED': return t('Your {amount} EGP to {email} was checked and sent', values);
    case 'HELD_DECLINED': return t('Your {amount} EGP to {email} was declined. No money moved.', values);
    case 'HELD_EXPIRED': return t('Your {amount} EGP to {email} waited too long for a check. No money moved.', values);
    case 'TAKEN_BACK': return counterparty ? t('The {amount} EGP from {email} was taken back out of your wallet', values)
      : t('The {amount} EGP you added was taken back out of your wallet', values);
    case 'CAME_BACK': return t('Your {amount} EGP to {email} came back to your wallet', values);
    case 'FROZEN': return t('Your wallet was frozen');
    case 'UNFROZEN': return t('Your wallet works again');
    // A newer server may have more to tell than this page knows.
    default: return t('Something in your wallet changed');
  }
}

/** Everything the app has told the person, the newest first. */
export function Notifications({ list, message }: { list: NewsList; message: ReactNode }) {
  return (
    <div className="titled news">
      <Heading>{t('Notifications')}</Heading>
      {message}
      {list.items.length === 0 && <p className="empty">{t('Nothing yet. When someone pays you or asks you for money, you see it here.')}</p>}
      {byDay(list.items).map(({ name, items }) => (
        <section key={name} className="day">
          <h2>{name}</h2>
          <ul>
            {items.map((n) => (
              <li key={n.id} className={n.read ? undefined : 'fresh'}>
                {n.amount ? <Face email={n.counterparty} /> : <i className="face plain"><BellIcon /></i>}
                <span className="who">{!n.read && <span className="sr-only">{t('New:')} </span>}{breakable(tell(n))}</span>
                <time dateTime={n.createdAt}>{time.format(new Date(n.createdAt))}</time>
                {n.kind === 'REQUESTED' && !n.read && <a className="link" href="#requests">{t('Pay or decline')}</a>}
              </li>
            ))}
          </ul>
        </section>
      ))}
    </div>
  );
}
