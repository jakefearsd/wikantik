import { useId } from 'react';

/**
 * The cut of each product, on a 24 by 24 grid: Work is three columns of a board, the wiki a page with a folded corner,
 * On-Call a signal from a point, Pressroom lines of type, Stockroom four compartments with one still to fill.
 */
const CUTS = {
  work: (
    <>
      <rect className="ui-mark-cut" x="6" y="6" width="3" height="12" rx="1.5" />
      <rect className="ui-mark-cut" x="10.5" y="6" width="3" height="7" rx="1.5" />
      <rect className="ui-mark-cut" x="15" y="6" width="3" height="9.5" rx="1.5" />
    </>
  ),
  wiki: (
    <>
      <path className="ui-mark-cut" d="M6.5 6h7.2L17.5 9.8V18h-11z" />
      <path className="ui-mark-fold" d="M13.7 6v3.8h3.8z" />
    </>
  ),
  oncall: (
    <>
      <circle className="ui-mark-cut" cx="12" cy="12" r="2.6" />
      <path className="ui-mark-line" d="M7.2 7.6a6.6 6.6 0 0 0 0 8.8M16.8 7.6a6.6 6.6 0 0 1 0 8.8" />
    </>
  ),
  pressroom: (
    <>
      <rect className="ui-mark-cut" x="6" y="6.2" width="12" height="3.2" rx="1.2" />
      <rect className="ui-mark-cut" x="6" y="11" width="12" height="2" rx="1" />
      <rect className="ui-mark-cut" x="6" y="14.6" width="8" height="2" rx="1" />
    </>
  ),
  stockroom: (
    <>
      <rect className="ui-mark-cut" x="6" y="6" width="5.2" height="5.2" rx="1.3" />
      <rect className="ui-mark-cut" x="12.8" y="6" width="5.2" height="5.2" rx="1.3" />
      <rect className="ui-mark-cut" x="6" y="12.8" width="5.2" height="5.2" rx="1.3" />
      <rect className="ui-mark-cut ui-mark-faint" x="12.8" y="12.8" width="5.2" height="5.2" rx="1.3" />
    </>
  ),
};

export const PRODUCTS = Object.keys(CUTS);

/**
 * A product's mark (SDS-04): the suite's tile with the product's shape cut out of it. It is decoration: the product's
 * name stands beside it. Its colours are tokens, so a drawing holds none; the tile's gradient has an id of its own, so
 * any number of marks can share a page.
 */
export default function ProductMark({ product, size = 24, className = '' }) {
  const id = `ui-mark-${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  return (
    <svg className={`ui-mark ${className}`.trim()} viewBox="0 0 24 24" width={size} height={size} aria-hidden="true" focusable="false">
      <defs>
        <linearGradient id={id} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" className="ui-mark-a" />
          <stop offset="1" className="ui-mark-b" />
        </linearGradient>
      </defs>
      <rect className="ui-mark-tile" x="1" y="1" width="22" height="22" rx="6" fill={`url(#${id})`} />
      {CUTS[product]}
    </svg>
  );
}
