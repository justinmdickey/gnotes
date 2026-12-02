//! Reading Evernote's export format (.enex) into Markdown notes. See "Import" in docs/DESIGN.md.
//!
//! An .enex is XML: one `<note>` each, with its body as ENML (XHTML inside CDATA) and its files as
//! base64 `<resource>`s that the body points at by the MD5 of their bytes.

use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
};

use base64::Engine;
use htmd::{
    HtmlToMarkdown,
    element_handler::{Element, Handlers},
    options::{BrStyle, BulletListMarker, HrStyle, Options},
};
use md5::{Digest, Md5};
use quick_xml::events::Event;

/// A note read from the export.
pub struct Note {
    pub title: String,
    pub created: Option<i64>,
    pub updated: Option<i64>,
    /// Markdown with a title line. Files are linked as `<hash>/<name>`, the paths in `files`.
    pub body: String,
    pub files: Vec<File>,
}

pub struct File {
    /// `<md5>/<file name>`, unique within the note's export.
    pub path: String,
    pub mime: String,
    pub bytes: Vec<u8>,
}

#[derive(Default)]
pub struct Export {
    pub notes: Vec<Note>,
    /// Notes that couldn't be read, by title.
    pub skipped: Vec<String>,
}

/// A note as it comes out of the XML, before its body is turned into Markdown.
#[derive(Default)]
struct RawNote {
    title: String,
    content: String,
    created: Option<i64>,
    updated: Option<i64>,
    tags: Vec<String>,
    resources: Vec<RawResource>,
}

#[derive(Default)]
struct RawResource {
    data: String,
    mime: String,
    file_name: String,
}

/// Evernote's `20231105T142233Z` in unix millis.
fn enex_time(s: &str) -> Option<i64> {
    let s = s.trim();
    let num = |r: std::ops::Range<usize>| s.get(r)?.parse::<i32>().ok();
    if s.len() != 16 || s.as_bytes()[8] != b'T' {
        return None;
    }
    let month = time::Month::try_from(num(4..6)? as u8).ok()?;
    let date = time::Date::from_calendar_date(num(0..4)?, month, num(6..8)? as u8).ok()?;
    let at = date.with_hms(num(9..11)? as u8, num(11..13)? as u8, num(13..15)? as u8).ok()?.assume_utc();
    Some(at.unix_timestamp() * 1000)
}

/// What `&name;` stands for. ENML also allows HTML's named entities, which the body's HTML parser
/// reads; in the XML around it only XML's own appear.
fn entity(name: &str) -> Option<char> {
    Some(match name {
        "amp" => '&',
        "lt" => '<',
        "gt" => '>',
        "quot" => '"',
        "apos" => '\'',
        _ => {
            let n = name.strip_prefix('#')?;
            let code = match n.strip_prefix(['x', 'X']) {
                Some(hex) => u32::from_str_radix(hex, 16).ok()?,
                None => n.parse().ok()?,
            };
            char::from_u32(code)?
        }
    })
}

/// Reads every note in an export. An XML error stops the reading; the notes before it are kept and
/// the rest is reported as skipped.
pub fn parse(bytes: &[u8], file_name: &str) -> Export {
    let mut reader = quick_xml::Reader::from_reader(bytes);
    let mut buf = Vec::new();
    let mut out = Export::default();
    // Element names from <note> down, and the text gathered for the innermost.
    let mut path: Vec<String> = Vec::new();
    let mut text = String::new();
    let mut note: Option<RawNote> = None;
    loop {
        let event = match reader.read_event_into(&mut buf) {
            Ok(e) => e,
            Err(_) => {
                let after = out.notes.last().map_or(String::new(), |n| format!(" after “{}”", n.title));
                out.skipped.push(format!("{file_name}: the notes{after} couldn't be read"));
                break;
            }
        };
        match event {
            Event::Start(e) => {
                let name: String = e.local_name().as_ref().to_owned();
                if name == "note" {
                    note = Some(RawNote::default());
                    path.clear();
                } else if name == "resource"
                    && let Some(n) = note.as_mut()
                {
                    n.resources.push(RawResource::default());
                }
                path.push(name);
                text.clear();
            }
            Event::Text(t) => text.push_str(&t.xml10_content()),
            Event::CData(t) => text.push_str(&t.xml10_content()),
            Event::GeneralRef(r) => {
                if let Some(c) = entity(&r.xml10_content()) {
                    text.push(c);
                }
            }
            Event::End(_) => {
                let name = path.pop().unwrap_or_default();
                if name == "note" {
                    if let Some(n) = note.take() {
                        let title = n.title.clone();
                        match to_note(n) {
                            Some(n) => out.notes.push(n),
                            None => out.skipped.push(format!("{file_name}: {title}")),
                        }
                    }
                } else if let Some(n) = note.as_mut() {
                    let value = std::mem::take(&mut text);
                    let parent = path.last().map(String::as_str);
                    match (parent, name.as_str()) {
                        (Some("note"), "title") => n.title = value.trim().to_owned(),
                        (Some("note"), "content") => n.content = value,
                        (Some("note"), "created") => n.created = enex_time(&value),
                        (Some("note"), "updated") => n.updated = enex_time(&value),
                        (Some("note"), "tag") => n.tags.push(value.trim().to_owned()),
                        (Some("resource"), "data") => {
                            if let Some(r) = n.resources.last_mut() {
                                r.data = value;
                            }
                        }
                        (Some("resource"), "mime") => {
                            if let Some(r) = n.resources.last_mut() {
                                r.mime = value.trim().to_owned();
                            }
                        }
                        (Some("resource-attributes"), "file-name") => {
                            if let Some(r) = n.resources.last_mut() {
                                r.file_name = value.trim().to_owned();
                            }
                        }
                        _ => {}
                    }
                }
                text.clear();
            }
            Event::Eof => break,
            _ => {}
        }
        buf.clear();
    }
    out
}

