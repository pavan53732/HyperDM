// Reports confirmed media/manifest responses and page-declared media to the native HyperDM shell.
// Segment requests remain in the browser: only their owning manifest is useful to a downloader.
const STREAM_TYPES = new Set(["video/mp2t", "video/iso.segment"]);
const SEGMENT_EXTENSIONS = new Set([".ts", ".m4s", ".m2ts", ".cmfv", ".cmfa"]);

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
    if (h.name && h.name.toLowerCase() === lower) return h.value;
  }
  return null;
}

const MEDIA_CONTENT_TYPES = [
  "video/mp4", "video/webm", "video/ogg", "video/quicktime", "video/x-matroska",
  "audio/mpeg", "audio/mp4", "audio/aac", "audio/ogg",
  "application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml",
];

function baseType(contentType) {
  if (!contentType) return null;
  return contentType.split(";")[0].trim().toLowerCase();
}

function mediaPath(url) {
  try { return new URL(url).pathname.toLowerCase(); } catch (_) { return ""; }
}

function isStreamSegment(url, contentType) {
  const base = baseType(contentType);
  const path = mediaPath(url);
  const extension = path.slice(path.lastIndexOf("."));
  if (STREAM_TYPES.has(base) || (base && SEGMENT_CONTENT_TYPES.indexOf(base) !== -1)) return true;
  if (path.endsWith(".ts") || path.endsWith(".m4s")) return true;
  if (SEGMENT_EXTENSIONS.has(extension) &&
      /\/(?:seg|segment|chunk|fragment|frag|part)[-_]?\d+(?:[-_.][^/]*)?$/.test(path)) return true;
  return SEGMENT_PATH_PATTERNS.some(function (pattern) { return pattern.test(path); }) &&
      /\.(?:ts|m4s|m2ts|cmfv|cmfa|m4f)$/i.test(path);
}

function isSegmentResponse(contentType, url) {
  const base = baseType(contentType);
  if (base && SEGMENT_CONTENT_TYPES.indexOf(base) !== -1) return true;
  if (base && (base.startsWith("application/vnd.apple.mpegurl") ||
      base.startsWith("application/x-mpegurl") || base === "application/dash+xml")) return false;
  return isStreamSegment(url, contentType);
}

function isMedia(contentType) {
  const base = baseType(contentType);
  if (!base) return false;
  return base.startsWith("video/") || base.startsWith("audio/") ||
    MEDIA_CONTENT_TYPES.indexOf(base) !== -1 || SEGMENT_CONTENT_TYPES.indexOf(base) !== -1;
}

function positiveInt(value) {
  if (value == null) return null;
  const parsed = Number(value);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
}

// "bytes 0-230399/104857600" -> 104857600; "bytes 0-230399/*" -> null.
function totalFromContentRange(range) {
  if (!range) return null;
  const match = /\/\s*(\d+)\s*$/.exec(String(range).trim());
  return match ? positiveInt(match[1]) : null;
}

// User sniffer skips: entries are extensions ("mkv") or MIME types ("video/x-matroska").
function shouldCapture(url, contentType, skipped) {
  if (!isMedia(contentType) || isStreamSegment(url, contentType) || isSegmentResponse(contentType, url)) return false;
  const path = mediaPath(url);
  const extension = path.includes(".") ? path.split(".").pop() : "";
  const type = baseType(contentType);
  const list = skipped || new Set();
  for (const item of list) {
    const value = String(item).trim().toLowerCase().replace(/^\./, "");
    if (value === extension || value === type) return false;
  }
  return true;
}

function mediaLength(statusCode, contentLength, contentRange) {
  const length = positiveInt(contentLength);
  if (statusCode !== 206) return length;
  // RFC 9110: Content-Length describes this chunk, not the selected object.
  const total = totalFromContentRange(contentRange);
  if (total === null) return null;
  return total;
}

function captureResponse(details, skipped) {
  const contentType = header(details.responseHeaders, "content-type");
  if (!shouldCapture(details.url, contentType, skipped)) return false;
  const range = header(details.responseHeaders, "content-range");
  const rawLength = header(details.responseHeaders, "content-length");
  browser.runtime.sendNativeMessage("hyperdm", {
    kind: "media",
    url: details.url,
    contentType: contentType,
    statusCode: details.statusCode,
    tabId: details.tabId != null ? String(details.tabId) : null,
    documentId: details.documentId != null ? String(details.documentId) : null,
    contentLength: mediaLength(details.statusCode, rawLength, range),
    contentRange: range,
    totalLength: totalFromContentRange(range),
    isSegment: false,
    contentDisposition: header(details.responseHeaders, "content-disposition"),
    resourceType: details.type || null,
  });
  return true;
}

browser.webRequest.onHeadersReceived.addListener(
  function (details) { return captureResponse(details, globalSnifferSkips); },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);
let globalSnifferSkips = new Set();

function reportPageMedia(message, sender) {
  if (!message || typeof message.url !== "string") return false;
  const url = message.url;
  if (url.length > 2048 || !/^https?:\/\//i.test(url) || isStreamSegment(url, message.contentType)) return false;
  const topLevel = !sender || sender.frameId === undefined || sender.frameId === 0;
  browser.runtime.sendNativeMessage("hyperdm", {
    kind: "pageMedia",
    url: url,
    contentType: typeof message.contentType === "string" ? message.contentType : null,
    element: typeof message.element === "string" ? message.element : null,
    documentId: topLevel && sender && sender.documentId != null ? String(sender.documentId) : null,
  });
  return true;
}

// --- Tab mute bridge ---
// The native shell pushes { kind: "setMuted", key, muted } over a native port; page
// scripts connect with a port named after their location hash and apply the state.
// Only the hashed key travels over the bridge, never a page URL.
if (browser.runtime && browser.runtime.onConnect && browser.runtime.connectNative) {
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
}


browser.runtime.onMessage.addListener(function (message, sender) {
  if (message && message.kind === "pageMedia") reportPageMedia(message, sender);
});
