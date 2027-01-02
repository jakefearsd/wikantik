import { useState } from 'react';
import { isDesignOn } from '../tools/designOn';
import Icon from './ui/Icon';

const keyFor = (id) => `wikantik.section.${id}`;

/**
 * A sidebar section with a toggle header. Open state lives here and is persisted per `id` in localStorage
 * (`wikantik.section.<id>`, '1' open / '0' closed); a saved value wins over `defaultOpen`, which is only read
 * on mount, so remount (change `key`) to apply a new default. `count` (a number) and `badge` (a node) decorate
 * the header; `headerClassName` adds a class to the header button, `className` one to the section. Children are not rendered while closed.
 */
export default function CollapsibleSection({ id, icon, title, count, badge = null, defaultOpen = true, headerClassName = '', className = '', children }) {
  const [open, setOpen] = useState(() => {
    let saved = null;
    try {
      saved = localStorage.getItem(keyFor(id));
    } catch (e) {
      console.warn('CollapsibleSection: could not read the saved state of', id, e);
    }
    return saved === null ? defaultOpen : saved === '1';
  });

  const toggle = () => {
    setOpen((prev) => {
      const next = !prev;
      try { localStorage.setItem(keyFor(id), next ? '1' : '0'); } catch (e) { console.warn('CollapsibleSection: could not save the state of', id, e); }
      return next;
    });
  };

  return (
    <div className={`sidebar-section personal-section ${className}`.trim()}>
      <button
        type="button"
        className={`personal-section-header ${headerClassName}`.trim()}
        aria-expanded={open}
        onClick={toggle}
      >
        {icon && <span className="personal-section-icon" aria-hidden="true">{icon}</span>}
        <span className="personal-section-title">{title}</span>
        {typeof count === 'number' && <span className="personal-section-count">{count}</span>}
        {badge}
        {isDesignOn()
          ? <Icon name="chevron" size={14} className="site-nav-chevron" />
          : <span className="personal-section-chevron" aria-hidden="true">{open ? '▾' : '▸'}</span>}
      </button>
      {open && <div className="personal-section-body">{children}</div>}
    </div>
  );
}