/// The extension a file of type `mime` gets when Evernote didn't name it.
fn extension(mime: &str) -> &'static str {
    match mime {
        "image/png" => "png",
        "image/jpeg" => "jpg",
        "image/gif" => "gif",
        "image/webp" => "webp",
        "image/heic" => "heic",
        "application/pdf" => "pdf",
        "audio/mpeg" => "mp3",
        "audio/wav" | "audio/x-wav" => "wav",
        "audio/mp4" | "audio/x-m4a" => "m4a",
        "video/mp4" => "mp4",
        "text/plain" => "txt",
        _ => "bin",
    }
}

/// A file's name, safe inside a Markdown link: no brackets or path separators.
fn safe_name(name: &str, mime: &str) -> String {
    let cleaned: String = name.chars().filter(|c| !matches!(c, '<' | '>' | '[' | ']' | '/' | '\\') && !c.is_control()).collect();
    let cleaned = cleaned.trim();
    if cleaned.is_empty() {
        format!("attachment.{}", extension(mime))
    } else if !cleaned.contains('.') {
        format!("{cleaned}.{}", extension(mime))
    } else {
        cleaned.to_owned()
    }
}

/// Stands for a checkbox in the converted text until it's placed as `- [ ]` on its line.
const TODO: char = '\u{e000}';

/// Turns one note's ENML and resources into Markdown and files. None if it can't be read.
fn to_note(raw: RawNote) -> Option<Note> {
    let mut files = Vec::new();
    let mut by_hash: HashMap<String, (String, bool)> = HashMap::new();
    for r in raw.resources {
        let data: String = r.data.chars().filter(|c| !c.is_ascii_whitespace()).collect();
        let bytes = base64::engine::general_purpose::STANDARD.decode(data).ok()?;
        let hash: String = Md5::digest(&bytes).iter().map(|b| format!("{b:02x}")).collect();
        let path = format!("{hash}/{}", safe_name(&r.file_name, &r.mime));
        by_hash.insert(hash, (path.clone(), r.mime.starts_with("image/")));
        files.push(File { path, mime: r.mime, bytes });
    }
    let by_hash = Arc::new(by_hash);
    let linked = Arc::new(Mutex::new(Vec::<String>::new()));

    let media = {
        let (by_hash, linked) = (by_hash.clone(), linked.clone());
        move |_: &dyn Handlers, e: &Element| {
            let hash = e.node.attr("hash")?.to_ascii_lowercase();
            let (path, image) = by_hash.get(&hash)?;
            linked.lock().unwrap().push(path.clone());
            Some(link(path, *image).into())
        }
    };
    let converter = HtmlToMarkdown::builder()
        .options(Options {
            bullet_list_marker: BulletListMarker::Dash,
            ul_bullet_spacing: 1,
            ol_number_spacing: 1,
            hr_style: HrStyle::Dashes,
            br_style: BrStyle::Backslash,
            ..Default::default()
        })
        .skip_tags(vec!["head", "style", "script"])
        .add_handler(vec!["en-media"], media)
        .add_handler(vec!["en-todo"], |_: &dyn Handlers, e: &Element| {
            let done = e.node.attr("checked").is_some_and(|v| v.eq_ignore_ascii_case("true"));
            Some(format!("{TODO}{}", if done { 'x' } else { ' ' }).into())
        })
        .add_handler(vec!["en-crypt"], |_: &dyn Handlers, _: &Element| {
            Some("\n\n*An encrypted section was skipped: Evernote doesn't export it readably.*\n\n".into())
        })
        .build();
    let body = converter.convert(close_empty(&raw.content)).ok()?;
    // "&" needs no escape in the editor, where `\&` would show its backslash.
    let body = place_todos(&body.replace("\\&", "&"));

    let mut out = format!("# {}", if raw.title.is_empty() { "Untitled" } else { &raw.title });
    let tags: Vec<String> = raw.tags.iter().filter(|t| !t.is_empty()).map(|t| format!("#{}", t.replace(char::is_whitespace, "-"))).collect();
    if !tags.is_empty() {
        out.push('\n');
        out.push_str(&tags.join(" "));
    }
    let body = body.trim();
    if !body.is_empty() {
        out.push_str("\n\n");
        out.push_str(body);
    }
    // Files the body never shows still come along, at the end.
    let linked = linked.lock().unwrap();
    let rest: Vec<String> = by_hash.values().filter(|(p, _)| !linked.contains(p)).map(|(p, image)| link(p, *image)).collect();
    if !rest.is_empty() {
        let mut rest = rest;
        rest.sort();
        out.push_str("\n\n");
        out.push_str(&rest.join("\n\n"));
    }
    Some(Note { title: raw.title, created: raw.created, updated: raw.updated, body: out, files })
}

