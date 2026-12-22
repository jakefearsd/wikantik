// Shared shell for admin pages: shows the spinner while `loading`, else the error
// banner when `error` is set (loading wins), else the children inside the outer
// page-enter wrapper. Keeps the spinner and error banner identical across pages.
//
// Pass `className={null}` (or empty string) to skip the outer wrapper — useful
// for sub-section components that already live inside a page-level wrapper.
// `error` is rendered as text, so pass a message string, not an Error.
import Spinner from '../ui/Spinner';

export default function AdminPage({
  loading,
  error,
  loadingLabel = 'Loading…',
  className = 'admin-users page-enter',
  children,
}) {
  if (loading) return <div className="admin-loading"><Spinner label={loadingLabel} /></div>;
  if (error) return <div className="error-banner">{error}</div>;
  if (!className) return <>{children}</>;
  return <div className={className}>{children}</div>;
}
