import { useState, useEffect, useRef, useCallback, useMemo } from 'react';
import { useParams, useNavigate, useLocation } from 'react-router-dom';
import { useNavigationGuard, useGuardedNavigate } from '../navigation/NavigationGuardProvider';
import { isLeaving } from '../navigation/navigationGuard';
import { api } from '../api/client';
import { useQueryClient } from '@tanstack/react-query';
import { afterPageWrite } from '../queries/pages';
import { reconstructContent, stripFrontmatter, frontmatterOffsetLines } from '../utils/frontmatterUtils';
import { collabView } from '../collab/collabView';
import { useScrollSync } from '../hooks/useScrollSync';
import FrontmatterPreview from './FrontmatterPreview';
import FrontmatterEditor from './frontmatter/FrontmatterEditor';
import ValidationSummary from './frontmatter/ValidationSummary';
import MathValidationSummary from './MathValidationSummary';
import { useSaveProblems } from '../hooks/useSaveProblems';
import Tabs from './ui/Tabs';
import remarkGfm from 'remark-gfm';
import remarkMath from 'remark-math';
import rehypeKatex from 'rehype-katex';
import remarkInlineMath from '../utils/remarkInlineMath';
import remarkCallouts from '../utils/remarkCallouts';
import remarkBlockIds, { rehypeBlockIds } from '../utils/remarkBlockIds';
import { remarkAttachments } from '../utils/remarkAttachments';
import { remarkWikiMarkup } from '../utils/remarkWikiMarkup';
import { remarkWikiLinks } from '../utils/remarkWikiLinks';
import { remarkMissingLinks } from '../utils/wikiLinkTargets';
import rehypeSourceLine, { rehypeDisplayMathLines } from '../utils/rehypeSourceLine';
import { rehypeRenderedFences } from '../utils/fences/rehypeRenderedFences';
import { rehypeHighlightCode } from '../utils/codeHighlight';
import { useMissingPages } from '../hooks/useMissingPages';
import { useWikiLinkResolution } from '../hooks/useWikiLinkResolution';
import { useLowlight } from '../hooks/useLowlight';
import { usePreviewSource } from '../hooks/usePreviewSource';
import { WikiEmbedElement } from './WikiEmbed';
import WikiFence from './WikiFence';
import EditorPreviewMarkdown from './editor/EditorPreviewMarkdown';
import { CaretSourceMirror } from './editor/SourceMirror';
import { useEmbedCacheLifecycle } from '../hooks/useEmbedCacheLifecycle';
import { useTagSuggestions } from '../hooks/useTagSuggestions';
import { useLinkCompletion } from '../hooks/useLinkCompletion';
import { useCopyBlockLink } from '../hooks/useCopyBlockLink';
import { useAttachments } from '../hooks/useAttachments';
import { useEditorUploads } from '../hooks/useEditorUploads';
import { useEditorPaste } from '../hooks/useEditorPaste';
import { useEditorHotkeys } from '../hooks/useEditorHotkeys';
import { useInsertForms } from '../hooks/useInsertForms';
import { useEditorDrop } from '../hooks/useEditorDrop';
import { useLinkPreview } from '../hooks/useLinkPreview';
import { useSourceLinkPreview } from '../hooks/useSourceLinkPreview';
import { evictPreview } from '../hooks/usePagePreview';
import { useDraft } from '../hooks/useDraft';
import { useAuth } from '../hooks/useAuth';
import { useToast } from '../hooks/useToast';
import { useDarkMode } from '../hooks/useDarkMode';
import EditorToolbar from './EditorToolbar';
import CodeEditor from './CodeEditor';
import { useEditorWrites } from '../hooks/useEditorWrites';
import EditorRail from './editor/EditorRail';
import EditorStatusBar from './editor/EditorStatusBar';
import UnlinkedMentionsPanel from './editor/UnlinkedMentionsPanel';
import { useMentionLinking } from '../hooks/useMentionLinking';
import { createEditorCursorStore } from '../utils/editorCursorStore';
import { useRailOpen } from '../hooks/useRailOpen';
import { useSidePane } from '../hooks/useSidePane';
import { useEditorMode } from '../hooks/useEditorMode';
import { loadEmbedState } from '../utils/livePreview/embedSource';
import { useRunCommand } from '../commands/useCommands';
import { getCommands, registerCommands } from '../commands/registry';
import { buildEditorCommands } from '../utils/editorCommands';
import { resolveFormatCommand } from '../utils/editorFormatCommands';
import { formatStateAt, EMPTY_FORMAT_STATE } from '../utils/formatState';
import { createSlashSource } from '../utils/slashComplete';
import { createTagSource } from '../utils/tagComplete';
import AttachmentPanel from './AttachmentPanel';
import AccessRuleLocation from './AccessRuleLocation';
import ConfirmDialog from './ui/ConfirmDialog';
import Chip from './ui/Chip';
import LoginForm from './LoginForm';
import { EditorView } from '@codemirror/view';
import { getSyncedVersion, sendableUpdates } from '@codemirror/collab';
import { useCapabilities } from '../hooks/useCapabilities';
import { useCollabSession } from '../collab/useCollabSession';
import { useCollabJoin } from '../collab/useCollabJoin';
import {
  COLLAB_STATUS_LABEL, forEditors, hasLocalWork, publishFailureMessage,
} from '../collab/collabMessages';
import {
  CarriedFieldsBanner, EvictedBanner, RecreateRecoveryBanner, ResyncBanner, UnplacedInsertsBanner,
} from '../collab/RecoveryBanners';
import { OfflineDraftBanner, RestoreOfferBanner } from '../collab/SharedDraftOffers';
import { sessionKeyOf } from '../collab/sessionKey';
import { pageEditHref } from '../utils/pageUrl';
import PresenceBar from '../collab/PresenceBar';
import DraftBanner from '../collab/DraftBanner';
import PublishDialog from '../collab/PublishDialog';
import { usePublishDialog } from '../collab/usePublishDialog';
import { ExternalChangeBanner, ExternalDiffDialog } from '../collab/ExternalChange';
import { useExternalChange } from '../collab/useExternalChange';
import { useMarkupRefresh } from '../collab/useMarkupRefresh';
import { useDraftAnnouncements } from '../collab/useDraftAnnouncements';
import { useLeaveNote } from '../collab/useLeaveNote';
import AccessRuleForm from './editor/AccessRuleForm';
import YouTubeForm from './editor/YouTubeForm';
import LinkCard from './editor/LinkCard';
import { useLinkCard } from '../hooks/useLinkCard';
import TableControls from './editor/TableControls';
import { useTableControls } from '../hooks/useTableControls';
import { useBlockPicker } from '../hooks/useBlockPicker';
import ConflictDialog from './editor/ConflictDialog';
import DraftRestoreBanner from './DraftRestoreBanner';
import ApprovalNotice from './editor/ApprovalNotice';
import { approvalWords } from '../utils/approval';
import { usePageApproval } from '../hooks/usePageApproval';
import { proseClass } from '../tools/designOn';
import KeyboardShortcutsDialog from './KeyboardShortcutsDialog';
import '../styles/article.css';
import '../styles/admin.css';

/** What to say when a save's answer shows the text left what was approved or built; else null. */
function textDiffersMessage(approval) {
  return approvalWords(approval)?.afterSave?.(approval.version) ?? null;
}

/**
 * The page editor. `collabTransport` (tests only) replaces the collaboration HTTP transport; collaborative mode itself
 * is on when /api/capabilities reports `collab.enabled` and the join succeeds (docs/MultiEdit.MD §8.2).
 */