/// ENML is XML, where `<en-todo/>` is empty; an HTML parser reads it as an open tag holding the
/// rest of the line. This closes Evernote's own empty elements so the text after them stays outside.
fn close_empty(enml: &str) -> String {
    let mut out = String::with_capacity(enml.len());
    let mut rest = enml;
    while let Some(at) = rest.find("<en-") {
        out.push_str(&rest[..at]);
        rest = &rest[at..];
        let Some(end) = rest.find('>') else { break };
        let tag = &rest[..=end];
        match tag.strip_suffix("/>") {
            Some(open) => {
                let name: String = open[1..].chars().take_while(|c| c.is_ascii_alphanumeric() || *c == '-').collect();
                out.push_str(&format!("{}></{name}>", open.trim_end()));
            }
            None => out.push_str(tag),
        }
        rest = &rest[end + 1..];
    }
    out.push_str(rest);
    out
}

/// A Markdown link to a file: shown inline for an image, a named link for anything else.
fn link(path: &str, image: bool) -> String {
    let name = path.split_once('/').map_or(path, |(_, n)| n);
    format!("{}[{name}](<{path}>)", if image { "!" } else { "" })
}

/// Evernote's checkboxes sit at the start of a line of text (or a list item); they become task
/// items, `- [ ] …`, so they show in Tasks. Each sat in its own `<div>`; the blank lines between
/// them go, so they make one list.
fn place_todos(md: &str) -> String {
    let lines: Vec<String> = md
        .lines()
        .map(|line| {
            let Some(at) = line.find(TODO) else { return line.to_owned() };
            let before = &line[..at];
            let mark = line[at + TODO.len_utf8()..].chars().next().unwrap_or(' ');
            let after = line[at + TODO.len_utf8() + mark.len_utf8()..].trim_start();
            let rest = after.replace(TODO, "");
            let item = format!("[{mark}] {rest}");
            let lead = before.trim_end();
            if lead.is_empty() {
                format!("{before}- {item}")
            } else if lead.ends_with(['-', '*', '+']) || lead.ends_with('.') && lead.trim_start().chars().all(|c| c.is_ascii_digit() || c == '.') {
                format!("{lead} {item}")
            } else {
                format!("{before}{item}")
            }
        })
        .collect();
    let task = |l: &str| l.trim_start().starts_with("- [");
    let mut out: Vec<&str> = Vec::new();
    for (i, line) in lines.iter().enumerate() {
        let between = line.is_empty() && out.last().is_some_and(|l| task(l)) && lines.get(i + 1).is_some_and(|l| task(l));
        if !between {
            out.push(line);
        }
    }
    out.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_evernote_times() {
        assert_eq!(enex_time("20231105T142233Z"), Some(1_699_194_153_000));
        assert_eq!(enex_time("nonsense"), None);
    }

    #[test]
    fn closes_evernotes_empty_elements() {
        assert_eq!(close_empty(r#"<div><en-todo checked="true"/>Milk</div>"#), r#"<div><en-todo checked="true"></en-todo>Milk</div>"#);
        assert_eq!(close_empty("<en-note><en-media hash=\"a\" /></en-note>"), "<en-note><en-media hash=\"a\"></en-media></en-note>");
    }

    #[test]
    fn checkboxes_become_tasks() {
        let t = |s: &str| place_todos(&s.replace("[[x]]", &format!("{TODO}x")).replace("[[ ]]", &format!("{TODO} ")));
        assert_eq!(t("[[x]]Milk\n\n[[ ]] Eggs\n\nAfter"), "- [x] Milk\n- [ ] Eggs\n\nAfter");
        assert_eq!(t("- [[ ]]Bread"), "- [ ] Bread");
    }
}
