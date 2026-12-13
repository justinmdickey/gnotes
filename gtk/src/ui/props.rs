//! A note's type chip and property grid, like the web app's (`web/src/PropGrid.svelte`): the chip
//! names the type and opens the picker; under it, a two-column grid of property name and value.
//! It sits over the top of the text view (editor.rs reserves its room as the view's top margin),
//! because anything inside the `GtkTextView` would need a character in the buffer.

use std::{cell::RefCell, rc::Rc};

use adw::prelude::*;
use gtk::glib;

use super::window::Main;
use crate::{
    api::{NoteType, PropDef},
    bg,
    note::{NoteProps, PropValue},
};

/// The nearest stock icon to each type icon; `text-x-generic-symbolic` where none fits.
pub fn type_icon(name: &str) -> &'static str {
    match name {
        "book" => "accessories-dictionary-symbolic",
        "recipe" => "emoji-food-symbolic",
        "car" => "emoji-travel-symbolic",
        "plant" => "emoji-nature-symbolic",
        "person" => "avatar-default-symbolic",
        "place" => "mark-location-symbolic",
        "project" => "folder-symbolic",
        "home" => "user-home-symbolic",
        "star" => "starred-symbolic",
        "health" => "emblem-favorite-symbolic",
        _ => "text-x-generic-symbolic",
    }
}

fn kind_icon(kind: &str) -> &'static str {
    match kind {
        "number" => "accessories-calculator-symbolic",
        "date" | "daterange" => "x-office-calendar-symbolic",
        "choice" => "object-select-symbolic",
        "rating" => "starred-symbolic",
        "link" => "insert-link-symbolic",
        _ => "format-justify-left-symbolic",
    }
}

pub const KINDS: [(&str, &str); 7] =
    [("text", "Text"), ("number", "Number"), ("date", "Date"), ("daterange", "Date range"), ("choice", "Choice"), ("rating", "Rating"), ("link", "Link to a note")];

/// "25", "1,250", "2.5": whole numbers without decimals, others to at most two, with thousands separators.
pub fn format_number(n: f64) -> String {
    let whole = n.fract() == 0.0;
    let s = if whole { format!("{:.0}", n.abs()) } else { format!("{:.2}", n.abs()).trim_end_matches('0').trim_end_matches('.').to_owned() };
    let (int, frac) = s.split_once('.').map_or((s.as_str(), ""), |(i, f)| (i, f));
    let mut grouped = String::new();
    for (i, c) in int.chars().enumerate() {
        if i > 0 && (int.len() - i) % 3 == 0 {
            grouped.push(',');
        }
        grouped.push(c);
    }
    let sign = if n < 0.0 { "-" } else { "" };
    if frac.is_empty() { format!("{sign}{grouped}") } else { format!("{sign}{grouped}.{frac}") }
}

/// A number as a property shows it: with its unit, "25 min" or "$640".
pub fn show_number(n: f64, p: &PropDef) -> String {
    let s = format_number(n);
    match p.unit.as_deref().filter(|u| !u.is_empty()) {
        Some(u) if p.unit_before.unwrap_or(false) => format!("{u}{s}"),
        Some(u) => format!("{s} {u}"),
        None => s,
    }
}

/// "Nov 12, 2026" from "2026-11-12".
pub fn show_date(iso: &str) -> String {
    let mut it = iso.split('-');
    let (Some(y), Some(m), Some(d)) = (it.next(), it.next(), it.next()) else { return iso.to_owned() };
    let (Ok(y), Ok(m), Ok(d)) = (y.parse::<i32>(), m.parse::<usize>(), d.parse::<u32>()) else { return iso.to_owned() };
    const MONTHS: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
    match MONTHS.get(m.wrapping_sub(1)) {
        Some(name) => format!("{name} {d}, {y}"),
        None => iso.to_owned(),
    }
}

/// A day as "Dec 3", with the year when it isn't `this_year`.
fn short_day(iso: &str, this_year: i32) -> String {
    let full = show_date(iso);
    match iso.split('-').next().and_then(|y| y.parse::<i32>().ok()) {
        Some(y) if y == this_year => full.rsplit_once(", ").map_or(full.clone(), |(a, _)| a.to_owned()),
        _ => full,
    }
}

/// "Dec 3 \u{2192} Dec 12", "Started Dec 3" (still going), "Finished Dec 12"; `None` when neither is set.
pub fn range_text(start: Option<&str>, end: Option<&str>, this_year: i32) -> Option<String> {
    match (start, end) {
        (Some(a), Some(b)) => Some(format!("{} \u{2192} {}", short_day(a, this_year), short_day(b, this_year))),
        (Some(a), None) => Some(format!("Started {}", short_day(a, this_year))),
        (None, Some(b)) => Some(format!("Finished {}", short_day(b, this_year))),
        (None, None) => None,
    }
}

/// A date range as the doc keeps it: two strings, "" for an end left open; `None` clears it.
pub fn range_value(start: Option<String>, end: Option<String>) -> Option<PropValue> {
    (start.is_some() || end.is_some()).then(|| PropValue::List(vec![start.unwrap_or_default(), end.unwrap_or_default()]))
}

/// The two ends of a stored range; a list that is not two strings, or holds neither end, reads as empty.
pub fn range_ends(v: Option<&PropValue>) -> (Option<String>, Option<String>) {
    match v {
        Some(PropValue::List(l)) if l.len() == 2 => (Some(l[0].clone()).filter(|s| !s.is_empty()), Some(l[1].clone()).filter(|s| !s.is_empty())),
        _ => (None, None),
    }
}

fn this_year() -> i32 {
    glib::DateTime::now_local().map_or(1970, |d| d.year())
}

/// The next state of a range after the day `iso` was tapped while setting its start (`finish` false) or its
/// finish: start then finish; a finish before the start starts over from that day. Returns the range and
/// whether the next tap sets the finish.
pub fn pick_day(start: Option<String>, end: Option<String>, finish: bool, iso: &str) -> (Option<String>, Option<String>, bool) {
    if !finish {
        let end = end.filter(|e| e.as_str() >= iso);
        return (Some(iso.to_owned()), end, true);
    }
    match &start {
        Some(a) if iso >= a.as_str() => (start, Some(iso.to_owned()), false),
        _ => (Some(iso.to_owned()), None, true),
    }
}

