import { useEffect } from 'react';
import { Link } from 'react-router-dom';
import { isDesignOn } from '../tools/designOn';
import { PageLinks } from './ReadingParts';
import { useBacklinks } from '../queries/pages';

/**
 * "Referenced by" panel — lists pages that link to the current page.
 * Backed by GET /api/backlinks/{name}. Without `emptyText` it renders nothing
 * when there are no backlinks or the request fails (mirroring SimilarPagesPanel); with `emptyText`
 * (the editor rail) it shows Loading / the empty text / "Backlinks unavailable". Failures are logged.
 */
export default function BacklinksPanel({ pageName, emptyText }) {
  // Query keys are per page, so a page change reads as loading rather than showing the previous page's rows.
  const { data, isPending, isError, error } = useBacklinks(pageName);
  const backlinks = data?.backlinks || [];
  const status = isError ? 'failed' : isPending ? 'loading' : 'ready';

  useEffect(() => {
    if (isError) console.warn('[backlinks] could not load backlinks for', pageName, error?.message || error);
  }, [isError, error, pageName]);

  if (backlinks.length === 0) {
    if (!emptyText) return null;
    const text = { loading: 'Loading…', failed: 'Backlinks unavailable', ready: emptyText }[status];
    return <p className="editor-rail-empty">{text}</p>;
  }

  if (isDesignOn()) return <PageLinks label="Referenced by" names={backlinks} data-testid="backlinks-panel" />;

  return (
    <div data-testid="backlinks-panel" style={{ marginTop: 'var(--space-sm)', padding: 'var(--space-sm) var(--space-md)', background: 'var(--bg-sidebar)', borderRadius: 'var(--radius-md)', fontSize: '0.85em' }}>
      <strong>Referenced by:</strong>{' '}
      {backlinks.map((name, i) => (
        <span key={name}>
          {i > 0 && ', '}
          <Link to={`/wiki/${name}`} style={{ textDecoration: 'none' }}>
            {name}
          </Link>
        </span>
      ))}
    </div>
  );
}
