import { colorForName } from './nameColor';

function initials(name) {
  const words = String(name || '').trim().split(/\s+/).filter(Boolean);
  if (words.length === 0) return '?';
  return words.slice(0, 2).map((w) => w[0].toUpperCase()).join('');
}

/**
 * A person is a circle, an agent a diamond; both show up to two initials on a colour taken from the name. Beside the
 * name it stands for it is `decorative`: hidden from a screen reader, so the name is read once.
 */
export default function Avatar({ name, kind = 'person', size = 'md', decorative = false }) {
  const agent = kind === 'agent';
  const label = agent ? `${name || 'Agent'} (agent)` : name;
  const color = colorForName(name || '');
  return (
    <span {...(decorative ? { 'aria-hidden': 'true' } : { role: 'img', 'aria-label': label })} className={`ui-avatar ui-avatar-${agent ? 'agent' : 'person'} ui-avatar-${size}`}
      style={{ '--avatar-color': color }}>
      <span className="ui-avatar-initials" aria-hidden="true">{initials(name)}</span>
    </span>
  );
}
