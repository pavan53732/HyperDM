// Reports confirmed media/manifest responses and page-declared media to the native HyperDM shell.
// Only response metadata and media element attributes are forwarded; page bodies, page text and
// credentials never leave the browser.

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

// Content scripts cannot reach the native app directly, so they report declared
// media here and this background script forwards it over the same bridge.
// Only an http(s) URL and the element/type that declared it are forwarded; the
// top-level document id is included for catalog attribution, never the page URL.
browser.runtime.onMessage.addListener(function (message, sender) {
  if (!message || message.kind !== "pageMedia") return;
  const url = typeof message.url === "string" ? message.url : null;
  if (!url || url.length > 2048 || !/^https?:\/\//i.test(url)) return;
  const topLevel = !sender || sender.frameId === undefined || sender.frameId === 0;
  browser.runtime.sendNativeMessage("hyperdm", {
    kind: "pageMedia",
    url: url,
    contentType: typeof message.contentType === "string" ? message.contentType : null,
    element: typeof message.element === "string" ? message.element : null,
    documentId: topLevel && sender && sender.documentId != null ? String(sender.documentId) : null,
  });
});