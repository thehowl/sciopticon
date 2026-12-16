/**
 * Accept either a full http(s) URL or a bare host like media.zxq.co.
 * Bare hosts are assumed to use HTTPS.
 */
export function normalizeServerUrl(value) {
  const trimmed = String(value ?? "").trim();
  if (!trimmed) return null;
  const candidate = /^[a-z][a-z0-9+.-]*:\/\//i.test(trimmed)
    ? trimmed
    : `https://${trimmed}`;
  let url;
  try {
    url = new URL(candidate);
  } catch {
    return null;
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") return null;
  if (!url.hostname) return null;
  return url.toString();
}
