/** The colors in tokens.css: --gem-1 to --gem-6. */
const GEMS = 6;

/** The same person always gets the same color. */
export function gemOf(email: string) {
  let sum = 0;
  for (const letter of email) sum = (sum * 31 + letter.charCodeAt(0)) % 9973;
  return (sum % GEMS) + 1;
}

const PLUS = 'M10 4v12M4 10h12';
const JAR = 'M6 2.5h8V6H6zM6 6C4.5 7 4 8 4 9.5V16a1.5 1.5 0 0 0 1.5 1.5h9A1.5 1.5 0 0 0 16 16V9.5C16 8 15.5 7 14 6';

/** The first letter of someone's email on a color of their own, or a drawing for money that came from nobody. Only to look at. */
export function Face({ email, jar = false }: { email: string | null; jar?: boolean }) {
  if (email) return <i className="face" aria-hidden="true" data-letter={email[0]!.toUpperCase()} style={{ background: `var(--gem-${gemOf(email)})` }} />;
  return (
    <i className="face plain" aria-hidden="true">
      <svg className="icon" viewBox="0 0 20 20"><path d={jar ? JAR : PLUS} fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg>
    </i>
  );
}
