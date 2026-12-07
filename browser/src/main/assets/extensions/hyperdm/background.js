// Reports confirmed media/manifest responses to the native HyperDM shell.
// Only response metadata is forwarded; page bodies and credentials never leave the browser.

const MEDIA_CONTENT_TYPES = [
  "video/mp4",
  "video/webm",
  "video/ogg",
  "video/quicktime",
  "video/x-matroska",
  "audio/mpeg",
  "audio/mp4",
  "audio/aac",
  "audio/ogg",
  "application/vnd.apple.mpegurl",
  "application/x-mpegurl",
  "application/dash+xml",
];

function header(headers, name) {
  if (!headers) return null;
  const lower = name.toLowerCase();
  for (const h of headers) {
    if (h.name && h.name.toLowerCase() === lower) {
      return h.value;
    }
  }
  return null;
}

function isMedia(contentType) {
  if (!contentType) return false;
  const base = contentType.split(";")[0].trim().toLowerCase();
  if (MEDIA_CONTENT_TYPES.indexOf(base) !== -1) return true;
  return base.startsWith("video/") || base.startsWith("audio/");
}

browser.webRequest.onHeadersReceived.addListener(
  function (details) {
    const contentType = header(details.responseHeaders, "content-type");
    if (!isMedia(contentType)) return;

    const contentLength = header(details.responseHeaders, "content-length");
    const contentDisposition = header(details.responseHeaders, "content-disposition");

    browser.runtime.sendNativeMessage("hyperdm", {
      kind: "media",
      url: details.url,
      contentType: contentType,
      statusCode: details.statusCode,
      tabId: details.tabId != null ? String(details.tabId) : null,
      documentId: details.documentId != null ? String(details.documentId) : null,
      contentLength: contentLength ? parseInt(contentLength, 10) : null,
      contentDisposition: contentDisposition,
      resourceType: details.type || null,
    });
  },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);