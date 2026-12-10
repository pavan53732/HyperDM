// Enumerates media declared in the page DOM and forwards it to the background script.
// Reads only media element attributes (src/currentSrc/type) and og:video metadata.
// It never reads page text, titles, forms, storage, cookies or headers.

(function () {
  const MAX_URLS = 32;
  const MAX_URL_LENGTH = 2048;
  const reported = new Set();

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

  function report(url, element, contentType) {
    if (!url || reported.has(url) || reported.size >= MAX_URLS) return;
    reported.add(url);
    try {
      browser.runtime.sendMessage({
        kind: "pageMedia",
        url: url,
        contentType: contentType || null,
        element: element,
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

  function scan() {
    for (const video of document.querySelectorAll("video")) {
      reportElement(video, "video");
      for (const source of video.querySelectorAll("source")) reportElement(source, "source");
    }
    for (const audio of document.querySelectorAll("audio")) {
      reportElement(audio, "audio");
      for (const source of audio.querySelectorAll("source")) reportElement(source, "source");
    }
    const ogVideo = document.querySelectorAll(
      'meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]'
    );
    for (const meta of ogVideo) {
      report(absoluteHttpUrl(meta.getAttribute("content")), "og:video", meta.getAttribute("type"));
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", scan, { once: true });
  } else {
    scan();
  }
  window.addEventListener("pageshow", scan);
  window.addEventListener("load", scan, { once: true });
})();
