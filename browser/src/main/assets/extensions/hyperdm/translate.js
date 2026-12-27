// In-page DOM translation content script for HyperDM.
// Strict-CSP safe: it loads no dynamic code, parses no HTML, adds no inline attribute or
// element-level visual rules, registers no inline handlers, and performs no network access.
// It reads visible text nodes, keeps each original value in memory, and swaps only the text
// node value when translated text arrives. "Show original" restores the cached originals
// without reloading the page. Only the HyperDM native shell receives extracted text.

(function () {
  'use strict';

  if (globalThis.__hyperdmTranslateLoaded) return;
  globalThis.__hyperdmTranslateLoaded = true;

  var PROTOCOL_VERSION = 1;
  var TYPE_TRANSLATE = 'hyperdm.translate.translate';
  var TYPE_APPLY = 'hyperdm.translate.apply';
  var TYPE_RESTORE = 'hyperdm.translate.restore';
  var TYPE_BLOCKS = 'hyperdm.translate.blocks';
  var TYPE_APPLIED = 'hyperdm.translate.applied';
  var TYPE_RESTORED = 'hyperdm.translate.restored';
  var TYPE_ERROR = 'hyperdm.translate.error';

  var MAX_BLOCKS = 400;
  var MAX_BLOCK_CHARS = 8000;
  var MAX_TOTAL_CHARS = 120000;
  var MAX_TRANSLATION_CHARS = 16000;
  var REQUEST_ID_PATTERN = /^[A-Za-z0-9._-]{1,64}$/;
  var LANGUAGE_PATTERN = /^[a-z]{2,3}(-[a-z0-9]{2,8}){0,2}$/;
  var AUTO_LANGUAGE = 'auto';

  // Elements whose text is not prose and must never be translated or restored.
  var SKIP_TAGS = {
    SCRIPT: true, STYLE: true, NOSCRIPT: true, TEMPLATE: true, HEAD: true, TITLE: true,
    META: true, LINK: true, BASE: true, CODE: true, PRE: true, KBD: true, SAMP: true,
    TEXTAREA: true, INPUT: true, SELECT: true, OPTION: true, BUTTON: true, DATALIST: true,
    IFRAME: true, FRAME: true, FRAMESET: true, OBJECT: true, EMBED: true, CANVAS: true,
    SVG: true, MATH: true, VIDEO: true, AUDIO: true, MAP: true, AREA: true, PROGRESS: true,
    METER: true, PARAM: true, SOURCE: true, TRACK: true, WBR: true
  };

  var port = null;
  var reconnectTimer = null;
  var reconnectDelayMs = 2000;

  var cacheActive = false;
  var entries = [];
  var entryById = new Map();
  var blocksCache = [];
  var activeRequestId = null;

  function send(message) {
    if (!port) return;
    try {
      port.postMessage({ kind: 'translate', message: message });
    } catch (_) {
      port = null;
    }
  }

  function sendError(requestId, code) {
    var reply = { v: PROTOCOL_VERSION, type: TYPE_ERROR, code: code };
    if (requestId) reply.requestId = requestId;
    send(reply);
  }

  function sanitizeRequestId(value) {
    if (typeof value !== 'string') return null;
    var trimmed = value.trim();
    return REQUEST_ID_PATTERN.test(trimmed) ? trimmed : null;
  }

  function cleanText(value) {
    if (typeof value !== 'string') return '';
    // Control characters other than tab, newline and carriage return become spaces.
    var text = value.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]+/g, ' ');
    return text.trim();
  }

  function leadingSpace(value) {
    var match = /^\s*/.exec(value);
    return match ? match[0] : '';
  }

  function trailingSpace(value) {
    var match = /\s*$/.exec(value);
    return match ? match[0] : '';
  }

  function isSkippableElement(element) {
    if (!element || element.nodeType !== 1) return true;
    var tag = typeof element.tagName === 'string' ? element.tagName.toUpperCase() : '';
    if (SKIP_TAGS[tag]) return true;
    if (element.isContentEditable === true) return true;
    if (typeof element.closest === 'function') {
      if (element.closest('[contenteditable=""], [contenteditable="true"], [contenteditable="plaintext-only"]')) {
        return true;
      }
      if (element.closest('.notranslate, [translate="no"]')) return true;
    }
    return false;
  }

  function acceptTextNode(node) {
    if (!node || node.nodeType !== 3) return NodeFilter.FILTER_REJECT;
    var parent = node.parentElement;
    if (!parent || isSkippableElement(parent)) return NodeFilter.FILTER_REJECT;
    if (cleanText(node.nodeValue || '') === '') return NodeFilter.FILTER_REJECT;
    return NodeFilter.FILTER_ACCEPT;
  }

  function captureBlocks() {
    var captured = [];
    var capturedEntries = [];
    if (!document.body) return { blocks: captured, entries: capturedEntries };
    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, acceptTextNode, false);
    var totalChars = 0;
    var node = walker.nextNode();
    while (node && captured.length < MAX_BLOCKS) {
      var raw = node.nodeValue || '';
      var text = cleanText(raw);
      if (text !== '' && text.length <= MAX_BLOCK_CHARS) {
        if (totalChars + text.length > MAX_TOTAL_CHARS) break;
        var id = captured.length;
        captured.push({ id: id, text: text });
        capturedEntries.push({
          id: id,
          node: node,
          original: raw,
          leading: leadingSpace(raw),
          trailing: trailingSpace(raw)
        });
        totalChars += text.length;
      }
      node = walker.nextNode();
    }
    return { blocks: captured, entries: capturedEntries };
  }

  function pageLanguage() {
    var root = document.documentElement;
    if (!root || typeof root.getAttribute !== 'function') return null;
    var raw = root.getAttribute('lang');
    if (typeof raw !== 'string') return null;
    var base = raw.trim().toLowerCase().split(/[-_]/)[0];
    if (!/^[a-z]{2,3}$/.test(base)) return null;
    if (base === 'he') return 'iw';
    if (base === 'in') return 'id';
    return base;
  }

  function validLanguage(value, allowAuto) {
    if (typeof value !== 'string') return false;
    var tag = value.trim().toLowerCase();
    if (tag === AUTO_LANGUAGE) return allowAuto === true;
    return LANGUAGE_PATTERN.test(tag);
  }

  function handleTranslate(message) {
    var requestId = sanitizeRequestId(message.requestId);
    if (!requestId) {
      sendError(null, 'invalid_message');
      return;
    }
    if (!validLanguage(message.sourceLanguage, true) || !validLanguage(message.targetLanguage, false)) {
      sendError(requestId, 'unsupported_language');
      return;
    }
    if (!cacheActive) {
      var captured = captureBlocks();
      entries = captured.entries;
      entryById = new Map();
      for (var i = 0; i < entries.length; i++) entryById.set(entries[i].id, entries[i]);
      blocksCache = captured.blocks;
      cacheActive = blocksCache.length > 0;
    }
    if (!blocksCache.length || !entries.length) {
      cacheActive = false;
      activeRequestId = null;
      sendError(requestId, 'no_text');
      return;
    }
    activeRequestId = requestId;
    var reply = {
      v: PROTOCOL_VERSION,
      type: TYPE_BLOCKS,
      requestId: requestId,
      blocks: blocksCache
    };
    var language = pageLanguage();
    if (language) reply.pageLanguage = language;
    send(reply);
  }

  function handleApply(message) {
    var requestId = sanitizeRequestId(message.requestId);
    if (!requestId || requestId !== activeRequestId || !cacheActive) return;
    var list = Array.isArray(message.translations) ? message.translations : [];
    var applied = 0;
    for (var i = 0; i < list.length; i++) {
      var item = list[i];
      if (!item || typeof item !== 'object') continue;
      if (typeof item.id !== 'number' || !Number.isInteger(item.id)) continue;
      var entry = entryById.get(item.id);
      if (!entry || !entry.node) continue;
      if (typeof item.text !== 'string') continue;
      var translated = cleanText(item.text);
      if (translated === '' || translated.length > MAX_TRANSLATION_CHARS) continue;
      var next = entry.leading + translated + entry.trailing;
      try {
        if (entry.node.nodeValue !== next) {
          entry.node.nodeValue = next;
          applied++;
        }
      } catch (_) {
        // A detached or read-only node is skipped; the rest of the page still applies.
      }
    }
    send({ v: PROTOCOL_VERSION, type: TYPE_APPLIED, requestId: requestId, translatedCount: applied });
  }

  function handleRestore(message) {
    var requestId = sanitizeRequestId(message.requestId);
    if (!requestId) return;
    var restored = 0;
    if (cacheActive) {
      for (var i = 0; i < entries.length; i++) {
        var entry = entries[i];
        if (!entry || !entry.node) continue;
        try {
          if (entry.node.nodeValue !== entry.original) {
            entry.node.nodeValue = entry.original;
            restored++;
          }
        } catch (_) {
          // A detached node needs no restore.
        }
      }
    }
    entries = [];
    entryById = new Map();
    blocksCache = [];
    cacheActive = false;
    activeRequestId = null;
    send({ v: PROTOCOL_VERSION, type: TYPE_RESTORED, requestId: requestId, restoredCount: restored });
  }

  function handleEnvelope(envelope) {
    if (!envelope || typeof envelope !== 'object') return;
    if (envelope.kind !== 'translate') return;
    var message = envelope.message;
    if (!message || typeof message !== 'object') return;
    if (message.v !== PROTOCOL_VERSION) return;
    if (message.type === TYPE_TRANSLATE) handleTranslate(message);
    else if (message.type === TYPE_APPLY) handleApply(message);
    else if (message.type === TYPE_RESTORE) handleRestore(message);
  }

  function connect() {
    reconnectTimer = null;
    try {
      port = browser.runtime.connectNative('hyperdm', { name: 'translate' });
    } catch (_) {
      port = null;
      scheduleReconnect();
      return;
    }
    try {
      port.onMessage.addListener(handleEnvelope);
    } catch (_) {
      port = null;
      scheduleReconnect();
      return;
    }
    try {
      port.onDisconnect.addListener(function () {
        port = null;
        scheduleReconnect();
      });
    } catch (_) {
      // A port without a disconnect hook still receives messages.
    }
  }

  function scheduleReconnect() {
    if (reconnectTimer !== null) return;
    reconnectTimer = setTimeout(connect, reconnectDelayMs);
  }

  connect();
})();
