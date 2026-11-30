import test from 'node:test';
import assert from 'node:assert/strict';
import { isEmail, normalizeEmail, safeHref } from './validation.js';

test('accepts college and generic email addresses', () => {
  assert.equal(isEmail('4MT24CS001@mite.ac.in'), true);
  assert.equal(isEmail('student@gmail.com'), true);
  assert.equal(isEmail('teacher@outlook.com'), true);
});

test('college email matching is case-insensitive and trims whitespace', () => {
  assert.equal(isEmail('  4mt24ai001@MITE.AC.IN  '), true);
  assert.equal(normalizeEmail('  4MT24AI001@MITE.AC.IN  '), '4mt24ai001@mite.ac.in');
});

test('rejects invalid college structures, incorrect college domains, and malformed email', () => {
  assert.equal(isEmail('4MT24C001@mite.ac.in'), false);
  assert.equal(isEmail('4MT24CS001@mite.com'), false);
  assert.equal(isEmail('student@mite.ac.in'), false);
  assert.equal(isEmail('missing-domain'), false);
  assert.equal(isEmail('student@@gmail.com'), false);
});

test('safeHref allows only http and https URLs', () => {
  assert.equal(safeHref('https://github.com/octocat'), 'https://github.com/octocat');
  assert.equal(safeHref('  http://example.com/demo  '), 'http://example.com/demo');
  assert.equal(safeHref('javascript:alert(1)'), null);
  assert.equal(safeHref('data:text/html,<script>alert(1)</script>'), null);
  assert.equal(safeHref('not-a-url'), null);
  assert.equal(safeHref(''), null);
  assert.equal(safeHref(null), null);
});
