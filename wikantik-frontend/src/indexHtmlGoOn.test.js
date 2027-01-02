import { describe, it, expect, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// Runs the first inline script of index.html, which must come before anything a browser would draw or wait for.
const html = readFileSync(resolve(__dirname, '../index.html'), 'utf8');
const script = /<head>[\s\S]*?<script>([\s\S]*?)<\/script>/.exec(html)[1];

function load(store) {
  const replace = vi.fn();
  const storage = { getItem: (k) => store[k] ?? null, removeItem: (k) => { delete store[k]; } };
  new Function('window', 'sessionStorage', script)({ location: { replace } }, storage);
  return replace;
}

describe('index.html after signing out at the provider', () => {
  it('goes on to the account chooser once', () => {
    const store = { 'wikantik.sso.goOnTo': '/sso/login?prompt=select_account' };
    expect(load(store)).toHaveBeenCalledWith('/sso/login?prompt=select_account');
    expect(load({ 'wikantik.sso.goOnTo': '/app/sso/staff/login?prompt=select_account' }))
      .toHaveBeenCalledWith('/app/sso/staff/login?prompt=select_account');
    expect(load(store)).not.toHaveBeenCalled();
  });

  it('goes nowhere else', () => {
    for (const other of ['https://evil.example/', '//evil.example/sso/login?prompt=select_account', 'javascript:alert(1)']) {
      expect(load({ 'wikantik.sso.goOnTo': other })).not.toHaveBeenCalled();
    }
  });

  it('loads as usual when storage is blocked', () => {
    const blocked = { getItem: () => { throw new Error('SecurityError'); } };
    expect(() => new Function('window', 'sessionStorage', script)({ location: {} }, blocked)).not.toThrow();
  });
});
