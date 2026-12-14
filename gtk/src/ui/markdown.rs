//! Finds the Markdown structure the editor styles in place: headings, emphasis, code, quotes, lists,
//! checkboxes, links and photos. Offsets are in characters, like text iters.

use pulldown_cmark::{CodeBlockKind, Event, HeadingLevel, Options, Parser, Tag, TagEnd};

#[derive(Clone, Debug, PartialEq)]
pub struct Span {
    pub start: usize,
    pub end: usize,
    pub tag: &'static str,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Link {
    pub start: usize,
    pub end: usize,
    pub url: String,
}

/// A fenced code block, in characters.
#[derive(Clone, Debug, PartialEq)]
pub struct CodeBlock {
    /// Where its opening fence's line starts.
    pub fence: usize,
    /// What's written after the fence, e.g. "rust", and where (an empty range just after the fence when nothing is).
    pub info: String,
    pub info_range: (usize, usize),
    /// The code between the fences.
    pub content: (usize, usize),
    /// Where the block ends, closing fence and all.
    pub end: usize,
}

#[derive(Clone, Debug, Default)]
pub struct Styled {
    pub code_blocks: Vec<CodeBlock>,
    /// Pipe tables, start to end, in characters.
    pub tables: Vec<(usize, usize)>,
    pub spans: Vec<Span>,
    /// Where each checkbox's `[` is, and whether it's ticked.
    pub tasks: Vec<(usize, bool)>,
    /// Each task's `@YYYY-MM-DD`: where it is, the date, and whether its box is still open.
    pub dues: Vec<(usize, usize, String, bool)>,
    pub links: Vec<Link>,
    /// Photos: the whole `![alt](url)` and its url.
    pub images: Vec<Link>,
    /// Marks that hide in live preview, except on the line being edited.
    pub hidden: Vec<(usize, usize)>,
    /// Marks that go see-through instead, keeping their line's height: code fences.
    pub ghosted: Vec<(usize, usize)>,
    /// Bullet list markers (`-`, `*`, `+`), drawn as dots.
    pub bullets: Vec<usize>,
    /// Each quoted line's `>`, which gets a bar beside it.
    pub quotes: Vec<usize>,
    /// Each `---` rule line, where it starts: drawn as a 1 px line while the cursor is elsewhere.
    pub rules: Vec<usize>,
    /// The first line is a heading of its own; otherwise it's styled as the title anyway.
    pub titled: bool,
}

/// Every tag `analyze` uses, for the editor's tag table.
pub const TAGS: &[&str] =
    &["h1", "h2", "h3", "bold", "italic", "strike", "code", "codeblock", "quote", "mark", "link", "task", "done", "bullet", "table", "ghost", "hidden", "due", "late"];

/// Byte offset to character offset, for every byte position in `text`.
fn char_index(text: &str) -> Vec<usize> {
    let mut map = vec![0; text.len() + 1];
    let mut chars = 0;
    for (i, c) in text.char_indices() {
        for b in 0..c.len_utf8() {
            map[i + b] = chars;
        }
        chars += 1;
    }
    map[text.len()] = chars;
    map
}