export default function PageEditor({ collabTransport } = {}) {
  const { name } = useParams();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const location = useLocation();
  const toast = useToast();
  const tagSuggestions = useTagSuggestions();
  // The frontmatter object and the markdown BODY are the two canonical pieces; CodeMirror edits the
  // body only, the structured FrontmatterEditor edits the object. Full text is derived where needed
  // (draft autosave, dirty baseline, frontmatter preview, clipboard).
  const [body, setBody] = useState('');
  const [metadata, setMetadata] = useState({});
  const [loaded, setLoaded] = useState(false);
  const [originalVersion, setOriginalVersion] = useState(null);
  const [changeNote, setChangeNote] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);
  const [isNew, setIsNew] = useState(false);
  const [conflict, setConflict] = useState(null);
  const [markupSyntax, setMarkupSyntax] = useState('markdown');
  const [converting, setConverting] = useState(false);
  const [conversionWarnings, setConversionWarnings] = useState([]);
  const [panelOpen, setPanelOpen] = useState(false);
  const [activeMetaTab, setActiveMetaTab] = useState('frontmatter');
  const editorRef = useRef(null);
  const [cursorStore] = useState(createEditorCursorStore);
  const [railOpen, toggleRail] = useRailOpen();
  const { user } = useAuth();
  // Collaborative mode needs an explicit `collab.enabled: true` (absent = off, unlike the fail-open capabilities). The
  // load waits for /api/capabilities so the mode is known before the first keystroke.
  const { capabilities, loading: capabilitiesLoading } = useCapabilities();
  const collabWanted = !capabilitiesLoading && capabilities?.collab?.enabled === true;
  // Legacy JSPWiki syntax is not Markdown: never live-render it as such (and never persist a mode choice from it).
  const isLegacyWiki = markupSyntax === 'wiki' || markupSyntax === 'likely-wiki';
  const [editorMode, toggleEditorMode] = useEditorMode({
    authenticated: user?.authenticated === true,
    persist: !isLegacyWiki,
  });
  const liveActive = editorMode === 'live' && !isLegacyWiki;
  const dropContainerRef = useRef(null);
  const previewRef = useRef(null);
  const previewArticleRef = useRef(null);
  const clickSyncGuardRef = useRef(false);
  const [dark] = useDarkMode();
  const attachments = useAttachments(name);
  const savingRef = useRef(false);

  const problems = useSaveProblems({ metadata, editorRef, onError: setError });
  const { hasBlockingErrors, clearMathViolations } = problems;

  const login = user?.authenticated ? user.loginPrincipal : null;
  // In collab mode the server holds the draft: the autosave effect below stays off, and an existing offline draft is
  // offered once for import into the shared draft (§8.2).
  const { draft, saveDraft, clearDraft } = useDraft({
    login,
    pageId: name,
    enabled: !!login,
  });
  const [restorePrompt, setRestorePrompt] = useState(false);
  const [restoring, setRestoring] = useState(null);
  // The dirty-check baseline (reconstructed text as loaded from the server).
  // State, not a ref, since it's read during render (isDirty below).
  const [loadedContent, setLoadedContent] = useState(null);

  // Full reconstructed text (frontmatter + body) — derived, used for the draft, the dirty baseline,
  // the frontmatter preview card, and clipboard copy on conflict.
  const fullText = useMemo(() => reconstructContent(metadata, body), [metadata, body]);

  // isDirty: true only once the page has loaded and the reconstructed text differs from baseline.
  const isDirty = loaded && fullText !== loadedContent;

  // ── Collaborative mode (docs/MultiEdit.MD §0 A4/A10/A11/A13, §8.2) ──
  // What a NEW session starts from (A11): a new page's template, a restored version. Null = the page as saved.
  const [collabSeed, setCollabSeed] = useState(null);
  const [loadedFor, setLoadedFor] = useState(null);
  // A page renamed under the session (`page-renamed`): the editor follows the new name on the same session, without
  // reloading the page (the load effect below skips it) and without leaving the session.
  const [collabKeptFor, setCollabKeptFor] = useState(null);
  // Frontmatter is co-edited (A14): blocking errors only disable Publish, and a refused publish stays in collab mode.
  const collab = useCollabSession(name, {
    transport: collabTransport,
    initialText: collabSeed?.name === name ? collabSeed.initialText : undefined,
    initialMeta: collabSeed?.name === name ? collabSeed.initialMeta : undefined,
    enabled: collabWanted && (loadedFor === name || collabKeptFor === name),
  });
  const {
    mode: collabMode, editing: collabEditing, forbidden: collabForbidden, evicted: collabEvicted,
    frozen: collabFrozen, readOnly: collabReadOnly, locked: editorLocked,
  } = collabView(collab.status, collab.extensions, collabWanted);
  // me plus everyone in the live presence map
  const editorCount = 1 + Object.keys(collab.presence ?? {}).length;
  const collabMeta = collabEditing ? collab.meta : null;
  const pageApproval = usePageApproval(name, {
    published: collabMode ? collab.published : null,
    externalChange: collabMode ? collab.externalChange : null,
    basePageVersion: collabMode ? collab.basePageVersion : null,
    loadPage: api.getPage,
  });
  const { record: recordApproval } = pageApproval;
  const renamedTo = collabMode ? collab.renamedTo : null;
  if (renamedTo && renamedTo !== name && collabKeptFor !== renamedTo) {
    setCollabKeptFor(renamedTo);
    pageApproval.moveTo(renamedTo); // the approval moves with the page; nothing is reloaded
  }
  useEffect(() => {
    if (renamedTo && renamedTo !== name) navigate(pageEditHref(renamedTo), { replace: true, state: { collabKeep: true } });
  }, [renamedTo, name, navigate]);
  // Unsynced local edits (sendableUpdates non-empty): the only collab work that leaving would lose.
  const [unsynced, setUnsynced] = useState(false);
  // The editor's synced version: the publish dialog counts the edits that arrived after its summary was taken.
  const [syncedVersion, setSyncedVersion] = useState(null);
  const unsyncedListener = useMemo(() => EditorView.updateListener.of((u) => {
    if (!u.transactions.length) return;
    setUnsynced(sendableUpdates(u.state).length > 0);
    setSyncedVersion(getSyncedVersion(u.state));
  }), []);
  const collabExtensions = useMemo(
    () => (collab.extensions ? [collab.extensions, unsyncedListener] : null),
    [collab.extensions, unsyncedListener],
  );
  // A (re)join: the editor remounts from the joined document; the body and metadata follow the session.
  const {
    restoreOffer, offlineDraftOffer, draftBannerOpen, collabDraft,
    dismissRestoreOffer, dismissOfflineDraftOffer, dismissDraftBanner,
  } = useCollabJoin({
    collab, collabMode, collabSeed, name, login, draft, setBody, setUnsynced, setSyncedVersion,
  });
  // In collab mode the form shows the co-edited metadata; the metadata state follows it (validation, preview, a fallback).
  const metaView = collabMeta ? collabMeta.view() : null;
  if (metaView && metaView !== metadata) setMetadata(metaView);
  const [confirmDiscard, setConfirmDiscard] = useState(false);
  const [confirmOfflineDiscard, setConfirmOfflineDiscard] = useState(false);
  const [confirmConvert, setConfirmConvert] = useState(false);
  const publishDialog = usePublishDialog({ collab, syncedVersion, metaSeq: collabMeta?.seq, onError: setError });
  // Recreate with local work the publish cannot carry: { unsyncedText, metaEdits, asking }
  const [recreateCheck, setRecreateCheck] = useState(null);
  const [loginOpen, setLoginOpen] = useState(false);
  const external = useExternalChange(name, collabMode ? collab.externalChange : null);

  // Draft notices. Toasts are about someone else's action (my own has its own feedback); the page state a
  // publish changed (its version, its markup syntax) follows every publish, my own other tab's included.
  const selfName = collab.self?.displayName ?? null;
  const published = collabMode ? collab.published : null;
  const notice = collabMode ? collab.notice : null;
  const [seenPublished, setSeenPublished] = useState(null);
  if (published !== seenPublished) {
    setSeenPublished(published);
    // the page has a newer version now: a later single-author save must expect it
    if (published?.pageVersion != null) setOriginalVersion(published.pageVersion);
  }
  const { refreshMarkup, markupStale, convertPending, setConvertPending } = useMarkupRefresh(name, setMarkupSyntax);
  // the publish may have changed the page's markup syntax (Convert and publish), from any tab
  useDraftAnnouncements({ published, notice, selfName, onPublished: refreshMarkup });
  // E25: the server reported the draft over the page size limit; the warning follows the local document's size
  const oversizeLimit = collabMode ? collab.oversizeLimit : null;
  const bodyBytes = useMemo(() => (oversizeLimit != null ? new TextEncoder().encode(body).length : 0), [body, oversizeLimit]);
  const oversize = collabEditing && oversizeLimit != null && bodyBytes > oversizeLimit;
  // The body as of the last render, for the stable callbacks below (written in an effect further down).
  const bodyRef = useRef(body);
  const collabWriteBlocked = collabMode && !(collabEditing && !collabReadOnly);
  const {
    editorEdits, fallbackSetBody, replaceBody, renameLinks, applyPendingWrites, onEditorReady,
    unplaced: unplacedInserts, dismissUnplaced,
  } = useEditorWrites({
    editorRef, bodyRef, setBody, collabMode, blocked: collabWriteBlocked, frozen: collabMode && collab.status === 'frozen',
  });

  const guardActive = collabMode
    ? (collabEditing && (unsynced || !!collabMeta?.pending)) || !!collab.resync?.unsyncedText || unplacedInserts.length > 0
    : isDirty || (collabWanted && !!collab.resync?.unsyncedText);
  useNavigationGuard(guardActive);
  const guardedNavigate = useGuardedNavigate();

  // Work of mine in the shared draft: leaving is noted, but not for the navigation that follows a rename of the page.
  const draftHasMine = !!collabDraft?.unpublished
    && (!selfName || !collabDraft.contributors?.length || collabDraft.contributors.includes(selfName));
  const markPublished = useLeaveNote(name, collabEditing && (collab.status === 'live' || collab.status === 'reconnecting')
    && draftHasMine && !guardActive && !(renamedTo && renamedTo !== name));

  // Keep the body in a ref so the stable scroll-sync / format callbacks read current text.
  // Written in an effect (runs after every render) rather than during render,
  // since refs may not be written synchronously in the render body.
  useEffect(() => {
    bodyRef.current = body;
  });
  // The metadata the body is saved behind: the server's draft reading of the body needs it (a body behind frontmatter
  // reads a leading `---` pair as content; without any, the body is the whole page, as a save without metadata stores it).
  const metadataRef = useRef(metadata);
  useEffect(() => {
    metadataRef.current = metadata;
  });
  // The page last loaded and its text as loaded, for the load effect's "has the user edited since" check.
  const loadedForRef = useRef(null);
  const loadedContentRef = useRef(null);
  useEffect(() => {
    loadedForRef.current = loadedFor;
    loadedContentRef.current = loadedContent;
  });

  // Wraps setBody to also clear stale math violations so they don't persist after the user edits.
  const handleBodyChange = useCallback((newBody) => {
    setBody(newBody);
    clearMathViolations();
  }, [clearMathViolations]);

  const { syncPreview, syncEditor, resetScrollMap, prepareClickJump } = useScrollSync({
    editorRef, previewRef, previewArticleRef, bodyRef, clickSyncGuardRef,
  });

  const [formatState, setFormatState] = useState(EMPTY_FORMAT_STATE);
  // Rich mode's row and column controls for the table the caret is in, and the table commands of the palette.
  const tableControls = useTableControls({ editorRef, readOnly: editorLocked });
  const { onViewChange: trackTable } = tableControls;
  // The palette's way to a code block's language picker or a callout's type picker (no key can reach them otherwise).
  const { onViewChange: trackBlockPicker } = useBlockPicker({ editorRef, readOnly: editorLocked });
  // null until the editor's first report, which is where the caret starts, not a move of it.
  const lastCaretRef = useRef(null);
  const handleViewChange = useCallback(() => {
    const editor = editorRef.current;
    const vp = editor?.getViewport?.();
    const cursor = editor?.getCursor?.();
    cursorStore.set({ ...(cursor || {}), ...(vp ? { topLine: vp.topLine } : {}) });
    const caretAt = cursor ? `${cursor.line}:${cursor.col}` : '';
    const caretMoved = lastCaretRef.current !== null && caretAt !== lastCaretRef.current;
    lastCaretRef.current = caretAt;
    // The toolbar's lit buttons: kept by identity while the caret stays in the same formatting, so typing and
    // scrolling do not re-render the toolbar.
    const view = editor?.getView?.();
    if (view) {
      const next = formatStateAt(view.state);
      setFormatState((prev) => (Object.keys(next).every((key) => prev[key] === next[key]) ? prev : next));
    }
    trackTable();
    trackBlockPicker();
    syncPreview({ caretMoved });
    // Writes the editor refused while it was read-only are offered again with whatever it reports next.
    applyPendingWrites();
  }, [cursorStore, syncPreview, trackTable, trackBlockPicker, applyPendingWrites]);
  const jumpToHeading = useCallback((line) => editorRef.current?.jumpToLineAligned?.(line, 0), []);

  const mentionPanel = useMentionLinking({
    page: name, body, enabled: railOpen && loaded, editorRef, bodyRef, fallbackSetBody,
  });

  const handlePreviewClick = useCallback((e) => {
    const el = e.target.closest?.('[data-line]');
    if (!el) return;
    const bodyLine = parseInt(el.getAttribute('data-line'), 10);
    if (Number.isNaN(bodyLine)) return;
    const sourceLine = bodyLine + frontmatterOffsetLines(bodyRef.current);
    const scrollerRect = editorRef.current?.getScrollerRect?.();
    const previewRect = previewRef.current?.getBoundingClientRect?.() ?? null;
    const scrollerTop = scrollerRect ? scrollerRect.top : previewRect ? previewRect.top : 0;
    const offset = el.getBoundingClientRect().top - scrollerTop;
    prepareClickJump(offset);
    clickSyncGuardRef.current = true;
    editorRef.current?.jumpToLineAligned?.(sourceLine, offset);
    setTimeout(() => {
      clickSyncGuardRef.current = false;
    }, 300);
  }, [prepareClickJump]);

  const linkCompletion = useLinkCompletion({ name, attachments: attachments.list, editorRef, bodyRef, metadataRef });

  // Search-backed option source for the `related` field's page picker.
  const pageSearch = useCallback((q) =>
    Promise.resolve()
      .then(() => (api.search ? api.search(q) : { results: [] }))
      .then((r) => (r.results || []).map((x) => x.name)), []);

  // Here, not in useEditorWrites: applying makes the editor report view changes, whose handler reads bodyRef (the scroll
  // sync), so it runs after the effect above that keeps that ref current.
  useEffect(() => {
    if (!collabWriteBlocked) applyPendingWrites();
  }, [collabWriteBlocked, applyPendingWrites]);

  const handleInsert = useCallback((text, pos) => {
    if (editorEdits.insertText(pos, text)) return;
    fallbackSetBody(prev => prev.slice(0, pos) + text + prev.slice(pos));
  }, [editorEdits, fallbackSetBody]);

  const getDropOffset = useCallback(() => {
    return editorRef.current ? editorRef.current.getSelection().selStart : 0;
  }, []);

  useEditorDrop(dropContainerRef, handleInsert, getDropOffset);

  // The editor holds the body only, so the preview renders it directly (no frontmatter to strip).
  const previewContent = useMemo(() => stripFrontmatter(body), [body]);
  const missingPages = useMissingPages(previewContent);
  const wikiLinkResolution = useWikiLinkResolution(previewContent);
  const previewComponents = useMemo(() => ({ 'wiki-embed': WikiEmbedElement, 'wiki-fence': WikiFence }), []);
  const lowlight = useLowlight(/(^|\n)(```|~~~)/.test(previewContent));
  const [previewSource, previewCost] = usePreviewSource(previewContent, name);
  // The preview and the source mirror show the body without its frontmatter; the caret's line is counted with it.
  const mirrorLineOffset = useMemo(() => frontmatterOffsetLines(body), [body]);

  const handleRename = useCallback(async (oldName, newName) => {
    const result = await attachments.renameAttachment(oldName, newName);
    renameLinks(oldName, newName);
    return result;
  }, [attachments, renameLinks]);

  // Captured once per page: the route state is cleared after it is applied, so Back / reload to
  // /edit/P does not re-apply the restore (and clearing it must not re-trigger the load effect).
  const [restoreFor, setRestoreFor] = useState({ name, version: location.state?.restoreVersion });
  let restoreVersion = restoreFor.version;
  if (restoreFor.name !== name) {
    restoreVersion = location.state?.restoreVersion;
    setRestoreFor({ name, version: restoreVersion });
  }
  const pathname = location.pathname;

  // (only for the rename this editor followed: history state outlives a reload, the component state does not)
  const collabKeep = location.state?.collabKeep === true && collabKeptFor === name;
  useEffect(() => {
    if (capabilitiesLoading) return;
    // the page was renamed under the live session: same editor, same session, nothing to reload
    if (collabKeep) return;
    // A run's answers apply only while it is the latest run: /edit/A -> /edit/B reuses this component, and the
    // effect also re-runs when the draft or capabilities change, so an older request may answer last.
    let cancelled = false;
    // A re-run for a page already on screen must not overwrite what the user has typed since it loaded.
    const userHasEdited = () => {
      if (loadedForRef.current !== name) return false;
      const live = editorRef.current?.getText?.() ?? bodyRef.current;
      return reconstructContent(metadataRef.current, live) !== loadedContentRef.current;
    };
    api.getPage(name).then(async (page) => {
      if (cancelled || userHasEdited()) return;
      const meta = page.metadata || {};
      const pageBody = page.content || '';
      const full = reconstructContent(meta, pageBody);
      setLoadedContent(full); // dirty baseline = current server content
      setOriginalVersion(page.version); // expectedVersion stays the CURRENT version
      recordApproval(page.approval, page.version);
      setMarkupSyntax(page.markupSyntax || 'markdown');
      setIsNew(false);
      if (restoreVersion) {
        try {
          const old = await api.getPage(name, { version: restoreVersion });
          if (cancelled || userHasEdited()) return;
          setMetadata(old.metadata || {});
          // Load-time setBody calls (here, below and the 404 bootstrap) may bypass the editor: on first load they run
          // before it mounts (`loaded` is false), and on a switch to another page the user has already left this one
          // (a dirty editor must pass the navigation guard first), so no keystrokes are in flight for them to race.
          setBody(old.content || '');
          setChangeNote(`Restored version ${restoreVersion}`);
          setRestoring({ from: restoreVersion, current: page.version });
          setCollabSeed({ name, initialText: old.content || '', initialMeta: old.metadata || {}, restoreFrom: restoreVersion });
          navigate(pathname, { replace: true, state: {} });
          return;
        } catch (err) {
          console.warn('[editor] could not load version for restore', restoreVersion, err?.message || err);
          setError(`Could not load version ${restoreVersion}: ${err?.message || 'request failed'}`);
        }
      }
      setMetadata(meta);
      setBody(pageBody);
      setCollabSeed(null);
      if (!collabWanted && draft && draft.content && draft.content !== full) {
        setRestorePrompt(true);
      }
    }).catch(err => {
      if (cancelled || userHasEdited()) return;
      if (err.status === 404) {
        const initialBody = location.state?.initialContent || `# ${name}\n\nWrite your content here.`;
        const initialMeta = location.state?.initialMetadata || {};
        setBody(initialBody);
        setMetadata(initialMeta);
        const full = reconstructContent(initialMeta, initialBody);
        setLoadedContent(full);
        setCollabSeed({ name, initialText: initialBody, initialMeta });
        if (!collabWanted && draft && draft.content && draft.content !== full) {
          setRestorePrompt(true);
        }
        setIsNew(true);
        recordApproval(undefined);
      } else {
        setError(err.message);
      }
    }).finally(() => {
      if (cancelled) return;
      setLoaded(true);
      setLoadedFor(name);
    });
    return () => { cancelled = true; };
  }, [name, draft, restoreVersion, pathname, navigate, location.state?.initialContent, location.state?.initialMetadata, capabilitiesLoading, collabWanted, collabKeep, recordApproval]);

  // Debounced autosave — fires 800 ms after the user stops typing.
  useEffect(() => {
    if (!login || collabWanted) return;
    if (loadedContent === null) return;
    // fullText/loadedContent belong to the page last loaded; until the page now named has loaded, they must
    // not be applied to its draft (its saveDraft/clearDraft already follow the new name).
    if (loadedFor !== name) return;
    const id = setTimeout(() => {
      if (fullText === loadedContent) {
        clearDraft();
      } else {
        saveDraft({ content: fullText, title: name });
      }
    }, 800);
    return () => clearTimeout(id);
  }, [fullText, name, login, saveDraft, clearDraft, loadedContent, loadedFor, collabWanted]);

  useEffect(() => {
    document.title = `${isNew ? 'Create' : 'Edit'} ${name} - Wikantik`;
  }, [name, isNew]);

  useEffect(() => {
    const handler = (e) => {
      if (isLeaving()) return; // the user already confirmed Leave in the guard dialog
      e.preventDefault();
      e.returnValue = '';
    };
    if (guardActive) {
      window.addEventListener('beforeunload', handler);
      return () => window.removeEventListener('beforeunload', handler);
    }
  }, [guardActive]);

  // Rich mode's card for a link, wikilink, embed or image; its page field asks what the `[[` completion asks.
  const linkCard = useLinkCard({ editorRef, live: liveActive, suggestPages: linkCompletion.searchPages });
  const { runLinkCommand } = linkCard;
  const flushLinkCardRef = useRef(null);
  useEffect(() => { flushLinkCardRef.current = linkCard.flush; });

  // `arg` carries what a command's form collected (the access rule's permission and names).
  const applyFormat = useCallback((command, arg) => {
    const editor = editorRef.current;
    if (!editor) return;
    // A read-only document (a frozen shared draft, no edit permission) is never written to: not from the toolbar,
    // the palette, the slash menu or a shortcut. (The view itself would take the change: dispatch does not check.)
    if (editor.getView?.()?.state?.readOnly) return;
    if (command === 'link' && runLinkCommand()) return; // Rich: the card, or `[[` with the page completion

    const { selStart, selEnd } = editor.getSelection();
    const state = {
      // Live editor text: bodyRef lags a render behind edits made just before this runs (slash apply).
      text: editor.getText?.() ?? bodyRef.current,
      selStart,
      selEnd,
    };

    const run = resolveFormatCommand(command);
    if (!run) return;
    const next = run(state, { liveActive, arg });

    // Insertions that are far apart (a footnote's marker and its definition) go as the exact changes they are, in one
    // transaction: applyEdit would replace everything between them, text a collaborator may be typing in.
    if (next.changes && editor.applyChanges?.(next.changes)) {
      editor.setSelection(next.selStart, next.selEnd);
      return;
    }
    // Through the view as one transaction: setBody would be deferred by react-codemirror's typing latch.
    if (editor.applyEdit?.(next.text, next.selStart, next.selEnd)) return;
    fallbackSetBody(next.text);
    requestAnimationFrame(() => {
      editorRef.current?.setSelection(next.selStart, next.selEnd);
    });
  }, [fallbackSetBody, liveActive, runLinkCommand]);

  // The save of the latest render (written in an effect further down), for the callers that outlive a render.
  const latestSaveRef = useRef(null);
  useEditorHotkeys({ editorRef, savingRef, latestSaveRef, flushLinkCardRef, toggleEditorMode });

  // The side pane: hidden, the rendered preview, or the page's Markdown source (read-only; a learning aid offered in
  // Rich mode only, never a way to change the editing mode). Whether it is shown is remembered per browser.
  const [paneState, choosePane, togglePreview] = useSidePane();
  const showPreviewPane = useCallback(() => choosePane('preview'), [choosePane]);
  const showSourcePane = useCallback(() => choosePane('source'), [choosePane]);
  // Outside Rich a Source choice is kept but shown as the preview, until Rich is back.
  const shownPane = paneState.pane === 'source' && !liveActive ? 'preview' : paneState.pane;
  const previewShown = shownPane === 'preview';
  // A re-rendered or re-opened preview has moved its blocks: measure them again and sync, so the caret's place stays
  // level with the caret while typing (and the caret's mark is not left on a reused node showing another block).
  // A hidden preview lets go of its measured blocks, which would hold its unmounted elements.
  useEffect(() => {
    resetScrollMap(previewShown);
    if (previewShown) syncPreview({ force: true });
  }, [previewSource, previewShown, syncPreview, resetScrollMap]);
  // Re-fetch embeds whenever the preview is re-opened so edits to embedded pages show up.
  useEmbedCacheLifecycle(previewShown);

  const { card: previewCard } = useLinkPreview(previewArticleRef, previewShown);

  const { onLinkHover, card: sourceCard } = useSourceLinkPreview();

  const imageInputRef = useRef(null);
  const runCommand = useRunCommand();
  // A toolbar choice ends with the caret back in the text: a menu item holds the focus when it is chosen, and a
  // command that opens a dialog or the file picker would otherwise leave it nowhere. The mode toggle keeps its focus.
  const runToolbarCommand = useCallback((id) => {
    if (id !== 'toggle-live-preview') editorRef.current?.focus?.();
    return runCommand(id);
  }, [runCommand]);
  const saveNow = useCallback(() => { if (!savingRef.current) latestSaveRef.current?.(); }, []);
  const pickImage = useCallback(() => imageInputRef.current?.click(), []);
  const { pickAccessRule, pickVideo, accessRuleForm, videoForm } = useInsertForms({ editorRef, applyFormat });
  const [shortcutsOpen, setShortcutsOpen] = useState(false);
  const showShortcuts = useCallback(() => setShortcutsOpen(true), []);
  const findInEditor = useCallback(() => editorRef.current?.openSearch?.(false), []);
  const replaceInEditor = useCallback(() => editorRef.current?.openSearch?.(true), []);
  const foldAll = useCallback(() => editorRef.current?.foldAll?.(), []);
  const unfoldAll = useCallback(() => editorRef.current?.unfoldAll?.(), []);
  const { pastePlain, onPasteConverted } = useEditorPaste(editorRef);
  const copyBlockLink = useCopyBlockLink({ name, editorRef, metadataRef });
  // Built inside the effect (not during render): several actions read refs, which render must not touch.
  useEffect(() => registerCommands(buildEditorCommands({
    format: applyFormat, save: saveNow, pickImage, togglePreview, toggleRail, foldAll, unfoldAll, toggleLivePreview: toggleEditorMode,
    pastePlain, copyBlockLink, pickAccessRule, pickVideo, showSourcePane,
    find: findInEditor, replace: replaceInEditor, showShortcuts,
  })), [applyFormat, saveNow, pickImage, togglePreview, toggleRail, foldAll, unfoldAll, toggleEditorMode, pastePlain, copyBlockLink, pickAccessRule, pickVideo, showSourcePane, findInEditor, replaceInEditor, showShortcuts]);
  // Memoised on content: the attachments hook may hand back a fresh array each render.
  const attachmentNamesKey = (attachments.list || []).map((a) => a.fileName).join('\n');
  const livePreviewContext = useMemo(() => ({
    pageName: name,
    attachments: attachmentNamesKey ? attachmentNamesKey.split('\n') : [],
    loadEmbed: loadEmbedState,
  }), [name, attachmentNamesKey]);
  // The preview's plugin stack, stable across renders that do not change its inputs (EditorPreviewMarkdown is
  // memoized on these): only fileName of an attachment is read by the preview plugins.
  const previewAttachments = useMemo(
    () => (attachmentNamesKey ? attachmentNamesKey.split('\n').map((fileName) => ({ fileName })) : []),
    [attachmentNamesKey],
  );
  const previewRemarkPlugins = useMemo(() => [
    [remarkGfm, { singleTilde: false }],
    [remarkMath, { singleDollarTextMath: false }],
    remarkInlineMath,
    remarkCallouts,
    remarkBlockIds,
    remarkWikiMarkup,
    [remarkWikiLinks, { resolved: wikiLinkResolution, attachments: previewAttachments, pageName: name }],
    [remarkMissingLinks, { missing: missingPages }],
    [remarkAttachments, { attachments: previewAttachments, pageName: name }],
  ], [wikiLinkResolution, previewAttachments, name, missingPages]);
  const previewRehypePlugins = useMemo(
    () => [rehypeBlockIds, rehypeDisplayMathLines, rehypeKatex, rehypeRenderedFences, [rehypeHighlightCode, { lowlight }], rehypeSourceLine],
    [lowlight],
  );
  const slashSource = useMemo(() => createSlashSource(getCommands, (id) => runCommand(id)), [runCommand]);
  // Inline #tag completion over the tag distribution (most used first); CodeEditor reads the source through a ref.
  const tagSource = useMemo(() => createTagSource(() => tagSuggestions), [tagSuggestions]);

  const handleBold = useCallback(() => applyFormat('bold'), [applyFormat]);
  const handleItalic = useCallback(() => applyFormat('italic'), [applyFormat]);
  const handleLink = useCallback(() => applyFormat('link'), [applyFormat]);

  /** Converts the body to Markdown in place; true once the converted text is in the editor (one transaction, E7). */
  const convertBody = async () => {
    // Convert exactly what the editor shows, and apply the result only if it still shows that: anything typed
    // during the request would otherwise be silently discarded by the replacement.
    const sent = editorRef.current?.getText?.() ?? bodyRef.current;
    setConverting(true);
    setError(null);
    try {
      const result = await api.convertWikiToMarkdown(sent);
      const live = editorRef.current?.getText?.() ?? bodyRef.current;
      if (live !== sent) {
        setError('The page changed while converting — run Convert again.');
        return false;
      }
      if (!replaceBody(result.markdown)) {
        // Nothing was written: the page is still wiki syntax, and must not be marked (or published) as Markdown.
        setError('The page could not be converted: it is read-only right now. Run Convert again once it can be edited.');
        return false;
      }
      setMarkupSyntax('markdown');
      setConversionWarnings(result.warnings || []);
      return true;
    } catch (err) {
      console.warn('[editor] wiki-to-markdown conversion failed', err?.message || err);
      setError('Conversion failed: ' + (err.message || 'Unknown error'));
      return false;
    } finally {
      setConverting(false);
    }
  };
  const handleConvert = () => { convertBody(); };
  // Decision 8: in collab mode the markup syntax travels with a page version, so converting publishes for everyone.
  const convertAndPublish = async () => {
    setConfirmConvert(false);
    if (!(await convertBody())) return;
    // R12: a failed publish does not revert the shared draft (it is Markdown for everyone now): offer the retry instead
    if (!(await publishAsMarkdown())) setConvertPending(true);
  };
  const publishAsMarkdown = () => publishContent({ stay: true, note: 'Converted to Markdown', markup: 'markdown' });

  // The one message after a save or publish: its warnings, and that the text left the approved version (DPA-51).
  const announceSave = (verb, res, warns, mathWarns) => {
    const differs = textDiffersMessage(res?.approval);
    let warned = null;
    if (mathWarns.length) warned = `${mathWarns.length} math warning${mathWarns.length > 1 ? 's' : ''}`;
    else if (warns.length) warned = `${warns.length} advisory warning${warns.length > 1 ? 's' : ''}`;
    if (warned) toast.info(`${verb} with ${warned}${differs ? `. ${differs}` : ''}`);
    else if (differs) toast.info(`${verb}. ${differs}`);
    else toast.success(verb);
  };

  // Collab mode's Save: publish the shared draft once every local edit is on the server (the hook waits for sync).
  // `note` and `markup` override the change note and the markup syntax (Convert and publish).
  const publishContent = async ({ stay = false, recreateConfirmed = false, note, markup } = {}) => {
    // Recreating a deleted page publishes the shared draft as the server holds it: the publish cannot carry this tab's
    // unsynced text or field edits (the frozen draft refuses pushes). Show them to copy and ask first — never drop them.
    if (collabFrozen && !recreateConfirmed) {
      const local = collab.captureLocal();
      if (local.unsyncedText || local.metaEdits.length) {
        setRecreateCheck({ ...local, asking: true });
        return false;
      }
    }
    setSaving(true);
    savingRef.current = true;
    setError(null);
    problems.clearAccessRuleViolations();
    try {
      // always the editor's known syntax: left out, the server would infer it from the file extension (R12).
      // "likely-wiki" is only a heuristic over a page stored as Markdown.
      const syntax = markup ?? (markupSyntax === 'wiki' ? 'wiki' : 'markdown');
      const res = await pageApproval.ownPublish(
        collab.publish(note || changeNote || (isNew ? 'Created page' : 'Updated page'), { markupSyntax: syntax }));
      if (!res.ok) {
        if (res.status === 422) problems.showRefusal(res.body);
        else {
          console.warn('[collab] publish failed', res.status, res.reason, res.message);
          setError(publishFailureMessage(res));
        }
        return false;
      }
      const warns = res.warnings || [];
      const mathWarns = res.mathWarnings || [];
      problems.accept(mathWarns);
      if (syntax === 'markdown') setConvertPending(false);
      evictPreview(name);
      afterPageWrite(queryClient, name);
      recordApproval(res.approval, res.pageVersion ?? originalVersion);
      announceSave('Published', res, warns, mathWarns);
      if (stay) {
        setIsNew(false);
        setOriginalVersion(res.pageVersion ?? originalVersion);
        return true;
      }
      markPublished(); // leaving after publishing: nothing stays behind in the draft to mention
      // Local work the publish did not carry (a recreate of a deleted page) goes through the guard, which asks first.
      // Read live: the guard's own registration follows a render behind the sync that a normal publish waited for.
      if (hasLocalWork(collab.captureLocal())) guardedNavigate(`/wiki/${name}`);
      else navigate(`/wiki/${name}`);
      return true;
    } finally {
      setSaving(false);
      savingRef.current = false;
    }
  };

  // Fetch the server's current version and open the conflict dialog on it.
  const loadConflict = async () => {
    const serverPage = await api.getPage(name);
    // No version means Overwrite could not pin what it overwrites: treat it as a failed fetch.
    if (serverPage?.version == null) throw new Error('the server page carried no version');
    recordApproval(serverPage.approval, serverPage.version);
    setConflict({
      serverMetadata: serverPage.metadata || {},
      serverBody: serverPage.content || '',
      serverVersion: serverPage.version,
      serverAuthor: serverPage.author || null,
      serverModified: serverPage.lastModified || null,
    });
  };

  // The single-author save, used by the Save button and the keyboard shortcut. Sends body + metadata object
  // (replaceMetadata=true for full-object replace); maps a 422 to inline field violations, surfaces
  // 200 warnings as an advisory toast; a 409 opens the conflict dialog.
  // Resolves true on success-with-stay (`{ stay: true }`), false on every failure branch; without `stay`
  // a success navigates to the page view. The Save button passes a click event, which destructures to stay=false.
  const saveContent = async ({ stay = false } = {}) => {
    setSaving(true);
    savingRef.current = true;
    setError(null);
    problems.clearAccessRuleViolations();
    try {
      const res = await api.savePage(name, {
        content: body,
        metadata,
        replaceMetadata: true,
        changeNote: changeNote || (isNew ? 'Created page' : 'Updated page'),
        expectedVersion: isNew ? undefined : originalVersion,
        markupSyntax: markupSyntax === 'markdown' ? 'markdown' : undefined,
      });
      const warns = (res && res.warnings) || [];
      const mathWarns = (res && res.mathWarnings) || [];
      problems.accept(mathWarns);
      clearDraft();
      evictPreview(name);
      afterPageWrite(queryClient, name);
      recordApproval(res?.approval, res?.version ?? originalVersion);
      announceSave('Saved', res, warns, mathWarns);
      if (stay) {
        setIsNew(false);
        setOriginalVersion(res?.version ?? originalVersion);
        setLoadedContent(reconstructContent(metadata, body));
        return true;
      }
      navigate(`/wiki/${name}`);
      return true;
    } catch (err) {
      if (err.status === 409) {
        try {
          await loadConflict();
        } catch (fetchErr) {
          console.warn('[editor] version conflict, and fetching the current server version failed', fetchErr?.message || fetchErr);
          setError('Version conflict, and failed to fetch the current server version.');
        }
      } else if (err.status === 422) {
        problems.showRefusal(err.body);
      } else {
        setError(err.message || 'Save failed');
      }
      return false;
    } finally {
      setSaving(false);
      savingRef.current = false;
    }
  };

  // Any collab state publishes (a join in progress answers "Not connected…"): never the single-author PUT, which would
  // write e.g. the recovery text over the shared draft.
  const commit = collabMode ? publishContent : saveContent;

  // Publish in collab mode goes through the dialog (§8.3, §16 decision 1). Recreating a deleted page keeps its own confirm.
  const confirmPublish = async () => {
    await publishContent();
    publishDialog.close();
  };
  const save = collabMode && !collabFrozen ? () => publishDialog.open('publish') : commit;
  // Written in an effect (runs after every render) rather than during render: the keydown handler calls the latest save.
  useEffect(() => {
    latestSaveRef.current = save;
  });

  const restoreDraft = useCallback(async () => {
    const full = draft?.content || '';
    replaceBody(stripFrontmatter(full));
    const m = full.match(/^---\r?\n([\s\S]*?)\r?\n---/);
    if (m) {
      try {
        const result = await api.validateFrontmatter({ frontmatter: m[1] });
        setMetadata(result?.metadata || {});
      } catch (err) {
        console.warn('[editor] could not parse the draft frontmatter; restoring without metadata', err?.message || err);
        setMetadata({});
      }
    } else {
      setMetadata({});
    }
    setRestorePrompt(false);
  }, [draft, replaceBody]);

  const uploads = useEditorUploads({ attachments, isNew, editorEdits, fallbackSetBody, getDropOffset });

  const handleCancel = () => guardedNavigate(`/wiki/${name}`);

  const discardSharedDraft = async () => {
    setConfirmDiscard(false);
    const res = await collab.discard();
    if (res.ok) {
      toast.success('Shared draft discarded');
      return;
    }
    console.warn('[collab] discard failed', res.status, res.reason, res.message);
    setError(res.reason === 'not-live' ? 'Not connected to the shared draft — try again once it reconnects.' : (res.message || 'Discard failed'));
  };

  // Ruling P10, at click time: the rendered "alone" may lag a participant whose presence already reached the session.
  const restoreOfflineDraft = () => {
    if (Object.keys(collab.presenceNow?.() ?? {}).length > 0) {
      toast.info('Someone else joined the shared draft — copy what you need from your offline draft instead.');
      return;
    }
    replaceBody(offlineDraftOffer.text);
    dropOfflineDraft();
  };
  // Every decision on the offline draft (restore, copy, delete) clears the local copy.
  const dropOfflineDraft = () => {
    clearDraft();
    dismissOfflineDraftOffer();
  };
  const copyOfflineDraft = async () => {
    if (await copyText(offlineDraftOffer.text)) dropOfflineDraft();
  };
  /** Copies `text` to the clipboard; true on success. */
  const copyText = async (text) => {
    try {
      await navigator.clipboard.writeText(text);
      toast.success('Copied');
      return true;
    } catch (err) {
      console.warn('[collab] could not copy the text to the clipboard', err?.message || err);
      toast.error("Couldn't copy — select the text and copy it by hand");
      return false;
    }
  };

  // Overwrite expects the server version the dialog showed; a newer one (a third edit) reopens the dialog on it.
  const handleOverwrite = async () => {
    const shownVersion = conflict.serverVersion;
    setSaving(true);
    setError(null);
    try {
      const res = await api.savePage(name, {
        content: body,
        metadata,
        replaceMetadata: true,
        changeNote: changeNote || 'Updated page (overwrite)',
        expectedVersion: shownVersion,
      });
      recordApproval(res?.approval, res?.version ?? shownVersion);
      const differs = textDiffersMessage(res?.approval);
      if (differs) toast.info(`Saved. ${differs}`);
      setConflict(null);
      clearDraft();
      afterPageWrite(queryClient, name);
      navigate(`/wiki/${name}`);
    } catch (err) {
      if (err.status === 409) {
        try {
          await loadConflict();
        } catch (fetchErr) {
          console.warn('[editor] second version conflict, and fetching the current server version failed', fetchErr?.message || fetchErr);
          setConflict(null);
          setError('Version conflict, and failed to fetch the current server version.');
        }
      } else {
        setConflict(null);
        setError(err.message || 'Save failed');
      }
    } finally {
      setSaving(false);
    }
  };

  const handleDiscard = () => {
    setMetadata(conflict.serverMetadata);
    replaceBody(conflict.serverBody);
    setOriginalVersion(conflict.serverVersion);
    setConflict(null);
  };

  const handleCopyAndLoad = async () => {
    try {
      await navigator.clipboard.writeText(fullText);
    } catch (err) {
      // Clipboard is not available in all contexts; load the server version anyway.
      console.warn('[editor] could not copy the local text to the clipboard', err?.message || err);
    }
    setMetadata(conflict.serverMetadata);
    replaceBody(conflict.serverBody);
    setOriginalVersion(conflict.serverVersion);
    setConflict(null);
  };

  if (!loaded) {
    return (
      <div className="page-enter" data-testid="page-editor" data-page-name={name} data-loading="true">
        <div className="editor-toolbar">
          <div className="editor-toolbar-group">
            <h2 style={{ fontFamily: 'var(--font-display)', fontSize: '1.25rem', fontWeight: 600 }}>
              Loading…
            </h2>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className={`page-enter${panelOpen ? ' editor-with-panel' : ''}`} data-testid="page-editor" data-page-name={name}>
      <div className="editor-toolbar">
        <div className={`editor-toolbar-group${collabMode ? ' editor-toolbar-title-group' : ''}`}>
          <div className="editor-toolbar-title">
            <h2 data-testid="editor-heading" className={collabMode ? 'editor-heading-compact' : undefined}
              title={`${isNew ? 'Create' : 'Edit'}: ${name}`}
              style={{ fontFamily: 'var(--font-display)', fontSize: '1.25rem', fontWeight: 600 }}>
              {isNew ? 'Create' : 'Edit'}: {name}
            </h2>
            {collabMode && (
              <div className="collab-subrow" data-testid="collab-subrow">
            {collabMode && (collabEditing ? (
              <div className="collab-status" data-testid="collab-status" data-status={collab.status}>
                <PresenceBar self={collab.self} presence={collab.presence} status={collab.status} />
              </div>
            ) : (
              <span className="collab-status" data-testid="collab-status" data-status={collab.status} role="status">
                {COLLAB_STATUS_LABEL[collab.status] || collab.status}
              </span>
            ))}
            {collabEditing && collabDraft?.unpublished && (
              <div className="collab-draft-chip" data-testid="collab-draft-chip"><Chip label="Unpublished draft" /></div>
            )}
              </div>
            )}
          </div>
        </div>
        <div className="editor-toolbar-group">
          {!collabMode && (
            <input
              type="text"
              data-testid="editor-change-note"
              placeholder="Change note…"
              value={changeNote}
              onChange={e => setChangeNote(e.target.value)}
              style={{
                padding: 'var(--space-xs) var(--space-sm)',
                border: '1px solid var(--border)',
                borderRadius: 'var(--radius-sm)',
                fontSize: '0.85rem',
                width: '200px',
                background: 'var(--bg)',
              }}
            />
          )}
          <button className="btn btn-ghost" onClick={() => setPanelOpen(p => !p)}
            style={{ fontSize: '1.1rem', padding: 'var(--space-xs) var(--space-sm)' }}
            title="Attachments">
            Attach
          </button>
          <button className="btn btn-ghost" data-testid="editor-preview-toggle" onClick={togglePreview}
            aria-pressed={shownPane !== 'hidden'} title="Show or hide the preview pane">
            Preview
          </button>
          <button className="btn btn-ghost" data-testid="editor-rail-toggle" onClick={toggleRail}
            aria-pressed={railOpen} title="Toggle outline rail">
            Outline
          </button>
          <button className="btn btn-ghost" data-testid="editor-cancel" onClick={handleCancel}>
            Cancel
          </button>
          {collabEditing && !collabEvicted && (
            <button type="button" className="btn btn-ghost" data-testid="collab-discard" disabled={collabReadOnly}
              onClick={() => setConfirmDiscard(true)}>
              Discard draft
            </button>
          )}
          {hasBlockingErrors && !collabForbidden && !collabEvicted && (
            <button type="button" className="btn btn-ghost" data-testid="editor-show-first-problem" onClick={problems.showFirstProblem}>
              Show first problem
            </button>
          )}
          {!collabForbidden && !collabEvicted && (
          <button
            className="btn btn-primary"
            data-testid="editor-save"
            onClick={save}
            disabled={saving || hasBlockingErrors || (collabMode && !(collab.status === 'live' || collab.status === 'reconnecting' || collabFrozen))}
            title={hasBlockingErrors ? 'Fix the highlighted errors before saving' : undefined}
          >
            {collabFrozen
              ? (saving ? 'Recreating…' : 'Recreate page')
              : collabMode ? (saving ? 'Publishing…' : 'Publish') : (saving ? 'Saving…' : 'Save')}
          </button>
          )}
        </div>
      </div>

      <ApprovalNotice approval={pageApproval.approval} pageName={name} currentVersion={pageApproval.version} />

      {isLegacyWiki && (
        <div className="info-banner">
          {collabMode ? (
            // Decision 8: the markup syntax travels with a page version, so converting publishes for all editors.
            <>
              <span>This page uses legacy wiki syntax. Convert it to Markdown and publish it?</span>
              <button className="btn btn-primary btn-sm" onClick={() => setConfirmConvert(true)}
                disabled={converting || saving || !collabEditing || collabReadOnly || collab.status === 'auth-required'}>
                {converting ? 'Converting…' : 'Convert and publish'}
              </button>
            </>
          ) : (
            <>
              <span>This page uses legacy wiki syntax. Convert to Markdown?</span>
              <button className="btn btn-primary btn-sm" onClick={handleConvert} disabled={converting}>
                {converting ? 'Converting…' : 'Convert to Markdown'}
              </button>
            </>
          )}
        </div>
      )}

      {metadata.derived_from && (
        <div className="warning-banner" role="status" data-testid="derived-body-banner">
          This page&apos;s body is machine-generated from an uploaded source (<em>{String(metadata.derived_from)}</em>).
          A reflow will overwrite hand edits — curate in frontmatter and tags instead.
        </div>
      )}

      {conversionWarnings.length > 0 && (
        <div className="warning-banner">
          <strong>Conversion notes:</strong>
          <ul>
            {conversionWarnings.map((w, i) => <li key={i}>{w}</li>)}
          </ul>
        </div>
      )}

      {error && <div className="error-banner" data-testid="editor-error">{error}</div>}

      {collabEditing && draftBannerOpen && (
        <DraftBanner draft={collabDraft} selfName={selfName}
          onPublish={collabReadOnly ? undefined : () => publishDialog.open('publish')}
          onDiscard={collabReadOnly ? undefined : () => setConfirmDiscard(true)}
          onViewChanges={() => publishDialog.open('view')}
          onDismiss={dismissDraftBanner} />
      )}
      {collabEditing && convertPending && (
        <div className="warning-banner" role="alert" data-testid="collab-convert-unpublished">
          <span>Converted for everyone but not published — </span>
          <button type="button" className="btn btn-primary btn-sm" disabled={saving || collabReadOnly}
            onClick={publishAsMarkdown}>Publish as Markdown</button>
        </div>
      )}
      {collabEditing && markupStale && (
        <div className="warning-banner" role="alert" data-testid="collab-markup-stale">
          <span>Couldn&apos;t check this page&apos;s markup syntax after the latest publish, so publishing may mark it wrongly.</span>
          <button type="button" className="btn btn-ghost btn-sm" onClick={refreshMarkup}>Retry</button>
        </div>
      )}
      {oversize && (
        <div className="warning-banner" role="alert" data-testid="collab-oversize">
          This draft is over the page size limit ({bodyBytes.toLocaleString()} of {oversizeLimit.toLocaleString()}); trim it to publish
        </div>
      )}
      <UnplacedInsertsBanner texts={unplacedInserts} onCopy={copyText} onDismiss={dismissUnplaced} />

      <ResyncBanner resync={collab.resync} purged={collab.evictedReason === 'purged'} stopped={collab.status === 'resync'}
        onCopy={copyText} onRestart={() => collab.restart()} onDismiss={collab.dismissResync} />
      {collabEditing && collab.status === 'auth-required' && (
        <div className="warning-banner" role="alert" data-testid="collab-auth-required">
          <span>Your sign-in has expired. Your edits are kept in this tab and are sent once you sign in again.</span>
          <button type="button" className="btn btn-primary btn-sm" onClick={() => setLoginOpen(true)}>Sign in again</button>
        </div>
      )}
      {collabFrozen && (
        <div className="warning-banner" role="alert" data-testid="collab-frozen">
          This page was deleted — copy your text or recreate the page.
        </div>
      )}
      <RecreateRecoveryBanner work={recreateCheck} onCopy={copyText} onDismiss={() => setRecreateCheck(null)} />
      {collabEvicted && (
        <EvictedBanner purged={collab.evictedReason === 'purged'} work={collab.evictedRecovery} onCopy={copyText} />
      )}
      {/* (collabMeta is null unless a joined editor is mounted) */}
      <CarriedFieldsBanner meta={collabMeta} readOnly={collabReadOnly} onCopy={copyText} />
      <ExternalChangeBanner change={external.shown} onViewDiff={external.openDiff} onDismiss={external.dismiss} />
      {collabForbidden && (
        <div className="info-banner" role="status" data-testid="collab-forbidden">
          You don&apos;t have permission to edit this page.
        </div>
      )}
      {collabWanted && collab.status === 'full' && (
        <div className="info-banner" role="status" data-testid="collab-full">
          Too many people are editing this page together — you are editing on your own, and saving merges your changes into theirs.
        </div>
      )}
      {collabEditing && offlineDraftOffer && (
        <OfflineDraftBanner offer={offlineDraftOffer} alone={editorCount <= 1} readOnly={collabReadOnly}
          onRestore={restoreOfflineDraft} onCopy={copyOfflineDraft} onDiscard={() => setConfirmOfflineDiscard(true)} />
      )}
      {collabWanted && collab.status === 'error' && (
        <div className="info-banner" role="status" data-testid="collab-error">
          Editing together is unavailable right now — you are editing on your own.
        </div>
      )}
      {collabEditing && restoreOffer && (
        <RestoreOfferBanner offer={restoreOffer} editorCount={editorCount} readOnly={collabReadOnly}
          onApply={() => { replaceBody(restoreOffer.text); dismissRestoreOffer(); }} onDismiss={dismissRestoreOffer} />
      )}
      {problems.accessRuleViolations.length > 0 && (
        <div className="error-banner" data-testid="editor-access-rule-violations">
          <ul>
            {problems.accessRuleViolations.map((v, i) => (
              <li key={i}><AccessRuleLocation line={v.line} field={v.field} />: {v.message}</li>
            ))}
          </ul>
        </div>
      )}

      {uploads.waiting && (
        <div className="info-banner" role="status" data-testid="upload-needs-save">
          <span>{collabEditing ? 'Publish' : 'Save'} the page once to add attachments.</span>
          <button type="button" className="btn btn-primary btn-sm" disabled={saving || hasBlockingErrors}
            onClick={async () => {
              // R13: this first publish of a NEW page bypasses the publish dialog — accepted: there is no published page
              // to diff against, and the uploads need the page to exist
              if (await commit({ stay: true })) await uploads.startWaiting();
            }}>
            {collabEditing ? 'Publish' : 'Save'} and upload
          </button>
          <button type="button" className="btn-link" onClick={uploads.cancelWaiting}>Cancel</button>
        </div>
      )}

      {restoring && (
        <div className="info-banner" role="status" data-testid="restore-banner">
          Editing a copy of version {restoring.from} — {collabMode ? 'publishing' : 'saving'} creates version {restoring.current + 1}.
        </div>
      )}

      {restorePrompt && (
        <DraftRestoreBanner draft={draft} serverText={loadedContent} onRestore={restoreDraft}
          onDiscard={() => { clearDraft(); setRestorePrompt(false); }} onDismiss={() => setRestorePrompt(false)} />
      )}

      {/* Structured frontmatter tab — shares the edit pane; CodeMirror below is body-only. */}
      <section className="editor-frontmatter">
        <Tabs
          tabs={[
            { id: 'frontmatter', label: 'Frontmatter' },
          ]}
          active={activeMetaTab}
          onChange={setActiveMetaTab}
        >
          {activeMetaTab === 'frontmatter' && (
            <>
              <ValidationSummary violations={problems.fieldViolations} validating={problems.validating}
                onJump={problems.jumpToField} />
              {/* Co-edited in collab mode (A14); not while joining (the join's metadata replaces it) or read-only. */}
              <fieldset disabled={collabMode && (!collabMeta || collabReadOnly)}
                style={{ border: 0, margin: 0, padding: 0, minWidth: 0 }}>
                <FrontmatterEditor
                  metadata={metadata}
                  onChange={setMetadata}
                  onFieldChange={collabMeta ? collabMeta.setField : undefined}
                  onReplace={collabMeta ? collabMeta.change : undefined}
                  onFieldFocus={collabMeta ? collabMeta.focus : undefined}
                  onFieldBlur={collabMeta ? collabMeta.blur : undefined}
                  remoteChanged={collabMeta?.remoteChanged}
                  externalConflicts={collabMeta?.conflicts}
                  violations={problems.fieldViolations}
                  pageSearch={pageSearch}
                  tagSuggestions={tagSuggestions}
                />
              </fieldset>
            </>
          )}
        </Tabs>
      </section>

      <MathValidationSummary violations={problems.mathViolations} onJump={problems.jumpToMath} />

      <EditorToolbar onRun={runToolbarCommand} liveMode={liveActive} liveDisabled={isLegacyWiki} formatState={formatState} />

      <div className={`editor-layout${railOpen ? ' rail-open' : ''}`}>
      <div className={`editor-container${shownPane === 'hidden' ? ' preview-hidden' : ''}`}>
        <div
          ref={dropContainerRef}
          className="editor-pane"
          {...uploads.dragHandlers}
          style={{ position: 'relative' }}
        >
          {uploads.isDragging && (
            <div className="editor-dropzone-hint" aria-hidden="true">
              Drop to upload
            </div>
          )}
          {collabMode && !collabEditing && !collabForbidden ? (
            <div className="editor-textarea collab-joining" data-testid="collab-joining" role="status">
              Joining the shared draft…
            </div>
          ) : (
          <CodeEditor
            key={collabEditing ? `collab-${sessionKeyOf(collab.extensions)}` : 'single'}
            ref={editorRef}
            data-testid="editor-textarea"
            className="editor-textarea"
            value={body}
            collabExtensions={collabEditing ? collabExtensions : undefined}
            collabDoc={collabEditing ? collab.docAtJoin : undefined}
            readOnly={editorLocked}
            onEditorReady={onEditorReady}
            onPasteConverted={onPasteConverted}
            onPasteImages={uploads.handlePasteImages}
            pasteAsMarkdown={!isLegacyWiki}
            onChange={handleBodyChange}
            dark={dark}
            livePreview={liveActive}
            livePreviewContext={livePreviewContext}
            onOpenLinkCard={linkCard.onOpenLinkCard}
            onBold={handleBold}
            onItalic={handleItalic}
            onLink={handleLink}
            linkCompletion={linkCompletion}
            slashSource={slashSource}
            tagSource={tagSource}
            onLinkHover={onLinkHover}
            wikiLinkResolution={wikiLinkResolution}
            onViewChange={handleViewChange}
            onFiles={uploads.handleFiles}
          />
          )}
        </div>
        {shownPane !== 'hidden' && (
        <div className="editor-pane editor-side-pane">
          <div className="editor-pane-header" role="group" aria-label="Side pane" data-testid="editor-pane-header">
            <button type="button" className="editor-pane-option" aria-pressed={previewShown} onClick={showPreviewPane}>
              Preview
            </button>
            <button type="button" className="editor-pane-option" aria-pressed={shownPane === 'source'} onClick={showSourcePane}
              disabled={!liveActive} title={liveActive ? 'The Markdown source of this page (read-only)' : 'Shown in Rich mode'}>
              Source
            </button>
          </div>
          {previewShown ? (
          <div className="editor-preview" ref={previewRef} onScroll={syncEditor}>
            <FrontmatterPreview content={fullText} />
            <article className={proseClass()} ref={previewArticleRef} onClick={handlePreviewClick}>
              <EditorPreviewMarkdown content={previewSource} components={previewComponents} costMeter={previewCost}
                remarkPlugins={previewRemarkPlugins} rehypePlugins={previewRehypePlugins} />
            </article>
            {previewCard}
          </div>
          ) : (
          <CaretSourceMirror text={previewSource} cursorStore={cursorStore} lineOffset={mirrorLineOffset} />
          )}
        </div>
        )}
        {sourceCard}
        {linkCard.cardProps && <LinkCard key={linkCard.cardKey} {...linkCard.cardProps} />}
        {tableControls.controls && <TableControls {...tableControls.controls} />}
        <input
          type="file"
          ref={imageInputRef}
          hidden
          accept="image/*"
          multiple
          aria-label="Insert images"
          data-testid="editor-image-input"
          onChange={(e) => {
            uploads.handleFiles([...e.target.files], editorRef.current?.getSelection().selStart ?? bodyRef.current.length, { pasted: false });
            e.target.value = '';
          }}
        />
      </div>
      <EditorRail body={body} pageName={name} isNew={isNew} cursorStore={cursorStore}
        open={railOpen} onToggle={toggleRail} onJump={jumpToHeading}>
        <UnlinkedMentionsPanel {...mentionPanel} />
      </EditorRail>
      </div>
      <EditorStatusBar body={body} cursorStore={cursorStore} />

      <KeyboardShortcutsDialog isOpen={shortcutsOpen} onClose={() => setShortcutsOpen(false)} />
      <ConflictDialog conflict={conflict} myText={fullText} saving={saving} onClose={() => setConflict(null)}
        onOverwrite={handleOverwrite} onDiscard={handleDiscard} onCopyAndLoad={handleCopyAndLoad} />

      {collabFrozen && recreateCheck?.asking && (
        <ConfirmDialog
          title="Recreate the page without your unsynced edits?"
          message="Your edits shown on the page are not included in the recreated page — copy them first if you need them."
          confirmLabel="Recreate page"
          cancelLabel="Not now"
          onConfirm={() => { setRecreateCheck((c) => (c ? { ...c, asking: false } : c)); publishContent({ recreateConfirmed: true }); }}
          onCancel={() => setRecreateCheck((c) => (c ? { ...c, asking: false } : c))}
        />
      )}
      {confirmOfflineDiscard && (
        <ConfirmDialog
          title="Delete your offline draft?"
          message="Your offline copy of this page is deleted from this browser. The shared draft does not change."
          confirmLabel="Delete offline draft"
          onConfirm={() => { setConfirmOfflineDiscard(false); dropOfflineDraft(); }}
          onCancel={() => setConfirmOfflineDiscard(false)}
        />
      )}
      {confirmConvert && (
        <ConfirmDialog
          title="Convert to Markdown and publish?"
          message={`This converts and publishes the page for ${forEditors(editorCount)}.`}
          confirmLabel="Convert and publish"
          danger={false}
          onConfirm={convertAndPublish}
          onCancel={() => setConfirmConvert(false)}
        />
      )}
      <PublishDialog isOpen={!!publishDialog.dialog} mode={publishDialog.dialog?.mode} summary={publishDialog.dialog?.summary}
        unsynced={publishDialog.dialog?.unsynced} newerEdits={publishDialog.newerEdits} changeNote={changeNote}
        onChangeNote={setChangeNote} onConfirm={confirmPublish} onCancel={publishDialog.close} busy={saving} />
      {confirmDiscard && (
        <ConfirmDialog
          title="Discard the shared draft?"
          message={`Discarding resets the shared draft to the published page for ${forEditors(editorCount)}. Unpublished changes are lost.`}
          confirmLabel="Discard for everyone"
          onConfirm={discardSharedDraft}
          onCancel={() => setConfirmDiscard(false)}
        />
      )}
      <ExternalDiffDialog diff={external.diff} onClose={external.closeDiff} />
      <AccessRuleForm {...accessRuleForm} />
      <YouTubeForm {...videoForm} />
      {loginOpen && <LoginForm onClose={() => { setLoginOpen(false); collab.resume(); }} />}

      <AttachmentPanel
        open={panelOpen}
        onClose={() => setPanelOpen(false)}
        pageName={name}
        attachments={attachments.list}
        onUpload={attachments.uploadAttachment}
        onRename={handleRename}
        onDelete={attachments.deleteAttachment}
        editorContent={body}
      />
    </div>
  );
}