/// `YYYY-MM-DD` if `s` is a real date.
pub fn parse_date(s: &str) -> Option<String> {
    let s = s.trim();
    let mut it = s.split('-');
    let (y, m, d) = (it.next()?.parse::<i32>().ok()?, it.next()?.parse::<u32>().ok()?, it.next()?.parse::<u32>().ok()?);
    if it.next().is_some() || !(1..=12).contains(&m) || !(1..=31).contains(&d) || !(1000..=9999).contains(&y) {
        return None;
    }
    let days = [31, if (y % 4 == 0 && y % 100 != 0) || y % 400 == 0 { 29 } else { 28 }, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
    (d <= days[m as usize - 1]).then(|| format!("{y:04}-{m:02}-{d:02}"))
}

/// What the panel draws; it is rebuilt only when this changes.
#[derive(Clone, PartialEq)]
pub struct Shown {
    /// The note's type if it's known and not deleted.
    pub ty: Option<NoteType>,
    /// Every type, to name values left under Other.
    pub all: Vec<NoteType>,
    pub props: NoteProps,
    pub can_edit: bool,
    pub online: bool,
    /// Titles of the notes the note's links point at that are in your tree; a target missing here is
    /// trashed, deleted or not shared with you, and shows as unavailable.
    pub titles: Vec<(String, String)>,
}

/// What the panel asks of the editor.
pub struct Hooks {
    pub main: Rc<Main>,
    pub set_value: Rc<dyn Fn(&str, Option<PropValue>)>,
    pub pick: Rc<dyn Fn()>,
    /// Opens a note a link points at.
    pub open_note: Rc<dyn Fn(&str)>,
    /// Asks for a note to add to (or set as) the link property.
    pub link: Rc<dyn Fn(&PropDef)>,
}

/// The side panel's width, and the note pane's width from which it shows (docs/design 6.3): the
/// text's 700 column and the panel both fit.
pub const SIDE_WIDTH: i32 = 340;
pub const WIDE_PANE: i32 = 1040;

/// Where the properties show. Wide windows (the editor's breakpoint, `WIDE_PANE`) put the type and
/// the grid in a side panel; narrower ones show the chip and a summary above the text, which opens
/// the grid inline. Every part is built for both, and the breakpoint decides which is visible.
pub struct Panel {
    /// Above the text: the type chip, then (narrow only) the summary line and the inline grid.
    pub root: gtk::Box,
    /// The "No type" chip, which stays above the text at every width: there is no panel to hold it.
    chip_slot: gtk::Box,
    /// A type's chip, narrow only: on wide windows the panel's header names the type.
    pub typed_chip_slot: gtk::Box,
    pub summary_slot: gtk::Box,
    pub inline_slot: gtk::Box,
    /// The side panel's content: the type's header, the grid, then Linked by Property.
    pub side: gtk::Box,
    side_head: gtk::Box,
    side_grid: gtk::Box,
    /// Hides the side panel while there is neither a grid nor relations.
    pub side_inner: gtk::Box,
    last: RefCell<Option<Shown>>,
    inline_grid: RefCell<Option<gtk::Widget>>,
    has_grid: std::cell::Cell<bool>,
    has_relations: std::cell::Cell<bool>,
}

fn pref_file() -> std::path::PathBuf {
    crate::cache::config_dir().join("props-open")
}

/// Whether the inline grid is open, remembered per device (not per note). Collapsed by default.
pub fn open_pref() -> bool {
    std::fs::read_to_string(pref_file()).map(|s| s.trim() == "1").unwrap_or(false)
}

fn save_open_pref(open: bool) {
    let _ = std::fs::create_dir_all(crate::cache::config_dir());
    let _ = std::fs::write(pref_file(), if open { "1" } else { "0" });
}

impl Panel {
    pub fn new() -> Rc<Panel> {
        let root = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).css_classes(["props-panel"]).build();
        let chip_slot = gtk::Box::builder().visible(false).build();
        let typed_chip_slot = gtk::Box::builder().build();
        let summary_slot = gtk::Box::builder().build();
        // The summary drops to a line of its own when it doesn't fit beside the chip.
        let row = adw::WrapBox::builder().child_spacing(6).line_spacing(2).build();
        row.append(&chip_slot);
        row.append(&typed_chip_slot);
        row.append(&summary_slot);
        let inline_slot = gtk::Box::builder().orientation(gtk::Orientation::Vertical).build();
        root.append(&row);
        root.append(&inline_slot);
        let side = gtk::Box::builder().orientation(gtk::Orientation::Vertical).css_classes(["props-side"]).build();
        let side_head = gtk::Box::builder().build();
        let side_grid = gtk::Box::builder().orientation(gtk::Orientation::Vertical).build();
        let side_inner = gtk::Box::builder().orientation(gtk::Orientation::Vertical).css_classes(["props-side-inner"]).build();
        side_inner.append(&side_head);
        side_inner.append(&side_grid);
        side.append(&side_inner);
        Rc::new(Panel { root, chip_slot, typed_chip_slot, summary_slot, inline_slot, side, side_head, side_grid, side_inner, last: RefCell::new(None), inline_grid: RefCell::new(None), has_grid: Default::default(), has_relations: Default::default() })
    }

    /// Draws the chip, summary and grids for `shown`, unless they're already as it says.
    pub fn show(&self, shown: Shown, hooks: &Hooks) {
        if self.last.borrow().as_ref() == Some(&shown) {
            return;
        }
        for b in [&self.chip_slot, &self.typed_chip_slot, &self.summary_slot, &self.inline_slot, &self.side_head, &self.side_grid] {
            while let Some(c) = b.first_child() {
                b.remove(&c);
            }
        }
        // Only chip_slot's visibility is ours; the editor's breakpoint owns the other slots'.
        self.chip_slot.set_visible(shown.ty.is_none());
        if shown.ty.is_some() { &self.typed_chip_slot } else { &self.chip_slot }.append(&chip(&shown, hooks));
        self.inline_grid.replace(None);
        if let Some(ty) = &shown.ty {
            let inline = grid(ty, &shown, hooks);
            let revealer = gtk::Revealer::builder().child(&inline).reveal_child(open_pref()).transition_type(gtk::RevealerTransitionType::SlideDown).build();
            self.inline_slot.append(&revealer);
            self.inline_grid.replace(Some(inline));
            self.summary_slot.append(&summary_button(ty, &shown, &revealer));
            self.side_head.append(&header(ty, &shown, hooks));
            let side = grid(ty, &shown, hooks);
            fit_side(&side);
            self.side_grid.append(&side);
        }
        self.has_grid.set(shown.ty.is_some());
        self.sync_side();
        self.last.replace(Some(shown));
    }

    /// The side panel shows only while it has a grid or relations to list.
    pub fn set_relations(&self, any: bool) {
        self.has_relations.set(any);
        self.sync_side();
    }

    fn sync_side(&self) {
        self.side_inner.set_visible(self.has_grid.get() || self.has_relations.get());
        // Relations alone start the panel; under a grid they get a rule above them (style.css).
        if self.has_grid.get() {
            self.side_inner.remove_css_class("no-grid");
        } else {
            self.side_inner.add_css_class("no-grid");
        }
    }

    /// The grid's rows as "Name: value", for driven checks.
    pub fn rows(&self) -> Vec<String> {
        let mut out = Vec::new();
        if let Some(grid) = self.inline_grid.borrow().as_ref() {
            let mut child = grid.first_child();
            while let Some(c) = child {
                if let Some(row) = c.downcast_ref::<gtk::Box>().filter(|b| b.has_css_class("prop-row")) {
                    out.push(row.widget_name().to_string());
                }
                child = c.next_sibling();
            }
        }
        out
    }

    /// The chip's label.
    pub fn chip_text(&self) -> String {
        self.last.borrow().as_ref().map(|s| s.ty.as_ref().map_or("No type".to_owned(), |t| t.name.clone())).unwrap_or_default()
    }

    /// The summary line's chips, for driven checks.
    pub fn summary_text(&self) -> Vec<String> {
        self.last.borrow().as_ref().and_then(|s| s.ty.as_ref().map(|t| summary_chips(t, s))).unwrap_or_default()
    }

    /// Whether the inline grid is open.
    pub fn inline_open(&self) -> bool {
        self.inline_slot.first_child().and_downcast::<gtk::Revealer>().is_some_and(|r| r.reveals_child())
    }
}

