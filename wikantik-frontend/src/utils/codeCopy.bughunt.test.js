import { describe, it, expect, vi, afterEach } from 'vitest';
import { addCopyButtons } from './codeCopy';

describe('addCopyButtons without the async clipboard API (bughunt)', () => {
  const original = Object.getOwnPropertyDescriptor(globalThis.navigator, 'clipboard');
  afterEach(() => {
    if (original) Object.defineProperty(globalThis.navigator, 'clipboard', original);
    else delete globalThis.navigator.clipboard;
  });

  it('reports a failure through onError when navigator.clipboard is unavailable (plain-http origin)', () => {
    Object.defineProperty(globalThis.navigator, 'clipboard', { value: undefined, configurable: true });
    const host = document.createElement('div');
    host.innerHTML = '<pre><code>echo hi</code></pre>';
    const onError = vi.fn();
    addCopyButtons(host, { onCopy: vi.fn(), onError });
    const click = () => host.querySelector('button.code-copy-btn').click();
    // the click handler must not throw an uncaught TypeError; it must route the failure to onError
    let thrown = null;
    const trap = (e) => { thrown = e.error || e; e.preventDefault(); };
    window.addEventListener('error', trap);
    try { click(); } finally { window.removeEventListener('error', trap); }
    expect(thrown).toBeNull();
    expect(onError).toHaveBeenCalledTimes(1);
  });
});
