//! Tables and kanban boards in notes, like web/src/lib/tables.ts and web/src/lib/kanban.ts. The note
//! keeps them as plain Markdown (GFM pipe tables; a ```kanban block of "## Column" headings and "- card"
//! lines); the editor draws them as widgets over their text, and edits go back as the smallest change.

use std::{
    cell::{Cell as Flag, RefCell},
    rc::Rc,
};

use adw::prelude::*;

#[derive(Clone, Debug, PartialEq)]
enum Look {
    Bold,
    Italic,
    Strike,
    Code,
    /// What a click opens: `wiki:Title` for a [[link]], or the address.
    Link(String),
}

/// Inline Markdown as it reads: the text without its marks, and which bytes of that are bold,
/// italic, struck, code or a link. `**[[nimbus|the server]]**` reads "the server", bold and linked.
fn render(src: &str) -> (String, Vec<(usize, usize, Look)>) {
    fn walk(src: &str, out: &mut String, looks: &mut Vec<(usize, usize, Look)>) {
        let mut rest = src;
        while let Some(c) = rest.chars().next() {
            // A pair of marks around something, as (open, close, look).
            let pairs = [("**", "**", Look::Bold), ("~~", "~~", Look::Strike), ("`", "`", Look::Code), ("*", "*", Look::Italic)];
            let mut done = false;
            for (open, close, look) in pairs {
                if let Some(after) = rest.strip_prefix(open)
                    && let Some(end) = after.find(close).filter(|&e| e > 0)
                {
                    let start = out.len();
                    if look == Look::Code {
                        out.push_str(&after[..end]);
                    } else {
                        walk(&after[..end], out, looks);
                    }
                    looks.push((start, out.len(), look));
                    rest = &after[end + close.len()..];
                    done = true;
                    break;
                }
            }
            if done {
                continue;
            }
            // [[Note]] or [[Note|what it says]]
            if let Some(after) = rest.strip_prefix("[[")
                && let Some(end) = after.find("]]")
            {
                let inner = &after[..end];
                let (target, shown) = inner.split_once('|').unwrap_or((inner, inner));
                let start = out.len();
                out.push_str(shown.trim());
                looks.push((start, out.len(), Look::Link(format!("wiki:{}", target.trim()))));
                rest = &after[end + 2..];
                continue;
            }
            // [text](address)
            if let Some(after) = rest.strip_prefix('[')
                && let Some(close) = after.find("](")
                && let Some(end) = after[close + 2..].find(')')
            {
                let start = out.len();
                walk(&after[..close], out, looks);
                looks.push((start, out.len(), Look::Link(after[close + 2..close + 2 + end].to_owned())));
                rest = &after[close + 2 + end + 1..];
                continue;
            }
            out.push(c);
            rest = &rest[c.len_utf8()..];
        }
    }
    let mut out = String::new();
    let mut looks = Vec::new();
    walk(src, &mut out, &mut looks);
    (out, looks)
}

/// An entry that shows its Markdown formatted, and as written while it has focus to edit.
#[derive(Clone)]
struct RichEntry {
    entry: gtk::Entry,
    raw: Rc<RefCell<String>>,
    editing: Rc<Flag<bool>>,
    /// Set while the text is swapped between the two, so that isn't taken as typing.
    quiet: Rc<Flag<bool>>,
}

impl RichEntry {
    fn new(entry: gtk::Entry, raw: &str) -> RichEntry {
        let rich = RichEntry { entry, raw: Rc::new(RefCell::new(raw.to_owned())), editing: Default::default(), quiet: Default::default() };
        rich.show_formatted();
        let focus = gtk::EventControllerFocus::new();
        let r = rich.clone();
        focus.connect_enter(move |_| {
            r.editing.set(true);
            r.swap(&r.raw.borrow().clone(), None);
            // Focus selects all of an entry's text; a card or cell is for typing in, so the cursor
            // goes to the end instead, unless a click has put it somewhere.
            let e = r.entry.clone();
            gtk::glib::idle_add_local_once(move || {
                if e.selection_bounds().is_some_and(|(a, b)| a == 0 && b == e.text_length() as i32) {
                    e.set_position(-1);
                }
            });
        });
        let r = rich.clone();
        focus.connect_leave(move |_| {
            r.raw.replace(r.entry.text().to_string());
            r.editing.set(false);
            r.show_formatted();
        });
        rich.entry.add_controller(focus);
        rich
    }

    /// A change the user made, not a swap.
    fn typed(&self) -> bool {
        !self.quiet.get()
    }

    fn show_formatted(&self) {
        let (shown, looks) = render(&self.raw.borrow());
        self.swap(&shown, Some(&attributes(&looks)));
    }