pub fn analyze(text: &str) -> Styled {
    let ci = char_index(text);
    let mut out = Styled::default();
    let span = |out: &mut Styled, s: usize, e: usize, tag: &'static str| {
        if e > s {
            out.spans.push(Span { start: ci[s], end: ci[e], tag });
        }
    };
    // A mark that dims, and hides in live preview.
    let hide = |out: &mut Styled, s: usize, e: usize| {
        if e > s {
            out.spans.push(Span { start: ci[s], end: ci[e], tag: "mark" });
            out.hidden.push((ci[s], ci[e]));
        }
    };
    let bytes = text.as_bytes();
    // Open links: where they start, their url, and where their text ends so far.
    let mut links: Vec<(usize, String, usize)> = Vec::new();
    // Open list items, for ticking a whole item when its box is.
    let mut items: Vec<std::ops::Range<usize>> = Vec::new();

    let opts = Options::ENABLE_STRIKETHROUGH | Options::ENABLE_TASKLISTS | Options::ENABLE_TABLES;
    for (event, r) in Parser::new_ext(text, opts).into_offset_iter() {
        match event {
            Event::Start(Tag::Heading { level, .. }) => {
                let tag = match level {
                    HeadingLevel::H1 => "h1",
                    HeadingLevel::H2 => "h2",
                    _ => "h3",
                };
                let end = text[..r.end].trim_end_matches(['\n', '\r']).len().max(r.start);
                span(&mut out, r.start, end, tag);
                let hashes = bytes[r.start..r.end].iter().take_while(|b| **b == b'#').count();
                if hashes > 0 {
                    let mark_end = (r.start + hashes + 1).min(end);
                    hide(&mut out, r.start, mark_end);
                }
                if r.start == 0 {
                    out.titled = true;
                }
            }
            Event::Start(Tag::Strong) => {
                span(&mut out, r.start, r.end, "bold");
                hide(&mut out, r.start, r.start + 2);
                hide(&mut out, r.end.saturating_sub(2), r.end);
            }
            Event::Start(Tag::Emphasis) => {
                span(&mut out, r.start, r.end, "italic");
                hide(&mut out, r.start, r.start + 1);
                hide(&mut out, r.end - 1, r.end);
            }
            Event::Start(Tag::Strikethrough) => {
                let n = bytes[r.start..r.end].iter().take_while(|b| **b == b'~').count().max(1);
                span(&mut out, r.start, r.end, "strike");
                hide(&mut out, r.start, r.start + n);
                hide(&mut out, r.end - n, r.end);
            }
            Event::Code(_) => {
                if let Some(l) = links.last_mut() {
                    l.2 = l.2.max(r.end);
                }
                let n = bytes[r.start..r.end].iter().take_while(|b| **b == b'`').count();
                span(&mut out, r.start, r.end, "code");
                hide(&mut out, r.start, r.start + n);
                hide(&mut out, r.end - n, r.end);
            }
            Event::Start(Tag::CodeBlock(kind)) => {
                span(&mut out, r.start, r.end, "codeblock");
                if let CodeBlockKind::Fenced(info) = kind {
                    let slice = &text[r.start..r.end];
                    let first = slice.find('\n').map_or(r.end, |i| r.start + i);
                    // The fences go see-through, keeping their lines; the block's label shows its language.
                    span(&mut out, r.start, first, "mark");
                    out.ghosted.push((ci[r.start], ci[first]));
                    let body = slice.trim_end_matches('\n');
                    let mut content_end = r.end;
                    if let Some(i) = body.rfind('\n') {
                        let last = &body[i + 1..];
                        if last.trim_start().starts_with("```") || last.trim_start().starts_with("~~~") {
                            span(&mut out, r.start + i + 1, r.start + body.len(), "mark");
                            out.ghosted.push((ci[r.start + i + 1], ci[r.start + body.len()]));
                            content_end = r.start + i + 1;
                        }
                    }
                    // The info string: after the fence's backticks (or tildes) on its first line.
                    let open = &text[r.start..first];
                    let indent = open.len() - open.trim_start().len();
                    let marks = open[indent..].chars().take_while(|c| *c == '`' || *c == '~').count();
                    let rest = &open[indent + marks..];
                    let info_start = r.start + indent + marks + (rest.len() - rest.trim_start().len());
                    let content_start = (first + 1).min(r.end).min(content_end.max(first));
                    out.code_blocks.push(CodeBlock {
                        fence: ci[r.start],
                        info: info.trim().to_owned(),
                        info_range: (ci[info_start], ci[info_start + rest.trim().len()]),
                        content: (ci[content_start], ci[content_end.max(content_start)]),
                        end: ci[r.start + body.len()],
                    });
                }
            }
            Event::Start(Tag::BlockQuote(_)) => {
                span(&mut out, r.start, r.end, "quote");
                let mut at = r.start;
                for line in text[r.start..r.end].split_inclusive('\n') {
                    let indent = line.len() - line.trim_start().len();
                    if line.trim_start().starts_with('>') {
                        let space = usize::from(line.trim_start()[1..].starts_with(' '));
                        hide(&mut out, at + indent, at + indent + 1 + space);
                        out.quotes.push(ci[at + indent]);
                    }
                    at += line.len();
                }
            }
            Event::Start(Tag::Item) => {
                items.push(r.clone());
                let line = &text[r.start..r.end];
                let n = line.find([' ', '\n']).unwrap_or(line.len());
                let task = ["[ ]", "[x]", "[X]"].iter().any(|t| line[n..].trim_start_matches(' ').starts_with(t));
                if task {
                    // The checkbox stands in for the bullet.
                    hide(&mut out, r.start, (r.start + n + 1).min(r.end));
                } else if n == 1 && matches!(bytes[r.start], b'-' | b'*' | b'+') {
                    span(&mut out, r.start, r.start + 1, "ghost");
                    out.bullets.push(ci[r.start]);
                } else {
                    span(&mut out, r.start, r.start + n, "bullet");
                }
            }
            Event::End(TagEnd::Item) => {
                items.pop();
            }
            Event::TaskListMarker(checked) => {
                out.tasks.push((ci[r.start], checked));
                span(&mut out, r.start, r.end, "task");
                span(&mut out, r.start, r.end, "ghost");
                let line_end = text[r.end..].find('\n').map_or(text.len(), |i| r.end + i);
                if let Some((s, date)) = due_in(&text[r.end..line_end]) {
                    out.dues.push((ci[r.end + s], ci[r.end + s + 11], date.to_owned(), !checked));
                }
                if checked && let Some(item) = items.last() {
                    let start = r.end + (text[r.end..].len() - text[r.end..].trim_start_matches(' ').len());
                    let end = text[start..item.end].find('\n').map_or(item.end, |i| start + i);
                    span(&mut out, start, end, "done");
                }
            }
            Event::Start(Tag::Link { dest_url, .. }) => links.push((r.start, dest_url.to_string(), r.start + 1)),
            Event::Text(_) if !links.is_empty() => {
                if let Some(l) = links.last_mut() {
                    l.2 = l.2.max(r.end);
                }
            }
            Event::End(TagEnd::Link) => {
                if let Some((start, url, text_end)) = links.pop() {
                    // `<https://…>` autolinks have no brackets to dim.
                    if bytes[start] == b'[' {
                        hide(&mut out, start, start + 1);
                        hide(&mut out, text_end, r.end);
                    } else if bytes[start] == b'<' {
                        hide(&mut out, start, start + 1);
                        hide(&mut out, r.end - 1, r.end);
                    }
                    span(&mut out, start, r.end, "link");
                    out.links.push(Link { start: ci[start], end: ci[r.end], url });
                }
            }
            Event::Start(Tag::Image { dest_url, .. }) => {
                hide(&mut out, r.start, r.end);
                out.images.push(Link { start: ci[r.start], end: ci[r.end], url: dest_url.to_string() });
            }
            Event::Start(Tag::Table(_)) => {
                span(&mut out, r.start, r.end, "table");
                let end = text[..r.end].trim_end_matches(['\n', '\r']).len().max(r.start);
                out.tables.push((ci[r.start], ci[end]));
            }
            Event::Rule => {
                span(&mut out, r.start, r.end, "mark");
                let end = text[..r.end].trim_end_matches(['\n', '\r']).len().max(r.start);
                if end > r.start {
                    out.ghosted.push((ci[r.start], ci[end]));
                    out.rules.push(ci[r.start]);
                }
            }
            _ => {}
        }
    }
    // Bare web addresses, which CommonMark leaves as text.
    for (i, _) in text.match_indices("http") {
        let rest = &text[i..];
        if !(rest.starts_with("https://") || rest.starts_with("http://")) {
            continue;
        }
        if i > 0 && matches!(bytes[i - 1], b'(' | b'<' | b'[') {
            continue;
        }
        let len = rest.find(|c: char| c.is_whitespace() || c == ')' || c == ']' || c == '>').unwrap_or(rest.len());
        let url = rest[..len].trim_end_matches(['.', ',', ';', ':', '!', '?']);
        let (s, e) = (ci[i], ci[i + url.len()]);
        if out.links.iter().any(|l| l.start <= s && s < l.end) {
            continue;
        }
        out.spans.push(Span { start: s, end: e, tag: "link" });
        out.links.push(Link { start: s, end: e, url: url.to_owned() });
    }
    // [[Wiki links]] to other notes, by title.
    let mut from = 0;
    while let Some(open) = text[from..].find("[[").map(|i| from + i) {
        let Some(close) = text[open + 2..].find("]]").map(|i| open + 2 + i) else { break };
        let title = &text[open + 2..close];
        if title.is_empty() || title.contains('\n') || title.contains("[[") {
            from = open + 2;
            continue;
        }
        // [[Title|alias]] shows only the alias.
        let shown = title.find('|').map_or(open + 2, |p| open + 2 + p + 1);
        let target = title.split('|').next().unwrap_or(title).trim();
        hide(&mut out, open, shown);
        out.spans.push(Span { start: ci[shown], end: ci[close], tag: "link" });
        hide(&mut out, close, close + 2);
        out.links.push(Link { start: ci[open], end: ci[close + 2], url: format!("wiki:{target}") });
        from = close + 2;
    }
    out
}

