import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const css = readFileSync(new URL('./tokens.css', import.meta.url), 'utf8');

function theme(name: string): Record<string, string> {
  const block = css.split(`[data-theme='${name}'] {`)[1]!.split('}')[0]!;
  return Object.fromEntries([...block.matchAll(/--([\w-]+):\s*(#[0-9a-f]{6})/g)].map((m) => [m[1]!, m[2]!]));
}

function luminance(hex: string) {
  const [r, g, b] = [1, 3, 5].map((i) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  }) as [number, number, number];
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a: string, b: string) {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x) as [number, number];
  return (hi + 0.05) / (lo + 0.05);
}

const TEXT = [
  ['ink', 'page'], ['ink-2', 'page'], ['ink', 'raised'], ['ink-2', 'raised'], ['on-field', 'field'],
  ['on-primary', 'primary'], ['on-primary', 'primary-hover'], ['money-in', 'page'], ['danger', 'page'],
  ['danger', 'raised'], ['page', 'ink'],
] as const;
const SHAPES = [['control', 'page'], ['control', 'raised'], ['focus', 'page'], ['primary', 'page']] as const;

describe.each(['light', 'dark'])('%s theme', (name) => {
  const colors = theme(name);
  it.each(TEXT)('%s on %s is readable (4.5:1)', (fg, bg) => {
    expect(contrast(colors[fg]!, colors[bg]!)).toBeGreaterThanOrEqual(4.5);
  });
  it.each(SHAPES)('%s on %s is visible (3:1)', (fg, bg) => {
    expect(contrast(colors[fg]!, colors[bg]!)).toBeGreaterThanOrEqual(3);
  });
});
