import { useContext } from 'react';
import { ToastContext } from './ToastProvider';

/** The notices of the page: `useToast().success(text)`, `.error(text)`, `.info(text)`. Only under a `ToastProvider`. */
export function useToast() {
  const ctx = useContext(ToastContext);
  if (!ctx) throw new Error('useToast must be used within ToastProvider');
  return ctx;
}
