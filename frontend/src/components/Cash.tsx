import { useLayoutEffect, useRef, type CSSProperties, type ReactNode } from 'react';
import { asCash, isNote, pieceName, restInWords, type Piece } from '../cash';
import { fadeAway } from '../motion';
import { t } from '../i18n';

/** So many of one kind are drawn. The label under them has the real count. */
const MOST_DRAWN = 5;

const arabic = (n: number) => String(n).replace(/\d/g, (d) => '٠١٢٣٤٥٦٧٨٩'[Number(d)]!);

// Our own drawings, not copies: a real note's colors, its two numerals and the outline of the mosque on it.

const Dome = ({ x, w, h = w * 0.75, base = 62 }: { x: number; w: number; h?: number; base?: number }) => (
  <path d={`M${x - w / 2} ${base}v-${h * 0.35}c0-${h * 0.5} ${w * 0.32}-${h * 0.6} ${w / 2}-${h * 0.85}c${w * 0.18} ${h * 0.25} ${w / 2} ${h * 0.35} ${w / 2} ${h * 0.85}v${h * 0.35}zM${x - 0.6} ${base - h * 1.2}h1.2v${-6}h-1.2z`} />
);
const Minaret = ({ x, h, w = 6 }: { x: number; h: number; w?: number }) => (
  <path d={`M${x - w / 2} 62v-${h * 0.5}h-1.5v-2.5h1.5v-${h * 0.3}h-1v-2h1.5l${w / 2 - 0.5}-${h * 0.2}l${w / 2 - 0.5} ${h * 0.2}h1.5v2h-1v${h * 0.3}h1.5v2.5h-1.5v${h * 0.5}z`} />
);
const Wall = ({ x, w, h }: { x: number; w: number; h: number }) => <rect x={x} y={62 - h} width={w} height={h} />;

const MOSQUES: Partial<Record<Piece, ReactNode>> = {
  20_000: <><Wall x={78} w={52} h={16} /><Dome x={96} w={24} base={47} /><Minaret x={122} h={44} w={9} /></>, // Qani Bay
  10_000: <g transform="translate(-12 0)"><Wall x={76} w={62} h={18} /><Dome x={104} w={30} base={45} /><Minaret x={80} h={42} /><Minaret x={133} h={50} w={8} /></g>, // Sultan Hassan
  5_000: <><Wall x={78} w={58} h={20} /><Dome x={122} w={20} base={43} /><Minaret x={90} h={48} w={8} /></>, // Abu Huraiba
  2_000: <><Wall x={78} w={56} h={12} /><Dome x={90} w={18} base={51} /><Dome x={122} w={18} base={51} /><Dome x={106} w={28} base={49} /><Minaret x={79} h={52} w={4} /><Minaret x={133} h={52} w={4} /></>, // Muhammad Ali
  1_000: <><Wall x={78} w={56} h={24} /><Dome x={106} w={18} base={39} /><Minaret x={86} h={46} /><Minaret x={126} h={46} /></>, // Al-Rifa'i
  500: <><Wall x={76} w={62} h={12} /><Dome x={98} w={18} base={51} /><path d="M120 62V46h3v-8h2v-8h2v-5h4v5h2v8h2v8h3v16z" /></>, // Ibn Tulun
};

function Note({ piece }: { piece: Piece }) {
  const pounds = piece / 100;
  return (
    <svg className="piece" viewBox="0 0 168 80" style={{ '--paper': `var(--note-${pounds})`, '--print': `var(--note-${pounds}-print)` } as CSSProperties}>
      <rect x="0.75" y="0.75" width="166.5" height="78.5" rx="3" fill="var(--paper)" stroke="var(--print)" strokeWidth="1.5" />
      <rect x="5" y="5" width="158" height="70" rx="1.5" fill="none" stroke="var(--print)" strokeOpacity="0.55" />
      {/* The fine waves that a note is covered with. */}
      <g fill="none" stroke="var(--print)" strokeOpacity="0.28" strokeWidth="0.8">
        {[0, 1, 2, 3, 4, 5, 6].map((i) => <path key={i} d={`M5 ${16 + i * 8}q13-${10 - i} 26 0t26 0 26 0 26 0 26 0 28 0`} />)}
      </g>
      <g fill="var(--print)" fillOpacity="0.82">{MOSQUES[piece]}</g>
      <path d="M70 62.5h76" stroke="var(--print)" strokeWidth="1.5" />
      <g fill="var(--print)" fontFamily="var(--font-display)" fontWeight="800">
        <text x="12" y="36" fontSize="25">{arabic(pounds)}</text>
        <text x="12" y="67" fontSize="17">{pounds}</text>
        <text x="156" y="20" fontSize="12" textAnchor="end">{pounds}</text>
      </g>
    </svg>
  );
}

