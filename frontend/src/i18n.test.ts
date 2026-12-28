import { readFileSync, readdirSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { ar } from './ar';
import { fromServer, translate, type Text } from './i18n';

const valuesIn = (text: string) => (text.match(/\{\w+\}/g) ?? []).sort();

describe('the Arabic texts', () => {
  it.each(Object.entries(ar))('%s', (english, arabic) => {
    expect(valuesIn(arabic), 'the same values').toEqual(valuesIn(english));
    expect(arabic).toMatch(/[\u0600-\u06ff]/);
  });
  it('fills in the values', () => {
    expect(translate(false, 'To {counterparty}', { counterparty: 'a@example.com' })).toBe('To a@example.com');
    expect(translate(true, 'To {counterparty}', { counterparty: 'a@example.com' })).toBe('إلى a@example.com');
  });
});

describe('what the server says', () => {
  it('is translated with its values', () => {
    expect(fromServer('This wallet is already frozen.', true)).toBe(ar['This wallet is already frozen.']);
    expect(fromServer('Too many wrong passwords. Try again in 5 minutes.', true)).toMatch(/بعد 5 دقائق\.$/);
    expect(fromServer('You sent 10 payments in a minute, which is the most. Try again in 1 minute.', true)).toMatch(/10 دفعات خلال دقيقة.*دقيقة/);
    expect(fromServer('This request has ended. It was already paid.', true)).toBe('انتهى هذا الطلب. سبق دفعه.');
  });
  it('stays as it is in English, and when it is new', () => {
    expect(fromServer('This wallet is already frozen.', false)).toBe('This wallet is already frozen.');
    expect(fromServer('Something nobody translated.', true)).toBe('Something nobody translated.');
  });

  // Every message that is one piece of text in the server's code. Those with values in them are checked above.
  const folder = new URL('../../backend/src/main/java/com/qirsh/', import.meta.url);
  const code = (readdirSync(folder, { recursive: true }) as string[]).filter((name) => name.endsWith('.java'))
    .map((name) => readFileSync(new URL(name.replaceAll('\\', '/'), folder), 'utf8')).join('\n')
    .replace(/"\s*\+\s*"/g, '');
  const messages = [
    ...code.matchAll(/ApiException\.\w+\(\s*"[A-Z_]+",\s*"([^"]+)"\)/g),
    ...code.matchAll(/new ApiException\(HttpStatus\.\w+, "[A-Z_]+",\s*"([^"]+)"\)/g),
    ...code.matchAll(/message = "([^"]+)"\)/g),
  ].map((found) => found[1]!);
  it('finds the messages', () => expect(messages.length).toBeGreaterThan(60));
  it.each([...new Set(messages)])('has "%s"', (message) => expect(Object.keys(ar)).toContain(message as Text));
});
