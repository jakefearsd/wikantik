import { useState } from 'react';
import { Link, NavLink, useLocation } from 'react-router-dom';
import Button from '../design-system/Button';
import Icon from '../design-system/Icon';
import ProductMark from '../design-system/ProductMark';
import { GROUPS, navSlug } from '../components/admin/adminNavigation';
import { useDarkMode } from '../hooks/useDarkMode';
import { HOME_PATH } from '../utils/homePage';

const linkClass = ({ isActive }) => `tool-nav-link${isActive ? ' is-active' : ''}`;

/** The administration's navigation in the design system: the same places as AdminSidebar. On a phone it folds away. */
export default function ToolAdminSidebar() {
  useDarkMode(); // the reading sidebar sets the theme elsewhere; here nobody else would
  const { pathname } = useLocation();
  const [openAt, setOpenAt] = useState(null); // the address it was unfolded at: following a link folds it again
  const open = openAt === pathname;
  return (
    <aside className={`app-sidebar tool-nav${open ? ' is-open' : ''}`} data-testid="admin-sidebar">
      <div className="tool-nav-head">
        <Link to={HOME_PATH} className="tool-nav-brand"><ProductMark product="wiki" size={28} />Wikantik</Link>
        <Button className="tool-nav-toggle" aria-expanded={open} aria-controls="tool-nav-places" onClick={() => setOpenAt(open ? null : pathname)}>
          <Icon name="menu" />Menu
        </Button>
      </div>
      <div className="tool-nav-body" id="tool-nav-places">
        <Link to={HOME_PATH} className="tool-nav-back" data-testid="admin-back-to-wiki"><Icon name="chevron" size={14} />Back to wiki</Link>
        <nav aria-label="Administration">
          <h2 className="tool-nav-title">Administration</h2>
          {/* `end` so /admin matches Overview exactly, not every /admin/* child */}
          <NavLink to="/admin" end className={linkClass} data-testid="admin-nav-overview">Overview</NavLink>
          {GROUPS.map((group) => (
            <div className="tool-nav-group" key={group.title} role="group" aria-label={group.toolTitle ?? group.title}>
              <div className="tool-nav-group-title" aria-hidden="true">{group.toolTitle ?? group.title}</div>
              {group.links.map((l) => (
                <NavLink key={l.to} to={l.to} className={linkClass} data-testid={`admin-nav-${navSlug(l.to)}`}>{l.toolLabel ?? l.label}</NavLink>
              ))}
            </div>
          ))}
        </nav>
      </div>
    </aside>
  );
}
