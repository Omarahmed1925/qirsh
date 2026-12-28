import { useEffect, useRef, useState } from 'react';
import { api, type News, type NewsList } from './api';

/** How often the app asks. Only while the person is looking at it. */
const EVERY = 10_000;

/** What happened to the wallet. `onNews` gets what arrived since the last look, but not what was there from the start. */
export function useNotifications(open: boolean, onNews: (fresh: News[]) => void): NewsList {
  const [list, setList] = useState<NewsList>({ items: [], unread: 0 });
  const tell = useRef(onNews);
  useEffect(() => { tell.current = onNews; });

  useEffect(() => {
    let mounted = true;
    let known: Set<number> | null = null;
    const look = async () => {
      if (document.visibilityState !== 'visible') return;
      try {
        const next = await api.notifications();
        if (!mounted) return;
        // The same list again would only make the page draw itself again.
        setList((now) => (now.unread === next.unread && now.items[0]?.id === next.items[0]?.id ? now : next));
        const fresh = known ? next.items.filter((n) => !n.read && !known!.has(n.id)) : [];
        known = new Set(next.items.map((n) => n.id));
        if (fresh.length) tell.current(fresh);
      } catch {
        // The next look tries again. If the login has ended, the app says so.
      }
    };
    void look();
    const timer = setInterval(look, EVERY);
    document.addEventListener('visibilitychange', look);
    return () => {
      mounted = false;
      clearInterval(timer);
      document.removeEventListener('visibilitychange', look);
    };
  }, []);

  // Seen on their page. They stay marked as new until the person leaves it, so it's clear which ones they are.
  const newest = list.items[0]?.id;
  useEffect(() => {
    if (open && list.unread > 0 && newest !== undefined) {
      api.readNotifications(newest).then(() => setList((now) => (now.items[0]?.id === newest ? { ...now, unread: 0 } : now)), () => {});
    }
    if (!open) {
      setList((now) => (now.unread || now.items.every((n) => n.read) ? now : { ...now, items: now.items.map((n) => ({ ...n, read: true })) }));
    }
  }, [open, list.unread, newest]);

  return list;
}
