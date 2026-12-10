import { screen, fireEvent, waitFor, within, act } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import IndexStatusTab from './IndexStatusTab';
import { api } from '../../api/client';

const idleStatus = {
    pages: { total: 100, system: 5, indexable: 95 },
    lucene: { documents_indexed: 95, queue_depth: 0, last_update: null },
    chunks: { pages_with_chunks: 95, pages_missing_chunks: 0,
              total_chunks: 800, avg_tokens: 287, min_tokens: 42, max_tokens: 512 },
    rebuild: { state: "IDLE", started_at: null,
               pages_total: 0, pages_iterated: 0, pages_chunked: 0,
               system_pages_skipped: 0, lucene_queued: 0, chunks_written: 0,
               errors: [] }
};

const embeddingsEnabledStatus = {
    ...idleStatus,
    embeddings: {
        model_code: 'qwen3-embedding-0.6b',
        dim: 768,
        row_count: 17,
        last_update: '2026-04-19T11:00:00Z',
        bootstrap: {
            state: 'COMPLETED',
            chunks_total: 42,
            chunks_processed: 17,
            started_at: '2026-04-19T10:00:00Z',
            completed_at: '2026-04-19T10:05:00Z',
            error_message: null,
        },
        embedder: {
            circuit_state: 'CLOSED',
            call_success: 100,
            call_failure: 5,
            call_timeout: 1,
            cache_hit: 80,
            cache_miss: 25,
            breaker_open: 0,
            breaker_close: 0,
            breaker_half_open_probe: 0,
            breaker_call_rejected: 0,
            concurrency_mode: 'adaptive',
            concurrency_limit: 6,
            embeds_in_flight: 3,
        },
    },
};

