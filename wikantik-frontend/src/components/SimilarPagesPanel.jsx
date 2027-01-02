import { Link } from 'react-router-dom';
import { isDesignOn } from '../tools/designOn';
import { PageLinks } from './ReadingParts';
import { useSimilarPages } from '../queries/pages';

/** "Similar pages" links for `pageName` (up to 5, nearest first); renders nothing when there are none. */
export default function SimilarPagesPanel({ pageName }) {
  // A failure degrades silently (empty list); the previous page's list stays until the new one arrives.
  const { data } = useSimilarPages(pageName, 5);
  const similar = data?.similar || [];

  if (similar.length === 0) return null;

  if (isDesignOn()) return <PageLinks label="Similar pages" names={similar.map((s) => s.name)} />;

  return (
    <div style={{ marginTop: 'var(--space-sm)', padding: 'var(--space-sm) var(--space-md)', background: 'var(--bg-sidebar)', borderRadius: 'var(--radius-md)', fontSize: '0.85em' }}>
      <strong>Similar pages:</strong>{' '}
      {similar.map((s, i) => (
        <span key={s.name}>
          {i > 0 && ', '}
          <Link to={`/wiki/${s.name}`} style={{ textDecoration: 'none' }}>
            {s.name}
          </Link>
        </span>
      ))}
    </div>
  );
}
