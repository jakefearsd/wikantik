import React from 'react';
import { chunkLoaded } from './routeReload';

/**
 * React.lazy for a route. A failed import's error carries the chunk's name for RouteErrorBoundary; a successful one
 * settles that chunk's reload record. Nothing else may settle it: a layout showing a spinner also "rendered".
 */
export function lazyRoute(name, loader) {
  return React.lazy(() => loader().then(
    (module) => {
      chunkLoaded(name);
      return module;
    },
    (error) => {
      throw Object.assign(error instanceof Error ? error : new Error(String(error)), { chunkName: name });
    },
  ));
}
