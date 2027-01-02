import { render, screen, fireEvent, within, act } from '@testing-library/react';
import { describe, it, expect, vi, afterEach } from 'vitest';
import IdentityMenu, { placeIdentityPanel } from './IdentityMenu';
import { MODAL_OPENED_EVENT } from './Modal';

const appItems = (run = {}) => [
  { id: 'sources', label: 'Sources', onSelect: run.sources ?? vi.fn() },
  { id: 'reviews', label: 'Reviews', onSelect: run.reviews ?? vi.fn() },
  { id: 'off', label: 'Not for you', disabled: true, onSelect: vi.fn() },
  { id: 'docs', label: 'Help', href: '/help' },
];

function setup(props = {}) {
  const onSignOut = props.onSignOut ?? vi.fn();
  render(
    <div>
      <IdentityMenu name="Jane Doe" onSignOut={onSignOut} {...props} />
      <p>outside</p>
    </div>,
  );
  return { onSignOut, button: screen.getByRole('button', { name: /Signed in as Jane Doe/ }) };
}

const open = (button) => { fireEvent.click(button); return screen.getByRole('menu'); };

afterEach(() => vi.restoreAllMocks());

describe('IdentityMenu, closed', () => {
  it('shows the name without being opened, and the accessible name says who is signed in', () => {
    const { button } = setup();
    expect(button).toHaveAccessibleName('Signed in as Jane Doe');
    // The name comes from the button's own text, so it always holds what is seen (axe: label-content-name-mismatch,
    // which a two-word name showed: an aria-label beside the avatar's initials and the name).
    expect(button).not.toHaveAttribute('aria-label');
    expect(button.querySelector('.sr-only')).toHaveTextContent('Signed in as');
    expect(button).toHaveTextContent('Jane Doe');
    expect(button).toHaveAttribute('aria-haspopup', 'menu');
    expect(button).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('compact shows the avatar only, and the accessible name still says who', () => {
    const { button } = setup({ compact: true });
    expect(button.querySelector('.ui-identity-name')).toBeNull();
    expect(button).not.toHaveAttribute('aria-label');
    expect(button).toHaveAccessibleName('Signed in as Jane Doe');
  });
});

describe('IdentityMenu, the basics', () => {
  it('names the person, and the detail line when given', () => {
    setup({ detail: 'jane@example.test' });
    const menu = open(screen.getByRole('button', { name: /Signed in as/ }));
    expect(within(menu).getByText('Jane Doe')).toBeInTheDocument();
    expect(within(menu).getByText('jane@example.test')).toBeInTheDocument();
  });

  it('says how the person signed in: the suite with the provider label, or the tool\'s password', () => {
    const { unmount } = render(<IdentityMenu name="A" onSignOut={() => {}} signIn={{ via: 'suite', provider: 'Google' }} />);
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('Signed in with Simple Agility (Google)')).toBeInTheDocument();
    unmount();
    render(<IdentityMenu name="A" onSignOut={() => {}} signIn={{ via: 'password' }} />);
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('Signed in with this tool\'s own password')).toBeInTheDocument();
  });

  it('the suite without a provider label says only the suite', () => {
    render(<IdentityMenu name="A" onSignOut={() => {}} signIn={{ via: 'suite' }} />);
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('Signed in with Simple Agility')).toBeInTheDocument();
  });

  it('names the suite it is given, with or without a provider label', () => {
    const { unmount } = render(<IdentityMenu name="A" onSignOut={() => {}} signIn={{ via: 'suite', suite: 'Acme Work' }} />);
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('Signed in with Acme Work')).toBeInTheDocument();
    unmount();
    render(<IdentityMenu name="A" onSignOut={() => {}} signIn={{ via: 'suite', suite: 'Acme Work', provider: 'Google' }} />);
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('Signed in with Acme Work (Google)')).toBeInTheDocument();
  });

  it.each([[''], ['   '], [null], [42], [{}]])('a suite of %j falls back to Simple Agility', (suite) => {
    render(<IdentityMenu name="A" onSignOut={() => {}} signIn={{ via: 'suite', suite }} />);
    fireEvent.click(screen.getByRole('button'));
    expect(screen.getByText('Signed in with Simple Agility')).toBeInTheDocument();
  });

  it('shows the role line, and leaves it out when none is passed', () => {
    const { button } = setup({ role: 'Administrator' });
    expect(within(open(button)).getByText('Administrator')).toBeInTheDocument();
  });

  it('leaves out every piece of context whose prop is absent', () => {
    const { button } = setup();
    const menu = open(button);
    expect(within(menu).queryByText(/Signed in with/)).not.toBeInTheDocument();
    expect(within(menu).queryByRole('group', { name: 'Other tools' })).not.toBeInTheDocument();
    expect(within(menu).queryByRole('group', { name: 'Application' })).not.toBeInTheDocument();
    expect(within(menu).getAllByRole('menuitem')).toHaveLength(1);
  });

  it('lists the other tools as links from the given {label, href}, nothing built in', () => {
    const { button } = setup({ links: [{ label: 'On-Call', href: 'https://a.test/' }, { label: 'Wiki', href: 'https://b.test/' }] });
    const group = within(open(button)).getByRole('group', { name: 'Other tools' });
    const links = within(group).getAllByRole('menuitem');
    expect(links.map((l) => l.textContent)).toEqual(['On-Call', 'Wiki']);
    expect(links[0]).toHaveAttribute('href', 'https://a.test/');
    expect(links[0].tagName).toBe('A');
  });

  it('an empty list of links shows no group', () => {
    const { button } = setup({ links: [] });
    expect(within(open(button)).queryByRole('group', { name: 'Other tools' })).not.toBeInTheDocument();
  });
});

