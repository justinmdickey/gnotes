// Formatting commands for the toolbar and shortcuts. They edit the Markdown directly.
import { completionStatus } from "@codemirror/autocomplete";
import { syntaxTree } from "@codemirror/language";
import { EditorSelection, Prec, type EditorState } from "@codemirror/state";
import { keymap, type EditorView } from "@codemirror/view";
import { EMBED } from "./attachments";
import { indentLine } from "./indent";

export type Block = "title" | "heading" | "subheading" | "body" | "check" | "bullet" | "number" | "quote";
export type Inline = "bold" | "italic" | "strike" | "code";

const PREFIX: Record<Block, string> = {
  title: "# ",
  heading: "## ",
  subheading: "### ",
  body: "",
  check: "- [ ] ",
  bullet: "- ",
  number: "1. ",
  quote: "> ",
};

const MARK: Record<Inline, string> = { bold: "**", italic: "*", strike: "~~", code: "`" };

const BLOCK_PATTERNS: [Block, RegExp][] = [
  ["check", /^(\s*)[-*+] \[[ xX]\] /],
  ["bullet", /^(\s*)[-*+] /],
  ["number", /^(\s*)\d+[.)] /],
  ["quote", /^(\s*)> ?/],
  ["subheading", /^(\s*)### /],
  ["heading", /^(\s*)## /],
  ["title", /^(\s*)# /],
];

export function blockOf(text: string): { block: Block; prefixLength: number; indent: string } {
  for (const [block, re] of BLOCK_PATTERNS) {
    const m = text.match(re);
    if (m) return { block, prefixLength: m[0].length, indent: m[1] };
  }
  return { block: "body", prefixLength: 0, indent: "" };
}

/** Sets every selected line to `block`, or back to body text if they all already are. */
export function setBlock(view: EditorView, block: Block): boolean {
  const { state } = view;
  const lines = new Map<number, { from: number; text: string }>();
  for (const r of state.selection.ranges) {
    for (let l = state.doc.lineAt(r.from).number; l <= state.doc.lineAt(r.to).number; l++) {
      const line = state.doc.line(l);
      lines.set(l, { from: line.from, text: line.text });
    }
  }
  // Photos and voice memos keep their own line; styles don't apply to them.
  const all = [...lines.values()].filter((l) => !EMBED.test(l.text));
  if (!all.length) return true;
  const target = all.every((l) => blockOf(l.text).block === block) ? "body" : block;
  let number = 1;
  const changes = all.map(({ from, text }) => {
    const cur = blockOf(text);
    const prefix = target === "number" ? `${number++}. ` : PREFIX[target];
    return { from: from + cur.indent.length, to: from + cur.prefixLength, insert: prefix };
  });
  // Map the cursor forward past an inserted marker, so typing starts inside the new block.
  const changeSet = state.changes(changes);
  const selection = state.selection.map(changeSet, 1);
  view.dispatch(state.update({ changes: changeSet, selection, scrollIntoView: true, userEvent: "input.format" }));
  view.focus();
  return true;
}

/** Wraps or unwraps the selection in an inline mark. With no selection, inserts a pair to type into. */
export function toggleInline(view: EditorView, kind: Inline): boolean {
  const mark = MARK[kind];
  const n = mark.length;
  const tr = view.state.changeByRange((range) => {
    const doc = view.state.doc;
    const before = doc.sliceString(range.from - n, range.from);
    const after = doc.sliceString(range.to, range.to + n);
    if (before === mark && after === mark) {
      return {
        changes: [
          { from: range.from - n, to: range.from },
          { from: range.to, to: range.to + n },
        ],
        range: EditorSelection.range(range.from - n, range.to - n),
      };
    }
    return {
      changes: [
        { from: range.from, insert: mark },
        { from: range.to, insert: mark },
      ],
      range: EditorSelection.range(range.from + n, range.to + n),
    };
  });
  view.dispatch(view.state.update(tr, { scrollIntoView: true, userEvent: "input.format" }));
  view.focus();
  return true;
}

/**
 * Indents or outdents every list line the selection touches, one level at a time, in a single
 * undo step. Does nothing when no touched line is a list line, so Tab keeps its normal focus
 * behaviour outside lists; the slash menu's own Tab binding wins while its popup is open.
 */
export function indentList(view: EditorView, dir: 1 | -1): boolean {
  const { state } = view;
  const lines = new Map<number, { from: number; text: string }>();
  for (const r of state.selection.ranges) {
    for (let l = state.doc.lineAt(r.from).number; l <= state.doc.lineAt(r.to).number; l++) {
      const line = state.doc.line(l);
      lines.set(l, { from: line.from, text: line.text });
    }
  }
  const changes = [...lines.values()].flatMap(({ from, text }): { from: number; to?: number; insert?: string }[] => {
    const next = indentLine(text, dir);
    if (next === null) return [];
    // Touch only the leading whitespace, so the cursor keeps its place in the text.
    return next.length > text.length
      ? [{ from, insert: next.slice(0, next.length - text.length) }]
      : [{ from, to: from + text.length - next.length }];
  });
  if (!changes.length) return false;
  const changeSet = state.changes(changes);
  const selection = state.selection.map(changeSet);
  view.dispatch(state.update({ changes: changeSet, selection, scrollIntoView: true, userEvent: "input.indent" }));
  view.focus();
  return true;
}

/** What the toolbar should show as active at the main cursor. */
export function activeFormats(state: EditorState): { block: Block; inline: Set<Inline> } {
  const head = state.selection.main.head;
  const block = blockOf(state.doc.lineAt(head).text).block;
  const inline = new Set<Inline>();
  for (let node: { name: string; parent: unknown } | null = syntaxTree(state).resolveInner(head, -1); node; node = node.parent as typeof node) {
    if (node.name === "StrongEmphasis") inline.add("bold");
    else if (node.name === "Emphasis") inline.add("italic");
    else if (node.name === "Strikethrough") inline.add("strike");
    else if (node.name === "InlineCode") inline.add("code");
  }
  return { block, inline };
}

/** Insert a Markdown link. With a selection, wrap as `[sel]()` and put the caret between the parentheses; with none, insert `[]()` with the caret between the brackets. */
export function insertLink(view: EditorView): boolean {
  const { state } = view;
  const sel = state.selection.main;
  const changeSet = state.changeByRange((range) => {
    if (!range.empty) {
      // Wrap selection as [sel]() with caret between parentheses
      const text = state.doc.sliceString(range.from, range.to);
      return {
        changes: { from: range.from, to: range.to, insert: `[${text}]()` },
        range: EditorSelection.range(range.from + text.length + 3, range.from + text.length + 3),
      };
    }
    // No selection: insert []() with caret between brackets
    return {
      changes: { from: range.from, insert: "[]()" },
      range: EditorSelection.range(range.from + 1, range.from + 1),
    };
  });
  view.dispatch(state.update(changeSet, { scrollIntoView: true, userEvent: "input.format" }));
  view.focus();
  return true;
}

/** Apple Notes shortcuts where the browser allows them. */
export const formatKeymap = [
  { key: "Mod-b", run: (v: EditorView) => toggleInline(v, "bold") },
  { key: "Mod-i", run: (v: EditorView) => toggleInline(v, "italic") },
  { key: "Mod-Shift-x", run: (v: EditorView) => toggleInline(v, "strike") },
  { key: "Mod-Shift-t", run: (v: EditorView) => setBlock(v, "title") },
  { key: "Mod-Shift-h", run: (v: EditorView) => setBlock(v, "heading") },
  { key: "Mod-Shift-j", run: (v: EditorView) => setBlock(v, "subheading") },
  { key: "Mod-Shift-b", run: (v: EditorView) => setBlock(v, "body") },
  { key: "Mod-Shift-l", run: (v: EditorView) => setBlock(v, "check") },
  { key: "Mod-Shift-7", run: (v: EditorView) => setBlock(v, "number") },
  { key: "Mod-Shift-8", run: (v: EditorView) => setBlock(v, "bullet") },
  // Only with words selected; otherwise Ctrl+K falls through to quick open (App.svelte).
  { key: "Mod-k", run: (v: EditorView) => !v.state.selection.main.empty && insertLink(v) },
  // While the slash menu is open, its own bindings take Tab and Shift+Tab.
  { key: "Tab", run: (v: EditorView) => completionStatus(v.state) === null && indentList(v, 1) },
  { key: "Shift-Tab", run: (v: EditorView) => completionStatus(v.state) === null && indentList(v, -1) },
];

/** The hidden block marker that starts line `n`, or 0 in code and on photo lines, where text is literal. */
function markerLength(state: EditorState, n: number): number {
  const line = state.doc.line(n);
  if (EMBED.test(line.text)) return 0;
  for (let node: { name: string; parent: unknown } | null = syntaxTree(state).resolveInner(line.from, 1); node; node = node.parent as typeof node) {
    if (node.name === "FencedCode" || node.name === "CodeBlock") return 0;
  }
  return blockOf(line.text).prefixLength;
}

/**
 * Backspace deletes what you see, like a word processor. At the start of a heading, list item,
 * checkbox or quote it first turns the line back into plain text; at the start of a plain line it
 * joins the line above. Never spends a press on a marker the reader can't see.
 */
function deleteBackward(view: EditorView): boolean {
  const { state } = view;
  const sel = state.selection.main;
  if (!sel.empty || state.selection.ranges.length > 1) return false;
  const line = state.doc.lineAt(sel.head);
  const marker = markerLength(state, line.number);
  if (!marker) return false;
  let change: { from: number; to: number };
  if (sel.head === line.from + marker) change = { from: line.from, to: line.from + marker };
  else if (sel.head === line.from && line.number > 1) change = { from: line.from - 1, to: line.from + marker };
  else return false;
  view.dispatch({ changes: change, selection: { anchor: change.from }, scrollIntoView: true, userEvent: "delete.backward" });
  return true;
}

/** Delete at the end of a line joins the next one without its marker, so "a" and "- b" make "ab". */
function deleteForward(view: EditorView): boolean {
  const { state } = view;
  const sel = state.selection.main;
  if (!sel.empty || state.selection.ranges.length > 1) return false;
  const line = state.doc.lineAt(sel.head);
  if (sel.head !== line.to || line.number === state.doc.lines) return false;
  const marker = markerLength(state, line.number + 1);
  if (!marker) return false;
  view.dispatch({ changes: { from: line.to, to: line.to + 1 + marker }, scrollIntoView: true, userEvent: "delete.forward" });
  return true;
}

/** Above lang-markdown's own Backspace, which turns a list marker into invisible spaces. */
export const deleteKeymap = Prec.highest(
  keymap.of([
    { key: "Backspace", run: deleteBackward },
    { key: "Delete", run: deleteForward },
  ]),
);
