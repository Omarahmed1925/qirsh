import { useId, useLayoutEffect, useRef, type CSSProperties, type ReactNode } from 'react';
import { asCash, isNote, pieceName, restInWords, type Piece } from '../cash';
import { fadeAway } from '../motion';
import { t } from '../i18n';

/** So many of one kind are drawn. The label under them has the real count. */
const MOST_DRAWN = 5;

const arabic = (n: number) => String(n).replace(/\d/g, (d) => '٠١٢٣٤٥٦٧٨٩'[Number(d)]!);

// Our own simple drawings of the notes in use since 2023: a real note's size, colors, numerals and mosque, and where they
// are on it. On purpose without the bank's name, a signature or a number, so nobody can take one for a copy.

const Dome = ({ x, w, h = w * 0.75, base = 62 }: { x: number; w: number; h?: number; base?: number }) => (
  <path d={`M${x - w / 2} ${base}v-${h * 0.35}c0-${h * 0.5} ${w * 0.32}-${h * 0.6} ${w / 2}-${h * 0.85}c${w * 0.18} ${h * 0.25} ${w / 2} ${h * 0.35} ${w / 2} ${h * 0.85}v${h * 0.35}zM${x - 0.6} ${base - h * 1.2}h1.2v${-6}h-1.2z`} />
);
const Minaret = ({ x, h, w = 6 }: { x: number; h: number; w?: number }) => (
  <path d={`M${x - w / 2} 62v-${h * 0.5}h-1.5v-2.5h1.5v-${h * 0.3}h-1v-2h1.5l${w / 2 - 0.5}-${h * 0.2}l${w / 2 - 0.5} ${h * 0.2}h1.5v2h-1v${h * 0.3}h1.5v2.5h-1.5v${h * 0.5}z`} />
);
const Wall = ({ x, w, h }: { x: number; w: number; h: number }) => <rect x={x} y={62 - h} width={w} height={h} />;
/** Windows or arches, as light gaps in a wall. */
const Openings = ({ x, w, y, h, every = 5 }: { x: number; w: number; y: number; h: number; every?: number }) => (
  <path d={`M${x} ${y}h${w}`} stroke="var(--paper)" strokeWidth={h} strokeDasharray={`${every * 0.4} ${every * 0.6}`} />
);
/** A strip of ornament, as at the edges of the paper notes. */
const Strip = ({ y, h, x = 0, w, fill = 'var(--main)' }: { y: number; h: number; x?: number; w: number; fill?: string }) => (
  <>
    <rect x={x} y={y} width={w} height={h} fill={fill} />
    <path d={`M${x + 2} ${y + h / 2}h${w - 4}`} stroke="var(--paper)" strokeWidth={h * 0.5} strokeDasharray="1.6 3.4" />
    <path d={`M${x + 4.5} ${y + h / 2}h${w - 6}`} stroke="var(--paper)" strokeWidth={h * 0.2} strokeDasharray="1.6 3.4" />
  </>
);
/** The star pattern behind a mosque: circles of short lines. */
const Star = ({ x, y, r }: { x: number; y: number; r: number }) => (
  <g fill="none" stroke="var(--paper)" strokeOpacity="0.55">
    <circle cx={x} cy={y} r={r * 0.8} strokeWidth={r * 0.18} strokeDasharray="3 2.4" />
    <circle cx={x} cy={y} r={r * 0.5} strokeWidth={r * 0.16} strokeDasharray="2.4 2" />
  </g>
);
/** The see-through window of the plastic notes. */
const Window = () => (
  <>
    <path d="M24 10c5 0 6 4 10 5s5 4 5 9v32c0 8-6 13-15 13S9 64 9 56V24c0-5 1-8 5-9s5-5 10-5z" fill="var(--qr-paper)" fillOpacity="0.75" stroke="var(--ink-note)" strokeOpacity="0.5" />
    <g transform="translate(-6 31) scale(0.28 0.4)" fill="var(--main)"><Wall x={82} w={50} h={12} /><Dome x={107} w={26} base={50} /><Minaret x={84} h={48} /><Minaret x={130} h={48} /></g>
  </>
);

type Drawing = {
  /** Millimeters. */
  width: number;
  /** Each on its own line. */
  words: { text: string[]; x: number; y: number };
  /** Where the large and the small numeral are. */
  large: { x: number; y: number };
  small: { x: number; y: number };
  back: ReactNode;
  mosque: ReactNode;
};

