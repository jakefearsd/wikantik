import { describe, it, expect } from 'vitest';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative, sep } from 'node:path';

// Components fetch through src/queries/ (TanStack Query hooks); only the files below may import the API
// clients directly. PERMANENT entries stay by design. TEMPORARY entries are files not yet moved (stage
// 3a/3b/3c): each task deletes its files from this list, and a stale entry fails the second test.
const PERMANENT = [
  'components/ImportDialog.jsx', // one-shot upload, not cached data
  'components/PageEditor.jsx', // save/lock/preview writes
  'hooks/useAuth.jsx', // the session probe itself
  'utils/embedCache.js', // module cache outside React
  'utils/fences/serverRenderer.js', // render-pipeline fetch outside React
];

const TEMPORARY = [ // every entry: not yet moved; stage 3a/3b/3c
  'collab/collabTransport.js',
  'components/admin/AddConnectorWizard.jsx',
  'components/admin/AdminApiKeysPage.jsx',
  'components/admin/AdminAuditPage.jsx',
  'components/admin/AdminConnectorsPage.jsx',
  'components/admin/AdminContentPage.jsx',
  'components/admin/AdminDriftPage.jsx',
  'components/admin/AdminPageOwnershipPage.jsx',
  'components/admin/AdminRetrievalQualityPage.jsx',
  'components/admin/AdminSecurityPage.jsx',
  'components/admin/AdminUsersPage.jsx',
  'components/admin/BacklogPanel.jsx',
  'components/admin/ChunkInspectorTab.jsx',
  'components/admin/ConnectorDetailPage.jsx',
  'components/admin/ContentEmbeddingsTab.jsx',
  'components/admin/EmbeddingActivityTab.jsx',
  'components/admin/IndexStatusTab.jsx',
  'components/admin/InsightsPanel.jsx',
  'components/admin/OverviewDashboard.jsx',
  'components/admin/ReaderEngagementPanel.jsx',
  'components/AttachmentPanel.jsx',
  'components/ChangePasswordPage.jsx',
  'components/ExportDialog.jsx',
  'components/frontmatter/FrontmatterEditor.jsx',
  'components/frontmatter/schemaClient.js',
  'components/MyApiKeys.jsx',
  'components/NewArticleModal.jsx',
  'components/ResetPasswordPage.jsx',
];

// vitest runs from the package root (happy-dom's URL cannot resolve import.meta.url)
const SRC = join(process.cwd(), 'src');
// static `from '…'`, side-effect `import '…'` and dynamic `import('…')`, with an optional .js/.jsx suffix
const IMPORT_RE = /(?:from\s+|import\s*\(?\s*)['"][^'"]*\/api\/client(?:\.jsx?)?['"]/;

function walk(dir) {
  return readdirSync(dir).flatMap((name) => {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) return walk(full);
    return /\.(js|jsx)$/.test(name) && !/\.(test|bench)\./.test(name) ? [full] : [];
  });
}

const importers = walk(SRC)
  .filter((f) => IMPORT_RE.test(readFileSync(f, 'utf8')))
  .map((f) => relative(SRC, f).split(sep).join('/'))
  .filter((f) => !f.startsWith('queries/') && !f.startsWith('api/'))
  .sort();

describe('boundary import pattern', () => {
  it.each([
    ["import { api } from '../api/client';", true],
    ['import { api } from "../api/client";', true],
    ["import { apiUrl } from '../api/client.js';", true],
    ["import '../api/client';", true],
    ["const m = await import('../api/client');", true],
    ["import { x } from '../api/clientUtils';", false],
  ])('%s -> %s', (line, expected) => {
    expect(IMPORT_RE.test(line)).toBe(expected);
  });
});

describe('API client boundary', () => {
  it('no file outside src/queries imports the API clients unless allow-listed', () => {
    const allowed = new Set([...PERMANENT, ...TEMPORARY]);
    expect(importers.filter((f) => !allowed.has(f))).toEqual([]);
  });

  it('every allow-list entry still imports an API client', () => {
    const found = new Set(importers);
    expect([...PERMANENT, ...TEMPORARY].filter((f) => !found.has(f))).toEqual([]);
  });
});
