import { useEffect, useRef } from 'react';
import { useToast } from '../hooks/useToast';

/**
 * Toasts for what someone ELSE did to the shared draft: `published` ({ by, pageVersion }) and `notice` ({ type, by }),
 * each announced once. My own actions (`selfName`) have their own feedback. `onPublished` runs after every publish, my
 * own other tab's included: the page state a publish changed follows it.
 */
export function useDraftAnnouncements({ published, notice, selfName, onPublished }) {
  const toast = useToast();
  const announcedRef = useRef({ published: null, notice: null });
  useEffect(() => {
    if (!published || announcedRef.current.published === published) return;
    announcedRef.current.published = published;
    onPublished();
    if (published.by === selfName) return;
    toast.info(published.pageVersion != null
      ? `Published by ${published.by} as version ${published.pageVersion}` : `Published by ${published.by}`);
  }, [published, selfName, onPublished, toast]);
  useEffect(() => {
    if (!notice || announcedRef.current.notice === notice) return;
    announcedRef.current.notice = notice;
    if (notice.by && notice.by === selfName) return;
    if (notice.type === 'publish-failed') toast.error(`${notice.by || 'Someone'}'s publish was refused`);
    else if (notice.type === 'draft-discarded') toast.info(`${notice.by || 'Someone'} discarded the shared draft`);
  }, [notice, selfName, toast]);
}