/// The side panel's grid keeps name and value side by side in a narrower name column, and leaves
/// out the "Not rated yet" hint: five outline stars say it, and the hint doesn't fit beside them.
fn fit_side(grid: &gtk::Widget) {
    let mut child = grid.first_child();
    while let Some(c) = child {
        if c.has_css_class("prop-row")
            && let Some(label) = c.first_child()
        {
            label.set_width_request(SIDE_LABEL);
            let mut part = label.next_sibling();
            while let Some(p) = part {
                if let Some(hint) = p.last_child().filter(|h| h.has_css_class("rating-hint")) {
                    hint.set_visible(false);
                }
                part = p.next_sibling();
            }
        }
        child = c.next_sibling();
    }
}

/// The name column: beside the text, and in the side panel.
const LABEL: i32 = 132;
const SIDE_LABEL: i32 = 104;

/// The side panel's header: the type's icon and name, and the way to change the type.
fn header(ty: &NoteType, shown: &Shown, hooks: &Hooks) -> gtk::Widget {
    let inner = gtk::Box::builder().spacing(8).build();
    inner.append(&gtk::Image::from_icon_name(type_icon(&ty.icon)));
    inner.append(&gtk::Label::builder().label(&ty.name).xalign(0.0).ellipsize(gtk::pango::EllipsizeMode::End).build());
    if !shown.can_edit {
        inner.add_css_class("props-header");
        inner.add_css_class("reader");
        return inner.upcast();
    }
    inner.append(&gtk::Image::from_icon_name("pan-down-symbolic"));
    let button = gtk::Button::builder().child(&inner).halign(gtk::Align::Start).css_classes(["flat", "props-header"]).tooltip_text("Change the note type").build();
    button.update_property(&[gtk::accessible::Property::Label(&format!("Note type: {}", ty.name))]);
    let pick = hooks.pick.clone();
    button.connect_clicked(move |_| pick());
    button.upcast()
}

/// The first three values that are set, as short text: "Done", "★★★★★", "Alexandre Dumas".
fn summary_chips(ty: &NoteType, shown: &Shown) -> Vec<String> {
    let title = |id: &str| shown.titles.iter().find(|(i, _)| i == id).map(|(_, t)| t.clone()).unwrap_or_default();
    let mut out = Vec::new();
    for p in &ty.properties {
        let Some(v) = shown.props.values.get(&p.id) else { continue };
        let text = match (p.kind.as_str(), v) {
            ("rating", PropValue::Number(n)) => "★".repeat(*n as usize),
            ("number", PropValue::Number(n)) => show_number(*n, p),
            ("date", PropValue::Text(s)) => show_date(s),
            ("daterange", PropValue::List(_)) => {
                let (a, b) = range_ends(Some(v));
                range_text(a.as_deref(), b.as_deref(), this_year()).unwrap_or_default()
            }
            ("choice", PropValue::Text(id)) => p.options.iter().flatten().find(|o| &o.id == id).map(|o| o.label.clone()).unwrap_or_default(),
            ("link", PropValue::Text(id)) => title(id),
            ("link", PropValue::List(l)) => l.iter().map(|i| title(i)).filter(|t| !t.is_empty()).collect::<Vec<_>>().join(", "),
            (_, PropValue::Text(s)) => s.clone(),
            _ => String::new(),
        };
        if !text.is_empty() {
            out.push(text);
        }
        if out.len() == 3 {
            break;
        }
    }
    out
}

fn summary_button(ty: &NoteType, shown: &Shown, revealer: &gtk::Revealer) -> gtk::Button {
    let inner = gtk::Box::builder().spacing(6).build();
    let chips = summary_chips(ty, shown);
    for c in &chips {
        // A long value gives way before its neighbours do.
        inner.append(&gtk::Label::builder().label(c).ellipsize(gtk::pango::EllipsizeMode::End).max_width_chars(24).css_classes(["value-chip"]).build());
    }
    if chips.is_empty() {
        inner.append(&gtk::Label::builder().label("Properties").css_classes(["dim-label"]).build());
    }
    let arrow = gtk::Image::from_icon_name(if revealer.reveals_child() { "pan-up-symbolic" } else { "pan-down-symbolic" });
    inner.append(&arrow);
    let button = gtk::Button::builder().child(&inner).css_classes(["flat", "props-summary"]).tooltip_text("Show or hide properties").build();
    button.update_property(&[gtk::accessible::Property::Label("Properties")]);
    let revealer = revealer.clone();
    button.connect_clicked(move |_| {
        let open = !revealer.reveals_child();
        revealer.set_reveal_child(open);
        arrow.set_icon_name(Some(if open { "pan-up-symbolic" } else { "pan-down-symbolic" }));
        save_open_pref(open);
    });
    button
}

fn chip(shown: &Shown, hooks: &Hooks) -> gtk::Widget {
    let (icon, name) = match &shown.ty {
        Some(t) => (type_icon(&t.icon), t.name.clone()),
        None => ("text-x-generic-symbolic", "No type".to_owned()),
    };
    let inner = gtk::Box::builder().spacing(6).build();
    inner.append(&gtk::Image::from_icon_name(icon));
    inner.append(&gtk::Label::new(Some(&name)));
    let wrap = gtk::Box::builder().halign(gtk::Align::Start).margin_bottom(2).build();
    if shown.can_edit {
        inner.append(&gtk::Image::from_icon_name("pan-down-symbolic"));
        let button = gtk::Button::builder().child(&inner).css_classes(["type-chip"]).tooltip_text("Change the note type").build();
        button.update_property(&[gtk::accessible::Property::Label(&format!("Note type: {}", if shown.ty.is_some() { name.as_str() } else { "none" }))]);
        let pick = hooks.pick.clone();
        button.connect_clicked(move |_| pick());
        wrap.append(&button);
    } else if shown.ty.is_some() {
        inner.add_css_class("dim-label");
        wrap.append(&inner);
    }
    wrap.upcast()
}

