import { forwardRef } from 'react';
import Field from './Field';

/** A multi-line text input in a Field. `onChange` receives the string. A `className` adds to `ui-input`; the label and
 * description wiring cannot be overridden.
 */
const TextArea = forwardRef(function TextArea(
  { label, hint, error, required, hideLabel, className, value, onChange, rows = 4, ...rest },
  ref,
) {
  return (
    <Field label={label} hint={hint} error={error} required={required} hideLabel={hideLabel}>
      {(aria) => (
        <textarea
          ref={ref}
          {...rest}
          className={className ? `ui-input ${className}` : 'ui-input'}
          rows={rows}
          value={value}
          required={required}
          onChange={(e) => onChange(e.target.value)}
          {...aria}
        />
      )}
    </Field>
  );
});

export default TextArea;
