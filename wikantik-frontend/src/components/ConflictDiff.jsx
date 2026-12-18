import { useMemo } from 'react';
import { lineDiff } from '../utils/lineDiff';
import { whenText } from '../utils/relativeTime';
import '../styles/diff.css';

/** Above this many characters on either side the dialog does not diff (the LCS table would stall the tab). */
export const MAX_DIFF_CHARS = 200 * 1024;

const kb = (n) => `${Math.max(1, Math.round(n / 1024))} KB`;

/**
 * The editor's text against the server's, for the version-conflict dialog. Server-only lines are removed ("-"),
 * lines only in the editor are added ("+"): what Overwrite would do to the page.
 */
export default function ConflictDiff({ serverText: rawServer, myText: rawMine, label = 'Differences between the server version and your text' }) {
  const serverText = rawServer.replace(/\r\n/g, '\n');
  const myText = rawMine.replace(/\r\n/g, '\n');
  const tooLarge = serverText.length > MAX_DIFF_CHARS || myText.length > MAX_DIFF_CHARS;
  const lines = useMemo(() => (tooLarge ? null : lineDiff(serverText, myText)), [tooLarge, serverText, myText]);
  if (tooLarge) {
    return (
      <p className="field-hint" data-testid="conflict-diff-toolarge" role="note">
        Too large to diff here (server version {kb(serverText.length)}, your text {kb(myText.length)}).
        Use Copy to keep your text, then compare the versions on the history page.
      </p>
    );
  }
  return (
    <pre className="line-diff" data-testid="conflict-diff" role="region" aria-label={label} tabIndex={0}
      style={{ maxHeight: '40vh', overflow: 'auto' }}>
      {lines.map((l, i) => (
        <span key={i} className={`line-diff-${l.type}`}>{l.type === 'add' ? '+ ' : l.type === 'del' ? '- ' : '  '}{l.text}{'\n'}</span>
      ))}
    </pre>
  );
}

/** "Version 7, edited by Ana, Dec 4 10:15" with whatever the page response carried. */
export function serverVersionLine(conflict) {
  const parts = [`Version ${conflict.serverVersion}`];
  if (conflict.serverAuthor) parts.push(`edited by ${conflict.serverAuthor}`);
  const at = whenText(conflict.serverModified);
  if (at) parts.push(at);
  return parts.join(', ');
}
