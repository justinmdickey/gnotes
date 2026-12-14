// Indent and outdent Markdown list lines by hand, one level at a time, the way the
// Android app does: a level is two spaces. Plain lines are never touched.

/** A list line: a checkbox, bullet or numbered marker, under any leading whitespace. */
const LIST = /^(\s*)(?:[-*+] \[[ xX]\] |[-*+] |\d+[.)] )/;

/**
 * `indentLine` moves one list line one level in (`dir` 1: two spaces in front) or out
 * (`dir` -1: two leading spaces gone, or one space or tab when there aren't two).
 * Returns null for any line that isn't a list line, or has nothing to outdent.
 */
export function indentLine(text: string, dir: 1 | -1): string | null {
  if (!LIST.test(text)) return null;
  if (dir === 1) return "  " + text;
  const lead = text.match(/^\s*/)![0];
  if (!lead.length) return null;
  return text.slice(lead.startsWith("  ") ? 2 : 1);
}
