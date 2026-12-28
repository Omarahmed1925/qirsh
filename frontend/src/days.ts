import { LOCALE } from './i18n';

/** Days in Cairo, as text like "2026-12-31". They are never made into a moment in another time zone. */
const cairo = new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Cairo', year: 'numeric', month: '2-digit', day: '2-digit' });
const inUtc = (day: string) => new Date(`${day}T00:00:00Z`);

export const todayInCairo = (now = new Date()): string => cairo.format(now);

export function plusDays(day: string, days: number): string {
  const date = inUtc(day);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}

/** The same day a year later. The 29th of February becomes the 28th, as on the server. */
export function plusYear(day: string): string {
  const next = `${Number(day.slice(0, 4)) + 1}${day.slice(4)}`;
  return next.endsWith('-02-29') ? next.replace('-29', '-28') : next;
}

const show = (options: Intl.DateTimeFormatOptions) => {
  const format = new Intl.DateTimeFormat(LOCALE, { ...options, timeZone: 'UTC' });
  return (day: string) => format.format(inUtc(day));
};
/** "Fri 1 Jan 2027" */
export const dayName = show({ weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
/** "Friday" */
export const weekday = show({ weekday: 'long' });
