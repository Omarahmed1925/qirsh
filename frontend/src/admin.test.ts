import { createElement } from 'react';
import { renderToString } from 'react-dom/server';
import { beforeEach, describe as group, expect, it, vi } from 'vitest';
import type { AdminHeldPayment, AdminTransfer, AdminWallet, Transfer } from './api';

// App loads the 3D coin lazily, and Node can't draw it.
vi.mock('./stage/Stage', () => ({ default: () => null }));

const storage = () => {
  const items = new Map<string, string>();
  return {
    getItem: (name: string) => items.get(name) ?? null,
    setItem: (name: string, value: string) => { items.set(name, value); },
    removeItem: (name: string) => { items.delete(name); },
  };
};

const login = (claims: object) => [{ alg: 'HS256' }, { sub: '2', email: 'mona@example.com', ...claims }, 'signature']
  .map((part) => Buffer.from(JSON.stringify(part)).toString('base64url')).join('.');

beforeEach(() => {
  vi.resetModules();
  vi.stubGlobal('sessionStorage', storage());
  vi.stubGlobal('localStorage', storage());
  vi.stubGlobal('location', { hash: '', pathname: '/', search: '' });
  vi.stubGlobal('matchMedia', () => ({ matches: false }));
  vi.stubGlobal('document', { documentElement: { dataset: {} } });
});

group('a transfer in your activity', () => {
  const transfer: Transfer = {
    id: 57, kind: 'SENT', counterparty: 'bob@x.com', amount: 15_000, createdAt: '2026-12-25T10:00:00Z', reversesTransferId: null,
  };
  const line = async (t: Partial<Transfer>) => {
    const { describe } = await import('./components/Activity');
    const { signed } = await import('./money');
    const shown = { ...transfer, ...t };
    return `${describe(shown)} ${signed(shown.kind, shown.amount)}`;
  };

  it('is a reversal, for the person who had sent the money', async () => {
    expect(await line({ kind: 'RECEIVED', reversesTransferId: 41 })).toBe('Reversal: payment to bob@x.com +150.00');
  });
  it('is a reversal, for the person who had received it', async () => {
    expect(await line({ kind: 'SENT', counterparty: 'alice@x.com', reversesTransferId: 41 }))
      .toBe('Reversal: payment from alice@x.com −150.00');
  });
  it('is a reversal of added money', async () => {
    expect(await line({ kind: 'SENT', counterparty: null, reversesTransferId: 41 })).toBe('Reversal: added money −150.00');
  });
  it('reads as before when it is not a reversal', async () => {
    expect(await line({})).toBe('To bob@x.com −150.00');
    expect(await line({ kind: 'RECEIVED' })).toBe('From bob@x.com +150.00');
    expect(await line({ kind: 'TOP_UP', counterparty: null })).toBe('Added money +150.00');
  });
});

group('who is an admin', () => {
  it.each([['ADMIN', true], ['USER', false], ['admin', false], ['ADMINISTRATOR', false], [undefined, false], [null, false]])(
    'role %s: %s', async (role, isAdmin) => {
      const { session } = await import('./api');
      session.start(login({ role }));
      expect(session.person()).toEqual({ email: 'mona@example.com', isAdmin });
      session.end();
      expect(session.person()).toBeNull();
    });

  it('reads an email with letters outside ASCII', async () => {
    const { session } = await import('./api');
    session.start(login({ email: 'münir@example.com' }));
    expect(session.person()?.email).toBe('münir@example.com');
  });

  it.each([['ADMIN', '#admin', true], ['ADMIN', '', true], ['USER', '#admin', false]])(
    'as %s at "%s"', async (role, hash, isAdmin) => {
      sessionStorage.setItem('qirsh.token', login({ role }));
      vi.stubGlobal('location', { hash, pathname: '/', search: '' });
      const { App } = await import('./App');
      const page = renderToString(createElement(App));
      expect(page).toContain('mona@example.com');
      expect(page.includes('>Admin</button>')).toBe(isAdmin && hash === '');
      expect(page.includes('>Your wallet</button>')).toBe(isAdmin && hash === '#admin');
      expect(page.includes('Loading your wallet')).toBe(hash === '' || !isAdmin);
    });
});