    /// The link under `x` (in the entry) while it shows its text formatted.
    fn link_at(&self, x: f64) -> Option<String> {
        if self.editing.get() {
            return None;
        }
        let mut child = self.entry.first_child();
        let text = loop {
            let w = child?;
            if let Ok(t) = w.clone().downcast::<gtk::Text>() {
                break t;
            }
            child = w.next_sibling();
        };
        let at = self.entry.compute_point(&text, &gtk::graphene::Point::new(x as f32, 0.0))?;
        let (shown, looks) = render(&self.raw.borrow());
        let layout = text.create_pango_layout(Some(&shown));
        layout.set_attributes(Some(&attributes(&looks)));
        let (inside, i, _) = layout.xy_to_index(at.x() as i32 * gtk::pango::SCALE, 0);
        let i = i as usize;
        looks.into_iter().find_map(|(s, e, look)| match look {
            Look::Link(url) if inside && s <= i && i < e => Some(url),
            _ => None,
        })
    }

    fn swap(&self, text: &str, attrs: Option<&gtk::pango::AttrList>) {
        self.quiet.set(true);
        if self.entry.text() != text {
            self.entry.set_text(text);
        }
        self.entry.set_attributes(attrs.unwrap_or(&gtk::pango::AttrList::new()));
        self.quiet.set(false);
    }
}

/// The Pango attributes that draw `looks`.
fn attributes(looks: &[(usize, usize, Look)]) -> gtk::pango::AttrList {
    let attrs = gtk::pango::AttrList::new();
    for &(s, e, ref look) in looks {
        let mut a: gtk::pango::Attribute = match look {
            Look::Bold => gtk::pango::AttrInt::new_weight(gtk::pango::Weight::Bold).into(),
            Look::Italic => gtk::pango::AttrInt::new_style(gtk::pango::Style::Italic).into(),
            Look::Strike => gtk::pango::AttrInt::new_strikethrough(true).into(),
            Look::Code => gtk::pango::AttrString::new_family(&super::styling::monospace()).into(),
            Look::Link(_) => {
                let c = super::styling::accent();
                let color = |v: f32| (v * 65535.0) as u16;
                let mut fg: gtk::pango::Attribute = gtk::pango::AttrColor::new_foreground(color(c.red()), color(c.green()), color(c.blue())).into();
                fg.set_start_index(s as u32);
                fg.set_end_index(e as u32);
                attrs.insert(fg);
                gtk::pango::AttrInt::new_underline(gtk::pango::Underline::Single).into()
            }
        };
        a.set_start_index(s as u32);
        a.set_end_index(e as u32);
        attrs.insert(a);
    }
    attrs
}

/// A new 3×2 table, as the "/" menu puts it in.
pub const TABLE_TEMPLATE: &str = "| Column 1 | Column 2 | Column 3 |\n| --- | --- | --- |\n|  |  |  |\n|  |  |  |";

/// A new board with To do, Doing and Done, ready for its first card.
pub const BOARD_TEMPLATE: &str = "```kanban\n## To do\n- \n\n## Doing\n\n## Done\n```";

/// One cell: its text, unescaped, and where that is in the table's text (characters, trimmed).
#[derive(Clone, Debug, PartialEq)]
pub struct Cell {
    pub text: String,
    pub from: usize,
    pub to: usize,
    /// Everything between its pipes, spaces and all, for filling an empty cell.
    pub seg: (usize, usize),
}

#[derive(Clone, Debug, PartialEq)]
pub struct Table {
    pub header: Vec<Cell>,
    /// The `---` row's cells, kept as written (alignment).
    pub delimiter: Vec<String>,
    pub rows: Vec<Vec<Cell>>,
}

/// Splits one table line at its unescaped pipes; `offset` is where the line starts (characters).
fn parse_row(line: &str, offset: usize) -> Vec<Cell> {
    let chars: Vec<char> = line.chars().collect();
    let mut pipes = Vec::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '\\' {
            i += 1;
        } else if chars[i] == '|' {
            pipes.push(i);
        }
        i += 1;
    }
    // Leading and trailing pipes are optional.
    let mut bounds = Vec::new();
    let first = chars.iter().position(|c| !c.is_whitespace()).unwrap_or(0);
    let last = chars.iter().rposition(|c| !c.is_whitespace()).map_or(0, |p| p + 1);
    let mut start = if pipes.first() == Some(&first) { first + 1 } else { first };
    let from = start;
    for &p in pipes.iter().filter(|&&p| p >= from) {
        bounds.push((start, p));
        start = p + 1;
    }
    if start < last {
        bounds.push((start, last));
    }
    bounds
        .into_iter()
        .map(|(a, b)| {
            let mut s = a;
            while s < b && chars[s].is_whitespace() {
                s += 1;
            }
            let mut e = b;
            while e > s && chars[e - 1].is_whitespace() {
                e -= 1;
            }
            let raw: String = chars[s..e].iter().collect();
            Cell { text: raw.replace("\\|", "|"), from: offset + s, to: offset + e, seg: (offset + a, offset + b) }
        })
        .collect()
}

