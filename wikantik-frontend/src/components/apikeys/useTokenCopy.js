import { useState, useRef, useEffect } from 'react';

/** Copies `token` to the clipboard: `copied` is true for two seconds afterwards, `copyFailed` after a refusal. */
export function useTokenCopy(token) {
  const [copied, setCopied] = useState(false);
  const [copyFailed, setCopyFailed] = useState(false);
  const copiedTimer = useRef(null);
  useEffect(() => () => clearTimeout(copiedTimer.current), []);

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(token);
      setCopyFailed(false);
      setCopied(true);
      clearTimeout(copiedTimer.current);
      copiedTimer.current = setTimeout(() => setCopied(false), 2000);
    } catch (e) {
      console.warn('RevealedTokenModal: clipboard copy failed', e);
      setCopied(false);
      setCopyFailed(true);
    }
  };

  return { copied, copyFailed, copy };
}
