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
  'commands/useGlobalCommands.js',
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
  'components/BacklinksPanel.jsx',
  'components/ChangeNotesPanel.jsx',
  'components/ChangePasswordPage.jsx',
  'components/ClusterTree.jsx',
  'components/CommentsDrawer.jsx',
  'components/DiffViewer.jsx',
  'components/ExportDialog.jsx',
  'components/frontmatter/FrontmatterEditor.jsx',
  'components/frontmatter/schemaClient.js',
  'components/MentionsPage.jsx',
  'components/MyApiKeys.jsx',
  'components/NewArticleModal.jsx',
  'components/pagegraph/PageGraphView.jsx',
  'components/PageView.jsx',
  'components/QuickOverlay.jsx',
  'components/ResetPasswordPage.jsx',
  'components/SearchResultsPage.jsx',
  'components/Sidebar.jsx',
  'components/SimilarPagesPanel.jsx',
  'components/UserPreferencesPage.jsx',
  'components/work/FlowProjectDora.jsx',
  'components/work/FlowSprints.jsx',
  'components/work/starterQueues.js',
  'components/work/useWorkPaste.js',
  'components/work/WorkActivity.jsx',
  'components/work/WorkAgentForm.jsx',
  'components/work/WorkAgents.jsx',
  'components/work/WorkAttachments.jsx',
  'components/work/WorkBoard.jsx',
  'components/work/WorkChanges.jsx',
  'components/work/WorkDates.jsx',
  'components/work/WorkDeployments.jsx',
  'components/work/WorkDeploymentView.jsx',
  'components/work/WorkEpicView.jsx',
  'components/work/WorkFind.jsx',
  'components/work/WorkFindSection.jsx',
  'components/work/WorkFlow.jsx',
  'components/work/WorkGettingStarted.jsx',
  'components/work/WorkHome.jsx',
  'components/work/WorkInbox.jsx',
  'components/work/WorkItemForm.jsx',
  'components/work/WorkItemView.jsx',
  'components/work/WorkLayout.jsx',
  'components/work/WorkLog.jsx',
  'components/work/WorkNotifyPrefs.jsx',
  'components/work/WorkPolicyNote.jsx',
  'components/work/WorkProductDora.jsx',
  'components/work/WorkProductHook.jsx',
  'components/work/WorkProducts.jsx',
  'components/work/WorkQueues.jsx',
  'components/work/WorkReportedItem.jsx',
  'components/work/WorkSettings.jsx',
  'components/work/WorkShippedIn.jsx',
  'components/work/WorkSprintForm.jsx',
  'components/work/WorkSprintReport.jsx',
  'components/work/WorkSprints.jsx',
  'components/work/WorkSubmit.jsx',
  'components/work/WorkTimeline.jsx',
  'components/work/WorkWatchButton.jsx',
  'components/work/WorkWebhooks.jsx',
  'hooks/useAttachments.js',
  'hooks/useCapabilities.jsx',
  'hooks/useEditorMode.js',
  'hooks/useFrontmatterValidation.js',
  'hooks/useMissingPages.js',
  'hooks/useMyPages.js',
  'hooks/usePagePreview.js',
  'hooks/useTagSuggestions.js',
  'hooks/useUnlinkedMentions.js',
  'hooks/useUnreadMentions.js',
  'hooks/useWikiLinkResolution.js',
  'hooks/useWorkNavVisible.js',
  'hooks/useWorkUnread.js',
];

// vitest runs from the package root (happy-dom's URL cannot resolve import.meta.url)
const SRC = join(process.cwd(), 'src');
// static `from '…'`, side-effect `import '…'` and dynamic `import('…')`, with an optional .js/.jsx suffix
const IMPORT_RE = /(?:from\s+|import\s*\(?\s*)['"][^'"]*\/api\/(?:client|work)(?:\.jsx?)?['"]/;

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
    ["import { w } from '../../api/work';", true],
    ["import '../api/client';", true],
    ["const m = await import('../api/client');", true],
    ["import { x } from '../api/clientUtils';", false],
    ["import { x } from '../api/workflow';", false],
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
