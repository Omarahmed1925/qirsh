import { useState, type Ref } from 'react';
import { Field } from './ui';
import { t } from '../i18n';

/** The second step of a login: six digits from the app or, without the phone, one of the recovery codes. */
export function CodeField({ value, error, appOnly = false, onValue, ref }: {
  value: string;
  error?: string | undefined;
  /** While it's being turned on, there are no recovery codes yet. */
  appOnly?: boolean;
  onValue: (value: string) => void;
  ref?: Ref<HTMLInputElement>;
}) {
  const [recovery, setRecovery] = useState(false);
  return (
    <div>
      {/* A new key, because phones keep the keyboard they opened with. */}
      <Field key={String(recovery)} name="code" label={recovery ? t('Recovery code') : t('Code')} value={value} error={error} onValue={onValue}
        autoComplete="one-time-code" {...(!recovery && { inputMode: 'numeric' as const })} {...(ref && { ref })}
        hint={recovery ? t('One of those you saved when you turned this on. Each works once.') : t('The 6 digits that your authenticator app shows now.')} />
      {!appOnly && (
        <button type="button" className="link" onClick={() => { setRecovery(!recovery); onValue(''); }}>
          {recovery ? t('Use a code from the app') : t("Don't have your phone?")}
        </button>
      )}
    </div>
  );
}