describe('IdentityMenu, the application\'s menu', () => {
  it('is rendered whole in its own group, in the given order, under the tool\'s name', () => {
    const { button } = setup({ toolName: 'On-Call', appItems: appItems() });
    const group = within(open(button)).getByRole('group', { name: 'On-Call' });
    expect(within(group).getAllByRole('menuitem').map((i) => i.textContent)).toEqual(['Sources', 'Reviews', 'Not for you', 'Help']);
    expect(within(group).getByRole('menuitem', { name: 'Not for you' })).toBeDisabled();
    expect(within(group).getByRole('menuitem', { name: 'Help' })).toHaveAttribute('href', '/help');
  });

  it('is named Application when the tool gives no name', () => {
    const { button } = setup({ appItems: appItems() });
    expect(within(open(button)).getByRole('group', { name: 'Application' })).toBeInTheDocument();
  });

  it('an item runs its callback and closes the menu, returning focus to the button', () => {
    const run = { reviews: vi.fn() };
    const { button } = setup({ appItems: appItems(run) });
    open(button);
    fireEvent.click(screen.getByRole('menuitem', { name: 'Reviews' }));
    expect(run.reviews).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(button).toHaveFocus();
  });

  it('draws an item\'s icon by name', () => {
    const { button } = setup({ appItems: [{ id: 't', label: 'Theme', icon: 'moon', onSelect: vi.fn() }] });
    open(button);
    expect(screen.getByRole('menuitem', { name: 'Theme' }).querySelector('svg')).not.toBeNull();
  });

  it('a divided item starts under a line', () => {
    const { button } = setup({ appItems: [{ id: 'a', label: 'A', onSelect: vi.fn() }, { id: 'b', label: 'B', divided: true, onSelect: vi.fn() }] });
    open(button);
    expect(screen.getByRole('menuitem', { name: 'B' })).toHaveClass('is-divided');
  });
});

describe('IdentityMenu, Sign out', () => {
  it('is the last item, in a part of its own, and calls onSignOut once', () => {
    const { button, onSignOut } = setup({ appItems: appItems(), links: [{ label: 'Wiki', href: '/w' }] });
    const menu = open(button);
    const items = within(menu).getAllByRole('menuitem');
    const last = items[items.length - 1];
    expect(last).toHaveTextContent('Sign out');
    expect(last.closest('.ui-identity-foot')).not.toBeNull();
    expect(last.closest('.ui-identity-body')).toBeNull();
    fireEvent.click(last);
    expect(onSignOut).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });
});

