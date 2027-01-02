import { useState, useCallback, useEffect, useLayoutEffect, useRef, useMemo } from 'react';
import { createPortal } from 'react-dom';
import { useParams, Link, useNavigate, useSearchParams, useLocation } from 'react-router-dom';
import { usePageView, useDeletePage, useRenamePage, useAssignBlockId } from '../queries/pages';
import {
  fetchMentionableUsers, useCommentThreads, useCreateThread, useReplyToThread, useDeleteThread, useResolveThread, useReopenThread,
} from '../queries/comments';
import { useAuth } from '../hooks/useAuth';
import { useLinkPreview } from '../hooks/useLinkPreview';
import { useRecentlyViewed } from '../hooks/useRecentlyViewed';
import { usePageTrail } from '../hooks/usePageTrail';
import { useToast } from '../hooks/useToast';
import { useDocumentTitle } from '../hooks/useDocumentTitle';
import { renderMath } from '../utils/math';
import { renderFences } from '../utils/fences/renderFences';
import { hydrateYouTube, handleYouTubeClick } from '../utils/youtube';
import { addCopyButtons } from '../utils/codeCopy';
import { containWideTables } from '../utils/wideTables';
import { highlightCodeBlocks, hasHighlightableCode } from '../utils/codeHighlight';
import { useLowlight } from '../hooks/useLowlight';
import { addHeadingAnchors } from '../utils/headingAnchors';
import { pinFragmentTarget } from '../utils/fragmentScroll';
import { addBlockLinkButtons, findBlockTarget } from '../utils/blockLinks';
import { isBlockRef } from '../utils/blockIds';
import { safeDecode } from '../utils/safeDecode';
import Icon from './ui/Icon';
import Spinner from './ui/Spinner';
import PageMeta from './PageMeta';
import Breadcrumbs from './Breadcrumbs';
import { PlaceCrumbs } from './ReadingParts';
import { usePageActionPlaces } from '../tools/barSlot';
import { isDesignOn, proseClass, todayStyle } from '../tools/designOn';
import TableOfContents from './TableOfContents';
import { extractHeadings } from '../utils/headings';
import useScrollSpy from '../hooks/useScrollSpy';
import MetadataPanel from './MetadataPanel';
import { HOME_PAGE, HOME_PATH } from '../utils/homePage';
import DerivedProvenanceBanner from './DerivedProvenanceBanner';
import ApprovalBanner from './ApprovalBanner';
import LockedAccessRulesBanner from './LockedAccessRulesBanner';
import SimilarPagesPanel from './SimilarPagesPanel';
import BacklinksPanel from './BacklinksPanel';
import ChangeNotesPanel from './ChangeNotesPanel';
import CommentsDrawer from './CommentsDrawer';
import MentionPicker from './MentionPicker';
import Modal from './ui/Modal';
import ExportDialog from './ExportDialog';
import { useMentionPicker } from '../hooks/useMentionPicker';
import { captureSelection } from '../utils/commentAnchor';
import { anchorThreads, clearHighlights, anchorPendingHighlight, clearPendingHighlight } from '../utils/commentHighlight';
import { tagViewHref } from '../utils/inlineTags';
import { track, setReaderPageContext, primaryCluster, countWords } from '../analytics/umami';
import '../styles/article.css';
import '../styles/admin.css';
import '../styles/fences.css';

/** Inline composer popover for a new comment thread, anchored below `rect` (the selection's viewport rect) and
 *  quoting `quote`. `onSubmit(text, { agentAvailable })` receives the trimmed text; `onCancel()` closes it
 *  (also on Escape). The draft text is local state, which keeps PageView re-renders cheap while typing.
 *  `canMention` enables the @-picker (signed-in readers only). */