const NOTES: Partial<Record<Piece, Drawing>> = {
  // Qani Bay, before a green arch
  20_000: {
    width: 165, words: { text: ['مائتا جنيه'], x: 60, y: 27 }, large: { x: 10, y: 50 }, small: { x: 180, y: 18 },
    back: <><path d="M116 66V44c0-20 16-26 28-38 12 12 28 18 28 38v22z" fill="var(--main)" /><Star x={144} y={36} r={21} /><Strip y={66} h={8} w={188} fill="var(--print)" /></>,
    mosque: <><Wall x={100} w={62} h={20} /><Dome x={146} w={24} base={43} /><Minaret x={112} h={56} w={9} /><Openings x={118} w={42} y={53} h={8} /></>,
  },
  // Sultan Hassan
  10_000: {
    width: 165, words: { text: ['مائة جنيه'], x: 150, y: 36 }, large: { x: 9, y: 50 }, small: { x: 181, y: 15 },
    back: <><Strip y={4} h={10} w={188} /><path d="M156 4h32v18h-26z" fill="var(--ink-note)" /><circle cx="172" cy="46" r="8" fill="var(--note-50-ink)" fillOpacity="0.55" /><Strip y={66} h={8} w={188} /></>,
    mosque: <><Wall x={56} w={58} h={26} /><Dome x={98} w={22} base={37} /><Minaret x={76} h={56} w={9} /><Minaret x={112} h={42} /><Openings x={58} w={54} y={51} h={16} every={6} /></>,
  },
  // Abu Huraiba
  5_000: {
    width: 160, words: { text: ['خمسون جنيهًا'], x: 68, y: 36 }, large: { x: 10, y: 54 }, small: { x: 180, y: 58 },
    back: <><Strip y={5} h={9} w={183} /><Strip y={60} h={14} w={183} /><circle cx="15" cy="20" r="12" fill="var(--ink-note)" fillOpacity="0.5" /></>,
    mosque: <g transform="translate(17 4)"><Wall x={96} w={46} h={28} /><Dome x={112} w={18} base={35} /><Minaret x={128} h={56} w={8} /><Wall x={90} w={12} h={18} /><Openings x={99} w={42} y={52} h={13} every={6} /></g>,
  },
  // Muhammad Ali
  2_000: {
    width: 137, words: { text: ['عشرون', 'جنيهًا'], x: 59, y: 19 }, large: { x: 45, y: 60 }, small: { x: 154, y: 17 },
    back: <><path d="M76 62V40c0-16 14-28 32-28s32 12 32 28v22z" fill="var(--main)" /><Star x={108} y={44} r={30} /><rect x="42" y="66" width="114" height="8" fill="var(--main)" fillOpacity="0.6" /><Window /></>,
    mosque: <><Wall x={78} w={60} h={13} /><Dome x={92} w={18} base={50} /><Dome x={124} w={18} base={50} /><Dome x={108} w={28} base={48} /><Minaret x={83} h={54} w={4} /><Minaret x={133} h={54} w={4} /><Openings x={80} w={56} y={56} h={6} /></>,
  },
  // Al-Fattah Al-Aleem
  1_000: {
    width: 132, words: { text: ['عشرة', 'جنيهات'], x: 57, y: 19 }, large: { x: 46, y: 60 }, small: { x: 149, y: 17 },
    back: <><circle cx="105" cy="38" r="29" fill="var(--main)" /><Star x={105} y={38} r={29} /><rect x="42" y="66" width="109" height="8" fill="var(--main)" fillOpacity="0.7" /><Window /></>,
    mosque: <><Wall x={72} w={66} h={11} /><Dome x={105} w={24} base={51} /><Dome x={90} w={11} base={51} /><Dome x={120} w={11} base={51} /><Minaret x={79} h={56} w={5} /><Minaret x={131} h={56} w={5} /><Openings x={74} w={62} y={57} h={6} /></>,
  },
  // Ibn Tulun, with its winding minaret
  500: {
    width: 145, words: { text: ['خمسة', 'جنيهات'], x: 130, y: 36 }, large: { x: 11, y: 40 }, small: { x: 157, y: 19 },
    back: <><path d="M30 60V24c0-12 14-14 26-20 12 6 26 8 26 20v36z" fill="var(--main)" /><Star x={56} y={30} r={24} /><path d="M152 5l9 3 3 8-3 8-9 3-9-3-3-8 3-8z" fill="var(--ink-note)" /><Strip y={66} h={8} w={166} fill="var(--ink-note)" /></>,
    mosque: <><Wall x={28} w={70} h={18} /><Dome x={80} w={18} base={45} /><path d="M46 62V40h3V28h2v-8h2v-7h5v7h2v8h2v12h3v22z" /><Openings x={30} w={66} y={55} h={11} every={7} /></>,
  },
};
/** So a small numeral on a dark corner can be read. */
const ON_DARK: Piece[] = [10_000, 500];

