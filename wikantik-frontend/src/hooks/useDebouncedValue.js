import { useEffect, useState } from 'react';

/** `value` as it stood after it stayed unchanged for `ms` milliseconds; the first render returns it at once. */
export function useDebouncedValue(value, ms) {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const id = setTimeout(() => setDebounced(value), ms);
    return () => clearTimeout(id);
  }, [value, ms]);
  return debounced;
}
