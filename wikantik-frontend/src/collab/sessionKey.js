/** A stable small number per joined session (its extensions object): the collab editor's remount key (A4). */
const sessionKeys = new WeakMap();
let nextSessionKey = 1;
export function sessionKeyOf(extensions) {
  if (!sessionKeys.has(extensions)) sessionKeys.set(extensions, nextSessionKey++);
  return sessionKeys.get(extensions);
}
