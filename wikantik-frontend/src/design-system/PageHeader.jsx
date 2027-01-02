/**
 * How every page starts (SDS-22): where you are, what it is, and what you can do.
 *
 * `crumbs` are the places above this page, nearest last, each a link the page supplies (the system has no router of
 * its own); an empty entry is skipped, and a page with nothing above it has no breadcrumb. `title` is the one heading
 * of the page. `badge` is a mark of its state beside the title, outside the heading. `actions` are the page's acts,
 * or the sentence that says who can (SDS-23), at the right. `headingRef` receives the heading and lets a page move the
 * keyboard to it (after the last row of a list has gone). `titleId` is the heading's `id`, for a page that points
 * `aria-labelledby` at it.
 */
export function Crumbs({ crumbs }) {
  const above = (crumbs || []).filter(Boolean);
  if (above.length === 0) return null;
  return (
    <nav className="ui-crumbs" aria-label="Breadcrumb">
      <ol>{above.map((crumb, i) => <li key={crumb.key ?? i}>{crumb}</li>)}</ol>
    </nav>
  );
}

/** The header of a page: its breadcrumb, its title and its acts. */
export default function PageHeader({ crumbs, title, badge, actions, className = '', headingRef, titleId }) {
  return (
    <header className={`ui-page-header ${className}`.trim()}>
      <Crumbs crumbs={crumbs} />
      <div className="ui-page-header-row">
        <h1 className="ui-page-title" id={titleId} ref={headingRef} tabIndex={headingRef ? -1 : undefined}>{title}</h1>
        {badge}
        {actions && <div className="ui-page-actions">{actions}</div>}
      </div>
    </header>
  );
}