fn grid(ty: &NoteType, shown: &Shown, hooks: &Hooks) -> gtk::Widget {
    let grid = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(2).css_classes(["props-grid"]).build();
    for p in &ty.properties {
        grid.append(&row(p, shown, hooks));
    }
    let others: Vec<(&String, &PropValue)> = shown.props.values.iter().filter(|(id, _)| !ty.properties.iter().any(|p| &p.id == *id)).collect();
    if !others.is_empty() {
        let list = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(2).build();
        for (id, v) in &others {
            let name = shown
                .all
                .iter()
                .find_map(|t| t.properties.iter().find(|p| &p.id == *id).map(|p| p.name.clone()).or_else(|| t.removed_properties.iter().find(|p| &p.id == *id).map(|p| p.name.clone())))
                .unwrap_or_else(|| "Unknown property".to_owned());
            let line = labelled(&name, "format-justify-left-symbolic");
            let text = match v {
                PropValue::Text(s) => s.clone(),
                PropValue::Number(n) => format_number(*n),
                PropValue::List(l) => l.join(", "),
            };
            let value = gtk::Label::builder().label(&text).xalign(0.0).hexpand(true).wrap(true).css_classes(["dim-label"]).build();
            line.append(&value);
            if shown.can_edit {
                let remove = gtk::Button::builder().icon_name("window-close-symbolic").css_classes(["flat", "circular"]).tooltip_text("Remove").build();
                let (id, set) = ((*id).clone(), hooks.set_value.clone());
                remove.connect_clicked(move |_| set(&id, None));
                line.append(&remove);
            }
            list.append(&line);
        }
        let expander = gtk::Expander::builder().label(format!("Other ({})", others.len())).child(&list).css_classes(["dim-label"]).build();
        grid.append(&expander);
    }
    if shown.can_edit && ty.mine {
        grid.append(&add_property(ty, shown, hooks));
    }
    grid.upcast()
}

/// A row: the property's icon and name in a fixed-width column, then room for its value.
fn labelled(name: &str, icon: &str) -> gtk::Box {
    let row = gtk::Box::builder().spacing(8).css_classes(["prop-row"]).build();
    let label = gtk::Box::builder().spacing(8).width_request(LABEL).valign(gtk::Align::Start).css_classes(["prop-label"]).build();
    label.append(&gtk::Image::from_icon_name(icon));
    label.append(&gtk::Label::builder().label(name).xalign(0.0).ellipsize(gtk::pango::EllipsizeMode::End).css_classes(["dim-label", "caption"]).build());
    row.append(&label);
    row
}

fn row(p: &PropDef, shown: &Shown, hooks: &Hooks) -> gtk::Widget {
    let row = labelled(&p.name, kind_icon(&p.kind));
    let value = shown.props.values.get(&p.id);
    let edit = shown.can_edit;
    let set = hooks.set_value.clone();
    let id = p.id.clone();
    let summary;
    match p.kind.as_str() {
        "text" => {
            let text = match value {
                Some(PropValue::Text(s)) => s.clone(),
                _ => String::new(),
            };
            summary = text.clone();
            row.append(&entry(&text, edit, move |t| set(&id, (!t.is_empty()).then(|| PropValue::Text(t.chars().take(500).collect())))));
        }
        "number" => {
            let n = match value {
                Some(PropValue::Number(n)) => Some(*n),
                _ => None,
            };
            summary = n.map(|n| show_number(n, p)).unwrap_or_default();
            let shown_text = summary.clone();
            let e = entry(&shown_text, edit, {
                let id = id.clone();
                let set = set.clone();
                move |t| {
                    let t = t.replace(',', "");
                    match t.parse::<f64>().ok().filter(|f| f.is_finite()) {
                        Some(f) => set(&id, Some(PropValue::Number(f))),
                        None if t.is_empty() => set(&id, None),
                        None => set(&id, n.map(PropValue::Number)),
                    }
                }
            });
            // Editing shows the bare number; leaving shows it with its unit again.
            if let Some(entry) = e.downcast_ref::<gtk::Entry>() {
                if let Some(n) = n {
                    let (plain, nice) = (format!("{n}"), shown_text.clone());
                    let focus = gtk::EventControllerFocus::new();
                    let en = entry.clone();
                    let plain2 = plain.clone();
                    focus.connect_enter(move |_| en.set_text(&plain2));
                    let en = entry.clone();
                    focus.connect_leave(move |_| {
                        // The commit (below, on leave) reads the text first; this only restyles an unchanged value.
                        if en.text() == plain {
                            en.set_text(&nice);
                        }
                    });
                    entry.add_controller(focus);
                }
            }
            row.append(&e);
        }
        "date" => {
            let iso = match value {
                Some(PropValue::Text(s)) => Some(s.clone()),
                _ => None,
            };
            summary = iso.as_deref().map(show_date).unwrap_or_default();
            row.append(&date_button(iso.as_deref(), edit, move |d| set(&id, d.map(PropValue::Text))));
        }
        "daterange" => {
            let (a, b) = range_ends(value);
            summary = range_text(a.as_deref(), b.as_deref(), this_year()).unwrap_or_default();
            row.append(&range_button(a, b, edit, move |a, b| set(&id, range_value(a, b))));
        }
        "choice" => {
            let opts = p.options.clone().unwrap_or_default();
            let chosen = match value {
                Some(PropValue::Text(s)) => opts.iter().find(|o| &o.id == s).cloned(),
                _ => None,
            };
            summary = chosen.as_ref().map(|o| o.label.clone()).unwrap_or_default();
            row.append(&choice_button(&opts, chosen.as_ref().map(|o| o.id.as_str()), edit, move |v| set(&id, v.map(PropValue::Text))));
        }
        "link" => {
            let ids: Vec<String> = match value {
                Some(PropValue::Text(s)) => vec![s.clone()],
                Some(PropValue::List(l)) => l.clone(),
                _ => vec![],
            };
            let title = |id: &str| shown.titles.iter().find(|(i, _)| i == id).map(|(_, t)| if t.is_empty() { "New Note".to_owned() } else { t.clone() });
            summary = ids.iter().map(|i| title(i).unwrap_or_else(|| "Unavailable note".to_owned())).collect::<Vec<_>>().join(", ");
            let chips = gtk::FlowBox::builder()
                .selection_mode(gtk::SelectionMode::None)
                .homogeneous(false)
                .hexpand(true)
                .column_spacing(6)
                .row_spacing(4)
                .max_children_per_line(6)
                .valign(gtk::Align::Center)
                .css_classes(["link-chips"])
                .build();
            for id in &ids {
                let chip = gtk::Box::builder().spacing(0).css_classes(["link-chip"]).build();
                match title(id) {
                    Some(t) => {
                        let open = gtk::Button::builder().css_classes(["flat", "link-open"]).tooltip_text(format!("Open {t}")).build();
                        let inner = gtk::Box::builder().spacing(6).build();
                        inner.append(&gtk::Image::from_icon_name("text-x-generic-symbolic"));
                        inner.append(&gtk::Label::builder().label(&t).ellipsize(gtk::pango::EllipsizeMode::End).max_width_chars(28).build());
                        open.set_child(Some(&inner));
                        let (open_note, id) = (hooks.open_note.clone(), id.clone());
                        open.connect_clicked(move |_| open_note(&id));
                        chip.append(&open);
                    }
                    None => {
                        // Not clickable, and no title is known.
                        chip.add_css_class("dim-label");
                        chip.append(&gtk::Image::from_icon_name("text-x-generic-symbolic"));
                        chip.append(&gtk::Label::builder().label("Unavailable note").margin_start(6).margin_end(6).build());
                    }
                }
                if edit {
                    let rm = gtk::Button::builder().icon_name("window-close-symbolic").css_classes(["flat", "circular"]).tooltip_text("Remove").build();
                    let (set, rest) = (set.clone(), ids.iter().filter(|i| *i != id).cloned().collect::<Vec<_>>());
                    let multi = p.multi;
                    let prop = p.id.clone();
                    rm.connect_clicked(move |_| set(&prop, if multi && !rest.is_empty() { Some(PropValue::List(rest.clone())) } else { None }));
                    chip.append(&rm);
                }
                chips.append(&chip);
            }
            if edit && (p.multi || ids.is_empty()) {
                let add = if p.multi {
                    gtk::Button::builder().icon_name("list-add-symbolic").css_classes(["circular"]).tooltip_text("Link a note").build()
                } else {
                    gtk::Button::builder().label("Empty").css_classes(["flat", "dim-label", "prop-button"]).halign(gtk::Align::Start).build()
                };
                let (link, def) = (hooks.link.clone(), p.clone());
                add.connect_clicked(move |_| link(&def));
                chips.append(&add);
            } else if ids.is_empty() {
                chips.append(&pill_label("", true));
            }
            row.append(&chips);
        }
        _ => {
            let stars = match value {
                Some(PropValue::Number(n)) => n.round().clamp(0.0, 5.0) as u32,
                _ => 0,
            };
            summary = stars.to_string();
            row.append(&rating(stars, edit, move |n| set(&id, (n > 0).then_some(PropValue::Number(n as f64)))));
        }
    }
    // For driven checks: the row's name and what it shows.
    row.set_widget_name(&format!("{}: {}", p.name, summary));
    row.upcast()
}

