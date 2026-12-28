import { useEffect, useRef } from 'react';

/** One closed line of the engraving: a circle whose radius goes up and down `waves` times. */
function line(radius: number, depth: number, waves: number, shift: number) {
  const steps = waves * 16;
  let path = '';
  for (let i = 0; i < steps; i++) {
    const angle = (i / steps) * 2 * Math.PI;
    const r = radius + depth * Math.cos(waves * angle + shift);
    path += `${i ? 'L' : 'M'}${(r * Math.cos(angle)).toFixed(1)} ${(r * Math.sin(angle)).toFixed(1)}`;
  }
  return `${path}Z`;
}

/** Lines that cross each other, as on a banknote. */
const ring = (radius: number, depth: number, waves: number, lines: number) =>
  Array.from({ length: lines }, (_, i) => line(radius, depth, waves, (i / lines) * 2 * Math.PI)).join('');

const LAYERS = [ring(118, 16, 18, 6) + ring(232, 34, 24, 7), ring(166, 24, 20, 7) + ring(312, 40, 30, 6)];

/**
 * The fine engraving behind the coin. Its two layers turn into place against each other, once, and then follow the pointer
 * a little. When nothing moves, nothing is drawn.
 */
export function Rosette({ still }: { still: boolean }) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (still) return;
    const move = (e: PointerEvent) => {
      if (e.pointerType !== 'touch') box.current?.style.setProperty('--turn', `${((e.clientX / innerWidth - 0.5) * 14).toFixed(2)}deg`);
    };
    window.addEventListener('pointermove', move, { passive: true });
    return () => window.removeEventListener('pointermove', move);
  }, [still]);
  return (
    <div className="rosette" ref={box} aria-hidden="true">
      <div>{LAYERS.map((path, i) => <svg key={i} viewBox="-360 -360 720 720"><path d={path} /></svg>)}</div>
    </div>
  );
}
