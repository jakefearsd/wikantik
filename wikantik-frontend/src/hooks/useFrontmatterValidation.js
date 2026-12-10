import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { metadataToYaml } from '../utils/frontmatterUtils';
import { frontmatterKeys, validateFrontmatter } from '../queries/pages';

// Debounced, race-safe, fail-open live frontmatter validation. Validates the SERIALIZED
// YAML (the exact bytes the save persists) so live results cannot disagree with the save gate.
// The query is keyed by that YAML, so a late answer for older text can never replace the current one.
export function useFrontmatterValidation(metadata, {
  enabled = true,
  debounceMs = 400,
  validate = (args) => validateFrontmatter(args),
} = {}) {
  const [settledYaml, setSettledYaml] = useState(null);
  // The last answer that arrived: kept when a later validation fails (fail-open; the server stays the final gate).
  const [kept, setKept] = useState({ data: null, violations: [] });

  // Adjust state during render (not in the effect below) the moment `enabled`
  // flips to false, by comparing against the last value reacted to.
  const [wasEnabled, setWasEnabled] = useState(enabled);
  if (enabled !== wasEnabled) {
    setWasEnabled(enabled);
    if (!enabled) {
      setSettledYaml(null);
      setKept({ data: null, violations: [] });
    }
  }

  const yaml = enabled ? metadataToYaml(metadata || {}) : null;

  useEffect(() => {
    if (!enabled) return undefined;
    const handle = setTimeout(() => setSettledYaml(yaml), debounceMs);
    return () => clearTimeout(handle);
  }, [yaml, enabled, debounceMs]);

  const query = useQuery({
    queryKey: frontmatterKeys.validation(settledYaml),
    queryFn: () => Promise.resolve(validate({ frontmatter: settledYaml })).then((res) => res ?? null),
    enabled: enabled && settledYaml !== null,
  });

  if (enabled && query.isSuccess && query.data !== kept.data) {
    setKept({ data: query.data, violations: (query.data && query.data.violations) || [] });
  }

  return { violations: enabled ? kept.violations : [], validating: enabled && query.isFetching };
}