pub fn parse_table(text: &str) -> Option<Table> {
    let mut at = 0;
    let mut lines = Vec::new();
    for line in text.split('\n') {
        lines.push((line, at));
        at += line.chars().count() + 1;
    }
    let lines: Vec<(&str, usize)> = lines.into_iter().filter(|(l, _)| !l.trim().is_empty()).collect();
    if lines.len() < 2 {
        return None;
    }
    let header = parse_row(lines[0].0, lines[0].1);
    let delimiter = parse_row(lines[1].0, lines[1].1).into_iter().map(|c| c.text).collect();
    let rows = lines[2..].iter().map(|(l, o)| parse_row(l, *o)).collect();
    Some(Table { header, delimiter, rows })
}

/// A cell's text as written in Markdown: pipes escaped, one line.
pub fn escape_cell(text: &str) -> String {
    text.replace('\n', " ").replace('|', "\\|")
}

/// The table written out, `| a | b |` rows, each row as wide as the header.
pub fn table_markdown(header: &[String], delimiter: &[String], rows: &[Vec<String>]) -> String {
    let n = header.len().max(1);
    let line = |cells: &[String]| {
        let mut out = String::from("|");
        for i in 0..n {
            let c = cells.get(i).map(|c| escape_cell(c)).unwrap_or_default();
            out.push_str(&format!(" {c} |"));
        }
        out
    };
    let delim: Vec<String> = (0..n).map(|i| delimiter.get(i).cloned().filter(|d| !d.is_empty()).unwrap_or_else(|| "---".into())).collect();
    let mut out = vec![line(header), format!("|{}", delim.iter().map(|d| format!(" {d} |")).collect::<String>())];
    out.extend(rows.iter().map(|r| line(r)));
    out.join("\n")
}

