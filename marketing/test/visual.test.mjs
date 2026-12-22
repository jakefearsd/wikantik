// The parts of the look that are repeated by hand in each page: icons, "On this page" lists, header and footer.
import { test } from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";
import { ROOT, htmlFiles, relPath, read } from "./_util.mjs";

const icons = new Set([...read(join(ROOT, "assets/icons.svg")).matchAll(/<symbol id="([^"]+)"/g)].map((m) => m[1]));
const part = (html, open, close) => html.slice(html.indexOf(open), html.indexOf(close, html.indexOf(open)));
const template = read(join(ROOT, "templates/page.template.html"));

for (const file of htmlFiles()) {
  const rel = relPath(file);
  const html = read(file);

  test(`icons exist in the sprite: ${rel}`, () => {
    for (const m of html.matchAll(/href="\/assets\/icons\.svg#([^"]+)"/g)) assert.ok(icons.has(m[1]), `no icon "${m[1]}"`);
  });

  test(`"On this page" lists the article's sections: ${rel}`, () => {
    if (!html.includes('class="doc-body"')) return;
    const body = part(html, '<div class="doc-body">', '<aside class="related">');
    const headings = [...body.matchAll(/<h2(?: id="([^"]*)")?>(.*?)<\/h2>/gs)].map((m) => [m[1], m[2].replace(/<[^>]+>/g, "")]);
    const entries = [...part(html, '<nav class="toc"', "</nav>").matchAll(/<a href="#([^"]+)">(.*?)<\/a>/g)].map((m) => [m[1], m[2]]);
    assert.deepEqual(entries, headings);
    assert.equal(new Set(entries.map((e) => e[0])).size, entries.length, "section ids must be unique");
  });

  test(`header and footer match the template: ${rel}`, () => {
    const nav = (h) => part(h, '<nav class="nav-links"', "</nav>");
    assert.equal(nav(html), nav(template));
    assert.equal(part(html, '<footer class="footer', "</footer>"), part(template, '<footer class="footer', "</footer>"));
    assert.ok(html.includes('class="skip-link"'), "missing skip link");
  });
}
