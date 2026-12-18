import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// jsdom cannot lay anything out, so the class contract is asserted on the rule text; the browser ITs (681 px window) are the
// real-browser check. Ruling P22: a centred dialog always fits the window, so its primary button is always reachable.
const globals = readFileSync(resolve(process.cwd(), 'src/styles/globals.css'), 'utf8');
const admin = readFileSync(resolve(process.cwd(), 'src/styles/admin.css'), 'utf8');

/** The declaration block of the first rule whose selector list is exactly `selector`. */
function block(css, selector) {
  const esc = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const m = new RegExp(`(?:^|\\n)${esc}\\s*\\{([^}]*)\\}`).exec(css);
  return m ? m[1] : null;
}

describe('centred modal sizing (P22)', () => {
  it('the native dialog drops the UA padding/max-width at zero specificity, so .modal-content padding still wins', () => {
    const rule = block(globals, ':where(dialog.modal-dialog)');
    expect(rule).not.toBeNull();
    expect(rule).toMatch(/padding:\s*0/);
    expect(rule).toMatch(/max-width:\s*none/);
    expect(rule).not.toMatch(/15vh/);
  });

  it('the dialog height is the viewport minus the margin, dvh with a vh fallback, and scrolls inside', () => {
    const rule = block(globals, 'dialog.modal-dialog');
    expect(rule).not.toBeNull();
    const vh = rule.indexOf('max-height: calc(100vh - 2 * var(--space-md))');
    const dvh = rule.indexOf('max-height: calc(100dvh - 2 * var(--space-md))');
    expect(vh).toBeGreaterThanOrEqual(0);
    expect(dvh).toBeGreaterThan(vh); // the later declaration wins where dvh is supported
    expect(rule).not.toMatch(/max-height:\s*90vh/);
    expect(rule).toMatch(/overflow-y:\s*auto/);
  });

  it('the dialog re-asserts margin:auto, which the global * { margin: 0 } reset would otherwise strip (it then sits top-left)', () => {
    const rule = block(globals, 'dialog.modal-dialog');
    expect(rule).toMatch(/margin:\s*auto/);
  });

  it('the ::backdrop is the dimmed overlay', () => {
    const rule = block(globals, 'dialog.modal-dialog::backdrop');
    expect(rule).not.toBeNull();
    expect(rule).toMatch(/background:\s*var\(--overlay\)/);
  });

  it('page scroll is locked by CSS while a modal dialog is open (native modals do not lock it)', () => {
    const rule = block(globals, 'html:has(dialog.modal-dialog[open])');
    expect(rule).not.toBeNull();
    expect(rule).toMatch(/overflow:\s*hidden/);
  });

  it('non-centred overlays keep their legacy top offset', () => {
    const rule = block(admin, '.modal-overlay');
    expect(rule).toMatch(/padding-top:\s*15vh/);
    expect(rule).toMatch(/align-items:\s*flex-start/);
  });
});
