/** `text` with every `{{title}}` and `{{date}}` placeholder replaced (plain-string replacement, no escaping). */
export function fillTemplate(text, { title, date }) {
  return text.replaceAll('{{title}}', title).replaceAll('{{date}}', date);
}

/**
 * Starting metadata and body for a new page. A template's metadata is deep-copied (the template is never mutated);
 * `type` and `date` always override the template's, and a non-blank `cluster` is trimmed and set. Without a
 * template the page is `{ type, status: 'active' }` with a `# {{title}}` heading. `today` is passed in, not read.
 */
export function buildInitialPage({ template, title, type, cluster, today }) {
  const initialMetadata = structuredClone(template?.metadata ?? { type, status: 'active' });
  initialMetadata.type = type;
  initialMetadata.date = today;
  if (cluster && cluster.trim()) initialMetadata.cluster = cluster.trim();
  const initialContent = fillTemplate(template?.body ?? '# {{title}}\n\n', { title, date: today });
  return { initialMetadata, initialContent };
}
