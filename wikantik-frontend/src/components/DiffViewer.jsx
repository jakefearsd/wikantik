import { useState, useEffect } from 'react';
import { useParams, useSearchParams, Link } from 'react-router-dom';
import { usePageDiff, usePageHistory, usePageSource } from '../queries/pages';
import Spinner from './ui/Spinner';
import ApprovalDecisionLink from './ApprovalDecisionLink';
import { approvalDecision } from '../utils/approval';
import { proseClass } from '../tools/designOn';
import '../styles/article.css';

/**
 * The server's rendered diff (`/api/diff`'s `diffHtml`), styled as on the compare page. Shared with the editor's
 * outside-change dialog. `html` is inserted unescaped, so pass only the server's diff output, never user text.
 */
export function DiffHtml({ html }) {
  return (
    <article
      className={proseClass()}
      data-testid="diff-html"
      style={{
        background: 'var(--bg-elevated)',
        border: '1px solid var(--border)',
        borderRadius: 'var(--radius-md)',
        padding: 'var(--space-lg)',
        overflowX: 'auto',
      }}
      dangerouslySetInnerHTML={{ __html: html }}
    />
  );
}

/** "v8 — Ana +2 (note)": the author plus a count of the other contributors. */
function versionLabel(v) {
  const others = Array.isArray(v.contributors) ? v.contributors.filter((c) => c && c !== v.author).length : 0;
  const who = `${v.author || 'unknown'}${others > 0 ? ` +${others}` : ''}`;
  return `v${v.version} — ${who} (${v.changeNote || 'no note'})`;
}

function versionTitle(v) {
  return Array.isArray(v.contributors) && v.contributors.length > 0 ? v.contributors.join(', ') : undefined;
}

/** A labelled-by-parent version dropdown; `onChange` receives the chosen version number. */
function VersionSelect({ value, onChange, versions }) {
  return (
    <select
      value={value ?? ''}
      onChange={e => onChange(Number(e.target.value))}
      style={{
        marginLeft: 'var(--space-sm)',
        padding: 'var(--space-xs) var(--space-sm)',
        border: '1px solid var(--border)',
        borderRadius: 'var(--radius-sm)',
        background: 'var(--bg)',
        color: 'var(--text)',
        fontFamily: 'var(--font-ui)',
        fontSize: '0.85rem',
      }}
    >
      {versions.map(v => (
        <option key={v.version} value={v.version} title={versionTitle(v)}>
          {versionLabel(v)}
        </option>
      ))}
    </select>
  );
}

/** `value` as a version number if the page has that version, else null. */
function knownVersion(value, versions) {
  return versions?.find(v => String(v.version) === value)?.version ?? null;
}

/**
 * The compare-versions route (`/diff/:name`): two version pickers and the server's rendered diff between them.
 * `?from=<version>&to=<version>` sets the starting selection.
 */
