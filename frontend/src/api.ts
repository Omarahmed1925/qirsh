export interface Wallet {
  id: number;
  email: string;
  currency: string;
  balance: number;
  status: 'ACTIVE' | 'FROZEN';
}

export interface Transfer {
  id: number;
  kind: 'SENT' | 'RECEIVED' | 'TOP_UP';
  counterparty: string | null;
  amount: number;
  createdAt: string;
}

export interface TransferPage {
  items: Transfer[];
  page: number;
  hasMore: boolean;
}

/** `code` is stable and comes from the API. OFFLINE means we never heard back, so the outcome is unknown. */
export class ApiError extends Error {
  constructor(readonly code: string, message: string, readonly fields: Record<string, string> = {}) {
    super(message);
  }
}

const TOKEN = 'qirsh.token';
const UNCONFIRMED = 'qirsh.unconfirmed';
// Session storage: a login survives a reload and ends with the tab.
let token = sessionStorage.getItem(TOKEN);
let onLoginEnded = () => {};

export const session = {
  exists: () => token !== null,
  start(value: string) {
    token = value;
    sessionStorage.setItem(TOKEN, value);
  },
  end() {
    token = null;
    sessionStorage.removeItem(TOKEN);
    sessionStorage.removeItem(UNCONFIRMED);
  },
  onEnded(callback: () => void) {
    onLoginEnded = callback;
  },
};

async function request<T>(method: string, path: string, body?: unknown, idempotencyKey?: string): Promise<T> {
  let response: Response;
  let data: { code?: string; detail?: string; fields?: Record<string, string> } & T;
  const startedWith = token;
  const headers = new Headers();
  if (body !== undefined) headers.set('Content-Type', 'application/json');
  if (token) headers.set('Authorization', `Bearer ${token}`);
  if (idempotencyKey) headers.set('Idempotency-Key', idempotencyKey);
  try {
    response = await fetch(`/api${path}`, { method, headers, body: body === undefined ? null : JSON.stringify(body) });
    data = await response.json();
  } catch {
    throw new ApiError('OFFLINE', "Can't reach Qirsh. Check your connection and try again.");
  }
  // Logged out, or logged in as someone else, while this was on its way: the answer isn't for this person.
  if (token !== startedWith) throw new ApiError('LOGIN_CHANGED', 'Your login changed. Try again.');
  if (response.ok) return data;
  if (response.status === 401 && token) {
    session.end();
    onLoginEnded();
  }
  throw new ApiError(data.code ?? 'UNKNOWN', data.detail ?? 'Something went wrong. Try again.', data.fields);
}

const enter = async (action: 'register' | 'login', email: string, password: string) => {
  const { accessToken } = await request<{ accessToken: string }>('POST', `/auth/${action}`, { email, password });
  session.start(accessToken);
};

/**
 * Pays with one key per payment (who, and how much), kept until the server confirms it. If an answer gets lost,
 * paying again is the same request, even after closing the form or reloading, so the money can't move twice.
 */
async function pay(payment: string, request: (key: string) => Promise<Transfer>): Promise<Transfer> {
  const read = (): Record<string, string> => JSON.parse(sessionStorage.getItem(UNCONFIRMED) ?? '{}');
  const key = read()[payment] ?? crypto.randomUUID();
  sessionStorage.setItem(UNCONFIRMED, JSON.stringify({ ...read(), [payment]: key }));
  const transfer = await request(key);
  const { [payment]: _, ...rest } = read();
  sessionStorage.setItem(UNCONFIRMED, JSON.stringify(rest));
  return transfer;
}

export const api = {
  register: (email: string, password: string) => enter('register', email, password),
  login: (email: string, password: string) => enter('login', email, password),
  wallet: () => request<Wallet>('GET', '/wallets/me'),
  transfers: (page = 0) => request<TransferPage>('GET', `/transfers?page=${page}&size=12`),
  topUp: (amount: number) =>
    pay(`top-up ${amount}`, (key) => request('POST', '/wallets/me/top-up', { amount }, key)),
  send: (toEmail: string, amount: number) =>
    pay(`${toEmail} ${amount}`, (key) => request('POST', '/transfers', { toEmail, amount }, key)),
};
