import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { switchDesignOn } from '../test/toolScreen';
import { containWideTables } from './wideTables';

const METRIC = 'pressroom_backup_copy_last_run_timestamp_seconds';

function article(html) {
  const el = document.createElement('article');
  el.innerHTML = html;
  return el;
}

describe('containWideTables', () => {
  it('puts each table into a scroll container of its own, in place', () => {
    const el = article('<p>a</p><table id="t1"><tr><td>1</td></tr></table><p>b</p><table id="t2"><tr><td>2</td></tr></table>');
    containWideTables(el);
    expect([...el.children].map((c) => c.className || c.tagName)).toEqual(['P', 'table-scroll', 'P', 'table-scroll']);
    expect(el.querySelector('#t1').parentElement).toBe(el.children[1]);
    expect(el.querySelector('#t2').parentElement).toBe(el.children[3]);
  });

  it('is idempotent and leaves a table inside a table to the outer one', () => {
    const el = article('<table><tr><td><table><tr><td>x</td></tr></table></td></tr></table>');
    containWideTables(el);
    containWideTables(el);
    expect(el.querySelectorAll('.table-scroll')).toHaveLength(1);
  });

  it('marks only code and links in a cell that hold a very long unbroken piece', () => {
    const el = article(`<p><code id="outside">${METRIC}</code></p><table><tr><th><code id="head">${METRIC}</code></th>`
      + `<td><code id="long">see ${METRIC}</code> <a id="url" href="#">https://auth.example.com/realms/accounts</a>`
      + '<code id="short">expensive</code><code id="words">many short words that are long only when added up</code></td></tr></table>');
    containWideTables(el);
    expect([...el.querySelectorAll('.long-token')].map((e) => e.id)).toEqual(['head', 'long', 'url']);
  });

  it('does not change the text, which comment anchors are found by', () => {
    const el = article(`<p>a</p><table><tr><td><code>${METRIC}</code></td></tr></table><p>b</p>`);
    const before = el.textContent;
    containWideTables(el);
    expect(el.textContent).toBe(before);
  });

  it('marks a paragraph of italics below a table as its note, with the design system on only', () => {
    const table = '<table><tr><td>1</td></tr></table>';
    const html = `<p><em>Before.</em></p>${table}<p><em>Rates of 2026.</em></p><p><em>More.</em></p>${table}<p>Not <em>this</em> one.</p>`;
    const notes = () => { const el = article(html); containWideTables(el); return [...el.querySelectorAll('.table-note')].map((p) => p.textContent); };
    expect(notes()).toEqual([]);
    switchDesignOn();
    expect(notes()).toEqual(['Rates of 2026.']);
  });

  it('accepts a missing container', () => {
    expect(() => containWideTables(null)).not.toThrow();
  });
});

// jsdom has no layout, so the rules are pinned as text; WideTableIT measures them in a real browser.
describe('wide table styling', () => {
  const css = readFileSync(resolve(process.cwd(), 'src/styles/article.css'), 'utf8');

  it('scrolls a wide table inside the article column and breaks the marked pieces', () => {
    expect(css).toMatch(/\.article-prose \.table-scroll\s*\{[^}]*overflow-x:\s*auto;/);
    expect(css).toMatch(/\.article-prose \.long-token\s*\{[^}]*overflow-wrap:\s*anywhere;/);
  });
});
