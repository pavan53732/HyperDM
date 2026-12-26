"use strict";
// Media sniffer configuration is independent of filter and cosmetic queues.
(() => {
  const nativePort = browser.runtime.connectNative("hyperdm");
  if (!nativePort) return;
  const config = { skipped: new Set() };
  globalThis.hyperdmSnifferConfig = config;
  nativePort.onMessage.addListener(message => {
    if (!message || message.type !== "sniffer-skip" || !Array.isArray(message.skipped)) return;
    // Page-controlled strings or arbitrary extension messages never become native metadata.
    config.skipped = new Set(message.skipped.filter(value => typeof value === "string").slice(0, 64));
  });
  nativePort.onDisconnect.addListener(() => {
    // The native catalog skip policy still applies; a dropped configuration port
    // must not make stale settings look active merely because this context disconnected.
  });
  nativePort.postMessage({ operation: "sniffer-skip-request" });
})();
