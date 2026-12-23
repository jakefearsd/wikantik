import { useCallback, useEffect, useRef } from 'react';
import { useToast } from '../hooks/useToast';
import { LEAVE_NOTE } from './collabMessages';

/**
 * §8.2: leaving with synced, unpublished work of mine is never blocked (only unsynced typing is); a note says where that
 * work stays. `leavesWork` says whether leaving `name` now would leave such work behind. Returns `markPublished`, to
 * call before leaving after a publish: nothing stays behind in the draft to mention then.
 */
export function useLeaveNote(name, leavesWork) {
  const toast = useToast();
  const publishedRef = useRef(false);
  const leavesWorkRef = useRef(false);
  const toastRef = useRef(toast);
  useEffect(() => {
    toastRef.current = toast;
    leavesWorkRef.current = leavesWork;
  });
  useEffect(() => {
    const note = leavesWorkRef;
    const published = publishedRef;
    const notify = toastRef;
    published.current = false;
    return () => {
      if (note.current && !published.current) notify.current.info(LEAVE_NOTE);
    };
  }, [name]);
  return useCallback(() => { publishedRef.current = true; }, []);
}
