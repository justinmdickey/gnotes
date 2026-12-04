// The tag examples server/src/tags.rs and web/src/lib/tags.ts agree on, as a test of the web
// side. Run with: node --test tests/tags.test.ts (Node strips the types; nothing else is needed).
import assert from "node:assert/strict";
import test from "node:test";
import { tagsInLine } from "../src/lib/tags.ts";

/** The tags of a whole note's text, per line, as the server's `parse` returns them for it. */
function parse(body: string): string[] {
  const out: string[] = [];
  let fence: string | null = null;
  for (const line of body.split("\n")) {
    const trimmed = line.trimStart();
    if (fence) {
      if (trimmed.startsWith(fence)) fence = null;
      continue;
    }
    if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
      fence = trimmed.slice(0, 3);
      continue;
    }
    for (const { tag } of tagsInLine(line)) if (!out.includes(tag)) out.push(tag);
  }
  return out;
}

test("tags are words after a hash", () => {
  // A tag: a letter, then letters, digits, "_" "-" or "/".
  assert.deepEqual(parse("#work"), ["work"]);
  assert.deepEqual(parse("buy milk #work #groceries"), ["work", "groceries"]);
  assert.deepEqual(parse("#home/garden"), ["home/garden"]);
  assert.deepEqual(parse("plan (for #2026-plans)? no: (#work-days_2)"), ["work-days_2"]);
  // The "#" starts a line or follows whitespace or "(".
  assert.deepEqual(parse("text #tag"), ["tag"]);
  // A digit first doesn't count.
  assert.deepEqual(parse("#2026-plans"), []);
  // Markdown headings aren't tags.
  assert.deepEqual(parse("# Title\n## Second\n####### x"), []);
  // Code holds none, inline or fenced.
  assert.deepEqual(parse("run `#work` now"), []);
  assert.deepEqual(parse("run `#work` and #real now"), ["real"]);
  assert.deepEqual(parse("```\n#notatag\n```\n#real"), ["real"]);
  // A URL's fragment isn't one.
  assert.deepEqual(parse("see https://x.com/#frag"), []);
  // Nor is one inside a [[wiki link]].
  assert.deepEqual(parse("[[see #wiki]] and [[Note]]"), []);
  // Tags compare case-insensitively and are stored lowercased, each once.
  assert.deepEqual(parse("#Work then #work then #WORK"), ["work"]);
});

test("tagsInLine gives the offset of the #", () => {
  assert.deepEqual(tagsInLine("say #work now"), [{ tag: "work", from: 4 }]);
  assert.deepEqual(tagsInLine("(#home/garden)"), [{ tag: "home/garden", from: 1 }]);
});