// Node test for the W13-12 new-password capture path of the autofill content script
// (browser/src/main/assets/extensions/hyperdm/autofill.js).
//
// Run with: node --test browser/src/test/js/autofill-newpassword.test.cjs
//
// The script is loaded exactly as the extension loads it (CommonJS export) and driven through
// createDetectorEnv / detectForms / createClient against a minimal fake DOM. Nothing here
// touches a browser, GeckoView or the network.
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');

const autofill = require(
  path.resolve(__dirname, '../../main/assets/extensions/hyperdm/autofill.js'),
);

let nextOrder = 0;

function makeInput({ type = 'text', autocomplete = null, value = '', parent = null } = {}) {
  const el = {
    tagName: 'INPUT',
    type,
    value,
    disabled: false,
    readOnly: false,
    isConnected: true,
    order: nextOrder++,
    attrs: autocomplete ? { autocomplete } : {},
    getAttribute(name) {
      return Object.prototype.hasOwnProperty.call(this.attrs, name) ? this.attrs[name] : null;
    },
    getClientRects() {
      return [{ width: 10, height: 10 }];
    },
    compareDocumentPosition(other) {
      if (other === this) return 0;
      return other.order > this.order ? 4 : 2;
    },
  };
  el.parentElement = parent;
  return el;
}

function makeForm() {
  return {
    tagName: 'FORM',
    order: nextOrder++,
    parentElement: null,
  };
}

function makeEnv({ inputs, form }) {
  const doc = {
    documentElement: { tagName: 'HTML' },
    body: { tagName: 'BODY' },
    querySelectorAll(selector) {
      return selector === 'input' ? inputs : [];
    },
    addEventListener() {},
  };
  const posted = [];
  const port = {
    postMessage(message) {
      posted.push(message);
    },
    onMessage: { addListener() {} },
    onDisconnect: { addListener() {} },
  };
  const browserApi = {
    runtime: {
      connectNative() {
        return port;
      },
    },
  };
  const win = {
    location: { origin: 'https://example.com' },
    top: {},
    self: {},
    addEventListener() {},
  };
  win.top = win;
  win.self = win;
  const client = autofill.createClient(autofill.createDetectorEnv(), {
    browser: () => browserApi,
    document: doc,
    window: win,
    location: win.location,
    setTimeoutFn: () => 1,
    clearTimeoutFn: () => {},
  });
  client.start();
  return { client, posted, form };
}

function types(posted) {
  return posted.map((message) => message.type);
}

test('detectForms classifies new-password fields from autocomplete and the two-box heuristic', () => {
  const form = makeForm();
  const email = makeInput({ type: 'email', autocomplete: 'email', parent: form });
  const declaredNew = makeInput({ type: 'password', autocomplete: 'new-password', parent: form });
  const first = makeInput({ type: 'password', parent: form });
  const second = makeInput({ type: 'password', parent: form });
  const env = autofill.createDetectorEnv();
  const detection = autofill.detectForms(
    {
      documentElement: { tagName: 'HTML' },
      body: { tagName: 'BODY' },
      querySelectorAll: () => [email, declaredNew],
    },
    env,
  );
  const kinds = detection.forms[0].fields.map((field) => field.kind);
  assert.deepEqual(kinds, ['username', 'newPassword']);

  // Two unspecified password boxes in one form are the signup / change-password heuristic.
  const envTwo = autofill.createDetectorEnv();
  const detectionTwo = autofill.detectForms(
    {
      documentElement: { tagName: 'HTML' },
      body: { tagName: 'BODY' },
      querySelectorAll: () => [email, first, second],
    },
    envTwo,
  );
  assert.deepEqual(
    detectionTwo.forms[0].fields.map((field) => field.kind),
    ['username', 'newPassword', 'newPassword'],
  );
});