/// A flat entry that commits on Enter and when focus leaves; plain text for a reader.
fn entry(text: &str, edit: bool, commit: impl Fn(String) + 'static) -> gtk::Widget {
    if !edit {
        let l = gtk::Label::builder().label(if text.is_empty() { "Empty" } else { text }).xalign(0.0).hexpand(true).wrap(true).build();
        if text.is_empty() {
            l.add_css_class("dim-label");
        }
        return l.upcast();
    }
    let e = gtk::Entry::builder().text(text).placeholder_text("Empty").hexpand(true).has_frame(false).css_classes(["prop-entry"]).max_length(500).build();
    let commit = Rc::new(commit);
    let last = Rc::new(RefCell::new(text.to_owned()));
    let go = {
        let (commit, last) = (commit.clone(), last.clone());
        move |e: &gtk::Entry| {
            let t = e.text().trim().to_owned();
            if *last.borrow() != t {
                last.replace(t.clone());
                commit(t);
            }
        }
    };
    {
        let go = go.clone();
        e.connect_activate(move |e| {
            go(e);
            if let Some(root) = e.root() {
                gtk::prelude::GtkWindowExt::set_focus(root.downcast_ref::<gtk::Window>().expect("window"), gtk::Widget::NONE);
            }
        });
    }
    let focus = gtk::EventControllerFocus::new();
    let en = e.clone();
    focus.connect_leave(move |_| go(&en));
    e.add_controller(focus);
    e.upcast()
}

fn pill_label(text: &str, empty: bool) -> gtk::Label {
    let l = gtk::Label::new(Some(if empty { "Empty" } else { text }));
    if empty {
        l.add_css_class("dim-label");
    }
    l
}

fn date_button(iso: Option<&str>, edit: bool, commit: impl Fn(Option<String>) + 'static) -> gtk::Widget {
    let label = pill_label(&iso.map(show_date).unwrap_or_default(), iso.is_none());
    if !edit {
        label.set_xalign(0.0);
        return label.upcast();
    }
    let button = gtk::MenuButton::builder().child(&label).css_classes(["flat", "prop-button"]).halign(gtk::Align::Start).build();
    let commit = Rc::new(commit);
    let popover = gtk::Popover::new();
    let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(6).margin_top(8).margin_bottom(8).margin_start(8).margin_end(8).build();
    let entry = gtk::Entry::builder().text(iso.unwrap_or("")).placeholder_text("YYYY-MM-DD").width_chars(12).build();
    col.append(&entry);
    let buttons = gtk::Box::builder().spacing(6).homogeneous(true).build();
    let today = gtk::Button::with_label("Today");
    let clear = gtk::Button::with_label("Clear");
    let set = gtk::Button::builder().label("Set").css_classes(["suggested-action"]).build();
    for b in [&today, &clear, &set] {
        buttons.append(b);
    }
    col.append(&buttons);
    popover.set_child(Some(&col));
    button.set_popover(Some(&popover));
    {
        let (commit, popover, field) = (commit.clone(), popover.clone(), entry.clone());
        let go = move || {
            if let Some(d) = parse_date(&field.text()) {
                popover.popdown();
                commit(Some(d));
            } else {
                field.add_css_class("error");
            }
        };
        let g = go.clone();
        set.connect_clicked(move |_| g());
        entry.connect_activate(move |_| go());
    }
    {
        let (commit, popover) = (commit.clone(), popover.clone());
        clear.connect_clicked(move |_| {
            popover.popdown();
            commit(None);
        });
    }
    {
        let (commit, popover) = (commit.clone(), popover.clone());
        today.connect_clicked(move |_| {
            popover.popdown();
            let now = glib::DateTime::now_local().expect("local time");
            commit(Some(format!("{:04}-{:02}-{:02}", now.year(), now.month(), now.day_of_month())));
        });
    }
    button.upcast()
}

