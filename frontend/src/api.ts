import { fromServer, t, isArabic } from './i18n';

export interface Wallet {
  id: number;
  email: string;
  currency: string;
  balance: number;
  status: 'ACTIVE' | 'FROZEN';
}

export interface Transfer {
  id: number;
  kind: 'SENT' | 'RECEIVED' | 'TOP_UP' | 'TO_JAR' | 'FROM_JAR';
  counterparty: string | null;
  /** The savings jar's name, or null. */
  jar: string | null;
  amount: number;
  /** What the sender wrote, or null. */
  note: string | null;
  createdAt: string;
  /** The transfer that this one moved back. Null for a normal transfer. */
  reversesTransferId: number | null;
}

export interface TransferPage {
  items: Transfer[];
  page: number;
  hasMore: boolean;
}

/** A payment that an admin has to check first, or that ended without being sent. No money has moved. Its id isn't a transfer's id. */
export interface HeldPayment {
  id: number;
  status: 'HELD' | 'DECLINED' | 'CANCELLED' | 'EXPIRED';
  counterparty: string;
  amount: number;
  /** What the sender wrote, or null. */
  note: string | null;
  createdAt: string;
}

/** The newest 50. `hasMore` means that there are older ones. */
export interface HeldPaymentList {
  items: HeldPayment[];
  hasMore: boolean;
}

/** A savings jar. Its money isn't part of the balance. */
export interface Jar {
  id: number;
  name: string;
  balance: number;
  /** What the owner wants to save. */
  goal: number | null;
  createdAt: string;
}

/** Someone asks someone for money. CHECKING: it was paid, and an admin checks the payment first. */
export type Repeats = 'ONCE' | 'WEEKLY' | 'MONTHLY';
/** Days are like "2026-12-31", in Cairo. */
export interface PlannedPayment {
  id: number;
  counterparty: string;
  amount: number;
  note: string | null;
  repeats: Repeats;
  nextOn: string;
  /** The last day it couldn't be paid. */
  lastMissedOn: string | null;
}

/** What moved between people in one month, such as "2026-12". */
export interface MonthSpending {
  month: string;
  sent: number;
  received: number;
  people: { email: string; amount: number }[];
  toOthers: number;
}

export interface MoneyRequest {
  id: number;
  status: 'PENDING' | 'CHECKING' | 'PAID' | 'DECLINED' | 'CANCELLED' | 'EXPIRED';
  counterparty: string;
  amount: number;
  note: string | null;
  createdAt: string;
}

/** One place where the account is logged in. */
export interface OpenLogin { id: string; device: string; createdAt: string; current: boolean }
export interface Security { twoStep: boolean; recoveryCodesLeft: number; logins: OpenLogin[] }
/** For an authenticator app: `link` as a QR code, or `secret` typed in. */
export interface TwoStepSetup { secret: string; link: string }

/** Something that happened to the wallet. */
export interface News {
  id: number;
  kind: 'RECEIVED' | 'REQUESTED' | 'REQUEST_DECLINED' | 'PLANNED_SENT' | 'PLANNED_HELD' | 'PLANNED_MISSED' | 'HELD_RELEASED'
    | 'HELD_DECLINED' | 'HELD_EXPIRED' | 'TAKEN_BACK' | 'CAME_BACK' | 'FROZEN' | 'UNFROZEN';
  counterparty: string | null;
  amount: number | null;
  createdAt: string;
  read: boolean;
}

/** The newest 50. `unread` counts the older ones too. */
export interface NewsList { items: News[]; unread: number }

export interface RequestLists { toPay: MoneyRequest[]; asked: MoneyRequest[] }

/** Whether sending ended with a payment that is held or ended, and not with a transfer. */
export const isHeld = (payment: Transfer | HeldPayment): payment is HeldPayment => !('kind' in payment);

/** A transfer as an admin sees it. `from` is null when someone added money, and `to` when that was taken back. */
export interface AdminTransfer {
  id: number;
  from: string | null;
  to: string | null;
  amount: number;
  createdAt: string;
  /** Set on a reversal: the transfer it moved back, and the admin who did it. */
  reversesTransferId: number | null;
  admin: string | null;
  /** On a reversal: why. Null on the oldest ones. */
  reason: string | null;
  /** Set on a transfer that was moved back: the reversal. */
  reversalId: number | null;
  /** One side is the other's own savings jar. */
  jar: boolean;
}

