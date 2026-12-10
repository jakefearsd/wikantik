import { createContext, useContext } from 'react';
import { useCapabilitiesQuery } from '../queries/capabilities';

const CapabilitiesContext = createContext(null);

// Fail-open defaults: every capability defaults to enabled (and genaiMode to
// "full") so a broken/slow /api/capabilities call never blanks out the UI of
// an existing deployment — the SPA renders exactly as it did before this
// endpoint existed until proven otherwise by a real `false` in the response.
const DEFAULT_CAPABILITIES = {
  hybridSearch: true,
  genaiMode: 'full',
  connectors: true,
  citations: true,
};

export function CapabilitiesProvider({ children }) {
  const { data, isPending } = useCapabilitiesQuery();
  // Fail open: no (or a falsy) response keeps the all-enabled defaults; a response is merged over them.
  const capabilities = data ? { ...DEFAULT_CAPABILITIES, ...data } : DEFAULT_CAPABILITIES;
  const loading = isPending;

  return (
    <CapabilitiesContext.Provider value={{ capabilities, loading }}>
      {children}
    </CapabilitiesContext.Provider>
  );
}

// Deliberately does NOT throw when used outside a CapabilitiesProvider
// (unlike useAuth) — capability gating must never be the reason a component
// crashes, and plenty of existing unit tests render leaf components (Sidebar,
// AdminSidebar, ...) without wrapping every provider in
// the tree. Falls back to the same fail-open defaults.
export function useCapabilities() {
  const ctx = useContext(CapabilitiesContext);
  return ctx || { capabilities: DEFAULT_CAPABILITIES, loading: false };
}