function CommentComposer({ rect, quote, onSubmit, onCancel, canMention = false }) {
  const [text, setText] = useState('');
  const [agentAvailable, setAgentAvailable] = useState(true);
  const taRef = useRef(null);
  useEffect(() => { taRef.current?.focus(); }, []);
  const grow = (el) => { el.style.height = 'auto'; el.style.height = el.scrollHeight + 'px'; };
  const submit = () => { if (text.trim()) onSubmit(text.trim(), { agentAvailable }); };
  // Mention picker — fetch candidates on every keystroke that opens an `@<token>`.
  // The hook handles debounce/state; we just wire onChange/onKeyDown into the
  // existing textarea handlers and render the dumb popover next to the composer.
  const picker = useMentionPicker({
    textareaRef: taRef,
    fetchCandidates: async (q) => {
      // The directory is for signed-in users only (the server answers 401 to anonymous callers).
      if (!canMention) return [];
      return fetchMentionableUsers(q);
    },
  });
  const acceptCandidate = (candidate) => {
    const { replacement, selectionStart } = picker.accept(candidate);
    setText(replacement);
    // After React renders, restore caret + auto-grow.
    setTimeout(() => {
      const ta = taRef.current;
      if (!ta) return;
      ta.setSelectionRange(selectionStart, selectionStart);
      grow(ta);
      ta.focus();
    }, 0);
  };
  // Keep the composer on-screen if the selection sits near the right edge.
  const left = Math.max(8, Math.min(rect.left, (window.innerWidth || 1024) - 340));
  return (
    <div
      className="comment-composer"
      style={{ position: 'fixed', top: rect.bottom + 6, left }}
      onKeyDown={(e) => {
        if (e.key === 'Escape') { e.preventDefault(); onCancel(); }
      }}
    >
      <div className="comment-composer-quote">“{quote}”</div>
      <textarea
        ref={taRef}
        className="comment-composer-input"
        placeholder="Add a comment"
        value={text}
        rows={2}
        onChange={(e) => { setText(e.target.value); grow(e.target); picker.onChange(e); }}
        onKeyDown={(e) => {
          // Picker intercepts navigation keys + Enter/Tab while open. On Enter/Tab,
          // commit the highlighted candidate; otherwise just swallow the event.
          if (picker.onKeyDown(e)) {
            if (e.key === 'Enter' || e.key === 'Tab') {
              const sel = picker.candidates[picker.selectedIndex];
              if (sel) acceptCandidate(sel);
            }
            return;
          }
          if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') { e.preventDefault(); submit(); }
        }}
      />
      <label className="comment-composer-agent">
        <input
          type="checkbox"
          checked={agentAvailable}
          onChange={(e) => setAgentAvailable(e.target.checked)}
        />
        {' '}Agents may respond to this comment
      </label>
      <div className="comment-composer-actions">
        <button type="button" className="comment-composer-cancel" onClick={onCancel}>Cancel</button>
        <button
          type="button"
          className="comment-composer-submit"
          disabled={!text.trim()}
          onClick={submit}
        >
          Comment
        </button>
      </div>
      <MentionPicker
        open={picker.open}
        candidates={picker.candidates}
        selectedIndex={picker.selectedIndex}
        onSelect={acceptCandidate}
        anchorPos={picker.anchorPos}
      />
    </div>
  );
}

const BLOCK_FLASH_MS = 2000;
// Hrefs in rendered page HTML that the SPA router handles (everything else is left to the browser).
const INTERNAL_LINK_PREFIXES = ['/wiki/', '/edit/', '/diff/', '/search'];
const NO_THREADS = [];
const NO_MENTIONS = {};

/**
 * The reader route (`/wiki/:name`, and `/` as the front page). Renders the server's page HTML and then runs
 * idempotent DOM passes over it (math, diagrams, highlighting, copy buttons, heading anchors, comment
 * highlights, fragment pinning). Those passes depend on the `page` object so they re-run whenever React
 * re-injects the HTML; the article element is memoized on the HTML string so unrelated re-renders do not
 * wipe their output. Also owns reader comments, rename, delete and cluster export for this page.
 */
