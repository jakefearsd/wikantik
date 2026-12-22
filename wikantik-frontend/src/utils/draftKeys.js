// localStorage keys for unsaved editor drafts: `wikantik.draft.<login>.<pageId>`. The prefix is per login so one
// user's drafts are never offered to another on a shared browser.
const BASE = 'wikantik.draft';

export function draftPrefix(login) {
  return `${BASE}.${login}.`;
}

export function draftKey(login, pageId) {
  return `${draftPrefix(login)}${pageId}`;
}

/** The page id inside `key`, or null when `key` is not one of `login`'s draft keys. */
export function parseDraftKey(login, key) {
  const prefix = draftPrefix(login);
  return key.startsWith(prefix) ? key.slice(prefix.length) : null;
}
