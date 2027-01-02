import { useState } from 'react';
import Field from './Field';

function boundsMessage(min, max) {
  if (min != null && max != null) return `Must be between ${min} and ${max}.`;
  if (min != null) return `Must be at least ${min}.`;
  return `Must be at most ${max}.`;
}

/** Parse what was typed: `{ value }` (null for empty) or `{ error }`. Valid is finite, within min..max, on the step. */
export function parseNumber(text, { min, max, step } = {}) {
  const trimmed = String(text).trim();
  if (trimmed === '') return { value: null };
  const v = Number(trimmed);
  if (!Number.isFinite(v)) return { error: 'Enter a number.' };
  if ((min != null && v < min) || (max != null && v > max)) return { error: boundsMessage(min, max) };
  if (step && Math.abs(v / step - Math.round(v / step)) >= 1e-9) return { error: `Use steps of ${step}.` };
  return { value: v };
}

const toText = (value) => (value == null ? '' : String(value));

/**
 * A number input. The box holds the typed text; `onChange` fires only for a valid number or an empty box (null). An
 * invalid entry shows its own error and calls nothing. `step={null}` accepts any finite number. `onValidity(valid)`, when
 * given, hears after each keystroke whether the box holds a usable entry, so a form can refuse to save while it does not.
 */
export default function NumberField({
  label, hint, error, hideLabel, value, onChange, onValidity, min, max, step = 1, ...rest
}) {
  const [text, setText] = useState(toText(value));
  const [own, setOwn] = useState(null);
  const [seen, setSeen] = useState(value);
  if (value !== seen) {
    setSeen(value);
    if (parseNumber(text, { min, max, step }).value !== value) {
      setText(toText(value));
      setOwn(null);
    }
  }
  const handle = (e) => {
    const next = e.target.value;
    setText(next);
    const result = parseNumber(next, { min, max, step });
    onValidity?.(!result.error);
    if (result.error) {
      setOwn(result.error);
      return;
    }
    setOwn(null);
    onChange(result.value);
  };
  return (
    <Field label={label} hint={hint} error={own ?? error} hideLabel={hideLabel}>
      {(aria) => (
        <input {...rest} className="ui-input" type="text" inputMode="decimal" value={text} onChange={handle} {...aria} />
      )}
    </Field>
  );
}