#[derive(Clone, Debug, PartialEq)]
pub struct Card {
    pub text: String,
    /// None for a plain card; for a task, whether it's done.
    pub done: Option<bool>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Column {
    pub title: String,
    pub cards: Vec<Card>,
}

/// A ```kanban block's columns and cards. Lines that are neither stay in the text but aren't drawn.
pub fn parse_board(text: &str) -> Vec<Column> {
    let mut columns: Vec<Column> = Vec::new();
    let lines: Vec<&str> = text.split('\n').collect();
    let inner = if lines.len() > 1 && lines.last().is_some_and(|l| l.trim_start().starts_with("```") || l.trim_start().starts_with("~~~")) {
        &lines[1..lines.len() - 1]
    } else {
        &lines[1.min(lines.len())..]
    };
    for line in inner {
        let t = line.trim_start();
        if let Some(title) = t.strip_prefix("## ").or_else(|| (t == "##").then_some("")) {
            columns.push(Column { title: title.to_owned(), cards: Vec::new() });
            continue;
        }
        let Some(col) = columns.last_mut() else { continue };
        let Some(rest) = t.strip_prefix("- ").or_else(|| t.strip_prefix("* ")).or_else(|| (t == "-").then_some("")) else { continue };
        let (done, text) = if let Some(r) = rest.strip_prefix("[ ]") {
            (Some(false), r.trim_start())
        } else if let Some(r) = rest.strip_prefix("[x]").or_else(|| rest.strip_prefix("[X]")) {
            (Some(true), r.trim_start())
        } else {
            (None, rest)
        };
        col.cards.push(Card { text: text.to_owned(), done });
    }
    columns
}

pub fn board_markdown(columns: &[Column]) -> String {
    let mut out = vec!["```kanban".to_owned()];
    for (i, col) in columns.iter().enumerate() {
        if i > 0 {
            out.push(String::new());
        }
        out.push(format!("## {}", col.title));
        for c in &col.cards {
            let text = c.text.replace('\n', " ");
            out.push(match c.done {
                None => format!("- {text}"),
                Some(false) => format!("- [ ] {text}"),
                Some(true) => format!("- [x] {text}"),
            });
        }
    }
    out.push("```".into());
    out.join("\n")
}

/// What a block's widget asks the editor to do to its Markdown.
pub enum Change {
    /// A table cell's new text: row 0 is the header.
    Cell { row: usize, col: usize, text: String },
    /// A change to the block as its Markdown is now, which may differ from what the widget was
    /// drawn from: an earlier edit in it, or someone else's. None leaves it as it is.
    Rewrite(Box<dyn Fn(&str) -> Option<String>>),
    /// The same, for a change to its shape (a row, column or card added, removed or moved): the
    /// widget is drawn again, even with focus in it.
    Reshape(Box<dyn Fn(&str) -> Option<String>>),
    /// Show the Markdown itself, cursor at the block's start.
    EditText,
    /// Open a link in a cell, like a click on one in the text.
    Follow(String),
}

pub type OnChange = Rc<dyn Fn(Change)>;

/// A cell's press handler: true when the press at `x` opened a link.
type Press = Rc<dyn Fn(f64) -> bool>;

/// Presses a table cell at `x`, as a click there would: true when that opened a link.
pub fn press_cell(entry: &gtk::Entry, x: f64) -> bool {
    let press = unsafe { entry.data::<Press>("gnotes-press").map(|p| p.as_ref().clone()) };
    press.is_some_and(|p| p(x))
}

/// The grid for a table, with a cell entry per cell.
pub fn table_widget(table: &Table, editable: bool, on_change: OnChange) -> gtk::Widget {
    let grid = gtk::Grid::builder().column_homogeneous(true).css_classes(["note-table"]).build();
    let n = table.header.len();
    let mut entries: Vec<Vec<gtk::Entry>> = Vec::new();
    for (r, row) in std::iter::once(&table.header).chain(table.rows.iter()).enumerate() {
        let mut line = Vec::new();
        for c in 0..n {
            let cell = row.get(c);
            let entry = gtk::Entry::builder()
                .has_frame(false)
                .editable(editable)
                .hexpand(true)
                .css_classes(if r == 0 { vec!["table-cell", "table-head"] } else { vec!["table-cell"] })
                .build();
            let rich = RichEntry::new(entry.clone(), cell.map(|c| c.text.as_str()).unwrap_or_default());
            // A press on a link opens it instead of starting to edit the cell.
            let (r2, on) = (rich.clone(), on_change.clone());
            let press: Press = Rc::new(move |x| r2.link_at(x).map(|url| on(Change::Follow(url))).is_some());
            let click = gtk::GestureClick::builder().button(gtk::gdk::BUTTON_PRIMARY).propagation_phase(gtk::PropagationPhase::Capture).build();
            let p = press.clone();
            click.connect_pressed(move |g, n, x, _| {
                if n == 1 && p(x) {
                    g.set_state(gtk::EventSequenceState::Claimed);
                }
            });
            entry.add_controller(click);
            unsafe { entry.set_data("gnotes-press", press) };
            let on = on_change.clone();
            entry.connect_changed(move |e| {
                if rich.typed() {
                    on(Change::Cell { row: r, col: c, text: e.text().to_string() })
                }
            });
            grid.attach(&entry, c as i32, r as i32, 1, 1);
            line.push(entry);
        }
        entries.push(line);
    }
    // Tab and Enter move between cells.
    let all: Vec<gtk::Entry> = entries.iter().flatten().cloned().collect();
    for (i, e) in all.iter().enumerate() {
        let next = all.get(i + n).cloned();
        e.connect_activate(move |_| {
            if let Some(n) = &next {
                n.grab_focus();
            }
        });
    }
    let menu = gtk::gio::Menu::new();
    for (label, action) in [("Add Row", "row"), ("Add Column", "col"), ("Remove Last Row", "unrow"), ("Remove Last Column", "uncol"), ("Edit as Text", "text")] {
        menu.append(Some(label), Some(&format!("table.{action}")));
    }
    let group = gtk::gio::SimpleActionGroup::new();
    for action in ["row", "col", "unrow", "uncol", "text"] {
        let a = gtk::gio::SimpleAction::new(action, None);
        let on = on_change.clone();
        a.connect_activate(move |_, _| {
            if action == "text" {
                return on(Change::EditText);
            }
            on(Change::Reshape(Box::new(move |old| {
                let t = parse_table(old)?;
                let mut header: Vec<String> = t.header.iter().map(|c| c.text.clone()).collect();
                let mut rows: Vec<Vec<String>> = t.rows.iter().map(|r| r.iter().map(|c| c.text.clone()).collect()).collect();
                let mut delim = t.delimiter.clone();
                match action {
                    "row" => rows.push(vec![String::new(); header.len()]),
                    "col" => {
                        header.push(format!("Column {}", header.len() + 1));
                        delim.push("---".into());
                        for r in &mut rows {
                            r.resize(header.len(), String::new());
                        }
                    }
                    "unrow" => {
                        rows.pop();
                    }
                    "uncol" if header.len() > 1 => {
                        header.pop();
                        delim.truncate(header.len());
                        for r in &mut rows {
                            r.truncate(header.len());
                        }
                    }
                    _ => return None,
                }
                Some(table_markdown(&header, &delim, &rows))
            })));
        });
        group.add_action(&a);
    }
    let more = gtk::MenuButton::builder()
        .icon_name("view-more-symbolic")
        .menu_model(&menu)
        .css_classes(["flat", "circular", "block-menu"])
        .valign(gtk::Align::Start)
        .tooltip_text("Table")
        .sensitive(editable)
        .build();
    more.insert_action_group("table", Some(&group));
    let wrap = gtk::Box::builder().spacing(4).css_classes(["note-block"]).build();
    let frame = gtk::Frame::builder().child(&grid).hexpand(true).css_classes(["table-frame"]).build();
    // A table wider than the note scrolls sideways, rather than widening the note.
    let scroll = gtk::ScrolledWindow::builder()
        .vscrollbar_policy(gtk::PolicyType::Never)
        .hexpand(true)
        .propagate_natural_height(true)
        .child(&frame)
        .build();
    wrap.append(&scroll);
    wrap.append(&more);
    wrap.upcast()
}

/// The board: columns of cards, which can be edited, ticked, added and dragged between columns.
fn card_at(cols: &mut [Column], col: usize, k: usize) -> Option<&mut Card> {
    cols.get_mut(col)?.cards.get_mut(k)
}

/// How wide a column is, and the gap between columns (like web's .cm-kanban-col).
const LANE_WIDTH: i32 = 260;
const LANE_GAP: i32 = 10;

/// The width a board with `columns` columns wants, with room for its ⋮ menu: the editor gives it
/// that, or all the window has when that is less (the board scrolls sideways then).
pub fn board_width(columns: usize) -> i32 {
    let n = columns.max(1) as i32;
    n * LANE_WIDTH + (n - 1) * LANE_GAP + 40
}

/// A card's text: a view that wraps over as many lines as it needs, showing its Markdown formatted
/// and, while it has focus to edit, as written.
#[derive(Clone)]
struct RichText {
    view: gtk::TextView,
    raw: Rc<RefCell<String>>,
    editing: Rc<Flag<bool>>,
    quiet: Rc<Flag<bool>>,
}

impl RichText {
    fn new(raw: &str, editable: bool) -> RichText {
        let view = gtk::TextView::builder()
            .wrap_mode(gtk::WrapMode::WordChar)
            .hexpand(true)
            .editable(editable)
            .cursor_visible(editable)
            .accepts_tab(false)
            .css_classes(["nb-text"])
            .build();
        let buffer = view.buffer();
        buffer.create_tag(Some("b"), &[("weight", &700i32)]);
        buffer.create_tag(Some("i"), &[("style", &gtk::pango::Style::Italic)]);
        buffer.create_tag(Some("s"), &[("strikethrough", &true)]);
        buffer.create_tag(Some("c"), &[("family", &super::styling::monospace())]);
        buffer.create_tag(Some("l"), &[("foreground-rgba", &super::styling::accent()), ("underline", &gtk::pango::Underline::Single)]);
        let rich = RichText { view, raw: Rc::new(RefCell::new(raw.to_owned())), editing: Default::default(), quiet: Default::default() };
        rich.show_formatted();
        let focus = gtk::EventControllerFocus::new();
        let r = rich.clone();
        focus.connect_enter(move |_| {
            r.editing.set(true);
            r.swap(&r.raw.borrow().clone(), &[]);
            // A card is for typing in: the cursor goes to the end, as in an entry.
            let b = r.view.buffer();
            b.place_cursor(&b.end_iter());
        });
        let r = rich.clone();
        focus.connect_leave(move |_| {
            r.raw.replace(r.current());
            r.editing.set(false);
            r.show_formatted();
        });
        rich.view.add_controller(focus);
        rich
    }

