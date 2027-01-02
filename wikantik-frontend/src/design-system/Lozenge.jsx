/**
 * A state as a pill (SDS-14). `tone` is its colour group: `todo` (neutral grey, the default), `progress` (petrol),
 * `done` (green) or `warning`. The word is the product's: a product maps its own states to a tone and a word.
 */
export default function Lozenge({ tone, children }) {
  return <span className={`ui-lozenge ui-lozenge-${tone || 'todo'}`}>{children}</span>;
}