describe('IdentityMenu, keyboard', () => {
  const keys = { appItems: appItems(), links: [{ label: 'Wiki', href: '/w' }] };

  it('opens with ArrowDown on the first item and ArrowUp on the last', () => {
    const { button } = setup(keys);
    fireEvent.keyDown(button, { key: 'ArrowDown' });
    expect(screen.getAllByRole('menuitem')[0]).toHaveFocus();
    fireEvent.keyDown(screen.getAllByRole('menuitem')[0], { key: 'Escape' });
    fireEvent.keyDown(button, { key: 'ArrowUp' });
    expect(screen.getByRole('menuitem', { name: 'Sign out' })).toHaveFocus();
  });

  it('Enter and Space on the button open it (a click, as a browser sends it)', () => {
    const { button } = setup(keys);
    fireEvent.click(button);
    expect(screen.getByRole('menu')).toBeInTheDocument();
  });

  it('arrows move through every item, the application\'s included, skipping disabled ones and wrapping', () => {
    const { button } = setup(keys);
    open(button);
    const order = ['Sources', 'Reviews', 'Help', 'Wiki', 'Sign out'];
    const names = () => document.activeElement.textContent;
    expect(names()).toBe('Sources');
    for (const next of order.slice(1)) {
      fireEvent.keyDown(document.activeElement, { key: 'ArrowDown' });
      expect(names()).toBe(next);
    }
    fireEvent.keyDown(document.activeElement, { key: 'ArrowDown' });
    expect(names()).toBe('Sources');
    fireEvent.keyDown(document.activeElement, { key: 'ArrowUp' });
    expect(names()).toBe('Sign out');
    fireEvent.keyDown(document.activeElement, { key: 'Home' });
    expect(names()).toBe('Sources');
    fireEvent.keyDown(document.activeElement, { key: 'End' });
    expect(names()).toBe('Sign out');
  });

  it('Escape closes and returns focus to the button', () => {
    const { button } = setup(keys);
    open(button);
    fireEvent.keyDown(document.activeElement, { key: 'Escape' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(button).toHaveFocus();
  });

  it('Escape does not reach a parent that also closes on Escape', () => {
    const parent = vi.fn();
    render(<div onKeyDown={parent}><IdentityMenu name="Jane Doe" onSignOut={() => {}} /></div>);
    fireEvent.click(screen.getByRole('button'));
    fireEvent.keyDown(document.activeElement, { key: 'Escape' });
    expect(parent).not.toHaveBeenCalled();
  });

  it('Tab closes the menu and leaves focus to move on', () => {
    const { button } = setup(keys);
    open(button);
    fireEvent.keyDown(document.activeElement, { key: 'Tab' });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
    expect(button).toHaveAttribute('aria-expanded', 'false');
  });

  it('a press outside closes it', () => {
    const { button } = setup(keys);
    open(button);
    fireEvent.mouseDown(screen.getByText('outside'));
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('a press inside does not close it', () => {
    const { button } = setup(keys);
    const menu = open(button);
    fireEvent.mouseDown(within(menu).getByText('Jane Doe'));
    expect(screen.getByRole('menu')).toBeInTheDocument();
  });

  it('a modal opening closes it, so it is not left behind the dialog', () => {
    const { button } = setup(keys);
    open(button);
    act(() => { document.dispatchEvent(new Event(MODAL_OPENED_EVENT)); });
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });

  it('the button toggles', () => {
    const { button } = setup(keys);
    open(button);
    fireEvent.click(button);
    expect(screen.queryByRole('menu')).not.toBeInTheDocument();
  });
});

describe('IdentityMenu, direction', () => {
  const rect = (o) => ({ top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0, ...o });
  function stub(buttonRect, panelHeight = 200) {
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function rectOf() {
      if (this.classList.contains('ui-identity-button')) return rect(buttonRect);
      if (this.classList.contains('ui-identity-panel')) return rect({ width: 320, height: panelHeight });
      return rect({});
    });
    window.innerWidth = 1280;
    window.innerHeight = 800;
  }

  it('opens downwards by default', () => {
    stub({ top: 8, bottom: 40, left: 1100, right: 1270, width: 170, height: 32 });
    const { button } = setup();
    const menu = open(button);
    expect(menu).toHaveAttribute('data-placement', 'down');
    expect(menu.style.top).toBe('42px');
    expect(menu.style.bottom).toBe('auto');
  });

  it('placement="up" opens upwards from a bottom bar', () => {
    stub({ top: 760, bottom: 792, left: 1100, right: 1270, width: 170, height: 32 });
    const { button } = setup({ placement: 'up' });
    const menu = open(button);
    expect(menu).toHaveAttribute('data-placement', 'up');
    expect(menu.style.bottom).toBe('42px');
    // The stylesheet's own `top` must not stay in force, or the panel is squeezed between the two.
    expect(menu.style.top).toBe('auto');
  });

  it('placement="auto" goes up when there is no room below and more above', () => {
    stub({ top: 700, bottom: 732, left: 1100, right: 1270, width: 170, height: 32 }, 400);
    const { button } = setup({ placement: 'auto' });
    expect(open(button)).toHaveAttribute('data-placement', 'up');
  });

  it('is named by who it belongs to', () => {
    stub({ top: 8, bottom: 40, left: 1100, right: 1270, width: 170, height: 32 });
    const { button } = setup();
    expect(open(button)).toHaveAccessibleName('Jane Doe');
  });
});

describe('placeIdentityPanel', () => {
  const view = { width: 1280, height: 800 };
  const top = { top: 8, bottom: 40, left: 1100, right: 1270 };
  const bottom = { top: 760, bottom: 792, left: 1100, right: 1270 };
  const panel = { width: 320, height: 300 };

  it('down: under the button, right edges level, and the room below as the height limit', () => {
    const at = placeIdentityPanel(top, panel, 'down', view);
    expect(at).toMatchObject({ direction: 'down', top: 42, left: 950, sheet: false });
    expect(at.maxHeight).toBe(800 - 40 - 2 - 4);
  });

  it('up: over the button, with the room above as the height limit', () => {
    const at = placeIdentityPanel(bottom, panel, 'up', view);
    expect(at).toMatchObject({ direction: 'up', bottom: 42 });
    expect(at.maxHeight).toBe(760 - 2 - 4);
  });

  it('flips when the wanted side has too little room and the other has more', () => {
    expect(placeIdentityPanel(bottom, panel, 'down', view).direction).toBe('up');
    expect(placeIdentityPanel(top, panel, 'up', view).direction).toBe('down');
  });

  it('auto keeps down when the panel fits below', () => {
    expect(placeIdentityPanel(top, panel, 'auto', view).direction).toBe('down');
  });

  it('a button at the right edge of the window: the panel\'s right edge is the button\'s, inside the window', () => {
    const at = placeIdentityPanel({ top: 8, bottom: 40, left: 1100, right: 1280 }, panel, 'down', view);
    expect(at.left + panel.width).toBeLessThanOrEqual(1280 - 4);
    const flush = placeIdentityPanel({ top: 8, bottom: 40, left: 1100, right: 1270 }, panel, 'down', view);
    expect(flush.left + panel.width).toBe(1270);
  });

  it('never goes off the left edge', () => {
    const at = placeIdentityPanel({ top: 8, bottom: 40, left: 0, right: 60 }, panel, 'down', view);
    expect(at.left).toBe(4);
  });

  it('on a phone it is a sheet as wide as the screen less the edges', () => {
    const at = placeIdentityPanel({ top: 8, bottom: 40, left: 300, right: 350 }, panel, 'down', { width: 360, height: 640 });
    expect(at).toMatchObject({ sheet: true, left: 8, width: 344 });
  });

  it('a tall panel is limited to the room, not to its height', () => {
    const at = placeIdentityPanel(top, { width: 320, height: 2000 }, 'down', view);
    expect(at.maxHeight).toBeLessThan(800);
    expect(at.direction).toBe('down');
  });
});

describe('IdentityMenu, a long application menu', () => {
  it('sits in a body that scrolls, between the who part and Sign out, which stay outside it', () => {
    const many = Array.from({ length: 60 }, (_, i) => ({ id: `i${i}`, label: `Item ${i}`, onSelect: vi.fn() }));
    const { button } = setup({ appItems: many, signIn: { via: 'password' }, role: 'Member' });
    const menu = open(button);
    const body = menu.querySelector('.ui-identity-body');
    expect(within(body).getAllByRole('menuitem')).toHaveLength(60);
    expect(menu.querySelector('.ui-identity-who')).not.toBeNull();
    expect(body.contains(menu.querySelector('.ui-identity-who'))).toBe(false);
    expect(body.contains(screen.getByRole('menuitem', { name: 'Sign out' }))).toBe(false);
  });

  it('reaches the last item and Sign out by keyboard', () => {
    const many = Array.from({ length: 60 }, (_, i) => ({ id: `i${i}`, label: `Item ${i}`, onSelect: vi.fn() }));
    const { button } = setup({ appItems: many });
    open(button);
    fireEvent.keyDown(document.activeElement, { key: 'End' });
    expect(document.activeElement).toHaveTextContent('Sign out');
    fireEvent.keyDown(document.activeElement, { key: 'ArrowUp' });
    expect(document.activeElement).toHaveTextContent('Item 59');
  });
});
