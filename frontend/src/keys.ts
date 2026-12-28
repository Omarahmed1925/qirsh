import { useEffect, type KeyboardEvent as ReactKeyboardEvent, type RefObject } from 'react';

/**
 * One press never does two things, even in a browser that doesn't mark repeats. A key that went down outside the form was
 * pressed for something else, so it does nothing in here until it's let go. Enter that went down in the form has submitted
 * it, so it doesn't submit it again: the person may not have read what came of it yet. The window hears a key wherever the
 * focus is.
 */
export function useFreshKeys(form: RefObject<HTMLElement | null>) {
  useEffect(() => {
    /** The keys that are down, and whether they went down in the form. */
    const held = new Map<string, 'inside' | 'outside'>();
    const onDown = (e: KeyboardEvent) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      const inside = form.current?.contains(e.target as Node);
      if (!inside) held.set(e.code, 'outside');
      else if (held.get(e.code) === 'outside' || (held.has(e.code) && e.key === 'Enter')) e.preventDefault();
      else held.set(e.code, 'inside');
    };
    // Letting go of Space is what presses a button.
    const onUp = (e: KeyboardEvent) => {
      const pressedOutside = held.get(e.code) === 'outside';
      held.delete(e.code);
      if (pressedOutside && form.current?.contains(e.target as Node)) e.preventDefault();
    };
    // Another window has the keyboard now, so this one may never hear that the key was let go.
    const onBlur = () => held.clear();
    window.addEventListener('keydown', onDown, true);
    window.addEventListener('keyup', onUp, true);
    window.addEventListener('blur', onBlur);
    return () => {
      window.removeEventListener('keydown', onDown, true);
      window.removeEventListener('keyup', onUp, true);
      window.removeEventListener('blur', onBlur);
    };
  }, [form]);
}

/**
 * The focus can land here while a key is still down, from "Dismiss" for example. A key that repeats was pressed for
 * something else, or has submitted already, so it must not send money. In a field, a space is just text.
 */
export const ignoreHeldKey = (e: ReactKeyboardEvent) => {
  const presses = e.key === 'Enter' || (e.key === ' ' && e.target instanceof HTMLButtonElement);
  if (e.repeat && presses) e.preventDefault();
};
