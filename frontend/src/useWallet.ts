import { useCallback, useEffect, useState } from 'react';
import {
  ApiError, alreadyWentThrough, api, isHeld, session, type HeldPayment, type HeldPaymentList, type Jar, type MoneyRequest,
  type PlannedPayment, type RequestLists, type Transfer, type Wallet,
} from './api';

/** What came of a payment. `balance` was loaded together with the known transfers, so it includes one that is among them. */
export type Outcome =
  | { held: HeldPayment }
  | { transfer: Transfer; alreadyKnown: boolean; balance: number };

/** The wallet and what moved in it. All pages after the login share one, so changing pages loads nothing again. */
export function useWallet() {
  const [wallet, setWallet] = useState<Wallet | null>(null);
  const [transfers, setTransfers] = useState<Transfer[]>([]);
  const [held, setHeld] = useState<HeldPaymentList>({ items: [], hasMore: false });
  const [jars, setJars] = useState<Jar[]>([]);
  const [planned, setPlanned] = useState<PlannedPayment[]>([]);
  const [requests, setRequests] = useState<RequestLists>({ toPay: [], asked: [] });
  /** The emails of the people that are paid often. The wallet works without them, so nothing is said if they don't load. */
  const [people, setPeople] = useState<string[]>([]);
  const [pages, setPages] = useState({ loaded: 0, hasMore: false });
  const [older, setOlder] = useState<'idle' | 'loading' | 'failed'>('idle');
  const [failure, setFailure] = useState<string | null>(null);

  const load = useCallback(async () => {
    setFailure(null);
    api.people().then(setPeople, () => {});
    try {
      const [nextWallet, page, nextHeld, nextJars, nextRequests, nextPlanned] = await Promise.all(
        [api.wallet(), api.transfers(), api.heldPayments(), api.jars(), api.requests(), api.planned()]);
      setWallet(nextWallet);
      setTransfers(page.items);
      setHeld(nextHeld);
      setJars(nextJars);
      setRequests(nextRequests);
      setPlanned(nextPlanned);
      setPages({ loaded: 1, hasMore: page.hasMore });
    } catch (error) {
      if (session.exists()) setFailure((error as ApiError).message);
    }
  }, []);

  useEffect(() => { void load(); }, [load]);

  // Someone may have paid you while you were in another tab.
  useEffect(() => {
    const refresh = () => { if (document.visibilityState === 'visible') void load(); };
    document.addEventListener('visibilitychange', refresh);
    return () => document.removeEventListener('visibilitychange', refresh);
  }, [load]);

  async function loadOlder() {
    setOlder('loading');
    try {
      const page = await api.transfers(pages.loaded);
      // New transfers push old ones to the next page, so one can arrive twice.
      setTransfers((known) => [...known, ...page.items.filter((t) => !known.some((k) => k.id === t.id))]);
      setPages({ loaded: pages.loaded + 1, hasMore: page.hasMore });
      setOlder('idle');
    } catch {
      setOlder('failed');
    }
  }

  /** Shows what came of a payment now, then lets the server confirm it. */
  function settle(answer: Transfer | HeldPayment): Outcome {
    void load();
    if (isHeld(answer)) {
      setHeld({ ...held, items: [answer, ...held.items.filter((p) => p.id !== answer.id)] });
      return { held: answer };
    }
    const alreadyKnown = alreadyWentThrough(answer, transfers);
    if (!alreadyKnown) {
      setWallet({ ...wallet!, balance: wallet!.balance + (answer.kind === 'SENT' ? -answer.amount : answer.amount) });
      setTransfers([answer, ...transfers]);
    }
    return { transfer: answer, alreadyKnown, balance: wallet!.balance };
  }

  /** One request changed. */
  function setRequest(next: MoneyRequest) {
    const replace = (list: MoneyRequest[]) => list.map((r) => (r.id === next.id ? next : r));
    setRequests(({ toPay, asked }) => ({ toPay: replace(toPay), asked: replace(asked) }));
  }

  const dropHeld = (id: number) => setHeld({ ...held, items: held.items.filter((p) => p.id !== id) });

  return { wallet, transfers, held, people, jars, setJars, planned, setPlanned, requests, setRequests, setRequest, hasOlder: pages.hasMore, older, failure, load, loadOlder, settle, dropHeld };
}

export type WalletState = ReturnType<typeof useWallet>;
