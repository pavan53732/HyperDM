const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const NativeRequestQueue = require('../../../src/main/assets/extensions/hyperdm/native-queue.js');

class Event {
  constructor() { this.listeners = []; }
  addListener(listener) { this.listeners.push(listener); }
  removeListener(listener) { this.listeners = this.listeners.filter(item => item !== listener); }
  fire(...args) { return this.listeners.map(listener => listener(...args)); }
}
class Port {
  constructor(name) { this.name = name; this.onMessage = new Event(); this.onDisconnect = new Event(); this.sent = []; }
  postMessage(message) { this.sent.push(message); }
  disconnect() { this.onDisconnect.fire(); }
}

class Harness {
  constructor() {
    this.beforeRequest = new Event();
    this.controlPorts = [];
    this.documents = new Map();
    this.nativePorts = [];
    this.matchedBlocks = 0;
    this.routed = [];
    this.deferRoutes = false;
    this.heldRoutes = [];
    const controlRuntime = {
      connectNative: (app, options) => {
        assert.equal(app, 'hyperdm');
        const port = new Port('global-control');
        this.controlPorts.push(port);
        return port;
      },
    };
    const backgroundBrowser = {
      runtime: controlRuntime,
      webRequest: { onBeforeRequest: this.beforeRequest },
      tabs: {
        sendMessage: (tabId, message, options) => new Promise((resolve, reject) => {
          const deliver = () => {
            const target = this.documents.get(`${tabId}:${options && options.frameId}`);
            if (!target) { reject(new Error('Unknown document')); return; }
            const route = { tabId, frameId: options.frameId, message };
            this.routed.push(route);
            route.response = target.messages.fire(message)[0];
            resolve(route.response);
          };
          if (this.deferRoutes) this.heldRoutes.push(deliver);
          else deliver();
        }),
      },
    };
    this.run('filter.js', backgroundBrowser);
  }

  run(file, browser) {
    const document = {
      readyState: 'loading',
      documentElement: { style: {}, appendChild() {} },
      head: { appendChild() {} },
      addEventListener() {}, removeEventListener() {},
      getElementById() { return null; },
      createElement() { return { style: {} }; },
    };
    const filename = path.join(__dirname, '../../../src/main/assets/extensions/hyperdm', file);
    vm.runInNewContext(fs.readFileSync(filename, 'utf8'), {
      browser, NativeRequestQueue, document, location: { hostname: 'news.example', href: 'https://news.example/' },
      setTimeout, clearTimeout, console, window: { addEventListener() {} },
    }, { filename });
  }

  addDocument(tabId, frameId) {
    const messages = new Event();
    const target = { messages, nativePort: null };
    this.documents.set(`${tabId}:${frameId}`, target);
    const browser = {
      runtime: {
        connectNative: (app, options) => {
          assert.equal(app, 'hyperdm');
          assert.deepEqual({ ...options }, { name: 'privacy-document' });
          target.nativePort = new Port(`document-${tabId}-${frameId}`);
          this.nativePorts.push(target.nativePort);
          return target.nativePort;
        },
        onMessage: messages,
      },
    };
    this.run('cosmetic.js', browser);
    return target;
  }

  flushRoutes() {
    for (const deliver of this.heldRoutes.splice(0)) deliver();
  }

  request(tabId = 7, frameId = 0, url = 'https://ads.example/banner.js') {
    return this.beforeRequest.fire({
      tabId, frameId, requestId: `gecko-${tabId}-${frameId}`, url,
      type: frameId === 0 ? 'main_frame' : 'script', originUrl: 'https://news.example/',
    }, { urls: ['<all_urls>'] })[0];
  }

  resolveFilter(port, cancel) {
    const request = port.sent.filter(message => message.operation === 'filter').at(-1);
    assert.ok(request, 'document sends its own native filter request');
    assert.notEqual(request.requestId, request.id);
    if (cancel) this.matchedBlocks++;
    port.onMessage.fire({ type: 'filter-result', requestId: request.requestId, cancel });
  }
}

