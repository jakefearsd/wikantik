/**
 * Where staff sign in through a provider of their own, and come back to `target` (a full browser path, router basename
 * included). A servlet, not a route of this app: use a plain anchor.
 */
export function staffSignInHref(sso, target) {
  return target ? `${sso.staffLoginUrl}?return=${encodeURIComponent(target)}` : sso.staffLoginUrl;
}
