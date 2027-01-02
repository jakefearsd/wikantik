import { forwardRef } from 'react';
import Field from './Field';

/** A single-line text input in a Field. `onChange` receives the string. A `className` adds to `ui-input`; an `id`
 * becomes the input's id, with the label tied to it; `invalid` marks the box invalid when its error is shown
 * elsewhere; the label and description wiring cannot be overridden.
 */
const TextField = forwardRef(function TextField(
  { id, label, hint, error, required, hideLabel, className, value, onChange, type = 'text', invalid = false, ...rest },
  ref,
) {
  return (
    <Field id={id} label={label} hint={hint} error={error} required={required} hideLabel={hideLabel}>
      {(aria) => (
        <input
          ref={ref}
          {...rest}
          className={className ? `ui-input ${className}` : 'ui-input'}
          type={type}
          value={value}
          required={required}
          onChange={(e) => onChange(e.target.value)}
          {...aria}
          aria-invalid={aria['aria-invalid'] || invalid}
        />
      )}
    </Field>
  );
});

export default TextField;
