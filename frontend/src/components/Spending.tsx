import { useEffect, useId, useState } from 'react';
import { ApiError, api, type MonthSpending } from '../api';
import { formatAmount } from '../money';
import { AlertIcon, Button, breakable } from './ui';

const named = (options: Intl.DateTimeFormatOptions) => {
  const format = new Intl.DateTimeFormat('en-GB', { ...options, timeZone: 'UTC' });
  return (month: string) => format.format(new Date(`${month}-01T00:00:00Z`));
};
const short = named({ month: 'short' });
const long = named({ month: 'long', year: 'numeric' });
const share = (part: number, whole: number) => `${whole === 0 ? 0 : (part / whole) * 100}%`;

/** Where the money went: the last 6 months side by side, and the people of the one that is chosen. */
export function Spending({ newest }: {
  /** The newest transfer. When there is another one, the numbers are loaded again. */
  newest: number | undefined;
}) {
  const [months, setMonths] = useState<MonthSpending[] | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  const [chosen, setChosen] = useState(0);
  const [attempt, setAttempt] = useState(0);
  const title = useId();
  useEffect(() => {
    let current = true;
    api.spending().then((found) => { if (current) { setMonths(found); setFailure(null); } },
      (error: ApiError) => { if (current) setFailure(error.message); });
    return () => { current = false; };
  }, [attempt, newest]);

  if (failure && !months) {
    return (
      <section className="spending" aria-labelledby={title}>
        <h2 id={title}>Spending</h2>
        <p className="note error" role="alert"><AlertIcon /> Your spending didn't load. {failure}</p>
        <Button kind="secondary" onClick={() => setAttempt(attempt + 1)}>Try again</Button>
      </section>
    );
  }
  // Nothing between people yet, so there is nothing to compare.
  if (!months || months.every((m) => m.sent === 0 && m.received === 0)) return null;

  const most = Math.max(...months.map((m) => m.sent));
  const month = months[chosen]!;
  const rows = [...month.people, ...(month.toOthers > 0 ? [{ email: 'Everyone else', amount: month.toOthers }] : [])];
  const longest = Math.max(...rows.map((r) => r.amount));
  return (
    <section className="spending" aria-labelledby={title}>
      <h2 id={title}>Spending</h2>
      <div className="months" role="group" aria-label="Sent each month">
        {[...months].reverse().map((m, i) => (
          <button key={m.month} type="button" aria-pressed={m === month} onClick={() => setChosen(months.length - 1 - i)}>
            <span className="column" aria-hidden="true"><i style={{ height: share(m.sent, most) }} /></span>
            <span aria-hidden="true">{short(m.month)}</span>
            <span className="sr-only">{long(m.month)}: sent {formatAmount(m.sent)} EGP</span>
            <span className="tip" aria-hidden="true">{short(m.month)}: {formatAmount(m.sent)}</span>
          </button>
        ))}
      </div>
      <div role="status">
        <p className="total"><strong>{formatAmount(month.sent)} EGP</strong> sent in {long(month.month)}</p>
        <p className="note">{formatAmount(month.received)} EGP received from people. Savings jars and reversed payments aren't counted.</p>
      </div>
      {rows.length > 0 && (
        <table>
          <caption className="sr-only">Who it went to in {long(month.month)}</caption>
          <thead className="sr-only"><tr><th scope="col">Person</th><th scope="col">EGP</th></tr></thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.email}>
                <th scope="row">{breakable(r.email)}<i aria-hidden="true" style={{ width: share(r.amount, longest) }} /></th>
                <td>{formatAmount(r.amount)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