group('the words on the admin page', () => {
  const payment: AdminTransfer = {
    id: 41, from: 'alice@x.com', to: 'bob@x.com', amount: 15_000, createdAt: '2026-12-25T10:00:00Z',
    reversesTransferId: null, reversalId: null, admin: null, reason: null,
  };
  const back: AdminTransfer = {
    ...payment, id: 57, from: 'bob@x.com', to: 'alice@x.com', reversesTransferId: 41, admin: 'admin@x.com', reason: 'Sent twice',
  };

  it('for a payment', async () => {
    const { question, reversed, title } = await import('./components/AdminTransfers');
    expect(title(payment)).toBe('alice@x.com to bob@x.com');
    expect(question(payment)).toBe('Move 150.00 EGP from bob@x.com back to alice@x.com?');
    expect(reversed(payment)).toBe('Reversed. 150.00 EGP went back to alice@x.com.');
    expect(title(back)).toBe('bob@x.com to alice@x.com');
  });

  it('for added money', async () => {
    const { question, reversed, title } = await import('./components/AdminTransfers');
    const added = { ...payment, from: null };
    expect(title(added)).toBe('Added money to bob@x.com');
    expect(question(added)).toBe('Take back the 150.00 EGP that bob@x.com added?');
    expect(reversed(added)).toBe('Reversed. 150.00 EGP was taken back from bob@x.com.');
    expect(title({ ...back, to: null })).toBe('Added money, taken back from bob@x.com');
  });

  it('a transfer can be reversed for 30 days', async () => {
    const { isTooOld } = await import('./components/AdminTransfers');
    expect(isTooOld(payment, Date.parse('2027-01-24T10:00:00Z'))).toBe(false);
    expect(isTooOld(payment, Date.parse('2027-01-24T10:00:01Z'))).toBe(true);
  });

  it('puts a reversal on top and links the first transfer to it', async () => {
    const { withReversal } = await import('./components/AdminTransfers');
    const other = { ...payment, id: 50 };
    const after = [back, other, { ...payment, reversalId: 57 }];
    expect(withReversal([other, payment], back)).toEqual(after);
    // The list was loaded again before the answer came: for everyone, or for someone else.
    expect(withReversal(after, back)).toEqual(after);
    expect(withReversal([other], back)).toEqual([other]);
  });
});

group('freezing a wallet', () => {
  it.each([
    ['', 'Enter a reason.'], ['  \n', 'Enter a reason.'], [' ok ', null],
    ['x'.repeat(500), null], ['x'.repeat(501), 'Use at most 500 characters.'],
    ['\u{1F512}'.repeat(500), null], // two units each in JavaScript, and one character
  ])('checks a reason (%#)', async (reason, problem) => {
    const { reasonProblem } = await import('./components/AdminWallets');
    expect(reasonProblem(reason)).toBe(problem);
  });

  it('keeps the newest of two answers about a wallet', async () => {
    const { newer } = await import('./components/AdminWallets');
    const change = (id: number) => ({ id, status: 'FROZEN' as const, reason: 'r', admin: 'a@x.com', createdAt: '2026-12-25T10:00:00Z' });
    const before: AdminWallet = { id: 7, email: 'bob@x.com', status: 'ACTIVE', history: [], hasOlder: false };
    const after: AdminWallet = { ...before, status: 'FROZEN', history: [change(3)] };
    expect(newer(before, after)).toBe(after);
    expect(newer(after, before)).toBe(after);
    const other = { ...before, id: 8 };
    expect(newer(other, after), 'the admin searched for someone else').toBe(other);
  });
});

group('the words about a payment that waits', () => {
  const payment: AdminHeldPayment = {
    id: 3, from: 'alice@x.com', to: 'bob@x.com', amount: 600_000, createdAt: '2026-12-25T10:00:00Z', reasons: ['NEW_RECIPIENT'],
  };

  it('ask before anything is decided, and say what was done', async () => {
    const { DECISIONS, REASONS } = await import('./components/AdminHeldTransfers');
    const { release, decline } = DECISIONS;
    expect(release.question(payment)).toBe('Send 6,000.00 EGP from alice@x.com to bob@x.com?');
    expect(release.confirm(payment)).toBe('Release 6,000.00 EGP');
    expect(release.done(payment)).toBe('Released. 6,000.00 EGP went to bob@x.com.');
    expect(decline.question(payment)).toBe("Decline this payment? alice@x.com will see that it wasn't sent.");
    expect(decline.confirm(payment)).toBe('Decline payment');
    expect(decline.done(payment)).toBe('Declined. No money moved.');
    expect(REASONS).toEqual({ NEW_RECIPIENT: 'Large amount to someone new', DAILY_TOTAL: 'Large total in 24 hours' });
  });
});
