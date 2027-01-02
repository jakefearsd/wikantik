import { useEffect, useId, useImperativeHandle, useRef, useState } from 'react';

const EM_DASH = '\u2014';
const textOf = (value) => (value == null ? '' : String(value));
const plain = (text) => ({ value: text });

/**
 * A value that reads as text and edits in place. Enter or blur saves (`parse`, then `onSave(value, { viaEnter })`);
 * Escape cancels. An unchanged value is not saved, except on Enter with `saveSameOnEnter`. `onSave` resolves true to
 * close or a string to show as the error, and may reject. Enter also calls `onNavigate('next')`, which
 * returns true when it moved focus elsewhere; otherwise focus comes back to the button. `ref` gets `{ open() }`, to open
 * the editor as a click would. With `cancelInvalidOnBlur`, leaving a value that does not parse cancels rather than
 * keeping the editor open with its error.
 */
export default function InlineEdit({
  label, value, display, onSave, parse = plain, inputMode, width, disabled = false, onNavigate, cancelInvalidOnBlur = false,
  saveSameOnEnter = false, ref,
}) {
  const [editing, setEditing] = useState(false);
  const [text, setText] = useState('');
  const [error, setError] = useState(null);
  const [saving, setSaving] = useState(false);
  const inputRef = useRef(null);
  const buttonRef = useRef(null);
  const busy = useRef(false);
  const closing = useRef(false);
  const mounted = useRef(true);
  const refocus = useRef(false);
  const errorId = useId();

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  useEffect(() => {
    if (editing) {
      inputRef.current?.focus();
      inputRef.current?.select();
    }
    else if (refocus.current) {
      refocus.current = false;
      buttonRef.current?.focus();
    }
  }, [editing]);

  const open = () => {
    if (disabled) return;
    closing.current = false;
    setText(textOf(value));
    setError(null);
    setEditing(true);
  };
  useImperativeHandle(ref, () => ({ open }));

  const shown = display ?? (textOf(value) === '' ? EM_DASH : textOf(value));
  // The name holds the text the button shows when there is a value, so a person who sees "3" can say it (WCAG 2.5.3).
  const named = typeof shown === 'string' && textOf(value) !== '' ? `Edit ${label}: ${shown}` : `Edit ${label}`;
  if (disabled) return <span className="ui-inline-edit-static">{shown}</span>;

  const close = (keyboard) => {
    closing.current = true;
    refocus.current = keyboard;
    setEditing(false);
  };

  // After Enter: move on, and take focus back unless the move put it elsewhere.
  const finish = (viaEnter) => {
    const moved = viaEnter && onNavigate?.('next') === true;
    close(viaEnter && !moved);
  };

  const commit = async (viaEnter) => {
    if (busy.current || closing.current) return;
    const parsed = parse(text);
    if (parsed.error) {
      if (!viaEnter && cancelInvalidOnBlur) close(false);
      else setError(parsed.error);
      return;
    }
    const same = parsed.value === value || (parsed.value == null && value == null);
    if (same && !(viaEnter && saveSameOnEnter)) {
      finish(viaEnter);
      return;
    }
    busy.current = true;
    setSaving(true);
    setError(null);
    let outcome;
    try {
      outcome = await onSave(parsed.value, { viaEnter });
    } catch (e) {
      outcome = e?.message || 'Could not save.';
    }
    busy.current = false;
    if (!mounted.current) return;
    setSaving(false);
    if (outcome === true) {
      finish(viaEnter);
    } else {
      setError(typeof outcome === 'string' ? outcome : 'Could not save.');
    }
  };

  const onKeyDown = (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      commit(true);
    } else if (e.key === 'Escape') {
      e.preventDefault();
      if (busy.current) return;
      close(true);
    }
  };

  const onBlur = () => {
    commit(false);
  };

  if (!editing) {
    return (
      <button type="button" ref={buttonRef} className="ui-inline-edit" aria-label={named} onClick={open}>
        {shown}
      </button>
    );
  }
  return (
    <span className="ui-inline-edit-editor">
      <input
        ref={inputRef}
        className="ui-input ui-inline-edit-input"
        type="text"
        aria-label={label}
        inputMode={inputMode}
        style={width ? { width } : undefined}
        value={text}
        readOnly={saving}
        aria-busy={saving ? 'true' : undefined}
        aria-invalid={error ? 'true' : undefined}
        aria-describedby={error ? errorId : undefined}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={onKeyDown}
        onBlur={onBlur}
      />
      {error && <span id={errorId} role="alert" className="ui-inline-edit-error">{error}</span>}
    </span>
  );
}