/// A Markdown block marker at the start of a line: heading, checkbox, bullet, number or quote.
pub fn line_prefix(line: &str) -> &str {
    let indent = line.len() - line.trim_start_matches([' ', '\t']).len();
    let rest = &line[indent..];
    let hashes = rest.bytes().take_while(|b| *b == b'#').count();
    if (1..=6).contains(&hashes) && rest[hashes..].starts_with(' ') {
        return &line[..indent + hashes + 1];
    }
    for p in ["- [ ] ", "- [x] ", "- [X] ", "* [ ] ", "* [x] ", "- ", "* ", "+ ", "> "] {
        if rest.starts_with(p) {
            return &line[..indent + p.len()];
        }
    }
    let digits = rest.bytes().take_while(u8::is_ascii_digit).count();
    if digits > 0 && (rest[digits..].starts_with(". ") || rest[digits..].starts_with(") ")) {
        return &line[..indent + digits + 2];
    }
    &line[..0]
}

/// What Enter starts the next line with after `line`: the same kind of list item, unticked, and the
/// next number. None when the line isn't a list item or quote.
pub fn continue_prefix(line: &str) -> Option<String> {
    let prefix = line_prefix(line);
    let trimmed = prefix.trim_start();
    if prefix.is_empty() || trimmed.starts_with('#') {
        return None;
    }
    let indent = &prefix[..prefix.len() - trimmed.len()];
    if trimmed.contains("[x]") || trimmed.contains("[X]") || trimmed.contains("[ ]") {
        return Some(format!("{indent}{}", &trimmed[..2]) + "[ ] ");
    }
    let digits = trimmed.bytes().take_while(u8::is_ascii_digit).count();
    if digits > 0 {
        let n: u64 = trimmed[..digits].parse().unwrap_or(0);
        return Some(format!("{indent}{}{}", n + 1, &trimmed[digits..]));
    }
    Some(prefix.to_owned())
}

