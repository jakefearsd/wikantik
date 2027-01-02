import { useState, useMemo, useCallback, useRef, useEffect } from 'react';
import { useTableSelection } from './useTableSelection';

const DEFAULT_FILTER_FN = (row, query, columns) => {
  const q = query.toLowerCase();
  return columns.some((col) => {
    if (col.render) {
      // Can't introspect JSX — skip rendered columns in default filter
      return false;
    }
    const val = row[col.id];
    if (val == null) return false;
    return String(val).toLowerCase().includes(q);
  });
};

/**
 * Everything AdminTable does apart from drawing: search, sort, selection, the keyboard, and running a bulk action with
 * its confirmation, its result notice and its retry. The wiki's own look (AdminTable) and the design system's
 * (ToolTable) both draw from this, so they behave alike. The props are AdminTable's; its comment describes them.
 */
export function useAdminTable({ rows, getRowKey, columns, selectable = false, bulkActions = [], onBulkAction, searchable = false, initialSort, pagination }) {
  // ── Search ────────────────────────────────────────────────────────────────
  // Client-side search is incompatible with server-driven pagination — it
  // would only filter the visible page and silently miss matches on other
  // pages. When pagination is active we hide the search input.
  const isPaginated = !!pagination;
  const searchCfg = useMemo(
    () => (!isPaginated && searchable === true ? {} : (!isPaginated && searchable) || null),
    [isPaginated, searchable]
  );
  const [query, setQuery] = useState('');

  const filteredRows = useMemo(() => {
    if (!searchCfg || !query.trim()) return rows;
    const fn = searchCfg.filterFn ?? ((r, q) => DEFAULT_FILTER_FN(r, q, columns));
    return rows.filter((r) => fn(r, query));
  }, [rows, query, searchCfg, columns]);

  // ── Sort ──────────────────────────────────────────────────────────────────
  const [sortState, setSortState] = useState(initialSort ?? null);

  const sortedRows = useMemo(() => {
    if (!sortState) return filteredRows;
    const col = columns.find((c) => c.id === sortState.columnId);
    if (!col || !col.sortable) return filteredRows;
    return [...filteredRows].sort((a, b) => {
      const av = a[sortState.columnId];
      const bv = b[sortState.columnId];
      const cmp = av < bv ? -1 : av > bv ? 1 : 0;
      return sortState.direction === 'asc' ? cmp : -cmp;
    });
  }, [filteredRows, sortState, columns]);

  const handleHeaderClick = (col) => {
    if (!col.sortable) return;
    setSortState((prev) => {
      if (!prev || prev.columnId !== col.id) {
        return { columnId: col.id, direction: 'asc' };
      }
      if (prev.direction === 'asc') return { columnId: col.id, direction: 'desc' };
      return null; // toggle off
    });
  };

  // ── Selection ─────────────────────────────────────────────────────────────
  const { selected, toggle, toggleAll, isSelected, isAllSelected, isIndeterminate, clear } =
    useTableSelection();

  const visibleKeys = useMemo(() => sortedRows.map(getRowKey), [sortedRows, getRowKey]);

  // ── Keyboard shortcuts ────────────────────────────────────────────────────
  const handleKeyDown = useCallback(
    (e) => {
      if ((e.metaKey || e.ctrlKey) && e.key === 'a') {
        if (selectable) {
          e.preventDefault();
          toggleAll(visibleKeys);
        }
      }
      if (e.key === 'Escape') {
        clear();
      }
    },
    [selectable, toggleAll, visibleKeys, clear]
  );

  // ── Pending bulk action ───────────────────────────────────────────────────
  const [pendingAction, setPendingAction] = useState(null); // BulkAction requiring confirm
  const [dispatching, setDispatching] = useState(false);
  const [toast, setToast] = useState(null); // { message, variant, onRetry }

  const dismissToast = useCallback(() => setToast(null), []);

  // Lets the toast's Retry button call the latest dispatchAction (the toast object is
  // created inside dispatchAction, so it cannot reference its own successor directly).
  const dispatchActionRef = useRef(null);

  const dispatchAction = useCallback(
    async (action, overrideKeys = null, reason = undefined) => {
      const targetKeys = overrideKeys ?? [...selected];
      const targetRows = rows.filter((r) => targetKeys.includes(getRowKey(r)));

      if (!onBulkAction) return;

      setDispatching(true);
      try {
        const result = await onBulkAction(action, targetRows, reason);

        const nOk = result.succeeded?.length ?? 0;
        const nFail = result.failed?.length ?? 0;

        if (nFail === 0 && nOk > 0) {
          // Full success — clear selection
          clear();
          setToast({
            message: result.message ?? `${nOk} ${nOk === 1 ? 'item' : 'items'} ${action.label.toLowerCase()}d successfully.`,
            variant: 'success',
          });
        } else if (nFail > 0) {
          // Partial or full failure — keep failed rows selected
          const failedIds = new Set((result.failed ?? []).map((f) => f.id));

          // Reset selection to only the failed rows
          clear();
          targetKeys.forEach((k) => {
            if (failedIds.has(k)) toggle(k);
          });

          const failMessages = (result.failed ?? [])
            .map((f) => f.error)
            .filter(Boolean)
            .slice(0, 2)
            .join('; ');

          const retryKeys = (result.failed ?? []).map((f) => f.id);

          setToast({
            message: `${nOk} succeeded, ${nFail} failed.${failMessages ? ' ' + failMessages : ''}`,
            variant: 'error',
            onRetry: () => {
              dismissToast();
              dispatchActionRef.current?.(action, retryKeys);
            },
          });
        } else {
          // nOk === 0 && nFail === 0 — treat as success with the server message
          clear();
          setToast({
            message: result.message ?? `${action.label} completed.`,
            variant: 'success',
          });
        }
      } catch (err) {
        // Surface error — do NOT swallow
        setToast({
          message: err?.message ?? String(err),
          variant: 'error',
        });
      } finally {
        setDispatching(false);
      }
    },
    [selected, rows, getRowKey, onBulkAction, clear, toggle, dismissToast]
  );

  useEffect(() => {
    dispatchActionRef.current = dispatchAction;
  });

  const handleActionClick = useCallback(
    (action) => {
      if (action.confirm) {
        setPendingAction(action);
      } else if (action.reason) {
        // reason without confirm — open the modal for reason collection only
        setPendingAction(action);
      } else {
        dispatchAction(action);
      }
    },
    [dispatchAction]
  );

  const handleConfirm = useCallback(
    (reason) => {
      const action = pendingAction;
      setPendingAction(null);
      dispatchAction(action, null, reason);
    },
    [pendingAction, dispatchAction]
  );

  const hasActions = selectable && bulkActions.length > 0;
  const selectedRows = useMemo(
    () => rows.filter((r) => selected.has(getRowKey(r))),
    [rows, selected, getRowKey]
  );

  return {
    isPaginated, searchCfg, query, setQuery,
    sortedRows, sortState, handleHeaderClick,
    selected, toggle, toggleAll, isSelected, isAllSelected, isIndeterminate, clear, visibleKeys,
    handleKeyDown, pendingAction, setPendingAction, dispatching, toast, dismissToast,
    handleActionClick, handleConfirm, hasActions, selectedRows,
  };
}
