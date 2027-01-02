/** The bar's focus ring stands outside its buttons. An entry of the identity menu has an inward one of its own, because the
 *  menu's list cuts off whatever stands outside it; the bar's rule must leave those entries alone. */
import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const css = readFileSync(resolve(process.cwd(), 'src/styles/tools/frame.css'), 'utf8');

describe('the focus ring in the top bar', () => {
  const ring = css.match(/^(:is\(\.site-bar[^{]*):focus-visible \{[^}]*outline-offset: 1px/m)?.[1];

  it('is for its links and buttons, not for the entries of the identity menu', () => {
    document.body.innerHTML = '<header class="site-bar"><a href="/">Wikantik</a><button>Create</button>'
      + '<div class="ui-identity-body"><button class="ui-menu-item ui-identity-item">Preferences</button>'
      + '<a class="ui-menu-item ui-identity-item" href="/admin">Administration</a></div></header>';
    expect([...document.querySelectorAll(ring)].map((e) => e.textContent)).toEqual(['Wikantik', 'Create']);
  });
});
