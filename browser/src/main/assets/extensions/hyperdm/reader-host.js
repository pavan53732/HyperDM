// Reader mode native port host for HyperDM (2.1.16).
//
// Strict-CSP safe, matching the conventions of translate.js and userscript-host.js:
// - no eval / new Function / innerHTML / inline event handlers / inline style attributes;
// - no network access of its own;
// - no page-context access (no unsafeWindow, no wrappedJSObject).
//
// The pinned GeckoView 161 exposes no JavaScript evaluation API, so Reader mode cannot evaluate
// an expression in the page and read its value back. Instead this content script opens a native
// `reader` port once, waits for a `reader-extract-request` envelope, invokes the extractor that
// reader-extract.js installed on the global, and posts the extractor's own reply back on the same
// port. The reply already carries the matching request id, so native correlates it.
//
// The extractor reports plain-text blocks only; this host never inspects, logs, rewrites or
// forwards page markup, URLs, cookies or form values. A missing extractor fails closed with the
// extractor's own `malformed` error id rather than reading the page here.

(function () {
  'use strict';

  if (globalThis.__hyperdmReaderHostLoaded) return;
  globalThis.__hyperdmReaderHostLoaded = true;

  var PORT_NAME = 'reader';
  var PROTOCOL_VERSION = 1;
  var TYPE_REQUEST = 'reader-extract-request';
  var TYPE_RESULT = 'reader-extract-result';
  var MAX_ID_CHARS = 128;

  var port = null;
  var reconnectTimer = null;

  function extractor() {
    var fn = globalThis.__hyperdmReaderExtract;
    return typeof fn === 'function' ? fn : null;
  }

  // Fallback reply used only when the extractor itself is unavailable or throws. Shape matches
  // the error envelope reader-extract.js produces, so native parses it with the same code path.
  function failed(id) {
    return {
      kind: 'readerResult',
      type: TYPE_RESULT,
      v: PROTOCOL_VERSION,
      id: id,
      ok: false,
      errorId: 'malformed',
    };
  }

  function send(reply) {
    if (!port || !reply || typeof reply !== 'object') return;
    // The extractor stamps its own envelope; only a message of our contract may cross the port.
    if (reply.type !== TYPE_RESULT) return;
    if (typeof reply.v === 'number' && reply.v !== PROTOCOL_VERSION) return;
    try {
      port.postMessage(reply);
    } catch (_) {
      // A disconnected port drops the reply; native times out and keeps the page view.
    }
  }

  function handleRequest(message) {
    if (!message || typeof message !== 'object') return;
    if (message.type !== TYPE_REQUEST) return;
    if (message.v !== PROTOCOL_VERSION) return;

    var id = typeof message.id === 'string' ? message.id.slice(0, MAX_ID_CHARS) : '';
    if (!id) return;

    var fn = extractor();
    if (!fn) {
      send(failed(id));
      return;
    }

    var reply;
    try {
      reply = fn(id);
    } catch (_) {
      send(failed(id));
      return;
    }
    // The extractor is synchronous and returns the reply; tolerate a Promise-returning version
    // without blocking the port.
    if (reply && typeof reply.then === 'function') {
      reply.then(send, function () {
        send(failed(id));
      });
      return;
    }
    if (reply) {
      send(reply);
    }
  }

  function scheduleReconnect() {
    if (reconnectTimer !== null) return;
    reconnectTimer = setTimeout(function () {
      reconnectTimer = null;
      connect();
    }, 500);
  }

  function connect() {
    reconnectTimer = null;
    try {
      port = browser.runtime.connectNative('hyperdm', { name: PORT_NAME });
    } catch (_) {
      port = null;
      scheduleReconnect();
      return;
    }
    try {
      port.onMessage.addListener(handleRequest);
    } catch (_) {
      port = null;
      scheduleReconnect();
      return;
    }
    try {
      port.onDisconnect.addListener(function () {
        port = null;
        // The page is going away; do not spin a reconnect loop on unload.
        if (!document.hidden) scheduleReconnect();
      });
    } catch (_) {
      // A port without a disconnect hook still receives messages.
    }
  }

  if (typeof browser !== 'undefined' && browser.runtime && browser.runtime.connectNative) {
    if (typeof document !== 'undefined' && document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', connect, { once: true });
    } else {
      connect();
    }
  }
})();
