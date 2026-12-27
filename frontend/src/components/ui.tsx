import { useCallback, useEffect, useId, useRef, useState, type ReactNode, type Ref } from 'react';

export function Button({ kind = 'primary', busy = false, busyLabel, children, ref, ...rest }: {
  kind?: 'primary' | 'secondary' | 'quiet';
  busy?: boolean;
  busyLabel?: string;
  children: ReactNode;
  ref?: Ref<HTMLButtonElement>;
  onClick?: () => void;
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
  inputMode?: 'decimal' | 'email';
}) {
  const id = useId();
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <div className="input" data-invalid={!!error}>
        <input id={id} ref={ref} aria-invalid={!!error} aria-describedby={`${id}-note`}
          onChange={(e) => onValue(e.target.value)} {...rest} />
        {suffix && <span aria-hidden="true">{suffix}</span>}
      </div>
      <p id={`${id}-note`} className={error ? 'note error' : 'note'}>
        {error ? <><AlertIcon /> {error}</> : hint}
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

export function Banner({ danger = false, children }: { danger?: boolean; children: ReactNode }) {
  return <p className={danger ? 'banner danger' : 'banner'}><AlertIcon /> <span>{children}</span></p>;
}

export const AlertIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="M10 2.5 18.5 17h-17L10 2.5Zm0 5.2v4.4m0 2.1v.4" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

export const DoneIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="m4 10.5 4 4 8-9" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

/**
 * `stays` is for a message the person may need to act on: it waits until it's dismissed or replaced. `failed` means that
 * something didn't happen.
 */
export interface ToastMessage { id: number; text: string; stays: boolean; failed?: boolean }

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
    // "Dismiss" is about to go. If it has the focus, the open form or the first button that works gets it. On the admin
    // page the title does: a button there could be one that moves money.
    if (region.current?.contains(document.activeElement)) {
      document.querySelector<HTMLElement>('.money-form input, .admin h1, main .row button:enabled')?.focus();
    }
    onDone();
  }, [onDone]);

  useEffect(() => {
    if (!message || message.stays) return;
    const timer = setTimeout(close, 6000);
    return () => clearTimeout(timer);
  }, [message, close]);

  // After the focus has moved, because that can scroll the page.
  useEffect(() => {
    if (message && inPage) region.current?.scrollIntoView({ block: 'nearest' });
  }, [message, inPage]);

  return (
    <div className={inPage ? 'toast-in-page' : 'toast-region'} role="status" ref={region}>
      {message && (
        <div className="toast" key={message.id}>
          <p>{message.failed ? <AlertIcon /> : <DoneIcon />}<span>{message.text}</span></p>
          {/* Pressing the mouse here leaves the focus where it was. */}
          <button type="button" onMouseDown={(e) => e.preventDefault()} onClick={close} aria-label="Dismiss">
            <svg className="icon" viewBox="0 0 20 20" aria-hidden="true"><path d="m5 5 10 10M15 5 5 15" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg>
          </button>
        </div>
      )}
    </div>
  );
}

const reducedQuery = matchMedia('(prefers-reduced-motion: reduce)');
export function useReducedMotion() {
  const [reduced, setReduced] = useState(reducedQuery.matches);
  useEffect(() => {
    const update = () => setReduced(reducedQuery.matches);
    reducedQuery.addEventListener('change', update);
    return () => reducedQuery.removeEventListener('change', update);
  }, []);
  return reduced;
}

export function ThemeButton() {
  const [theme, setTheme] = useState(document.documentElement.dataset.theme);
  const next = theme === 'dark' ? 'light' : 'dark';
  return (
    <Button kind="quiet" onClick={() => {
      document.documentElement.dataset.theme = next;
      localStorage.setItem('theme', next);
      setTheme(next);
    }}>
      {next === 'dark' ? 'Dark' : 'Light'} theme
    </Button>
  );
}
