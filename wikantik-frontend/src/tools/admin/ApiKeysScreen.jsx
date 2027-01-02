import Button from '../../design-system/Button';
import Checkbox from '../../design-system/Checkbox';
import EmptyState from '../../design-system/EmptyState';
import Field from '../../design-system/Field';
import FormDialog from '../../design-system/FormDialog';
import Lozenge from '../../design-system/Lozenge';
import Select from '../../design-system/Select';
import Tag from '../../design-system/Tag';
import TextField from '../../design-system/TextField';
import AdminPage from '../../components/admin/AdminPage';
import PageHeader from '../../components/admin/PageHeader';
import { PAGE_TYPE_HINT, PAGE_TYPE_OPTIONS, SCOPE_OPTIONS, SUBJECT_HINT, useApiKeyAdmin, useApiKeyForm } from '../../components/admin/useApiKeyAdmin';
import RevealedTokenModal from '../../components/apikeys/RevealedTokenModal';
import useAsyncAction from '../../hooks/useAsyncAction';
import ToolConfirm from '../ToolConfirm';
import ToolTable from '../ToolTable';
import { Person, When, filterBy, nameList } from '../cells';

const nameOf = (k) => k.label || `key ${k.id}`;

const COLUMNS = [
  { id: 'principalLogin', label: 'Runs as', sortable: true, render: (k) => <Person name={k.principalLogin} /> },
  { id: 'label', label: 'Label', render: (k) => k.label || '—' },
  { id: 'active', label: 'Status', render: (k) => (k.active ? <Lozenge tone="done">Active</Lozenge> : <Lozenge>Revoked</Lozenge>) },
  {
    id: 'scope',
    label: 'Scope',
    render: (k) => (
      <span className="tool-scope">
        <code>{k.scope}</code>
        {k.legacyScope && <span title="Stored under the old name 'mcp'. Make a new key and revoke this one."><Tag>Old name</Tag></span>}
        {k.pageType && <Tag>{k.pageType} pages only</Tag>}
      </span>
    ),
  },
  { id: 'fingerprint', label: 'Fingerprint', render: (k) => (k.kind === 'service'
    ? <span title={`Subject ${k.subject}`}>Access token</span>
    : <code title="The start of the key's SHA-256">{k.fingerprint}…</code>) },
  { id: 'createdAt', label: 'Created', sortable: true, render: (k) => <When at={k.createdAt} /> },
  { id: 'lastUsedAt', label: 'Last used', sortable: true, render: (k) => <When at={k.lastUsedAt} never="Never" /> },
];

const SEARCH = { placeholder: 'Filter keys…', filterFn: filterBy('principalLogin', 'label', 'scope') };

const BULK_ACTIONS = [{
  id: 'revoke',
  label: 'Revoke',
  variant: 'danger',
  confirm: {
    title: 'Revoke the selected keys?',
    body: (rows) => (
      <>
        <p>A program that uses one of them is refused from now on (HTTP 403). This cannot be undone.</p>
        <p className="tool-quiet">{nameList(rows.map((k) => `${nameOf(k)} (${k.principalLogin})`))}</p>
      </>
    ),
    confirmLabel: 'Revoke keys',
  },
}];

/** Administration > API keys in the design system. */
export default function ApiKeysScreen() {
  const {
    loading, error, visible, showRevoked, setShowRevoked, handleGenerate, handleRevoke, handleBulkAction, rowAction,
    modalOpen, setModalOpen, revealed, setRevealed, confirmRevoke, setConfirmRevoke, revokeError,
  } = useApiKeyAdmin();
  const revocation = useAsyncAction(handleRevoke); // for its `busy`: the hook keeps the server's refusal in revokeError
  const newKey = () => setModalOpen(true);

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading API keys…">
      <PageHeader title="API keys" description="Keys with which programs and agents use the wiki, each as one user and within one scope."
        actions={<Button variant="primary" onClick={newKey}>New API key</Button>} />

      <ToolTable rows={visible} getRowKey={(k) => String(k.id)} getRowName={nameOf} columns={COLUMNS} selectable bulkActions={BULK_ACTIONS}
        onBulkAction={handleBulkAction} rowAction={rowAction} kindLabel="API keys" searchable={SEARCH}
        initialSort={{ columnId: 'createdAt', direction: 'desc' }}
        filters={<Checkbox label="Show revoked" checked={showRevoked} onChange={setShowRevoked} />}
        emptyMessage={visible.length === 0
          ? <EmptyState message={showRevoked ? 'Every API key is listed here.' : 'Every API key in use is listed here.'} action={<Button onClick={newKey}>New API key</Button>} />
          : 'No key matches the filter.'} />

      {modalOpen && <ApiKeyDialog onClose={() => setModalOpen(false)} onSave={handleGenerate} />}
      {revealed && <RevealedTokenModal token={revealed.token} record={revealed.record} onClose={() => setRevealed(null)} />}

      {confirmRevoke && (
        <ToolConfirm title={`Revoke ${nameOf(confirmRevoke)}?`} confirmLabel="Revoke key" busy={revocation.busy} error={revokeError}
          onConfirm={() => revocation.run(confirmRevoke.id)} onCancel={() => setConfirmRevoke(null)}>
          <p>The key runs as <strong>{confirmRevoke.principalLogin}</strong>. A program that uses it is refused from now on (HTTP 403). This cannot be undone.</p>
        </ToolConfirm>
      )}
    </AdminPage>
  );
}

/** The form of a new key. Render it while it is open. */
function ApiKeyDialog({ onClose, onSave }) {
  const { form, set, scopeDescription, saving, error, handleSubmit } = useApiKeyForm({ isOpen: true, onClose, onSave });
  const field = (key) => ({ value: form[key], onChange: (value) => set(key)({ target: { value } }) });
  return (
    <FormDialog title="New API key" onClose={saving ? () => {} : onClose}>
      {error && <div className="error-banner" role="alert">{error}</div>}
      <form className="tool-form" onSubmit={handleSubmit}>
        <TextField label="Runs as (login name)" {...field('principalLogin')} required autoFocus
          hint="A call with the key may read and do what this user may." />
        <TextField label="Label" {...field('label')} hint="Where the key is used, for example “Claude Code on the laptop”." />
        <Field label="Scope" hint={scopeDescription}>
          {({ id }) => <Select id={id} options={SCOPE_OPTIONS} {...field('scope')} />}
        </Field>
        <TextField label="Subject at the identity provider" {...field('subject')} hint={SUBJECT_HINT} />
        <Field label="May read" hint={PAGE_TYPE_HINT}>
          {({ id }) => <Select id={id} options={PAGE_TYPE_OPTIONS} {...field('pageType')} />}
        </Field>
        <div className="modal-actions">
          <Button variant="subtle" onClick={onClose} disabled={saving}>Cancel</Button>
          <Button variant="primary" type="submit" loading={saving}>Create key</Button>
        </div>
      </form>
    </FormDialog>
  );
}
