import { describe, it, expect, vi, beforeEach } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// Runs the inline reload ladder taken from index.html against a fake window, because jsdom cannot stub location.replace.
const html = readFileSync(resolve(__dirname, '../index.html'), 'utf8');
const script = /<body>\s*<script>([\s\S]*?)<\/script>/.exec(html)[1];

function boot({ search = '', booted = false } = {}) {
  let handler;
  const replace = vi.fn();
  const win = {
    location: { origin: 'http://localhost', pathname: '/wiki/Main', search, replace },
    addEventListener: (type, fn) => { if (type === 'error') handler = fn; },
    __wikantikBooted: booted,
  };
  const el = { style: {} };
  const doc = { getElementById: () => el, querySelector: () => null };
  const store = {};
  const storage = {
    getItem: (k) => store[k] ?? null,
    setItem: (k, v) => { store[k] = v; },
    removeItem: (k) => { delete store[k]; },
  };
  new Function('window', 'document', 'sessionStorage', 'fetch', script)(win, doc, storage, vi.fn());
  return { fire: (target) => handler({ target }), replace };
}

const own = (tag = 'SCRIPT') => ({ tagName: tag, src: 'http://localhost/assets/a.js' });
const foreign = { tagName: 'LINK', href: 'https://fonts.example/css' };

beforeEach(() => vi.clearAllMocks());

describe('index.html reload ladder', () => {
  it('reloads for a failing own-origin script before the app has booted', () => {
    const { fire, replace } = boot();
    fire(own());
    expect(replace).toHaveBeenCalledTimes(1);
    expect(replace.mock.calls[0][0]).toContain('_r=1');
  });

  it('does nothing once the app has booted', () => {
    const { fire, replace } = boot({ booted: true });
    fire(own());
    expect(replace).not.toHaveBeenCalled();
  });

  it('ignores a failing third-party asset before and after boot', () => {
    for (const booted of [false, true]) {
      const { fire, replace } = boot({ booted });
      fire(foreign);
      expect(replace).not.toHaveBeenCalled();
    }
  });
});
