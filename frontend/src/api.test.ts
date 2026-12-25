import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Transfer } from './api';

// App loads the 3D card lazily, and Node can't draw it.
vi.mock('./stage/Stage', () => ({ default: () => null }));

class FakeStorage {
  readonly items = new Map<string, string>();
  getItem(name: string) { return this.items.get(name) ?? null; }
  setItem(name: string, value: string) { this.items.set(name, value); }
  removeItem(name: string) { this.items.delete(name); }
}

const ALICE = 'alice@example.com', CAROL = 'carol@example.com', BOB = 'bob@example.com';
const TRANSFER: Transfer = { id: 7, kind: 'SENT', counterparty: BOB, amount: 15_000, createdAt: '2026-12-25T10:00:00Z' };

/** What the API gives at login. Every login gets another token. */
let logins = 0;
const newToken = (userId: string, email: string) => [{ alg: 'HS256' }, { sub: userId, email, name: '~?~?', iat: ++logins }, 'signature']
  .map((part) => Buffer.from(JSON.stringify(part)).toString('base64url')).join('.');

const json = (status: number, body: unknown) => () => Promise.resolve(new Response(JSON.stringify(body), { status }));
const confirmed = json(201, TRANSFER);
const lost = () => Promise.reject(new TypeError('Failed to fetch'));

/** An answer that arrives when the test says so. */
function heldAnswer() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((r) => { resolve = r; });
  return { promise, resolve };
}

let disk: FakeStorage;
let answer: () => Promise<Response>;
/** The Idempotency-Key of each payment that left the browser, in order. */
let keys: (string | null)[];

/** A page load. Tabs share local storage, and each has its own session storage. */
async function openTab() {
  vi.stubGlobal('sessionStorage', new FakeStorage());
  vi.resetModules();
  return import('./api');
}

const unconfirmed = () => [...disk.items].filter(([name]) => name !== 'theme');

beforeEach(() => {
  disk = new FakeStorage();
  disk.setItem('theme', 'dark');
  keys = [];
  answer = lost;
  vi.stubGlobal('localStorage', disk);
  vi.stubGlobal('fetch', (_: string, init: RequestInit) => {
    if (init.method === 'POST') keys.push(new Headers(init.headers).get('Idempotency-Key'));
    return answer();
  });
});

type Api = Awaited<ReturnType<typeof openTab>>['api'];
const payments: [string, (api: Api) => Promise<Transfer>][] = [
  ['sending', (api) => api.send(BOB, 15_000)],
  ['adding money', (api) => api.topUp(15_000)],
];

describe.each(payments)('%s', (_, pay) => {
  it('repeats a lost payment with the same key after a new login (1)', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    await expect(pay(api)).rejects.toMatchObject({ code: 'OFFLINE' });
    session.end();
    session.start(newToken('2', ALICE));
    await expect(pay(api)).rejects.toMatchObject({ code: 'OFFLINE' });

    expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
    expect(keys).toEqual([keys[0], keys[0]]);
  });

  it('repeats it with the same key in a new tab (3)', async () => {
    const first = await openTab();
    first.session.start(newToken('2', ALICE));
    await expect(pay(first.api)).rejects.toThrow();

    const second = await openTab();
    expect(second.session.exists()).toBe(false);
    second.session.start(newToken('2', ALICE));
    await expect(pay(second.api)).rejects.toThrow();
    expect(keys).toEqual([keys[0], keys[0]]);
  });

  it('gives another account its own key and leaves the first alone (4)', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    await expect(pay(api)).rejects.toThrow();
    const alices = unconfirmed();
    session.end();
    session.start(newToken('3', CAROL));
    await expect(pay(api)).rejects.toThrow();

    expect(keys[1]).not.toBe(keys[0]);
    expect(unconfirmed()).toHaveLength(2);
    expect(unconfirmed()).toEqual(expect.arrayContaining(alices));
  });

  it('deletes the key once the server confirms, so the next one is a new payment (5)', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    answer = confirmed;
    await expect(pay(api)).resolves.toEqual(TRANSFER);
    expect(unconfirmed()).toEqual([]);
    await pay(api);
    expect(keys[1]).not.toBe(keys[0]);
  });

  it('sends nothing when the key cannot be saved (8)', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    disk.setItem = () => { throw new DOMException('full', 'QuotaExceededError'); };
    await expect(pay(api)).rejects.toMatchObject({
      message: "Your browser couldn't save this payment, so we didn't send it. Allow Qirsh to store data, then try again.",
    });
    expect(keys).toEqual([]);
  });

  it('stores no email address and no login token (9)', async () => {
    const { api, session } = await openTab();
    const token = newToken('2', ALICE);
    session.start(token);
    await expect(pay(api)).rejects.toThrow();

    const [[name, value]] = unconfirmed() as [[string, string]];
    expect(name).toMatch(/^qirsh\.unconfirmed\.[0-9a-f]{64}$/);
    expect(value).toBe(keys[0]);
    for (const secret of [ALICE, BOB, token, ...token.split('.')]) expect(name + value).not.toContain(secret);
  });
});

it('keeps different payments apart', async () => {
  const { api, session } = await openTab();
  session.start(newToken('2', ALICE));
  for (const pay of [() => api.send(BOB, 100), () => api.send(BOB, 200), () => api.send(CAROL, 100), () => api.topUp(100)]) {
    await expect(pay()).rejects.toThrow();
  }
  expect(new Set(keys).size).toBe(4);
  expect(unconfirmed()).toHaveLength(4);
});

