// Ranking for the quick-open palette (Ctrl+K): pure, no imports, so its test runs with plain node.

/** What rank looks at: the fields a palette row needs. */
export interface QuickOpenNote {
  id: string;
  title: string;
  updated_at: number;
}

/** What an untitled note shows, same as everywhere else. */
export const UNTITLED = "New Note";

/**
 * The notes the palette offers for `query`, best first:
 * an empty query offers the `limit` most recently updated notes; otherwise titles starting with
 * the query come first, then titles where a word starts with it, then titles containing it,
 * ties broken by most recently updated. Matching is case-insensitive.
 */
export function rank<T extends QuickOpenNote>(notes: T[], query: string, limit = 8): T[] {
  const q = query.trim().toLowerCase();
  if (!q) return [...notes].sort((a, b) => b.updated_at - a.updated_at).slice(0, limit);
  const tierOf = (note: T): number => {
    const title = (note.title || UNTITLED).toLowerCase();
    if (title.startsWith(q)) return 0;
    if (title.split(/\s+/).some((w) => w.startsWith(q))) return 1;
    if (title.includes(q)) return 2;
    return 3;
  };
  return notes
    .map((note) => ({ note, tier: tierOf(note) }))
    .filter((e) => e.tier < 3)
    .sort((a, b) => a.tier - b.tier || b.note.updated_at - a.note.updated_at)
    .slice(0, limit)
    .map((e) => e.note);
}
