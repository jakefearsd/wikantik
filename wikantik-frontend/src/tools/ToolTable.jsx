import Button from '../design-system/Button';
import Icon from '../design-system/Icon';
import Menu from '../design-system/Menu';
import TextField from '../design-system/TextField';
import ConfirmBulkModal from '../components/admin/table/ConfirmBulkModal';
import Pagination from '../components/admin/table/Pagination';
import { useAdminTable } from '../components/admin/table/useAdminTable';

const SHOWN_ACTS = 2;

/** The acts of a row (SDS-15): at most two shown, the rest in a menu, and one that ends something always in the menu. */
function RowActs({ row, name, acts }) {
  const shown = acts.filter((a) => a.variant !== 'danger').slice(0, SHOWN_ACTS);
  const rest = acts.filter((a) => !shown.includes(a));
  return (
    <div className="tool-row-acts">
      {shown.map((a) => <Button key={a.id} variant="subtle" size="sm" onClick={() => a.onClick(row)}>{a.label}</Button>)}
      {rest.length > 0 && (
        <Menu label={`More actions for ${name}`}
          items={rest.map((a) => ({ id: a.id, label: a.label, danger: a.variant === 'danger', onSelect: () => a.onClick(row) }))} />
      )}
    </div>
  );
}

/** What can be done with the selected rows; nothing while an act runs. An act that is not possible says why beside itself. */
function SelectionActs({ count, rows, actions, busy, onAction, onClear }) {
  const why = actions.map((a) => (a.disabled ? a.disabled(rows) : false));
  return (
    <div className="tool-selection" role="toolbar" aria-label="Bulk actions">
      <span className="tool-selection-count">{count} selected</span>
      {actions.map((a, i) => (
        <Button key={a.id} size="sm" className={a.variant === 'danger' ? 'tool-danger-text' : ''} disabled={busy || Boolean(why[i])}
          onClick={() => onAction(a)}>
          {a.label}
        </Button>
      ))}
      {why.filter(Boolean).map((reason) => <span className="tool-selection-why" key={reason}>{reason}</span>)}
      <Button size="sm" variant="subtle" disabled={busy} onClick={onClear} aria-label="Clear selection">Clear</Button>
    </div>
  );
}

function Notice({ toast, busy, onDismiss }) {
  return (
    <div className={`tool-notice tool-notice-${toast.variant}`} role="status" aria-live="polite">
      <span>{toast.message}</span>
      {toast.onRetry && <Button size="sm" disabled={busy} onClick={toast.onRetry}>Retry failed</Button>}
      <Button size="sm" variant="subtle" aria-label="Dismiss" onClick={onDismiss}><Icon name="close" /></Button>
    </div>
  );
}

/**
 * The administration's table in the design system: AdminTable's props, its behaviour (`useAdminTable`) and its words.
 * `filters`, optional, stand beside the search box; `getRowName(row)`, optional, names a row for a screen reader where
 * its key does not.
 */
export default function ToolTable(props) {
  const {
    getRowKey, getRowName = getRowKey, columns, selectable = false, bulkActions = [], loading = false, loadingLabel = 'Loading…',
    emptyState, emptyMessage, density = 'comfortable', rowAction, onRowClick, kindLabel = 'items', pagination, filters,
  } = props;
  const t = useAdminTable(props);
  const colSpan = columns.length + (selectable ? 1 : 0) + (rowAction ? 1 : 0);
  const selecting = t.hasActions && t.selected.size > 0;
  // The question before an act is drawn elsewhere on the page, but React passes its keys on to here.
  const onKeyDown = (e) => { if (e.currentTarget.contains(e.target)) t.handleKeyDown(e); };
  const message = loading ? loadingLabel : t.sortedRows.length === 0 && (emptyState ?? emptyMessage ?? 'No items found.');

  return (
    <div className={`tool-table tool-table-${density}`} tabIndex={0} onKeyDown={onKeyDown} role="group" aria-label={`Table of ${kindLabel}`}>
      {t.toast && <Notice toast={t.toast} busy={t.dispatching} onDismiss={t.dismissToast} />}

      {(t.searchCfg || filters || selecting) && (
        <div className="tool-filters">
          {t.searchCfg && (
            <TextField type="search" label="Search" hideLabel placeholder={t.searchCfg.placeholder ?? 'Search…'} value={t.query} onChange={t.setQuery} />
          )}
          {filters}
          {selecting && (
            <SelectionActs count={t.selected.size} rows={t.selectedRows} actions={bulkActions} busy={t.dispatching} onAction={t.handleActionClick} onClear={t.clear} />
          )}
        </div>
      )}

      <div className="tool-table-card" aria-busy={t.dispatching || undefined} inert={t.dispatching}>
        <table>
          <thead>
            <tr>
              {selectable && (
                <th className="tool-cell-check">
                  <input type="checkbox" aria-label="Select all" checked={t.isAllSelected(t.visibleKeys)}
                    ref={(el) => { if (el) el.indeterminate = t.isIndeterminate(t.visibleKeys); }}
                    onChange={() => t.toggleAll(t.visibleKeys)} />
                </th>
              )}
              {columns.map((col) => {
                const dir = t.sortState?.columnId === col.id ? t.sortState.direction : null;
                return (
                  <th key={col.id} title={col.titleHint || undefined} style={{ width: col.width, textAlign: col.align ?? 'left' }}
                    aria-sort={dir ? `${dir}ending` : col.sortable ? 'none' : undefined}>
                    {col.sortable ? (
                      <button type="button" className={`tool-sort${dir ? ` is-${dir}` : ''}`} onClick={() => t.handleHeaderClick(col)}>
                        {col.label}<Icon name="chevron-down" size={12} />
                      </button>
                    ) : col.label}
                  </th>
                );
              })}
              {rowAction && <th className="tool-cell-acts"><span className="sr-only">Actions</span></th>}
            </tr>
          </thead>
          <tbody>
            {message ? <tr><td colSpan={colSpan} className="tool-table-empty">{message}</td></tr> : t.sortedRows.map((row) => {
              const key = getRowKey(row);
              const checked = t.isSelected(key);
              const click = onRowClick && !selectable ? () => onRowClick(row) : undefined;
              return (
                <tr key={key} className={checked ? 'is-selected' : undefined} style={click && { cursor: 'pointer' }} onClick={click}>
                  {selectable && (
                    <td className="tool-cell-check">
                      <input type="checkbox" aria-label={`Select ${getRowName(row)}`} checked={checked}
                        onChange={(e) => t.toggle(key, { shift: e.nativeEvent.shiftKey, allKeys: t.visibleKeys })} />
                    </td>
                  )}
                  {columns.map((col) => (
                    <td key={col.id} style={{ textAlign: col.align ?? 'left' }}>{col.render ? col.render(row) : row[col.id]}</td>
                  ))}
                  {rowAction && (
                    <td className="tool-cell-acts" onClick={(e) => e.stopPropagation()}>
                      <RowActs row={row} name={getRowName(row)} acts={rowAction(row)} />
                    </td>
                  )}
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {t.isPaginated && <Pagination {...pagination} />}

      {t.pendingAction && (
        <ConfirmBulkModal action={t.pendingAction} selectedRows={t.selectedRows} getRowKey={getRowKey} kindLabel={kindLabel}
          onConfirm={t.handleConfirm} onCancel={() => t.setPendingAction(null)} />
      )}
    </div>
  );
}
