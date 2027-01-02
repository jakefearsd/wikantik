import { useRef } from 'react';
import { useToolScope } from '../../../tools/ToolScope';
import ToolTable from '../../../tools/ToolTable';
import { useAdminTable } from './useAdminTable';
import SelectionBar from './SelectionBar';
import ConfirmBulkModal from './ConfirmBulkModal';
import Pagination from './Pagination';
import '../../../styles/admin.css';

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

function SortIcon({ direction }) {
  if (!direction) return <span style={{ opacity: 0.3, marginLeft: 4 }}>⇅</span>;
  return <span style={{ marginLeft: 4 }}>{direction === 'asc' ? '↑' : '↓'}</span>;
}

// ---------------------------------------------------------------------------
// Toast — lightweight inline banner (no new dependency)
// ---------------------------------------------------------------------------

function ToastBanner({ message, variant, onRetry, onDismiss }) {
  const isError = variant === 'error';
  const isSuccess = variant === 'success';
  const style = {
    display: 'flex',
    alignItems: 'center',
    gap: '8px',
    padding: '10px 14px',
    borderRadius: 'var(--radius-sm)',
    fontFamily: 'var(--font-ui)',
    fontSize: '0.875rem',
    marginBottom: '12px',
    background: isError ? '#FEE' : isSuccess ? 'var(--sage-light)' : 'var(--bg-elevated)',
    color: isError ? 'var(--danger, #c0392b)' : isSuccess ? 'var(--sage)' : 'var(--text)',
    border: `1px solid ${isError ? 'var(--danger, #c0392b)' : isSuccess ? 'var(--sage)' : 'var(--border)'}`,
  };

  return (
    <div style={style} role="status" aria-live="polite">
      <span style={{ flex: 1 }}>{message}</span>
      {onRetry && (
        <button
          className="btn btn-ghost btn-sm"
          onClick={onRetry}
          style={{ color: 'var(--danger, #c0392b)', fontSize: '0.8rem' }}
        >
          Retry failed
        </button>
      )}
      <button
        className="btn btn-ghost btn-sm"
        onClick={onDismiss}
        aria-label="Dismiss"
        style={{ padding: '2px 6px', fontSize: '0.8rem' }}
      >
        ✕
      </button>
    </div>
  );
}

// ---------------------------------------------------------------------------
// AdminTable
// ---------------------------------------------------------------------------

/**
 * @param {{
 *   rows: any[],
 *   getRowKey: (row: any) => string,
 *   columns: Array<{id: string, label: string, render?: Function, sortable?: boolean, width?: any, align?: string}>,
 *   selectable?: boolean,
 *   bulkActions?: import('./index').BulkAction[],
 *   onBulkAction?: (action: import('./index').BulkAction, selectedRows: any[], reason?: string) => Promise<import('./index').BulkResult>,
 *   searchable?: boolean | { placeholder?: string, filterFn?: Function },
 *   initialSort?: { columnId: string, direction: 'asc' | 'desc' },
 *   loading?: boolean,
 *   loadingLabel?: string,
 *   emptyState?: any,
 *   emptyMessage?: string,
 *   density?: 'compact' | 'comfortable',
 *   rowAction?: (row: any) => Array<{id: string, label: string, variant?: string, onClick: Function}>,
 *   onRowClick?: (row: any) => void,
 *   kindLabel?: string,
 *   pagination?: { pageSize: number, totalCount: number, currentPage: number, onPageChange: (page: number) => void },
 * }} props
 *
 * Column fields beyond the above: `titleHint` (header tooltip), `align`, `width`. A column
 * without `render` shows `row[col.id]`; sorting compares `row[col.id]` with `<`/`>`, so
 * give a sortable column a plain comparable value. `onRowClick` is ignored when `selectable`.
 * `onBulkAction` resolves with `{ succeeded: id[], failed: {id, error}[], message? }`; ids are
 * `getRowKey` values.
 */
export default function AdminTable(props) {
  return useToolScope() ? <ToolTable {...props} /> : <WikiTable {...props} />;
}

