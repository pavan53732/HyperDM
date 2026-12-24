/* Exact document routing: an unknown or disconnected document always fails open. */
(() => {
  'use strict';
  const controlPort = browser.runtime.connectNative('hyperdm');
  let filteringEnabled = false;
  let saveDataEnabled = false;

  const ROUTE_LIMIT = 128;
  const ROUTE_TIMEOUT_MS = 1500;
  const routes = new Map();
  let nextRoute = 0;

  function settle(route, response) {
    if (!routes.delete(route.id)) return;
    clearTimeout(route.timer);
    route.resolve(response && typeof response === 'object' ? response : { cancel: false });
  }

  function requestDocument(details) {
    const tabId = details.tabId;
    const frameId = details.frameId;
    if (!Number.isInteger(tabId) || tabId < 0 ||
        !Number.isInteger(frameId) || frameId < 0 || routes.size >= ROUTE_LIMIT) {
      return Promise.resolve({ cancel: false });
    }
    return new Promise(resolve => {
      const route = { id: ++nextRoute, resolve, timer: null };
      route.timer = setTimeout(() => settle(route, { cancel: false }), ROUTE_TIMEOUT_MS);
      routes.set(route.id, route);
      try {
        // Gecko awaits this exact handler's Promise. The global control port has no
        // document attribution and cannot evaluate, acknowledge or steal a route.
        Promise.resolve(browser.tabs.sendMessage(tabId, {
          type: 'hyperdm-filter',
          request: request(details),
        }, { frameId })).then(result => settle(route, result), () => settle(route, { cancel: false }));
      } catch (_) {
        settle(route, { cancel: false });
      }
    });
  }

  controlPort.onMessage.addListener(message => {
    if (message.type === 'privacy') {
      filteringEnabled = message.filteringEnabled === true;
      saveDataEnabled = message.saveData === true;
    }
  });

  function request(details) {
    const topDocument = details.type === 'main_frame' && details.frameId === 0;
    return {
      url: String(details.url || ''),
      type: topDocument ? 'main_document' : String(details.type || 'other'),
      frameId: details.frameId,
      id: String(details.requestId || ''),
      // Gecko owns this internal request id; both routing queues use distinct correlation ids.
      sourceUrl: details.originUrl || details.initiator || (topDocument ? details.url : null),
    };
  }

  browser.webRequest.onBeforeRequest.addListener(details => {
    if (!filteringEnabled && !saveDataEnabled) return {};
    const headers = details.requestHeaders || [];
    return requestDocument(details).then(result => {
      if (saveDataEnabled && result.saveData === true) {
        return {
          requestHeaders: [...headers.filter(h => h.name.toLowerCase() !== 'save-data'),
            { name: 'Save-Data', value: 'on' }],
        };
      }
      return { cancel: result.cancel === true };
    }, () => ({ cancel: false }));
  }, { urls: ['<all_urls>'] }, ['blocking']);
})();
