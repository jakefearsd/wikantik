import { WidgetType } from '@codemirror/view';
import { isolateHistory } from '@codemirror/commands';
import 'katex/dist/katex.min.css';
import { renderedMath } from './mathRender';
import { wikiLinkHref } from '../wikiLinkSyntax';
import { isBlockRef } from '../blockIds';
import { renderMath } from '../math';
import { renderFences } from '../fences/renderFences';
import { fillFenceEnvelope } from '../fences/envelope';
import { TableWidget } from './tableWidget';
import { FenceHeaderWidget, picker, fromPicker, calloutTypeOptions, calloutTypeChange } from './headers';
import { requestLinkCard } from './linkCard';
import { proseClass } from '../../tools/designOn';

const el = (tag, cls, text) => {
  const node = document.createElement(tag);
  if (cls) node.className = cls;
  if (text != null) node.textContent = text;
  return node;
};

export class BulletWidget extends WidgetType {
  eq(other) { return other instanceof BulletWidget; }
  toDOM() { const s = el('span', 'cm-lp-bullet', '•'); s.setAttribute('aria-hidden', 'true'); return s; }
  ignoreEvent() { return false; } // a click lets CodeMirror place the caret (it comes to rest where the item's text starts)
}

export class RuleWidget extends WidgetType {
  eq(other) { return other instanceof RuleWidget; }
  toDOM() { return el('span', 'cm-lp-rule'); }
  ignoreEvent() { return false; }
}

/**
 * An empty cell of a grid table (tableGrid.js): a cell with no text has nothing for a mark to wrap, so this draws its
 * box, sized by its column's width variable like any other cell. The caret rests before it, where typing goes.
 */
export class EmptyCellWidget extends WidgetType {
  constructor({ col, last, align }) { super(); this.col = col; this.last = !!last; this.align = align || null; }
  eq(other) { return other instanceof EmptyCellWidget && other.col === this.col && other.last === this.last && other.align === this.align; }
  toDOM() {
    const s = el('span', `cm-lp-cell cm-lp-cell-empty${this.last ? ' cm-lp-cell-last' : ''}`);
    s.dataset.col = String(this.col);
    s.style.width = `var(--lp-col-${this.col})`;
    if (this.align) s.style.textAlign = this.align;
    return s;
  }
  ignoreEvent() { return false; } // the grid places the caret in the cell (tableGrid.js)
}

export class TextWidget extends WidgetType {
  constructor(text, cls) { super(); this.text = text; this.cls = cls; }
  eq(other) { return other instanceof TextWidget && other.text === this.text && other.cls === this.cls; }
  toDOM() { return el('span', this.cls, this.text); }
  ignoreEvent() { return false; }
}

export class ChipWidget extends WidgetType {
  constructor(text, cls, title) { super(); this.text = text; this.cls = cls; this.title = title; }
  eq(other) { return other instanceof ChipWidget && other.text === this.text && other.cls === this.cls && other.title === this.title; }
  toDOM() {
    const s = el('span', this.cls, this.text);
    if (this.title) s.setAttribute('title', this.title);
    return s;
  }
  ignoreEvent() { return false; } // a mousedown places the caret, which reveals the source (plugins, footnotes)
}

/**
 * A callout's `[!type]` marker in Rich mode: the icon and a type picker. It stays drawn with the caret on its line;
 * the title after it is ordinary text. `rawType` is the word as written (`NOTE`, `faq`).
 */
export class CalloutTitleWidget extends WidgetType {
  constructor(style, rawType) { super(); this.style = style; this.rawType = rawType; }
  eq(other) { return other instanceof CalloutTitleWidget && other.style === this.style && other.rawType === this.rawType; }
  toDOM(view) {
    const wrap = el('span', 'cm-lp-callout-title-widget');
    const icon = el('span', 'cm-lp-callout-icon');
    icon.setAttribute('aria-hidden', 'true');
    wrap.append(icon, picker(view, {
      cls: 'cm-lp-callout-type',
      label: 'Callout type',
      options: calloutTypeOptions(this.rawType),
      userEvent: 'input.callout-type',
      root: () => wrap,
      changeFor: calloutTypeChange,
    }));
    return wrap;
  }
  ignoreEvent(event) { return fromPicker(event); } // elsewhere a click lets CodeMirror place the caret (it rests after the picker)
}

