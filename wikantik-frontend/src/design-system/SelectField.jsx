import Field from './Field';
import Select from './Select';

/**
 * A native select in a Field: the label above it, the hint and error tied to it. `options` are strings or
 * `{ value, label }`; `value` and `onChange` use the option's value (the empty string for none).
 */
export default function SelectField({
  label, hint, error, hideLabel, required, value, onChange, options, placeholder, disabled, ...rest
}) {
  return (
    <Field label={label} hint={hint} error={error} hideLabel={hideLabel} required={required}>
      {(aria) => (
        <Select
          {...rest}
          {...aria}
          value={value}
          onChange={onChange}
          options={options}
          placeholder={placeholder}
          disabled={disabled}
        />
      )}
    </Field>
  );
}
