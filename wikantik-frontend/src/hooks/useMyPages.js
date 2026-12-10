import { useMyPagesQuery } from '../queries/pages';

export function useMyPages({ enabled }) {
  const query = useMyPagesQuery({ enabled });
  // Disabled: nothing to show and nothing loading. An error fails closed to an empty list.
  return {
    pages: enabled ? query.data?.pages || [] : [],
    loading: enabled && query.isPending,
  };
}