export class ImageWidget extends WidgetType {
  constructor({ src, alt = '', width, height }) {
    super();
    this.src = src; this.alt = alt; this.width = width; this.height = height;
  }
  eq(o) {
    return o instanceof ImageWidget && o.src === this.src && o.alt === this.alt
      && o.width === this.width && o.height === this.height;
  }
  toDOM(view) {
    const wrap = el('span', 'cm-lp-image-wrap');
    const img = el('img', 'cm-lp-image');
    img.setAttribute('src', this.src);
    img.setAttribute('alt', this.alt);
    if (this.width != null) img.setAttribute('width', String(this.width));
    if (this.height != null) img.setAttribute('height', String(this.height));
    img.addEventListener('load', () => view?.requestMeasure?.()); // the real height is known now
    img.addEventListener('error', () => {
      console.warn('[live-preview] image failed to load', this.src);
      wrap.classList.add('cm-lp-image-missing');
      wrap.textContent = this.alt || this.src;
      view?.requestMeasure?.();
    });
    wrap.appendChild(img);
    return wrap;
  }
  ignoreEvent() { return false; } // a click opens the image's card (linkCard.js), or places the caret beside it
}

const TASK_AT = /^(?:[-*+]|\d+[.)])[ \t]+\[([ xX])\]/;

/**
 * Flip the task box whose `[ ]`/`[x]` starts at markerFrom, as one isolated undo step. Never on a read-only document
 * (`view.dispatch` does not check `readOnly` itself).
 */
export function toggleTaskBox(view, markerFrom) {
  if (view.state.readOnly) return false;
  const at = markerFrom + 1;
  const ch = view.state.sliceDoc(at, at + 1);
  if (view.state.sliceDoc(markerFrom, markerFrom + 1) !== '[' || view.state.sliceDoc(at + 1, at + 2) !== ']') return false;
  if (ch !== ' ' && ch !== 'x' && ch !== 'X') return false;
  view.dispatch({
    changes: { from: at, to: at + 1, insert: ch === ' ' ? 'x' : ' ' },
    annotations: isolateHistory.of('full'),
    userEvent: 'input.toggle-task',
  });
  return true;
}

/** Flip the task box of the list item whose marker starts at pos, as one isolated undo step. */
export function toggleTaskAt(view, pos) {
  if (view.state.readOnly) return false;
  const m = TASK_AT.exec(view.state.sliceDoc(pos, view.state.doc.lineAt(pos).to));
  if (!m) return false;
  const at = pos + m[0].length - 2;
  view.dispatch({
    changes: { from: at, to: at + 1, insert: m[1] === ' ' ? 'x' : ' ' },
    annotations: isolateHistory.of('full'),
    userEvent: 'input.toggle-task',
  });
  return true;
}

const taskLabel = (checked, text) => `${checked ? 'Mark task not done' : 'Mark task done'}${text ? `: ${text}` : ''}`;

export class CheckboxWidget extends WidgetType {
  // markerFrom is build-time only: the toggle position is resolved from the DOM at event time, so the
  // widget stays equal (and is not rebuilt) when text above it shifts every offset.
  constructor(checked, markerFrom, text = '') { super(); this.checked = checked; this.markerFrom = markerFrom; this.text = text; }
  eq(other) { return other instanceof CheckboxWidget && other.checked === this.checked && other.text === this.text; }
  updateDOM(dom) { // keeps the same <input> (and its keyboard focus) across a toggle
    dom.checked = this.checked;
    dom.setAttribute('aria-label', taskLabel(this.checked, this.text));
    return true;
  }
  toDOM(view) {
    const box = el('input', 'cm-lp-task');
    box.type = 'checkbox';
    box.checked = this.checked;
    box.disabled = view?.state.readOnly === true;
    box.setAttribute('aria-label', taskLabel(this.checked, this.text));
    const toggle = () => {
      try {
        toggleTaskAt(view, view.posAtDOM(box));
      } catch (err) {
        console.warn('[live-preview] task toggle failed', err?.message || err);
      }
    };
    box.addEventListener('mousedown', (e) => {
      e.preventDefault(); // keep editor focus; the document edit re-renders the box
      toggle();
    });
    box.addEventListener('keydown', (e) => { // keyboard parity: Space/Enter toggle through the same transaction
      if (e.key !== ' ' && e.key !== 'Enter') return;
      e.preventDefault();
      toggle();
    });
    box.addEventListener('click', (e) => e.preventDefault()); // the document, not the input, owns the state
    return box;
  }
  ignoreEvent() { return true; } // handled above
}

