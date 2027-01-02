/** An empty place (SDS-16): it says what belongs there and offers the first step. `icon` and `action` are optional. */
export default function EmptyState({ message, action, icon }) {
  return (
    <div className="ui-empty">
      {icon && <div className="ui-empty-icon">{icon}</div>}
      <p className="ui-empty-message">{message}</p>
      {action && <div className="ui-empty-action">{action}</div>}
    </div>
  );
}
