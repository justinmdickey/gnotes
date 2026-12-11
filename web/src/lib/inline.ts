/** Inline Markdown as HTML: **bold**, *italic*, `code`, ~~strike~~ and [links](url).
 * The text is escaped first (quotes too, so a link can't break out of its attribute), so only
 * these tags are ever introduced. `webOnly` limits links to http(s) addresses; any other
 * address is left as plain text. Code spans and link addresses are set aside while the
 * emphasis marks are read, so `a_b` and URLs with underscores stay as typed. */
export function renderInline(text: string, webOnly = false): string {
  const kept: string[] = [];
  const keep = (html: string) => `\u0000${kept.push(html) - 1}\u0000`;
  let s = text.replace(/\u0000/g, "").replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
  s = s.replace(/`([^`]+)`/g, (_m, code: string) => keep(`<code>${code}</code>`));
  s = s.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (m, label: string, url: string) => {
    const ok = webOnly ? /^https?:\/\/\S/.test(url) : /^(https?:|mailto:|#|\/)\S/.test(url);
    if (webOnly && !ok) return m;
    const target = webOnly ? ' target="_blank" rel="noopener noreferrer"' : "";
    return `${keep(`<a href="${ok ? url : "#"}"${target}>`)}${label}${keep("</a>")}`;
  });
  s = s.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
  s = s.replace(/__([^_]+)__/g, "<strong>$1</strong>");
  s = s.replace(/~~([^~]+)~~/g, "<del>$1</del>");
  s = s.replace(/\*([^*]+)\*/g, "<em>$1</em>");
  s = s.replace(/_([^_]+)_/g, "<em>$1</em>");
  return s.replace(/\u0000(\d+)\u0000/g, (_m, i: string) => kept[Number(i)]);
}
