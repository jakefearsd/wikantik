import { useAdminResource } from './admin';
import { api } from '../api/client';

/**
 * One window of the administrators' attestation list. The server answers 404 on the collection while the feature
 * is off, which this returns as `{off: true}` instead of an error.
 */
export function useAttestationList(filters, limit, offset) {
  return useAdminResource(['admin', 'attestations', filters, limit, offset], (signal) => api.admin
    .listAttestations({ ...filters, limit, offset }, signal)
    .catch((err) => {
      if (err.status === 404) return { off: true };
      throw err;
    }));
}

/** Withdraws what protects a page; answers `{canonicalId, released}`. */
export const releaseAttestations = (canonicalId, note) => api.admin.releaseAttestations(canonicalId, note);

/** Deletes the records of a page that is gone; answers `{canonicalId, deleted}`. */
export const deleteAttestations = (canonicalId, note) => api.admin.deleteAttestations(canonicalId, note);
