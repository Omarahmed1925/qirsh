import { useMemo } from 'react';
import { encode } from 'uqr';

/** A code for a phone's camera. `label` says what it holds, for whoever can't see it. */
export function Qr({ text, label }: { text: string; label: string }) {
  const { path, size } = useMemo(() => {
    const code = encode(text, { border: 4 });
    // One path, because thousands of small squares would show thin lines between them.
    const rows = code.data.map((row, y) => row.map((dark, x) => (dark ? `M${x} ${y}h1v1h-1z` : '')).join('')).join('');
    return { path: rows, size: code.size };
  }, [text]);
  return (
    <svg className="qr" viewBox={`0 0 ${size} ${size}`} role="img" shapeRendering="crispEdges" aria-label={label}>
      <path className="paper" d={`M0 0h${size}v${size}h-${size}z`} /><path className="dark" d={path} />
    </svg>
  );
}