/// A start and a finish, either of which can stay empty. One calendar in a popover: two toggles say which of
/// the two the next tapped day sets (start first, then finish); each has its own clear.
fn range_button(start: Option<String>, end: Option<String>, edit: bool, commit: impl Fn(Option<String>, Option<String>) + 'static) -> gtk::Widget {
    let text = range_text(start.as_deref(), end.as_deref(), this_year());
    let label = pill_label(text.as_deref().unwrap_or(""), text.is_none());
    if !edit {
        label.set_xalign(0.0);
        return label.upcast();
    }
    let button = gtk::MenuButton::builder().child(&label).css_classes(["flat", "prop-button"]).halign(gtk::Align::Start).tooltip_text("Choose dates").build();
    let popover = gtk::Popover::new();
    let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).margin_top(8).margin_bottom(8).margin_start(8).margin_end(8).build();
    let state = Rc::new(RefCell::new((start.clone(), end.clone())));
    let finish = Rc::new(std::cell::Cell::new(start.is_some() && end.is_none()));
    let busy = Rc::new(std::cell::Cell::new(false));
    let commit = Rc::new(commit);

    let ends = gtk::Box::builder().spacing(6).homogeneous(true).build();
    let make = |name: &str| {
        let b = gtk::ToggleButton::builder().css_classes(["range-end"]).build();
        b.update_property(&[gtk::accessible::Property::Label(name)]);
        let clear = gtk::Button::builder().icon_name("window-close-symbolic").css_classes(["flat", "circular"]).tooltip_text(format!("Clear the {}", name.to_lowercase())).build();
        let cell = gtk::Box::builder().spacing(2).build();
        cell.append(&b);
        cell.append(&clear);
        ends.append(&cell);
        (b, clear)
    };
    let (b_start, x_start) = make("Start");
    let (b_end, x_end) = make("Finish");
    col.append(&ends);
    let cal = gtk::Calendar::new();
    col.append(&cal);

    let seen = Rc::new(std::cell::Cell::new((0i32, 0i32)));
    let refresh: Rc<dyn Fn()> = {
        let (state, finish, busy, cal) = (state.clone(), finish.clone(), busy.clone(), cal.clone());
        let (b_start, b_end, x_start, x_end) = (b_start.clone(), b_end.clone(), x_start.clone(), x_end.clone());
        Rc::new(move || {
            let (a, b) = state.borrow().clone();
            let year = this_year();
            b_start.set_label(&format!("Start  {}", a.as_deref().map_or("not set".to_owned(), |d| short_day(d, year))));
            b_end.set_label(&format!("Finish  {}", b.as_deref().map_or("not set".to_owned(), |d| short_day(d, year))));
            busy.set(true);
            b_start.set_active(!finish.get());
            b_end.set_active(finish.get());
            busy.set(false);
            x_start.set_sensitive(a.is_some());
            x_end.set_sensitive(b.is_some());
            // Days of the range in the month shown.
            cal.clear_marks();
            let dt = cal.date();
            let (y, m) = (dt.year(), dt.month());
            for d in 1..=31u32 {
                let iso = format!("{y:04}-{m:02}-{d:02}");
                if parse_date(&iso).is_some() && a.as_deref().is_some_and(|a| iso.as_str() >= a) && b.as_deref().is_some_and(|b| iso.as_str() <= b) {
                    cal.mark_day(d);
                }
            }
        })
    };
    let show = |cal: &gtk::Calendar, iso: &str| {
        if let Some(d) = parse_date(iso) {
            let mut it = d.split('-').filter_map(|x| x.parse::<i32>().ok());
            if let (Some(y), Some(m), Some(day)) = (it.next(), it.next(), it.next())
                && let Ok(dt) = glib::DateTime::from_local(y, m, day, 0, 0, 0.0)
            {
                cal.select_day(&dt);
            }
        }
    };
    {
        let (state, finish, busy, cal, refresh, seen) = (state.clone(), finish.clone(), busy.clone(), cal.clone(), refresh.clone(), seen.clone());
        cal.connect_day_selected(move |c| {
            let dt = c.date();
            let key = (dt.year(), dt.month());
            if busy.get() {
                return;
            }
            // Paging to another month also selects a day there; only a tap inside the month shown picks.
            if seen.get() != key {
                seen.set(key);
                refresh();
                return;
            }
            let iso = format!("{:04}-{:02}-{:02}", dt.year(), dt.month(), dt.day_of_month());
            let (a, b) = state.borrow().clone();
            let (a, b, next) = pick_day(a, b, finish.get(), &iso);
            *state.borrow_mut() = (a, b);
            finish.set(next);
            refresh();
        });
    }
    for (b, is_finish) in [(&b_start, false), (&b_end, true)] {
        let (finish, busy, refresh) = (finish.clone(), busy.clone(), refresh.clone());
        b.connect_clicked(move |_| {
            if !busy.get() {
                finish.set(is_finish);
                refresh();
            }
        });
    }
    {
        let (state, finish, refresh) = (state.clone(), finish.clone(), refresh.clone());
        x_start.connect_clicked(move |_| {
            state.borrow_mut().0 = None;
            finish.set(false);
            refresh();
        });
    }
    {
        let (state, finish, refresh) = (state.clone(), finish.clone(), refresh.clone());
        x_end.connect_clicked(move |_| {
            state.borrow_mut().1 = None;
            finish.set(true);
            refresh();
        });
    }
    let buttons = gtk::Box::builder().spacing(6).homogeneous(true).build();
    let clear = gtk::Button::with_label("Clear");
    let done = gtk::Button::builder().label("Done").css_classes(["suggested-action"]).build();
    buttons.append(&clear);
    buttons.append(&done);
    col.append(&buttons);
    {
        let (commit, popover) = (commit.clone(), popover.clone());
        clear.connect_clicked(move |_| {
            popover.popdown();
            commit(None, None);
        });
    }
    {
        let (commit, popover, state) = (commit.clone(), popover.clone(), state.clone());
        done.connect_clicked(move |_| {
            popover.popdown();
            let (a, b) = state.borrow().clone();
            commit(a, b);
        });
    }
    popover.set_child(Some(&col));
    button.set_popover(Some(&popover));
    if let Some(d) = start.as_deref().or(end.as_deref()) {
        busy.set(true);
        show(&cal, d);
        busy.set(false);
    }
    let dt = cal.date();
    seen.set((dt.year(), dt.month()));
    refresh();
    button.upcast()
}

