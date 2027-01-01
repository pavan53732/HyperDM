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
  "application/vnd.apple.mpegurl", "application/x-mpegurl", "application/mpegurl",
  "audio/mpegurl", "audio/x-mpegurl", "application/dash+xml",
  "application/x-mpeg-dash+xml", "video/vnd.mpeg.dash.mpd",
];

// CDNs often serve HLS/DASH manifests with generic types (text/plain, application/octet-stream)
// or omit Content-Type altogether. Match on the URL path extension only (never signed query).
const MANIFEST_EXTENSIONS = new Set([".m3u8", ".mpd"]);

function isManifestUrl(url) {
  const path = mediaPath(url);
  for (const ext of MANIFEST_EXTENSIONS) {
    if (path.endsWith(ext)) return true;
  }
  return false;
}

// CDNs also serve plain media files as application/octet-stream (or with no Content-Type at
// all). The path extension is then the only signal left; it is read from the path only, so a
// signed query string can never make a non-media URL look like a video.
const MEDIA_EXTENSIONS = new Set([
  ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".ts",
]);

function isMediaUrl(url) {
  const path = mediaPath(url);
  for (const ext of MEDIA_EXTENSIONS) {
    if (path.endsWith(ext)) return true;
  }
  return false;
}

const GENERIC_MANIFEST_TYPES = new Set([
  "text/plain",
  "application/octet-stream",
  "binary/octet-stream",
  "application/xml",
  "text/xml",
]);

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

// Matches Java String.hashCode() for the page URL; only the bounded hash crosses the
// native bridge so native can bind Gecko's numeric tab id to its own tab session without
// shipping raw page addresses.
function pageHash(value) {
  if (typeof value !== "string" || !value.length) return null;
  const text = value.split("#")[0];
  let hash = 0;
  for (let i = 0; i < text.length; i++) {
    hash = (Math.imul(31, hash) + text.charCodeAt(i)) | 0;
  }
  return String(hash);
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
  if (!globalCaptureEnabled) return false;
  const type = baseType(contentType);
  const genericType = !type || GENERIC_MANIFEST_TYPES.has(type);
  const manifestFallback = isManifestUrl(url) && genericType;
  const mediaFallback = isMediaUrl(url) && genericType;
  if ((!isMedia(contentType) && !manifestFallback && !mediaFallback) ||
      isStreamSegment(url, contentType) || isSegmentResponse(contentType, url)) return false;
  const path = mediaPath(url);
  const extension = path.includes(".") ? path.split(".").pop() : "";
  const list = skipped || new Set();
  for (const item of list) {
    const value = String(item).trim().toLowerCase().replace(/^\./, "").replace(/\/\*$/, "");
    if (!value) continue;
    if (value === extension || value === type || (type && type.startsWith(value + "/"))) return false;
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

// Last page hash reported per tab, so a closed tab's mute state can be dropped. Bounded by the
// number of open tabs: an entry is removed when its tab closes.
const pageKeyByTabId = new Map();

function captureResponse(details, skipped) {
  if (details.type === "main_frame" && details.frameId === 0 &&
      Number.isInteger(details.tabId) && details.tabId >= 0) {
    const hash = pageHash(details.url);
    if (hash) pageKeyByTabId.set(String(details.tabId), hash);
    browser.runtime.sendNativeMessage("hyperdm", {
      kind: "tabIdentity",
      tabId: String(details.tabId),
      pageHash: hash,
    });
  }
  if (!globalCaptureEnabled) return false;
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

let globalCaptureEnabled = true;
let globalSnifferSkips = new Set();

browser.webRequest.onHeadersReceived.addListener(
  function (details) { return captureResponse(details, globalSnifferSkips); },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);

function reportPageMedia(message, sender) {
  if (!globalCaptureEnabled) return false;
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
    tabId: sender && sender.tab && Number.isInteger(sender.tab.id) && sender.tab.id >= 0
      ? String(sender.tab.id) : null,
    pageHash: typeof message.pageHash === "string" ? message.pageHash : null,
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

  // Mute state is keyed by page hash, so a long session would otherwise grow the map without
  // bound. Oldest keys are dropped first (Map preserves insertion order).
  const MAX_MUTED_PAGE_KEYS = 512;

  function rememberMutedPageKey(key, muted) {
    mutedPageKeys.delete(key);
    mutedPageKeys.set(key, muted);
    while (mutedPageKeys.size > MAX_MUTED_PAGE_KEYS) {
      const oldest = mutedPageKeys.keys().next();
      if (oldest.done) break;
      mutedPageKeys.delete(oldest.value);
    }
  }

  if (browser.tabs && browser.tabs.onRemoved) {
    browser.tabs.onRemoved.addListener(function (tabId) {
      const key = pageKeyByTabId.get(String(tabId));
      if (key === undefined) return;
      pageKeyByTabId.delete(String(tabId));
      mutedPageKeys.delete(key);
      pageMutePorts.delete(key);
    });
  }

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
        if (!message) return;
        if (message.kind === "captureConfig") {
          globalCaptureEnabled = message.enabled !== false;
          const nextSkips = new Set();
          if (Array.isArray(message.skipped)) {
            for (const s of message.skipped) {
              if (typeof s === "string" && s.trim()) nextSkips.add(s.trim().toLowerCase());
            }
          }
          globalSnifferSkips = nextSkips;
          return;
        }
        if (message.kind === "rescanMedia") {
          if (browser.tabs && browser.tabs.query) {
            browser.tabs.query({}, function (tabs) {
              (tabs || []).forEach(function (tab) {
                if (tab && Number.isInteger(tab.id)) {
                  browser.tabs.sendMessage(tab.id, { kind: "rescanMedia" }).catch(function () {});
                }
              });
            });
          }
          return;
        }
        if (message.kind !== "setMuted") return;
        const key = String(message.key);
        const muted = !!message.muted;
        rememberMutedPageKey(key, muted);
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
