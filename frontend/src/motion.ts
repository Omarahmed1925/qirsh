import { useEffect, useState, type RefObject } from 'react';

/** The same curve as --ease in tokens.css, for what is animated from here. */
export const EASE = 'cubic-bezier(0.16, 1, 0.3, 1)';

const reducedQuery = matchMedia('(prefers-reduced-motion: reduce)');
export function useReducedMotion() {
  const [reduced, setReduced] = useState(reducedQuery.matches);
  useEffect(() => {
    const update = () => setReduced(reducedQuery.matches);
    reducedQuery.addEventListener('change', update);
    return () => reducedQuery.removeEventListener('change', update);
  }, []);
  return reduced;
}

/** What moves when something above it opens, closes or arrives. */
const BLOCKS = ':scope > *, :scope > * > *, .actions > *, .day, li';
const GLIDE = 'glide';

/**
 * When a part of the page gets taller or shorter, what comes after it glides to its new place instead of jumping there.
 * The page itself changes at once, so nothing waits for this: only the drawing catches up.
 */
export function useGlide(box: RefObject<HTMLElement | null>) {
  const still = useReducedMotion();
  useEffect(() => {
    const root = box.current;
    if (!root || still) return;
    // Measured from its parent, because a block that glides takes along all that is in it.
    let places = new Map<HTMLElement, number>();
    const measure = () => {
      const next = new Map<HTMLElement, number>();
      for (const block of root.querySelectorAll(BLOCKS)) {
        if (!(block instanceof HTMLElement)) continue; // An icon goes where its text goes.
        const parent = block.parentElement!;
        next.set(block, block.offsetTop - (parent === block.offsetParent ? 0 : parent.offsetTop));
      }
      return next;
    };
    let width = root.offsetWidth;
    // It runs after the layout and before the browser draws, so the new place is never seen first.
    const observer = new ResizeObserver(() => {
      const next = measure();
      if (root.offsetWidth === width) {
        for (const [block, top] of next) {
          const before = places.get(block);
          if (before === undefined || Math.abs(before - top) < 1) continue;
          const running = block.getAnimations().find((a) => a.id === GLIDE);
          const shift = running ? parseFloat(getComputedStyle(block).translate.split(' ')[1] ?? '0') : 0;
          running?.cancel();
          block.animate({ translate: [`0 ${before - top + shift}px`, '0 0'] }, { id: GLIDE, duration: 420, easing: EASE });
        }
      }
      width = root.offsetWidth;
      places = next;
    });
    observer.observe(root);
    return () => observer.disconnect();
  }, [box, still]);
}

/** Lets a copy of something fade out where it was, after the page has let go of it. */
export function fadeAway(element: HTMLElement) {
  if (reducedQuery.matches) return;
  const place = element.getBoundingClientRect();
  const copy = element.cloneNode(true) as HTMLElement;
  copy.inert = true;
  copy.ariaHidden = 'true';
  Object.assign(copy.style, {
    position: 'fixed', left: `${place.left}px`, top: `${place.top}px`, width: `${place.width}px`, maxWidth: 'none', margin: '0',
    animation: 'none',
  });
  document.body.append(copy);
  copy.animate({ opacity: [1, 0], translate: ['0 0', '0 0.75rem'] }, { duration: 200, easing: 'ease-in', fill: 'forwards' })
    .finished.finally(() => copy.remove());
}

/** Changes the whole page at once, and shows the new one in a circle that opens out from the button that was pressed. */
export function openOut(from: Element | null, change: () => void) {
  if (reducedQuery.matches || !document.startViewTransition) return change();
  const box = (from && from !== document.body ? from : document.querySelector('header')!).getBoundingClientRect();
  const x = box.left + box.width / 2;
  const y = box.top + box.height / 2;
  const farthest = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
  // The old and the new colors would fade as well, under the circle.
  document.documentElement.classList.add('opening');
  const opening = document.startViewTransition(change);
  opening.ready.then(() => document.documentElement.animate(
    { clipPath: [`circle(0 at ${x}px ${y}px)`, `circle(${farthest}px at ${x}px ${y}px)`] },
    { duration: 650, easing: 'cubic-bezier(0.4, 0, 0.2, 1)', pseudoElement: '::view-transition-new(root)' },
  )).catch(() => {}); // It was skipped. The page has changed all the same.
  void opening.finished.finally(() => document.documentElement.classList.remove('opening'));
}
