import { useEffect, useRef, useState } from 'react';
import { amountProblem, formatAmount, parseAmount } from '../money';
import { payLinkTo } from '../payLink';
import { Qr } from './Qr';
import { Button, Field, breakable } from './ui';
import { t } from '../i18n';

/** A code that someone else's phone reads, to pay this wallet. */
export function MyCode({ email, onClose }: { email: string; onClose: () => void }) {
  const [text, setText] = useState('');
  const [copied, setCopied] = useState<'yes' | 'failed' | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => title.current?.focus(), []);

  const problem = text.trim() ? amountProblem(text) : null;
  const amount = problem ? null : parseAmount(text);
  const link = payLinkTo(email, amount);

  async function copy() {
    try {
      await navigator.clipboard.writeText(link);
      setCopied('yes');
    } catch {
      setCopied('failed'); // the browser didn't allow it, or the page isn't on a secure address
    }
  }

  return (
    <section className="money-form my-code" aria-labelledby="my-code-title">
      <h2 id="my-code-title" ref={title} tabIndex={-1}>{t('Your code')}</h2>
      <p>{t("Someone who points their phone's camera at it can pay you. They check it first, so nothing moves by itself.")}</p>
      <Qr text={link} label={amount ? t('Code to pay {email} {amount} EGP', { email, amount: formatAmount(amount) }) : t('Code to pay {email}', { email })} />
      <p className="who">{breakable(email)}{amount ? <strong> {t('{amount} EGP', { amount: formatAmount(amount) })}</strong> : ''}</p>
      <Field label={t('Amount')} name="amount" inputMode="decimal" autoComplete="off" suffix={t('EGP')} value={text} error={problem}
        hint={t('Optional. Without it, they choose how much.')} onValue={(v) => { setText(v); setCopied(null); }} />
      <div className="row">
        <Button onClick={() => void copy()}>{t('Copy link')}</Button>
        <Button kind="secondary" onClick={onClose}>{t('Done')}</Button>
      </div>
      <div role="status">
        {copied === 'yes' && <p>{t('Copied. Send it to the person who should pay you.')}</p>}
        {copied === 'failed' && <><p>{t("Your browser didn't copy it. Select it here:")}</p><p className="plain-link">{link}</p></>}
      </div>
    </section>
  );
}