    fn current(&self) -> String {
        let b = self.view.buffer();
        b.text(&b.start_iter(), &b.end_iter(), false).replace('\n', " ")
    }

    /// The Markdown, as written.
    fn text(&self) -> String {
        if self.editing.get() { self.current() } else { self.raw.borrow().clone() }
    }

    fn show_formatted(&self) {
        let (shown, looks) = render(&self.raw.borrow());
        self.swap(&shown, &looks);
    }

    fn swap(&self, text: &str, looks: &[(usize, usize, Look)]) {
        self.quiet.set(true);
        let b = self.view.buffer();
        b.set_text(text);
        let at = |i: usize| b.iter_at_offset(text[..i].chars().count() as i32);
        for (s, e, look) in looks {
            let tag = match look {
                Look::Bold => "b",
                Look::Italic => "i",
                Look::Strike => "s",
                Look::Code => "c",
                Look::Link(_) => "l",
            };
            b.apply_tag_by_name(tag, &at(*s), &at(*e));
        }
        self.quiet.set(false);
    }
}

/// Moves a card from (column, place) to the place before the `before`th card of another column, or
/// of its own: `before` counts the cards drawn above the drop, the moved card among them.
fn move_card(cols: &mut [Column], (from, k): (usize, usize), (to, before): (usize, usize)) {
    if to < cols.len() && card_at(cols, from, k).is_some() {
        let card = cols[from].cards.remove(k);
        let at = if from == to && k < before { before - 1 } else { before };
        let at = at.min(cols[to].cards.len());
        cols[to].cards.insert(at, card);
    }
}

pub fn board_widget(columns: &[Column], editable: bool, on_change: OnChange) -> gtk::Widget {
    // Each change is made to the board as it is when it's made, not as it was drawn: an earlier
    // card's edit, or someone else's, stays.
    let rewrite = {
        let on = on_change.clone();
        Rc::new(move |reshape: bool, f: Box<dyn Fn(&mut Vec<Column>)>| {
            let edit: Box<dyn Fn(&str) -> Option<String>> = Box::new(move |old| {
                let mut cols = parse_board(old);
                let before = cols.clone();
                f(&mut cols);
                (cols != before).then(|| board_markdown(&cols))
            });
            on(if reshape { Change::Reshape(edit) } else { Change::Rewrite(edit) })
        })
    };
    let row = gtk::Box::builder().spacing(LANE_GAP).css_classes(["note-board"]).build();
    for (ci, col) in columns.iter().enumerate() {
        let lane = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).width_request(LANE_WIDTH).hexpand(false).css_classes(["nb-lane"]).build();
        let head = gtk::Box::builder().spacing(6).css_classes(["nb-head"]).build();
        let title = gtk::Entry::builder().text(&col.title).has_frame(false).editable(editable).hexpand(true).css_classes(["nb-title"]).build();
        let rw = rewrite.clone();
        title.connect_activate(move |e| {
            let t = e.text().to_string();
            rw(false, Box::new(move |c| {
                if let Some(col) = c.get_mut(ci) {
                    col.title = t.clone();
                }
            }));
        });
        let rw = rewrite.clone();
        let focus = gtk::EventControllerFocus::new();
        let t2 = title.clone();
        focus.connect_leave(move |_| {
            let t = t2.text().to_string();
            rw(false, Box::new(move |c| {
                if let Some(col) = c.get_mut(ci) {
                    col.title = t.clone();
                }
            }));
        });
        title.add_controller(focus);
        head.append(&title);
        head.append(&gtk::Label::builder().label(col.cards.len().to_string()).css_classes(["nb-count"]).build());
        lane.append(&head);
        let lines: Rc<RefCell<Vec<gtk::Widget>>> = Default::default();
        for (k, card) in col.cards.iter().enumerate() {
            let line = gtk::Overlay::builder().css_classes(["nb-card"]).build();
            let body = gtk::Box::builder().spacing(8).build();
            line.set_child(Some(&body));
            if let Some(done) = card.done {
                let check = gtk::CheckButton::builder().active(done).sensitive(editable).valign(gtk::Align::Start).build();
                let rw = rewrite.clone();
                check.connect_toggled(move |c| {
                    let on = c.is_active();
                    rw(false, Box::new(move |cols| {
                        if let Some(card) = card_at(cols, ci, k) {
                            card.done = Some(on);
                        }
                    }));
                });
                body.append(&check);
            }
            let rich = RichText::new(&card.text, editable);
            let text = rich.view.clone();
            // Enter finishes a card (a card is one line of Markdown); the same path as leaving it.
            let commit = {
                let rw = rewrite.clone();
                let r = rich.clone();
                move || {
                    let t = r.text();
                    rw(false, Box::new(move |cols| {
                        if let Some(card) = card_at(cols, ci, k) {
                            card.text = t.clone();
                        }
                    }));
                }
            };
            let group = gtk::gio::SimpleActionGroup::new();
            let a = gtk::gio::SimpleAction::new("commit", None);
            let c2 = commit.clone();
            a.connect_activate(move |_, _| c2());
            group.add_action(&a);
            text.insert_action_group("card", Some(&group));
            let keys = gtk::EventControllerKey::new();
            keys.set_propagation_phase(gtk::PropagationPhase::Capture);
            let t2 = text.clone();
            keys.connect_key_pressed(move |_, key, _, state| {
                if matches!(key, gtk::gdk::Key::Return | gtk::gdk::Key::KP_Enter) && !state.contains(gtk::gdk::ModifierType::SHIFT_MASK) {
                    let _ = t2.activate_action("card.commit", None);
                    return gtk::glib::Propagation::Stop;
                }
                gtk::glib::Propagation::Proceed
            });
            text.add_controller(keys);
            let focus = gtk::EventControllerFocus::new();
            let t2 = text.clone();
            focus.connect_leave(move |_| {
                if editable {
                    t2.set_can_target(false);
                }
                commit();
            });
            text.add_controller(focus);
            body.append(&text);
            if editable {
                // Remove shows while the pointer is over the card or its text has focus; like Trello's
                // edit pencil, it sits in the card's corner and takes no room from the text.
                let remove = gtk::Button::builder()
                    .icon_name("window-close-symbolic")
                    .css_classes(["flat", "circular", "card-remove"])
                    .tooltip_text("Remove Card")
                    .halign(gtk::Align::End)
                    .valign(gtk::Align::Start)
                    .build();
                let reveal = {
                    let remove = remove.clone();
                    move |on: bool| {
                        remove.set_opacity(if on { 1.0 } else { 0.0 });
                        remove.set_can_target(on);
                    }
                };
                reveal(false);
                let rw = rewrite.clone();
                remove.connect_clicked(move |_| {
                    rw(true, Box::new(move |cols| {
                        if card_at(cols, ci, k).is_some() {
                            cols[ci].cards.remove(k);
                        }
                    }))
                });
                line.add_overlay(&remove);
                let motion = gtk::EventControllerMotion::new();
                let rv = reveal.clone();
                motion.connect_enter(move |_, _, _| rv(true));
                let (rv, t2) = (reveal.clone(), text.clone());
                motion.connect_leave(move |_| rv(t2.has_focus()));
                line.add_controller(motion);
                let focus = gtk::EventControllerFocus::new();
                let rv = reveal.clone();
                focus.connect_enter(move |_| rv(true));
                let (rv, l2) = (reveal, line.clone());
                focus.connect_leave(move |_| rv(l2.state_flags().contains(gtk::StateFlags::PRELIGHT)));
                text.add_controller(focus);
                // Like the web app, a card drags as a whole, and a click (not a drag) edits its text:
                // until then the text doesn't take the pointer, or a drag would select it instead.
                text.set_can_target(false);
                let click = gtk::GestureClick::new();
                let (t2, l2, b2) = (text.clone(), line.clone(), body.clone());
                click.connect_released(move |_, _, x, y| {
                    let on_text = l2.pick(x, y, gtk::PickFlags::DEFAULT).is_none_or(|w| w == l2 || w == b2 || w == t2 || w.is_ancestor(&t2));
                    if on_text && !t2.has_focus() {
                        t2.set_can_target(true);
                        t2.grab_focus();
                    }
                });
                line.add_controller(click);
                let src = gtk::DragSource::builder().actions(gtk::gdk::DragAction::MOVE).build();
                src.connect_prepare(move |_, _, _| Some(gtk::gdk::ContentProvider::for_value(&format!("card:{ci}:{k}").to_value())));
                let l2 = line.clone();
                src.connect_drag_begin(move |src, _| src.set_icon(Some(&gtk::WidgetPaintable::new(Some(&l2))), 0, 0));
                line.add_controller(src);
            }
            lines.borrow_mut().push(line.clone().upcast());
            lane.append(&line);
        }
        if editable {
            let add = gtk::Button::builder()
                .child(&adw::ButtonContent::builder().icon_name("list-add-symbolic").label("Add Card").build())
                .halign(gtk::Align::Start)
                .css_classes(["flat", "nb-add"])
                .build();
            let rw = rewrite.clone();
            add.connect_clicked(move |_| {
                rw(true, Box::new(move |cols| {
                    if let Some(col) = cols.get_mut(ci) {
                        col.cards.push(Card { text: "New card".into(), done: None });
                    }
                }))
            });
            lane.append(&add);
            // Dropped between cards it lands there, and below the last one otherwise (or in an
            // empty column).
            let drop = gtk::DropTarget::new(String::static_type(), gtk::gdk::DragAction::MOVE);
            let rw = rewrite.clone();
            let (l2, cards) = (lane.clone(), lines.clone());
            drop.connect_drop(move |_, value, _, y| {
                l2.remove_css_class("drop-over");
                let Ok(v) = value.get::<String>() else { return false };
                let mut parts = v.strip_prefix("card:").unwrap_or_default().split(':').filter_map(|p| p.parse::<usize>().ok());
                let (Some(from), Some(k)) = (parts.next(), parts.next()) else { return false };
                let before = cards
                    .borrow()
                    .iter()
                    .filter(|c| c.compute_bounds(&l2).is_some_and(|b| (b.y() + b.height() / 2.0) as f64 <= y))
                    .count();
                rw(true, Box::new(move |cols| {
                    move_card(cols, (from, k), (ci, before));
                }));
                true
            });
            let l2 = lane.clone();
            drop.connect_enter(move |_, _, _| {
                l2.add_css_class("drop-over");
                gtk::gdk::DragAction::MOVE
            });
            let l2 = lane.clone();
            drop.connect_leave(move |_| l2.remove_css_class("drop-over"));
            lane.add_controller(drop);
        }
        row.append(&lane);
    }
    let menu = gtk::gio::Menu::new();
    menu.append(Some("Add Column"), Some("board.col"));
    menu.append(Some("Edit as Text"), Some("board.text"));
    let group = gtk::gio::SimpleActionGroup::new();
    let a = gtk::gio::SimpleAction::new("col", None);
    let rw = rewrite.clone();
    a.connect_activate(move |_, _| rw(true, Box::new(|cols| cols.push(Column { title: "New column".into(), cards: Vec::new() }))));
    group.add_action(&a);
    let a = gtk::gio::SimpleAction::new("text", None);
    let on = on_change.clone();
    a.connect_activate(move |_, _| on(Change::EditText));
    group.add_action(&a);
    let more = gtk::MenuButton::builder()
        .icon_name("view-more-symbolic")
        .menu_model(&menu)
        .css_classes(["flat", "circular", "block-menu"])
        .valign(gtk::Align::Start)
        .tooltip_text("Board")
        .sensitive(editable)
        .build();
    more.insert_action_group("board", Some(&group));
    let scroll = gtk::ScrolledWindow::builder().vscrollbar_policy(gtk::PolicyType::Never).hexpand(true).propagate_natural_height(true).child(&row).build();
    // Starts at the first column, whatever focus did while it was drawn.
    scroll.hadjustment().set_value(0.0);
    let wrap = gtk::Box::builder().spacing(4).css_classes(["note-block"]).build();
    wrap.append(&scroll);
    wrap.append(&more);
    wrap.upcast()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cells_read_without_their_marks() {
        let (text, looks) = render("**[[nimbus — the main|nimbus]]** and *a* [site](https://x.y) `ls`");
        assert_eq!(text, "nimbus and a site ls");
        assert!(looks.contains(&(0, 6, Look::Bold)) && looks.contains(&(0, 6, Look::Link("wiki:nimbus — the main".into()))));
        assert!(looks.contains(&(13, 17, Look::Link("https://x.y".into()))));
        assert!(looks.contains(&(11, 12, Look::Italic)) && looks.contains(&(18, 20, Look::Code)));
        // Underscores inside words stay.
        assert_eq!(render("snake_case_name").0, "snake_case_name");
    }

