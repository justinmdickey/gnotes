// The quick-open palette's ranking, as the server-agnostic web/tests/tags.test.ts style:
// Run with: node --test tests/quickOpen.test.ts (Node strips the types; nothing else is needed).
import assert from "node:assert/strict";
import test from "node:test";
import { rank } from "../src/lib/quickOpen.ts";

/** One note per id, with a title and an updated_at, as the cached tree holds them. */
function note(id: string, title: string, updated_at: number) {
  return { id, title, updated_at };
}

test("an empty query offers the most recently updated notes", () => {
  const notes = [note("a", "Apple", 30), note("b", "Banana", 10), note("c", "Cherry", 20)];
  assert.deepEqual(rank(notes, "").map((n) => n.id), ["a", "c", "b"]);
});

test("the limit caps the list", () => {
  const notes = [note("a", "Apple", 1), note("b", "Banana", 2), note("c", "Cherry", 3)];
  assert.equal(rank(notes, "", 2).length, 2);
  assert.equal(rank(notes, "a", 2).length, 2);
});

test("title starts come before word starts, word starts before contains", () => {
  // "We" starts the title of no note here, so the word start ("Weekly") outranks the match inside
  // ("the week"), and a plain containment ("Flower") comes last.
  const notes = [note("f", "Flower", 60), note("w", "Notes for the week", 80), note("s", "Weekly sync", 90)];
  assert.deepEqual(rank(notes, "we").map((n) => n.id), ["s", "w", "f"]);
});

test("ties rank by updated_at, most recent first", () => {
  const notes = [note("old", "Weekly planning", 10), note("new", "Weekly report", 20)];
  assert.deepEqual(rank(notes, "weekly").map((n) => n.id), ["new", "old"]);
});

test("matching is case-insensitive", () => {
  const notes = [note("a", "Weekly sync", 10), note("b", "Sneaky", 20)];
  assert.deepEqual(rank(notes, "WEEKLY").map((n) => n.id), ["a"]);
});

test("untitled notes match and show as New Note", () => {
  const notes = [note("a", "", 10), note("b", "New Note plan", 20)];
  assert.deepEqual(rank(notes, "new").map((n) => n.id), ["b", "a"]);
});

test("notes that do not match are left out", () => {
  const notes = [note("a", "Apple", 10), note("b", "Banana", 20)];
  assert.deepEqual(rank(notes, "zzz"), []);
});