export default function DiffViewer() {
  const { name } = useParams();
  const history = usePageHistory(name);
  const versions = history.data ? history.data.versions || [] : null;
  const loading = history.isPending;
  const historyError = history.isError ? history.error?.message || 'Failed to load version history' : null;

  // The user's picks, remembered with the address they were made on; until then the selection comes from the query,
  // else from the history (from = oldest, to = newest), so a page change starts from that default again.
  const [searchParams] = useSearchParams();
  const address = `${name}?${searchParams}`;
  const [picked, setPicked] = useState({ address: null, from: null, to: null });
  const mine = picked.address === address ? picked : null;
  let defaultFrom = null;
  let defaultTo = null;
  if (versions && versions.length >= 2) {
    defaultFrom = versions[versions.length - 1].version;
    defaultTo = versions[0].version;
  } else if (versions && versions.length === 1) {
    defaultFrom = versions[0].version;
    defaultTo = versions[0].version;
  }
  const fromVer = mine?.from ?? knownVersion(searchParams.get('from'), versions) ?? defaultFrom;
  const toVer = mine?.to ?? knownVersion(searchParams.get('to'), versions) ?? defaultTo;
  const setFromVer = (v) => setPicked({ address, from: v, to: toVer });
  const setToVer = (v) => setPicked({ address, from: fromVer, to: v });

  const source = usePageSource(name);
  const canEdit = !!source.data?.permissions?.edit;
  useEffect(() => {
    if (source.isError) console.warn('[diff] could not load page permissions', source.error?.message || source.error);
  }, [source.isError, source.error]);
  const currentVersion = versions && versions.length ? versions[0].version : null;
  // The diff from the approved version of a changed page leads to its decision (DPA-52).
  const approval = source.data?.approval;
  const decides = !!approvalDecision(approval) && fromVer != null && fromVer === approval.version;

  // A valid, distinct version pair to diff — null while unselected/equal.
  const hasPair = fromVer != null && toVer != null && fromVer !== toVer;
  const diff = usePageDiff(name, fromVer, toVer, { enabled: hasPair });
  const diffLoading = hasPair && diff.isLoading;
  const diffHtml = hasPair && diff.data ? diff.data.diff || '' : null;
  const error = hasPair && diff.isError ? diff.error?.message || 'Failed to load diff' : historyError;

  if (loading) {
    return (
      <div className="page-enter" style={{ textAlign: 'center', padding: 'var(--space-2xl)', color: 'var(--text-muted)' }}>
        <Spinner label="Loading…" />
      </div>
    );
  }

  if (history.error?.status === 404) {
    return (
      <div className="page-enter" style={{ textAlign: 'center', padding: 'var(--space-2xl) 0' }}>
        <h1 style={{ fontFamily: 'var(--font-display)', fontSize: '2rem', marginBottom: 'var(--space-md)' }}>
          Page not found
        </h1>
        <p style={{ color: 'var(--text-muted)' }}>"{name}" doesn't exist, so there is nothing to compare.</p>
      </div>
    );
  }

  if (historyError && !versions) {
    return (
      <div className="page-enter">
        <div className="error-banner">{historyError}</div>
      </div>
    );
  }

  return (
    <div className="page-enter">
      <h2 style={{
        fontFamily: 'var(--font-display)',
        fontSize: '1.5rem',
        fontWeight: 700,
        marginBottom: 'var(--space-lg)',
      }}>
        Compare versions: {name}
      </h2>

      {versions && versions.length < 2 && (
        <p style={{ color: 'var(--text-muted)', fontFamily: 'var(--font-ui)', fontSize: '0.9rem' }}>
          This page has fewer than two versions. Nothing to compare.
        </p>
      )}

      {versions && versions.length >= 2 && (
        <>
          <div style={{
            display: 'flex',
            gap: 'var(--space-lg)',
            alignItems: 'center',
            marginBottom: 'var(--space-xl)',
            flexWrap: 'wrap',
          }}>
            <label style={{ fontFamily: 'var(--font-ui)', fontSize: '0.85rem', color: 'var(--text-secondary)' }}>
              From version:
              <VersionSelect value={fromVer} onChange={setFromVer} versions={versions} />
            </label>

            <label style={{ fontFamily: 'var(--font-ui)', fontSize: '0.85rem', color: 'var(--text-secondary)' }}>
              To version:
              <VersionSelect value={toVer} onChange={setToVer} versions={versions} />
            </label>

            {canEdit && fromVer != null && fromVer !== currentVersion && (
              <Link to={`/edit/${name}`} state={{ restoreVersion: fromVer }} data-testid="diff-restore"
                className="btn btn-ghost btn-sm">
                Restore version {fromVer}
              </Link>
            )}
          </div>

          {error && <div className="error-banner">{error}</div>}

          {decides && fromVer !== toVer && (
            <p data-testid="diff-decision" style={{
              fontFamily: 'var(--font-ui)', fontSize: '0.9rem', color: 'var(--text-secondary)',
              marginBottom: 'var(--space-md)',
            }}>
              These are the changes since the approved version {approval.version}.{' '}
              <ApprovalDecisionLink approval={approval} />
            </p>
          )}

          {fromVer === toVer && (
            <p style={{ color: 'var(--text-muted)', fontFamily: 'var(--font-ui)', fontSize: '0.9rem' }}>
              Select two different versions to see changes.
            </p>
          )}

          {diffLoading && (
            <div style={{ textAlign: 'center', padding: 'var(--space-xl)', color: 'var(--text-muted)' }}>
              <Spinner label="Loading…" />
            </div>
          )}

          {diffHtml && !diffLoading && fromVer !== toVer && <DiffHtml html={diffHtml} />}
        </>
      )}
    </div>
  );
}
