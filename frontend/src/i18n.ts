import { Fragment, createElement, type ReactNode } from 'react';
import { ar } from './ar';

/** The page is in one language from its start: index.html decides before the first paint, and changing it loads the page again. */
export const isArabic = typeof document !== 'undefined' && document.documentElement.lang === 'ar';
/** For names of days and months. Digits are 0 to 9 in both languages, as in the amounts. */
export const LOCALE = isArabic ? 'ar-EG-u-nu-latn' : 'en-GB';

export type Text = keyof typeof ar;
type Values = Record<string, string | number>;

const fill = (text: string, values: Values) => text.replace(/\{(\w+)\}/g, (_, name: string) => String(values[name]));

/** The English text is the key, so the code reads as what is on the page. A text without its Arabic doesn't compile. */
export const translate = (arabic: boolean, text: Text, values: Values = {}) => fill(arabic ? ar[text] : text, values);
export const t = (text: Text, values?: Values) => translate(isArabic, text, values);

/** A sentence with elements in it, such as a name in bold. */
export const rich = (text: Text, values: Record<string, ReactNode>): ReactNode[] =>
  (isArabic ? ar[text] : text).split(/\{(\w+)\}/).map((part, i) => createElement(Fragment, { key: i }, i % 2 ? values[part] : part));

/** What the server says is English. One it doesn't know stays as it is: that's better than nothing. */
export function fromServer(text: string, arabic = isArabic): string {
  if (!arabic) return text;
  if (Object.hasOwn(ar, text)) return ar[text as Text];
  if (text === 'a minute') return 'دقيقة';
  // "5 minutes" and "15 minutes" are different words in Arabic.
  const wait = /^(\d+) (minute|hour)s?$/.exec(text);
  if (wait) return new Intl.NumberFormat('ar-EG-u-nu-latn', { style: 'unit', unit: wait[2]!, unitDisplay: 'long' }).format(Number(wait[1]));
  for (const [english, translated] of Object.entries(ar)) {
    if (!english.includes('{')) continue;
    const names: string[] = [];
    const pattern = english.split(/\{(\w+)\}/).map((part, i) => {
      if (i % 2 === 0) return part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      names.push(part);
      return '(.+?)';
    }).join('');
    // A sentence that is mostly values would fit anything.
    if (english.replace(/\{\w+\}/g, '').length < 20) continue;
    const found = new RegExp(`^${pattern}$`).exec(text);
    if (found) return fill(translated, Object.fromEntries(names.map((name, i) => [name, fromServer(found[i + 1]!, arabic)])));
  }
  return text;
}

export function changeLanguage() {
  localStorage.setItem('language', isArabic ? 'en' : 'ar');
  location.reload();
}
