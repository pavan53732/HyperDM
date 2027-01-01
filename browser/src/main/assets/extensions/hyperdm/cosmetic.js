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

  const darkStyleId = 'hyperdm-dark-mode';
  function applyDarkMode(enabled) {
    let style = document.getElementById(darkStyleId);
    if (!enabled) {
      if (style) style.remove();
      return;
    }
    if (!style) {
      style = document.createElement('style');
      style.id = darkStyleId;
      (document.head || document.documentElement).appendChild(style);
    }
    style.textContent =
      'html{filter:invert(1) hue-rotate(180deg)!important;background:#111!important;}' +
      'img,video,picture,canvas,svg{filter:invert(1) hue-rotate(180deg)!important;}';
  }

  const forceContextMenuStyleId = 'hyperdm-force-context-menu';
  function onForceContextMenu(evt) {
    evt.stopPropagation();
  }

  function applyForceContextMenu(enabled) {
    let style = document.getElementById(forceContextMenuStyleId);
    if (enabled) {
      document.addEventListener('contextmenu', onForceContextMenu, true);
      if (!style) {
        style = document.createElement('style');
        style.id = forceContextMenuStyleId;
        (document.head || document.documentElement).appendChild(style);
      }
      style.textContent =
        '*{-webkit-touch-callout:default!important;user-select:text!important;-webkit-user-select:text!important;}';
    } else {
      document.removeEventListener('contextmenu', onForceContextMenu, true);
      if (style) style.remove();
    }
  }

  function forceVideoFullscreen() {
    try {
      const videos = [...document.querySelectorAll('video')];
      const video = videos.find(v => !v.paused && !v.ended) || videos[0];
      if (!video) return;
      const request = video.requestFullscreen || video.webkitRequestFullscreen;
      if (request) request.call(video);
    } catch (_) {}
  }

  function importCookies(cookieLine) {
    if (typeof cookieLine !== 'string' || !cookieLine) return;
    cookieLine.split(/[;\n]/).forEach(part => {
      const pair = part.trim();
      if (!pair || pair.startsWith('#')) return;
      if (pair.indexOf('=') <= 0) return;
      document.cookie = pair + '; path=/';
    });
  }

  function requestCosmeticRules() {
    if (!documentQueue || documentQueue.disconnected) return;
    void documentQueue.request('cosmetic', {
      url: location.href,
      id: 'document-cosmetic',
    }).then(result => {
      if (result.result && result.result.type === 'cosmetic-result') {
        applyRules(result.result);
        applyDarkMode(result.result.darkMode === true);
        applyForceContextMenu(result.result.forceContextMenu === true);
      }
    });
  }

  let pickerHost = null;
  let selectedEl = null;
  let previewHidden = false;
  let savedOutline = '';

  function clearHighlight() {
    if (selectedEl) {
      selectedEl.style.outline = savedOutline;
      if (previewHidden) selectedEl.style.display = '';
    }
    previewHidden = false;
  }

  function selectElement(el) {
    if (!el || el === document.documentElement || el === document.body) return;
    if (pickerHost && pickerHost.contains(el)) return;
    clearHighlight();
    selectedEl = el;
    savedOutline = el.style.outline || '';
    el.style.outline = '2px solid #7E57C2';
  }

  function stopPicker() {
    clearHighlight();
    selectedEl = null;
    pickerActive = false;
    document.documentElement.style.cursor = '';
    document.removeEventListener('click', onPickerClick, true);
    if (pickerHost) {
      pickerHost.remove();
      pickerHost = null;
    }
  }

  function onPickerClick(evt) {
    if (!evt.isTrusted) return;
    if (pickerHost && pickerHost.contains(evt.target)) return;
    evt.preventDefault();
    evt.stopPropagation();
    selectElement(evt.target);
  }

  function startInteractivePicker() {
    if (pickerActive) return;
    pickerActive = true;
    document.documentElement.style.cursor = 'crosshair';
    document.addEventListener('click', onPickerClick, true);

    const bar = document.createElement('div');
    bar.id = 'hyperdm-element-picker-bar';
    bar.style.cssText = 'position:fixed;left:12px;right:12px;bottom:16px;z-index:2147483647;background:#212121;color:#fff;padding:10px 12px;border-radius:12px;display:flex;flex-wrap:wrap;align-items:center;gap:6px;font:13px/1.3 sans-serif;box-shadow:0 4px 16px rgba(0,0,0,.45);';
    const info = document.createElement('span');
    info.textContent = 'Tap an element to select it';
    info.style.cssText = 'flex:1 1 100%;margin-bottom:4px;color:#E0E0E0;';
    bar.appendChild(info);

    const mkBtn = (label, bg, onClick) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.textContent = label;
      b.style.cssText = `background:${bg};color:#fff;border:none;border-radius:8px;padding:6px 10px;font:600 12px sans-serif;`;
      b.addEventListener('click', e => { e.preventDefault(); e.stopPropagation(); onClick(); });
      bar.appendChild(b);
      return b;
    };

    mkBtn('↑ Parent', '#424242', () => {
      if (selectedEl && selectedEl.parentElement) selectElement(selectedEl.parentElement);
    });
    mkBtn('↓ Child', '#424242', () => {
      if (selectedEl && selectedEl.firstElementChild) selectElement(selectedEl.firstElementChild);
    });
    mkBtn('▶ Preview', '#424242', () => {
      if (!selectedEl) return;
      previewHidden = !previewHidden;
      selectedEl.style.display = previewHidden ? 'none' : '';
    });
    mkBtn('✓ Hide', '#5E35B1', () => {
      if (!selectedEl) return;
      const selector = selectorFor(selectedEl);
      const target = selectedEl;
      stopPicker();
      if (selector) {
        target.style.setProperty('display', 'none', 'important');
        if (documentQueue && !documentQueue.disconnected) {
          void documentQueue.request('cosmetic-create', {
            host: location.hostname,
            selector,
          });
        }
      }
    });
    mkBtn('✕', '#616161', () => stopPicker());

    pickerHost = bar;
    (document.body || document.documentElement).appendChild(bar);
  }

  try {
    if (documentQueue && documentQueue.port && documentQueue.port.onMessage) {
      documentQueue.port.onMessage.addListener(msg => {
        if (!msg) return;
        if (msg.type === 'start-cosmetic-picker') startInteractivePicker();
        if (msg.type === 'dark-mode') applyDarkMode(msg.enabled === true);
        if (msg.type === 'force-context-menu') applyForceContextMenu(msg.enabled === true);
        if (msg.type === 'force-video-fullscreen') forceVideoFullscreen();
        if (msg.type === 'import-cookies') importCookies(msg.cookie);
      });
    }
  } catch (_) {}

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
    if (message.type === 'start-cosmetic-picker') startInteractivePicker();
  });

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', requestCosmeticRules, { once: true });
  } else {
    requestCosmeticRules();
  }
  window.addEventListener('pageshow', requestCosmeticRules);
})();
