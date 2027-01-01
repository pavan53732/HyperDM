// Userscript executor hook for HyperDM (catalog 2.14.1-2.14.10, W14-13).
//
// Provides `globalThis.__hyperdmUserscriptExecutor(request)` for userscript-host.js. The host
// never compiles or evaluates a script string itself; when a script is injected it calls this
// hook with:
//   request = {
//     scriptId: string,
//     code: string,                 // full userscript source, metadata header included
//     requires: [{ url, code }],    // verified @require bodies only
//     api: { [apiName]: Function }, // authorized GM API bridge functions
//     console: { log, info, warn, error, debug },
//     metadata: null                // ignored
//   }
// and the hook runs `code` inside a function scope that receives ONLY the validated api names
// plus `console` as parameters.
//
// Security contract:
// - The request is validated defensively before any compilation: fixed-format scriptId, non-empty
//   bounded code string, bounded requires array of { url: string, code: string }, api an object
//   of own-property functions with identifier names (never a reserved word and never a global
//   alias such as `window`, `document`, `globalThis`, `eval` or `console`), and a console object
//   carrying all five methods. A violation throws a fixed-token Error; raw source, URLs, page
//   data and exception text from user code are never echoed here.
// - The compiled function is built with `Function.apply` whose parameter list is built from
//   Object.keys(api) followed by `console`, then by every name in SHADOWED_GLOBALS bound to
//   `undefined`. Shadowing makes privileged extension/realm globals (`browser`, `chrome`,
//   `globalThis`, `Function`, this hook's own globals) resolve to `undefined` inside the body
//   instead of the content-script realm's real objects. No page window, unsafeWindow,
//   wrappedJSObject, document, browser.* messaging, port, cookie or fetch is referenced or
//   passed by this file.
// - The body starts with a strict-mode directive and receives `undefined` as `this`, so sloppy
//   `this` cannot bind to the content-script global object.
// - Verified @require bodies are concatenated ahead of the script body inside the same scope.
// - This file performs no network access, sends no messages and writes no logs; every GM call is
//   performed by the host's own bridge, and failures surface through the host's catch path.
//
// Dynamic code generation requires the extension content-script CSP to allow 'unsafe-eval' in
// script-src. The manifest must list this file in the same content_scripts entry as
// userscript-host.js, ahead of it:
//   "content_scripts": [ ... { "matches": ["<all_urls>"],
//     "js": ["userscript-executor.js", "userscript-host.js"],
//     "run_at": "document_start", "all_frames": true } ]
//   "content_security_policy": "script-src 'self' 'unsafe-eval'; object-src 'self';"

