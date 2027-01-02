import { Link, NavLink } from 'react-router-dom';
import Icon from '../design-system/Icon';
import { GROUPS, navSlug } from '../components/admin/adminNavigation';
import { HOME_PATH } from '../utils/homePage';

const linkClass = ({ isActive }) => `tool-nav-link${isActive ? ' is-active' : ''}`;

/**
 * The administration's navigation in the design system: the same places as AdminSidebar. The bar above it (SiteFrame)
 * opens it on a phone and puts it away elsewhere; `onClose` runs when a link is followed.
 */
export default function ToolAdminSidebar({ open = false, collapsed = false, onClose }) {
  return (
    <aside id="site-nav" className={`app-sidebar tool-nav${collapsed ? ' collapsed' : ''}${open ? ' open' : ''}`} data-testid="admin-sidebar">
      <Link to={HOME_PATH} className="tool-nav-back" data-testid="admin-back-to-wiki" onClick={onClose}><Icon name="chevron" size={14} />Back to wiki</Link>
      <nav aria-label="Administration">
        <h2 className="tool-nav-title">Administration</h2>
        {/* `end` so /admin matches Overview exactly, not every /admin/* child */}
        <NavLink to="/admin" end className={linkClass} data-testid="admin-nav-overview" onClick={onClose}>Overview</NavLink>
        {GROUPS.map((group) => (
          <div className="tool-nav-group" key={group.title} role="group" aria-label={group.toolTitle ?? group.title}>
            <div className="tool-nav-group-title" aria-hidden="true">{group.toolTitle ?? group.title}</div>
            {group.links.map((l) => (
              <NavLink key={l.to} to={l.to} className={linkClass} data-testid={`admin-nav-${navSlug(l.to)}`} onClick={onClose}>{l.toolLabel ?? l.label}</NavLink>
            ))}
          </div>
        ))}
      </nav>
    </aside>
  );
}
