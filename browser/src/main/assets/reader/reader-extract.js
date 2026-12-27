// Reader mode page grabber (2.1.16). Loaded only in the top frame, on demand.
//
// Faithful to the existing extension conventions: a strict-mode IIFE with no eval, no inline
// script, no network access and no storage reads. It reads page text only when the user asks for
// Reader mode or read-aloud, reports plain-text blocks (never HTML) so native rebuilds the
// Reader view from an allowlist, and never sends the page URL, cookies, form values or headers.
//
// Entry point:
//   globalThis.__hyperdmReaderExtract(requestId) -> Promise<result> (also posts the result to the
//   extension background as { kind: "readerResult", type: "reader-extract-result", ... }).
//
// Native side: browser/src/main/kotlin/com/hyperdm/browser/reader/ReaderBridgeProtocol.kt

(function () {
  "use strict";

  const MAX_ELEMENTS = 40000;
  const MAX_BLOCKS = 500;
  const MAX_BLOCK_CHARS = 4000;
  const MAX_TOTAL_CHARS = 200000;
  const MAX_ATTR_CHARS = 400;
  const TIME_BUDGET_MS = 1500;
  const MIN_BLOCK_CHARS = 25;

  const BLOCK_TAGS = new Set([
    "p", "pre", "blockquote", "li", "figcaption", "h1", "h2", "h3", "h4", "h5", "h6",
  ]);
  const CONTAINER_TAGS = new Set([
    "div", "section", "article", "main", "td", "th", "figure", "details", "center", "dd", "dt",
  ]);
  const SKIP_TAGS = new Set([
    "script", "style", "noscript", "template", "svg", "canvas", "nav", "aside", "footer",
    "header", "form", "button", "select", "textarea", "option", "input", "iframe", "audio",
    "video", "object", "embed", "dialog", "menu", "head",
  ]);
  const BLOCKISH_TAGS = new Set([
    "address", "article", "aside", "blockquote", "center", "details", "dialog", "dd", "div",
    "dl", "dt", "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4",
    "h5", "h6", "header", "hgroup", "hr", "li", "main", "menu", "nav", "ol", "p", "pre",
    "section", "summary", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "ul",
    "nav", "aside", "footer", "header", "button", "select", "textarea", "iframe", "audio",
    "video", "object", "embed", "menu",
  ]);
  const BOILERPLATE_TOKENS = new Set([
    "ad", "ads", "advert", "adverts", "advertisement", "advertising", "banner", "breadcrumb",
    "breadcrumbs", "comment", "comments", "disqus", "footer", "header", "menu", "nav",
    "navbar", "navigation", "newsletter", "pagination", "pager", "popup", "promo", "related",
    "share", "sharing", "sidebar", "social", "sponsor", "sponsored", "subscribe", "tags",
    "toolbar", "cookie", "consent", "modal", "widget", "recommend", "recommended", "outbrain",
    "taboola", "masthead", "login", "signup", "skip", "skiplink",
  ]);
  const BOILERPLATE_ROLES = new Set([
    "navigation", "banner", "contentinfo", "complementary", "search", "dialog", "menu",
    "menubar", "toolbar",
  ]);
  const AUTHOR_TOKENS = new Set(["author", "byline", "writer", "posted-by", "post-author"]);
  const TOKEN_SPLIT = /[^a-z0-9]+/;

  function clip(value, max) {
    if (typeof value !== "string") return "";
    const normalized = value.replace(/\s+/g, " ").trim();
    return normalized.length > max ? normalized.slice(0, max) : normalized;
  }

  function tokensOf(el) {
    let raw = "";
    try {
      if (el.className && typeof el.className === "string") raw += el.className + " ";
      if (el.id) raw += el.id;
    } catch (e) {
      return [];
    }
    if (!raw.trim()) return [];
    const out = [];
    const parts = raw.toLowerCase().split(TOKEN_SPLIT);
    for (let i = 0; i < parts.length; i++) if (parts[i]) out.push(parts[i]);
    return out;
  }

  function hasBoilerplateToken(el) {
    const tokens = tokensOf(el);
    for (let i = 0; i < tokens.length; i++) if (BOILERPLATE_TOKENS.has(tokens[i])) return true;
    return false;
  }

  function isHidden(el) {
    try {
      if (el.hidden === true) return true;
      if (el.getAttribute("aria-hidden") === "true") return true;
      const style = (el.getAttribute("style") || "").toLowerCase().replace(/\s+/g, "");
      if (style.indexOf("display:none") !== -1 || style.indexOf("visibility:hidden") !== -1) return true;
    } catch (e) {
      // ignore
    }
    return false;
  }

  function isBoilerplate(el) {
    if (SKIP_TAGS.has(el.tagName ? el.tagName.toLowerCase() : "")) return true;
    const role = (el.getAttribute("role") || "").toLowerCase();
    if (role && BOILERPLATE_ROLES.has(role)) return true;
    if (isHidden(el)) return true;
    return hasBoilerplateToken(el);
  }

  function tagOf(el) {
    return el.tagName ? el.tagName.toLowerCase() : "";
  }

  function hasBlockChildren(el) {
    const children = el.children;
    if (!children) return false;
    const limit = Math.min(children.length, 512);
    for (let i = 0; i < limit; i++) {
      if (BLOCKISH_TAGS.has(tagOf(children[i]))) return true;
    }
    return false;
  }

  function inlineText(el) {
    let text = "";
    try {
      text = el.innerText || el.textContent || "";
    } catch (e) {
      text = "";
    }
    return clip(text, MAX_BLOCK_CHARS * 4);
  }

  function linkTextLength(el) {
    let total = 0;
    try {
      const links = el.getElementsByTagName("a");
      const limit = Math.min(links.length, 200);
      for (let i = 0; i < limit; i++) total += clip(links[i].textContent || "", MAX_BLOCK_CHARS).length;
    } catch (e) {
      return 0;
    }
    return total;
  }

  function isLinkHeavy(text, linkLen) {
    if (!text.length) return true;
    return linkLen / text.length > (text.length < 80 ? 0.7 : 0.5);
  }

  function collectElements(root, budget) {
    const out = [];
    const stack = [root];
    while (stack.length && out.length < MAX_ELEMENTS && Date.now() < budget) {
      const el = stack.pop();
      if (!el || el.nodeType !== 1) continue;
      out.push(el);
      const children = el.children;
      if (!children) continue;
      for (let i = children.length - 1; i >= 0; i--) stack.push(children[i]);
    }
    return out;
  }

  function discoverMetadata(all) {
    let ogTitle = "";
    let twitterTitle = "";
    let docTitle = "";
    let siteName = "";
    let authorAttr = "";
    let authorText = "";
    let published = "";
    let timeAttr = "";
    let timeText = "";
    for (let i = 0; i < all.length; i++) {
      const el = all[i];
      const tag = tagOf(el);
      if (tag === "title" && !docTitle) {
        docTitle = clip(el.textContent || "", 300);
      } else if (tag === "meta") {
        let key = "";
        try {
          key = (el.getAttribute("property") || el.getAttribute("name") || el.getAttribute("itemprop") || "").toLowerCase();
        } catch (e) {
          continue;
        }
        let content = "";
        try {
          content = clip(el.getAttribute("content") || "", 300);
        } catch (e) {
          content = "";
        }
        if (!content || content.length > MAX_ATTR_CHARS) continue;
        if (key === "og:title" && !ogTitle) ogTitle = content;
        else if (key === "twitter:title" && !twitterTitle) twitterTitle = content;
        else if ((key === "og:site_name" || key === "application-name") && !siteName) siteName = content;
        else if ((key === "author" || key === "article:author" || key === "og:article:author") && !authorAttr && content.indexOf("http") !== 0) authorAttr = content;
        else if ((key === "article:published_time" || key === "og:article:published_time" || key === "datepublished" || key === "pubdate") && !published) published = content;
      } else if (tag === "time") {
        let dt = "";
        try {
          dt = clip(el.getAttribute("datetime") || "", 80);
        } catch (e) {
          dt = "";
        }
        if (!timeAttr && dt) timeAttr = dt;
        if (!timeText) timeText = clip(el.textContent || "", 80);
      } else if (AUTHOR_TOKENS.size && (tag === "a" || tag === "span" || tag === "p" || tag === "div" || tag === "address")) {
        if (authorText && (timeAttr || timeText)) continue;
        let rel = "";
        let itemprop = "";
        try {
          rel = (el.getAttribute("rel") || "").toLowerCase();
          itemprop = (el.getAttribute("itemprop") || "").toLowerCase();
        } catch (e) {
          continue;
        }
        const tokens = tokensOf(el);
        let isAuthor = rel.split(" ").indexOf("author") !== -1 || itemprop === "author";
        for (let t = 0; !isAuthor && t < tokens.length; t++) if (AUTHOR_TOKENS.has(tokens[t])) isAuthor = true;
        if (!isAuthor) continue;
        const candidate = clip(el.textContent || "", 120);
        if (candidate && !authorText) authorText = candidate;
      }
    }
    return {
      title: ogTitle || twitterTitle || docTitle,
      byline: authorAttr || authorText,
      siteName: siteName,
      publishedTime: published || timeAttr || timeText,
    };
  }

  function blockKindOf(tag) {
    if (tag === "p" || tag === "figcaption") return "p";
    if (tag === "blockquote") return "quote";
    if (tag === "pre") return "code";
    if (tag === "li") return "li";
    if (tag === "h1" || tag === "h2" || tag === "h3" || tag === "h4" || tag === "h5" || tag === "h6") return tag;
    return "";
  }

  function extract(root) {
    const blocks = [];
    let totalChars = 0;
    const budget = Date.now() + TIME_BUDGET_MS;

    function push(kind, rawText) {
      if (blocks.length >= MAX_BLOCKS || totalChars >= MAX_TOTAL_CHARS) return;
      const text = clip(rawText, MAX_BLOCK_CHARS);
      if (!text) return;
      blocks.push({ k: kind, t: text });
      totalChars += text.length;
    }

    function walk(el, depth, isRoot) {
      if (!el || depth > 64 || Date.now() > budget) return;
      if (blocks.length >= MAX_BLOCKS || totalChars >= MAX_TOTAL_CHARS) return;
      const tag = tagOf(el);
      if (SKIP_TAGS.has(tag)) return;
      if (!isRoot && isBoilerplate(el)) return;

      const kind = blockKindOf(tag);
      if (kind) {
        const text = tag === "li" ? clip(el.innerText || el.textContent || "", MAX_BLOCK_CHARS) : inlineText(el);
        if (text) push(kind, text);
        return;
      }
      if (hasBlockChildren(el)) {
        const children = el.children;
        const limit = Math.min(children.length, 400);
        for (let i = 0; i < limit; i++) walk(children[i], depth + 1, false);
        return;
      }
      if (CONTAINER_TAGS.has(tag)) {
        const text = clip(el.innerText || el.textContent || "", MAX_BLOCK_CHARS);
        if (text.length >= MIN_BLOCK_CHARS && !isLinkHeavy(text, linkTextLength(el))) push("p", text);
      }
    }

    walk(root, 0, true);
    return blocks;
  }

  function post(message) {
    try {
      if (typeof browser !== "undefined" && browser.runtime && browser.runtime.sendMessage) {
        browser.runtime.sendMessage(message);
      }
    } catch (e) {
      // The extension can be reloaded while a page is still open; ignore.
    }
  }

  function result(requestId, ok, payload) {
    const base = { kind: "readerResult", type: "reader-extract-result", v: 1, id: requestId || "", ok: ok };
    if (!ok) {
      base.errorId = payload || "malformed";
      return base;
    }
    base.title = payload.title || "";
    base.byline = payload.byline || "";
    base.siteName = payload.siteName || "";
    base.publishedTime = payload.publishedTime || "";
    base.host = payload.host || "";
    base.blocks = payload.blocks || [];
    return base;
  }

  function extractNow(requestId) {
    let root = null;
    try {
      root = document.body || document.documentElement;
    } catch (e) {
      root = null;
    }
    if (!root) return result(requestId, false, "empty-input");
    let blocks = [];
    try {
      blocks = extract(root);
    } catch (e) {
      return result(requestId, false, "malformed");
    }
    if (!blocks.length) return result(requestId, false, "no-content");
    let all = [];
    try {
      all = collectElements(root, Date.now() + TIME_BUDGET_MS);
    } catch (e) {
      all = [];
    }
    const meta = discoverMetadata(all);
    let host = "";
    try {
      host = (location.hostname || "").toLowerCase().slice(0, 253);
    } catch (e) {
      host = "";
    }
    return result(requestId, true, {
      title: meta.title,
      byline: meta.byline,
      siteName: meta.siteName || host,
      publishedTime: meta.publishedTime,
      host: host,
      blocks: blocks,
    });
  }

  function run(requestId) {
    const id = typeof requestId === "string" ? requestId.slice(0, 128) : "";
    let reply;
    try {
      reply = extractNow(id);
    } catch (e) {
      reply = result(id, false, "malformed");
    }
    post(reply);
    return reply;
  }

  try {
    globalThis.__hyperdmReaderExtract = run;
  } catch (e) {
    // Sandboxed frames may not allow globals; execution via executeScript still works.
  }
  return run;
})();