export default function PageView() {
  const { name = HOME_PAGE } = useParams();
  const routerLocation = useLocation();
  const routerHash = routerLocation.hash;
  const { user } = useAuth();
  const toast = useToast();
  const recent = useRecentlyViewed({
    login: user?.authenticated ? user.loginPrincipal : null,
    enabled: !!user?.authenticated,
  });
  const { record: recordTrail } = usePageTrail();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  // The SSR data island (window.__WIKANTIK_PAGE__) seeds the first view of the page it describes, so the reader
  // renders content immediately instead of a Loading spinner while it refetches /api/pages. This is what lets a
  // crawler's JS render see content (avoids Soft 404). Consumed once per page load (see usePageView).
  useEffect(() => {
    if (typeof window !== 'undefined') {
      delete window.__WIKANTIK_PAGE__;
    }
  }, []);
  const { data: page, isPending: loading, error } = usePageView(name, {
    initialData: () => (typeof window !== 'undefined' ? window.__WIKANTIK_PAGE__ : null),
  });

  const articleRef = useRef(null);
  const places = usePageActionPlaces();

  // Analytics context: the loaded page's canonical_id and primary cluster (frontmatter keys, first entry when a
  // list). Only a page the server names as the route does (an alias or case variant is not counted).
  const pageIsCurrent = !!page && page.name === name;
  const canonicalId = pageIsCurrent ? page.metadata?.canonical_id : undefined;
  const analyticsCluster = pageIsCurrent ? primaryCluster(page.metadata?.cluster) : undefined;
  // Same source as `articleHtml` below (declared later, so not referenced here): the word count follows the content.
  const renderedHtml = page?.contentHtml || page?.content || '';
  useEffect(() => {
    if (pageIsCurrent) {
      setReaderPageContext(routerLocation.pathname, canonicalId, analyticsCluster,
        countWords(articleRef.current?.textContent));
    }
  }, [pageIsCurrent, routerLocation.pathname, canonicalId, analyticsCluster, renderedHtml]);

  // Threads are keyed by page name, so a page never shows another page's threads; a stable empty value keeps
  // the effects that depend on `threads` from re-running on every render.
  // Only for a page that loaded: a missing page has no threads to ask for.
  const pageLoaded = !!page && !error;
  const { data: threadData } = useCommentThreads(name, { enabled: pageLoaded });
  const threads = threadData?.threads ?? NO_THREADS;
  // uid -> current display name for every @mention token in the loaded comments.
  const mentionNames = threadData?.mentions ?? NO_MENTIONS;
  const createThreadMutation = useCreateThread(name);
  const replyMutation = useReplyToThread(name);
  const deleteThreadMutation = useDeleteThread(name);
  const resolveMutation = useResolveThread(name);
  const reopenMutation = useReopenThread(name);
  const deletePageMutation = useDeletePage();
  const renamePageMutation = useRenamePage();
  const assignBlockId = useAssignBlockId(name).mutateAsync;
  const [detachedIds, setDetachedIds] = useState([]);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [statusFilter, setStatusFilter] = useState('open');
  const [selection, setSelection] = useState(null); // {selector, rect} | {error} | null
  const [composerOpen, setComposerOpen] = useState(false);
  const [focusedThreadId, setFocusedThreadId] = useState(null);

  // Keep wide tables inside the article column. A layout effect, so a wide table is never painted across the table of
  // contents first. Idempotent; keyed on `page` like the passes below.
  useLayoutEffect(() => {
    if (page?.contentHtml) containWideTables(articleRef.current);
  }, [page]);

  // Render LaTeX math expressions via KaTeX after page content is injected.
  // Depend on the `page` object reference (not the contentHtml string) so the
  // effect fires on every refetch — e.g. auth state transitions where
  // dangerouslySetInnerHTML resets the DOM and wipes previously-rendered
  // KaTeX output. renderMath is idempotent (guards with `math-rendered`).
  // KaTeX loads lazily (only for pages with math), so the render is async: if the page changes or the view
  // unmounts before it resolves, the cleanup marks the pass stale and renderMath touches nothing.
  useEffect(() => {
    if (articleRef.current && page?.contentHtml) {
      let stale = false;
      renderMath(articleRef.current, () => stale)
        .catch((e) => console.warn('Math rendering failed', e));
      return () => { stale = true; };
    }
    return undefined;
  }, [page]);

  // Draw rendered fences (Mermaid diagrams) in the server's envelope. Same shape as renderMath: keyed on the
  // `page` reference so it re-runs whenever dangerouslySetInnerHTML re-injects the article (which wipes the
  // drawings — the fresh envelopes have no data-fence-state, so the idempotent pass draws them again). The
  // library loads only for a page with a diagram; the cleanup marks an unfinished pass stale so it writes nothing.
  useEffect(() => {
    if (articleRef.current && page?.contentHtml) {
      let stale = false;
      renderFences(articleRef.current, () => stale)
        .catch((e) => console.warn('[fences] diagram rendering failed', e));
      return () => { stale = true; };
    }
    return undefined;
  }, [page]);

  // YouTube plugin figures: add the play button over each server-written thumbnail. Idempotent. Runs when `page`
  // changes, which is when the article HTML is injected; the delegated click handler does the playing.
  useEffect(() => {
    if (articleRef.current && page?.contentHtml) hydrateYouTube(articleRef.current);
  }, [page]);

  // Syntax highlighting for fenced code. The highlighter is only downloaded when the page has a
  // language-tagged block. Same DOM-pass pattern as renderMath: idempotent, and it re-runs when
  // the article HTML is re-injected. It only rewrites <code> children, never the <pre> wrapper
  // that addCopyButtons decorates.
  // A rendered fence's source (language-mermaid) is drawn, not highlighted, so it alone does not load lowlight.
  const lowlight = useLowlight(hasHighlightableCode(page?.contentHtml));
  useEffect(() => {
    highlightCodeBlocks(articleRef.current, lowlight);
  }, [page, lowlight]);

  // Inject copy-to-clipboard buttons into every <pre> block in the article.
  // addCopyButtons is idempotent (data-copy-injected guard), so re-running on
  // refetch is safe. Depends on `page` so it re-runs whenever the HTML is
  // re-injected (auth state transitions, etc.).
  // useToast returns stable function references, so capturing toast inside the
  // effect closure is safe — no stale reference risk.
  useEffect(() => {
    if (articleRef.current && page?.contentHtml) {
      addCopyButtons(articleRef.current, {
        // The button label updates inline; the only side effect is the analytics event.
        onCopy: ({ lang } = {}) => track('code-copy', { canonical_id: canonicalId, lang }),
        onError: (err) => {
          console.warn('[codeCopy] clipboard write failed', err?.message || err);
          toast.error("Couldn't copy to clipboard");
        },
      });
    }
  }, [page, toast, canonicalId]);

  // Re-anchor comment highlights into the rendered article. Placed AFTER the
  // renderMath effect so it runs after KaTeX has settled the DOM. Depends on
  // the same `page` reference the renderMath effect uses (re-runs on refetch)
  // plus `threads` (re-runs when comments load/change).
  useEffect(() => {
    const root = articleRef.current;
    if (!root || !page?.contentHtml) return;
    clearHighlights(root);
    const { detached } = anchorThreads(root, threads);
    setDetachedIds(detached);
  }, [page, threads]);

  // Extract headings from the page HTML to drive the Table of Contents.
  const headings = useMemo(
    () => extractHeadings(page?.contentHtml || ''),
    [page?.contentHtml]
  );
  const headingIds = useMemo(() => headings.map((h) => h.id), [headings]);
  const activeHeadingId = useScrollSpy(headingIds);

  // Inject matching id attributes into the live DOM heading elements so that
  // TOC anchor links (#id) actually scroll to the right place.
  // Also appends hover-reveal anchor links after ids are assigned so
  // the anchors reference the correct ids set in this same pass.
  useEffect(() => {
    const root = articleRef.current;
    if (!root || !headings.length) return;
    const domHeadings = root.querySelectorAll('h2, h3');
    let hi = 0;
    domHeadings.forEach((el) => {
      if (hi < headings.length) {
        el.id = headings[hi].id;
        hi++;
      }
    });
    // addHeadingAnchors runs after ids are set; it is idempotent so a re-run
    // on auth-driven refetches (which reset dangerouslySetInnerHTML) is safe.
    addHeadingAnchors(root, {
      onCopy: () => toast.success('Link copied'),
      onError: (err) => {
        console.warn('[headingAnchors] clipboard write failed', err?.message || err);
        toast.error("Couldn't copy link");
      },
    });
  }, [page, headings, toast]);

  // Copy-block-link buttons on the page's own blocks. Idempotent and re-applied when the article is re-injected;
  // the effect's cleanup removes the click listener. The version is the page's own and moves on after each assign,
  // so a second assign in the same session is not rejected as stale. Id-less blocks need edit rights on a page
  // that is not machine-generated (derived).
  useEffect(() => {
    const root = articleRef.current;
    if (!root || !page?.contentHtml) return undefined;
    return addBlockLinkButtons(root, {
      pageName: name,
      canAssign: !!page.permissions?.edit && !page.metadata?.derived_from,
      version: page.version,
      assign: (args) => assignBlockId(args),
      onCopy: () => toast.success('Link copied'),
      onError: (message) => toast.error(message),
    });
  }, [page, name, toast, assignBlockId]);

  // Section deep links (/wiki/Foo#section). The browser's native fragment
  // scroll ran against the server-rendered layout, which createRoot replaces
  // with a much taller SPA layout, so land the reader on the section here —
  // after the heading pass above has assigned the ids. Keyed on the page
  // rather than the `page` object so the auth-driven refetch does not cut the
  // pin short, and so in-page hash changes (TOC clicks) keep their own scroll.
  // `pageReady` is false until the loaded page is the one the route names.
  const pageReady = page?.name === name;
  // Runs once per (page, fragment): `toast` is read through a ref so a toast appearing (or being dismissed) can't
  // re-land the reader, re-flash the block or raise the not-found toast again. The router's hash is authoritative
  // (a same-page link click changes it); window.location covers a cold load before the router has one.
  const toastRef = useRef(toast);
  useEffect(() => { toastRef.current = toast; }, [toast]);
  useEffect(() => {
    const id = safeDecode((routerHash || window.location.hash).slice(1));   // the one place the fragment is decoded
    if (!pageReady || !id || !articleRef.current) return undefined;
    let flashTimer;
    let flashEl;
    if (isBlockRef(id)) {
      flashEl = findBlockTarget(articleRef.current, id);
      if (!flashEl) {
        toastRef.current.error(`Block ${id} not found on this page`);
        return undefined;
      }
      flashEl.classList.add('block-target-flash');
      flashTimer = setTimeout(() => flashEl.classList.remove('block-target-flash'), BLOCK_FLASH_MS);
    }
    const stop = pinFragmentTarget(articleRef.current, id) || undefined;
    return () => {
      clearTimeout(flashTimer);
      flashEl?.classList.remove('block-target-flash');
      stop?.();
    };
  }, [name, pageReady, routerHash]);

  // Stable identity (all deps below are stable refs/setters/imports) so the
  // memoized article element (see `articleEl`) keeps a constant reference across
  // unrelated re-renders and React doesn't re-apply dangerouslySetInnerHTML.
  const onArticleMouseUp = useCallback(() => {
    const root = articleRef.current;
    if (!root) return;
    clearPendingHighlight(root); // drop any stale pending paint from a prior selection
    setComposerOpen(false);      // any new selection starts with composer closed
    setSelection(captureSelection(root));
  }, []);

  const focusThread = (threadId) => {
    setFocusedThreadId(threadId);
    const mark = articleRef.current?.querySelector(`mark[data-thread-id="${threadId}"]`);
    if (mark) {
      mark.scrollIntoView({ block: 'center', behavior: 'smooth' });
      mark.classList.add('comment-highlight-pulse');
      setTimeout(() => mark.classList.remove('comment-highlight-pulse'), 1200);
    }
  };

  // Deep-link from the mentions feed: ?thread=<id>&comment=<id> opens the drawer
  // and focuses the thread. Strip the params so a refresh doesn't re-focus.
  //
  // This is a genuine one-shot reaction to `threads` arriving asynchronously
  // (from the comment threads query above) combined with imperative DOM work
  // (scroll retry, history.replaceState) — it doesn't decompose into a
  // derive-during-render value: gating the state writes on a `dlApplied`
  // piece of *state* instead of the ref, so the transition could be computed
  // during render, causes React to discard the triggering render pass
  // entirely (a setState-during-render on a value that itself flips the
  // gating condition) and the effect below then never observes the
  // transient "just unlocked" value — losing the deep link. The ref latch
  // is the correct tool here per the refs-rule carve-out for imperative
  // integrations.
  const dlAppliedRef = useRef(false);
  useEffect(() => {
    if (dlAppliedRef.current) return;
    const threadId = searchParams.get('thread');
    if (!threadId || threads.length === 0) return;
    const exists = threads.some((t) => t.id === threadId);
    if (!exists) return;
    dlAppliedRef.current = true;
    // eslint-disable-next-line react-hooks/set-state-in-effect -- one-shot reaction to threads arriving async + a URL param (see comment above), paired with imperative DOM/history work that must run in the same effect.
    setStatusFilter('all');
    setDrawerOpen(true);
    // Focus after the drawer + mark render. The anchoring effect runs in the
    // same commit but re-runs whenever the `page` reference changes (auth-driven
    // refetches teardown + rebuild the marks). Retry briefly so a transient
    // "no mark yet" window doesn't drop the scroll.
    const tryFocus = (attemptsLeft) => {
      const mark = articleRef.current?.querySelector(`mark[data-thread-id="${threadId}"]`);
      if (mark) { focusThread(threadId); return; }
      if (attemptsLeft > 0) setTimeout(() => tryFocus(attemptsLeft - 1), 50);
    };
    setTimeout(() => tryFocus(20), 0);
    // Strip the query params from the URL so refresh doesn't re-trigger.
    if (typeof window !== 'undefined' && window.history?.replaceState) {
      const url = window.location.pathname + window.location.hash;
      window.history.replaceState({}, '', url);
    }
  }, [searchParams, threads]);

  const createThread = async (text, { agentAvailable = true } = {}) => {
    if (!selection?.selector || !text.trim()) return;
    try {
      await createThreadMutation.mutateAsync({ ...selection.selector, text: text.trim(), agentAvailable });
    } catch (e) {
      console.warn('Failed to create comment thread', e);
      toast.error(`Couldn't post comment: ${e.message || 'unknown error'}`);
    } finally {
      if (articleRef.current) clearPendingHighlight(articleRef.current);
      setComposerOpen(false);
      setSelection(null);
      window.getSelection()?.removeAllRanges();
    }
    setDrawerOpen(true);
  };

  // Sync document.title with current page via hook. Integration tests assert
  // titles like "Main - Wikantik" (the server's format) so keep it stable.
  // Pass "Not Found" for 404s, the page name once loaded, or nothing while loading.
  const titleArg = isMissing(error) ? 'Not Found' : (page ? (page.metadata?.title || name) : null);
  useDocumentTitle(titleArg);

  // Record this page in the per-user recently-viewed ring buffer (localStorage).
  // Only fires for authenticated users on successfully-loaded pages (not 404s).
  useEffect(() => {
    if (user?.authenticated && name && pageLoaded) {
      recent.record({ slug: name, title: name });
    }
    // record on page change only
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [name, user?.authenticated, pageLoaded]);

  // Record this page in the per-tab navigation trail (sessionStorage) the
  // breadcrumb renders. Fires for everyone (incl. anonymous) once the loaded
  // page matches the route, so the trail captures the real title. A layout
  // effect (pre-paint) records the trail before the first painted frame.
  useLayoutEffect(() => {
    if (page && page.name === name && !error) {
      recordTrail({ slug: name, title: page.title || name });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [page, name]);

  // If the current page is forbidden (403) or requires authentication (401),
  // bounce to Main, as the server-side templates do when a user loses view permission on the active page
  // (e.g. after logout on a page guarded by [{ALLOW view Janne}]). Without this redirect the SPA would render
  // a bare error banner and the integration tests that assert the post-logout page is Main would fail.
  useEffect(() => {
    if (name !== HOME_PAGE && (error?.status === 403 || error?.status === 401)) {
      navigate(HOME_PATH, { replace: true });
    }
  }, [name, error, navigate]);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [deleteError, setDeleteError] = useState(null);
  const [showRename, setShowRename] = useState(false);
  const [newName, setNewName] = useState('');
  const [renameError, setRenameError] = useState(null);
  const [renaming, setRenaming] = useState(false);
  const [exportOpen, setExportOpen] = useState(false);

  async function handleDelete() {
    try {
      await deletePageMutation.mutateAsync(name);
      setConfirmDelete(false);
      navigate(HOME_PATH);
    } catch (err) {
      setDeleteError(err.message || 'Failed to delete page');
    }
  }

  async function handleRename() {
    if (!newName.trim()) {
      setRenameError('New page name cannot be blank');
      return;
    }
    setRenaming(true);
    setRenameError(null);
    try {
      const result = await renamePageMutation.mutateAsync({ name, newName: newName.trim() });
      setShowRename(false);
      setNewName('');
      navigate(`/wiki/${result.newName}`);
    } catch (err) {
      setRenameError(err.body?.message || err.message || 'Failed to rename page');
    } finally {
      setRenaming(false);
    }
  }

  // Intercept clicks on internal wiki links in rendered HTML content
  // so they use React Router navigation instead of full-page reloads.
  const handleContentClick = useCallback((e) => {
    const mark = e.target.closest && e.target.closest('mark.comment-highlight');
    if (mark) {
      setDrawerOpen(true);
      focusThread(mark.dataset.threadId);
      return;
    }

    // Rendered-diagram toolbar buttons (expand / show source) and KaTeX math count as diagram interaction.
    const diagramBtn = e.target.closest('.wk-fence-btn');
    if (diagramBtn) {
      track('diagram-interact', {
        canonical_id: canonicalId,
        kind: diagramBtn.closest('figure.wk-fence')?.dataset.fence || 'diagram',
      });
    } else if (e.target.closest('.katex')) {
      track('diagram-interact', { canonical_id: canonicalId, kind: 'math' });
    }

    // A plain click on a YouTube thumbnail or its play button plays in place; the caption link and modified
    // clicks fall through to the anchor logic below.
    const playedId = handleYouTubeClick(e);
    if (playedId) {
      track('video-play', { canonical_id: canonicalId, video_id: playedId });
      return;
    }

    const anchor = e.target.closest('a');
    if (!anchor) return;

    const href = anchor.getAttribute('href');
    if (!href) return;

    // Internal links (/wiki/PageName, /edit/PageName, /diff/PageName, /search?q=...) navigate in the SPA.
    if (!INTERNAL_LINK_PREFIXES.some((prefix) => href.startsWith(prefix))) {
      // External or unrecognized link — let the browser handle it; an off-site http(s) link is an outbound click.
      try {
        const url = new URL(href, window.location.href);
        if ((url.protocol === 'http:' || url.protocol === 'https:') && url.host !== window.location.host) {
          track('outbound-click', { canonical_id: canonicalId, dest: url.hostname });
        }
      } catch (err) {
        console.debug('[analytics] unparseable link href', href, err?.message || err);
      }
      return;
    }

    if (href.startsWith('/wiki/')) {
      const slug = href.slice('/wiki/'.length).split(/[?#]/)[0];
      track('wikilink-click', { canonical_id: canonicalId, target: safeDecode(slug) });
    }

    // Ctrl/Cmd+click or middle-click: let browser open in new tab
    if (e.metaKey || e.ctrlKey || e.button !== 0) return;

    e.preventDefault();
    navigate(href);
  }, [navigate, canonicalId]);

  // Memoize the article element on the HTML string alone. React 19 re-applies
  // dangerouslySetInnerHTML on every re-render of the host element, which wipes
  // the DOM mutations our post-render effects inject (copy buttons, KaTeX,
  // heading anchors, comment <mark>s). Keying the element on the content string
  // (with stable handlers) gives React a referentially-identical child on
  // unrelated re-renders (scroll-spy, drawer, selection), so it bails out of
  // reconciling the subtree and the injected DOM survives. The content still
  // ships in the initial SSR HTML — this only changes re-render behavior.
  const articleHtml = page?.contentHtml || page?.content || '';
  const articleEl = useMemo(() => (
    <article
      ref={articleRef}
      className={proseClass()}
      onClick={handleContentClick}
      onMouseUp={onArticleMouseUp}
      dangerouslySetInnerHTML={{ __html: articleHtml }}
    />
  ), [articleHtml, handleContentClick, onArticleMouseUp]);

  // Rendered as a sibling of the memoised article (never inside it — React 19 would re-apply innerHTML).
  const { card: linkPreviewCard } = useLinkPreview(articleRef, articleHtml);

  // Show the spinner only when we have nothing to display for THIS page yet.
  // Once we have data for `name` (seeded from the SSR island or fetched), a
  // background refresh (e.g. the auth-state-driven refetch) keeps the content
  // visible instead of flashing the spinner — so crawlers/first paint never see
  // an empty/loading DOM (the Soft 404 cause). A spinner still shows on initial
  // load and when navigating to a different page (the query is keyed by name, so it starts pending).
  if (loading) {
    return <div className="loading"><Spinner label="Loading…" /></div>;
  }
  if (isMissing(error)) return <NotFound name={name} invalid={error.status === 400} />;
  if (error) return <div className="error-banner">Failed to load page: {error.message}</div>;
  if (!page) return null;

  // "Export this cluster" surfaces only for a signed-in reader on a declared
  // hub page whose cluster is known — mirrors the cluster-declaration model
  // (docs/wikantik-pages/ClusterDeclarationDesign.md): a hub IS its cluster.
  const isHubPage = String(page.metadata?.type || '').toLowerCase() === 'hub';
  const pageCluster = page.cluster_status?.path || page.metadata?.cluster;
  const canExportCluster = !!user?.authenticated && isHubPage && !!pageCluster;

  // With the design system on, what is about the page follows its text; only warnings stand before it.
  const on = isDesignOn();
  const about = (
    <>
      <MetadataPanel metadata={page.metadata} resolved={page.resolved} />
      <ChangeNotesPanel pageName={name} canEdit={!!page?.permissions?.edit} />
    </>
  );
  // Edit and Rename stand in the top bar where there is one with room for them, in reach however far one has read.
  const edit = page.permissions?.edit && (
    <Link to={`/edit/${name}`} className={places.edit ? 'btn' : 'btn btn-ghost'} title={places.edit ? 'Edit' : undefined} data-testid="edit-page-link">
      <Icon name="edit" title={places.edit ? undefined : 'Edit'} size={15} /> <span className="site-page-word">Edit</span>
    </Link>
  );
  const rename = page.permissions?.rename && (
    <button type="button" className={places.rename ? 'btn' : 'btn btn-ghost'} data-testid="rename-page-button" onClick={() => { setShowRename(true); setNewName(name); setRenameError(null); }}>
      Rename
    </button>
  );
  const actions = (
    <div className="reading-actions" style={todayStyle({ display: 'flex', gap: 'var(--space-sm)', flexShrink: 0 })}>
      {threads.length > 0 && (
        <button className="btn btn-ghost" data-testid="comments-toggle-button" onClick={() => setDrawerOpen((o) => !o)}>
          <Icon name="comment" title="Comments" size={15} /> Comments ({threads.filter((t) => t.status === 'open').length})
        </button>
      )}
      {canExportCluster && (
        <button className="btn btn-ghost" data-testid="export-cluster-button" onClick={() => setExportOpen(true)}>
          Export this cluster
        </button>
      )}
      {!places.edit && edit}
      {!places.rename && rename}
      {page.permissions?.delete && (
        <button className="btn btn-ghost btn-danger" data-testid="delete-page-button" onClick={() => { setConfirmDelete(true); setDeleteError(null); }}>
          <Icon name="trash" title="Delete" size={15} /> Delete
        </button>
      )}
    </div>
  );
  const tags = page.metadata?.tags && (
    <div className="reading-tags" style={todayStyle({ marginTop: 'var(--space-2xl)', display: 'flex', gap: 'var(--space-sm)', flexWrap: 'wrap' })}>
      {(Array.isArray(page.metadata.tags) ? page.metadata.tags : [page.metadata.tags]).map(tag => (
        <Link key={tag} to={tagViewHref(tag)} className="tag" style={{ textDecoration: 'none' }}>
          {tag}
        </Link>
      ))}
    </div>
  );

  return (
    <div className={on ? 'page-enter reading' : 'page-enter'} data-testid="page-view" data-page-name={name}>
      {on ? <div className="reading-top"><PlaceCrumbs page={page} />{actions}</div> : <Breadcrumbs />}
      <div className="reading-head" style={todayStyle({ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 'var(--space-md)' })}>
        <PageMeta page={page} />
        {!on && actions}
      </div>
      {places.edit && createPortal(edit, places.edit)}
      {places.rename && createPortal(rename, places.rename)}

      <Modal
        isOpen={confirmDelete}
        onClose={() => setConfirmDelete(false)}
        labelledBy="delete-page-modal-title"
        className="search-dialog"
      >
        <h2 id="delete-page-modal-title" style={{ fontFamily: 'var(--font-display)', fontSize: '1.5rem', marginBottom: 'var(--space-lg)', textAlign: 'center' }}>
          Delete Page
        </h2>
        <p style={{ textAlign: 'center', color: 'var(--text-muted)', marginBottom: 'var(--space-lg)' }}>
          Are you sure you want to delete "{name}"? This action cannot be undone.
        </p>
        {deleteError && <div className="error-banner" style={{ marginBottom: 'var(--space-md)' }}>{deleteError}</div>}
        <div className="modal-actions">
          <button type="button" className="btn btn-ghost" onClick={() => setConfirmDelete(false)}>Cancel</button>
          <button type="button" className="btn btn-primary btn-danger" onClick={handleDelete}>Delete</button>
        </div>
      </Modal>

      <Modal
        isOpen={showRename}
        onClose={() => setShowRename(false)}
        labelledBy="rename-page-modal-title"
        className="search-dialog"
      >
        <h2 id="rename-page-modal-title" style={{ fontFamily: 'var(--font-display)', fontSize: '1.5rem', marginBottom: 'var(--space-lg)', textAlign: 'center' }}>
          Rename Page
        </h2>
        {renameError && <div className="error-banner" style={{ marginBottom: 'var(--space-md)' }}>{renameError}</div>}
        <form onSubmit={(e) => { e.preventDefault(); if (!renaming) handleRename(); }}>
          <div style={{ marginBottom: 'var(--space-lg)' }}>
            <label
              htmlFor="rename-page-input"
              style={{ display: 'block', fontSize: '0.8rem', fontWeight: 500, color: 'var(--text-muted)', marginBottom: 'var(--space-xs)' }}
            >
              New name for "{name}"
            </label>
            <input
              id="rename-page-input"
              type="text"
              className="form-input"
              value={newName}
              onChange={(e) => setNewName(e.target.value)}
              autoFocus
            />
          </div>
          <div className="modal-actions">
            <button type="button" className="btn btn-ghost" onClick={() => setShowRename(false)} disabled={renaming}>Cancel</button>
            <button type="submit" className="btn btn-primary" disabled={renaming}>
              {renaming ? 'Renaming…' : 'Rename'}
            </button>
          </div>
        </form>
      </Modal>

      {canExportCluster && (
        <ExportDialog
          isOpen={exportOpen}
          onClose={() => setExportOpen(false)}
          initialCluster={pageCluster}
        />
      )}
      <ApprovalBanner approval={page.approval} pageName={name} currentVersion={page.version} />
      <LockedAccessRulesBanner accessRules={page.accessRules} />
      <DerivedProvenanceBanner metadata={page.metadata} lastModified={page.lastModified} />
      {!on && about}

      <div className="page-toc-wrapper">
        {articleEl}
        {linkPreviewCard}
        <TableOfContents headings={headings} activeId={activeHeadingId} />
      </div>

      {on && tags}
      {on && about}
      <SimilarPagesPanel pageName={name} />
      <BacklinksPanel pageName={name} />

      <CommentsDrawer
        open={drawerOpen}
        threads={threads}
        detachedIds={detachedIds}
        statusFilter={statusFilter}
        canModerate={!!page.permissions?.delete}
        canMention={!!user?.authenticated}
        currentUserId={user?.authenticated ? (user.userId ?? null) : null}
        mentionNames={mentionNames}
        focusedThreadId={focusedThreadId}
        onStatusFilter={setStatusFilter}
        onReply={async (threadId, text) => {
          try { await replyMutation.mutateAsync({ threadId, text }); }
          catch (e) {
            console.warn('Failed to add reply', e);
            toast.error(`Couldn't post reply: ${e.message || 'unknown error'}`);
          }
        }}
        onDeleteThread={async (threadId) => {
          try {
            await deleteThreadMutation.mutateAsync(threadId);
            toast.success('Thread deleted');
          }
          catch (e) {
            console.warn('Failed to delete thread', e);
            toast.error(`Couldn't delete thread: ${e.message || 'unknown error'}`);
          }
        }}
        onResolve={async (threadId) => {
          // The mutation flips the status at once and restores it if the request fails.
          try {
            await resolveMutation.mutateAsync(threadId);
            toast.success('Thread resolved');
          }
          catch (e) {
            console.warn('Failed to resolve thread', e);
            toast.error(`Couldn't update thread: ${e.message || 'unknown error'}`);
          }
        }}
        onReopen={async (threadId) => {
          try {
            await reopenMutation.mutateAsync(threadId);
            toast.success('Thread reopened');
          }
          catch (e) {
            console.warn('Failed to reopen thread', e);
            toast.error(`Couldn't update thread: ${e.message || 'unknown error'}`);
          }
        }}
        onFocusThread={focusThread}
        onClose={() => { setDrawerOpen(false); setFocusedThreadId(null); }}
      />

      {selection?.selector && !composerOpen && (
        <button
          className="comment-add-floating"
          data-testid="comment-add-floating"
          style={{ position: 'fixed', top: selection.rect.bottom + 6, left: selection.rect.left }}
          onClick={() => {
            // Paint a pending-highlight before opening the composer so the
            // selected text stays visible after focus moves to the textarea
            // (the native selection would otherwise collapse).
            if (articleRef.current && selection.selector) {
              anchorPendingHighlight(articleRef.current, selection.selector);
            }
            setComposerOpen(true);
          }}
        >
          <Icon name="comment" title="Add comment" size={14} /> Comment
        </button>
      )}
      {selection?.selector && composerOpen && (
        <CommentComposer
          rect={selection.rect}
          quote={selection.selector.exact}
          onSubmit={createThread}
          canMention={!!user?.authenticated}
          onCancel={() => {
            if (articleRef.current) clearPendingHighlight(articleRef.current);
            setComposerOpen(false);
            setSelection(null);
            window.getSelection()?.removeAllRanges();
          }}
        />
      )}
      {selection?.error === 'math' && (
        <div className="comment-math-hint" style={{ position: 'fixed', top: 8, right: 8 }}>
          Can’t comment on math expressions — select plain text.
        </div>
      )}
      {selection?.error === 'diagram' && (
        <div className="comment-math-hint" style={{ position: 'fixed', top: 8, right: 8 }}>
          Can’t comment on diagrams — select plain text.
        </div>
      )}

      {!on && tags}
    </div>
  );
}

// 404, or the container's own bare 400 for a name it refuses (an encoded slash): either way there is no such page.
// The page API's own 400s (empty name, bad version) carry its JSON envelope (`body.error`); those stay generic errors.
function isMissing(error) {
  return error?.status === 404 || (error?.status === 400 && !error.body?.error);
}

function NotFound({ name, invalid = false }) {
  return (
    <div className="page-enter" style={{ textAlign: 'center', padding: 'var(--space-2xl) 0' }}>
      <h1 style={{ fontFamily: 'var(--font-display)', fontSize: '2rem', marginBottom: 'var(--space-md)' }}>
        Page not found
      </h1>
      <p style={{ color: 'var(--text-muted)', marginBottom: 'var(--space-lg)' }}>
        {invalid ? `"${name}" is not a valid page name.` : `"${name}" doesn't exist yet.`}
      </p>
      {!invalid && (
        <Link to={`/edit/${name}`} className="btn btn-primary">
          Create "{name}"
        </Link>
      )}
    </div>
  );
}
