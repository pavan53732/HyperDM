// Userscript content-script host for HyperDM (catalog 2.14.1-2.14.10).
//
// Strict-CSP safe, matching the conventions of translate.js:
// - no eval / new Function / innerHTML / inline event handlers / inline style attributes;
// - no page-context access (no unsafeWindow, no wrappedJSObject, no page messaging);
// - no network access of its own: every GM call is forwarded to the app as a protocol
//   message and only performed after GmPermissionGate authorization on the Kotlin side;
// - the GM bridge exposes ONLY the API names the engine listed for this script in the inject
//   command, intersected with the closed allowlist below.
//
// IMPORTANT EXECUTION CONTRACT: this file never compiles or evaluates a script string. Running
// the userscript body requires a script executor supplied by the embedding app (a content-script
// principal that is allowed to run extension code, e.g. a WebExtension content_security_policy
// with 'unsafe-eval' or a background-side tabs.executeScript). The host calls
// `globalThis.__hyperdmUserscriptExecutor(request)` when it is a function and otherwise reports
// `script.error` with `executor_unavailable`, so a missing executor fails closed and never runs
// the script in the page principal.
//
// request = {
//   scriptId: string,
//   code: string,                 // full userscript source, metadata header included
//   requires: [{ url, code }],    // only declared @require bodies the app supplied and verified
//   api: { [apiName]: Function }, // authorized GM API functions (may return Promises)
//   console: { log, info, warn, error, debug },
//   metadata: null                // GM_info is bridged as a call; no metadata is embedded here
// }
//
// The executor must run `code` inside a function scope that receives `api` and `console` as the
// only injected globals (for example by wrapping the source with a parameter list built from
// Object.keys(api) and prepending the concatenated `requires[].code`). It must not expose the
// page's window or unsafeWindow to the script.

