// Local-time text for an instant. `now` is passed in, so nothing here reads the clock.

const pad = (n) => String(n).padStart(2, '0');

/** "Nov 16 13:00", with the year ("Dec 31 2025 08:05") when `iso` is not in `now`'s year. Empty for a bad instant. */
export function whenText(iso, now = new Date()) {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const date = d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
  const year = d.getFullYear() === new Date(now).getFullYear() ? '' : ` ${d.getFullYear()}`;
  return `${date}${year} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}
