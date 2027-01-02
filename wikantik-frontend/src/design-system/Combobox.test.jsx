import { render, screen, fireEvent, act, within } from '@testing-library/react';
import { useLayoutEffect } from 'react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import Combobox from './Combobox';

const OPTIONS = [
  { value: 'a', label: 'Ana Lopez', hint: 'ana@x.io' },
  { value: 'b', label: 'Bo Chan' },
  { value: 'c', label: 'Dana Wu' },
];

const scrollIntoView = vi.fn();
beforeEach(() => {
  scrollIntoView.mockClear();
  Element.prototype.scrollIntoView = scrollIntoView;
});

function setup(props = {}) {
  const onChange = vi.fn();
  render(<Combobox label="Assignee" value={null} onChange={onChange} options={OPTIONS} {...props} />);
  return { onChange, input: screen.getByRole('combobox', { name: 'Assignee' }) };
}

describe('Combobox', () => {
  it('shows the selected label when closed', () => {
    const { input } = setup({ value: 'b' });
    expect(input).toHaveValue('Bo Chan');
    expect(input).toHaveAttribute('aria-expanded', 'false');
  });

  it('typing filters by label and hint, case-insensitively', () => {
    const { input } = setup();
    fireEvent.change(input, { target: { value: 'an' } });
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Ana Lopezana@x.io', 'Bo Chan', 'Dana Wu']);
    fireEvent.change(input, { target: { value: 'X.IO' } });
    expect(screen.getAllByRole('option')).toHaveLength(1);
  });

  it('typing narrows to matches only', () => {
    const { input } = setup();
    fireEvent.change(input, { target: { value: 'dana' } });
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Dana Wu']);
  });

  it('ArrowDown then Enter selects and calls onChange with the value', () => {
    const { input, onChange } = setup();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(input).toHaveAttribute('aria-expanded', 'true');
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onChange).toHaveBeenCalledWith('b');
    expect(input).toHaveAttribute('aria-expanded', 'false');
  });

  it('ArrowUp moves back and aria-activedescendant follows', () => {
    const { input } = setup();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    const second = screen.getAllByRole('option')[1];
    expect(input).toHaveAttribute('aria-activedescendant', second.id);
    fireEvent.keyDown(input, { key: 'ArrowUp' });
    expect(input).toHaveAttribute('aria-activedescendant', screen.getAllByRole('option')[0].id);
  });

  it('Escape after typing restores the label and calls nothing', () => {
    const { input, onChange } = setup({ value: 'b' });
    fireEvent.change(input, { target: { value: 'zzz' } });
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(input).toHaveValue('Bo Chan');
    expect(input).toHaveAttribute('aria-expanded', 'false');
    expect(onChange).not.toHaveBeenCalled();
  });

  it('Tab closes without selecting', () => {
    const { input, onChange } = setup();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    fireEvent.keyDown(input, { key: 'Tab' });
    expect(input).toHaveAttribute('aria-expanded', 'false');
    expect(onChange).not.toHaveBeenCalled();
  });

  it('no options shows No matches and Enter does nothing', () => {
    const { input, onChange } = setup({ options: [] });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(screen.getByText('No matches')).toBeInTheDocument();
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onChange).not.toHaveBeenCalled();
    expect(screen.queryAllByRole('option')).toHaveLength(0);
  });

  it('a query matching nothing shows No matches', () => {
    const { input, onChange } = setup();
    fireEvent.change(input, { target: { value: 'qqq' } });
    expect(screen.getByText('No matches')).toBeInTheDocument();
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onChange).not.toHaveBeenCalled();
  });

  it('lists options sharing a label and selects each by its own value', () => {
    const options = [{ value: 'x1', label: 'Sam' }, { value: 'x2', label: 'Sam' }];
    const { input, onChange } = setup({ options });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    const rows = screen.getAllByRole('option');
    expect(rows).toHaveLength(2);
    fireEvent.mouseDown(rows[1]);
    expect(onChange).toHaveBeenLastCalledWith('x2');
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    fireEvent.mouseDown(screen.getAllByRole('option')[0]);
    expect(onChange).toHaveBeenLastCalledWith('x1');
  });

  it('clearable adds a first option that selects null', () => {
    const { input, onChange } = setup({ value: 'a', clearable: true, clearLabel: 'Unassigned' });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    const rows = screen.getAllByRole('option');
    expect(rows[0]).toHaveTextContent('Unassigned');
    fireEvent.mouseDown(rows[0]);
    expect(onChange).toHaveBeenCalledWith(null);
  });

  it('marks the selected option', () => {
    const { input } = setup({ value: 'c' });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    const rows = screen.getAllByRole('option');
    expect(rows[2]).toHaveAttribute('aria-selected', 'true');
    expect(rows[0]).toHaveAttribute('aria-selected', 'false');
  });

  it('disabled cannot open', () => {
    const { input } = setup({ disabled: true });
    expect(input).toBeDisabled();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  });

  it('clicking an option selects it', () => {
    const { input, onChange } = setup();
    fireEvent.focus(input);
    fireEvent.click(input);
    fireEvent.mouseDown(screen.getByRole('option', { name: /Dana Wu/ }));
    expect(onChange).toHaveBeenCalledWith('c');
  });

  it('groups options under a labelled group', () => {
    const options = [
      { value: '1', label: 'One', group: 'Team A' },
      { value: '2', label: 'Two', group: 'Team B' },
      { value: '3', label: 'Three', group: 'Team A' },
    ];
    const { input } = setup({ options });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    const groups = screen.getAllByRole('group');
    expect(groups.map((g) => g.getAttribute('aria-label'))).toEqual(['Team A', 'Team B']);
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['One', 'Three', 'Two']);
  });

  it('renders option icons, hint and error text, and a placeholder', () => {
    const options = [{ value: '1', label: 'One', icon: <i data-testid="ic" /> }];
    const { input } = setup({ options, placeholder: 'Pick', hint: 'Who', error: 'Required' });
    expect(input).toHaveAttribute('placeholder', 'Pick');
    expect(input).toHaveAccessibleDescription('Who Required');
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(screen.getByTestId('ic')).toBeInTheDocument();
  });

  it('hover moves the active option; blur closes; Enter with a typed query picks the first match', () => {
    const { input, onChange } = setup();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    fireEvent.mouseMove(screen.getAllByRole('option')[2]);
    expect(input).toHaveAttribute('aria-activedescendant', screen.getAllByRole('option')[2].id);
    fireEvent.blur(input);
    expect(input).toHaveAttribute('aria-expanded', 'false');
    fireEvent.change(input, { target: { value: 'bo' } });
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onChange).toHaveBeenCalledWith('b');
  });

  it('ArrowDown stops at the last option and ArrowUp at the first', () => {
    const { input } = setup();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    for (let i = 0; i < 5; i += 1) fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(input).toHaveAttribute('aria-activedescendant', screen.getAllByRole('option')[2].id);
    for (let i = 0; i < 5; i += 1) fireEvent.keyDown(input, { key: 'ArrowUp' });
    expect(input).toHaveAttribute('aria-activedescendant', screen.getAllByRole('option')[0].id);
  });

  it('ignores other keys', () => {
    const { input, onChange } = setup();
    fireEvent.keyDown(input, { key: 'Enter' });
    fireEvent.keyDown(input, { key: 'a' });
    expect(onChange).not.toHaveBeenCalled();
  });

  it('scrolls the active option into view as it moves', () => {
    const options = Array.from({ length: 20 }, (_, i) => ({ value: `v${i}`, label: `Item ${i}` }));
    const { input } = setup({ options });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    scrollIntoView.mockClear();
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(scrollIntoView).toHaveBeenCalledWith({ block: 'nearest' });
    expect(scrollIntoView.mock.contexts.at(-1)).toBe(screen.getAllByRole('option')[1]);
  });

  it('selects the text on focus so typing replaces the label', () => {
    const { input } = setup({ value: 'b' });
    const select = vi.spyOn(input, 'select');
    fireEvent.focus(input);
    expect(select).toHaveBeenCalled();
  });

  it('opening without typing shows all options with the selected one active', () => {
    const { input } = setup({ value: 'c' });
    fireEvent.click(input);
    expect(screen.getAllByRole('option')).toHaveLength(3);
    expect(input).toHaveAttribute('aria-activedescendant', screen.getAllByRole('option')[2].id);
  });

  it('Enter with no query and no movement only closes', () => {
    const { input, onChange } = setup({ value: 'b', clearable: true });
    fireEvent.click(input);
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onChange).not.toHaveBeenCalled();
    expect(input).toHaveAttribute('aria-expanded', 'false');
  });

  it('mousedown on the list does not blur the input', () => {
    const { input } = setup();
    fireEvent.click(input);
    const notPrevented = fireEvent.mouseDown(screen.getByRole('listbox'));
    expect(notPrevented).toBe(false);
  });

  it('hides the clear row while a query is typed', () => {
    const { input } = setup({ clearable: true, clearLabel: 'Unassigned' });
    fireEvent.click(input);
    expect(screen.getByText('Unassigned')).toBeInTheDocument();
    fireEvent.change(input, { target: { value: 'an' } });
    expect(screen.queryByText('Unassigned')).not.toBeInTheDocument();
  });

  it('Escape does not reach a parent keydown handler', () => {
    const parent = vi.fn();
    render(<div onKeyDown={parent}><Combobox label="P" value={null} onChange={() => {}} options={OPTIONS} /></div>);
    const input = screen.getByRole('combobox', { name: 'P' });
    fireEvent.click(input);
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(parent).not.toHaveBeenCalled();
  });

  it('typing after a choice, with the list closed, starts a fresh query instead of appending to the label', () => {
    const onChange = vi.fn();
    const { rerender } = render(<Combobox label="Assignee" value={null} onChange={onChange} options={OPTIONS} />);
    const input = screen.getByRole('combobox', { name: 'Assignee' });
    fireEvent.click(input);
    fireEvent.mouseDown(screen.getByRole('option', { name: 'Ana Lopez ana@x.io' }));
    expect(onChange).toHaveBeenCalledWith('a');
    rerender(<Combobox label="Assignee" value="a" onChange={onChange} options={OPTIONS} />);
    expect(input).toHaveAttribute('aria-expanded', 'false');
    expect(input).toHaveValue('Ana Lopez');
    // The caret sits after the label with nothing selected: the box now reads the label plus the typed letter.
    fireEvent.change(input, { target: { value: 'Ana Lopezd' } });
    expect(input).toHaveValue('d');
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Dana Wu']);
  });

  it('typing while open keeps the whole text as the query', () => {
    const { input } = setup({ value: 'b' });
    fireEvent.click(input);
    fireEvent.change(input, { target: { value: 'Bo Cha' } });
    expect(input).toHaveValue('Bo Cha');
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Bo Chan']);
  });

  it('an option icon is decorative: the option is named by its label', () => {
    const options = [{ value: '1', label: 'One', icon: <span role="img" aria-label="Picture of one">1</span> }];
    const { input } = setup({ options });
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(screen.getByRole('option', { name: 'One' })).toBeInTheDocument();
  });

  it('while open and untyped the box is empty with the chosen label as its placeholder, so typing starts fresh', () => {
    const { input } = setup({ value: 'b', placeholder: 'Pick someone' });
    expect(input).toHaveValue('Bo Chan');
    fireEvent.click(input);
    expect(input).toHaveValue('');
    expect(input).toHaveAttribute('placeholder', 'Bo Chan');
    fireEvent.change(input, { target: { value: 'd' } });
    expect(input).toHaveValue('d');
    expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Dana Wu']);
    fireEvent.keyDown(input, { key: 'Escape' });
    expect(input).toHaveValue('Bo Chan');
    expect(input).toHaveAttribute('placeholder', 'Pick someone');
  });

  it('while open with nothing chosen the placeholder is the given one', () => {
    const { input } = setup({ placeholder: 'Pick someone' });
    fireEvent.click(input);
    expect(input).toHaveValue('');
    expect(input).toHaveAttribute('placeholder', 'Pick someone');
  });

  it('takes an id for its input', () => {
    const { input } = setup({ id: 'who' });
    expect(input).toHaveAttribute('id', 'who');
    expect(screen.getByLabelText('Assignee')).toBe(input);
  });

  describe('placement', () => {
    const rect = (r) => ({ x: r.left, y: r.top, right: r.left + r.width, bottom: r.top + r.height, toJSON() {}, ...r });
    let size;
    beforeEach(() => {
      size = { innerWidth: window.innerWidth, innerHeight: window.innerHeight };
      window.innerWidth = 1024;
      window.innerHeight = 768;
    });
    afterEach(() => {
      window.innerWidth = size.innerWidth;
      window.innerHeight = size.innerHeight;
      delete HTMLElement.prototype.showPopover;
    });
    const at = (input, r) => { input.getBoundingClientRect = () => rect(r); };

    it('places the list from the input\'s rectangle, just below it and as wide as it', () => {
      const { input } = setup();
      at(input, { left: 40, top: 100, width: 300, height: 32 });
      fireEvent.click(input);
      const list = screen.getByRole('listbox');
      expect(list.style.left).toBe('40px');
      expect(list.style.width).toBe('300px');
      expect(list.style.top).toBe('134px');
      expect(list.style.bottom).toBe('auto');
    });

    it('flips above the input when there is no room below for the list but more above', () => {
      const tall = vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(120);
      const { input } = setup();
      at(input, { left: 40, top: 700, width: 300, height: 32 });
      fireEvent.click(input);
      const list = screen.getByRole('listbox');
      expect(list.style.top).toBe('auto');
      expect(list.style.bottom).toBe('70px');
      tall.mockRestore();
    });

    it('stays below when the short list fits there', () => {
      const short = vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(20);
      const { input } = setup();
      at(input, { left: 40, top: 700, width: 300, height: 32 });
      fireEvent.click(input);
      expect(screen.getByRole('listbox').style.top).toBe('734px');
      short.mockRestore();
    });

    it('is never wider than the viewport and stays inside it', () => {
      const { input } = setup();
      at(input, { left: 900, top: 100, width: 1200, height: 32 });
      fireEvent.click(input);
      const list = screen.getByRole('listbox');
      expect(list.style.width).toBe('1008px');
      expect(list.style.left).toBe('8px');
    });

    it('is placed again when anything scrolls or the window is resized', () => {
      const { input } = setup();
      at(input, { left: 40, top: 100, width: 300, height: 32 });
      fireEvent.click(input);
      const list = screen.getByRole('listbox');
      at(input, { left: 40, top: 50, width: 300, height: 32 });
      fireEvent.scroll(document.body);
      expect(list.style.top).toBe('84px');
      at(input, { left: 60, top: 50, width: 200, height: 32 });
      fireEvent(window, new Event('resize'));
      expect(list.style.left).toBe('60px');
      expect(list.style.width).toBe('200px');
    });

    it('stops following scrolls once closed', () => {
      const remove = vi.spyOn(window, 'removeEventListener');
      const { input } = setup();
      fireEvent.click(input);
      fireEvent.keyDown(input, { key: 'Escape' });
      expect(remove).toHaveBeenCalledWith('scroll', expect.any(Function), true);
      expect(remove).toHaveBeenCalledWith('resize', expect.any(Function));
      remove.mockRestore();
    });

    it('shows the list as a manual popover, in the top layer above a dialog, where the browser has them', () => {
      const showPopover = vi.fn();
      HTMLElement.prototype.showPopover = showPopover;
      const { input } = setup();
      fireEvent.click(input);
      const list = screen.getByRole('listbox');
      expect(list).toHaveAttribute('popover', 'manual');
      expect(showPopover).toHaveBeenCalledTimes(1);
      expect(showPopover.mock.contexts[0]).toBe(list);
    });

    it('still shows the list when the popover cannot be shown', () => {
      const debug = vi.spyOn(console, 'debug').mockImplementation(() => {});
      HTMLElement.prototype.showPopover = () => { throw new Error('not connected'); };
      const { input } = setup();
      fireEvent.click(input);
      expect(screen.getByRole('listbox')).toBeInTheDocument();
      expect(debug).toHaveBeenCalled();
      debug.mockRestore();
    });
  });

  describe('searching on the server (onQueryChange)', () => {
    beforeEach(() => vi.useFakeTimers());
    afterEach(() => vi.useRealTimers());

    it('asks once with nothing on open, then once after a pause in typing, not once per key', () => {
      const onQueryChange = vi.fn();
      const { input } = setup({ onQueryChange });
      fireEvent.click(input);
      expect(onQueryChange.mock.calls).toEqual([['']]);
      fireEvent.click(input);
      expect(onQueryChange).toHaveBeenCalledTimes(1);
      fireEvent.change(input, { target: { value: 'z' } });
      act(() => { vi.advanceTimersByTime(100); });
      fireEvent.change(input, { target: { value: 'zo' } });
      act(() => { vi.advanceTimersByTime(100); });
      fireEvent.change(input, { target: { value: 'zoe' } });
      expect(onQueryChange).toHaveBeenCalledTimes(1);
      act(() => { vi.advanceTimersByTime(200); });
      expect(onQueryChange.mock.calls).toEqual([[''], ['zoe']]);
    });

    // Before the fix the ref was set in a passive effect, which runs after the paint: a click that lands between the
    // commit and that effect called the older function. A layout effect of a later sibling runs in that gap.
    it('a click right after a redraw asks with the newest onQueryChange, not the one before', () => {
      vi.useRealTimers();
      const older = vi.fn();
      const newer = vi.fn();
      let clicked = false;
      function ClickAfterCommit() {
        useLayoutEffect(() => {
          if (clicked) return;
          clicked = true;
          screen.getByRole('combobox').dispatchEvent(new MouseEvent('click', { bubbles: true }));
        });
        return null;
      }
      const props = { label: 'Assignee', value: null, onChange: () => {}, options: OPTIONS };
      const { rerender } = render(<Combobox {...props} onQueryChange={older} />);
      rerender(<><Combobox {...props} onQueryChange={newer} /><ClickAfterCommit /></>);
      expect(clicked, 'the click was made between the commit and the passive effects').toBe(true);
      expect(older).not.toHaveBeenCalled();
      expect(newer).toHaveBeenCalledWith('');
    });

    it('opened by typing asks only for what was typed, and not at all once closed before the pause ends', () => {
      const onQueryChange = vi.fn();
      const { input } = setup({ onQueryChange });
      fireEvent.change(input, { target: { value: 'zo' } });
      fireEvent.keyDown(input, { key: 'Escape' });
      act(() => { vi.advanceTimersByTime(300); });
      expect(onQueryChange).not.toHaveBeenCalled();
    });

    it('shows the options it is given as they are once the search is answered: the caller has matched them', () => {
      const { input } = setup({ onQueryChange: vi.fn() });
      fireEvent.change(input, { target: { value: 'zzz' } });
      act(() => { vi.advanceTimersByTime(200); });
      expect(screen.getAllByRole('option')).toHaveLength(3);
    });

    /** A search-mode box whose options and loading flag the test sets, as a caller answering searches would. */
    function searching(extra = {}) {
      const onChange = vi.fn();
      const onQueryChange = vi.fn();
      const props = { label: 'Assignee', value: null, onChange, onQueryChange, ...extra };
      const r = render(<Combobox {...props} options={OPTIONS} />);
      const answer = (more) => r.rerender(<Combobox {...props} options={OPTIONS} {...more} />);
      return { onChange, onQueryChange, answer, input: screen.getByRole('combobox', { name: 'Assignee' }) };
    }

    it('from a keystroke until the answer for it, shows Searching… and no option, and Enter chooses nothing', () => {
      const { input, onChange, onQueryChange, answer } = searching();
      fireEvent.click(input);
      expect(screen.getAllByRole('option')).toHaveLength(3);
      fireEvent.change(input, { target: { value: 'zoe' } });
      expect(screen.queryAllByRole('option')).toEqual([]);
      expect(within(screen.getByRole('listbox')).getByText('Searching…')).toBeInTheDocument();
      fireEvent.keyDown(input, { key: 'Enter' });
      expect(onChange).not.toHaveBeenCalled();
      expect(input).toHaveAttribute('aria-expanded', 'true');
      act(() => { vi.advanceTimersByTime(200); });
      expect(onQueryChange).toHaveBeenLastCalledWith('zoe');
      answer({ loading: true });
      expect(screen.queryAllByRole('option')).toEqual([]);
      expect(within(screen.getByRole('listbox')).getByText('Searching…')).toBeInTheDocument();
      fireEvent.keyDown(input, { key: 'ArrowDown' });
      fireEvent.keyDown(input, { key: 'Enter' });
      expect(onChange).not.toHaveBeenCalled();
      answer({ loading: false, options: [{ value: 'z', label: 'Zoe Ng' }, { value: 'y', label: 'Zoe Yu' }] });
      expect(screen.getAllByRole('option').map((o) => o.textContent)).toEqual(['Zoe Ng', 'Zoe Yu']);
      expect(input).toHaveAttribute('aria-activedescendant', screen.getAllByRole('option')[0].id);
      fireEvent.keyDown(input, { key: 'Enter' });
      expect(onChange).toHaveBeenCalledWith('z');
    });

    it('shows no stale option while the search asked for on opening is pending', () => {
      const { input, answer } = searching({ loading: false });
      answer({ loading: true });
      fireEvent.click(input);
      expect(screen.queryAllByRole('option')).toEqual([]);
      expect(within(screen.getByRole('listbox')).getByText('Searching…')).toBeInTheDocument();
      answer({ loading: false });
      expect(screen.getAllByRole('option')).toHaveLength(3);
    });

    it('announces only how many results came (or that the search failed) through a polite live region, never Searching…', () => {
      const { input, answer } = searching();
      const live = () => document.querySelector('.ui-combobox-live');
      expect(live()).toHaveAttribute('aria-live', 'polite');
      expect(live()).toHaveTextContent(/^$/);
      fireEvent.change(input, { target: { value: 'zoe' } });
      // Only the result is spoken: nothing on each keystroke while the search runs.
      expect(live()).toHaveTextContent(/^$/);
      act(() => { vi.advanceTimersByTime(200); });
      answer({ loading: true });
      expect(live()).toHaveTextContent(/^$/);
      answer({ loading: false, options: [{ value: 'z', label: 'Zoe Ng' }, { value: 'y', label: 'Zoe Yu' }] });
      expect(live()).toHaveTextContent('2 results');
      answer({ loading: false, options: [{ value: 'z', label: 'Zoe Ng' }] });
      expect(live()).toHaveTextContent('1 result');
      answer({ loading: false, options: [] });
      expect(live()).toHaveTextContent('No results');
      answer({ loading: false, options: [], searchFailed: true });
      expect(live()).toHaveTextContent('Could not search');
      fireEvent.keyDown(input, { key: 'Escape' });
      expect(live()).toHaveTextContent(/^$/);
    });

    it('has no live region without a search on the server', () => {
      setup();
      expect(document.querySelector('.ui-combobox-live')).toBeNull();
    });

    it('says Could not search when the caller says the search failed', () => {
      const { input } = setup({ onQueryChange: vi.fn(), options: [], searchFailed: true });
      fireEvent.click(input);
      expect(within(screen.getByRole('listbox')).getByText('Could not search')).toBeInTheDocument();
      expect(screen.queryByText('No matches')).toBeNull();
    });

    it('says Searching… in place of No matches while a search is pending', () => {
      const { input } = setup({ onQueryChange: vi.fn(), options: [], loading: true });
      fireEvent.click(input);
      expect(within(screen.getByRole('listbox')).getByText('Searching…')).toBeInTheDocument();
      expect(screen.queryByText('No matches')).toBeNull();
    });

    it('without a search, shows an empty box once the options no longer hold the value, as before', () => {
      vi.useRealTimers();
      const onChange = vi.fn();
      const { rerender } = render(<Combobox label="Assignee" value={null} onChange={onChange} options={OPTIONS} />);
      const input = screen.getByRole('combobox', { name: 'Assignee' });
      fireEvent.click(input);
      fireEvent.mouseDown(screen.getByRole('option', { name: 'Bo Chan' }));
      rerender(<Combobox label="Assignee" value="b" onChange={onChange} options={[{ value: 'z', label: 'Zoe Ng' }]} />);
      expect(input).toHaveValue('');
    });

    it('keeps showing the chosen label after the options change', () => {
      const onChange = vi.fn();
      const props = { label: 'Assignee', onChange, onQueryChange: vi.fn() };
      const { rerender } = render(<Combobox {...props} value={null} options={OPTIONS} />);
      const input = screen.getByRole('combobox', { name: 'Assignee' });
      fireEvent.click(input);
      fireEvent.mouseDown(screen.getByRole('option', { name: 'Bo Chan' }));
      expect(onChange).toHaveBeenCalledWith('b');
      rerender(<Combobox {...props} value="b" options={[{ value: 'z', label: 'Zoe Ng' }]} />);
      expect(input).toHaveValue('Bo Chan');
      rerender(<Combobox {...props} value={null} options={[{ value: 'z', label: 'Zoe Ng' }]} />);
      expect(input).toHaveValue('');
    });
  });
});