/// A list line: a checkbox, bullet or numbered marker under any leading whitespace. A checkbox
/// line starts with its bullet, so the bullets cover "- [ ] " and "- [x] " too. The same lines
/// web/src/lib/indent.ts counts as a list.
fn is_list_line(line: &str) -> bool {
    let rest = line.trim_start_matches([' ', '\t']);
    for p in ["- ", "* ", "+ "] {
        if rest.starts_with(p) {
            return true;
        }
    }
    let digits = rest.bytes().take_while(u8::is_ascii_digit).count();
    digits > 0 && (rest[digits..].starts_with(". ") || rest[digits..].starts_with(") "))
}

/// Moves one list line one level in (`dir` 1: two spaces in front) or out (`dir` -1: two leading
/// spaces gone, or one space or tab when there aren't two). None for a line that isn't a list
/// item, or has no leading whitespace to take out. A level is the two spaces Android indents by,
/// the same as web/src/lib/indent.ts.
pub fn indent_line(text: &str, dir: i8) -> Option<String> {
    if !is_list_line(text) {
        return None;
    }
    match dir {
        1 => Some(format!("  {text}")),
        -1 => {
            let lead = text.len() - text.trim_start_matches([' ', '\t']).len();
            if lead == 0 {
                return None;
            }
            let gone = if text.starts_with("  ") { 2 } else { 1 };
            Some(text[gone..].to_owned())
        }
        _ => None,
    }
}

