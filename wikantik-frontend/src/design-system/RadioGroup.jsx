import { useId } from 'react';

/** A fieldset of radios. `options` is `[{ value, label, hint? }]`; `onChange` receives the option value. `disabled`
 * disables the whole group. */
export default function RadioGroup({ legend, name, value, onChange, options, disabled = false }) {
  const id = useId();
  return (
    <fieldset className="ui-radiogroup" disabled={disabled}>
      <legend>{legend}</legend>
      {options.map((o, i) => {
        const inputId = `${id}-${i}`;
        const hintId = o.hint ? `${inputId}-hint` : undefined;
        return (
          <div className="ui-check" key={o.value}>
            <input
              id={inputId}
              type="radio"
              name={name}
              value={o.value}
              checked={value === o.value}
              aria-describedby={hintId}
              onChange={() => onChange(o.value)}
            />
            <label htmlFor={inputId}>{o.label}</label>
            {o.hint && <div id={hintId} className="ui-field-hint">{o.hint}</div>}
          </div>
        );
      })}
    </fieldset>
  );
}