export interface AdminTransferPage {
  items: AdminTransfer[];
  page: number;
  hasMore: boolean;
}

/** One freeze or unfreeze: what the wallet became, why, and the admin who did it. */
export interface WalletChange {
  id: number;
  status: Wallet['status'];
  reason: string;
  admin: string;
  createdAt: string;
}

/** A wallet as an admin sees it: without its balance. */
export interface AdminWallet {
  id: number;
  email: string;
  status: Wallet['status'];
  /** The newest 100 changes, newest first. */
  history: WalletChange[];
  /** Whether there are more than these. */
  hasOlder: boolean;
}

/** A payment that waits for an admin's decision. */
export interface AdminHeldPayment {
  id: number;
  from: string;
  to: string;
  amount: number;
  createdAt: string;
  /** Why it waits. At least one. */
  reasons: ('NEW_RECIPIENT' | 'DAILY_TOTAL')[];
}

export interface AdminHeldPaymentPage {
  items: AdminHeldPayment[];
  page: number;
  hasMore: boolean;
}

export type StatementFormat = 'pdf' | 'csv';

/** `code` is stable and comes from the API. OFFLINE means we never heard back, so the outcome is unknown. */
export class ApiError extends Error {
  constructor(readonly code: string, message: string, readonly fields: Record<string, string> = {}) {
    super(message);
  }
}

const TOKEN = 'qirsh.token';
const UNCONFIRMED = 'qirsh.unconfirmed.';
/** Where an older version kept unconfirmed payments, with the recipients' emails. */
const OLD_UNCONFIRMED = 'qirsh.unconfirmed';
// Session storage: a login survives a reload and ends with the tab.
let token = sessionStorage.getItem(TOKEN);
let onLoginEnded = () => {};

/** What a login token says about its account. */
const claimsOf = (login: string): { sub: string; jti?: string; email: string; role?: string } => {
  const text = atob(login.split('.')[1]!.replace(/-/g, '+').replace(/_/g, '/'));
  return JSON.parse(new TextDecoder().decode(Uint8Array.from(text, (byte) => byte.charCodeAt(0))));
};

export const session = {
  exists: () => token !== null,
  /** Who is logged in. `isAdmin` only decides what the app shows: the API checks the role itself, on every request. */
  person() {
    if (token === null) return null;
    const { email, role } = claimsOf(token);
    return { email, isAdmin: role === 'ADMIN' };
  },
  /** Ends the login on the server too, so its token is worthless from now on. If that doesn't arrive, it ends within the hour. */
  leave() {
    const id = token && claimsOf(token).jti;
    if (id) request<void>('POST', `/security/logins/${id}/end`).catch(() => {});
    session.end();
  },
  start(value: string) {
    token = value;
    sessionStorage.setItem(TOKEN, value);
  },
  /** Leaves the keys of unconfirmed payments, so repeating one after the next login can't pay twice. */
  end() {
    token = null;
    sessionStorage.removeItem(TOKEN);
    sessionStorage.removeItem(OLD_UNCONFIRMED);
  },
  onEnded(callback: () => void) {
    onLoginEnded = callback;
  },
};

/** The server's code for a key that already belongs to a different transfer. Also used for a damaged one. */
export const KEY_REUSED = 'IDEMPOTENCY_KEY_REUSED';

const loginChanged = () => new ApiError('LOGIN_CHANGED', t('Your login changed. Try again.'));