/** The table in the wiki's own look. */
function WikiTable({
  rows,
  getRowKey,
  columns,
  selectable = false,
  bulkActions = [],
  onBulkAction,
  searchable = false,
  initialSort,
  loading = false,
  loadingLabel = 'Loading…',
  emptyState,
  emptyMessage,
  density = 'comfortable',
  rowAction,
  onRowClick,
  kindLabel = 'items',
  // ── Pagination (server-driven, opt-in) ────────────────────────────────────
  // Provide this prop only when the consumer is fetching one page at a time
  // from the server. When set:
  //   - A pagination footer renders below the table.
  //   - Client-side search is suppressed even if `searchable` is passed (it would
  //     only filter the current page, which is misleading).
  //   - Client-side header sort still works on the current page only;
  //     consumers with stable server ordering should pass `sortable: false`
  //     on each column to avoid that confusion.
  // Shape: { pageSize, totalCount, currentPage (0-indexed), onPageChange }.
  pagination,
}) {
  const tableRef = useRef(null);
  const {
    isPaginated, searchCfg, query, setQuery,
    sortedRows, sortState, handleHeaderClick,
    selected, toggle, toggleAll, isSelected, isAllSelected, isIndeterminate, clear, visibleKeys,
    handleKeyDown, pendingAction, setPendingAction, dispatching, toast, dismissToast,
    handleActionClick, handleConfirm, hasActions, selectedRows,
  } = useAdminTable({ rows, getRowKey, columns, selectable, bulkActions, onBulkAction, searchable, initialSort, pagination });

  // ── Render ────────────────────────────────────────────────────────────────
  const colSpan = columns.length + (selectable ? 1 : 0) + (rowAction ? 1 : 0);

  return (
    <div
      className={`admin-table-container admin-table--${density}`}
      ref={tableRef}
      tabIndex={0}
      onKeyDown={handleKeyDown}
      style={{ outline: 'none' }}
    >
      {/* Toast banner */}
      {toast && (
        <ToastBanner
          message={toast.message}
          variant={toast.variant}
          onRetry={toast.onRetry}
          onDismiss={dismissToast}
        />
      )}

      {/* Selection bar */}
      {hasActions && (
        <SelectionBar
          selectedCount={selected.size}
          selectedRows={selectedRows}
          actions={bulkActions}
          onAction={handleActionClick}
          onClear={clear}
        />
      )}

      {/* Search bar */}
      {searchCfg && (
        <div className="admin-toolbar">
          <input
            type="search"
            className="admin-search"
            placeholder={searchCfg.placeholder ?? 'Search…'}
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            aria-label="Search"
          />
        </div>
      )}

      <div className="admin-table-wrapper">
        <table className="admin-table">
          <thead>
            <tr>
              {selectable && (
                <th style={{ width: 40 }}>
                  <input
                    type="checkbox"
                    aria-label="Select all"
                    checked={isAllSelected(visibleKeys)}
                    ref={(el) => {
                      if (el) el.indeterminate = isIndeterminate(visibleKeys);
                    }}
                    onChange={() => toggleAll(visibleKeys)}
                  />
                </th>
              )}
              {columns.map((col) => {
                const dir =
                  sortState?.columnId === col.id ? sortState.direction : null;
                return (
                  <th
                    key={col.id}
                    title={col.titleHint || undefined}
                    style={{
                      width: col.width,
                      textAlign: col.align ?? 'left',
                      cursor: col.sortable ? 'pointer' : 'default',
                    }}
                    onClick={() => handleHeaderClick(col)}
                    aria-sort={
                      dir === 'asc'
                        ? 'ascending'
                        : dir === 'desc'
                        ? 'descending'
                        : col.sortable
                        ? 'none'
                        : undefined
                    }
                  >
                    {col.label}
                    {col.sortable && <SortIcon direction={dir} />}
                  </th>
                );
              })}
              {rowAction && <th style={{ width: 120 }}>Actions</th>}
            </tr>
          </thead>
          <tbody>
            {loading ? (
              <tr>
                <td colSpan={colSpan} className="admin-empty">
                  {loadingLabel}
                </td>
              </tr>
            ) : sortedRows.length === 0 ? (
              <tr>
                <td colSpan={colSpan} className="admin-empty">
                  {emptyState ?? emptyMessage ?? 'No items found.'}
                </td>
              </tr>
            ) : (
              sortedRows.map((row) => {
                const key = getRowKey(row);
                const checked = isSelected(key);
                const rowActions = rowAction ? rowAction(row) : [];

                return (
                  <tr
                    key={key}
                    style={{ cursor: onRowClick ? 'pointer' : undefined }}
                    onClick={
                      onRowClick && !selectable
                        ? () => onRowClick(row)
                        : undefined
                    }
                  >
                    {selectable && (
                      <td
                        onClick={(e) => e.stopPropagation()}
                        style={{ width: 40 }}
                      >
                        <input
                          type="checkbox"
                          aria-label={`Select ${key}`}
                          checked={checked}
                          onChange={(e) =>
                            toggle(key, {
                              shift: e.nativeEvent.shiftKey,
                              allKeys: visibleKeys,
                            })
                          }
                        />
                      </td>
                    )}
                    {columns.map((col) => (
                      <td
                        key={col.id}
                        style={{ textAlign: col.align ?? 'left' }}
                      >
                        {col.render ? col.render(row) : row[col.id]}
                      </td>
                    ))}
                    {rowAction && (
                      <td className="admin-cell-actions">
                        {rowActions.map((a) => (
                          <button
                            key={a.id}
                            className={`btn btn-ghost btn-sm${a.variant === 'danger' ? ' btn-danger' : ''}`}
                            onClick={(e) => {
                              e.stopPropagation();
                              a.onClick(row);
                            }}
                          >
                            {a.label}
                          </button>
                        ))}
                      </td>
                    )}
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>

      {/* Pagination footer (server-driven, opt-in) */}
      {isPaginated && (
        <Pagination
          currentPage={pagination.currentPage}
          pageSize={pagination.pageSize}
          totalCount={pagination.totalCount}
          onPageChange={pagination.onPageChange}
        />
      )}

      {/* Confirm modal */}
      {pendingAction && (
        <ConfirmBulkModal
          action={pendingAction}
          selectedRows={selectedRows}
          getRowKey={getRowKey}
          kindLabel={kindLabel}
          onConfirm={handleConfirm}
          onCancel={() => setPendingAction(null)}
        />
      )}

      {/* Dispatch overlay */}
      {dispatching && (
        <div
          style={{
            position: 'absolute',
            inset: 0,
            background: 'rgba(255,255,255,0.4)',
            zIndex: 10,
            cursor: 'wait',
          }}
          aria-hidden="true"
        />
      )}
    </div>
  );
}
