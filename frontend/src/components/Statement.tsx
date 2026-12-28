import { useEffect, useId, useLayoutEffect, useRef, useState, type KeyboardEvent, type MouseEvent } from 'react';
import { ApiError, api, type StatementFormat } from '../api';
import { AlertIcon, Button, DoneIcon } from './ui';
import { LOCALE, t } from '../i18n';

const monthFormat = new Intl.DateTimeFormat(LOCALE, { month: 'long', year: 'numeric', timeZone: 'UTC' });
/** "2026-12" → "December 2026" */
const monthName = (month: string) => monthFormat.format(new Date(`${month}-01T00:00:00Z`));

const cairoMonth = new Intl.DateTimeFormat('en-GB', { month: 'numeric', year: 'numeric', timeZone: 'Africa/Cairo' });

/** A key that is held down is one press. The browser repeats Enter, also on whatever has the focus next. */
const ignoreHeldKey = (e: KeyboardEvent) => { if (e.repeat && e.key === 'Enter') e.preventDefault(); };

const DownIcon = () => (
  <svg className="icon" viewBox="0 0 20 20" aria-hidden="true">
    <path d="m5 7.5 5 5 5-5" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

function save(file: Blob, name: string) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(file);
  link.download = name;
  link.click();
  // Some browsers only start reading the file after this, so it can't be let go right away.
  setTimeout(() => URL.revokeObjectURL(link.href), 60_000);
}

/** The button beside "Activity", and the form that takes its place. */
export function Statement() {
  const [open, setOpen] = useState(false);
  const opener = useRef<HTMLButtonElement>(null);
  const wasOpen = useRef(false);

  useLayoutEffect(() => {
    if (!open && wasOpen.current) opener.current?.focus();
    wasOpen.current = open;
  }, [open]);

  return open
    ? <StatementForm onClose={() => setOpen(false)} />
    : (
      <div onKeyDown={ignoreHeldKey}>
        <Button ref={opener} kind="secondary" onClick={() => setOpen(true)}>{t('Download statement')}</Button>
      </div>
    );
}

function StatementForm({ onClose }: { onClose: () => void }) {
  /** Newest first. Null until they have loaded. */
  const [months, setMonths] = useState<string[] | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  /** Changing this loads the months again. */
  const [attempt, setAttempt] = useState(0);
  const [month, setMonth] = useState('');
  /** The newest month ended while the form was open. */
  const [ended, setEnded] = useState(false);
  const [preparing, setPreparing] = useState<StatementFormat | null>(null);
  const [result, setResult] = useState<{ done?: string; error?: string }>({});
  const box = useRef<HTMLDivElement>(null);
  const select = useRef<HTMLSelectElement>(null);
  const outcome = useRef<HTMLDivElement>(null);
  const download = useRef<AbortController>(null);
  const id = useId();

  useEffect(() => {
    let current = true;
    api.statementMonths().then((found) => {
      if (!current) return;
      setMonths(found);
      setMonth(found[0] ?? '');
    }, (error: ApiError) => { if (current) setProblem(error.message); });
    return () => { current = false; };
  }, [attempt]);

  // Compared with this device's own clock from before, so it doesn't matter if that clock is wrong.
  useEffect(() => {
    if (!months) return;
    const loadedIn = cairoMonth.format(new Date());
    const timer = setInterval(() => { if (cairoMonth.format(new Date()) !== loadedIn) setEnded(true); }, 5000);
    return () => clearInterval(timer);
  }, [months]);

  // Closing the form and logging out both remove it, and then nothing may be saved.
  useEffect(() => () => download.current?.abort(), []);

  // The button that was pressed is gone from the page, so the focus would be lost. It waits on the form until there is a
  // month to choose, unless the person has moved on meanwhile.
  useLayoutEffect(() => {
    const at = document.activeElement;
    if (at === document.body || box.current?.contains(at)) (select.current ?? box.current)?.focus();
  }, [months, problem]);

  // It's below the buttons, so on a phone it can be below the screen.
  useEffect(() => {
    if (result.done || result.error) outcome.current?.scrollIntoView({ block: 'nearest' });
  }, [result]);

  async function prepare(format: StatementFormat) {
    if (preparing) return;
    const controller = new AbortController();
    download.current = controller;
    setPreparing(format);
    setResult({});
    try {
      const file = await api.statement(month, format, controller.signal);
      if (controller.signal.aborted) return;
      save(file, `qirsh-statement-${month}.${format}`);
      setResult({ done: t('Downloaded {monthName} as a {format}.', { monthName: monthName(month), format: format.toUpperCase() }) });
    } catch (error) {
      if (controller.signal.aborted) return;
      setResult({ error: t("Your statement didn't download. {message}", { message: (error as ApiError).message }) });
    }
    setPreparing(null);
  }

  /** The newest month was the current one when the months loaded. */
  const label = (m: string) => (m === months?.[0] && !ended ? t('{monthName} so far', { monthName: monthName(m) }) : monthName(m));
  const close = <Button kind="quiet" onClick={onClose}>{t('Close')}</Button>;
  const downloadButton = (format: StatementFormat) => (
    <Button kind="secondary" busy={preparing === format} busyLabel={t('Preparing {format}', { format: format.toUpperCase() })}
      disabled={preparing !== null && preparing !== format} onClick={() => void prepare(format)}>
      {t('Download {format}', { format: format.toUpperCase() })}
    </Button>
  );

  // A double click is one press. A small file can be ready before the second click arrives.
  const ignoreSecondClick = (e: MouseEvent) => { if (e.detail > 1) e.stopPropagation(); };

  return (
    <div className="statement" ref={box} tabIndex={-1} role="group" aria-label={t('Download statement')}
      onClickCapture={ignoreSecondClick} onKeyDown={ignoreHeldKey}>
      {problem !== null ? (
        <>
          <p className="note error" role="alert"><AlertIcon /> {t("Your months didn't load.")} {problem}</p>
          <div className="row">
            <Button kind="secondary" onClick={() => { setProblem(null); setAttempt(attempt + 1); }}>{t('Try again')}</Button>
          </div>
          {close}
        </>
      ) : !months?.length ? (
        <>
          {/* One region for both, so a screen reader hears what loading ended with. */}
          <div role="status" className={months ? undefined : 'skeleton'} aria-label={months ? undefined : t('Loading your months')}>
            {months ? <p className="empty">{t("No money has moved yet, so there's no statement.")}</p>
              : <><i style={{ width: '4rem' }} /><i /><i className="buttons" /></>}
          </div>
          {months && close}
        </>
      ) : (
        <>
          <div className="field">
            <label htmlFor={id}>{t('Month')}</label>
            <div className="input dropdown">
              <span aria-hidden="true">{label(month)}</span>
              <DownIcon />
              <select id={id} ref={select} value={month} onChange={(e) => { setMonth(e.target.value); setResult({}); }}>
                {months.map((m) => <option key={m} value={m}>{label(m)}</option>)}
              </select>
            </div>
          </div>
          <div className="downloads">{downloadButton('pdf')}{downloadButton('csv')}</div>
          {close}
          <div className="result" ref={outcome}>
            <div role="status">{result.done && <p className="note"><DoneIcon /> {result.done}</p>}</div>
            <div role="alert">{result.error && <p className="note error"><AlertIcon /> {result.error}</p>}</div>
          </div>
        </>
      )}
    </div>
  );
}
