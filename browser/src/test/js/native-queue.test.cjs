const assert = require('node:assert/strict');
const NativeRequestQueue = require('../../../src/main/assets/extensions/hyperdm/native-queue.js');

class Event {
  constructor() { this.listeners = []; }
  addListener(listener) { this.listeners.push(listener); }
  removeListener(listener) { this.listeners = this.listeners.filter(item => item !== listener); }
  fire(value) { for (const listener of [...this.listeners]) listener(value); }
}
class Port {
  constructor() { this.onMessage = new Event(); this.onDisconnect = new Event(); this.sent = []; }
  postMessage(message) { this.sent.push(message); }
}

run().catch(error => { console.error(error); process.exitCode = 1; });
async function run() {
  const port = new Port();
  const queue = new NativeRequestQueue(port, { limit: 2, timeoutMs: 20 });
  const first = queue.request('filter', { url: 'https://a.example/', id: 'gecko-1', frameId: 0 });
  const second = queue.request('filter', { url: 'https://b.example/', id: 'gecko-2', frameId: 0 });
  const overflow = queue.request('filter', { url: 'https://overflow.example/' });
  assert.equal((await overflow).cancel, false);
  assert.equal(queue.pending.size, 2);
  assert.notEqual(port.sent[0].requestId, port.sent[0].id);
  assert.equal(port.sent[0].id, 'gecko-1');
  port.onMessage.fire({ type: 'filter-result', requestId: 'wrong-id', cancel: true });
  assert.equal(queue.pending.size, 2);
  port.onMessage.fire({ type: 'filter-result', requestId: port.sent[1].requestId, cancel: true });
  assert.equal((await second).cancel, true);
  assert.equal((await first).cancel, false); // timed out, not blocked

  const beforeDisconnect = queue.request('cosmetic', { url: 'https://a.example/' });
  port.onDisconnect.fire();
  assert.equal((await beforeDisconnect).cancel, false);
  assert.equal(queue.pending.size, 0);
  assert.equal(port.onMessage.listeners.length, 0);
  assert.equal(port.onDisconnect.listeners.length, 0);
  assert.equal((await queue.request('filter', {})).cancel, false);

  const secondPort = new Port();
  const secondQueue = new NativeRequestQueue(secondPort, { timeoutMs: 100 });
  secondPort.onMessage.fire({ requestId: 1, cancel: true }); // not a valid native correlation id
  const closed = secondQueue.request('cosmetic-create', {});
  secondPort.onDisconnect.fire();
  assert.equal((await closed).cancel, false);
  secondQueue.close(); // idempotent callback removal
  console.log('native queue contracts: 13 assertions passed');
}
