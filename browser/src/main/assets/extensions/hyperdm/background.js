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

// Streaming segment MIME types are never standalone videos; they must not be counted as
// downloadable media even when a player fetches them one by one.
const SEGMENT_CONTENT_TYPES = [
  "video/mp2t",
  "video/iso.segment",
  "video/mp4s",
  "audio/mp2t",
  "audio/iso.segment",
  "audio/mp4s",
];

// Obvious segment URL shapes (checked on the path only, never the signed query string).
const SEGMENT_PATH_PATTERNS = [
  /\.(?:ts|m4s|cmfv|cmfa|m4f)$/i,
  /(?:^|[._/-])seg(?:ment)?[-_]?\d+/i,
  /(?:^|[._/-])chunk[-_]?\d+/i,
  /(?:^|[._/-])fragment/i,
  /(?:^|\/)\d{4,}\.(?:ts|m4s)$/i,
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

function baseType(contentType) {
  if (!contentType) return null;
  return contentType.split(";")[0].trim().toLowerCase();
}

function isMedia(contentType) {
  const base = baseType(contentType);
  if (!base) return false;
  if (MEDIA_CONTENT_TYPES.indexOf(base) !== -1) return true;
  if (SEGMENT_CONTENT_TYPES.indexOf(base) !== -1) return true;
  return base.startsWith("video/") || base.startsWith("audio/");
}

function isSegmentResponse(contentType, url) {
  const base = baseType(contentType);
  if (base && SEGMENT_CONTENT_TYPES.indexOf(base) !== -1) return true;
  if (base && (base.startsWith("application/vnd.apple.mpegurl") ||
      base.startsWith("application/x-mpegurl") ||
      base === "application/dash+xml")) {
    return false;
  }
  let path = "";
  try {
    path = new URL(url).pathname;
  } catch (e) {
    path = (url || "").split("?")[0].split("#")[0];
  }
  return SEGMENT_PATH_PATTERNS.some(function (pattern) { return pattern.test(path); });
}

function positiveInt(value) {
  if (value == null) return null;
  const parsed = parseInt(String(value), 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
}

// "bytes 0-230399/104857600" -> 104857600; "bytes 0-230399/*" -> null.
function totalFromContentRange(range) {
  if (!range) return null;
  const match = /\/(\d+)\s*$/.exec(String(range).trim());
  return match ? positiveInt(match[1]) : null;
}

browser.webRequest.onHeadersReceived.addListener(
  function (details) {
    const contentType = header(details.responseHeaders, "content-type");
    if (!isMedia(contentType)) return;

    const contentLength = header(details.responseHeaders, "content-length");
    const contentRange = header(details.responseHeaders, "content-range");
    const contentDisposition = header(details.responseHeaders, "content-disposition");

    browser.runtime.sendNativeMessage("hyperdm", {
      kind: "media",
      url: details.url,
      contentType: contentType,
      statusCode: details.statusCode,
      tabId: details.tabId != null ? String(details.tabId) : null,
      documentId: details.documentId != null ? String(details.documentId) : null,
      contentLength: positiveInt(contentLength),
      contentRange: contentRange,
      totalLength: totalFromContentRange(contentRange),
      isSegment: isSegmentResponse(contentType, details.url),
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
// --- Tab mute bridge ---------------------------------------------------------
// The native shell pushes { kind: "setMuted", key, muted } over a native port; page
// scripts connect with a port named after their location hash and apply the state.
// Only the hashed key travels over the bridge, never a page URL.
const pageMutePorts = new Map();
const mutedPageKeys = new Map();

browser.runtime.onConnect.addListener(function (port) {
  const prefix = "hyperdm-mute:";
  if (!port || !port.name || port.name.indexOf(prefix) !== 0) return;
  const key = port.name.substring(prefix.length);
  let ports = pageMutePorts.get(key);
  if (!ports) {
    ports = new Set();
    pageMutePorts.set(key, ports);
  }
  ports.add(port);
  try {
    port.postMessage({ kind: "setMuted", muted: !!mutedPageKeys.get(key) });
  } catch (e) {
    // Port already gone; the disconnect handler cleans up.
  }
  port.onDisconnect.addListener(function () {
    const set = pageMutePorts.get(key);
    if (set) {
      set.delete(port);
      if (set.size === 0) pageMutePorts.delete(key);
    }
  });
});

let nativeMutePort = null;
function connectNativeMutePort() {
  try {
    nativeMutePort = browser.runtime.connectNative("hyperdm");
    nativeMutePort.onMessage.addListener(function (message) {
      if (!message || message.kind !== "setMuted") return;
      const key = String(message.key);
      const muted = !!message.muted;
      mutedPageKeys.set(key, muted);
      const ports = pageMutePorts.get(key);
      if (!ports) return;
      ports.forEach(function (port) {
        try {
          port.postMessage({ kind: "setMuted", muted: muted });
        } catch (e) {
          // Ignore a port that closed mid-broadcast.
        }
      });
    });
    nativeMutePort.onDisconnect.addListener(function () {
      nativeMutePort = null;
      setTimeout(connectNativeMutePort, 2000);
    });
  } catch (e) {
    nativeMutePort = null;
  }
}
connectNativeMutePort();
