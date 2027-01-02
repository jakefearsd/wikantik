import { useId } from 'react';

/**
 * A label, optional hint and error around one control. `children` is a function that receives the props the control
 * needs (`id`, `aria-describedby`, `aria-invalid`) so the label, hint and error are tied to it. `id` is generated unless
 * given.
 */
export default function Field({ id: givenId, label, hint, error, required = false, hideLabel = false, children }) {
  const generatedId = useId();
  const id = givenId || generatedId;
  const hintId = hint ? `${id}-hint` : null;
  const errorId = error ? `${id}-error` : null;
  const describedBy = [hintId, errorId].filter(Boolean).join(' ') || undefined;
  return (
    <div className="ui-field">
      <label htmlFor={id} className={`ui-field-label${hideLabel ? ' sr-only' : ''}`}>
        {label}
        {required && <span className="ui-field-required" aria-hidden="true">*</span>}
      </label>
      {children({ id, 'aria-describedby': describedBy, 'aria-invalid': Boolean(error) })}
      {hint && <div id={hintId} className="ui-field-hint">{hint}</div>}
      {error && <div id={errorId} className="ui-field-error" role="alert">{error}</div>}
    </div>
  );
}