    #[test]
    fn tables_round_trip() {
        let t = parse_table("| Name | Qty |\n| --- | ---: |\n| milk \\| oat | 2 |\n| eggs |").unwrap();
        assert_eq!(t.header.iter().map(|c| c.text.as_str()).collect::<Vec<_>>(), ["Name", "Qty"]);
        assert_eq!(t.delimiter, ["---", "---:"]);
        assert_eq!(t.rows[0][0].text, "milk | oat");
        assert_eq!(t.rows[1].len(), 1);
        // Where a cell is, so typing changes only it.
        let text = "| Name | Qty |\n| --- | --- |\n| milk | 2 |";
        let t = parse_table(text).unwrap();
        let chars: Vec<char> = text.chars().collect();
        let c = &t.rows[0][1];
        assert_eq!(chars[c.from..c.to].iter().collect::<String>(), "2");
        let md = table_markdown(&["A".into(), "B".into()], &["---".into()], &[vec!["x".into()]]);
        assert_eq!(md, "| A | B |\n| --- | --- |\n| x |  |");
    }

    #[test]
    fn cards_move_between_and_within_columns() {
        let text = "```kanban\n## A\n- one\n- two\n- three\n\n## B\n- four\n```";
        let moved = |from, to| {
            let mut cols = parse_board(text);
            move_card(&mut cols, from, to);
            board_markdown(&cols)
        };
        // Into the middle of another column, to its end, and into an empty position.
        assert_eq!(moved((0, 0), (1, 0)), "```kanban\n## A\n- two\n- three\n\n## B\n- one\n- four\n```");
        assert_eq!(moved((0, 1), (1, 9)), "```kanban\n## A\n- one\n- three\n\n## B\n- four\n- two\n```");
        // Within a column: down past the next card, up above the first, and onto itself.
        assert_eq!(moved((0, 0), (0, 2)), "```kanban\n## A\n- two\n- one\n- three\n\n## B\n- four\n```");
        assert_eq!(moved((0, 2), (0, 0)), "```kanban\n## A\n- three\n- one\n- two\n\n## B\n- four\n```");
        assert_eq!(moved((0, 1), (0, 1)), text);
        assert_eq!(moved((0, 1), (0, 2)), text);
    }

    #[test]
    fn boards_round_trip() {
        let cols = parse_board(BOARD_TEMPLATE);
        assert_eq!(cols.iter().map(|c| c.title.as_str()).collect::<Vec<_>>(), ["To do", "Doing", "Done"]);
        assert_eq!(cols[0].cards, [Card { text: String::new(), done: None }]);
        let text = "```kanban\n## Now\n- [x] Ship it\n- Plain\n```";
        assert_eq!(board_markdown(&parse_board(text)), text);
    }
}
