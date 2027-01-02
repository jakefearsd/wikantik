import { createContext, useContext, useLayoutEffect } from 'react';
import { useCapabilities } from '../hooks/useCapabilities';
import { getModalRoot } from '../components/ui/Modal';

/**
 * The tool screens take the Simple Agility design system behind one switch (`wikantik.ui.designSystem`); pages made for
 * reading keep the wiki's own look. An element with this attribute, and all inside it, is a tool screen: the style
 * sheets of the system match nowhere else (scripts/toolScope.js).
 */
export const TOOL_SCOPE = { 'data-tool-scope': '' };

const ToolScopeContext = createContext(false);

/** True inside a tool screen while the switch is on: draw the system's controls. Portals and menus inherit it. */
export function useToolScope() {
  return useContext(ToolScopeContext);
}

/** Whether the screen at `pathname` is drawn with the design system. For now: administration, with the switch on. */
export function useIsToolScreen(pathname) {
  const { capabilities } = useCapabilities();
  return capabilities?.designSystem === true && /^\/admin(?:\/|$)/.test(pathname);
}

/**
 * Tells everything below it whether it is a tool screen, and marks `#modal-root` while it is, so that a dialog opened
 * from a tool screen looks like one and a dialog opened from an article does not. The screen's own frame spreads
 * `TOOL_SCOPE` itself.
 */
export function ToolScopeProvider({ on, children }) {
  useLayoutEffect(() => {
    if (!on) return undefined;
    const root = getModalRoot();
    const [name] = Object.keys(TOOL_SCOPE);
    root.setAttribute(name, '');
    return () => root.removeAttribute(name);
  }, [on]);
  return <ToolScopeContext.Provider value={on}>{children}</ToolScopeContext.Provider>;
}
