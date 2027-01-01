// The words for each state of a page's `approval` object (DPA-20), in the banner and in the editor. A state without an
// entry (draft, or one this build does not know) says nothing.
//
//   approved              the current text is the approved text of version N
//   built                 the current text was confirmed as built under that approval; it need not be version N's text
//   changed_since_approval  the current text differs from the approved text
//   changed_since_built   the current text matches no text confirmed as built; it may equal version N's text again
//
// `banner` takes "version N on <date>"; the others take N. `compare` labels the link to the diff from version N.

const FRONTMATTER = 'changing the fields above the text (the frontmatter) does not.';

const STATES = {
  approved: {
    banner: (v) => `Approved at ${v}.`,
    notice: (n) => `Version ${n} is approved. Saving a change to the text marks the page as changed until the new text `
      + `is approved; ${FRONTMATTER}`,
  },
  changed_since_approval: {
    changed: true,
    banner: (v) => `Changed since it was approved at ${v}.`,
    notice: (n) => `The text differs from the approved version ${n}.`,
    compare: (n) => `Show changes since version ${n}`,
    afterSave: (n) => `The text now differs from the approved version ${n}.`,
  },
  built: {
    banner: (v) => `Built as approved at ${v}. This text describes what was built.`,
    notice: (n) => `This text is confirmed as built under the approval of version ${n}. Saving a change to the text `
      + `marks the page as changed until the new text is approved or confirmed; ${FRONTMATTER}`,
  },
  changed_since_built: {
    changed: true,
    banner: (v) => `Changed since it was confirmed as built. It was approved at ${v}.`,
    notice: (n) => `The text has changed since it was confirmed as built. The approved version is ${n}.`,
    compare: (n) => `Compare with approved version ${n}`,
    afterSave: () => 'The text has changed since it was confirmed as built.',
  },
};

/** The words for `approval`'s state, or null. */
export function approvalWords(approval) {
  return approval && Object.hasOwn(STATES, approval.state) ? STATES[approval.state] : null;
}

/**
 * The diff from the approved to the current version, or null. The server sends `changed` only while the approved text
 * is still available; without it there is no diff to offer (DPA-22).
 */
export function approvalDiffPath(pageName, approval, currentVersion) {
  if (!approvalWords(approval)?.changed || !Array.isArray(approval.changed)) return null;
  return `/diff/${encodeURIComponent(pageName)}?from=${approval.version}&to=${currentVersion}`;
}

/** `url` when it is an http(s) address, the only kind the work item is linked with; else null. */
export function workItemUrl(url) {
  return /^https?:\/\//i.test(url || '') ? url : null;
}

/**
 * Where the decision on a changed page is made (DPA-52): `{ item, url }`, or null. The server sends `item` and `url`
 * only to a reader who may edit the page, and an unchanged page has nothing to decide.
 */
export function approvalDecision(approval) {
  if (!approvalWords(approval)?.changed || !approval.item) return null;
  const url = workItemUrl(approval.url);
  return url ? { item: approval.item, url } : null;
}
