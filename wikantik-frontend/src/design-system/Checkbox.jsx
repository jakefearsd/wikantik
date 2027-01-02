import { useId } from 'react';

/**
 * A labelled checkbox. `onChange` receives the boolean. `hideLabel` keeps the label for assistive technology only.
 * `onShiftChange`, optional, receives the change instead when Shift was held (a range selection).
 */
export default function Checkbox({ label, checked, onChange, onShiftChange, disabled, hint, hideLabel = false }) {
  const id = useId();
  const hintId = hint ? `${id}-hint` : undefined;
  // React reports a checkbox's change from its click, so the native event says whether Shift was held.
  const changed = (e) => {
    if (onShiftChange && e.nativeEvent?.shiftKey) onShiftChange(e.target.checked);
    else onChange(e.target.checked);
  };
  return (
    <div className="ui-check">
      <input
        id={id}
        type="checkbox"
        checked={checked}
        disabled={disabled}
        aria-describedby={hintId}
        onChange={changed}
      />
      <label htmlFor={id} className={hideLabel ? 'sr-only' : undefined}>{label}</label>
      {hint && <div id={hintId} className="ui-field-hint">{hint}</div>}
    </div>
  );
}
