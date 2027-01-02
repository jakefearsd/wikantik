import React, { Suspense } from 'react';
import ReactDOM from 'react-dom/client';
import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import { queryClient } from './queryClient';
import { AuthProvider } from './hooks/useAuth';
import { CapabilitiesProvider } from './hooks/useCapabilities';
import App from './App';
import PageView from './components/PageView';
import { lazyRoute } from './navigation/lazyRoute';
import { isDesignOn } from './tools/designOn';
import { loadSiteFrame } from './tools/siteFrameSlot';
import RouteNotFound from './components/RouteNotFound';
import RouteErrorBoundary, { BootMarker } from './components/RouteErrorBoundary';
import { installTrackerHooks } from './analytics/umami';
import './styles/fonts.css';
import './styles/globals.css';

// Eager: hot-path reader views are kept in the main chunk so the first
// /wiki/{slug} navigation has no extra round trip. Everything else is
// code-split — admin pages, editors, graph viewers — so anonymous
// readers don't pay for them.
const PageEditor = lazyRoute('PageEditor', () => import('./components/PageEditor'));
const SearchResultsPage = lazyRoute('SearchResultsPage', () => import('./components/SearchResultsPage'));
const DiffViewer = lazyRoute('DiffViewer', () => import('./components/DiffViewer'));
const UserPreferencesPage = lazyRoute('UserPreferencesPage', () => import('./components/UserPreferencesPage'));
const MentionsPage = lazyRoute('MentionsPage', () => import('./components/MentionsPage'));
const ResetPasswordPage = lazyRoute('ResetPasswordPage', () => import('./components/ResetPasswordPage'));

const AdminLayout = lazyRoute('AdminLayout', () => import('./components/admin/AdminLayout'));
const OverviewDashboard = lazyRoute('OverviewDashboard', () => import('./components/admin/OverviewDashboard'));
const AdminUsersPage = lazyRoute('AdminUsersPage', () => import('./components/admin/AdminUsersPage'));
const AdminContentPage = lazyRoute('AdminContentPage', () => import('./components/admin/AdminContentPage'));
const AdminSecurityPage = lazyRoute('AdminSecurityPage', () => import('./components/admin/AdminSecurityPage'));
const AdminEmbeddingsPage = lazyRoute('AdminEmbeddingsPage', () => import('./components/admin/AdminEmbeddingsPage'));
const AdminApiKeysPage = lazyRoute('AdminApiKeysPage', () => import('./components/admin/AdminApiKeysPage'));
const AdminRetrievalQualityPage = lazyRoute('AdminRetrievalQualityPage', () => import('./components/admin/AdminRetrievalQualityPage'));
const AdminDriftPage = lazyRoute('AdminDriftPage', () => import('./components/admin/AdminDriftPage'));
const InsightsPanel = lazyRoute('InsightsPanel', () => import('./components/admin/InsightsPanel'));
const AdminPageOwnershipPage = lazyRoute('AdminPageOwnershipPage', () => import('./components/admin/AdminPageOwnershipPage'));
const AdminAttestationsPage = lazyRoute('AdminAttestationsPage', () => import('./components/admin/AdminAttestationsPage'));
const AdminAuditPage = lazyRoute('AdminAuditPage', () => import('./components/admin/AdminAuditPage'));
const AdminConnectorsPage = lazyRoute('AdminConnectorsPage', () => import('./components/admin/AdminConnectorsPage'));
const ConnectorDetailPage = lazyRoute('ConnectorDetailPage', () => import('./components/admin/ConnectorDetailPage'));
const AddConnectorWizard = lazyRoute('AddConnectorWizard', () => import('./components/admin/AddConnectorWizard'));

const LoginPage = lazyRoute('LoginPage', () => import('./components/LoginPage'));
const ChangePasswordPage = lazyRoute('ChangePasswordPage', () => import('./components/ChangePasswordPage'));
const PageGraphView = lazyRoute('PageGraphView', () => import('./components/pagegraph/PageGraphView.jsx'));

installTrackerHooks();

const start = () => ReactDOM.createRoot(document.getElementById('root')).render(
  <React.StrictMode>
    <QueryClientProvider client={queryClient}>
    <CapabilitiesProvider>
    <AuthProvider>
      <BrowserRouter basename={(typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '/'}>
        <RouteErrorBoundary>
        <BootMarker />
        {/* The only Suspense: a route must not have its own, so every missing chunk reaches the boundary above it. */}
        <Suspense fallback={<div className="route-loading" aria-busy="true" />}>
        <Routes>
          <Route element={<App />}>
            <Route path="/" element={<PageView />} />
            <Route path="/wiki/:name" element={<PageView />} />
            <Route path="/wiki" element={<Navigate to="/" replace />} />
            <Route path="/edit/:name" element={<PageEditor />} />
            <Route path="/diff/:name" element={<DiffViewer />} />
            <Route path="/search" element={<SearchResultsPage />} />
            <Route path="/page-graph" element={<PageGraphView />} />
            <Route path="/preferences" element={<UserPreferencesPage />} />
            <Route path="/me/mentions" element={<MentionsPage />} />
            <Route path="/reset-password" element={<ResetPasswordPage />} />
            <Route path="/login" element={<LoginPage />} />
            <Route path="/change-password" element={<ChangePasswordPage />} />
            <Route path="/admin" element={<AdminLayout />}>
              <Route index element={<OverviewDashboard />} />
              <Route path="users" element={<AdminUsersPage />} />
              <Route path="content" element={<AdminContentPage />} />
              <Route path="security" element={<AdminSecurityPage />} />
              <Route path="embeddings" element={<AdminEmbeddingsPage />} />
              <Route path="apikeys" element={<AdminApiKeysPage />} />
              <Route path="retrieval-quality" element={<AdminRetrievalQualityPage />} />
              <Route path="drift" element={<AdminDriftPage />} />
              <Route path="insights" element={<InsightsPanel />} />
              <Route path="page-ownership" element={<AdminPageOwnershipPage />} />
              <Route path="audit" element={<AdminAuditPage />} />
              <Route path="attestations" element={<AdminAttestationsPage />} />
              <Route path="connectors" element={<AdminConnectorsPage />} />
              <Route path="connectors/new" element={<AddConnectorWizard />} />
              <Route path="connectors/:id" element={<ConnectorDetailPage />} />
              <Route path="*" element={<RouteNotFound />} />
            </Route>
            <Route path="*" element={<RouteNotFound />} />
          </Route>
        </Routes>
        </Suspense>
        </RouteErrorBoundary>
      </BrowserRouter>
    </AuthProvider>
    </CapabilitiesProvider>
    </QueryClientProvider>
  </React.StrictMode>
);

if (isDesignOn()) loadSiteFrame().then(start);
else start();
