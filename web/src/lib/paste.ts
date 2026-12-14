// Paste helpers for the web editor. No imports.

/**
 * When selected text and a pasted URL look like a link, format them as Markdown.
 * Returns `[selected](url)` when selected is non-empty, has no newline, and pasted.trim()
 * matches a URL pattern; else null.
 */
export function linkPaste(selected: string, pasted: string): string | null {
  if (!selected || selected.includes("\n")) return null;
  const url = pasted.trim();
  if (!/^https?:\/\/\S+$/.test(url)) return null;
  // Escape `]` in the selected text so it doesn't break the link syntax.
  const escaped = selected.replace(/\]/g, "\\]");
  return `[${escaped}](${url})`;
}
