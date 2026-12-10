import { useCallback } from 'react';
import {
  useAttachmentList, useDeleteAttachment, useRenameAttachment, useUploadAttachment,
} from '../queries/attachments';

const NONE = [];

export function useAttachments(pageName) {
  const query = useAttachmentList(pageName);
  const upload = useUploadAttachment(pageName);
  const rename = useRenameAttachment(pageName);
  const remove = useDeleteAttachment(pageName);
  const { mutateAsync: uploadAsync } = upload;
  const { mutateAsync: renameAsync } = rename;
  const { mutateAsync: removeAsync } = remove;
  const { refetch } = query;

  const uploadAttachment = useCallback((file, name) => uploadAsync({ file, name }), [uploadAsync]);

  const renameAttachment = useCallback(async (oldName, newName) => {
    const data = await renameAsync({ oldName, newName });
    return { oldName, newName, data };
  }, [renameAsync]);

  const deleteAttachment = useCallback(async (name) => {
    await removeAsync({ name });
  }, [removeAsync]);

  const reload = useCallback(() => (pageName ? refetch() : Promise.resolve()), [pageName, refetch]);

  // A reload clears the error, as before: only a settled failure shows.
  const error = query.isError && !query.isFetching
    ? (query.error?.message || 'Failed to load attachments')
    : null;
  return {
    list: query.data ?? NONE,
    loading: !!pageName && query.isFetching,
    error,
    uploadAttachment,
    renameAttachment,
    deleteAttachment,
    reload,
  };
}
