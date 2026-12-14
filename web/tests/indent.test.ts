// The indent/outdent examples the web editor and the Android app agree on, as a test of
// the web side. Run with: node --test tests/indent.test.ts (Node strips the types;
// nothing else is needed).
import assert from "node:assert/strict";
import test from "node:test";
import { indentLine } from "../src/lib/indent.ts";

test("Tab indents a list line by two spaces", () => {
  assert.equal(indentLine("- a", 1), "  - a");
  assert.equal(indentLine("1. a", 1), "  1. a");
  assert.equal(indentLine("- [ ] a", 1), "  - [ ] a");
  // It stacks: each press is one level.
  assert.equal(indentLine("  - a", 1), "    - a");
});

test("Shift+Tab outdents by one level", () => {
  assert.equal(indentLine("  - [ ] a", -1), "- [ ] a");
  assert.equal(indentLine("\t- a", -1), "- a");
  // Three spaces are two plus one; one press takes off two.
  assert.equal(indentLine("   - a", -1), " - a");
});

test("plain lines are never touched", () => {
  assert.equal(indentLine("plain", 1), null);
  assert.equal(indentLine("plain", -1), null);
  // A list line at level zero can't go out further.
  assert.equal(indentLine("- a", -1), null);
  assert.equal(indentLine("# heading", 1), null);
  assert.equal(indentLine("> quote", 1), null);
});
