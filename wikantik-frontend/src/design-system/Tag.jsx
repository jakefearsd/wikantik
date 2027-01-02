import Icon from './Icon';

/**
 * A label: one neutral pill with an edge. With `color` a dot of that colour comes before the text, so labels can be
 * told apart at a glance while the text stays the information. With `onRemove` it has a remove button.
 */
export default function Tag({ children, color, onRemove, removeLabel = 'Remove', className = '' }) {
  return (
    <span className={`ui-tag ${className}`.trim()}>
      {color && <span className="ui-tag-dot" style={{ background: color }} aria-hidden="true" />}
      {children}
      {onRemove && (
        <button type="button" className="ui-tag-remove" aria-label={removeLabel} onClick={onRemove}><Icon name="close" size={12} /></button>
      )}
    </span>
  );
}
