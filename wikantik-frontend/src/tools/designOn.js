/**
 * The wiki is drawn with the Simple Agility design system behind one switch (`wikantik.ui.designSystem`). The server
 * writes this mark on <html> of every page it sends, so the look is right from the first paint; it does not change
 * while a page is open. Every rule of the system's style sheet asks for the mark (scripts/toolScope.js).
 */
export const DESIGN_MARK = 'data-design-system';

/** Whether to draw the system's controls in place of the wiki's own. */
export const isDesignOn = () => document.documentElement.hasAttribute(DESIGN_MARK);

/** An inline style of today's look; with the system on its style sheet draws the element instead. */
export const todayStyle = (style) => (isDesignOn() ? undefined : style);

/** The class of an element that holds a page's text; the system's reading.css draws it where the system is on. */
export const proseClass = () => (isDesignOn() ? 'article-prose ui-reading' : 'article-prose');

/** The style that keeps the place of `count` pages in the navigation's tree while they load. */
export const roomForPages = (count) => ({ minHeight: `calc(var(--site-nav-row) * ${Math.max(1, count)})` });
