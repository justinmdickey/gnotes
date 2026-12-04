// What counts as a tag, in one definition the editor draws by and the server indexes by
// (server/src/tags.rs): "#" followed by a letter, then letters, digits, "_" "-" or "/" —
// `#work`, `#home/garden`. The "#" must sit at the start of a line or after whitespace or "(".
// Not tags: Markdown headings ("# Title"), anything inside inline code, fenced code blocks,
// [[wiki links]] or a URL's fragment. Tags compare case-insensitively; they are stored and
// shown lowercased. The same set of examples is tested on both sides
// (web/tests/tags.test.ts and the unit tests in server/src/tags.rs).

/** One tag in a line: the "#" (with the whitespace or "(" before it, if any) and the word after it. */
export const TAG = /(^|[\s(])#([A-Za-z][A-Za-z0-9_\/-]*)/g;

/**
 * Blanks out the spans a "#" in them never starts a tag: [[wiki links]] and `inline code`. The
 * blanks keep the line's length, so offsets into it still line up. Fenced code blocks are the
 * caller's to skip whole lines; this reads one line as written.
 */
export function maskSpans(line: string): string {
  const chars = [...line];
  let i = 0;
  while (i < chars.length) {
    let end: number | undefined;
    if (chars[i] === "[" && chars[i + 1] === "[") {
      const close = chars.slice(i + 2).indexOf("]");
      if (close >= 0) end = i + 2 + close + 2;
    } else if (chars[i] === "`") {
      const close = chars.slice(i + 1).indexOf("`");
      if (close >= 0) end = i + 1 + close + 1;
    }
    if (end === undefined) {
      i += 1;
      continue;
    }
    // As many spaces as UTF-16 units, so offsets into the line still line up for emoji.
    for (let j = i; j < end && j < chars.length; j++) chars[j] = " ".repeat(chars[j].length);
    i = end;
  }
  return chars.join("");
}

/**
 * Every #tag in one line of text, lowercased, with `from` the "#" offset in the line. The server's
 * `parse` indexes the same matches, lowercased and each once per note.
 */
export function tagsInLine(line: string): { tag: string; from: number }[] {
  const masked = maskSpans(line);
  const out: { tag: string; from: number }[] = [];
  TAG.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = TAG.exec(masked))) out.push({ tag: m[2].toLowerCase(), from: m.index + m[1].length });
  return out;
}