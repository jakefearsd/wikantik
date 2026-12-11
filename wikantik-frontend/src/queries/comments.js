import { useEffect } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { queryClient as appQueryClient } from '../queryClient';

export const commentKeys = {
  all: (name) => ['comments', name],
  threads: (name) => ['comments', name, 'threads'],
};

/** The comment threads of a page, all statuses: data is `{ threads, mentions }`. */
export function useCommentThreads(name, { enabled = true } = {}) {
  const query = useQuery({
    queryKey: commentKeys.threads(name),
    enabled,
    queryFn: () => api.listCommentThreads(name, 'all'), // the api function takes no signal
  });
  const { error } = query;
  useEffect(() => {
    if (error) console.warn('Failed to load comment threads', error);
  }, [error]);
  return query;
}

function useThreadMutation(name, mutationFn) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn,
    onSettled: () => queryClient.invalidateQueries({ queryKey: commentKeys.threads(name) }),
  });
}

/** `mutate(body)`: the anchored selector, the text and `agentAvailable`. */
export function useCreateThread(name) {
  return useThreadMutation(name, (body) => api.createCommentThread(name, body));
}

/** `mutate({ threadId, text })`. */
export function useReplyToThread(name) {
  return useThreadMutation(name, ({ threadId, text }) => api.addCommentReply(threadId, text));
}

/** `mutate(threadId)`. */
export function useDeleteThread(name) {
  return useThreadMutation(name, (threadId) => api.deleteCommentThread(threadId));
}

// Resolve and reopen flip the thread status at once and restore it when the request fails.
function useStatusMutation(name, mutationFn, nextStatus) {
  const queryClient = useQueryClient();
  const key = commentKeys.threads(name);
  const withStatus = (data, threadId, status) => (data
    ? { ...data, threads: (data.threads || []).map((t) => (t.id === threadId ? { ...t, status } : t)) }
    : data);
  return useMutation({
    mutationFn,
    onMutate: async (threadId) => {
      await queryClient.cancelQueries({ queryKey: key });
      const previous = queryClient.getQueryData(key);
      const prior = previous?.threads?.find((t) => t.id === threadId)?.status;
      queryClient.setQueryData(key, (data) => withStatus(data, threadId, nextStatus));
      return { threadId, prior };
    },
    onError: (_err, _threadId, context) => {
      if (context?.prior !== undefined) {
        queryClient.setQueryData(key, (data) => withStatus(data, context.threadId, context.prior));
      }
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: key }),
  });
}

/** `mutate(threadId)`. */
export function useResolveThread(name) {
  return useStatusMutation(name, (threadId) => api.resolveCommentThread(threadId), 'resolved');
}

/** `mutate(threadId)`. */
export function useReopenThread(name) {
  return useStatusMutation(name, (threadId) => api.reopenCommentThread(threadId), 'open');
}

/** @-mention candidates for a typed prefix, cached a minute per prefix; any error yields no candidates. */
export async function fetchMentionableUsers(q) {
  try {
    return await appQueryClient.fetchQuery({
      queryKey: ['users', 'mentionable', q],
      queryFn: async () => (await api.listMentionableUsers(q)).users || [],
      staleTime: 60_000,
    });
  } catch (e) {
    console.warn('Failed to load mentionable users', e);
    return [];
  }
}