test('signup form submit posts newPasswordSubmitted with the typed credential', () => {
  const form = makeForm();
  const email = makeInput({ type: 'email', autocomplete: 'email', value: ' alice@example.com ', parent: form });
  const newPw = makeInput({ type: 'password', autocomplete: 'new-password', value: 's3cret-pw-xyz', parent: form });
  const { client, posted } = makeEnv({ inputs: [email, newPw], form });

  assert.equal(client.captureSubmission({ target: form }), true);
  assert.equal(types(posted).includes('formSubmitted'), false);
  const capture = posted.find((message) => message.type === 'newPasswordSubmitted');
  assert.ok(capture, 'expected a newPasswordSubmitted message');
  assert.deepEqual(Object.keys(capture).sort(), [
    'documentToken',
    'formId',
    'password',
    'protocol',
    'type',
    'username',
    'v',
  ]);
  assert.equal(capture.protocol, autofill.PROTOCOL);
  assert.equal(capture.username, 'alice@example.com');
  assert.equal(capture.password, 's3cret-pw-xyz');
});

test('change-password form with two agreeing new-password boxes is captured', () => {
  const form = makeForm();
  const email = makeInput({ type: 'text', autocomplete: 'username', value: 'alice', parent: form });
  const newPw = makeInput({ type: 'password', autocomplete: 'new-password', value: 'n3w-secret', parent: form });
  const confirm = makeInput({ type: 'password', autocomplete: 'new-password', value: 'n3w-secret', parent: form });
  const { client, posted } = makeEnv({ inputs: [email, newPw, confirm], form });

  assert.equal(client.captureSubmission({ target: form }), true);
  const capture = posted.find((message) => message.type === 'newPasswordSubmitted');
  assert.ok(capture);
  assert.equal(capture.password, 'n3w-secret');
});

test('mismatched or empty new-password boxes are never captured', () => {
  const form = makeForm();
  const email = makeInput({ type: 'email', autocomplete: 'email', value: 'alice@example.com', parent: form });
  const newPw = makeInput({ type: 'password', autocomplete: 'new-password', value: 'n3w-secret', parent: form });
  const confirm = makeInput({ type: 'password', autocomplete: 'new-password', value: 'different', parent: form });
  const mismatch = makeEnv({ inputs: [email, newPw, confirm], form });
  assert.equal(mismatch.client.captureSubmission({ target: form }), false);
  assert.equal(types(mismatch.posted).includes('newPasswordSubmitted'), false);

  const formTwo = makeForm();
  const emailTwo = makeInput({ type: 'email', autocomplete: 'email', value: 'alice@example.com', parent: formTwo });
  const emptyNew = makeInput({ type: 'password', autocomplete: 'new-password', value: '', parent: formTwo });
  const empty = makeEnv({ inputs: [emailTwo, emptyNew], form: formTwo });
  assert.equal(empty.client.captureSubmission({ target: formTwo }), false);
  assert.equal(types(empty.posted).includes('newPasswordSubmitted'), false);
});

test('signup form without a username field is never captured', () => {
  const form = makeForm();
  const newPw = makeInput({ type: 'password', autocomplete: 'new-password', value: 'n3w-secret', parent: form });
  const { client, posted } = makeEnv({ inputs: [newPw], form });
  assert.equal(client.captureSubmission({ target: form }), false);
  assert.equal(types(posted).includes('newPasswordSubmitted'), false);
});

test('login form still posts formSubmitted and never newPasswordSubmitted', () => {
  const form = makeForm();
  const email = makeInput({ type: 'email', autocomplete: 'username', value: 'alice@example.com', parent: form });
  const password = makeInput({ type: 'password', autocomplete: 'current-password', value: 'login-secret', parent: form });
  const { client, posted } = makeEnv({ inputs: [email, password], form });

  assert.equal(client.captureSubmission({ target: form }), true);
  assert.equal(types(posted).includes('newPasswordSubmitted'), false);
  const capture = posted.find((message) => message.type === 'formSubmitted');
  assert.ok(capture);
  assert.equal(capture.password, 'login-secret');
});