function Note({ piece }: { piece: Piece }) {
  const pounds = piece / 100;
  const { width, words, large, small, back, mosque } = NOTES[piece]!;
  const w = Math.round(width * 8 / 7); // 80 high, for 70 mm
  const clip = useId();
  return (
    <svg className="piece" viewBox={`0 0 ${w} 80`} style={{ '--paper': `var(--note-${pounds})`, '--print': `var(--note-${pounds}-print)`, '--main': `var(--note-${pounds}-main)`, '--ink-note': `var(--note-${pounds}-ink)` } as CSSProperties}>
      <clipPath id={clip}><rect width={w} height="80" rx="3" /></clipPath>
      <g clipPath={`url(#${clip})`}>
        <rect width={w} height="80" fill="var(--paper)" />
        {/* The fine waves that a note is covered with. */}
        <g fill="none" stroke="var(--main)" strokeOpacity="0.35" strokeWidth="0.8">
          {[0, 1, 2, 3, 4, 5, 6].map((i) => <path key={i} d={`M-4 ${16 + i * 8}q13-${10 - i} 26 0t26 0 26 0 26 0 26 0 26 0 26 0 26 0`} />)}
        </g>
        {back}
        <g fill="var(--print)">{mosque}</g>
        <g fill="var(--ink-note)" fontFamily="var(--font-display)" fontWeight="800">
          <text x={large.x} y={large.y} fontSize="22">{arabic(pounds)}</text>
          <text x={small.x} y={small.y} fontSize="14" textAnchor="end" fill={ON_DARK.includes(piece) ? 'var(--paper)' : undefined}>{arabic(pounds)}</text>
          {words.text.map((word, i) => <text key={i} x={words.x} y={words.y + i * 12} fontSize="10" textAnchor="middle">{word}</text>)}
        </g>
      </g>
      <rect x="0.75" y="0.75" width={w - 1.5} height="78.5" rx="2.5" fill="none" stroke="var(--print)" strokeOpacity="0.7" strokeWidth="1.5" />
    </svg>
  );
}

/** In millimeters, as the ones made since 2008. */
const COIN_SIZES: Partial<Record<Piece, number>> = { 100: 25, 50: 23, 25: 21, 10: 19, 5: 17 };

const sizeOf = (piece: Piece) => (isNote(piece) ? NOTES[piece]!.width / 165 : COIN_SIZES[piece]! / 25);

function CoinPiece({ piece }: { piece: Piece }) {
  if (piece === 100) return <img className="piece round" src="/coin.svg" alt="" />;
  return (
    <svg className="piece round" viewBox="0 0 64 64" style={{ '--paper': piece === 50 ? 'var(--brass)' : 'var(--steel)' } as CSSProperties}>
      <circle cx="32" cy="32" r="30.5" fill="var(--paper)" stroke="var(--coin-print)" strokeWidth="1.5" />
      <circle cx="32" cy="32" r="26" fill="none" stroke="var(--coin-print)" strokeWidth="1.5" strokeDasharray="0.1 3.3" strokeLinecap="round" />
      <g fill="var(--coin-print)" fontFamily="var(--font-display)" fontWeight="800" textAnchor="middle">
        <text x="32" y="32" fontSize="22">{arabic(piece)}</text>
        <text x="32" y="45" fontSize="11">{piece > 10 ? 'قرشًا' : 'قروش'}</text>
        <text x="32" y="54" fontSize="7">{piece}</text>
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
          <span className="pile" aria-hidden="true" style={{ '--size': sizeOf(piece) } as CSSProperties}>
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
            <rect x={left + i * 13} y={(coins ? 56 : 62) + (i % 3) * 7} width="12" height={(coins ? 72 : 77) - (i % 3) * 7} rx="3" fill={`var(--note-${pounds}-main)`} stroke={`var(--note-${pounds}-print)`} strokeWidth="1.5" />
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
