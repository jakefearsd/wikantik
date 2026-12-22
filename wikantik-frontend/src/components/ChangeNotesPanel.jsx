import { useState } from 'react';
import { Link } from 'react-router-dom';
import { usePageHistory } from '../queries/pages';
import { contributorText } from '../collab/ContributorList';

/** The contributors other than the author; display names, rendered as plain text. */
function othersOf(v) {
  return Array.isArray(v.contributors) ? v.contributors.filter((c) => c && c !== v.author) : [];
}

/**
 * Collapsible version table for a page (author, date, change note). The history is fetched on first expand.
 * With `canEdit`, every version except the newest gets a "Restore" link that opens the editor with
 * `state.restoreVersion`; with two or more versions a "Compare versions" link goes to the diff page.
 */
export default function ChangeNotesPanel({ pageName, canEdit = false }) {
  const [expanded, setExpanded] = useState(false);
  // Fetched on first expand and kept: `enabled` never goes back to false, so collapsing/re-expanding refetches nothing.
  const [requested, setRequested] = useState(false);
  const history = usePageHistory(pageName, { enabled: requested });
  const versions = history.data ? history.data.versions || [] : null;
  const loading = history.isLoading;
  const error = history.isError ? history.error?.message || 'Failed to load history' : null;

  const toggle = () => {
    setRequested(true);
    setExpanded(v => !v);
  };

  const current = versions && versions.length ? Math.max(...versions.map((v) => v.version)) : null;
  const chevron = expanded ? '▾' : '▸';

  return (
    <div style={{ marginBottom: 'var(--space-lg)' }}>
      <button
        onClick={toggle}
        style={{
          color: 'var(--text-muted)',
          fontSize: '0.8rem',
          cursor: 'pointer',
          background: 'none',
          border: 'none',
          padding: '0',
          userSelect: 'none',
        }}
      >
        Change Notes {chevron}
      </button>

      {expanded && (
        <div
          style={{
            marginTop: 'var(--space-sm)',
            background: 'var(--bg-elevated)',
            border: '1px solid var(--border)',
            borderRadius: 'var(--radius-md)',
            padding: 'var(--space-md)',
          }}
        >
          {loading && <div style={{ color: 'var(--text-muted)', fontSize: '0.875rem' }}>Loading…</div>}
          {error && <div className="error-banner">{error}</div>}
          {versions && versions.length === 0 && (
            <div style={{ color: 'var(--text-muted)', fontSize: '0.875rem' }}>No history available.</div>
          )}
          {versions && versions.length > 0 && (
            <>
              <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.875rem' }}>
                <thead>
                  <tr>
                    {(canEdit ? ['Version', 'Author', 'Date', 'Note', ''] : ['Version', 'Author', 'Date', 'Note']).map(h => (
                      <th key={h || 'actions'} style={{
                        textAlign: 'left',
                        color: 'var(--text-muted)',
                        fontSize: '0.75rem',
                        fontWeight: 500,
                        textTransform: 'uppercase',
                        letterSpacing: '0.04em',
                        paddingBottom: 'var(--space-xs)',
                        borderBottom: '1px solid var(--border)',
                      }}>{h}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {versions.map(v => (
                    <tr key={v.version} style={{ borderBottom: '1px solid var(--border)' }}>
                      <td style={{ padding: 'var(--space-xs) var(--space-sm) var(--space-xs) 0', whiteSpace: 'nowrap', color: 'var(--text-muted)' }}>
                        v{v.version}
                      </td>
                      <td style={{ padding: 'var(--space-xs) var(--space-sm)', whiteSpace: 'nowrap' }}>
                        {othersOf(v).length > 0
                          ? `${v.author || '—'} with ${contributorText(othersOf(v), othersOf(v).length)}`
                          : (v.author || '—')}
                      </td>
                      <td style={{ padding: 'var(--space-xs) var(--space-sm)', whiteSpace: 'nowrap', color: 'var(--text-muted)' }}>
                        {v.lastModified ? new Date(v.lastModified).toLocaleDateString('en-US', { year: 'numeric', month: 'short', day: 'numeric' }) : '—'}
                      </td>
                      <td style={{ padding: 'var(--space-xs) 0 var(--space-xs) var(--space-sm)', color: v.changeNote ? 'inherit' : 'var(--text-muted)' }}>
                        {v.changeNote || '—'}
                      </td>
                      {canEdit && (
                        <td style={{ padding: 'var(--space-xs) 0 var(--space-xs) var(--space-sm)', whiteSpace: 'nowrap' }}>
                          {v.version !== current && (
                            <Link to={`/edit/${pageName}`} state={{ restoreVersion: v.version }} data-testid={`restore-v${v.version}`}
                              style={{ fontFamily: 'var(--font-ui)', fontSize: '0.8rem', color: 'var(--accent)', textDecoration: 'none' }}>
                              Restore
                            </Link>
                          )}
                        </td>
                      )}
                    </tr>
                  ))}
                </tbody>
              </table>
              {versions.length >= 2 && (
                <div style={{ marginTop: 'var(--space-md)', textAlign: 'right' }}>
                  <Link
                    to={`/diff/${pageName}`}
                    style={{
                      fontFamily: 'var(--font-ui)',
                      fontSize: '0.8rem',
                      color: 'var(--accent)',
                      textDecoration: 'none',
                    }}
                  >
                    Compare versions &rarr;
                  </Link>
                </div>
              )}
            </>
          )}
        </div>
      )}
    </div>
  );
}
