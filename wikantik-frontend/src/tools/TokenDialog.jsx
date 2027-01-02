import Button from '../design-system/Button';
import FormDialog from '../design-system/FormDialog';
import Icon from '../design-system/Icon';
import { useTokenCopy } from '../components/apikeys/useTokenCopy';

/** A new key, shown once (ADM-13): RevealedTokenModal in the design system. Only its button closes it, so Escape or a
 * click beside it does not lose the key. */
export default function TokenDialog({ token, record, onClose }) {
  const { copied, copyFailed, copy } = useTokenCopy(token);
  return (
    <FormDialog title="Copy the key now" onClose={() => {}}>
      <div className="tool-dialog-text">
        <p>
          This is the key for <strong>{record.principalLogin}</strong>{record.label ? <> ({record.label})</> : null}. It is shown once:
          the wiki keeps only its fingerprint and cannot show it again.
        </p>
      </div>
      <div className="tool-secret">
        <code>{token}</code>
        <Button size="sm" onClick={copy}><Icon name={copied ? 'check' : 'page'} size={14} />{copied ? 'Copied' : 'Copy key'}</Button>
      </div>
      {copyFailed && <p className="ui-field-error" role="alert">It could not be copied. Select the key above and copy it by hand.</p>}
      {record.internalBaseUrl && (
        <p className="tool-dialog-text">Address for programs on this wiki&apos;s network: <code>{record.internalBaseUrl}</code></p>
      )}
      <div className="modal-actions">
        <Button variant="primary" onClick={onClose}>I have saved it</Button>
      </div>
    </FormDialog>
  );
}