(function () {
  'use strict';

  if (typeof globalThis.__hyperdmUserscriptExecutor === 'function') return;
  if (globalThis.__hyperdmUserscriptExecutorLoaded) return;
  globalThis.__hyperdmUserscriptExecutorLoaded = true;

  var SCRIPT_ID_PATTERN = /^[A-Za-z0-9._-]{1,64}$/;
  var API_NAME_PATTERN = /^[A-Za-z_$][A-Za-z0-9_$]{0,63}$/;
  var MAX_API_NAMES = 16;
  var MAX_CODE_CHARS = 5 * 1024 * 1024;
  var MAX_REQUIRE_CHARS = 1024 * 1024;
  var MAX_REQUIRE_ENTRIES = 64;
  var REQUIRE_SEPARATOR = '\n;\n';
  var CONSOLE_METHODS = ['log', 'info', 'warn', 'error', 'debug'];

  // Privileged extension/realm globals that must never be reachable from a userscript body. Each
  // name is appended to the compiled function's parameter list with an `undefined` value, so the
  // body sees a shadowing binding rather than the content-script realm's own global.
  //
  // `window` and `self` are shadowed because they alias the same realm global as `globalThis`, so
  // `window.browser` / `self.browser` would otherwise reach the extension APIs. `fetch` and
  // `XMLHttpRequest` are shadowed so a script cannot issue network requests from the content-script
  // realm (bypassing the host's own GM request bridge and its policy checks), and
  // `__hyperdmUserscriptHost` is shadowed so a script cannot reach the host bridge object.
  var SHADOWED_GLOBALS = [
    'browser',
    'chrome',
    'globalThis',
    'window',
    'self',
    'Function',
    'fetch',
    'XMLHttpRequest',
    '__hyperdmUserscriptExecutor',
    '__hyperdmUserscriptExecutorLoaded',
    '__hyperdmUserscriptHost'
  ];

  // Names that must never be used as an injected api parameter: JS reserved words plus global
  // aliases a malformed request could otherwise pass through as a script-visible parameter.
  var FORBIDDEN_API_NAMES = {
    break: true, case: true, catch: true, class: true, const: true, continue: true,
    debugger: true, default: true, delete: true, do: true, else: true, enum: true,
    export: true, extends: true, false: true, finally: true, for: true, function: true,
    if: true, import: true, in: true, instanceof: true, new: true, null: true,
    return: true, super: true, switch: true, this: true, throw: true, true: true,
    try: true, typeof: true, var: true, void: true, while: true, with: true,
    yield: true, let: true, static: true, implements: true, interface: true,
    package: true, private: true, protected: true, public: true, await: true,
    eval: true, arguments: true, console: true, globalThis: true, window: true,
    document: true, self: true, top: true, parent: true, frames: true,
    location: true, navigator: true, browser: true, Function: true
  };

  function fail(token) {
    throw new Error('userscript_executor: ' + token);
  }

  function isPlainObject(value) {
    return typeof value === 'object' && value !== null && !Array.isArray(value);
  }

  function validateApi(api) {
    if (!isPlainObject(api)) fail('invalid_api');
    var names = Object.keys(api);
    if (names.length > MAX_API_NAMES) fail('too_many_api_names');
    for (var i = 0; i < names.length; i++) {
      var name = names[i];
      if (typeof name !== 'string' || !API_NAME_PATTERN.test(name)) fail('invalid_api_name');
      if (FORBIDDEN_API_NAMES[name] === true) fail('reserved_api_name');
      if (typeof api[name] !== 'function') fail('invalid_api_function');
    }
    return names;
  }

  function validateRequires(requires) {
    if (requires === undefined || requires === null) return [];
    if (!Array.isArray(requires)) fail('invalid_requires');
    if (requires.length > MAX_REQUIRE_ENTRIES) fail('too_many_requires');
    var bodies = [];
    for (var i = 0; i < requires.length; i++) {
      var entry = requires[i];
      if (!isPlainObject(entry)) fail('invalid_require');
      if (typeof entry.url !== 'string' || typeof entry.code !== 'string') fail('invalid_require');
      if (entry.code.length > MAX_REQUIRE_CHARS) fail('require_too_large');
      bodies.push(entry.code);
    }
    return bodies;
  }

  function wrapConsoleMethod(consoleLike, method) {
    return Object.freeze(function () {
      return consoleLike[method].apply(consoleLike, arguments);
    });
  }

  function makeConsole(consoleLike) {
    if (!isPlainObject(consoleLike)) fail('invalid_console');
    var scoped = {};
    for (var i = 0; i < CONSOLE_METHODS.length; i++) {
      var method = CONSOLE_METHODS[i];
      if (typeof consoleLike[method] !== 'function') fail('invalid_console_method');
      scoped[method] = wrapConsoleMethod(consoleLike, method);
    }
    return Object.freeze(scoped);
  }

  function buildBody(requireBodies, code) {
    // Fixed strict-mode directive: the compiled function is created by the Function constructor,
    // which does not inherit this file's strictness, so it is stated explicitly.
    return '"use strict";\n' + requireBodies.concat([code]).join(REQUIRE_SEPARATOR);
  }

  function run(request) {
    if (!isPlainObject(request)) fail('invalid_request');
    var scriptId = request.scriptId;
    if (typeof scriptId !== 'string' || !SCRIPT_ID_PATTERN.test(scriptId)) fail('invalid_script_id');
    var code = request.code;
    if (typeof code !== 'string' || code.length === 0 || code.length > MAX_CODE_CHARS) fail('invalid_code');
    var requireBodies = validateRequires(request.requires);
    var apiNames = validateApi(request.api);
    var scopedConsole = makeConsole(request.console);

    var apiValues = [];
    for (var i = 0; i < apiNames.length; i++) apiValues.push(request.api[apiNames[i]]);
    var parameters = apiNames.concat(['console']);
    // Shadow privileged globals last so they win over any same-named binding; FORBIDDEN_API_NAMES
    // already rejects these as api names, but the guard keeps the parameter list duplicate-free.
    var shadowValues = [];
    for (var j = 0; j < SHADOWED_GLOBALS.length; j++) {
      var shadowName = SHADOWED_GLOBALS[j];
      if (apiNames.indexOf(shadowName) !== -1) continue;
      parameters.push(shadowName);
      shadowValues.push(undefined);
    }
    var body = buildBody(requireBodies, code);
    var factory = Function.apply(null, parameters.concat([body]));
    return factory.apply(undefined, apiValues.concat([scopedConsole], shadowValues));
  }

  globalThis.__hyperdmUserscriptExecutor = function (request) {
    return run(request);
  };
})();
