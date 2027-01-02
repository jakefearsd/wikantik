import { isDesignOn } from './designOn';

/** The frame of the design system (tools/SiteFrame.jsx) once it is loaded; App draws today's frame while it is null. */
let frame = null;

export const siteFrame = () => (isDesignOn() ? frame : null);

/**
 * Loads the frame before the first render where the design system is on. The server's text stays visible meanwhile. A
 * frame that cannot be loaded is no reason for an empty page: the wiki then starts with today's.
 */
export async function loadSiteFrame(load = () => import('./SiteFrame')) {
  if (!isDesignOn()) return;
  try {
    frame = await load();
  } catch (err) {
    frame = null;
    console.warn('[frame] the design system\'s frame could not be loaded; today\'s is used', err?.message || err);
  }
}
