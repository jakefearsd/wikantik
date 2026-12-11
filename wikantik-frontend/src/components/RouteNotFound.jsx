import { Link } from 'react-router-dom';
import { useDocumentTitle } from '../hooks/useDocumentTitle';

/** The view for a URL no route matches; rendered inside the normal (or admin) shell. */
export default function RouteNotFound() {
  useDocumentTitle('Not Found');
  return (
    <div className="page-enter" style={{ textAlign: 'center', padding: 'var(--space-2xl) 0' }}>
      <h1 style={{ fontFamily: 'var(--font-display)', fontSize: '2rem', marginBottom: 'var(--space-md)' }}>
        Page not found
      </h1>
      <p style={{ color: 'var(--text-muted)', marginBottom: 'var(--space-lg)' }}>
        There is nothing at this address.
      </p>
      <Link to="/" className="btn btn-primary">Back to the front page</Link>
    </div>
  );
}
