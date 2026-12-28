import { useEffect, useMemo, useRef, useState } from 'react';
import { encode } from 'uqr';
import { amountProblem, formatAmount, parseAmount } from '../money';
import { payLinkTo } from '../payLink';
import { Button, Field, breakable } from './ui';

/** A code that someone else's phone reads, to pay this wallet. */
export function MyCode({ email, onClose }: { email: string; onClose: () => void }) {
  const [text, setText] = useState('');
  const [copied, setCopied] = useState<'yes' | 'failed' | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => title.current?.focus(), []);

  const problem = text.trim() ? amountProblem(text) : null;
  const amount = problem ? null : parseAmount(text);
  const link = payLinkTo(email, amount);
  const { path, size } = useMemo(() => {
    const code = encode(link, { border: 4 });
    // One path, because thousands of small squares would show thin lines between them.
    const rows = code.data.map((row, y) => row.map((dark, x) => (dark ? `M${x} ${y}h1v1h-1z` : '')).join('')).join('');
    return { path: rows, size: code.size };
  }, [link]);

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
      <h2 id="my-code-title" ref={title} tabIndex={-1}>Your code</h2>
      <p>Someone who points their phone's camera at it can pay you. They check it first, so nothing moves by itself.</p>
      <svg className="qr" viewBox={`0 0 ${size} ${size}`} role="img" shapeRendering="crispEdges"
        aria-label={`Code to pay ${email}${amount ? ` ${formatAmount(amount)} EGP` : ''}`}>
        <path className="paper" d={`M0 0h${size}v${size}h-${size}z`} /><path className="dark" d={path} />
      </svg>
      <p className="who">{breakable(email)}{amount ? <strong> {formatAmount(amount)} EGP</strong> : ''}</p>
      <Field label="Amount" name="amount" inputMode="decimal" autoComplete="off" suffix="EGP" value={text} error={problem}
        hint="Optional. Without it, they choose how much." onValue={(v) => { setText(v); setCopied(null); }} />
      <div className="row">
        <Button onClick={() => void copy()}>Copy link</Button>
        <Button kind="secondary" onClick={onClose}>Done</Button>
      </div>
      <div role="status">
        {copied === 'yes' && <p>Copied. Send it to the person who should pay you.</p>}
        {copied === 'failed' && <><p>Your browser didn't copy it. Select it here:</p><p className="plain-link">{link}</p></>}
      </div>
    </section>
  );
}