run().catch(error => { console.error(error); process.exitCode = 1; });
const delay = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds));
async function run() {
  const harness = new Harness();
  harness.controlPorts[0].onMessage.fire({ type: 'privacy', filteringEnabled: true });
  const document = harness.addDocument(7, 0);
  const decision = harness.request();
  assert.equal(harness.controlPorts[0].sent.length, 0, 'global control port cannot evaluate filters');
  harness.resolveFilter(document.nativePort, true);
  assert.equal((await decision).cancel, true);
  assert.equal(harness.matchedBlocks, 1, 'only the exact document resolver records a bound block');

  const unknown = await harness.request(99, 0);
  const unknownFrame = await harness.request(7, 3);
  assert.equal(unknown.cancel, false, 'an unknown first-load document fails open');
  assert.equal(unknownFrame.cancel, false, 'an unknown frame cannot use another document');
  assert.equal(harness.matchedBlocks, 1, 'unknown documents cannot invent blocked hits');

  const unrelated = harness.request(7, 0);
  const nativeRequest = document.nativePort.sent.at(-1);
  document.nativePort.onMessage.fire({ type: 'filter-result', requestId: 'unrelated-native', cancel: true });
  harness.controlPorts[0].onMessage.fire({ type: 'filter-result', requestId: nativeRequest.requestId, cancel: true });
  assert.equal(harness.routed.at(-1).frameId, 0);
  harness.resolveFilter(document.nativePort, false);
  assert.equal((await unrelated).cancel, false, 'global and unrelated replies cannot settle an exact request');
  assert.equal(harness.matchedBlocks, 1, 'unrelated replies cannot fabricate block counts');

  const disconnected = harness.request(7, 0);
  document.nativePort.disconnect();
  assert.equal((await disconnected).cancel, false, 'disconnect fails open every outstanding document request');

  const lateHarness = new Harness();
  lateHarness.controlPorts[0].onMessage.fire({ type: 'privacy', filteringEnabled: true });
  const lateDocument = lateHarness.addDocument(8, 0);
  lateHarness.deferRoutes = true;
  const timedOut = lateHarness.request(8, 0);
  assert.equal((await timedOut).cancel, false);
  lateHarness.deferRoutes = false;
  lateHarness.flushRoutes();
  const lateRequest = lateDocument.nativePort.sent.at(-1);
  assert.ok(lateRequest);
  const lateResponse = lateHarness.routed.at(-1).response;
  lateDocument.nativePort.onMessage.fire({ type: 'filter-result', requestId: lateRequest.requestId, cancel: true });
  assert.equal((await lateResponse).cancel, true);
  assert.equal(lateHarness.routed.length, 1);
  const afterLate = lateHarness.request(8, 0);
  lateDocument.nativePort.onMessage.fire({ type: 'filter-result', requestId: lateRequest.requestId, cancel: true });
  lateHarness.resolveFilter(lateDocument.nativePort, false);
  assert.equal((await afterLate).cancel, false, 'a late result cannot settle a later request');
  assert.equal(lateHarness.controlPorts[0].sent.length, 0, 'no global ack exists for expired routes');
  assert.equal(lateHarness.matchedBlocks, 0, 'late native and routed replies cannot create a hit');

  const overflowHarness = new Harness();
  overflowHarness.controlPorts[0].onMessage.fire({ type: 'privacy', filteringEnabled: true });
  const overflowDocument = overflowHarness.addDocument(9, 0);
  const bounded = Array.from({ length: 128 }, (_, index) => overflowHarness.request(9, 0, `https://ads.example/${index}`));
  const overflow = await overflowHarness.request(9, 0);
  assert.equal(overflow.cancel, false, 'global overflow cannot reach the document resolver');
  assert.equal(overflowDocument.nativePort.sent.filter(message => message.operation === 'filter').length, 128);
  for (let index = 0; index < 128; index++) overflowHarness.resolveFilter(overflowDocument.nativePort, index === 0);
  const resolved = await Promise.all(bounded);
  assert.equal(resolved.filter(result => result.cancel).length, 1);
  assert.equal(overflowHarness.matchedBlocks, 1, 'overflow never creates an extra bound count');
  console.log('document filter routing: exact match and 128-request bounds passed; unknown/global/late/disconnected/overflow fail open');
}
