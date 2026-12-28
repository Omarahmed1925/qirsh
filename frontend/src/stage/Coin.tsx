import { Component, Suspense, lazy, useEffect, useRef, useState, type ReactNode } from 'react';
import { EASE } from '../motion';
import backArt from './coin-back.svg';
import frontArt from './coin-front.svg';
import { t } from '../i18n';

/** Something that happened. Each one plays once. */
export interface CoinEvent { id: number; type: 'top-up' | 'send' | 'welcome' }

const Scene = lazy(() => import('./Scene'));

/** No WebGL, or it crashed: the same coin as a flat picture, and everything else keeps working. */
class OrFlat extends Component<{ flat: ReactNode; children: ReactNode }, { failed: boolean }> {
  override state = { failed: false };
  static getDerivedStateFromError() { return { failed: true }; }
  override render() { return this.state.failed ? this.props.flat : this.props.children; }
}

const middle = (box: DOMRect) => ({ x: box.left + box.width / 2, y: box.top + box.height / 2 });

/**
 * A small coin that shows where the money went: from the big coin to its new line in the activity, or from above into the
 * big coin. It only follows what the server has confirmed, and nothing waits for it. Returns how to stop it.
 */
function fly(type: 'top-up' | 'send', big: HTMLElement, onLanded: () => void) {
  const small = new Image();
  small.src = '/coin.svg';
  small.alt = '';
  small.className = 'flying';
  const at = (x: number, y: number, scale: number, turn: number) => `translate(${x}px, ${y}px) scale(${scale}) rotate(${turn}deg)`;
  const from = middle(big.getBoundingClientRect());

  async function play() {
    if (type === 'top-up') {
      await small.animate({ transform: [at(from.x, -80, 2.2, -200), at(from.x, from.y, 0.7, 0)] },
        { duration: 650, easing: 'cubic-bezier(0.5, 0, 0.9, 0.6)', fill: 'forwards' }).finished;
      onLanded();
      await small.animate({ opacity: [1, 0] }, { duration: 120 }).finished;
      return;
    }
    const up = at(from.x, from.y, 1.7, 0);
    await small.animate({ opacity: [0, 1, 1], transform: [at(from.x, from.y, 0.4, -60), at(from.x, from.y, 1.1, -30), up] },
      { duration: 450, easing: EASE, fill: 'forwards' }).finished;
    // Looked up now, because the page has just made room for the new line.
    const line = document.querySelector<HTMLElement>('.activity li .amount');
    const to = line ? middle(line.getBoundingClientRect()) : { x: innerWidth, y: from.y };
    await small.animate({ opacity: [1, 1, 0], transform: [up, at(to.x, Math.min(to.y, innerHeight + 80), 0.35, 720)], offset: [0, 0.9, 1] },
      { duration: 850, easing: 'cubic-bezier(0.5, 0.05, 0.2, 1)', fill: 'forwards' }).finished;
    line?.animate({ scale: [1, 1.18, 1] }, { duration: 420, easing: 'ease-out' });
  }

  document.body.append(small);
  play().catch(() => {}).finally(() => small.remove()); // Stopping it rejects `finished`.
  return () => small.getAnimations().forEach((a) => a.cancel());
}

/** The pound beside the page. It turns over when it's clicked, and moves when money does. */
export function Coin({ event, still }: { event: CoinEvent | null; still: boolean }) {
  // Counted, not toggled, so it always keeps turning the same way.
  const [halfTurns, setHalfTurns] = useState(0);
  const [nods, setNods] = useState(0);
  const button = useRef<HTMLButtonElement>(null);
  const played = useRef<number>(undefined);

  useEffect(() => {
    if (!event || played.current === event.id) return;
    played.current = event.id;
    if (still) return;
    if (event.type !== 'top-up') setHalfTurns((n) => n + 2);
    if (event.type !== 'welcome') return fly(event.type, button.current!, () => setNods((n) => n + 1));
  }, [event, still]);

  return (
    <button ref={button} type="button" className="coin" aria-label={t('Turn the coin over')} onClick={() => setHalfTurns((n) => n + 1)}>
      <OrFlat flat={(
        <span className="flat-coin">
          <span style={{ rotate: `y ${halfTurns * 180}deg` }}><img src={frontArt} alt="" /><img src={backArt} alt="" /></span>
        </span>
      )}>
        <Suspense fallback={null}><Scene halfTurns={halfTurns} nods={nods} still={still} /></Suspense>
      </OrFlat>
    </button>
  );
}
