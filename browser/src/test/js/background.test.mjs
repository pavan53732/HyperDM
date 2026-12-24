import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const sent = [];
const browser = {
  webRequest: { onHeadersReceived: { addListener() {} } },
  runtime: {
    sendNativeMessage(_app, message) { sent.push(message); },
    onMessage: { addListener() {} },
  },
};
const load = () => new Function('browser', readFileSync(new URL('../../main/assets/extensions/hyperdm/background.js', import.meta.url), 'utf8') + '\nreturn { captureResponse, mediaLength, shouldCapture, reportPageMedia };')(browser);

test('206 object total supersedes the small chunk Content-Length', () => {
  const { mediaLength } = load();
  assert.equal(mediaLength(206, '225000', 'bytes 0-224999/40000000'), 40000000);
  assert.equal(mediaLength(200, '225000', null), 225000);
  assert.equal(mediaLength(206, '225000', 'bytes 0-224999/*'), null);
});

test('repeat segment flood does not send native cards', () => {
  const { captureResponse } = load();
  for (let i = 0; i < 67; i++) {
    assert.equal(captureResponse({ url: `https://cdn.example/v/chunk-${i}.ts?token=private`, statusCode: 200, responseHeaders: [{ name: 'content-type', value: 'video/mp2t' }, { name: 'content-length', value: '225000' }] }), false);
    assert.equal(captureResponse({ url: `https://cdn.example/v/segment-${i}.m4s`, statusCode: 200, responseHeaders: [{ name: 'content-type', value: 'video/mp4' }] }), false);
  }
  assert.equal(sent.length, 0);
  assert.equal(captureResponse({ url: 'https://cdn.example/standalone.m4s', statusCode: 200, responseHeaders: [{ name: 'content-type', value: 'video/mp4' }] }), false);
  assert.equal(captureResponse({ url: 'https://cdn.example/movie.mp4?token=private', statusCode: 206, responseHeaders: [{ name: 'Content-Type', value: 'video/mp4' }, { name: 'Content-Length', value: '225000' }, { name: 'Content-Range', value: 'bytes 0-224999/40000000' }] }), true);
  assert.equal(sent.at(-1).contentLength, 40000000);
  assert.equal(captureResponse({ url: 'https://cdn.example/part1.mp4', statusCode: 200, responseHeaders: [{ name: 'content-type', value: 'video/mp4' }] }), true);
  assert.equal(captureResponse({ url: 'https://cdn.example/segment-1.m3u8', statusCode: 200, responseHeaders: [{ name: 'content-type', value: 'application/x-mpegURL' }] }), true);
});

test('configured type suppression is not reversible by an untrusted page', () => {
  const { captureResponse, reportPageMedia } = load();
  assert.equal(reportPageMedia({ url: 'https://cdn.example/v/chunk-2.ts' }), false);
  assert.equal(captureResponse({ url: 'https://cdn.example/full.mkv', statusCode: 200, responseHeaders: [{ name: 'content-type', value: 'video/x-matroska' }] }, new Set(['mkv'])), false);
});
