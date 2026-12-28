import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { HeldPayment, Transfer } from './api';

// App loads the 3D coin lazily, and Node can't draw it.
vi.mock('./stage/Stage', () => ({ default: () => null }));

class FakeStorage {
  readonly items = new Map<string, string>();
  get length() { return this.items.size; }
  key(index: number) { return [...this.items.keys()][index] ?? null; }
  getItem(name: string) { return this.items.get(name) ?? null; }
  setItem(name: string, value: string) { this.items.set(name, value); }
  removeItem(name: string) { this.items.delete(name); }
}

const ALICE = 'alice@example.com', CAROL = 'carol@example.com', BOB = 'bob@example.com';
const TRANSFER: Transfer = { id: 7, kind: 'SENT', counterparty: BOB, jar: null, amount: 15_000, note: null, createdAt: '2026-12-25T10:00:00Z', reversesTransferId: null };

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
/** The last request that left the browser. */
let last: { url: string; authorization: string | null };

/** A page load. Tabs share local storage, and each has its own session storage. */
async function openTab() {
  vi.stubGlobal('sessionStorage', new FakeStorage());
  vi.resetModules();
  return import('./api');
}

const unconfirmed = () => [...disk.items].filter(([name]) => name !== 'theme');
/** Loses this payment once, so its key is stored, and then changes that key. */
async function storeKey(pay: () => Promise<unknown>, value: string) {
  answer = lost;
  await expect(pay()).rejects.toMatchObject({ code: 'OFFLINE' });
  disk.setItem(unconfirmed()[0]![0], value);
  keys = [];
}
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

beforeEach(() => {
  disk = new FakeStorage();
  disk.setItem('theme', 'dark');
  keys = [];
  answer = lost;
  vi.stubGlobal('localStorage', disk);
  vi.stubGlobal('fetch', (url: string, init: RequestInit) => {
    last = { url, authorization: new Headers(init.headers).get('Authorization') };
    if (init.method === 'POST') keys.push(new Headers(init.headers).get('Idempotency-Key'));
    return answer();
  });
});

type Api = Awaited<ReturnType<typeof openTab>>['api'];
const payments: [string, (api: Api) => Promise<unknown>, string][] = [
  ['sending', (api) => api.send(BOB, 15_000),
    "Your browser couldn't save this payment, so we didn't send it. Allow Qirsh to store data, then try again."],
  ['adding money', (api) => api.topUp(15_000),
    "Your browser couldn't save this, so we didn't add the money. Allow Qirsh to store data, then try again."],
];