/**
 * Block widgets: a mousedown (not on a link) puts the caret at the widget, which reveals its source — or at
 * `placeOf(state, widget start)` for a widget whose first line cannot hold the caret. `instead(pos)`, when given, is
 * asked first and the caret stays where it is when it answers true (a page embed opens its card).
 */
export function revealOnMouseDown(view, dom, placeOf = (_state, pos) => pos, instead = null) {
  dom.addEventListener('mousedown', (e) => {
    e.preventDefault();
    const a = e.target.closest?.('a');
    if (a) {
      if (e.ctrlKey || e.metaKey) window.open(a.href, '_blank', 'noopener');
      return;
    }
    try {
      const at = view.posAtDOM(dom);
      if (instead?.(at)) return;
      view.dispatch({ selection: { anchor: placeOf(view.state, at) } });
      view.focus();
    } catch (err) {
      console.warn('[live-preview] could not place the caret at a block widget', err?.message || err);
    }
  });
}

export class MathWidget extends WidgetType {
  constructor(tex, display) { super(); this.tex = tex; this.display = display; }
  eq(other) { return other instanceof MathWidget && other.tex === this.tex && other.display === this.display; }
  toDOM(view) {
    const node = el(this.display ? 'div' : 'span', this.display ? 'cm-lp-math cm-lp-math-block' : 'cm-lp-math');
    const math = renderedMath(this.tex, this.display);
    if (math.fragment) {
      node.appendChild(math.fragment.cloneNode(true));
    } else { // invalid TeX: show the source, explain on hover
      node.classList.add('cm-lp-math-error');
      node.textContent = this.display ? `$$\n${this.tex}\n$$` : `$${this.tex}$`;
      node.title = math.error;
    }
    if (this.display && view) revealOnMouseDown(view, node);
    return node;
  }
  ignoreEvent() { return this.display; }
}