function CoinPiece({ piece }: { piece: Piece }) {
  if (piece === 100) return <img className="piece round" src="/coin.svg" alt="" />;
  return (
    <svg className="piece round" viewBox="0 0 64 64" style={{ '--paper': piece === 50 || piece === 5 ? 'var(--brass)' : 'var(--steel)' } as CSSProperties}>
      <circle cx="32" cy="32" r="30.5" fill="var(--paper)" stroke="var(--coin-print)" strokeWidth="1.5" />
      <circle cx="32" cy="32" r="26" fill="none" stroke="var(--coin-print)" strokeWidth="1.5" strokeDasharray="0.1 3.3" strokeLinecap="round" />
      <g fill="var(--coin-print)" fontFamily="var(--font-display)" fontWeight="800" textAnchor="middle">
        <text x="32" y="36" fontSize="24">{arabic(piece)}</text>
        <text x="32" y="50" fontSize="11">{piece}</text>
      </g>
    </svg>
  );
}

/** One note or coin. It drops into its place when it arrives, and fades when it's taken away. */
function Drawn({ piece, turn }: { piece: Piece; turn: number }) {
  const box = useRef<HTMLSpanElement>(null);
  useLayoutEffect(() => {
    const element = box.current!;
    const page = location.hash;
    // Not when the whole page goes.
    return () => { if (location.hash === page) fadeAway(element); };
  }, []);
  return (
    <span ref={box} className="drawn" style={{ '--turn': turn } as CSSProperties}>
      {isNote(piece) ? <Note piece={piece} /> : <CoinPiece piece={piece} />}
    </span>
  );
}

/** An amount as real Egyptian money: 140 EGP is one 100 and two 20s. */
export function Cash({ amount }: { amount: number }) {
  const { pieces, rest } = asCash(amount);
  let turn = 0;
  return (
    <ul className="cash" aria-label={t('In notes and coins')}>
      {pieces.map(({ piece, count }) => (
        <li key={piece} className={isNote(piece) ? 'notes' : 'coins'}>
          <span className="pile" aria-hidden="true">
            {Array.from({ length: Math.min(count, MOST_DRAWN) }, (_, i) => <Drawn key={i} piece={piece} turn={turn++} />)}
          </span>
          <span>{count.toLocaleString('en')} × {pieceName(piece)}</span>
        </li>
      ))}
      {rest > 0 && <li className="rest">{restInWords(rest)}</li>}
    </ul>
  );
}

/** A glass jar with what is in it: rolled notes in the colors of the real ones, over coins. */
export function JarPicture({ amount }: { amount: number }) {
  const { pieces } = asCash(amount);
  const rolls = pieces.filter(({ piece }) => isNote(piece)).flatMap(({ piece, count }) => Array<number>(Math.min(count, 3)).fill(piece / 100)).slice(0, 6);
  const coins = pieces.some(({ piece }) => !isNote(piece));
  const left = 60 - (rolls.length * 13) / 2;
  return (
    <svg className="jar-picture" viewBox="0 0 120 150" aria-hidden="true">
      <path className="glass" d="M30 30c-14 6-20 14-20 28v72c0 9 6 14 15 14h70c9 0 15-5 15-14V58c0-14-6-22-20-28z" />
      <g key={rolls.join()} className="rolls">
        {rolls.map((pounds, i) => (
          <g key={i} style={{ '--turn': i } as CSSProperties}>
            <rect x={left + i * 13} y={(coins ? 56 : 62) + (i % 3) * 7} width="12" height={(coins ? 72 : 77) - (i % 3) * 7} rx="3" fill={`var(--note-${pounds})`} stroke={`var(--note-${pounds}-print)`} strokeWidth="1.5" />
            <path d={`M${left + i * 13} ${92 + (i % 3) * 4}h12`} stroke={`var(--note-${pounds}-print)`} strokeWidth="5" />
          </g>
        ))}
      </g>
      {coins && (
        <g className="coins-in" fill="var(--steel)" stroke="var(--coin-print)" strokeWidth="1.5">
          {[[28, 134], [50, 136], [72, 134], [93, 136], [39, 126], [84, 127]].map(([x, y], i) => <ellipse key={i} cx={x} cy={y} rx="12" ry="5" fill={i % 2 ? 'var(--brass)' : undefined} />)}
        </g>
      )}
      <path className="rim" d="M30 30c-14 6-20 14-20 28v72c0 9 6 14 15 14h70c9 0 15-5 15-14V58c0-14-6-22-20-28z" />
      <path className="shine" d="M20 62v58" />
      <rect className="lid" x="24" y="10" width="72" height="19" rx="4" />
      <path className="rim" d="M28 16h64M28 22h64" />
    </svg>
  );
}
