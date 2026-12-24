(() => {
  'use strict';
  const styleId = 'hyperdm-cosmetic-rules';
  let pickerActive = false;
  let documentQueue = null;

  try {
    // The exact sender session owns every native action; the global control port cannot act.
    const documentPort = browser.runtime.connectNative('hyperdm', { name: 'privacy-document' });
    documentQueue = new NativeRequestQueue(documentPort, { limit: 128, timeoutMs: 1500 });
  } catch (_) {
    // Early content-script native messaging is optional: unknown documents fail open.
  }

  function applyRules(message) {
    let style = document.getElementById(styleId);
    if (!style) {
      style = document.createElement('style');
      style.id = styleId;
      (document.head || document.documentElement).appendChild(style);
    }
    const selectors = (Array.isArray(message.selectors) ? message.selectors : [])
      .filter(s => typeof s === 'string' && s.length > 0 && s.length <= 512);
    style.textContent = selectors.length
      ? selectors.join(',') + '{display:none!important;visibility:hidden!important;}'
      : '';
  }

  function selectorFor(element) {
    try {
      const safe = value => value.replace(/[^a-zA-Z0-9_-]/g, 'a');
      if (element.id) return '#' + safe(element.id);
      if (element.parentElement) {
        const path = [...element.parentElement.children].indexOf(element) + 1;
        const parent = element.parentElement;
        if (parent.id) return '#' + safe(parent.id) + '>' + element.tagName.toLowerCase() + ':nth-child(' + path + ')';
        return parent.tagName.toLowerCase() + '>' + element.tagName.toLowerCase() + ':nth-child(' + path + ')';
      }
      return element.tagName.toLowerCase();
    } catch (_) { return ''; }
  }

  function requestCosmeticRules() {
    if (!documentQueue || documentQueue.disconnected) return;
    void documentQueue.request('cosmetic', {
      url: location.href,
      id: 'document-cosmetic',
    }).then(result => {
      if (result.result && result.result.type === 'cosmetic-result') applyRules(result.result);
    });
  }

  browser.runtime.onMessage.addListener(message => {
    if (!message) return;
    if (message.type === 'hyperdm-hide-style') applyRules(message);
    if (message.type === 'hyperdm-filter') {
      if (!message.request || typeof message.request !== 'object') return;
      if (!documentQueue || documentQueue.disconnected) return Promise.resolve({ cancel: false });
      // Only the originating tabs.sendMessage receives this Promise. NativeRequestQueue drops
      // a late response after its route timeout; no global reply is ever emitted.
      return documentQueue.request('filter', message.request).then(
        result => ({ cancel: result.cancel === true, saveData: result.result && result.result.saveData === true }),
        () => ({ cancel: false }),
      );
    }
    if (message.type !== 'start-cosmetic-picker' || pickerActive) return;
    pickerActive = true;
    const strict = evt => {
      if (!evt.isTrusted) return;
      evt.preventDefault();
      evt.stopPropagation();
      document.removeEventListener('click', strict, true);
      document.documentElement.style.cursor = '';
      pickerActive = false;
      const selector = selectorFor(evt.target);
      const queue = documentQueue;
      if (selector && queue && !queue.disconnected) {
        void queue.request('cosmetic-create', {
          host: location.hostname,
          selector,
        });
      }
    };
    document.addEventListener('click', strict, true);
    document.documentElement.style.cursor = 'crosshair';
  });

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', requestCosmeticRules, { once: true });
  } else {
    requestCosmeticRules();
  }
  window.addEventListener('pageshow', requestCosmeticRules);
})();