/** `file` is for an answer that is a file and not JSON. Its signal cancels the download. */
async function request<T>(method: string, path: string, body?: unknown, idempotencyKey?: string,
  file?: { signal: AbortSignal }): Promise<T> {
  let response: Response;
  let data: { code?: string; detail?: string; fields?: Record<string, string> } & T;
  const startedWith = token;
  const headers = new Headers();
  // For the language of the emails and files that come of it. The browser's own could be another one than the page's.
  headers.set('Accept-Language', isArabic ? 'ar' : 'en');
  if (body !== undefined) headers.set('Content-Type', 'application/json');
  if (token) headers.set('Authorization', `Bearer ${token}`);
  if (idempotencyKey) headers.set('Idempotency-Key', idempotencyKey);
  try {
    response = await fetch(`/api${path}`, {
      method, headers, body: body === undefined ? null : JSON.stringify(body), signal: file?.signal ?? null,
    });
    // 204 has no body. A body that was cut off is still an error.
    data = await (response.status === 204 ? undefined : file && response.ok ? response.blob() : response.json());
  } catch {
    throw new ApiError('OFFLINE', t("Can't reach Qirsh. Check your connection and try again."));
  }
  // Logged out, or logged in as someone else, while this was on its way: the answer isn't for this person.
  if (token !== startedWith) throw loginChanged();
  if (response.ok) return data;
  if (response.status === 401 && token) {
    session.end();
    onLoginEnded();
  }
  throw new ApiError(data.code ?? 'UNKNOWN', data.detail ? fromServer(data.detail) : t('Something went wrong. Try again.'),
    data.fields && Object.fromEntries(Object.entries(data.fields).map(([name, problem]) => [name, fromServer(problem)])));
}

const enter = async (action: 'login' | 'verify', body: { password: string; code: string | null; email?: string; token?: string }) => {
  const { accessToken } = await request<{ accessToken: string }>('POST', `/auth/${action}`, body);
  session.start(accessToken);
};

/** The token from an emailed link, or null if this page wasn't opened from one. */
export const linkToken = () => /^#verify=(.*)$/.exec(location.hash)?.[1] ?? null;

/** Takes the link out of the address bar and the history. */
export const forgetLink = () => {
  if (linkToken() !== null) history.replaceState(null, '', location.pathname + location.search);
};

/** The account a login token belongs to. */
const accountOf = (login: string): string => claimsOf(login).sub;

/**
 * Where a payment's key is stored. Keys outlive the login and the computer may be shared, so the name is a hash that
 * doesn't show who paid whom. `to` is null when adding money, and names the jar when it's one.
 */
async function storageName(account: string, to: string | null, amount: number): Promise<string> {
  const payment = new TextEncoder().encode(JSON.stringify([account, to, amount]));
  const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', payment));
  return UNCONFIRMED + Array.from(hash, (byte) => byte.toString(16).padStart(2, '0')).join('');
}

/** What the server accepts as a key. */
const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

/** The key this payment already has, even a damaged one, or a new one. It is always stored before it is used. */
function keyFor(name: string, adding: boolean): string {
  try {
    const known = localStorage.getItem(name);
    if (known !== null) return known;
    const key = crypto.randomUUID();
    localStorage.setItem(name, key);
    return key;
  } catch {
    throw new ApiError('NOT_SAVED', adding
      ? t("Your browser couldn't save this, so we didn't add the money. Allow Qirsh to store data, then try again.")
      : t("Your browser couldn't save this payment, so we didn't send it. Allow Qirsh to store data, then try again."));
  }
}

/** Another tab may have finished this payment already and started the next one. That key isn't ours to delete. */
function forgetKey(name: string, key: string) {
  try {
    if (localStorage.getItem(name) === key) localStorage.removeItem(name);
  } catch {
    // The key stays, so the same payment would be a repeat of this one. That never pays twice.
  }
}

/** Whether this payment was tried from this account and the server hasn't confirmed it. False if we can't tell. */
export async function isUnconfirmed(to: string | null, amount: number): Promise<boolean> {
  try {
    return token !== null && localStorage.getItem(await storageName(accountOf(token), to, amount)) !== null;
  } catch {
    return false;
  }
}

/** Whether this browser holds any unconfirmed payment. The names are hashes, so it can't say whose. */
export function hasUnconfirmed(): boolean {
  try {
    const names = Array.from({ length: localStorage.length }, (_, i) => localStorage.key(i));
    return names.some((name) => name?.startsWith(UNCONFIRMED));
  } catch {
    return false;
  }
}

/**
 * The key is damaged or belongs to another transfer, so it can never pay for this one. We don't retry with a new key: if
 * the stored one was changed, the first try may have gone through, and the person should look first.
 */
function cannotRepeat(name: string, key: string): ApiError {
  forgetKey(name, key);
  return new ApiError(KEY_REUSED,
    t("We couldn't repeat your earlier try, and nothing was moved just now. Check your activity, then try again."));
}