describe('when the login ends, the token goes and the key stays (2)', () => {
  async function loseAPayment() {
    const tab = await openTab();
    tab.session.start(newToken('2', ALICE));
    await expect(tab.api.send(BOB, 15_000)).rejects.toThrow();
    const before = unconfirmed();
    expect(before).toHaveLength(1);
    return { ...tab, before };
  }
  const tokenIsGone = () => expect(sessionStorage.getItem('qirsh.token')).toBeNull();

  it('by logging out', async () => {
    const { session, before } = await loseAPayment();
    session.end();
    tokenIsGone();
    expect(unconfirmed()).toEqual(before);
  });

  it('by a 401', async () => {
    const { api, session, before } = await loseAPayment();
    answer = json(401, { code: 'UNAUTHORIZED', detail: 'Log in again.' });
    await expect(api.wallet()).rejects.toMatchObject({ code: 'UNAUTHORIZED' });
    expect(session.exists()).toBe(false);
    tokenIsGone();
    expect(unconfirmed()).toEqual(before);
  });

  it('by opening an email link', async () => {
    const { session, before } = await loseAPayment();
    vi.stubGlobal('location', { hash: '#verify=abc', pathname: '/', search: '' });
    vi.stubGlobal('document', { documentElement: { dataset: {} } });
    vi.stubGlobal('matchMedia', () => ({ matches: true }));
    const { App } = await import('./App');
    expect(session.exists()).toBe(true);
    renderToString(createElement(App));
    expect(session.exists()).toBe(false);
    tokenIsGone();
    expect(unconfirmed()).toEqual(before);
  });
});

describe('the key stays until this payment is confirmed (6)', () => {
  it.each([
    ['the answer is lost', lost],
    ['the answer is cut off', () => Promise.resolve(new Response('{"id":', { status: 201 }))],
    ['the server refuses', json(422, { code: 'INSUFFICIENT_BALANCE', detail: 'Your balance is too low for this transfer.' })],
    ['the server fails', json(500, {})],
    ['the login has expired', json(401, { code: 'UNAUTHORIZED' })],
  ])('when %s', async (_, outcome) => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    answer = outcome;
    await expect(api.send(BOB, 15_000)).rejects.toThrow();
    expect(unconfirmed().map(([, key]) => key)).toEqual([keys[0]]);
  });

  it('when the answer arrives after the login changed', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    const late = heldAnswer();
    answer = () => late.promise;
    const paying = api.send(BOB, 15_000);
    await vi.waitFor(() => expect(keys).toHaveLength(1));
    session.end();
    session.start(newToken('3', CAROL));
    late.resolve(await confirmed());
    await expect(paying).rejects.toMatchObject({ code: 'LOGIN_CHANGED' });
    expect(unconfirmed().map(([, key]) => key)).toEqual([keys[0]]);
  });
});

it("sends nothing if the login changes before the payment leaves, so it can't come from someone else's wallet", async () => {
  const { api, session } = await openTab();
  session.start(newToken('2', ALICE));
  const paying = api.send(BOB, 15_000);
  session.start(newToken('3', CAROL));
  await expect(paying).rejects.toMatchObject({ code: 'LOGIN_CHANGED' });
  expect(keys).toEqual([]);
});

it('a late confirmation leaves the key of a newer payment alone (7)', async () => {
  const first = await openTab();
  first.session.start(newToken('2', ALICE));
  const late = heldAnswer();
  answer = () => late.promise;
  const paying = first.api.send(BOB, 15_000);
  await vi.waitFor(() => expect(keys).toHaveLength(1));

  // Meanwhile another tab confirms that payment and starts the next one, whose answer gets lost.
  const second = await openTab();
  second.session.start(newToken('2', ALICE));
  answer = confirmed;
  await second.api.send(BOB, 15_000);
  expect(keys[1]).toBe(keys[0]);
  answer = lost;
  await expect(second.api.send(BOB, 15_000)).rejects.toThrow();
  expect(keys[2]).not.toBe(keys[0]);

  late.resolve(await confirmed());
  await paying;
  expect(unconfirmed().map(([, key]) => key)).toEqual([keys[2]]);
});

it('explains itself when the browser blocks storage completely (8)', async () => {
  const { api, session } = await openTab();
  session.start(newToken('2', ALICE));
  vi.stubGlobal('localStorage', { getItem() { throw new DOMException('denied', 'SecurityError'); } });
  await expect(api.send(BOB, 15_000)).rejects.toThrow("Your browser couldn't save this payment");
  expect(keys).toEqual([]);
});

it.each([
  ['the newest loaded one', 9, [9, 8, 5], true],
  ['an older loaded one', 5, [9, 8, 5], true],
  ['older than everything loaded', 2, [9, 8, 5], true],
  ['between two loaded ones', 6, [9, 8, 5], true],
  ['newer than everything loaded', 10, [9, 8, 5], false],
  ['the first ever', 1, [], false],
])('knows whether a transfer had already gone through: %s (10)', async (_, id, loaded, expected) => {
  const { alreadyWentThrough } = await openTab();
  expect(alreadyWentThrough({ ...TRANSFER, id }, loaded.map((other) => ({ ...TRANSFER, id: other })))).toBe(expected);
});
