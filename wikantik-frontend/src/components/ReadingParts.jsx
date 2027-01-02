// What surrounds an article's text when the design system is on (src/styles/tools/reading.css).
import { Link } from 'react-router-dom';
import { usePageTitles } from '../queries/pages';
import { HOME_PAGE, HOME_PATH } from '../utils/homePage';
import { beautify } from '../utils/beautify';
import { clusterLabel } from '../utils/clusterLabel';

/** The places above a page (SDS-22): the main page, then its cluster. The title stands below as the page's only h1. */
export function PlaceCrumbs({ page }) {
  if (page.name === HOME_PAGE) return null;
  const { path = '', hub_slug: hub } = page.cluster_status ?? {};
  const [parent, child] = (path || '').split('/');
  const places = [{ label: 'Main page', to: HOME_PATH }];
  if (child) places.push({ label: clusterLabel(parent) });
  if (path && hub !== page.name) places.push({ label: clusterLabel(child || parent), to: hub && `/wiki/${hub}` });
  return (
    <nav aria-label="Breadcrumb" className="ui-crumbs">
      <ol>
        {places.map(({ label, to }) => <li key={label}>{to ? <Link to={to}>{label}</Link> : label}</li>)}
      </ol>
    </nav>
  );
}

/** A list of pages under a label, each called by its title; until the titles are here, by its name in words. */
export function PageLinks({ label, names, ...rest }) {
  const { data: titles } = usePageTitles(names);
  return (
    <section className="reading-links" aria-label={label} {...rest}>
      <p className="reading-label">{label}</p>
      <ul>
        {names.map((name) => <li key={name}><Link to={`/wiki/${name}`}>{titles?.[name] || beautify(name)}</Link></li>)}
      </ul>
    </section>
  );
}
