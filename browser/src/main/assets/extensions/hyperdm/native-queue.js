(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.NativeRequestQueue = factory();
})(typeof self !== 'undefined' ? self : globalThis, function () {
  'use strict';
  return class NativeRequestQueue {
    constructor(port, { limit = 128, timeoutMs = 1500 } = {}) {
      this.port = port;
      this.limit = limit;
      this.timeoutMs = timeoutMs;
      this.pending = new Map();
      this.nextId = 0;
      this.disconnected = false;
      this.onMessage = message => {
        if (!message || typeof message.requestId !== 'string') return;
        const request = this.pending.get(message.requestId);
        if (!request) return; // Untrusted, duplicate or late replies cannot settle another request.
        this.finish(request, { cancel: message.cancel === true, result: message });
      };
      this.onDisconnect = () => this.close();
      port.onMessage.addListener(this.onMessage);
      port.onDisconnect.addListener(this.onDisconnect);
    }

    finish(request, response) {
      if (!this.pending.delete(request.id)) return;
      clearTimeout(request.timer);
      request.resolve(response);
    }

    request(operation, payload = {}) {
      return new Promise(resolve => {
        if (this.disconnected || this.pending.size >= this.limit) {
          resolve({ cancel: false });
          return;
        }
        const id = 'hyperdm-' + ++this.nextId;
        const request = {
          id,
          resolve,
          timer: setTimeout(() => this.finish(request, { cancel: false }), this.timeoutMs),
        };
        const requestId = id;
        const message = { ...payload, operation, requestId };
        if (payload.id !== undefined) message.id = payload.id;
        this.pending.set(id, request);
        try {
          this.port.postMessage(message);
        } catch (_) {
          this.finish(request, { cancel: false });
        }
      });
    }

    close() {
      if (this.disconnected) return;
      this.disconnected = true;
      for (const request of [...this.pending.values()]) this.finish(request, { cancel: false });
      this.port.onMessage.removeListener(this.onMessage);
      this.port.onDisconnect.removeListener(this.onDisconnect);
    }
  };
});
