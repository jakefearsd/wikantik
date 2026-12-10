import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { pageKeys } from './pages';

export const attachmentKeys = {
  list: (name) => ['attachments', name],
};

const IMAGE_EXTENSIONS = new Set(['jpg', 'jpeg', 'png', 'gif', 'webp', 'svg', 'bmp']);

function isImageFile(name) {
  const dot = name.lastIndexOf('.');
  if (dot < 0) return false;
  return IMAGE_EXTENSIONS.has(name.substring(dot + 1).toLowerCase());
}

const withImageFlag = (d) => (d?.attachments || []).map((att) => ({ ...att, isImage: isImageFile(att.fileName) }));

/** The attachments of page `name`, each with an `isImage` flag; idle without a name. */
export function useAttachmentList(name) {
  return useQuery({
    queryKey: attachmentKeys.list(name),
    queryFn: () => api.listAttachments(name), // the api function takes no signal
    enabled: !!name,
    select: withImageFlag,
  });
}

// A write refetches the list once and refreshes the page view (its attachment links); the returned promise makes
// `mutateAsync` settle after the list is back.
function useAttachmentWrite(name, mutationFn) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn,
    onSettled: () => Promise.all([
      queryClient.invalidateQueries({ queryKey: attachmentKeys.list(name) }),
      queryClient.invalidateQueries({ queryKey: pageKeys.view(name) }),
    ]),
  });
}

/** `mutateAsync({ file, name })` resolves to the server's reply. */
export function useUploadAttachment(name) {
  return useAttachmentWrite(name, ({ file, name: fileName }) => api.uploadAttachment(name, file, fileName));
}

/** `mutateAsync({ oldName, newName })`. */
export function useRenameAttachment(name) {
  return useAttachmentWrite(name, ({ oldName, newName }) => api.renameAttachment(name, oldName, newName));
}

/** `mutateAsync({ name })`. */
export function useDeleteAttachment(name) {
  return useAttachmentWrite(name, ({ name: fileName }) => api.deleteAttachment(name, fileName));
}
