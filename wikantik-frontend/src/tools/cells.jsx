import Avatar from '../design-system/Avatar';
import { formatDateTime, formatRecent } from '../utils/datetime';

/** A date in a table (SDS-24): an age within the past day, else the date. Pointing at it gives the exact time. */
export function When({ at, never = '—' }) {
  if (!at) return <span className="tool-quiet">{never}</span>;
  return <time className="tool-when" dateTime={at} title={formatDateTime(at)}>{formatRecent(at)}</time>;
}

/** A person in a table: the avatar stands for `name`, `children` (or the name) is what is read. */
export function Person({ name, children }) {
  return <span className="tool-person"><Avatar name={name} size="sm" decorative /><span>{children ?? name}</span></span>;
}

/** The first few names of a selection and how many more there are, for a confirmation. */
export function nameList(names, limit = 5) {
  const more = names.length - limit;
  return more > 0 ? `${names.slice(0, limit).join(', ')} and ${more} more` : names.join(', ');
}

/** A table's filter over the named fields of a row. A column that draws its cell is not searched unless it is named here. */
export const filterBy = (...fields) => (row, query) => {
  const wanted = query.trim().toLowerCase();
  return fields.some((f) => String(row[f] ?? '').toLowerCase().includes(wanted));
};