describe.each(payments)('%s', (_, pay, notSaved) => {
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
    await expect(pay(api)).rejects.toMatchObject({ message: notSaved });
    expect(keys).toEqual([]);
  });

  it('forgets a key the server says belongs to another transfer, so trying again is a new payment', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    answer = json(409, { code: 'IDEMPOTENCY_KEY_REUSED', detail: 'This Idempotency-Key was already used for a different request.' });
    await expect(pay(api)).rejects.toMatchObject({
      message: "We couldn't repeat your earlier try, and nothing was moved just now. Check your activity, then try again.",
    });
    expect(unconfirmed()).toEqual([]);
    expect(keys).toHaveLength(1);

    answer = confirmed;
    await expect(pay(api)).resolves.toEqual(TRANSFER);
    expect(keys[1]).toMatch(/^[0-9a-f-]{36}$/);
    expect(keys[1]).not.toBe(keys[0]);
  });

  it.each([
    ['a word', 'abc'],
    ['empty', ''],
    ['text that cannot be a header', 'مفتاح\n'],
    ['a UUID with something after it', '0b9f3a52-6c1d-4e8f-9a7b-2d5c8e1f4a60\n'],
    ['a UUID without its hyphens', '0b9f3a526c1d4e8f9a7b2d5c8e1f4a60'],
    ['a UUID with a letter that is not a hex digit', '0b9f3a52-6c1d-4e8f-9a7b-2d5c8e1f4a6g'],
  ])('sends nothing and deletes the stored key when it is damaged: %s', async (_, damaged) => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    await storeKey(() => pay(api), damaged);
    answer = confirmed;
    await expect(pay(api)).rejects.toMatchObject({
      code: 'IDEMPOTENCY_KEY_REUSED',
      message: "We couldn't repeat your earlier try, and nothing was moved just now. Check your activity, then try again.",
    });
    expect(keys).toEqual([]);
    expect(unconfirmed()).toEqual([]);
  });

  it('gives the next try one new key after a damaged one, also when it is made twice at the same time', async () => {
    const { api, session } = await openTab();
    session.start(newToken('2', ALICE));
    await storeKey(() => pay(api), 'abc');
    await expect(pay(api)).rejects.toMatchObject({ code: 'IDEMPOTENCY_KEY_REUSED' });
    // Neither is answered before both have left.
    const late = heldAnswer();
    answer = () => late.promise.then((response) => response.clone());
    const both = Promise.all([pay(api), pay(api)]);
    await vi.waitFor(() => expect(keys).toHaveLength(2));
    late.resolve(await confirmed());
    await both;
    expect(keys[0]).toMatch(UUID);
    expect(keys).toEqual([keys[0], keys[0]]);
    expect(unconfirmed()).toEqual([]);
  });

  it.each(['0b9f3a52-6c1d-4e8f-9a7b-2d5c8e1f4a60', '0B9F3A52-6C1D-4E8F-9A7B-2D5C8E1F4A60'])(
    'sends a stored UUID unchanged: %s', async (key) => {
      const { api, session } = await openTab();
      session.start(newToken('2', ALICE));
      await storeKey(() => pay(api), key);
      answer = confirmed;
      await expect(pay(api)).resolves.toEqual(TRANSFER);
      expect(keys).toEqual([key]);
      expect(unconfirmed()).toEqual([]);
    });

  it.each(['getItem', 'removeItem'] as const)(
    'returns the transfer although storage fails in %s after the server confirmed', async (method) => {
      const { api, session } = await openTab();
      session.start(newToken('2', ALICE));
      answer = () => {
        Object.assign(disk, { [method]: () => { throw new DOMException('denied', 'SecurityError'); } });
        return confirmed();
      };
      await expect(pay(api)).resolves.toEqual(TRANSFER);
      Reflect.deleteProperty(disk, method);

      // The key is still there, so the same payment is a repeat and can't move money twice.
      answer = lost;
      await expect(pay(api)).rejects.toThrow();
      expect(keys).toEqual([keys[0], keys[0]]);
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

it('a rejected key that another tab has replaced leaves the newer one alone', async () => {
  const { api, session } = await openTab();
  session.start(newToken('2', ALICE));
  answer = () => {
    disk.setItem(unconfirmed()[0]![0], 'the newer key');
    return json(409, { code: 'IDEMPOTENCY_KEY_REUSED' })();
  };
  await expect(api.send(BOB, 15_000)).rejects.toMatchObject({ code: 'IDEMPOTENCY_KEY_REUSED' });
  expect(unconfirmed().map(([, key]) => key)).toEqual(['the newer key']);
});

describe('knows whether a payment is unconfirmed', () => {
  async function loseBobs() {
    const tab = await openTab();
    tab.session.start(newToken('2', ALICE));
    expect(tab.hasUnconfirmed()).toBe(false);
    await expect(tab.api.send(BOB, 15_000)).rejects.toThrow();
    return tab;
  }

  it('when its answer was lost, also in a new tab', async () => {
    const first = await loseBobs();
    expect(await first.isUnconfirmed(BOB, 15_000)).toBe(true);
    expect(first.hasUnconfirmed()).toBe(true);

    const second = await openTab();
    expect(await second.isUnconfirmed(BOB, 15_000)).toBe(false); // Not logged in, so nobody's payment.
    second.session.start(newToken('2', ALICE));
    expect(await second.isUnconfirmed(BOB, 15_000)).toBe(true);
    expect(second.hasUnconfirmed()).toBe(true);
  });

  it('but not for another recipient, amount or account', async () => {
    const { isUnconfirmed, session } = await loseBobs();
    expect(await isUnconfirmed(CAROL, 15_000)).toBe(false);
    expect(await isUnconfirmed(BOB, 15_001)).toBe(false);
    session.end();
    session.start(newToken('3', CAROL));
    expect(await isUnconfirmed(BOB, 15_000)).toBe(false);
  });

  it('but not after it is confirmed', async () => {
    const { api, isUnconfirmed, hasUnconfirmed } = await loseBobs();
    answer = confirmed;
    await api.send(BOB, 15_000);
    expect(await isUnconfirmed(BOB, 15_000)).toBe(false);
    expect(hasUnconfirmed()).toBe(false);
  });

  it('but not when storage cannot be read', async () => {
    const { isUnconfirmed, hasUnconfirmed } = await loseBobs();
    const denied = () => { throw new DOMException('denied', 'SecurityError'); };
    vi.stubGlobal('localStorage', { get length() { return denied(); }, key: denied, getItem: denied });
    expect(await isUnconfirmed(BOB, 15_000)).toBe(false);
    expect(hasUnconfirmed()).toBe(false);
  });
});

describe('when the login ends, the token goes and the key stays (2, 003: 8)', () => {
  async function loseAPayment() {
    const tab = await openTab();
    // What an older version left behind, with the recipient's email in it.
    sessionStorage.setItem('qirsh.unconfirmed', JSON.stringify({ [`send ${BOB} 15000`]: 'a key' }));
    tab.session.start(newToken('2', ALICE));
    await expect(tab.api.send(BOB, 15_000)).rejects.toThrow();
    const before = unconfirmed();
    expect(before).toHaveLength(1);
    return { ...tab, before };
  }
  const tokenIsGone = () => {
    expect(sessionStorage.getItem('qirsh.token')).toBeNull();
    expect(sessionStorage.getItem('qirsh.unconfirmed')).toBeNull();
  };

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

describe('a payment that an admin has to check', () => {
  const HELD: HeldPayment = { id: 3, status: 'HELD', counterparty: BOB, amount: 600_000, note: null, createdAt: '2026-12-25T10:00:00Z' };

  it.each([['still waits', 202, 'HELD'], ['was declined', 200, 'DECLINED']] as const)(
    'has its answer when it %s, so the next one is a new payment', async (_, status, state) => {
      const { api, isHeld, isUnconfirmed, session } = await openTab();
      session.start(newToken('2', ALICE));
      answer = lost;
      await expect(api.send(BOB, 600_000)).rejects.toMatchObject({ code: 'OFFLINE' });
      const payment = { ...HELD, status: state };
      answer = json(status, payment);
      const outcome = await api.send(BOB, 600_000);
      expect(outcome).toEqual(payment);
      expect(isHeld(outcome)).toBe(true);
      expect(unconfirmed()).toEqual([]);
      expect(await isUnconfirmed(BOB, 600_000)).toBe(false);

      await api.send(BOB, 600_000);
      expect(keys[1], 'the try after the lost answer').toBe(keys[0]);
      expect(keys[2]).toMatch(UUID);
      expect(keys[2]).not.toBe(keys[0]);
    });

  it('is a normal transfer once it was released', async () => {
    const { api, isHeld, session } = await openTab();
    session.start(newToken('2', ALICE));
    answer = confirmed;
    expect(isHeld(await api.send(BOB, 15_000))).toBe(false);
  });

  it('says whether it waits or was declined', async () => {
    const { announceHeld, stateOf } = await import('./components/HeldPayments');
    const declined: HeldPayment = { ...HELD, status: 'DECLINED' };
    expect(announceHeld(HELD))
      .toBe(`6,000.00 EGP to ${BOB} is waiting for a check. It hasn't left your wallet, so don't send it again.`);
    expect(announceHeld(declined))
      .toBe(`6,000.00 EGP to ${BOB} wasn't sent. It was declined after a check, and no money moved.`);
    expect(stateOf(HELD)).toBe('Waiting for a check');
    expect(stateOf(declined)).toBe('Not sent: declined after a check');
  });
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

describe('says what happened, and how to pay again when an earlier try had already gone through', () => {
  const added: Transfer = { ...TRANSFER, kind: 'TOP_UP', counterparty: null };
  const EARLIER = 'Your earlier 150.00 EGP had already gone through, so nothing more was moved.';

  it.each([
    ['one piaster short', 14_999, 'To pay again, add money first, then send it once more.'],
    ['zero', 0, 'To pay again, add money first, then send it once more.'],
    ['just enough', 15_000, 'To pay again, send it once more.'],
    ['more than enough', 15_001, 'To pay again, send it once more.'],
  ])('sending, with a balance that is %s', async (_, balance, next) => {
    const { announce } = await import('./components/Activity');
    expect(announce(TRANSFER, true, balance)).toBe(`${EARLIER} ${next}`);
  });

  it.each([0, 14_999, 15_000])('adding money, with a balance of %i', async (balance) => {
    const { announce } = await import('./components/Activity');
    expect(announce(added, true, balance)).toBe(`${EARLIER} To add more, add it once more.`);
  });

  it('at any balance when the money moved just now', async () => {
    const { announce } = await import('./components/Activity');
    for (const balance of [0, 15_000]) {
      expect(announce(TRANSFER, false, balance)).toBe(`Sent 150.00 EGP to ${BOB}`);
      expect(announce(added, false, balance)).toBe('Added 150.00 EGP');
    }
  });
});

describe('an answer without a body', () => {
  it('is a success', async () => {
    const { api } = await openTab();
    answer = () => Promise.resolve(new Response(null, { status: 204 }));
    await expect(api.closeJar(1)).resolves.toBeUndefined();
  });
});

describe('downloading a statement', () => {
  // Not valid UTF-8, so reading it as text on the way would change it.
  const BYTES = new Uint8Array([0x25, 0x50, 0x44, 0x46, 0xe2, 0xe3, 0xcf, 0xd3, 0x00, 0xff, 0x0d, 0x0a]);
  const file = () => Promise.resolve(new Response(BYTES, { headers: { 'Content-Type': 'application/pdf' } }));
  const { signal } = new AbortController();

  async function logIn() {
    const tab = await openTab();
    const token = newToken('2', ALICE);
    tab.session.start(token);
    return { ...tab, token };
  }

  it.each(['pdf', 'csv'] as const)('sends the login and returns the bytes untouched (%s)', async (format) => {
    const { api, token } = await logIn();
    answer = file;
    const blob = await api.statement('2026-12', format, signal);
    expect(last).toEqual({ url: `/api/statements/2026-12?format=${format}`, authorization: `Bearer ${token}` });
    expect(new Uint8Array(await blob.arrayBuffer())).toEqual(BYTES);
  });

  it('lists the months', async () => {
    const { api, token } = await logIn();
    answer = json(200, { months: ['2026-12', '2026-11'] });
    await expect(api.statementMonths()).resolves.toEqual(['2026-12', '2026-11']);
    expect(last).toEqual({ url: '/api/statements', authorization: `Bearer ${token}` });
  });

  it.each([
    ['the server refuses', json(404, { code: 'STATEMENT_NOT_FOUND', detail: "There's no statement for this month." })],
    ['the server fails', json(500, {})],
    ['there is no connection', lost],
    ['the answer is not from the API', () => Promise.resolve(new Response('<html>', { status: 502 }))],
  ])('returns no file but the error other requests give, when %s', async (_, outcome) => {
    const { api, session } = await logIn();
    answer = outcome;
    const error = await api.wallet().catch((e: unknown) => e);
    expect(error).toMatchObject({ code: expect.any(String), message: expect.any(String) });
    await expect(api.statement('2026-12', 'pdf', signal)).rejects.toEqual(error);
    expect(session.exists()).toBe(true);
  });

  it('returns no file when the connection drops halfway', async () => {
    const { api } = await logIn();
    answer = () => Promise.resolve(new Response(new ReadableStream({
      start(body) { body.enqueue(BYTES); },
      pull(body) { body.error(new TypeError('network error')); },
    })));
    await expect(api.statement('2026-12', 'pdf', signal)).rejects.toMatchObject({ code: 'OFFLINE' });
  });

  it.each([['someone else logged in', true], ['the person logged out', false]])(
    'returns no file when %s meanwhile', async (_, someoneElse) => {
      const { api, session } = await logIn();
      const late = heldAnswer();
      answer = () => late.promise;
      const downloading = api.statement('2026-12', 'csv', signal);
      session.end();
      if (someoneElse) session.start(newToken('3', CAROL));
      late.resolve(await file());
      await expect(downloading).rejects.toMatchObject({ code: 'LOGIN_CHANGED' });
      expect(session.exists()).toBe(someoneElse);
    });

  it('ends the login on a 401', async () => {
    const { api, session } = await logIn();
    const ended = vi.fn();
    session.onEnded(ended);
    answer = json(401, { code: 'UNAUTHORIZED', detail: 'Log in to continue.' });
    await expect(api.statement('2026-12', 'pdf', signal)).rejects.toMatchObject({ code: 'UNAUTHORIZED' });
    expect(session.exists()).toBe(false);
    expect(ended).toHaveBeenCalledOnce();
  });
});
