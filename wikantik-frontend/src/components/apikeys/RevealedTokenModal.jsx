import { useToolScope } from '../../tools/ToolScope';
import TokenDialog from '../../tools/TokenDialog';
import { useTokenCopy } from './useTokenCopy';

/**
 * One-time display of a freshly issued API key. `token` is the plaintext secret (never shown again),
 * `record` supplies `principalLogin`, an optional `label` and, where the wiki has an inside address for programs, that
 * address as `internalBaseUrl` (never the one in the browser); `onClose` is the only way out (the
 * overlay has no backdrop-click handler, so the token is not dismissed by accident).
 */
function RevealedTokenModal(props) {
  return useToolScope() ? <TokenDialog {...props} /> : <WikiTokenModal {...props} />;
}

/** The dialog in the wiki's own look. */
function WikiTokenModal({ token, record, onClose }) {
  const { copied, copyFailed, copy } = useTokenCopy(token);

  return (
    <div className="modal-overlay">
      <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
        <h2 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
          Copy this token now
        </h2>
        <p>
          This is the only time you will see the plaintext key for{' '}
          <strong>{record.principalLogin}</strong>
          {record.label ? <> (<em>{record.label}</em>)</> : null}. Store it somewhere safe —
          after closing this dialog only the hash remains.
        </p>
        <div style={{
          marginTop: 'var(--space-md)',
          padding: 'var(--space-md)',
          background: 'var(--bg-sidebar)',
          border: '1px solid var(--border)',
          borderRadius: '4px',
          fontFamily: 'monospace',
          fontSize: '0.9em',
          wordBreak: 'break-all',
        }}>
          {token}
        </div>
        {record.internalBaseUrl && (
          <p style={{ marginTop: 'var(--space-md)' }}>
            Address for programs on this wiki&apos;s network: <code>{record.internalBaseUrl}</code>
          </p>
        )}
        {copyFailed && (
          <p role="alert" style={{ marginTop: 'var(--space-sm)', color: 'var(--danger, #b00020)' }}>
            Could not copy automatically. Select the token above and copy it manually.
          </p>
        )}
        <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
          <button className="btn btn-ghost" onClick={copy}>
            {copied ? 'Copied ✓' : 'Copy to clipboard'}
          </button>
          <button className="btn btn-primary" onClick={onClose}>
            I've saved it — close
          </button>
        </div>
      </div>
    </div>
  );
}

export default RevealedTokenModal;
