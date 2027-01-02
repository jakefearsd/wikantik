import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect, vi } from 'vitest';
import Menu, { placeList } from './Menu';

function setup(extra = {}) {
  const run = { a: vi.fn(), b: vi.fn(), c: vi.fn() };
  const items = [
    { id: 'a', label: 'Edit', onSelect: run.a },
    { id: 'b', label: 'Archive', onSelect: run.b, disabled: true },
    { id: 'c', label: 'Delete', onSelect: run.c, danger: true },
  ];
  render(
    <div>
      <Menu label="Actions" items={items} {...extra} />
      <p>outside</p>
    </div>,
  );
  return { run, button: screen.getByRole('button', { name: 'Actions' }) };
}

describe('Menu', () => {
  it('is closed until clicked, then opens a menu of items', () => {
    const { button } = setup();
    expect(button).toHaveAttribute('aria-haspopup', 'menu');
    expect(button).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    fireEvent.click(button);
    expect(button).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getAllByRole('menuitem')).toHaveLength(3);
    expect(screen.getAllByRole('menuitem')[0]).toHaveFocus();
  });

  it('disabled: the button cannot be pressed and is described by the reason', () => {
    render(<div><Menu label="Actions" items={[]} disabled describedBy="why" /><p id="why">Copy the key first.</p></div>);
    const button = screen.getByRole('button', { name: 'Actions' });
    expect(button).toBeDisabled();
    expect(button).not.toHaveAttribute('aria-busy');
    expect(button).toHaveAccessibleDescription('Copy the key first.');
  });

  it('opens on ArrowDown', () => {
    const { button } = setup();
    fireEvent.keyDown(button, { key: 'ArrowDown' });
    expect(screen.getByRole('menu')).toBeInTheDocument();
    expect(screen.getAllByRole('menuitem')[0]).toHaveFocus();
  });

  it('arrow keys move focus, skip disabled items and wrap', () => {
    const { button } = setup();
    fireEvent.click(button);
    const items = screen.getAllByRole('menuitem');
    fireEvent.keyDown(items[0], { key: 'ArrowDown' });
    expect(items[2]).toHaveFocus();
    fireEvent.keyDown(items[2], { key: 'ArrowDown' });
    expect(items[0]).toHaveFocus();
    fireEvent.keyDown(items[0], { key: 'ArrowUp' });
    expect(items[2]).toHaveFocus();
    fireEvent.keyDown(items[2], { key: 'Home' });
    expect(items[0]).toHaveFocus();
    fireEvent.keyDown(items[0], { key: 'End' });
    expect(items[2]).toHaveFocus();
  });

  it('a disabled item is not runnable', () => {
    const { button, run } = setup();
    fireEvent.click(button);
    const disabled = screen.getByRole('menuitem', { name: 'Archive' });
    expect(disabled).toBeDisabled();
    fireEvent.click(disabled);
    expect(run.b).not.toHaveBeenCalled();
  });

  it('click runs onSelect and closes', () => {
    const { button, run } = setup();
    fireEvent.click(button);
    fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
    expect(run.c).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('Escape closes and returns focus to the button', () => {
    const { button } = setup();
    fireEvent.click(button);
    fireEvent.keyDown(screen.getAllByRole('menuitem')[0], { key: 'Escape' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(button).toHaveFocus();
  });

  it('an outside click closes', () => {
    const { button } = setup();
    fireEvent.click(button);
    fireEvent.mouseDown(screen.getByText('outside'));
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(button).toHaveAttribute('aria-expanded', 'false');
  });

  it('clicking the button again closes', () => {
    const { button } = setup();
    fireEvent.click(button);
    fireEvent.click(button);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('Tab closes the menu; align start adds a class', () => {
    const { button } = setup({ align: 'start' });
    fireEvent.click(button);
    expect(screen.getByRole('menu')).toHaveClass('ui-menu-list-start');
    fireEvent.keyDown(screen.getAllByRole('menuitem')[0], { key: 'Tab' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('returns focus to the button after an item is selected', () => {
    const { button } = setup();
    fireEvent.click(button);
    fireEvent.click(screen.getByRole('menuitem', { name: 'Edit' }));
    expect(button).toHaveFocus();
  });

  it('Escape does not reach a parent keydown handler', () => {
    const parent = vi.fn();
    render(<div onKeyDown={parent}><Menu label="M" items={[{ id: 'a', label: 'A', onSelect: () => {} }]} /></div>);
    fireEvent.click(screen.getByRole('button', { name: 'M' }));
    fireEvent.keyDown(screen.getByRole('menuitem'), { key: 'Escape' });
    expect(parent).not.toHaveBeenCalled();
  });

  // The list is placed in the window, so a scrolling container (the board) cannot cut it off.
  describe('a labelled button', () => {
    function labelled(extra = {}) {
      const onOpen = vi.fn();
      const run = vi.fn();
      const ref = { current: null };
      render(
        <Menu label="Create" buttonClassName="btn btn-primary" buttonRef={ref} onOpen={onOpen} align="start"
          items={[{ id: 'a', label: 'Story', hint: '( c )', shortcut: 'c', onSelect: run }, { id: 'b', label: 'Team', onSelect: run }]} {...extra}>
          <span>+</span> Create
        </Menu>);
      return { onOpen, run, ref, button: screen.getByRole('button', { name: 'Create' }) };
    }

    it('shows what it is given in place of the icon, with its own class, and hands out the button', () => {
      const { button, ref } = labelled();
      expect(button).toHaveTextContent('+ Create');
      expect(button).toHaveClass('btn', 'btn-primary');
      expect(button).not.toHaveClass('ui-menu-button');
      expect(ref.current).toBe(button);
    });

    it('says when it opens, by the pointer and by the arrow key, and not when it closes', () => {
      const { button, onOpen } = labelled();
      fireEvent.click(button);
      expect(onOpen).toHaveBeenCalledTimes(1);
      fireEvent.click(button);
      expect(onOpen).toHaveBeenCalledTimes(1);
      fireEvent.keyDown(button, { key: 'ArrowDown' });
      expect(onOpen).toHaveBeenCalledTimes(2);
    });

    it('shows an item\'s key hint beside its name and names the key to assistive technology', () => {
      const { button } = labelled();
      fireEvent.click(button);
      const story = screen.getByRole('menuitem', { name: 'Story' });
      expect(story).toHaveTextContent('Story( c )');
      expect(story).toHaveAttribute('aria-keyshortcuts', 'c');
      expect(screen.getByRole('menuitem', { name: 'Team' })).not.toHaveAttribute('aria-keyshortcuts');
    });

    it('is disabled and marked busy while its owner is busy', () => {
      const { button } = labelled({ busy: true });
      expect(button).toBeDisabled();
      expect(button).toHaveAttribute('aria-busy', 'true');
    });

    // A characterisation test: it passed before the labelled button existed. The Create menu relies on it, because
    // its entries arrive while it is open.
    it('keeps the focus on the first item when items are added while it is open', () => {
      const items = [{ id: 'a', label: 'Story', onSelect: vi.fn() }];
      const { rerender } = render(<Menu label="More" items={items} />);
      fireEvent.click(screen.getByRole('button', { name: 'More' }));
      rerender(<Menu label="More" items={[...items, { id: 'b', label: 'Team', onSelect: vi.fn() }]} />);
      expect(screen.getAllByRole('menuitem')).toHaveLength(2);
      expect(screen.getByRole('menuitem', { name: 'Story' })).toHaveFocus();
    });
  });

  describe('where the list opens', () => {
    const view = { width: 1000, height: 768 };
    const button = { top: 500, bottom: 530, left: 900, right: 930 };

    it('goes below its button when it fits, its right edge under the button\'s', () => {
      expect(placeList(button, { width: 160, height: 168 }, 'end', view)).toEqual({ top: 532, left: 770 });
    });

    it('goes above its button when it would run off the bottom and there is room above', () => {
      expect(placeList(button, { width: 160, height: 368 }, 'end', view)).toEqual({ top: 130, left: 770 });
    });

    it('goes as low as fits when there is room neither below nor above', () => {
      expect(placeList(button, { width: 160, height: 668 }, 'end', view).top).toBe(96);
    });

    it('never leaves the window sideways', () => {
      expect(placeList({ ...button, left: 0, right: 30 }, { width: 160, height: 100 }, 'end', view).left).toBe(4);
      expect(placeList({ ...button, left: 950, right: 980 }, { width: 160, height: 100 }, 'start', view).left).toBe(836);
    });

    it('is fixed in the window once open, and closes when the page scrolls or the window is resized', () => {
      const { button: opener } = setup();
      fireEvent.click(opener);
      expect(screen.getByRole('menu').style.position).toBe('fixed');
      fireEvent.scroll(document.body);
      expect(screen.queryByRole('menu')).toBeNull();
      fireEvent.click(opener);
      fireEvent(window, new Event('resize'));
      expect(screen.queryByRole('menu')).toBeNull();
    });
  });
});