describe('IndexStatusTab', () => {
    beforeEach(() => {
        vi.useFakeTimers({ shouldAdvanceTime: true });
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(idleStatus);
    });
    afterEach(() => {
        vi.useRealTimers();
        vi.restoreAllMocks();
    });

    it('renders stat cards from the status response', async () => {
        renderWithQueryClient(<IndexStatusTab />);
        expect(await screen.findByText('95')).toBeInTheDocument();
        expect(screen.getByText(/287/)).toBeInTheDocument(); // avg tokens
        expect(screen.getByText(/800/)).toBeInTheDocument(); // total chunks
    });

    it('rebuild button opens confirm dialog and calls API on confirm', async () => {
        const rebuild = vi.spyOn(api.admin, 'rebuildIndexes')
            .mockResolvedValue({ ...idleStatus,
                rebuild: { ...idleStatus.rebuild, state: 'STARTING' } });
        renderWithQueryClient(<IndexStatusTab />);

        await screen.findByRole('button', { name: /Rebuild Indexes/i });
        fireEvent.click(screen.getByRole('button', { name: /Rebuild Indexes/i }));
        // Confirm dialog must spell out the four-phase reprocess so operators
        // know the rebuild rechunks + re-embeds, not just clears Lucene.
        const dialog = screen.getByRole('dialog');
        expect(within(dialog).getByText(/wipe.*rechunk.*embeddings.*drain/i)).toBeInTheDocument();
        fireEvent.click(within(dialog).getByRole('button', { name: /Continue/i }));
        await waitFor(() => expect(rebuild).toHaveBeenCalled());
    });

    it('disables rebuild button while not IDLE', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue({
            ...idleStatus,
            rebuild: { ...idleStatus.rebuild, state: 'RUNNING',
                       pages_total: 95, pages_iterated: 10, pages_chunked: 9,
                       system_pages_skipped: 1, lucene_queued: 10 }
        });
        renderWithQueryClient(<IndexStatusTab />);
        await waitFor(() => expect(
            screen.getByRole('button', { name: /Rebuild/i })).toBeDisabled());
    });

    it('renders embedding-phase progress when rebuild.state is EMBEDDING', async () => {
        // EMBEDDING is the rebuild's longest phase — the operator must see it
        // as a distinct, named, real-progress step (not a silent stretch of
        // "RUNNING — done iterating"). Drives off rebuild.embeddings_indexed
        // streamed by EmbeddingIndexService's batch callback.
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue({
            ...idleStatus,
            chunks: { ...idleStatus.chunks, total_chunks: 800 },
            rebuild: { ...idleStatus.rebuild,
                state: 'EMBEDDING',
                pages_total: 95, pages_iterated: 95, pages_chunked: 95,
                lucene_queued: 95, chunks_written: 800,
                embeddings_indexed: 200 }
        });
        renderWithQueryClient(<IndexStatusTab />);
        expect(await screen.findByText(/Generating embeddings/i)).toBeInTheDocument();
        expect(screen.getByText(/200\/800 chunks embedded \(25%\)/)).toBeInTheDocument();
        expect(screen.getByText(/longest phase/i)).toBeInTheDocument();
    });

    it('shows errors panel when rebuild.errors is non-empty', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue({
            ...idleStatus,
            rebuild: { ...idleStatus.rebuild, errors: [
                { page: 'BadPage', error: 'NullPointerException: x was null',
                  at: '2026-04-17T10:00:00Z' }
            ]}
        });
        renderWithQueryClient(<IndexStatusTab />);
        expect(await screen.findByText(/BadPage/)).toBeInTheDocument();
        expect(screen.getByText(/NullPointerException/)).toBeInTheDocument();
    });

    it('handles 409 conflict gracefully', async () => {
        vi.spyOn(api.admin, 'rebuildIndexes').mockRejectedValue(
            Object.assign(new Error('A rebuild is already in flight'),
                { status: 409, code: 'rebuild_in_flight' }));
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('button', { name: /Rebuild Indexes/i });
        fireEvent.click(screen.getByRole('button', { name: /Rebuild Indexes/i }));
        fireEvent.click(screen.getByRole('button', { name: /Continue/i }));
        expect(
            await screen.findByText(/already in flight|conflict/i)).toBeInTheDocument();
    });

    // ----- Embeddings UI section (hidden when embeddings disabled) -----

    it('hides the Embeddings section entirely when no model_code is reported', async () => {
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByText(/Lucene Queue Depth/);
        expect(screen.queryByRole('button', { name: /Reindex Embeddings/i }))
            .not.toBeInTheDocument();
        expect(screen.queryByText(/Circuit:/)).not.toBeInTheDocument();
        expect(screen.queryByText(/Embedding Bootstrap/)).not.toBeInTheDocument();
    });

    it('renders embeddings stat card, bootstrap progress, and embedder metrics when enabled', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(embeddingsEnabledStatus);
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('button', { name: /Reindex Embeddings/i });
        // Stat card subtitle proves the section rendered with model details.
        expect(screen.getByText(/qwen3-embedding-0\.6b · dim 768/)).toBeInTheDocument();
        // The section header h3 also reads "Embeddings".
        expect(screen.getByRole('heading', { name: /^Embeddings$/i })).toBeInTheDocument();
        // Bootstrap progress block — completed run.
        expect(screen.getByText(/Embedding Bootstrap/)).toBeInTheDocument();
        expect(screen.getByText(/Completed/)).toBeInTheDocument();
        expect(screen.getByText(/Finished at 2026-04-19T10:05:00Z/)).toBeInTheDocument();
        // Embedder metrics block — circuit state and cache hit rate.
        expect(screen.getByText('CLOSED')).toBeInTheDocument();
        // 80 hits / (80+25 miss) = 76.2%
        expect(screen.getByText('76.2%')).toBeInTheDocument();
        expect(screen.getByText(/80 hits \/ 25 miss/)).toBeInTheDocument();
        expect(screen.getByText('Concurrency Limit')).toBeInTheDocument();
        expect(screen.getByText('adaptive: 3 in flight')).toBeInTheDocument();
    });

    it('shows progress bar and disables button while bootstrap is RUNNING', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue({
            ...embeddingsEnabledStatus,
            embeddings: {
                ...embeddingsEnabledStatus.embeddings,
                row_count: 21,
                bootstrap: {
                    ...embeddingsEnabledStatus.embeddings.bootstrap,
                    state: 'RUNNING',
                    chunks_total: 42,
                    chunks_processed: 21,
                    completed_at: null,
                },
            },
        });
        renderWithQueryClient(<IndexStatusTab />);
        await waitFor(() =>
            expect(screen.getByRole('button', { name: /Embedding Bootstrap Running/i }))
                .toBeDisabled());
        // 21/42 = 50%
        expect(screen.getByText(/21\/42 chunks embedded \(50%\)/)).toBeInTheDocument();
    });

    it('renders FAILED bootstrap error message in alert role', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue({
            ...embeddingsEnabledStatus,
            embeddings: {
                ...embeddingsEnabledStatus.embeddings,
                bootstrap: {
                    ...embeddingsEnabledStatus.embeddings.bootstrap,
                    state: 'FAILED',
                    completed_at: '2026-04-19T10:05:00Z',
                    error_message: 'connection refused: ollama backend down',
                },
            },
        });
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('alert');
        expect(screen.getByRole('alert'))
            .toHaveTextContent(/connection refused: ollama backend down/);
    });

    it('reindex button calls reindexEmbeddings and surfaces dispatch message', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(embeddingsEnabledStatus);
        const reindex = vi.spyOn(api.admin, 'reindexEmbeddings')
            .mockResolvedValue({ state: 'RUNNING', model_code: 'qwen3-embedding-0.6b' });
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('button', { name: /Reindex Embeddings/i });
        fireEvent.click(screen.getByRole('button', { name: /Reindex Embeddings/i }));
        await waitFor(() => expect(reindex).toHaveBeenCalled());
        expect(await screen.findByText(/Embedding reindex dispatched.*RUNNING/i))
                .toBeInTheDocument();
    });

    it('reindex-search (Lucene-only) button calls reindex and surfaces the queued message', async () => {
        // The lightweight, non-destructive option: Lucene-only reindex (no rechunk,
        // no re-embed) for backfilling new index fields like the page-id DocValues.
        const reindex = vi.spyOn(api.admin, 'reindex')
            .mockResolvedValue({ started: true, pagesQueued: 1237 });
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('button', { name: /Reindex Search \(Lucene\)/i });
        fireEvent.click(screen.getByRole('button', { name: /Reindex Search \(Lucene\)/i }));
        await waitFor(() => expect(reindex).toHaveBeenCalled());
        expect(await screen.findByText(/Lucene reindex queued \(1237 pages\)/i))
                .toBeInTheDocument();
    });

    it('reindex 409 surfaces "already running" error', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(embeddingsEnabledStatus);
        vi.spyOn(api.admin, 'reindexEmbeddings').mockRejectedValue(
            Object.assign(new Error('Embedding bootstrap already running'),
                { status: 409, code: 'embedding_bootstrap_running' }));
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('button', { name: /Reindex Embeddings/i });
        fireEvent.click(screen.getByRole('button', { name: /Reindex Embeddings/i }));
        expect(await screen.findByText(/embedding bootstrap is already running/i))
                .toBeInTheDocument();
    });

    it('reindex 503 surfaces hybrid-disabled error', async () => {
        vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(embeddingsEnabledStatus);
        vi.spyOn(api.admin, 'reindexEmbeddings').mockRejectedValue(
            Object.assign(new Error('Hybrid disabled'),
                { status: 503, code: 'hybrid_disabled' }));
        renderWithQueryClient(<IndexStatusTab />);
        await screen.findByRole('button', { name: /Reindex Embeddings/i });
        fireEvent.click(screen.getByRole('button', { name: /Reindex Embeddings/i }));
        expect(await screen.findByText(/Hybrid search disabled/i)).toBeInTheDocument();
    });

    describe('polling', () => {
        const running = { ...idleStatus, rebuild: { ...idleStatus.rebuild, state: 'RUNNING' } };
        const tick = (ms) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
        beforeEach(() => {
            vi.useFakeTimers();
            vi.restoreAllMocks();
        });

        it('polls at the fast interval while active and the slow one when idle', async () => {
            const spy = vi.spyOn(api.admin, 'getIndexStatus')
                .mockResolvedValueOnce(running)
                .mockResolvedValueOnce(running)
                .mockResolvedValue(idleStatus);
            renderWithQueryClient(<IndexStatusTab />);
            await tick(0);
            expect(spy).toHaveBeenCalledTimes(1);
            await tick(2000);
            expect(spy).toHaveBeenCalledTimes(2); // RUNNING: 2 s
            await tick(2000);
            expect(spy).toHaveBeenCalledTimes(3); // came back IDLE
            await tick(9000);
            expect(spy).toHaveBeenCalledTimes(3); // idle: 10 s
            await tick(1000);
            expect(spy).toHaveBeenCalledTimes(4);
        });

        it('keeps the fast interval while rebuild errors remain or a bootstrap runs', async () => {
            const withErrors = { ...idleStatus, rebuild: { ...idleStatus.rebuild, errors: [{ page: 'P', error: 'x', at: 't' }] } };
            const spy = vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(withErrors);
            renderWithQueryClient(<IndexStatusTab />);
            await tick(0);
            await tick(6000);
            expect(spy).toHaveBeenCalledTimes(4);
        });

        it('keeps the fast interval while an embedding bootstrap runs', async () => {
            const spy = vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue({ ...embeddingsEnabledStatus,
                embeddings: { ...embeddingsEnabledStatus.embeddings, bootstrap: { state: 'RUNNING' } } });
            renderWithQueryClient(<IndexStatusTab />);
            await tick(0);
            await tick(6000);
            expect(spy).toHaveBeenCalledTimes(4);
        });

        it('a failed poll shows an error that a later successful poll does not clear', async () => {
            vi.spyOn(api.admin, 'getIndexStatus')
                .mockResolvedValueOnce(idleStatus)
                .mockRejectedValueOnce(new Error('status down'))
                .mockResolvedValue(idleStatus);
            renderWithQueryClient(<IndexStatusTab />);
            await tick(0);
            await tick(10000);
            expect(screen.getByRole('alert')).toHaveTextContent('status down');
            await tick(10000);
            expect(api.admin.getIndexStatus).toHaveBeenCalledTimes(3);
            expect(screen.getByRole('alert')).toHaveTextContent('status down');
        });

        it('stops polling on unmount', async () => {
            const spy = vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(running);
            const { unmount } = renderWithQueryClient(<IndexStatusTab />);
            await tick(0);
            unmount();
            await tick(30000);
            expect(spy).toHaveBeenCalledTimes(1);
        });

        it('a Lucene reindex reloads the status', async () => {
            const spy = vi.spyOn(api.admin, 'getIndexStatus').mockResolvedValue(idleStatus);
            vi.spyOn(api.admin, 'reindex').mockResolvedValue({ pagesQueued: 3 });
            renderWithQueryClient(<IndexStatusTab />);
            await tick(0);
            fireEvent.click(screen.getByRole('button', { name: /Reindex Search \(Lucene\)/i }));
            await tick(0);
            expect(spy).toHaveBeenCalledTimes(2);
        });
    });
});
