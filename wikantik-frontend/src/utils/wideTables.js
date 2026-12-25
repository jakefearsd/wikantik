// A table is never narrower than its longest unbreakable piece, so one long metric name or URL in a cell made it
// wider than the article and it was drawn underneath the table of contents.

/** An unbroken run this long may break inside its cell; shorter names stay whole, also in a narrow column. */
const LONG_TOKEN = /\S{30,}/;

/**
 * containWideTables — keep every table of `container` inside the article column. Marks long unbroken code and links in
 * cells (`long-token`, which may break anywhere) and puts each outermost table into a `table-scroll` box, where one
 * that is still too wide scrolls sideways. Idempotent; the article's text stays the same (comment anchors read it).
 *
 * @param {Element|null} container
 */
export function containWideTables(container) {
  if (!container) return;
  container.querySelectorAll(':is(th, td) :is(code, a)').forEach((el) => {
    if (LONG_TOKEN.test(el.textContent)) el.classList.add('long-token');
  });
  container.querySelectorAll('table').forEach((table) => {
    if (table.parentElement.closest('table, .table-scroll')) return;
    const box = document.createElement('div');
    box.className = 'table-scroll';
    table.replaceWith(box);
    box.appendChild(table);
  });
}
