// The places of the administration area, for the wiki's own sidebar and for the design system's. `toolTitle` and
// `toolLabel` are the words in sentence case (SDS-24), where they differ.
export const GROUPS = [
  {
    title: 'People & Access',
    toolTitle: 'People and access',
    links: [
      { to: '/admin/users', label: 'Users' },
      { to: '/admin/security', label: 'Security' },
      { to: '/admin/apikeys', label: 'API Keys', toolLabel: 'API keys' },
    ],
  },
  {
    title: 'Content',
    links: [
      { to: '/admin/content', label: 'Content & Index', toolLabel: 'Content and index' },
      { to: '/admin/page-ownership', label: 'Page Ownership', toolLabel: 'Page ownership' },
      { to: '/admin/connectors', label: 'Connectors' },
      { to: '/admin/attestations', label: 'Attestations' },
    ],
  },
  {
    title: 'Knowledge & Search',
    toolTitle: 'Knowledge and search',
    links: [
      { to: '/admin/embeddings', label: 'Embeddings' },
      { to: '/admin/retrieval-quality', label: 'Retrieval Quality', toolLabel: 'Retrieval quality' },
      { to: '/admin/drift', label: 'Drift' },
      { to: '/admin/insights', label: 'Search Visibility', toolLabel: 'Search visibility' },
    ],
  },
  {
    title: 'Observability',
    links: [
      { to: '/admin/audit', label: 'Audit' },
    ],
  },
];

// Derive a stable testid slug from a nav `to` path:
//   "/admin"           → "overview"
//   "/admin/users"     → "users"
//   "/admin/page-ownership" → "page-ownership"
export function navSlug(to) {
  return to === '/admin' ? 'overview' : to.replace(/^\/admin\//, '');
}