export class EmbedWidget extends WidgetType {
  constructor(target, section, load) { super(); this.target = target; this.section = section || null; this.load = load; }
  eq(o) { return o instanceof EmbedWidget && o.target === this.target && o.section === this.section; }
  get estimatedHeight() { return 120; }
  toDOM(view) {
    const box = el('div', 'cm-lp-embed');
    const body = el('div', 'cm-lp-embed-body cm-lp-embed-loading', 'Loading…');
    box.append(el('div', 'cm-lp-embed-title', this.section && !isBlockRef(this.section) ? `${this.target} › ${this.section}` : this.target), body);
    const show = (cls, text) => { body.className = `cm-lp-embed-body ${cls}`; body.textContent = text; };
    const load = this.load
      ? Promise.resolve().then(() => this.load(this.target, this.section))
      : Promise.reject(new Error('no embed loader configured'));
    load.then((r) => {
      if (r?.state === 'ok') {
        body.className = `cm-lp-embed-body ${proseClass()}`;
        body.innerHTML = r.html || ''; // server-rendered, view-ACL'd HTML — what the preview's WikiEmbed shows
        renderMath(body);
        // Diagrams in the embedded page, drawn by the reader's pass; it stops writing once the widget is gone.
        if (body.querySelector('figure.wk-fence')) {
          renderFences(body, () => !body.isConnected)
            .then(() => view?.requestMeasure?.())
            .catch((err) => console.warn('[live-preview] embed diagrams failed', this.target, err?.message || err));
        }
      } else if (r?.state === 'missing') show('cm-lp-embed-missing', `"${this.target}" does not exist yet.`);
      else if (r?.state === 'restricted') show('cm-lp-embed-restricted', "You don't have access to this page.");
      else show('cm-lp-embed-error', 'Could not load this embed.');
      view?.requestMeasure?.();
    }).catch((err) => {
      console.warn('[live-preview] embed failed', this.target, this.section, err?.message || err);
      show('cm-lp-embed-error', 'Could not load this embed.');
      view?.requestMeasure?.();
    });
    box.addEventListener('mousedown', (e) => { // Ctrl/Cmd-click opens the embedded page, like a link
      if (!(e.ctrlKey || e.metaKey) || e.target.closest?.('a')) return;
      e.preventDefault();
      e.stopImmediatePropagation();
      const base = (typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '';
      window.open(`${base}/wiki/${wikiLinkHref({ target: this.target, heading: this.section })}`, '_blank', 'noopener');
    }, true);
    // A click opens the embed's card. The widget covers its whole line, and the embed starts after any indentation.
    const embedStart = (pos) => { const line = view.state.doc.lineAt(pos); return line.from + line.text.search(/\S|$/); };
    revealOnMouseDown(view, box, undefined, (pos) => requestLinkCard(view, embedStart(pos)));
    return box;
  }
  ignoreEvent() { return true; } // the widget handles its own mouse events
}

/**
 * A rendered fence (Mermaid, PlantUML) as a block: the shared envelope, drawn by the same pass as the reader view.
 * A server-drawn fence is debounced but does not keep its last drawing: this DOM is recreated on every source
 * change (the preview pane, WikiFence, is what keeps the last drawing).
 */
export class FenceWidget extends WidgetType {
  constructor(language, source) { super(); this.language = language; this.source = source; }
  eq(o) { return o instanceof FenceWidget && o.language === this.language && o.source === this.source; }
  get estimatedHeight() { return 200; }
  toDOM(view) {
    const figure = fillFenceEnvelope(document.createElement('figure'), this.language, this.source);
    const wrap = el('div', 'cm-lp-fence-block');
    wrap.append(figure);
    // drawFence (policy, registry, toolbar) is loaded on first use so a page without diagrams never fetches it.
    import('../fences/drawFence').then(({ drawFence }) => drawFence(figure, () => !figure.isConnected)).then(() => view?.requestMeasure?.())
      .catch((err) => console.warn('[live-preview] fence draw failed', this.language, err?.message || err));
    if (view) {
      // The toolbar (Show source, Expand) works as it does in the preview: a press on it is not a press on the
      // drawing, so it never reveals the fence. Its click then changes the block's height (the source opens under the
      // drawing), which the view must re-measure.
      const onToolbar = (e) => !!e.target.closest?.('.wk-fence-toolbar');
      wrap.addEventListener('mousedown', (e) => { if (onToolbar(e)) e.stopImmediatePropagation(); }, true);
      wrap.addEventListener('click', (e) => { if (onToolbar(e)) view.requestMeasure?.(); });
    }
    // Revealed, the opening line is a header the caret cannot rest on: go to the first body line (when there is one).
    if (view) revealOnMouseDown(view, wrap, (state, pos) => (this.source ? Math.min(state.doc.lineAt(pos).to + 1, state.doc.length) : pos));
    return wrap;
  }
  ignoreEvent() { return true; }
}

/** The widget for a decoration spec's `widget` data (`type` picks the class). `context.loadEmbed` feeds page embeds. Throws on an unknown type. */
export function widgetFor(w, context = {}) {
  switch (w.type) {
    case 'bullet': return new BulletWidget();
    case 'checkbox': return new CheckboxWidget(w.checked, w.markerFrom, w.text);
    case 'rule': return new RuleWidget();
    case 'callout-title': return new CalloutTitleWidget(w.style, w.rawType);
    case 'fence-header': return new FenceHeaderWidget(w);
    case 'image': return new ImageWidget(w);
    case 'math': return new MathWidget(w.tex, !!w.display);
    case 'text': return new TextWidget(w.text, w.cls);
    case 'chip': return new ChipWidget(w.text, w.cls, w.title);
    case 'fence': return new FenceWidget(w.language, w.source);
    case 'table': return new TableWidget(w.source);
    case 'table-cell': return new EmptyCellWidget(w);
    case 'embed': return new EmbedWidget(w.target, w.section, context.loadEmbed);
    default: throw new Error(`unknown live-preview widget type: ${w.type}`);
  }
}
