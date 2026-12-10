import { useEffect } from 'react';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';

export const capabilityKeys = {
  all: () => ['capabilities'],
};

/**
 * The server's capabilities (the same for every viewer): fetched once per page load, never stale, and left out of the
 * identity reset in `useAuth`. A failure keeps today's warning; the provider fails open to its defaults.
 */
export function useCapabilitiesQuery() {
  const query = useQuery({
    queryKey: capabilityKeys.all(),
    queryFn: () => api.getCapabilities(), // the api function takes no signal
    staleTime: Infinity,
  });
  const { error } = query;
  useEffect(() => {
    if (error) console.warn('Failed to load /api/capabilities; defaulting to all-enabled', error);
  }, [error]);
  return query;
}
