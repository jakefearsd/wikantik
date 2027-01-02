import Field from './Field';

/** A native time input in a Field. `value` and `onChange` use `HH:mm` or the empty string. */
export default function TimeField({ label, hint, error, hideLabel, value, onChange, min, max, step, ...rest }) {
  return (
    <Field label={label} hint={hint} error={error} hideLabel={hideLabel}>
      {(aria) => (
        <input
          {...rest}
          className="ui-input"
          type="time"
          value={value}
          min={min}
          max={max}
          step={step}
          onChange={(e) => onChange(e.target.value)}
          {...aria}
        />
      )}
    </Field>
  );
}