/**
 * Pays with one key per payment (which account, who to, and how much), kept in this browser until the server says what
 * came of it: the money moved, or an admin checks it first. If an answer gets lost, paying again is the same request, even in a new tab or after logging in again, so the
 * money can't move twice.
 */
async function pay<T>(to: string | null, amount: number, request: (key: string) => Promise<T>): Promise<T> {
  const login = token;
  if (login === null) throw loginChanged();
  const name = await storageName(accountOf(login), to, amount);
  // The request below uses the current login, so it must still be the one this key belongs to.
  if (token !== login) throw loginChanged();
  const key = keyFor(name, to === null);
  if (!UUID.test(key)) throw cannotRepeat(name, key);
  try {
    const answer = await request(key);
    forgetKey(name, key);
    return answer;
  } catch (error) {
    throw (error as ApiError).code === KEY_REUSED ? cannotRepeat(name, key) : error;
  }
}

/**
 * Whether a payment's answer is about an earlier payment, so nothing moved just now. `loaded` are the wallet's newest
 * transfers from before paying. Ids only grow within a wallet, so a transfer made just now is above all of them.
 */
export const alreadyWentThrough = (transfer: Transfer, loaded: Transfer[]) => loaded.some((t) => t.id >= transfer.id);

export const api = {
  /** Sends an email. The answer doesn't say whether the address already has an account. */
  register: (email: string) => request<{ email: string }>('POST', '/auth/register', { email }),
  /** `hasWallet`: the link gives that wallet a new password. `needsCode`: that takes a code from the authenticator app. */
  checkLink: (token: string) => request<{ email: string; hasWallet: boolean; needsCode: boolean }>('POST', '/auth/link', { token }),
  verify: (token: string, password: string, code = '') => enter('verify', { token, password, code: code || null }),
  login: (email: string, password: string, code = '') => enter('login', { email, password, code: code || null }),
  /** Of the emails to this person. */
  setLanguage: (language: 'EN' | 'AR') => request<void>('PUT', '/settings/language', { language }),
  security: () => request<Security>('GET', '/security'),
  startTwoStep: (password: string) => request<TwoStepSetup>('POST', '/security/two-step/start', { password }),
  /** Returns the recovery codes. They can't be asked for again. */
  confirmTwoStep: (code: string) =>
    request<{ recoveryCodes: string[] }>('POST', '/security/two-step/confirm', { code }).then(({ recoveryCodes }) => recoveryCodes),
  newRecoveryCodes: (password: string, code: string) =>
    request<{ recoveryCodes: string[] }>('POST', '/security/two-step/recovery-codes', { password, code }).then(({ recoveryCodes }) => recoveryCodes),
  stopTwoStep: (password: string, code: string) => request<void>('POST', '/security/two-step/stop', { password, code }),
  endLogin: (id: string) => request<void>('POST', `/security/logins/${id}/end`),
  endOtherLogins: () => request<void>('POST', '/security/logins/end-others'),
  wallet: () => request<Wallet>('GET', '/wallets/me'),
  transfers: (page = 0) => request<TransferPage>('GET', `/transfers?page=${page}&size=12`),
  /** The emails of the people you pay often, at most 3. */
  people: () => request<{ emails: string[] }>('GET', '/transfers/people').then(({ emails }) => emails),
  /** Your payments that wait for a check, and those declined or expired in the last 7 days. Newest first. */
  heldPayments: () => request<HeldPaymentList>('GET', '/transfers/held'),
  /** Needs no key: cancelling twice is the same as once. */
  cancelHeld: (heldId: number) => request<HeldPayment>('POST', `/transfers/held/${heldId}/cancel`),
  /** The months that have a statement, newest first, such as "2026-12". The first one is the current month. */
  statementMonths: () => request<{ months: string[] }>('GET', '/statements').then(({ months }) => months),
  statement: (month: string, format: StatementFormat, signal: AbortSignal) =>
    request<Blob>('GET', `/statements/${month}?format=${format}`, undefined, undefined, { signal }),
  topUp: (amount: number) =>
    pay(null, amount, (key) => request<Transfer>('POST', '/wallets/me/top-up', { amount }, key)),
  /** An unusual payment is held until an admin has checked it. */
  send: (toEmail: string, amount: number, note = '') =>
    pay(toEmail, amount, (key) => request<Transfer | HeldPayment>('POST', '/transfers', { toEmail, amount, note: note || null }, key)),
  requests: () => request<RequestLists>('GET', '/requests'),
  /** Needs no key, as all of these: the same request twice is one, and it can only be paid once. */
  ask: (fromEmail: string, amount: number, note: string) =>
    request<MoneyRequest>('POST', '/requests', { fromEmail, amount, note: note || null }),
  split: (fromEmails: string[], total: number, note: string) =>
    request<{ yourShare: number; asked: MoneyRequest[] }>('POST', '/requests/split', { fromEmails, total, note: note || null }),
  payRequest: (id: number) => request<Transfer | HeldPayment>('POST', `/requests/${id}/pay`),
  declineRequest: (id: number) => request<MoneyRequest>('POST', `/requests/${id}/decline`),
  cancelRequest: (id: number) => request<MoneyRequest>('POST', `/requests/${id}/cancel`),
  notifications: () => request<NewsList>('GET', '/notifications'),
  /** This one and all older ones. */
  readNotifications: (upTo: number) => request<void>('POST', `/notifications/${upTo}/read`),
  planned: () => request<{ items: PlannedPayment[] }>('GET', '/scheduled-payments').then(({ items }) => items),
  plan: (toEmail: string, amount: number, note: string, repeats: Repeats, firstOn: string) =>
    request<PlannedPayment>('POST', '/scheduled-payments', { toEmail, amount, note: note || null, repeats, firstOn }),
  stopPlanned: (id: number) => request<void>('POST', `/scheduled-payments/${id}/stop`),
  /** The last 6 months, newest first. */
  spending: () => request<{ months: MonthSpending[] }>('GET', '/spending').then(({ months }) => months),
  jars: () => request<{ items: Jar[] }>('GET', '/jars').then(({ items }) => items),
  createJar: (name: string, goal: number | null) => request<Jar>('POST', '/jars', { name, goal }),
  /** Null takes it away. */
  setGoal: (jarId: number, goal: number | null) => request<{ items: Jar[] }>('PUT', `/jars/${jarId}/goal`, { goal }).then(({ items }) => items),
  putIn: (jarId: number, amount: number) =>
    pay(`into jar ${jarId}`, amount, (key) => request<{ jars: Jar[] }>('POST', `/jars/${jarId}/put-in`, { amount }, key)),
  takeOut: (jarId: number, amount: number) =>
    pay(`out of jar ${jarId}`, amount, (key) => request<{ jars: Jar[] }>('POST', `/jars/${jarId}/take-out`, { amount }, key)),
  closeJar: (jarId: number) => request<void>('POST', `/jars/${jarId}/close`),
  /** Everyone's transfers, or one person's if `email` isn't empty. */
  adminTransfers: (email: string, page = 0) =>
    request<AdminTransferPage>('GET', `/admin/transfers?email=${encodeURIComponent(email)}&page=${page}&size=20`),
  adminWallet: (email: string) => request<AdminWallet>('GET', `/admin/wallets?email=${encodeURIComponent(email)}`),
  /** These two are never repeated by themselves: another admin may have changed the wallet since. */
  freeze: (walletId: number, reason: string) => request<AdminWallet>('POST', `/admin/wallets/${walletId}/freeze`, { reason }),
  unfreeze: (walletId: number, reason: string) => request<AdminWallet>('POST', `/admin/wallets/${walletId}/unfreeze`, { reason }),
  /** Needs no key: a transfer can only be reversed once, so trying again can't move the money twice. */
  reverse: (transferId: number, reason: string) =>
    request<AdminTransfer>('POST', `/admin/transfers/${transferId}/reverse`, { reason }),
  /** Everyone's payments that wait for a decision, oldest first. */
  adminHeldPayments: (page = 0) => request<AdminHeldPaymentPage>('GET', `/admin/held-transfers?page=${page}&size=20`),
  /** Needs no key: a payment can only be decided once. */
  decide: (heldId: number, decision: 'release' | 'decline') =>
    request<unknown>('POST', `/admin/held-transfers/${heldId}/${decision}`),
};
