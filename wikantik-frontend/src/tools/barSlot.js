import { useSyncExternalStore } from 'react';
import { useMedia } from '../hooks/useMedia';

/** The place in the top bar for the buttons of the page below it; null while there is no such bar (today's look). */
let slot = null;
const followers = new Set();

/** The ref of that place: the bar (tools/SiteFrame.jsx) gives the element, and null when it goes. */
export function setBarSlot(element) {
  slot = element;
  followers.forEach((changed) => changed());
}

const follow = (changed) => {
  followers.add(changed);
  return () => followers.delete(changed);
};

/** Where an article draws Edit and Rename: the bar's place, or null for the page itself. The bar of a phone has room
 *  for one of them, that of the smallest phones for none (styles/tools/frame.css). */
export function usePageActionPlaces() {
  const bar = useSyncExternalStore(follow, () => slot);
  const phone = useMedia('(max-width: 768px)');
  const smallest = useMedia('(max-width: 359px)');
  return { edit: smallest ? null : bar, rename: phone ? null : bar };
}