/// The block marker on line `n` of `lines`, in characters; 0 inside a fenced code block, where text is literal.
fn marker_chars(lines: &[&str], n: usize) -> usize {
    let fences = lines[..n].iter().filter(|l| l.trim_start().starts_with("```") || l.trim_start().starts_with("~~~")).count();
    if fences % 2 == 1 {
        return 0;
    }
    line_prefix(lines[n]).chars().count()
}

/// What Backspace at `cursor` (in characters) deletes when it isn't one plain character, as a
/// character range: at the start of a heading, list item, checkbox or quote its marker, so the line
/// turns plain; just before one, the line break and the marker, joining the line above. Like a word
/// processor, a press never goes on a marker the reader can't see.
pub fn backspace(text: &str, cursor: usize) -> Option<(usize, usize)> {
    let lines: Vec<&str> = text.split('\n').collect();
    let mut start = 0;
    for (n, line) in lines.iter().enumerate() {
        let len = line.chars().count();
        if cursor <= start + len {
            let marker = marker_chars(&lines, n);
            return match marker {
                0 => None,
                _ if cursor == start + marker => Some((start, start + marker)),
                _ if cursor == start && n > 0 => Some((start - 1, start + marker)),
                _ => None,
            };
        }
        start += len + 1;
    }
    None
}

/// What Delete at `cursor` deletes when it ends a line and the next has a marker: the line break and
/// the marker, so "a" and "- b" make "ab".
pub fn delete_forward(text: &str, cursor: usize) -> Option<(usize, usize)> {
    let lines: Vec<&str> = text.split('\n').collect();
    let mut start = 0;
    for (n, line) in lines.iter().enumerate() {
        let end = start + line.chars().count();
        if cursor <= end {
            if cursor != end || n + 1 == lines.len() {
                return None;
            }
            let marker = marker_chars(&lines, n + 1);
            return (marker > 0).then_some((end, end + 1 + marker));
        }
        start = end + 1;
    }
    None
}

/// The first `@YYYY-MM-DD` standing on its own in `line`: where its `@` is, in bytes, and the date.
/// The same form the server reads as a task's due date (server/src/tasks.rs).
fn due_in(line: &str) -> Option<(usize, &str)> {
    let b = line.as_bytes();
    line.match_indices('@').find_map(|(i, _)| {
        let date = line.get(i + 1..i + 11)?;
        let d = date.as_bytes();
        let shape = d.iter().enumerate().all(|(k, c)| if k == 4 || k == 7 { *c == b'-' } else { c.is_ascii_digit() });
        let before = i == 0 || b[i - 1].is_ascii_whitespace();
        let after = b.get(i + 11).is_none_or(|c| !c.is_ascii_alphanumeric());
        (shape && before && after).then_some((i, date))
    })
}

