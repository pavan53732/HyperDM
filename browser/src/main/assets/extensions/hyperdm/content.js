// Enumerates media declared in the page DOM and forwards it to the background script.
// Reads only media element attributes (src/currentSrc/type), og media metadata and
// JSON-LD media objects. It never reads page text, titles, forms, storage, cookies or headers.

(function () {
  const MAX_URLS = 32;
  const MAX_URL_LENGTH = 2048;
  const MAX_JSON_SCRIPTS = 8;
  const MAX_JSON_LENGTH = 64 * 1024;
  const MAX_JSON_DEPTH = 8;
  const MUTATION_BUDGET_MS = 120000;
  const MUTATION_REARM_MS = 30000;
  const MUTATION_COALESCE_MS = 150;
  const MAX_MUTATION_NODES = 256;
  const reported = new Set();

  // Document policy actions live in cosmetic.js at document_start. This script remains
  // a passive media observer and never opens a second session native port.

  // Resolves against the document base URL and keeps only absolute http(s) links.
  // blob:, data:, javascript: and other schemes are rejected: they are not
  // directly downloadable.
  function absoluteHttpUrl(value) {
    if (typeof value !== "string") return null;
    const trimmed = value.trim();
    if (!trimmed || trimmed.length > MAX_URL_LENGTH) return null;
    let resolved;
    try {
      resolved = new URL(trimmed, document.baseURI).href;
    } catch (e) {
      return null;
    }
    if (!/^https?:\/\//i.test(resolved)) return null;
    return resolved;
  }

  // JSON-LD must already carry an absolute http(s) URL; unlike element
  // attributes it is not resolved against the document base URL.
  function absoluteOnlyHttpUrl(value) {
    if (typeof value !== "string") return null;
    const trimmed = value.trim();
    if (!trimmed || trimmed.length > MAX_URL_LENGTH) return null;
    if (!/^https?:\/\//i.test(trimmed)) return null;
    let parsed;
    try {
      parsed = new URL(trimmed);
    } catch (e) {
      return null;
    }
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return null;
    return parsed.href;
  }

  function report(url, element, contentType) {
    if (!url || reported.has(url) || reported.size >= MAX_URLS) return;
    reported.add(url);
    try {
      browser.runtime.sendMessage({
        kind: "pageMedia",
        url: url,
        contentType: contentType || null,
        element: element,
        // Java String.hashCode of the top document address (without fragment), so native
        // can bind Gecko's numeric tab id to its own tab without receiving the page URL.
        pageHash: urlHash(location.href.split("#")[0]),
      });
    } catch (e) {
      // The extension can be reloaded while a page is still open; ignore.
    }
  }

  function reportElement(element, tag) {
    if (!element) return;
    const type = element.getAttribute ? element.getAttribute("type") : null;
    // currentSrc is the resolved source the player actually chose; it is
    // undefined on <source> elements.
    if (element.currentSrc) report(absoluteHttpUrl(element.currentSrc), tag, type);
    const src = element.getAttribute ? element.getAttribute("src") : null;
    if (src) report(absoluteHttpUrl(src), tag, type);
  }

  // --- JSON-LD ---------------------------------------------------------------

  const JSONLD_MEDIA_TYPES = ["VideoObject", "AudioObject"];

  function hasMediaType(type) {
    if (typeof type === "string") return JSONLD_MEDIA_TYPES.indexOf(type) !== -1;
    if (Array.isArray(type)) {
      for (const item of type) {
        if (hasMediaType(item)) return true;
      }
    }
    return false;
  }

  // Walks a parsed JSON-LD value, bounded by depth. Only structured @type fields
  // and contentUrl are read; embedUrl points at a player page, not at the media,
  // so it is deliberately never followed.
  function collectJsonLd(node, depth) {
    if (!node || typeof node !== "object" || depth > MAX_JSON_DEPTH) return;
    if (Array.isArray(node)) {
      for (const item of node) collectJsonLd(item, depth + 1);
      return;
    }
    if (hasMediaType(node["@type"])) {
      const contentUrl = node.contentUrl;
      if (Array.isArray(contentUrl)) {
        for (const item of contentUrl) report(absoluteOnlyHttpUrl(item), "json-ld", null);
      } else {
        report(absoluteOnlyHttpUrl(contentUrl), "json-ld", null);
      }
    }
    if (node["@graph"]) collectJsonLd(node["@graph"], depth + 1);
  }

  function scanJsonLd() {
    const scripts = document.querySelectorAll('script[type="application/ld+json"]');
    const limit = Math.min(scripts.length, MAX_JSON_SCRIPTS);
    for (let i = 0; i < limit; i++) {
      if (reported.size >= MAX_URLS) return;
      const text = scripts[i].textContent || "";
      if (!text || text.length > MAX_JSON_LENGTH) continue;
      let parsed;
      try {
        parsed = JSON.parse(text);
      } catch (e) {
        // Malformed JSON-LD is ignored.
        continue;
      }
      collectJsonLd(parsed, 0);
    }
  }

  // --- Page scan -------------------------------------------------------------

  const OG_MEDIA_SELECTOR = [
    'meta[property="og:video"]',
    'meta[property="og:video:url"]',
    'meta[property="og:video:secure_url"]',
    'meta[property="og:audio"]',
    'meta[property="og:audio:url"]',
    'meta[property="og:audio:secure_url"]',
  ].join(", ");

  function scan() {
    for (const video of document.querySelectorAll("video")) {
      reportElement(video, "video");
      for (const source of video.querySelectorAll("source")) reportElement(source, "source");
    }
    for (const audio of document.querySelectorAll("audio")) {
      reportElement(audio, "audio");
      for (const source of audio.querySelectorAll("source")) reportElement(source, "source");
    }
    for (const meta of document.querySelectorAll(OG_MEDIA_SELECTOR)) {
      const property = meta.getAttribute("property") || "";
      const element = property.indexOf("og:audio") === 0 ? "og:audio" : "og:video";
      report(absoluteHttpUrl(meta.getAttribute("content")), element, meta.getAttribute("type"));
    }
    scanJsonLd();
    if (reported.size >= MAX_URLS) stopObserver();
  }

  // --- Bounded mutation observer --------------------------------------------

  // Players commonly set the source only when the user presses Play, after the
  // initial scan. The observer watches src attribute changes and added media
  // nodes, coalesces a burst into one flush, and disconnects after a fixed
  // budget or once MAX_URLS is reached.
  let observer = null;
  let observerDeadline = 0;
  let observerTimer = null;
  let flushTimer = null;
  const pending = new Set();

  function stopObserver() {
    if (observer) {
      observer.disconnect();
      observer = null;
    }
    if (observerTimer !== null) {
      clearTimeout(observerTimer);
      observerTimer = null;
    }
    if (flushTimer !== null) {
      clearTimeout(flushTimer);
      flushTimer = null;
    }
    pending.clear();
  }

  function flushPending() {
    flushTimer = null;
    if (!pending.size) return;
    const elements = Array.from(pending);
    pending.clear();
    for (const element of elements) {
      if (reported.size >= MAX_URLS) break;
      const tag = element.tagName ? element.tagName.toLowerCase() : "media";
      reportElement(element, tag);
    }
    if (reported.size >= MAX_URLS) stopObserver();
  }

  function scheduleFlush() {
    if (flushTimer !== null) return;
    flushTimer = setTimeout(flushPending, MUTATION_COALESCE_MS);
  }

  function noteElement(node) {
    if (!node || node.nodeType !== 1 || pending.size >= MAX_MUTATION_NODES) return;
    const tag = node.tagName ? node.tagName.toLowerCase() : "";
    if (tag === "video" || tag === "audio" || tag === "source") pending.add(node);
    // A wrapper inserted around a player may bring media elements with it.
    if (node.querySelectorAll) {
      for (const child of node.querySelectorAll("video, audio, source")) {
        if (pending.size >= MAX_MUTATION_NODES) break;
        pending.add(child);
      }
    }
  }

  function handleMutations(mutations) {
    if (!observer) return;
    if (Date.now() > observerDeadline) {
      stopObserver();
      return;
    }
    for (const mutation of mutations) {
      if (mutation.type === "attributes") {
        noteElement(mutation.target);
      } else if (mutation.type === "childList") {
        for (const node of mutation.addedNodes) noteElement(node);
      }
    }
    if (pending.size) scheduleFlush();
  }

  function startObserver() {
    if (observer || typeof MutationObserver !== "function") return;
    if (reported.size >= MAX_URLS) return;
    observerDeadline = Date.now() + MUTATION_BUDGET_MS;
    observer = new MutationObserver(handleMutations);
    observer.observe(document.documentElement || document, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ["src"],
    });
    observerTimer = setTimeout(function () {
      observerTimer = null;
      if (observer) stopObserver();
    }, MUTATION_BUDGET_MS);
  }

  // A player that starts or resumes playback may inject its <video> long after the initial
  // scan (lazy players, SPA navigation). Extend the observation window instead of restarting
  // it, so a page that never plays still stops observing on schedule.
  function rearmObserver() {
    if (!observer) {
      startObserver();
      return;
    }
    const deadline = Date.now() + MUTATION_REARM_MS;
    if (deadline <= observerDeadline) return;
    observerDeadline = deadline;
    if (observerTimer !== null) clearTimeout(observerTimer);
    observerTimer = setTimeout(function () {
      observerTimer = null;
      if (observer) stopObserver();
    }, MUTATION_REARM_MS);
  }

  // --- Tab mute --------------------------------------------------------------
  // Matches the native shell's Java String.hashCode() of the tab URL so only a hash
  // crosses the extension bridge, never the page address itself.
  function urlHash(value) {
    let hash = 0;
    for (let i = 0; i < value.length; i++) {
      hash = (Math.imul(31, hash) + value.charCodeAt(i)) | 0;
    }
    return String(hash);
  }

  let tabMuted = false;
  const mutedByUs = new WeakSet();

  function applyTabMute() {
    let nodes;
    try {
      nodes = document.querySelectorAll("video, audio");
    } catch (e) {
      return;
    }
    for (let i = 0; i < nodes.length; i++) {
      const media = nodes[i];
      try {
        if (tabMuted) {
          if (!media.muted) {
            media.muted = true;
            mutedByUs.add(media);
          }
        } else if (mutedByUs.has(media)) {
          media.muted = false;
          mutedByUs.delete(media);
        }
      } catch (e) {
        // Ignore media elements that reject the property write.
      }
    }
  }

  try {
    const mutePort = browser.runtime.connect({ name: "hyperdm-mute:" + urlHash(location.href) });
    mutePort.onMessage.addListener(function (message) {
      if (!message || message.kind !== "setMuted") return;
      tabMuted = !!message.muted;
      applyTabMute();
    });
  } catch (e) {
    // Mute is best effort; pages still browse normally without the port.
  }
  document.addEventListener("play", applyTabMute, true);
  try {
    const muteObserver = new MutationObserver(function () {
      if (tabMuted) applyTabMute();
    });
    muteObserver.observe(document.documentElement || document, {
      childList: true,
      subtree: true,
    });
  } catch (e) {
    // Ignore observation failures on unusual documents.
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", scan, { once: true });
  } else {
    scan();
  }
  window.addEventListener("pageshow", scan);
  window.addEventListener("load", scan, { once: true });
  try {
    if (browser.runtime && browser.runtime.onMessage) {
      browser.runtime.onMessage.addListener(function (message) {
        if (message && message.kind === "rescanMedia") {
          reported.clear();
          scan();
        }
      });
    }
  } catch (e) {
    // Ignore if runtime messaging is unavailable.
  }
  startObserver();
  document.addEventListener("play", rearmObserver, true);
  document.addEventListener("playing", rearmObserver, true);
})();
