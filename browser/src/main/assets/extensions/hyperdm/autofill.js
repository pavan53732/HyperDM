// HyperDM autofill bridge content script (catalog 2.13.3).
//
// Detects credential form fields in the top-level HTTPS document and fills credentials the
// native HyperDM shell explicitly sends back over the `hyperdm-autofill` native port.
//
// Privacy invariants:
//  - Page text, form names, ids, labels, placeholders, URLs and cookies are never read for
//    reporting, stored, logged or sent. Only opaque script-generated ids, a classified field
//    kind ("username" | "password" | "newPassword") and a per-document random token cross the
//    bridge for detection.
//  - Typed credential values are only read inside `captureSubmission`, which runs on the form's
//    own submit event on an HTTPS top-level document, and are only ever posted to the native
//    save/update prompt as `formSubmitted` (login form) or `newPasswordSubmitted` (signup /
//    change-password form). Nothing is logged or retained by this script.
//  - "newPassword" fields are reported and captured on submit but never filled.
//  - No credential is ever offered or filled by this script on its own: fills only happen when
//    native sends an explicit `fill` message bound to this exact document token.
//
// Strict-CSP safety: no eval, no Function constructor, no string timers, no innerHTML,
// no document.write, no inline event handlers and no injected <style> or <script> elements.
(function (root, factory) {
  'use strict';
  var api = factory(root);
  if (typeof module === 'object' && module.exports) {
    module.exports = api;
  } else {
    api.install();
  }
})(typeof self !== 'undefined' ? self : globalThis, function (root) {
  'use strict';

  var PROTOCOL = 'hyperdm-autofill';
  var VERSION = 1;

  var MAX_FORMS = 8;
  var MAX_FIELDS_PER_FORM = 32;
  var MAX_TOTAL_FIELDS = 64;
  var MAX_FILL_FIELDS = 16;
  var MAX_VALUE_CHARS = 4096;
  var MAX_USERNAME_CHARS = 1024;
  var MAX_CAPTURES_PER_DOCUMENT = 8;
  var MAX_SCANNED_INPUTS = 2000;
  var SCAN_DEBOUNCE_MS = 250;
  var PORT_NAME = 'hyperdm-autofill';

  var TOKEN_RE = /^[A-Za-z0-9_-]{16,64}$/;
  var REQUEST_RE = /^[A-Za-z0-9_-]{1,64}$/;
  var ID_RE = /^[A-Za-z0-9_-]{1,32}$/;

  var KIND_USERNAME = 'username';
  var KIND_PASSWORD = 'password';
  var KIND_NEW_PASSWORD = 'newPassword';

  var USERNAME_TYPES = { text: true, email: true, tel: true };
  var NON_USERNAME_AUTOCOMPLETE = {
    'one-time-code': true,
    'new-password': true,
    'current-password': true,
    'cc-name': true,
    'cc-number': true,
    'cc-exp': true,
    'cc-csc': true,
    'postal-code': true,
    'street-address': true,
    'address-line1': true,
    'address-level1': true,
    'address-level2': true,
  };

  // --- Token / id helpers ---------------------------------------------------------------

  function randomToken() {
    // 48 hex characters (192 bits) satisfy the bridge token rule [A-Za-z0-9_-]{16,64}.
    try {
      var cryptoApi = root && root.crypto;
      if (cryptoApi && typeof cryptoApi.getRandomValues === 'function') {
        var bytes = new Uint8Array(24);
        cryptoApi.getRandomValues(bytes);
        var out = '';
        for (var i = 0; i < bytes.length; i++) {
          var hex = bytes[i].toString(16);
          out += hex.length < 2 ? '0' + hex : hex;
        }
        if (TOKEN_RE.test(out)) return out;
      }
    } catch (_) {
      // Fall through to the no-token path below.
    }
    return null;
  }

  function autocompleteTokens(el) {
    var raw = '';
    try {
      raw = String(el.getAttribute('autocomplete') || '');
    } catch (_) {
      raw = '';
    }
    raw = raw.trim().toLowerCase();
    if (!raw) return [];
    return raw.split(/\s+/).filter(function (token) { return token.length > 0; });
  }

  function hasAutocomplete(el, token) {
    return autocompleteTokens(el).indexOf(token) !== -1;
  }

  function isElementVisible(el) {
    if (!el || typeof el.getClientRects !== 'function') return false;
    try {
      if (el.getClientRects().length > 0) return true;
    } catch (_) {
      return false;
    }
    // Elements rendered through a layout that reports no client rects are treated as
    // invisible; a hidden field is never detected or filled.
    return false;
  }

  function inputType(el) {
    try {
      return String(el.type || 'text').toLowerCase();
    } catch (_) {
      return 'text';
    }
  }

  function isEditableInput(el) {
    if (!el || el.tagName !== 'INPUT') return false;
    if (el.disabled || el.readOnly) return false;
    var type = inputType(el);
    if (type === 'hidden') return false;
    return isElementVisible(el);
  }

  // --- Form grouping --------------------------------------------------------------------

  function groupKeyFor(el, doc) {
    var node = el;
    while (node && node !== doc.documentElement) {
      if (node.tagName === 'FORM') return node;
      node = node.parentElement;
    }
    // No <form> element (script-rendered login): group by the nearest ancestor that contains
    // another editable input, so a username and password stay in one logical form.
    var ancestor = el.parentElement;
    for (var depth = 0; depth < 5 && ancestor; depth++) {
      if (ancestor === doc.body || ancestor === doc.documentElement) break;
      var others = null;
      try {
        others = ancestor.querySelectorAll('input');
      } catch (_) {
        others = null;
      }
      if (others && others.length > 1) return ancestor;
      ancestor = ancestor.parentElement;
    }
    return el.parentElement || doc.body || doc.documentElement;
  }

  function compareDocumentOrder(a, b) {
    if (a === b) return 0;
    try {
      var position = a.compareDocumentPosition(b);
      if (position & 4) return -1; // b follows a
      if (position & 2) return 1; // b precedes a
    } catch (_) {
      // Fall through to stable order.
    }
    return 0;
  }

  function passwordKind(el, passwordCountInGroup) {
    var tokens = autocompleteTokens(el);
    if (tokens.indexOf('new-password') !== -1) return KIND_NEW_PASSWORD;
    if (tokens.indexOf('current-password') !== -1) return KIND_PASSWORD;
    // Signup and change-password forms declare two or more password boxes; without an explicit
    // current-password declaration none of them is treated as an existing login password.
    if (passwordCountInGroup >= 2) return KIND_NEW_PASSWORD;
    return KIND_PASSWORD;
  }

  function looksLikeUsername(el, isBeforeFirstPassword) {
    if (!el || el.tagName !== 'INPUT') return false;
    var type = inputType(el);
    if (!USERNAME_TYPES[type]) return false;
    if (hasAutocomplete(el, 'username') || hasAutocomplete(el, 'email')) return true;
    var tokens = autocompleteTokens(el);
    for (var i = 0; i < tokens.length; i++) {
      if (NON_USERNAME_AUTOCOMPLETE[tokens[i]]) return false;
    }
    return isBeforeFirstPassword && (type === 'email' || type === 'text' || type === 'tel');
  }

  // --- Detection ------------------------------------------------------------------------

  function createDetectorEnv() {
    return {
      fieldIds: new WeakMap(),
      formIds: new WeakMap(),
      nextFieldId: 0,
      nextFormId: 0,
      registry: new Map(), // fieldId -> { el, kind, formId }
    };
  }

  function fieldIdFor(env, el) {
    var existing = env.fieldIds.get(el);
    if (existing) return existing;
    if (env.nextFieldId >= 1000) return null;
    env.nextFieldId += 1;
    var id = 'af' + env.nextFieldId;
    if (!ID_RE.test(id)) return null;
    env.fieldIds.set(el, id);
    return id;
  }

  function formIdFor(env, key) {
    var existing = env.formIds.get(key);
    if (existing) return existing;
    if (env.nextFormId >= 100) return null;
    env.nextFormId += 1;
    var id = 'fm' + env.nextFormId;
    if (!ID_RE.test(id)) return null;
    env.formIds.set(key, id);
    return id;
  }

  /**
   * Scans the document and returns `{ forms, registry }` where forms is the wire-shaped
   * descriptor list (opaque ids and kinds only) and registry maps fieldId to the live element.
   * No field value, attribute text or page content is retained beyond the DOM element itself.
   */
  function detectForms(doc, env) {
    var result = { forms: [], registry: env.registry };
    if (!doc || typeof doc.querySelectorAll !== 'function') return result;
    var inputs;
    try {
      inputs = doc.querySelectorAll('input');
    } catch (_) {
      return result;
    }
    var limit = Math.min(inputs.length, MAX_SCANNED_INPUTS);
    var groups = new Map();
    var groupOrder = [];
    for (var i = 0; i < limit; i++) {
      var el = inputs[i];
      if (!isEditableInput(el)) continue;
      var type = inputType(el);
      if (type !== 'password' && !USERNAME_TYPES[type]) continue;
      var key = groupKeyFor(el, doc);
      var group = groups.get(key);
      if (!group) {
        group = { key: key, elements: [] };
        groups.set(key, group);
        groupOrder.push(group);
      }
      group.elements.push(el);
    }

    var totalFields = 0;
    for (var g = 0; g < groupOrder.length && result.forms.length < MAX_FORMS; g++) {
      var entry = groupOrder[g];
      var elements = entry.elements;
      var passwords = [];
      var others = [];
      for (var e = 0; e < elements.length; e++) {
        if (inputType(elements[e]) === 'password') passwords.push(elements[e]);
        else others.push(elements[e]);
      }
      if (passwords.length === 0) {
        // A two-step login page may show only the identifier field. Report it only when the
        // page explicitly declares autocomplete="username"/"email".
        var declared = null;
        for (var u = 0; u < others.length; u++) {
          if (hasAutocomplete(others[u], 'username') || hasAutocomplete(others[u], 'email')) {
            declared = others[u];
            break;
          }
        }
        if (!declared) continue;
        if (totalFields + 1 > MAX_TOTAL_FIELDS) break;
        var declaredId = fieldIdFor(env, declared);
        var declaredFormId = formIdFor(env, entry.key);
        if (!declaredId || !declaredFormId) continue;
        result.forms.push({
          formId: declaredFormId,
          fields: [{ fieldId: declaredId, kind: KIND_USERNAME }],
        });
        env.registry.set(declaredId, {
          el: declared,
          kind: KIND_USERNAME,
          formId: declaredFormId,
        });
        totalFields += 1;
        continue;
      }
      var firstPassword = passwords[0];
      for (var p = 1; p < passwords.length; p++) {
        if (compareDocumentOrder(passwords[p], firstPassword) < 0) firstPassword = passwords[p];
      }
      var username = null;
      for (var a = 0; a < others.length; a++) {
        if (hasAutocomplete(others[a], 'username') || hasAutocomplete(others[a], 'email')) {
          username = others[a];
          break;
        }
      }
      if (!username) {
        // Heuristic: the last editable text-like input before the first password box.
        for (var b = 0; b < others.length; b++) {
          var candidate = others[b];
          if (compareDocumentOrder(candidate, firstPassword) < 0 && looksLikeUsername(candidate, true)) {
            username = candidate;
          }
        }
      } else if (!looksLikeUsername(username, true)) {
        username = null;
      }

      var formId = formIdFor(env, entry.key);
      if (!formId) continue;
      var descriptors = [];
      var ordered = [];
      if (username) ordered.push({ el: username, kind: KIND_USERNAME });
      for (var q = 0; q < passwords.length; q++) {
        ordered.push({ el: passwords[q], kind: passwordKind(passwords[q], passwords.length) });
      }
      ordered.sort(function (left, right) { return compareDocumentOrder(left.el, right.el); });
      for (var k = 0; k < ordered.length; k++) {
        if (descriptors.length >= MAX_FIELDS_PER_FORM) break;
        if (totalFields >= MAX_TOTAL_FIELDS) break;
        var fieldId = fieldIdFor(env, ordered[k].el);
        if (!fieldId) continue;
        var duplicate = false;
        for (var d = 0; d < descriptors.length; d++) {
          if (descriptors[d].fieldId === fieldId) { duplicate = true; break; }
        }
        if (duplicate) continue;
        descriptors.push({ fieldId: fieldId, kind: ordered[k].kind });
        env.registry.set(fieldId, { el: ordered[k].el, kind: ordered[k].kind, formId: formId });
        totalFields += 1;
      }
      if (descriptors.length === 0) continue;
      result.forms.push({ formId: formId, fields: descriptors });
    }

    pruneRegistry(env, result.forms);
    return result;
  }

  function pruneRegistry(env, forms) {
    var keep = new Set();
    for (var f = 0; f < forms.length; f++) {
      for (var i = 0; i < forms[f].fields.length; i++) keep.add(forms[f].fields[i].fieldId);
    }
    for (var id of Array.from(env.registry.keys())) {
      if (!keep.has(id)) env.registry.delete(id);
    }
  }

  // --- Protocol validation (mirror of the native strict envelope) ------------------------

  function hasExactKeys(object, expected) {
    if (!object || typeof object !== 'object') return false;
    var keys = Object.keys(object);
    if (keys.length !== expected.length) return false;
    for (var i = 0; i < expected.length; i++) {
      if (keys.indexOf(expected[i]) === -1) return false;
    }
    return true;
  }

  function isPlainObject(value) {
    return !!value && typeof value === 'object' && !Array.isArray(value);
  }

  function decodeNativeMessage(message) {
    if (typeof message === 'string') {
      if (message.length > 65536) return null;
      try {
        var parsed = JSON.parse(message);
        return isPlainObject(parsed) ? parsed : null;
      } catch (_) {
        return null;
      }
    }
    return isPlainObject(message) ? message : null;
  }

  // --- Fill execution -------------------------------------------------------------------

  function setElementValue(el, value) {
    // Prefer the native value setter so framework-managed inputs observe the change.
    try {
      var descriptor = Object.getOwnPropertyDescriptor(root.HTMLInputElement.prototype, 'value');
      if (descriptor && typeof descriptor.set === 'function') {
        descriptor.set.call(el, value);
        return true;
      }
    } catch (_) {
      // Fall back to the plain assignment below.
    }
    try {
      el.value = value;
      return true;
    } catch (_) {
      return false;
    }
  }

  function dispatchFieldEvents(el) {
    try {
      el.dispatchEvent(new Event('input', { bubbles: true }));
    } catch (_) {
      // Older engines may reject the event constructor; the assignment already happened.
    }
    try {
      el.dispatchEvent(new Event('change', { bubbles: true }));
    } catch (_) {
      // Same as above.
    }
  }

  // --- Client ---------------------------------------------------------------------------

  function createClient(env, options) {
    var getBrowser = options && options.browser;
    var doc = (options && options.document) || (root && root.document) || null;
    var win = (options && options.window) || (root && root.window) || root;
    var loc = (options && options.location) || (win && win.location) || null;
    var schedule = (options && options.setTimeoutFn) ||
      (root && typeof root.setTimeout === 'function' ? root.setTimeout.bind(root) : null);
    var cancelSchedule = (options && options.clearTimeoutFn) ||
      (root && typeof root.clearTimeout === 'function' ? root.clearTimeout.bind(root) : null);

    var state = {
      port: null,
      announced: false,
      documentToken: randomToken(),
      pageOrigin: loc && typeof loc.origin === 'string' ? loc.origin : null,
      lastSignature: '',
      registry: env.registry,
      pendingRequests: new Set(),
      scanTimer: null,
      captureCount: 0,
    };

    function post(message) {
      if (!state.port) return false;
      try {
        state.port.postMessage(message);
        return true;
      } catch (_) {
        return false;
      }
    }

    function resetPort() {
      state.port = null;
      state.announced = false;
      state.lastSignature = '';
      state.pendingRequests.clear();
    }

    function ensurePort() {
      if (state.port) return true;
      if (!state.documentToken) return false; // No secure random token available: never announce.
      if (!getBrowser || typeof getBrowser !== 'function') return false;
      var browserApi = getBrowser();
      if (!browserApi || !browserApi.runtime ||
          typeof browserApi.runtime.connectNative !== 'function') return false;
      var created = null;
      try {
        created = browserApi.runtime.connectNative('hyperdm', { name: PORT_NAME });
      } catch (_) {
        created = null;
      }
      if (!created) return false;
      state.port = created;
      try {
        created.onMessage.addListener(function (message) { handleNativeMessage(created, message); });
        created.onDisconnect.addListener(function () {
          if (state.port === created) resetPort();
        });
      } catch (_) {
        resetPort();
        return false;
      }
      return true;
    }

    function announce() {
      if (state.announced) return true;
      if (!ensurePort()) return false;
      if (!post({
        protocol: PROTOCOL,
        v: VERSION,
        type: 'documentReady',
        documentToken: state.documentToken,
      })) {
        resetPort();
        return false;
      }
      state.announced = true;
      return true;
    }

    function scanAndReport() {
      if (state.documentToken === null) return false;
      if (!announce()) return false;
      var detection = detectForms(doc, env);
      var signature = JSON.stringify(detection.forms);
      if (signature === state.lastSignature) return true;
      var sent = post({
        protocol: PROTOCOL,
        v: VERSION,
        type: 'formDetected',
        documentToken: state.documentToken,
        forms: detection.forms,
      });
      if (!sent) {
        resetPort();
        return false;
      }
      state.lastSignature = signature;
      return true;
    }

    function scheduleScan(delayMs) {
      if (!schedule) return;
      if (state.scanTimer !== null && cancelSchedule) cancelSchedule(state.scanTimer);
      state.scanTimer = schedule(function () {
        state.scanTimer = null;
        try {
          scanAndReport();
        } catch (_) {
          // Autofill is best effort and must never break the page.
        }
      }, typeof delayMs === 'number' ? delayMs : SCAN_DEBOUNCE_MS);
    }

    // Reports the credentials typed into a submitted credential form so the native save/update
    // prompt (W13-08) can offer to store them. Two shapes share the same strictly bound channel:
    //  - login form (username + current-password, no newPassword field) -> `formSubmitted`;
    //  - signup / change-password form (username + at least one newPassword field) ->
    //    `newPasswordSubmitted`. GeckoView's autofill hints never emit `newPassword`
    //    (see AutofillCompatHelper), so this page-side classification is the only source for
    //    those fields. Every typed new-password box must agree; a mismatch means the user is
    //    still typing and nothing is captured.
    // Forms without a username field and non-credential forms are never captured; nothing is
    // logged or retained here.
    function captureSubmission(event) {
      if (state.documentToken === null) return false;
      if (!state.pageOrigin || !/^https:\/\//i.test(String(state.pageOrigin))) return false;
      var formEl = event && event.target;
      if (!formEl || formEl.tagName !== 'FORM') return false;
      if (state.captureCount >= MAX_CAPTURES_PER_DOCUMENT) return false;
      if (!announce()) return false;
      // Report the current forms first so the native bridge already knows this form id.
      if (!scanAndReport()) return false;
      var detection = detectForms(doc, env);
      var formId = env.formIds.get(formEl);
      if (!formId) return false;
      var form = null;
      for (var i = 0; i < detection.forms.length; i++) {
        if (detection.forms[i].formId === formId) { form = detection.forms[i]; break; }
      }
      if (!form) return false;
      var usernameFieldId = null;
      var passwordFieldId = null;
      var newPasswordFieldIds = [];
      for (var f = 0; f < form.fields.length; f++) {
        var field = form.fields[f];
        if (field.kind === KIND_NEW_PASSWORD) newPasswordFieldIds.push(field.fieldId);
        if (field.kind === KIND_USERNAME && usernameFieldId === null) usernameFieldId = field.fieldId;
        if (field.kind === KIND_PASSWORD && passwordFieldId === null) passwordFieldId = field.fieldId;
      }
      if (!usernameFieldId) return false;
      var usernameTarget = env.registry.get(usernameFieldId);
      if (!usernameTarget || !usernameTarget.el) return false;
      var usernameEl = usernameTarget.el;
      if (!isEditableInput(usernameEl)) return false;
      var username = typeof usernameEl.value === 'string' ? usernameEl.value.trim() : '';
      if (username.length > MAX_USERNAME_CHARS) return false;
      var messageType = null;
      var password = null;
      if (newPasswordFieldIds.length > 0) {
        // Signup / change-password: every new-password box that holds a value must agree.
        for (var n = 0; n < newPasswordFieldIds.length; n++) {
          var newTarget = env.registry.get(newPasswordFieldIds[n]);
          if (!newTarget || !newTarget.el || !isEditableInput(newTarget.el)) return false;
          var value = typeof newTarget.el.value === 'string' ? newTarget.el.value : '';
          if (value.length > MAX_VALUE_CHARS) return false;
          if (value.length === 0) continue;
          if (password === null) {
            password = value;
          } else if (password !== value) {
            return false;
          }
        }
        if (password === null) return false;
        messageType = 'newPasswordSubmitted';
      } else {
        if (!passwordFieldId) return false;
        var passwordTarget = env.registry.get(passwordFieldId);
        if (!passwordTarget || !passwordTarget.el) return false;
        var passwordEl = passwordTarget.el;
        if (!isEditableInput(passwordEl)) return false;
        password = typeof passwordEl.value === 'string' ? passwordEl.value : '';
        if (password.length === 0 || password.length > MAX_VALUE_CHARS) return false;
        messageType = 'formSubmitted';
      }
      var sent = post({
        protocol: PROTOCOL,
        v: VERSION,
        type: messageType,
        documentToken: state.documentToken,
        formId: formId,
        username: username,
        password: password,
      });
      if (!sent) {
        resetPort();
        return false;
      }
      state.captureCount += 1;
      return true;
    }

    function handleNativeMessage(port, rawMessage) {
      if (port !== state.port) return;
      var message = decodeNativeMessage(rawMessage);
      if (!message) return;
      if (message.protocol !== PROTOCOL || message.v !== VERSION) return;
      if (message.type === 'rejected') {
        if (!hasExactKeys(message, ['protocol', 'v', 'type', 'reason'])) return;
        // Fixed-token rejection only; nothing about it is logged or retained.
        if (typeof message.reason !== 'string' || message.reason.length > 64) return;
        return;
      }
      if (message.type !== 'fill') return;
      handleFillMessage(message);
    }

    function handleFillMessage(message) {
      if (!hasExactKeys(message, ['protocol', 'v', 'type', 'requestId', 'documentToken', 'fields'])) {
        return;
      }
      if (typeof message.requestId !== 'string' || !REQUEST_RE.test(message.requestId)) return;
      if (typeof message.documentToken !== 'string' || message.documentToken !== state.documentToken) {
        return;
      }
      if (!Array.isArray(message.fields) || message.fields.length === 0 ||
          message.fields.length > MAX_FILL_FIELDS) return;
      if (state.pageOrigin !== null && loc && typeof loc.origin === 'string' &&
          loc.origin !== state.pageOrigin) {
        // Same-document origin changes never happen in a browser; refuse if the environment
        // reports one anyway instead of writing credentials into another origin.
        acknowledge(message.requestId, 0, message.fields.length);
        return;
      }
      // Re-derive the live classification before writing so a field that changed role, was
      // removed or moved into another form is not filled from stale detection state.
      var detection = detectForms(doc, env);
      var registry = detection.registry;
      var filled = 0;
      var skipped = 0;
      var seen = new Set();
      for (var i = 0; i < message.fields.length; i++) {
        var entry = message.fields[i];
        if (!isPlainObject(entry) || !hasExactKeys(entry, ['fieldId', 'value'])) {
          skipped += 1;
          continue;
        }
        if (typeof entry.fieldId !== 'string' || !ID_RE.test(entry.fieldId) ||
            typeof entry.value !== 'string' || entry.value.length > MAX_VALUE_CHARS) {
          skipped += 1;
          continue;
        }
        if (seen.has(entry.fieldId)) {
          skipped += 1;
          continue;
        }
        seen.add(entry.fieldId);
        var target = registry.get(entry.fieldId);
        var element = target ? target.el : null;
        if (!target || !element || !element.isConnected || !isEditableInput(element)) {
          skipped += 1;
          continue;
        }
        if (target.kind !== KIND_USERNAME && target.kind !== KIND_PASSWORD) {
          // newPassword fields are never filled.
          skipped += 1;
          continue;
        }
        var value = entry.value;
        if (!setElementValue(element, value)) {
          skipped += 1;
          continue;
        }
        dispatchFieldEvents(element);
        filled += 1;
      }
      acknowledge(message.requestId, filled, skipped);
    }

    function acknowledge(requestId, filled, skipped) {
      state.pendingRequests.delete(requestId);
      post({
        protocol: PROTOCOL,
        v: VERSION,
        type: 'fillAcknowledged',
        documentToken: state.documentToken,
        requestId: requestId,
        filled: filled,
        skipped: skipped,
      });
    }

    function start() {
      if (state.documentToken === null) return false;
      if (!doc) return false;
      if (!state.pageOrigin || !/^https:\/\//i.test(String(state.pageOrigin))) return false;
      try {
        if (win && win.top !== win.self) return false; // top-level document only
      } catch (_) {
        return false; // Cross-origin embedding guard failed: treat as a subframe.
      }
      var begin = function () {
        try {
          scanAndReport();
        } catch (_) {
          // Ignore and stay idle; a later mutation retries.
        }
      };
      if (doc.readyState === 'loading') {
        doc.addEventListener('DOMContentLoaded', begin, { once: true });
      } else {
        begin();
      }
      if (typeof win.addEventListener === 'function') {
        win.addEventListener('pageshow', function () { scheduleScan(0); });
        win.addEventListener('load', function () { scheduleScan(0); }, { once: true });
      }
      if (typeof doc.addEventListener === 'function') {
        doc.addEventListener('focusin', function () { scheduleScan(0); }, true);
        doc.addEventListener('submit', function (event) {
          try {
            captureSubmission(event);
          } catch (_) {
            // Capture must never interfere with the page's own submit handling.
          }
        }, true);
      }
      if (typeof root.MutationObserver === 'function') {
        try {
          var observer = new root.MutationObserver(function () { scheduleScan(SCAN_DEBOUNCE_MS); });
          observer.observe(doc.documentElement || doc, {
            childList: true,
            subtree: true,
            attributes: true,
            attributeFilter: ['autocomplete', 'type', 'disabled', 'hidden', 'style'],
          });
        } catch (_) {
          // Observation is an optimization only; the initial scan already ran.
        }
      }
      return true;
    }

    return {
      start: start,
      scanAndReport: scanAndReport,
      captureSubmission: captureSubmission,
      handleNativeMessage: handleNativeMessage,
      documentToken: function () { return state.documentToken; },
      connected: function () { return state.port !== null; },
    };
  }

  function install() {
    try {
      if (typeof window === 'undefined' || typeof document === 'undefined') return false;
      var browserApi = typeof browser !== 'undefined' ? browser : (root && root.browser);
      if (!browserApi || !browserApi.runtime ||
          typeof browserApi.runtime.connectNative !== 'function') return false;
      var env = createDetectorEnv();
      var client = createClient(env, { browser: function () { return browserApi; } });
      return client.start();
    } catch (_) {
      // Autofill must never interfere with page loading.
      return false;
    }
  }

  return {
    PROTOCOL: PROTOCOL,
    VERSION: VERSION,
    PORT_NAME: PORT_NAME,
    KIND_USERNAME: KIND_USERNAME,
    KIND_PASSWORD: KIND_PASSWORD,
    KIND_NEW_PASSWORD: KIND_NEW_PASSWORD,
    createDetectorEnv: createDetectorEnv,
    detectForms: detectForms,
    createClient: createClient,
    randomToken: randomToken,
    install: install,
  };
});
