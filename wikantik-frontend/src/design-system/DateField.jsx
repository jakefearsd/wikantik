import Field from './Field';

/** A native date input in a Field. `value` and `onChange` use `yyyy-mm-dd` or the empty string. */
export default function DateField({ label, hint, error, hideLabel, value, onChange, min, max, ...rest }) {
  return (
    <Field label={label} hint={hint} error={error} hideLabel={hideLabel}>
      {(aria) => (
        <input
          {...rest}
          className="ui-input"
          type="date"
          value={value}
          min={min}
          max={max}
          onChange={(e) => onChange(e.target.value)}
          {...aria}
        />
      )}
    </Field>
  );
}
