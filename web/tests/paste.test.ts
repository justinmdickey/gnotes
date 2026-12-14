// Tests for link paste logic. Run with: node --test tests/paste.test.ts
import assert from "node:assert/strict";
import test from "node:test";
import { linkPaste } from "../src/lib/paste.ts";

test("linkPaste returns formatted link when selected is text and pasted is a URL", () => {
  assert.equal(linkPaste("docs", "https://example.com"), "[docs](https://example.com)");
});

test("linkPaste returns null when selected is empty", () => {
  assert.equal(linkPaste("", "https://example.com"), null);
});

test("linkPaste returns null when selected contains newline", () => {
  assert.equal(linkPaste("a\nb", "https://example.com"), null);
});

test("linkPaste returns null when pasted is not a URL", () => {
  assert.equal(linkPaste("x", "not a url"), null);
});

test("linkPaste escapes ] in selected text", () => {
  assert.equal(linkPaste("a]b", "https://example.com"), "[a\\]b](https://example.com)");
});

test("linkPaste trims whitespace from URL", () => {
  assert.equal(linkPaste("test", "  https://example.com  "), "[test](https://example.com)");
});

test("linkPaste rejects URLs without http/https scheme", () => {
  assert.equal(linkPaste("x", "ftp://example.com"), null);
  assert.equal(linkPaste("x", "www.example.com"), null);
});
