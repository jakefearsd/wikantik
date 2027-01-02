// AdminLayout.jsx
import { Navigate, Outlet, useHref, useLocation } from 'react-router-dom';
import { useAuth } from '../../hooks/useAuth';
import { HOME_PATH } from '../../utils/homePage';
import { staffSignInHref } from '../../utils/staffSignIn';

// Content shell for the admin area. Navigation lives in AdminSidebar (rendered by
// App.jsx in the rail slot); this component only gates on the Admin role (a client-side
// convenience: the server enforces it via AdminAuthFilter) and renders the routed child.
export default function AdminLayout() {
  const { user, loading, sso } = useAuth();
  const here = useHref(useLocation());
  if (loading) return null;

  const isAdmin = user?.authenticated && user?.roles?.includes('Admin');
  if (!isAdmin && sso?.staffLoginUrl && (!user?.authenticated || user.administrationWithheld)) {
    return (
      <div className="admin-content" data-testid="staff-sign-in">
        <h1>Administration</h1>
        <p>
          {user?.authenticated
            ? 'You are signed in as a reader, or your time as staff is over. Sign in as staff to go on.'
            : 'Sign in as staff to administer the wiki.'}
        </p>
        <a className="btn btn-primary" href={staffSignInHref(sso, here)}>Sign in as staff</a>
      </div>
    );
  }
  if (!isAdmin) return <Navigate to={HOME_PATH} replace />;

  return (
    <div className="admin-content">
      <Outlet />
    </div>
  );
}
