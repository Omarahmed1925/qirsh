import { useCallback, useEffect, useId, useRef, useState, type ReactNode, type Ref } from 'react';
import { flushSync } from 'react-dom';
import { fadeAway, openOut } from '../motion';
import { api, session } from '../api';
import { changeLanguage, isArabic, t } from '../i18n';

export function Button({ kind = 'primary', busy = false, busyLabel, children, ref, ...rest }: {
  kind?: 'primary' | 'secondary' | 'quiet';
  busy?: boolean;
  busyLabel?: string;
  children: ReactNode;
  ref?: Ref<HTMLButtonElement>;
  onClick?: () => void;
  'aria-label'?: string;
  type?: 'button' | 'submit';
  disabled?: boolean;
}) {
  // aria-disabled, not disabled, while busy: a disabled button would lose the keyboard focus.
  return (
    <button ref={ref} type="button" className={`button ${kind}`} aria-disabled={busy || undefined} {...rest}>
      {busy && <span className="spinner" aria-hidden="true" />}
      {busy ? busyLabel : children}
    </button>
  );
}

export function Field({ label, hint, error, suffix, ref, onValue, ...rest }: {
  label: string;
  hint?: ReactNode;
  error?: string | null;
  suffix?: string;
  ref?: Ref<HTMLInputElement>;
  onValue: (value: string) => void;
  value: string;
  type?: string;
  name: string;
  autoComplete?: string;
  inputMode?: 'decimal' | 'email' | 'numeric';
  dir?: 'auto';
  min?: string;
  max?: string;
}) {
  const id = useId();
  const [shown, setShown] = useState(false);
  const reveal = useRef<HTMLButtonElement>(null);
  const isPassword = rest.type === 'password';

  // Hidden again before it's sent, so browsers still see a password field and nobody reads it while they wait.
  useEffect(() => {
    const form = reveal.current?.form;
    const hide = () => setShown(false);
    form?.addEventListener('submit', hide);
    return () => form?.removeEventListener('submit', hide);
  }, [isPassword]);

  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <div className="input" data-invalid={!!error}>
        <input id={id} ref={ref} aria-invalid={!!error} aria-describedby={`${id}-note`}
          onChange={(e) => onValue(e.target.value)} {...rest}
          {...(isPassword && { type: shown ? 'text' : 'password', spellCheck: false, autoCapitalize: 'none', autoCorrect: 'off' })} />
        {suffix && <span aria-hidden="true">{suffix}</span>}
        {isPassword && (
          <button ref={reveal} type="button" aria-label={shown ? t('Hide password') : t('Show password')} onClick={() => setShown(!shown)}>
            {shown ? t('Hide') : t('Show')}
          </button>
        )}
      </div>
      <p id={`${id}-note`} className={error ? 'note error' : 'note'}>
        {error ? <><AlertIcon /> <span>{error}</span></> : <span>{hint}</span>}
      </p>
    </div>
  );
}

/** A page's title. It takes the focus when the page appears, so keyboards and screen readers start there. */
export function Heading({ children }: { children: ReactNode }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => heading.current?.focus(), []);
  return <h1 ref={heading} tabIndex={-1}>{children}</h1>;
}

export function Banner({ kind, children }: { kind?: 'danger' | 'done'; children: ReactNode }) {
  return (
    <p className={kind === 'danger' ? 'banner danger' : 'banner'}>
      {kind === 'done' ? <DoneIcon /> : <AlertIcon />} <span>{children}</span>
    </p>
  );
}

/**
 * What came of the last try. It goes below everything else on the page, so no button moves, and scrolls into view.
 * While the next try is `waiting` for its answer the old message is hidden but keeps its place. `children` is what the
 * person can do about it. The region is always there, so it gets announced.
 */
export function Outcome({ kind, text, waiting, children }: {
  kind?: 'danger' | 'done';
  text: string | null | undefined | false;
  waiting: boolean;
  children?: ReactNode;
}) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (text && !waiting) box.current?.scrollIntoView({ block: 'nearest' });
  }, [text, waiting]);
  return (
    <div className="outcome" ref={box}>
      <div role={kind === 'done' ? 'status' : 'alert'} data-waiting={waiting}>{text && <Banner kind={kind}>{text}</Banner>}</div>
      {text && children}
    </div>
  );
}

export const AlertIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="M10 2.5 18.5 17h-17L10 2.5Zm0 5.2v4.4m0 2.1v.4" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

export const BellIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="M4.5 14c1-1.2 1.2-2.6 1.2-5a4.3 4.3 0 0 1 8.6 0c0 2.4.2 3.8 1.2 5h-11Zm3.7 2.6c.9 1.1 2.7 1.1 3.6 0M10 4.6V3" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

export const DoneIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="m4 10.5 4 4 8-9" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

