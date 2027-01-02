import { useState, useMemo } from 'react';
import { useAdminResource } from '../../queries/admin';
import useAsyncAction from '../../hooks/useAsyncAction';
import { api } from '../../api/client';

const UNSET = Symbol('unset');
const EMPTY_KEY_FORM = { principalLogin: '', label: '', scope: 'tools', subject: '', pageType: '' };

export const SCOPE_OPTIONS = [
  { value: 'tools', label: 'Tools (OpenAPI)' },
  { value: 'mcp_read', label: 'MCP read (knowledge consumer)' },
  { value: 'mcp_agent', label: 'MCP agent (read, private clusters included)' },
  { value: 'mcp_admin', label: 'MCP admin (full)' },
  { value: 'all', label: 'All (MCP admin + Tools)' },
  {
    value: 'attest',
    label: 'Attest (record design approvals)',
    description: 'For a product that records design approvals. It reads the pin data of every page, private '
      + 'clusters included, and does nothing else. No other scope, not even All, includes it.',
  },
];

export const SUBJECT_HINT = 'Leave empty for a key. For a program that brings an access token of the identity provider: its subject (sub) '
  + 'there. Give its client name as the label; its scope is MCP read or MCP agent.';

/** What a calling program's record may be limited to: the page types, as frontmatter writes them. */
export const PAGE_TYPE_OPTIONS = [
  { value: '', label: 'All pages its scope allows' },
  ...['hub', 'article', 'reference', 'runbook', 'design'].map((type) => ({ value: type, label: `Only ${type} pages` })),
];

export const PAGE_TYPE_HINT = 'For a program with a subject only: a page of another type is not there for it.';

const NO_KEYS = [];

/**
 * Everything the API keys screen does apart from drawing, for both looks of it (AdminApiKeysPage and
 * tools/admin/ApiKeysScreen). The list is a cached admin resource that is reloaded after each write; a bulk revoke also
 * marks the succeeded keys inactive locally, so the table updates before the reload lands.
 */
export function useApiKeyAdmin() {
  const { data: loadedKeys, setData: setKeys, loading, error, reload: loadKeys } = useAdminResource(
    ['admin', 'apikeys'],
    () => api.admin.listApiKeys().then(data => data.keys || []),
  );
  const keys = loadedKeys ?? NO_KEYS;
  const [showRevoked, setShowRevoked] = useState(false);
  const [modalOpen, setModalOpen] = useState(false);
  const [revealed, setRevealed] = useState(null); // { token, record }
  const [confirmRevoke, setConfirmRevoke] = useState(null);
  const [revokeError, setRevokeError] = useState(null);

  const visible = useMemo(() => {
    return showRevoked ? keys : keys.filter(k => k.active);
  }, [keys, showRevoked]);

  const handleGenerate = async ({ subject, pageType, ...form }) => {
    const program = subject.trim() ? { subject: subject.trim(), ...(pageType && { pageType }) } : {};
    const result = await api.admin.createApiKey({ ...form, ...program });
    if (result.token) setRevealed({ token: result.token, record: result }); // a program's record has no secret to show
    await loadKeys();
  };

  const handleRevoke = async (id) => {
    try {
      await api.admin.revokeApiKey(id);
      setConfirmRevoke(null);
      setRevokeError(null);
      await loadKeys();
    } catch (err) {
      // e.g. a 409 from a stale tab: the key became an agent's. Keep the dialog open and say what the server said.
      setRevokeError(err.message || 'Failed to revoke key');
    }
  };

  const handleBulkAction = async (action, selectedRows) => {
    const ids = selectedRows.map(k => String(k.id));
    const result = await api.admin.bulkApiKeyAction(action.id, ids);
    // Remove succeeded keys from local state for immediate UI feedback
    if (result.succeeded && result.succeeded.length > 0) {
      const succeededSet = new Set(result.succeeded);
      setKeys(prev => (prev ?? []).map(k =>
        succeededSet.has(String(k.id)) ? { ...k, active: false } : k
      ));
    }
    return result;
  };

  const rowAction = (k) => {
    if (!k.active) return [];
    return [
      {
        id: 'revoke',
        label: 'Revoke',
        variant: 'danger',
        onClick: () => { setRevokeError(null); setConfirmRevoke(k); },
      },
    ];
  };

  return {
    loading, error, visible, showRevoked, setShowRevoked, handleGenerate, handleRevoke, handleBulkAction, rowAction,
    modalOpen, setModalOpen, revealed, setRevealed, confirmRevoke, setConfirmRevoke, revokeError,
  };
}

/**
 * The state and the saving of the new-key form. `onSave(form)` must reject on failure; on success the form calls
 * `onClose`. It starts empty each time `isOpen` turns true.
 */
export function useApiKeyForm({ isOpen, onClose, onSave }) {
  const [form, setForm] = useState(EMPTY_KEY_FORM);
  const { run: save, busy: saving, error, setError } = useAsyncAction(onSave, {
    fallbackMessage: 'Failed to generate API key',
    onSuccess: () => onClose(),
  });

  // Adjusting state when a prop changes (react.dev/learn/you-might-not-need-an-effect):
  // compare against the previous isOpen during render instead of syncing in an effect,
  // so the form resets in the same render pass the modal opens in.
  const [prevIsOpen, setPrevIsOpen] = useState(UNSET);
  if (isOpen !== prevIsOpen) {
    setPrevIsOpen(isOpen);
    if (isOpen) {
      setForm(EMPTY_KEY_FORM);
      setError(null);
    }
  }

  const set = (key) => (e) => setForm(f => ({ ...f, [key]: e.target.value }));
  const scopeDescription = SCOPE_OPTIONS.find(opt => opt.value === form.scope)?.description;

  const handleSubmit = (e) => {
    e.preventDefault();
    return save(form);
  };

  return { form, set, scopeDescription, saving, error, handleSubmit };
}
