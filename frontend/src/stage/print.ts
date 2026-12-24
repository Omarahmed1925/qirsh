import * as THREE from 'three';

/** The ink printed on a card. It is drawn on a canvas and laid over the card's body as a texture. */

export const CARD = { width: 3.37, height: 2.125, depth: 0.045, radius: 0.17, holeX: 1.2, holeY: 0.58, hole: 0.2 };

const PX = 600; // pixels per world unit: sharp on a high-density screen
const W = Math.round(CARD.width * PX);
const H = Math.round(CARD.height * PX);

export interface Ink {
  strong: string;
  soft: string;
  line: string;
}

export interface BackEntry {
  label: string;
  amount: string;
}

function canvasTexture() {
  const canvas = document.createElement('canvas');
  canvas.width = W;
  canvas.height = H;
  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  texture.anisotropy = 8;
  return texture;
}

type Draw = (ctx: CanvasRenderingContext2D) => void;

/** A texture that can be redrawn in place, so typing an email doesn't create a new one per key. */
export class Print {
  readonly texture = canvasTexture();
  draw(paint: Draw) {
    const ctx = (this.texture.image as HTMLCanvasElement).getContext('2d')!;
    ctx.clearRect(0, 0, W, H);
    ctx.save();
    paint(ctx);
    ctx.restore();
    this.texture.needsUpdate = true;
  }
}

function type(ctx: CanvasRenderingContext2D, size: number, weight: number, wide = false) {
  ctx.font = `${weight} ${size}px 'Archivo Variable', sans-serif`;
  ctx.fontStretch = wide ? 'expanded' : 'normal'; // after font, which resets it
}

/** Cuts text that doesn't fit, so a long email never runs into the edge. */
function fit(ctx: CanvasRenderingContext2D, text: string, max: number) {
  if (ctx.measureText(text).width <= max) return text;
  let cut = text;
  while (cut && ctx.measureText(`${cut}…`).width > max) cut = cut.slice(0, -1);
  return `${cut}…`;
}

/** Banknote engraving: rings that wobble around the coin hole and spread over the card. */
function engrave(ctx: CanvasRenderingContext2D, holeX: number, color: string) {
  const cx = (holeX + CARD.width / 2) * PX;
  const cy = (CARD.height / 2 - CARD.holeY) * PX;
  ctx.save();
  ctx.beginPath();
  ctx.roundRect(0, 0, W, H, CARD.radius * PX);
  ctx.clip();
  ctx.strokeStyle = color;
  ctx.lineWidth = 2.2;
  for (let ring = 0; ring < 46; ring++) {
    const r = 175 + ring * 44;
    const wobble = 10 + ring * 1.5;
    ctx.beginPath();
    for (let i = 0; i <= 360; i++) {
      const a = (i / 180) * Math.PI;
      const d = r + wobble * Math.sin(a * 12 + ring * 0.42);
      ctx.lineTo(cx + d * Math.cos(a), cy + d * Math.sin(a));
    }
    ctx.stroke();
  }
  ctx.restore();
}

const M = 130; // margin

export function drawFront(ctx: CanvasRenderingContext2D, ink: Ink, email: string, walletId: number | null) {
  engrave(ctx, CARD.holeX, ink.line);
  ctx.fillStyle = ink.strong;
  type(ctx, 150, 700, true);
  ctx.fillText('Qirsh', M - 8, M + 118);
  type(ctx, 86, 560);
  ctx.fillText(fit(ctx, email || 'your@email.com', W - 2 * M), M, H - M);
  if (walletId !== null) {
    ctx.fillStyle = ink.soft;
    type(ctx, 68, 500);
    ctx.fillText(`Wallet ${walletId}`, M, H - M - 122);
  }
}

export function drawBack(ctx: CanvasRenderingContext2D, ink: Ink, entries: BackEntry[]) {
  engrave(ctx, -CARD.holeX, ink.line);
  // Seen from behind, the hole is on the left, so the entries start beside it.
  const left = 780;
  ctx.fillStyle = ink.strong;
  type(ctx, 84, 700, true);
  ctx.fillText('Latest', left, M + 90);
  if (!entries.length) {
    ctx.fillStyle = ink.soft;
    type(ctx, 72, 500);
    ctx.fillText('Nothing yet', left, M + 250);
    return;
  }
  entries.slice(0, 5).forEach((entry, i) => {
    const y = M + 270 + i * 158;
    const x = i < 2 ? left : M;
    type(ctx, 72, 640);
    ctx.fillStyle = ink.strong;
    ctx.textAlign = 'right';
    ctx.fillText(entry.amount, W - M, y);
    const room = W - M - ctx.measureText(entry.amount).width - 60 - x;
    ctx.textAlign = 'left';
    ctx.fillStyle = ink.soft;
    type(ctx, 72, 500);
    ctx.fillText(fit(ctx, entry.label, room), x, y);
  });
}

// ---------- solid shapes ----------

function outline(holeX: number, inset = 0) {
  const w = CARD.width / 2 - inset;
  const h = CARD.height / 2 - inset;
  const r = CARD.radius - inset;
  const shape = new THREE.Shape();
  shape.moveTo(-w + r, -h);
  shape.lineTo(w - r, -h).absarc(w - r, -h + r, r, -Math.PI / 2, 0, false);
  shape.lineTo(w, h - r).absarc(w - r, h - r, r, 0, Math.PI / 2, false);
  shape.lineTo(-w + r, h).absarc(-w + r, h - r, r, Math.PI / 2, Math.PI, false);
  shape.lineTo(-w, -h + r).absarc(-w + r, -h + r, r, Math.PI, Math.PI * 1.5, false);
  shape.holes.push(new THREE.Path().absarc(holeX, CARD.holeY, CARD.hole + inset, 0, Math.PI * 2, true));
  return shape;
}

export function cardBody() {
  const bevel = 0.012;
  const geometry = new THREE.ExtrudeGeometry(outline(CARD.holeX, bevel), {
    depth: CARD.depth - bevel * 2,
    bevelSize: bevel,
    bevelThickness: bevel,
    bevelSegments: 4,
    curveSegments: 32,
  });
  return geometry.translate(0, 0, -(CARD.depth / 2 - bevel));
}

/** A flat sheet in the card's shape, with its texture stretched edge to edge. */
export function cardFace(holeX: number) {
  const geometry = new THREE.ShapeGeometry(outline(holeX, 0.014), 32);
  const position = geometry.getAttribute('position');
  const uv = geometry.getAttribute('uv');
  for (let i = 0; i < position.count; i++) {
    uv.setXY(i, position.getX(i) / CARD.width + 0.5, position.getY(i) / CARD.height + 0.5);
  }
  return geometry;
}

/** The rim that lines the hole. */
export const holeRim = () => new THREE.TorusGeometry(CARD.hole + 0.004, 0.026, 16, 64);

/** A holed coin with a raised edge, small enough to pass through the card's hole. */
export function coin() {
  const profile = [
    [0.055, -0.022], [0.075, -0.026], [0.085, -0.018], [0.142, -0.018], [0.15, -0.026], [0.165, -0.022],
    [0.165, 0.022], [0.15, 0.026], [0.142, 0.018], [0.085, 0.018], [0.075, 0.026], [0.055, 0.022], [0.055, -0.022],
  ].map(([x, y]) => new THREE.Vector2(x, y));
  return new THREE.LatheGeometry(profile, 64).rotateX(Math.PI / 2);
}