/**
 * An email goes to the next line whole. Only one that is wider than the line breaks, after the "@" if that's enough. The
 * text around it stays in one piece, for screen readers.
 */
export const breakable = (text: string) => text.split(/(\S+@\S+)/).map((part, i) => {
  if (i % 2 === 0) return part;
  const [name, domain] = part.split('@');
  return <span key={i} className="email">{name}@<wbr />{domain}</span>;
});

/**
 * `stays` is for a message the person may need to act on: it waits until it's dismissed or replaced. `failed` means that
 * something didn't happen, or not yet: its icon is the warning triangle, because a tick would say it's done. `news` is about
 * something that someone else did.
 */
export interface ToastMessage { id: number; text: string; stays: boolean; failed?: boolean; news?: boolean }

/**
 * One message at a time. A new one replaces the last. The region is always there, so it gets announced. A message that
 * stays goes `inPage`, where it can't cover anything.
 */
export function Toast({ message, inPage = false, onDone }: {
  message: ToastMessage | null;
  inPage?: boolean;
  onDone: () => void;
}) {
  const region = useRef<HTMLDivElement>(null);

  const close = useCallback(() => {
    // "Dismiss" is about to go. If it has the focus, the open form or the first button that works gets it. On the other
    // pages the title does: a button there could be one that moves money. In a frozen wallet no button works.
    if (region.current?.contains(document.activeElement)) {
      (document.querySelector<HTMLElement>('.money-form input, .titled h1, main .row button:enabled')
        ?? document.querySelector<HTMLElement>('main .banner[tabindex]'))?.focus();
    }
    const toast = region.current?.querySelector<HTMLElement>('.toast');
    if (toast) fadeAway(toast);
    onDone();
  }, [onDone]);

  useEffect(() => {
    if (!message || message.stays) return;
    const timer = setTimeout(close, 6000);
    return () => clearTimeout(timer);
  }, [message, close]);

  // After the focus has moved, because that can scroll the page. A message that passes sticks to the bottom of the
  // screen, unless the header leaves too little room for it.
  useEffect(() => {
    const box = region.current!;
    if (message && (inPage || box.getBoundingClientRect().bottom > innerHeight)) box.scrollIntoView({ block: 'nearest' });
  }, [message, inPage]);

  return (
    <div className={inPage ? 'toast-in-page' : 'toast-region'} role="status" ref={region}>
      {message && (
        <div className="toast" key={message.id}>
          <p>{message.failed ? <AlertIcon /> : message.news ? <BellIcon /> : <DoneIcon />}<span>{breakable(message.text)}</span></p>
          {/* Pressing the mouse here leaves the focus where it was. */}
          <button type="button" onMouseDown={(e) => e.preventDefault()} onClick={close} aria-label={t('Dismiss')}>
            <svg className="icon" viewBox="0 0 20 20" aria-hidden="true"><path d="m5 5 10 10M15 5 5 15" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg>
          </button>
        </div>
      )}
    </div>
  );
}

/** The emails follow the page. A slow server doesn't hold the page up: the next login tells it too. */
async function switchLanguage() {
  if (session.exists()) await Promise.race([api.setLanguage(isArabic ? 'EN' : 'AR').catch(() => {}), new Promise((done) => setTimeout(done, 1000))]);
  changeLanguage();
}

/** Named in the other language, for whoever can't read this one. */
export const LanguageButton = () => (
  <Button kind="quiet" onClick={() => void switchLanguage()}><span lang={isArabic ? 'en' : 'ar'}>{isArabic ? 'English' : 'العربية'}</span></Button>
);

const MOON = 'M16.5 11.8A7 7 0 0 1 8.2 3.5a7 7 0 1 0 8.3 8.3Z';
const SUN = 'M10 6.7a3.3 3.3 0 1 0 0 6.6 3.3 3.3 0 0 0 0-6.6ZM10 2v1.6M10 16.4V18M2 10h1.6M16.4 10H18M4.3 4.3l1.2 1.2M14.5 14.5l1.2 1.2M15.7 4.3l-1.2 1.2M5.5 14.5l-1.2 1.2';

export function ThemeButton() {
  const [theme, setTheme] = useState(document.documentElement.dataset.theme);
  const next = theme === 'dark' ? 'light' : 'dark';
  const name = next === 'dark' ? t('Dark theme') : t('Light theme');
  return (
    <Button kind="quiet" aria-label={name} onClick={() => {
      localStorage.setItem('theme', next);
      openOut(document.activeElement, () => {
        document.documentElement.dataset.theme = next;
        flushSync(() => setTheme(next));
      });
    }}>
      <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
        <path d={next === 'dark' ? MOON : SUN} fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
      {/* Only the icon in the narrow header of a phone. */}
      <span className="words">{name}</span>
    </Button>
  );
}
