import React from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';

/** A fresh QueryClient for one test: no retries (an error shows at once) and no gc timers (gcTime Infinity). */
export function createTestQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: { retry: false, refetchOnWindowFocus: false, gcTime: Infinity },
    },
  });
}

/** A wrapper component for `renderHook` / `render`, bound to the given (or a fresh) client. */
export function queryClientWrapper(client = createTestQueryClient()) {
  return ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

/** `render` inside a fresh QueryClientProvider; `rerender` keeps the wrapper. Returns the client as well. */
export function renderWithQueryClient(ui, options = {}) {
  const client = options.client ?? createTestQueryClient();
  const Wrapper = queryClientWrapper(client);
  const result = render(ui, { ...options, wrapper: Wrapper });
  return { ...result, queryClient: client };
}