fn choice_button(opts: &[crate::api::PropOption], chosen: Option<&str>, edit: bool, commit: impl Fn(Option<String>) + 'static) -> gtk::Widget {
    let current = opts.iter().find(|o| Some(o.id.as_str()) == chosen);
    let label = pill_label(current.map_or("", |o| o.label.as_str()), current.is_none());
    if let Some(o) = current {
        label.add_css_class("status-pill");
        label.add_css_class(match o.style.as_str() {
            "accent" => "pill-accent",
            "strong" => "pill-strong",
            _ => "pill-plain",
        });
    }
    if !edit {
        label.set_xalign(0.0);
        label.set_halign(gtk::Align::Start);
        return label.upcast();
    }
    let button = gtk::MenuButton::builder().child(&label).css_classes(["flat", "prop-button"]).halign(gtk::Align::Start).build();
    let popover = gtk::Popover::new();
    let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(2).margin_top(6).margin_bottom(6).margin_start(6).margin_end(6).build();
    let commit = Rc::new(commit);
    let add = |text: &str, id: Option<String>, on: bool| {
        let b = gtk::Button::builder().css_classes(["flat"]).build();
        let inner = gtk::Box::builder().spacing(8).build();
        let check = gtk::Image::from_icon_name("object-select-symbolic");
        check.set_opacity(if on { 1.0 } else { 0.0 });
        inner.append(&check);
        inner.append(&gtk::Label::builder().label(text).xalign(0.0).build());
        b.set_child(Some(&inner));
        let (commit, popover) = (commit.clone(), popover.clone());
        b.connect_clicked(move |_| {
            popover.popdown();
            commit(id.clone());
        });
        col.append(&b);
    };
    for o in opts {
        add(&o.label, Some(o.id.clone()), Some(o.id.as_str()) == chosen);
    }
    if chosen.is_some() {
        add("None", None, false);
    }
    popover.set_child(Some(&col));
    button.set_popover(Some(&popover));
    button.upcast()
}

fn rating(stars: u32, edit: bool, commit: impl Fn(u32) + 'static) -> gtk::Widget {
    let row = gtk::Box::builder().css_classes(["stars"]).build();
    let commit = Rc::new(commit);
    for n in 1..=5u32 {
        let icon = if n <= stars { "starred-symbolic" } else { "non-starred-symbolic" };
        let b = gtk::Button::builder().icon_name(icon).css_classes(["flat", "star"]).sensitive(edit).tooltip_text(format!("{n} {}", if n == 1 { "star" } else { "stars" })).build();
        b.set_opacity(1.0);
        let commit = commit.clone();
        // The current rating clears it.
        b.connect_clicked(move |_| commit(if n == stars { 0 } else { n }));
        row.append(&b);
    }
    if stars == 0 {
        row.append(&gtk::Label::builder().label("Not rated yet").css_classes(["dim-label", "caption", "rating-hint"]).margin_start(6).build());
    }
    row.upcast()
}

/// A dialog with a search field over the titles in your tree, most recently edited first and without
/// the note itself (or notes already linked); picking one calls `apply` with its id.
pub fn link_picker(main: &Rc<Main>, note_id: &str, exclude: Vec<String>, apply: impl Fn(String) + 'static) {
    let dialog = adw::Dialog::builder().title("Link to a note").content_width(380).content_height(460).build();
    let apply = Rc::new(apply);
    let body = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).margin_top(8).margin_bottom(12).margin_start(12).margin_end(12).build();
    let search = gtk::SearchEntry::builder().placeholder_text("Search notes").build();
    body.append(&search);
    let list = gtk::ListBox::builder().selection_mode(gtk::SelectionMode::None).css_classes(["boxed-list"]).build();
    let scroll = gtk::ScrolledWindow::builder().child(&list).vexpand(true).hscrollbar_policy(gtk::PolicyType::Never).build();
    body.append(&scroll);
    let fill = {
        let (main, list, dialog, apply, own) = (main.clone(), list.clone(), dialog.clone(), apply.clone(), note_id.to_owned());
        Rc::new(move |q: &str| {
            while let Some(c) = list.first_child() {
                list.remove(&c);
            }
            let q = q.trim().to_lowercase();
            let mut notes: Vec<_> = main
                .store
                .tree
                .borrow()
                .notes
                .iter()
                .filter(|n| n.id != own && !exclude.contains(&n.id) && (q.is_empty() || n.title.to_lowercase().contains(&q) || (n.title.is_empty() && "new note".contains(&q))))
                .cloned()
                .collect();
            notes.sort_by(|a, b| b.updated_at.cmp(&a.updated_at));
            for n in notes.into_iter().take(60) {
                let row = adw::ActionRow::builder().title(glib::markup_escape_text(if n.title.is_empty() { "New Note" } else { &n.title })).activatable(true).build();
                row.add_prefix(&gtk::Image::from_icon_name("text-x-generic-symbolic"));
                let (apply, dialog, id) = (apply.clone(), dialog.clone(), n.id.clone());
                row.connect_activated(move |_| {
                    dialog.close();
                    apply(id.clone());
                });
                list.append(&row);
            }
            if list.first_child().is_none() {
                list.append(&adw::ActionRow::builder().title("No notes match").css_classes(["dim-label"]).build());
            }
        })
    };
    fill("");
    {
        let fill = fill.clone();
        search.connect_search_changed(move |s| fill(&s.text()));
    }
    let toolbar = adw::ToolbarView::new();
    toolbar.add_top_bar(&adw::HeaderBar::new());
    toolbar.set_content(Some(&body));
    dialog.set_child(Some(&toolbar));
    dialog.present(Some(&main.window));
    search.grab_focus();
}