(function () {
  'use strict';

  if (globalThis.__hyperdmUserscriptHostLoaded) return;
  globalThis.__hyperdmUserscriptHostLoaded = true;

  var PROTOCOL_VERSION = 1;
  var ENVELOPE_KIND = 'userscript';
  var PORT_NAME = 'userscript';

  var SCRIPT_ID_PATTERN = /^[A-Za-z0-9._-]{1,64}$/;
  var CALL_ID_PATTERN = /^[A-Za-z0-9._-]{1,32}$/;
  var API_NAME_PATTERN = /^[A-Za-z0-9_.]{1,64}$/;

  var MAX_SCRIPTS = 64;
  var MAX_LOG_CHARS = 2048;
  var MAX_ERROR_CHARS = 512;
  var MAX_CODE_CHARS = 5 * 1024 * 1024;
  var MAX_REQUIRE_CHARS = 1024 * 1024;
  var MAX_REQUIRE_ENTRIES = 64;
  var MAX_RESOURCE_NAMES = 64;
  var MAX_STYLE_CHARS = 256 * 1024;
  var MAX_OUTBOX = 128;
  var RECONNECT_DELAY_MS = 2000;
  var DEFAULT_CALL_TIMEOUT_MS = 10000;
  var DEFAULT_NETWORK_TIMEOUT_MS = 60000;
  var DEFAULT_MAX_IN_FLIGHT = 32;

  // Closed allowlist mirrored from GmApi (W14-02). A name must be both listed here and named
  // in the inject command's `apis` array to be exposed; anything else is never bridged.
  var ALLOWED_APIS = {
    GM_getValue: true,
    GM_setValue: true,
    GM_deleteValue: true,
    GM_listValues: true,
    GM_addStyle: true,
    GM_log: true,
    GM_info: true,
    GM_registerMenuCommand: true,
    GM_unregisterMenuCommand: true,
    GM_getResourceText: true,
    GM_getResourceURL: true,
    GM_xmlhttpRequest: true
  };

  var port = null;
  var reconnectTimer = null;
  var outbox = [];
  var scripts = new Map();
  var hostReady = false;
  var topFrame = false;

  try {
    topFrame = window.top === window;
  } catch (_) {
    topFrame = false;
  }

  // -----------------------------------------------------------------------------------------
  // Channel
  // -----------------------------------------------------------------------------------------

  function rawSend(message) {
    if (!port) return false;
    try {
      port.postMessage({ kind: ENVELOPE_KIND, message: message });
      return true;
    } catch (_) {
      port = null;
      return false;
    }
  }

  function send(message) {
    if (rawSend(message)) {
      if (outbox.length) flushOutbox();
      return;
    }
    if (outbox.length < MAX_OUTBOX) outbox.push(message);
  }

  function flushOutbox() {
    while (outbox.length && port) {
      var next = outbox.shift();
      if (!rawSend(next)) {
        outbox.unshift(next);
        return;
      }
    }
  }

  function sendError(scriptId, text) {
    send({
      v: PROTOCOL_VERSION,
      type: 'script.error',
      scriptId: scriptId,
      message: clip(text, MAX_ERROR_CHARS)
    });
  }

  function sendLog(scriptId, level, text) {
    send({
      v: PROTOCOL_VERSION,
      type: 'log',
      scriptId: scriptId,
      level: level,
      message: clip(text, MAX_LOG_CHARS)
    });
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
    if (!hostReady) {
      hostReady = true;
      send({ v: PROTOCOL_VERSION, type: 'host.ready', topFrame: topFrame });
    }
    flushOutbox();
  }

  function scheduleReconnect() {
    if (reconnectTimer !== null) return;
    reconnectTimer = setTimeout(function () {
      reconnectTimer = null;
      connect();
    }, RECONNECT_DELAY_MS);
  }

  // -----------------------------------------------------------------------------------------
  // Bounded helpers
  // -----------------------------------------------------------------------------------------

  function clip(value, max) {
    var text = typeof value === 'string' ? value : String(value === undefined ? '' : value);
    if (text.length <= max) return text;
    return text.slice(0, max - 1) + '…';
  }

  function formatArgs(args) {
    var parts = [];
    for (var i = 0; i < args.length; i++) {
      var item = args[i];
      var text;
      if (typeof item === 'string') text = item;
      else if (item === null) text = 'null';
      else if (item === undefined) text = 'undefined';
      else if (typeof item === 'number' || typeof item === 'boolean') text = String(item);
      else if (item instanceof Error) text = item.name + ': ' + item.message;
      else {
        try {
          text = JSON.stringify(item);
        } catch (_) {
          text = '[object]';
        }
        if (typeof text !== 'string') text = Object.prototype.toString.call(item);
      }
      parts.push(clip(text, MAX_LOG_CHARS));
      if (parts.join(' ').length > MAX_LOG_CHARS) break;
    }
    return clip(parts.join(' '), MAX_LOG_CHARS);
  }

  function errorText(error) {
    if (!error) return 'unknown_error';
    if (typeof error === 'string') return clip(error, MAX_ERROR_CHARS);
    var name = typeof error.name === 'string' ? error.name : 'Error';
    var message = typeof error.message === 'string' ? error.message : '';
    return clip(name + ': ' + message, MAX_ERROR_CHARS);
  }

  function onDocumentReady(callback) {
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', function once() {
        document.removeEventListener('DOMContentLoaded', once);
        callback();
      });
    } else {
      callback();
    }
  }

  function onWindowLoaded(callback) {
    if (document.readyState === 'complete') {
      setTimeout(callback, 0);
      return;
    }
    window.addEventListener('load', function once() {
      window.removeEventListener('load', once);
      setTimeout(callback, 0);
    });
  }

  // Applies @run-at timing: the engine may send an inject command before the target phase of
  // this document is reached.
  function whenReady(phase, callback) {
    if (phase === 'document-start') {
      callback();
      return;
    }
    if (phase === 'document-body') {
      if (document.body) {
        callback();
        return;
      }
      onDocumentReady(callback);
      return;
    }
    if (phase === 'document-end') {
      onDocumentReady(callback);
      return;
    }
    onWindowLoaded(callback);
  }

  // -----------------------------------------------------------------------------------------
  // GM bridge
  // -----------------------------------------------------------------------------------------

  function optionsOf(injection) {
    var source = injection && typeof injection.options === 'object' && injection.options !== null
      ? injection.options
      : {};
    var callTimeout = typeof source.callTimeoutMs === 'number' && source.callTimeoutMs >= 500
      ? source.callTimeoutMs
      : DEFAULT_CALL_TIMEOUT_MS;
    var networkTimeout = typeof source.networkTimeoutMs === 'number' && source.networkTimeoutMs >= 500
      ? source.networkTimeoutMs
      : DEFAULT_NETWORK_TIMEOUT_MS;
    var maxInFlight = typeof source.maxInFlightCalls === 'number' && source.maxInFlightCalls >= 1
      ? source.maxInFlightCalls
      : DEFAULT_MAX_IN_FLIGHT;
    return {
      callTimeoutMs: callTimeout,
      networkTimeoutMs: networkTimeout,
      maxInFlightCalls: maxInFlight
    };
  }

  function pendingCount(state) {
    var count = 0;
    for (var key in state.pending) {
      if (Object.prototype.hasOwnProperty.call(state.pending, key)) count++;
    }
    return count;
  }

  function failAllPending(state, code) {
    for (var key in state.pending) {
      if (!Object.prototype.hasOwnProperty.call(state.pending, key)) continue;
      var pending = state.pending[key];
      try {
        clearTimeout(pending.timer);
      } catch (_) {
        // No timer to clear.
      }
      try {
        pending.reject(new Error(code));
      } catch (_) {
        // A rejection with no handler must not break tear-down.
      }
    }
    state.pending = {};
  }

  function gmCall(state, api, args, timeoutMs) {
    return new Promise(function (resolve, reject) {
      if (state.stopped) {
        reject(new Error('script_unavailable: script was removed'));
        return;
      }
      if (!state.api[api]) {
        reject(new Error('denied: API is not bridged for this script'));
        return;
      }
      if (pendingCount(state) >= state.options.maxInFlightCalls) {
        reject(new Error('busy: too many in-flight GM calls'));
        return;
      }
      state.callSeq++;
      var callId = 'c' + state.callSeq;
      var timer = setTimeout(function () {
        if (!state.pending[callId]) return;
        delete state.pending[callId];
        reject(new Error('timeout: no response from the app'));
      }, timeoutMs);
      state.pending[callId] = { resolve: resolve, reject: reject, timer: timer };
      send({
        v: PROTOCOL_VERSION,
        type: 'gm.call',
        scriptId: state.scriptId,
        callId: callId,
        api: api,
        args: args
      });
    });
  }

  function applyStyle(state, token, css) {
    try {
      var element = document.createElement('style');
      element.setAttribute('data-hyperdm-userscript', state.scriptId);
      element.setAttribute('data-hyperdm-style-token', clip(token, 128));
      element.textContent = css;
      var parent = document.head || document.documentElement;
      if (!parent) return;
      parent.appendChild(element);
      state.styles.push(element);
    } catch (_) {
      // A blocked style element must not break the script.
    }
  }

  function buildBridge(state, name) {
    switch (name) {
      case 'GM_getValue':
        return function (key, defaultValue) {
          var args = { key: clip(key, 256) };
          if (defaultValue !== undefined && defaultValue !== null) {
            args.defaultValue = clip(defaultValue, 65536);
          }
          return gmCall(state, name, args, state.options.callTimeoutMs);
        };
      case 'GM_setValue':
        return function (key, value) {
          return gmCall(state, name, {
            key: clip(key, 256),
            value: clip(value, 262144)
          }, state.options.callTimeoutMs);
        };
      case 'GM_deleteValue':
        return function (key) {
          return gmCall(state, name, { key: clip(key, 256) }, state.options.callTimeoutMs);
        };
      case 'GM_listValues':
        return function () {
          return gmCall(state, name, {}, state.options.callTimeoutMs);
        };
      case 'GM_addStyle':
        return function (css) {
          var text = clip(css, MAX_STYLE_CHARS);
          return gmCall(state, name, { css: text }, state.options.callTimeoutMs)
            .then(function (token) {
              applyStyle(state, String(token), text);
              return token;
            });
        };
      case 'GM_log':
        return function (message) {
          return gmCall(state, name, { value: clip(message, MAX_LOG_CHARS) }, state.options.callTimeoutMs);
        };
      case 'GM_info':
        return function () {
          return gmCall(state, name, {}, state.options.callTimeoutMs);
        };
      case 'GM_registerMenuCommand':
        return function (caption, callback, accessKey) {
          var args = { caption: clip(caption, 128) };
          if (typeof accessKey === 'string' && accessKey.length === 1) {
            args.accessKey = accessKey;
          }
          return gmCall(state, name, args, state.options.callTimeoutMs).then(function (commandId) {
            if (typeof callback === 'function') {
              state.menu.set(String(commandId), callback);
            }
            return commandId;
          });
        };
      case 'GM_unregisterMenuCommand':
        return function (commandId) {
          return gmCall(state, name, { commandId: clip(commandId, 32) }, state.options.callTimeoutMs)
            .then(function (result) {
              state.menu.delete(String(commandId));
              return result;
            });
        };
      case 'GM_getResourceText':
        return function (resourceName) {
          return gmCall(state, name, { resourceName: clip(resourceName, 128) }, state.options.callTimeoutMs);
        };
      case 'GM_getResourceURL':
        return function (resourceName) {
          return gmCall(state, name, { resourceName: clip(resourceName, 128) }, state.options.callTimeoutMs);
        };
      case 'GM_xmlhttpRequest':
        return function (details) {
          var request = details && typeof details === 'object' ? details : {};
          var url = typeof request.url === 'string' ? request.url : '';
          var method = typeof request.method === 'string' ? request.method.toUpperCase() : 'GET';
          return gmCall(state, name, {
            url: clip(url, 4096),
            method: clip(method, 16)
          }, state.options.networkTimeoutMs);
        };
      default:
        return null;
    }
  }

  function buildApi(state, apiNames) {
    var api = {};
    for (var i = 0; i < apiNames.length; i++) {
      var name = apiNames[i];
      if (typeof name !== 'string' || !API_NAME_PATTERN.test(name)) continue;
      if (ALLOWED_APIS[name] !== true) continue;
      if (Object.prototype.hasOwnProperty.call(api, name)) continue;
      var fn = buildBridge(state, name);
      if (typeof fn === 'function') api[name] = fn;
    }
    return api;
  }

  function makeConsole(state) {
    function emitter(level) {
      return function () {
        sendLog(state.scriptId, level, formatArgs(arguments));
      };
    }
    return {
      log: emitter('log'),
      info: emitter('info'),
      warn: emitter('warn'),
      error: emitter('error'),
      debug: emitter('debug')
    };
  }

  function execute(state) {
    if (state.stopped) return;
    var executor = globalThis.__hyperdmUserscriptExecutor;
    if (typeof executor !== 'function') {
      sendError(state.scriptId, 'executor_unavailable: no CSP-safe script executor is installed');
      send({ v: PROTOCOL_VERSION, type: 'script.stopped', scriptId: state.scriptId });
      return;
    }
    state.started = true;
    send({ v: PROTOCOL_VERSION, type: 'script.started', scriptId: state.scriptId });
    var consoleLike = makeConsole(state);
    var result;
    try {
      result = executor({
        scriptId: state.scriptId,
        code: state.injection.code,
        requires: state.injection.requires,
        api: state.api,
        console: consoleLike,
        metadata: null
      });
    } catch (error) {
      sendError(state.scriptId, errorText(error));
      send({ v: PROTOCOL_VERSION, type: 'script.stopped', scriptId: state.scriptId });
      return;
    }
    if (result && typeof result.then === 'function') {
      result.then(function () {
        if (state.stopped) return;
        send({ v: PROTOCOL_VERSION, type: 'script.stopped', scriptId: state.scriptId });
      }, function (error) {
        if (state.stopped) return;
        sendError(state.scriptId, errorText(error));
        send({ v: PROTOCOL_VERSION, type: 'script.stopped', scriptId: state.scriptId });
      });
    } else {
      send({ v: PROTOCOL_VERSION, type: 'script.stopped', scriptId: state.scriptId });
    }
  }

  // -----------------------------------------------------------------------------------------
  // Script state handling
  // -----------------------------------------------------------------------------------------

  function teardown(scriptId, code) {
    var state = scripts.get(scriptId);
    if (!state) return;
    state.stopped = true;
    failAllPending(state, code || 'script_unavailable: script was removed');
    for (var i = 0; i < state.styles.length; i++) {
      var element = state.styles[i];
      try {
        if (element && element.parentNode) element.parentNode.removeChild(element);
      } catch (_) {
        // A detached style element needs no removal.
      }
    }
    state.styles = [];
    state.menu.clear();
    scripts.delete(scriptId);
  }

  function teardownAll(code) {
    var ids = [];
    scripts.forEach(function (_state, scriptId) {
      ids.push(scriptId);
    });
    for (var i = 0; i < ids.length; i++) teardown(ids[i], code);
  }

  function normalizeRequires(raw) {
    var out = [];
    if (!Array.isArray(raw)) return out;
    for (var i = 0; i < raw.length && out.length < MAX_REQUIRE_ENTRIES; i++) {
      var entry = raw[i];
      if (!entry || typeof entry !== 'object') continue;
      if (typeof entry.url !== 'string' || typeof entry.code !== 'string') continue;
      if (entry.code.length > MAX_REQUIRE_CHARS) continue;
      out.push({ url: clip(entry.url, 4096), code: entry.code });
    }
    return out;
  }

  function normalizeNames(raw, max, pattern) {
    var out = [];
    if (!Array.isArray(raw)) return out;
    for (var i = 0; i < raw.length && out.length < max; i++) {
      var item = raw[i];
      if (typeof item !== 'string') continue;
      if (pattern && !pattern.test(item)) continue;
      if (out.indexOf(item) !== -1) continue;
      out.push(item);
    }
    return out;
  }

  function handleInject(message) {
    var scriptId = typeof message.scriptId === 'string' ? message.scriptId : '';
    if (!SCRIPT_ID_PATTERN.test(scriptId)) return;
    if (typeof message.code !== 'string' || message.code.length === 0 || message.code.length > MAX_CODE_CHARS) {
      sendError(scriptId, 'invalid_inject: script source is missing or oversized');
      return;
    }
    if (scripts.size >= MAX_SCRIPTS) {
      sendError(scriptId, 'script_limit: too many scripts in this document');
      return;
    }
    if (scripts.has(scriptId)) teardown(scriptId, 'script_unavailable: script was replaced');

    var injection = {
      scriptId: scriptId,
      code: message.code,
      requires: normalizeRequires(message.requires),
      resourceNames: normalizeNames(message.resources, MAX_RESOURCE_NAMES, null),
      allowedApiNames: normalizeNames(message.apis, 16, API_NAME_PATTERN),
      phase: typeof message.phase === 'string' ? message.phase : 'document-idle',
      lateAttach: message.lateAttach === true
    };
    var state = {
      scriptId: scriptId,
      injection: injection,
      options: optionsOf({ options: message.options }),
      api: {},
      pending: {},
      callSeq: 0,
      menu: new Map(),
      styles: [],
      started: false,
      stopped: false
    };
    state.api = buildApi(state, injection.allowedApiNames);
    scripts.set(scriptId, state);
    whenReady(injection.phase, function () {
      if (state.stopped) return;
      execute(state);
    });
  }

  function handleRemove(message) {
    var scriptId = typeof message.scriptId === 'string' ? message.scriptId : '';
    if (!SCRIPT_ID_PATTERN.test(scriptId)) return;
    teardown(scriptId, 'script_unavailable: script was removed');
  }

  function handleClear() {
    teardownAll('script_unavailable: scripts were cleared');
  }

  function handleMenuInvoke(message) {
    var scriptId = typeof message.scriptId === 'string' ? message.scriptId : '';
    var commandId = typeof message.commandId === 'string' ? message.commandId : '';
    if (!SCRIPT_ID_PATTERN.test(scriptId) || !CALL_ID_PATTERN.test(commandId)) return;
    var state = scripts.get(scriptId);
    if (!state || state.stopped) return;
    var callback = state.menu.get(commandId);
    if (typeof callback !== 'function') return;
    try {
      callback({ commandId: commandId });
    } catch (error) {
      sendError(scriptId, errorText(error));
    }
  }

  function handleGmResult(message) {
    var scriptId = typeof message.scriptId === 'string' ? message.scriptId : '';
    var callId = typeof message.callId === 'string' ? message.callId : '';
    if (!SCRIPT_ID_PATTERN.test(scriptId) || !CALL_ID_PATTERN.test(callId)) return;
    var state = scripts.get(scriptId);
    if (!state) return;
    var pending = state.pending[callId];
    if (!pending) return;
    clearTimeout(pending.timer);
    delete state.pending[callId];
    if (message.ok === true) {
      pending.resolve(message.value === undefined ? null : message.value);
      return;
    }
    var failure = message.error && typeof message.error === 'object' ? message.error : {};
    var code = typeof failure.code === 'string' ? clip(failure.code, 32) : 'denied';
    var detail = typeof failure.detail === 'string' ? clip(failure.detail, 256) : 'call refused';
    pending.reject(new Error(code + ': ' + detail));
  }

  function handleEnvelope(envelope) {
    if (!envelope || typeof envelope !== 'object') return;
    if (envelope.kind !== ENVELOPE_KIND) return;
    var message = envelope.message;
    if (!message || typeof message !== 'object') return;
    if (message.v !== PROTOCOL_VERSION) return;
    switch (message.type) {
      case 'inject':
        handleInject(message);
        break;
      case 'remove':
        handleRemove(message);
        break;
      case 'clear':
        handleClear();
        break;
      case 'menu.invoke':
        handleMenuInvoke(message);
        break;
      case 'gm.result':
        handleGmResult(message);
        break;
      case 'ping':
        if (typeof message.requestId === 'string' && CALL_ID_PATTERN.test(message.requestId)) {
          send({ v: PROTOCOL_VERSION, type: 'host.pong', requestId: message.requestId });
        }
        break;
      default:
        break;
    }
  }

  // Exposed for the embedding app and for static inspection only; not reachable from a script.
  globalThis.__hyperdmUserscriptHost = {
    version: PROTOCOL_VERSION,
    portName: PORT_NAME,
    allowedApiNames: Object.keys(ALLOWED_APIS),
    isScriptRunning: function (scriptId) {
      var state = scripts.get(scriptId);
      return !!state && !state.stopped;
    },
    stopAll: function () {
      teardownAll('script_unavailable: stopped by the app');
    }
  };

  connect();
})();