/// When the user pastes a URL over selected text, turn it into a Markdown link.
/// Returns `Some("[selected](url)")` when `selected` is non-empty with no newline and `pasted.trim()`
/// starts with `"http://"` or `"https://"` and contains no whitespace. Otherwise returns `None`.
/// Escapes `]` in selected as `\]`.
pub fn link_paste(selected: &str, pasted: &str) -> Option<String> {
    if selected.is_empty() || selected.contains('\n') {
        return None;
    }
    let trimmed = pasted.trim();
    if !(trimmed.starts_with("http://") || trimmed.starts_with("https://")) {
        return None;
    }
    if trimmed.chars().any(|c| c.is_whitespace()) {
        return None;
    }
    let escaped = selected.replace(']', "\\]");
    Some(format!("[{escaped}]({trimmed})"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tags(text: &str) -> Vec<(String, &'static str)> {
        let chars: Vec<char> = text.chars().collect();
        analyze(text).spans.iter().map(|s| (chars[s.start..s.end].iter().collect(), s.tag)).collect()
    }

    #[test]
    fn styles_headings_and_emphasis() {
        let t = tags("# Title\n\nSome **bold** and *it* `code` 🍎 ~~gone~~");
        assert!(t.contains(&("# Title".into(), "h1")));
        assert!(t.contains(&("# ".into(), "mark")));
        assert!(t.contains(&("**bold**".into(), "bold")));
        assert!(t.contains(&("*it*".into(), "italic")));
        assert!(t.contains(&("`code`".into(), "code")));
        assert!(t.contains(&("~~gone~~".into(), "strike")));
    }

    #[test]
    fn backspace_deletes_what_shows() {
        let t = "Title\n- one\n## Two\n```\n- code\n```";
        assert_eq!(backspace(t, 8), Some((6, 8)), "at an item's text: its bullet");
        assert_eq!(backspace(t, 6), Some((5, 8)), "before a bullet: the break and the bullet");
        assert_eq!(backspace(t, 15), Some((12, 15)), "at a heading's text: its hashes");
        assert_eq!(backspace(t, 9), None, "inside the text: one character");
        assert_eq!(backspace(t, 5), None, "a plain line");
        assert_eq!(backspace(t, 25), None, "code stays literal");
        assert_eq!(delete_forward(t, 5), Some((5, 8)), "Delete joins the next item without its bullet");
        assert_eq!(delete_forward(t, 9), None);
    }

    #[test]
    fn finds_due_dates_on_tasks() {
        let s = analyze("Chores\n- [ ] Mow @2026-10-20\n- [x] Gate @2026-10-01 done\n- [ ] me@2026-10-20\nNot a task @2026-10-20");
        assert_eq!(s.dues, vec![(17, 28, "2026-10-20".into(), true), (40, 51, "2026-10-01".into(), false)]);
    }

    #[test]
    fn finds_tasks_links_and_photos() {
        let text = "- [x] milk\n- [ ] eggs\n\nSee [docs](https://example.com) and https://gnome.org.\n![p](att:123) [[Pantry]] [[Tardis — the box|Tardis]]";
        let s = analyze(text);
        assert_eq!(s.tasks, vec![(2, true), (13, false)]);
        let urls: Vec<&str> = s.links.iter().map(|l| l.url.as_str()).collect();
        assert_eq!(urls, vec!["https://example.com", "https://gnome.org", "wiki:Pantry", "wiki:Tardis — the box"]);
        assert!(tags(text).contains(&("Tardis".into(), "link")));
        assert!(tags(text).contains(&("[[Tardis — the box|".into(), "mark")));
        assert_eq!(s.images[0].url, "att:123");
        assert!(tags(text).contains(&("milk".into(), "done")));
    }

    #[test]
    fn marks_hide_and_lists_draw() {
        let text = "Plain title\n\n- one\n- [ ] two\n> quoted **bold**";
        let s = analyze(text);
        assert!(!s.titled);
        let chars: Vec<char> = text.chars().collect();
        let hidden: Vec<String> = s.hidden.iter().map(|(a, b)| chars[*a..*b].iter().collect()).collect();
        assert_eq!(hidden, vec!["- ", "> ", "**", "**"]);
        assert_eq!(s.bullets, vec![13]);
        assert_eq!(s.tasks.len(), 1);
        assert_eq!(s.quotes.len(), 1);
        assert!(analyze("# Title").titled);
    }

    #[test]
    fn finds_code_blocks() {
        let text = "x\n```rust\nfn a() {}\n```\n```\nplain\n```";
        let s = analyze(text);
        let chars: Vec<char> = text.chars().collect();
        let take = |(a, b): (usize, usize)| chars[a..b].iter().collect::<String>();
        assert_eq!(s.code_blocks.len(), 2);
        assert_eq!(s.code_blocks[0].info, "rust");
        assert_eq!(take(s.code_blocks[0].info_range), "rust");
        assert_eq!(take(s.code_blocks[0].content), "fn a() {}\n");
        assert_eq!(s.code_blocks[1].info_range.0, s.code_blocks[1].info_range.1);
        assert_eq!(take(s.code_blocks[1].content), "plain\n");
    }

    #[test]
    fn continues_lists() {
        assert_eq!(continue_prefix("- [x] milk").as_deref(), Some("- [ ] "));
        assert_eq!(continue_prefix("  9. nine").as_deref(), Some("  10. "));
        assert_eq!(continue_prefix("> said").as_deref(), Some("> "));
        assert_eq!(continue_prefix("## Heading"), None);
        assert_eq!(continue_prefix("plain"), None);
        assert_eq!(line_prefix("### Sub"), "### ");
    }

    #[test]
    fn indents_and_outdents_list_items() {
        assert_eq!(indent_line("- a", 1).as_deref(), Some("  - a"));
        assert_eq!(indent_line("  - [ ] a", -1).as_deref(), Some("- [ ] a"));
        assert_eq!(indent_line("1. a", 1).as_deref(), Some("  1. a"));
        assert_eq!(indent_line("plain", 1), None);
        assert_eq!(indent_line("- a", -1), None);
        assert_eq!(indent_line("\t- a", -1).as_deref(), Some("- a"));
        assert_eq!(indent_line("   9) nine", -1).as_deref(), Some(" 9) nine"));
    }

    // The note menu's checklist state: any = a task line exists, done = one is ticked.
    // Computed the way editor.rs's restyle reads it.
    fn checklist_state(text: &str) -> (bool, bool) {
        let s = analyze(text);
        (!s.tasks.is_empty(), s.tasks.iter().any(|t| t.1))
    }

    #[test]
    fn task_state_short_note() {
        assert_eq!(checklist_state("Title\n- [ ] a\n- [x] b"), (true, true));
        assert_eq!(analyze("Title\n- [ ] a\n- [x] b").tasks.len(), 2);
        assert_eq!(checklist_state("Title\n- [ ] a"), (true, false));
        assert_eq!(checklist_state("Title\nno tasks here"), (false, false));
    }

    #[test]
    fn task_state_counts_the_title_line() {
        // The web reads the whole text, so a task on the first line counts (#101).
        assert_eq!(checklist_state("- [x] on the first line"), (true, true));
        assert_eq!(checklist_state("- [ ] on the first line"), (true, false));
    }

    #[test]
    fn task_state_long_note_matches_short() {
        // Long notes throttle how often the menu re-reads the state, never what it computes.
        let long = || {
            let mut note = String::from("Title\n");
            note += &"plain line of text\n".repeat(1500);
            note += "- [x] last\n";
            assert!(note.len() >= 25_000);
            note
        };
        assert_eq!(checklist_state(&long()), (true, true));
        assert_eq!(checklist_state("Title\n- [x] last\n"), checklist_state(&long()));

        let unticked = long().replace("- [x] last\n", "- [ ] last\n");
        assert_eq!(checklist_state(&unticked), (true, false));
        assert_eq!(checklist_state("Title\n- [ ] last\n"), checklist_state(&unticked));

        let no_task = unticked.replace("- [ ] last\n", "");
        assert_eq!(checklist_state(&no_task), (false, false));
        assert_eq!(checklist_state("Title\n"), checklist_state(&no_task));
    }

    #[test]
    fn task_state_follows_an_edit_at_once() {
        // The state is read from the text after every edit: nothing stale between edits.
        let mut note = String::from("Title\n");
        note += &"plain line of text\n".repeat(1500);
        note += "- [ ] x\n";
        assert_eq!(checklist_state(&note), (true, false));
        let edited = note.replacen("[ ]", "[x]", 1);
        assert_eq!(checklist_state(&edited), (true, true));
    }

    #[test]
    fn task_state_ignores_fenced_code() {
        assert_eq!(checklist_state("Title\n```\n- [x] not a task\n```\n"), (false, false));
    }

    #[test]
    fn task_markers() {
        let s = analyze("Title\n* [X] star\n+ [ ] plus\n- [ ] dash");
        let checked: Vec<bool> = s.tasks.iter().map(|t| t.1).collect();
        assert_eq!(s.tasks.len(), 3);
        assert_eq!(checked, vec![true, false, false]);
    }

    #[test]
    fn link_paste_creates_markdown_link() {
        assert_eq!(link_paste("docs", "https://example.com").as_deref(), Some("[docs](https://example.com)"));
        assert_eq!(link_paste("", "https://example.com"), None);
        assert_eq!(link_paste("a\nb", "https://example.com"), None);
        assert_eq!(link_paste("x", "hello"), None);
        assert_eq!(link_paste("a]b", "https://example.com").as_deref(), Some("[a\\]b](https://example.com)"));
        assert_eq!(link_paste("x", "http://a.com").as_deref(), Some("[x](http://a.com)"));
        assert_eq!(link_paste("x", "  https://a.com  ").as_deref(), Some("[x](https://a.com)"));
        assert_eq!(link_paste("x", "ftp://a.com"), None);
        assert_eq!(link_paste("x", "https://a.com b"), None);
    }
}