/// "Add property": a name and a kind, added to the type for every note that uses it.
fn add_property(ty: &NoteType, shown: &Shown, hooks: &Hooks) -> gtk::Widget {
    let button = gtk::MenuButton::builder()
        .css_classes(["flat", "dim-label", "add-property"])
        .halign(gtk::Align::Start)
        .sensitive(shown.online)
        .tooltip_text(if shown.online { "" } else { "Needs a connection" })
        .build();
    let content = gtk::Box::builder().spacing(6).build();
    content.append(&gtk::Image::from_icon_name("list-add-symbolic"));
    content.append(&gtk::Label::new(Some(if shown.online { "Add property" } else { "Needs a connection" })));
    button.set_child(Some(&content));
    let popover = gtk::Popover::new();
    let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(6).margin_top(8).margin_bottom(8).margin_start(8).margin_end(8).width_request(260).build();
    let name = gtk::Entry::builder().placeholder_text("Name").max_length(40).build();
    col.append(&name);
    col.append(&gtk::Label::builder().label("Kind").xalign(0.0).css_classes(["dim-label", "caption-heading"]).build());
    let kind = Rc::new(RefCell::new("text".to_owned()));
    let mut group: Option<gtk::CheckButton> = None;
    for (k, label) in KINDS {
        let radio = gtk::CheckButton::builder().label(label).build();
        match &group {
            Some(g) => radio.set_group(Some(g)),
            None => {
                radio.set_active(true);
                group = Some(radio.clone());
            }
        }
        let kind = kind.clone();
        radio.connect_toggled(move |r| {
            if r.is_active() {
                kind.replace(k.to_owned());
            }
        });
        col.append(&radio);
    }
    let multi = gtk::CheckButton::builder().label("More than one").visible(false).build();
    col.append(&multi);
    {
        let (kind2, multi2) = (kind.clone(), multi.clone());
        // Shown only while Link to a note is the kind picked.
        glib::timeout_add_local(std::time::Duration::from_millis(150), move || {
            if multi2.root().is_none() {
                return glib::ControlFlow::Break;
            }
            multi2.set_visible(*kind2.borrow() == "link");
            glib::ControlFlow::Continue
        });
    }
    col.append(&gtk::Label::builder().label(format!("Every {} gets this property, empty until you fill it in.", ty.name)).xalign(0.0).wrap(true).css_classes(["dim-label", "caption"]).build());
    let add = gtk::Button::builder().label(format!("Add to {}", ty.name)).css_classes(["suggested-action"]).sensitive(false).build();
    {
        let add = add.clone();
        name.connect_changed(move |e| add.set_sensitive(!e.text().trim().is_empty()));
    }
    col.append(&add);
    popover.set_child(Some(&col));
    button.set_popover(Some(&popover));
    {
        let (main, ty, popover, name, kind, multi) = (hooks.main.clone(), ty.clone(), popover.clone(), name.clone(), kind.clone(), multi.clone());
        add.connect_clicked(move |_| {
            let new_name = name.text().trim().to_owned();
            let new_kind = kind.borrow().clone();
            let new_multi = multi.is_active();
            popover.popdown();
            let (main, ty) = (main.clone(), ty.clone());
            glib::spawn_future_local(async move {
                let mut props: Vec<serde_json::Value> = ty.properties.iter().map(|p| serde_json::json!({ "id": p.id, "name": p.name, "kind": p.kind })).collect();
                let mut fresh = serde_json::json!({ "name": new_name, "kind": new_kind });
                if new_kind == "choice" {
                    fresh["options"] = serde_json::json!([{ "label": "Yes" }, { "label": "No" }]);
                }
                if new_kind == "link" && new_multi {
                    fresh["multi"] = serde_json::json!(true);
                }
                props.push(fresh);
                let api = main.store.api.clone();
                let id = ty.id.clone();
                match bg(async move { api.update_type(&id, serde_json::json!({ "properties": props })).await }).await {
                    Ok(_) => main.store.refresh_types(),
                    Err(e) => main.toast(&e.to_string()),
                }
            });
        });
    }
    button.upcast()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_show_the_way_the_spec_says() {
        assert_eq!(format_number(25.0), "25");
        assert_eq!(format_number(1250.0), "1,250");
        assert_eq!(format_number(2.5), "2.5");
        assert_eq!(format_number(2.456), "2.46");
        assert_eq!(format_number(-1234567.0), "-1,234,567");
        let p = |unit: &str, before| PropDef { id: "x".into(), name: "n".into(), kind: "number".into(), options: None, unit: Some(unit.into()), unit_before: Some(before), multi: false };
        assert_eq!(show_number(25.0, &p("min", false)), "25 min");
        assert_eq!(show_number(640.0, &p("$", true)), "$640");
    }

    #[test]
    fn dates_show_and_parse() {
        assert_eq!(show_date("2026-11-12"), "Nov 12, 2026");
        assert_eq!(parse_date("2026-11-12").as_deref(), Some("2026-11-12"));
        assert_eq!(parse_date("2026-2-30"), None);
        assert_eq!(parse_date("nope"), None);
        assert_eq!(parse_date("2024-02-29").as_deref(), Some("2024-02-29"));
    }

    #[test]
    fn a_range_reads_and_shows_either_end() {
        assert_eq!(range_text(Some("2026-12-03"), Some("2026-12-12"), 2026).as_deref(), Some("Dec 3 \u{2192} Dec 12"));
        assert_eq!(range_text(Some("2026-12-03"), None, 2026).as_deref(), Some("Started Dec 3"));
        assert_eq!(range_text(None, Some("2026-12-12"), 2026).as_deref(), Some("Finished Dec 12"));
        assert_eq!(range_text(Some("2025-11-28"), Some("2026-01-02"), 2026).as_deref(), Some("Nov 28, 2025 \u{2192} Jan 2"));
        assert_eq!(range_text(None, None, 2026), None);
        // Stored as two strings, "" for an open end; neither end clears it.
        assert_eq!(range_value(Some("2026-12-03".into()), None), Some(PropValue::List(vec!["2026-12-03".into(), String::new()])));
        assert_eq!(range_value(None, None), None);
        assert_eq!(range_ends(Some(&PropValue::List(vec!["2026-12-03".into(), String::new()]))), (Some("2026-12-03".into()), None));
        assert_eq!(range_ends(Some(&PropValue::List(vec![String::new(), String::new()]))), (None, None));
        assert_eq!(range_ends(Some(&PropValue::Text("x".into()))), (None, None));
    }

    #[test]
    fn tapping_days_sets_the_start_then_the_finish() {
        // Start first, then the finish.
        let (a, b, next) = pick_day(None, None, false, "2026-12-03");
        assert_eq!((a.as_deref(), b.as_deref(), next), (Some("2026-12-03"), None, true));
        let (a, b, next) = pick_day(a, b, next, "2026-12-12");
        assert_eq!((a.as_deref(), b.as_deref(), next), (Some("2026-12-03"), Some("2026-12-12"), false));
        // A finish before the start starts over from that day.
        let (a, b, next) = pick_day(Some("2026-12-03".into()), None, true, "2026-12-01");
        assert_eq!((a.as_deref(), b.as_deref(), next), (Some("2026-12-01"), None, true));
        // A new start after the old finish drops the finish; one before it keeps it.
        let (a, b, _) = pick_day(Some("2026-12-03".into()), Some("2026-12-12".into()), false, "2026-12-20");
        assert_eq!((a.as_deref(), b.as_deref()), (Some("2026-12-20"), None));
        let (a, b, _) = pick_day(Some("2026-12-03".into()), Some("2026-12-12".into()), false, "2026-12-05");
        assert_eq!((a.as_deref(), b.as_deref()), (Some("2026-12-05"), Some("2026-12-12")));
    }
}
