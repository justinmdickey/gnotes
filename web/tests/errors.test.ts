// Tests for web/src/lib/errors.ts. Run with: node --test tests/errors.test.ts
import assert from "node:assert/strict";
import test from "node:test";
import { messageFor, UNREACHABLE } from "../src/lib/errors.ts";

test("401 while signing in", () => {
  assert.equal(messageFor(401, undefined, true), "Wrong username or password.");
  assert.equal(messageFor(401, "Bad creds", true), "Wrong username or password.");
});

test("401 not signing in", () => {
  assert.equal(messageFor(401, undefined, false), "You were signed out. Sign in again.");
  assert.equal(messageFor(401, "expired", false), "You were signed out. Sign in again.");
});

test("429", () => {
  assert.equal(messageFor(429, undefined), "Too many attempts. Wait a minute and try again.");
  assert.equal(messageFor(429, "slow down"), "Too many attempts. Wait a minute and try again.");
});

test("403 with server message", () => {
  assert.equal(messageFor(403, "Read only"), "Read only");
  assert.equal(messageFor(403, undefined), "You can only view this.");
  assert.equal(messageFor(403, ""), "You can only view this.");
  assert.equal(messageFor(403, "   "), "You can only view this.");
});

test("404 with server message", () => {
  assert.equal(messageFor(404, "Note was deleted"), "Note was deleted");
  assert.equal(messageFor(404, undefined), "That is gone or not shared with you.");
  assert.equal(messageFor(404, ""), "That is gone or not shared with you.");
  assert.equal(messageFor(404, "  \t "), "That is gone or not shared with you.");
});

test("500+ server error", () => {
  assert.equal(messageFor(500, undefined), "The server had a problem (error 500).");
  assert.equal(messageFor(502, ""), "The server had a problem (error 502).");
  assert.equal(messageFor(502, "Bad Gateway"), "The server had a problem (error 502).");
  assert.equal(messageFor(503, "  "), "The server had a problem (error 503).");
});

test("other status with server message", () => {
  assert.equal(messageFor(409, "conflict!"), "conflict!");
  assert.equal(messageFor(413, "too big"), "too big");
  assert.equal(messageFor(400, undefined), "The server said no (error 400).");
  assert.equal(messageFor(400, ""), "The server said no (error 400).");
  assert.equal(messageFor(418, "   "), "The server said no (error 418).");
});

test("UNREACHABLE constant", () => {
  assert.equal(UNREACHABLE, "Couldn't reach the server.");
});
