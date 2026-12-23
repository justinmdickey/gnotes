//! How the app looks on this computer: Preferences > Appearance. Style is GTK (stock Adwaita, the
//! default and the app as it always was) or OLED (the suite's look: black ground, one accent, Inter);
//! Theme is System, Light or Dark in either style; the accent is the OLED style's. The web client has
//! the same three choices with the same names and saved values (web/src/lib/appearance.ts).
//!
//! The OLED look itself is two files and a table: `oled.css` (shapes and the font), and the colors in
//! `tokens-oled.css` / `tokens-oled-dark.css` and `tokens::OLED_ACCENTS`, all three generated from
//! docs/design/tokens-oled.json. They are loaded above `style.css` while the style is OLED and taken
//! away when it is not, so the GTK style never sees them.

use std::{
    cell::{Cell, RefCell},
    path::{Path, PathBuf},
    rc::Rc,
};

use adw::prelude::*;
use serde::{Deserialize, Serialize};

use super::tokens::{self, Accent};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Style {
    Gtk,
    Oled,
}

impl Style {
    /// The order of the row.
    pub const ALL: [Style; 2] = [Style::Gtk, Style::Oled];

    /// What is saved.
    pub fn id(self) -> &'static str {
        match self {
            Style::Gtk => "gtk",
            Style::Oled => "oled",
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Style::Gtk => "GTK",
            Style::Oled => "OLED",
        }
    }

    /// A missing or unknown id (an older or newer build wrote it) is GTK.
    pub fn from_id(id: Option<&str>) -> Style {
        Style::ALL.into_iter().find(|s| Some(s.id()) == id).unwrap_or(Style::Gtk)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Theme {
    System,
    Light,
    Dark,
}

impl Theme {
    pub const ALL: [Theme; 3] = [Theme::System, Theme::Light, Theme::Dark];

    pub fn id(self) -> &'static str {
        match self {
            Theme::System => "system",
            Theme::Light => "light",
            Theme::Dark => "dark",
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Theme::System => "System",
            Theme::Light => "Light",
            Theme::Dark => "Dark",
        }
    }

    /// A missing or unknown id follows the desktop, as the app did before it had this choice.
    pub fn from_id(id: Option<&str>) -> Theme {
        Theme::ALL.into_iter().find(|t| Some(t.id()) == id).unwrap_or(Theme::System)
    }

    fn scheme(self) -> adw::ColorScheme {
        match self {
            Theme::System => adw::ColorScheme::Default,
            Theme::Light => adw::ColorScheme::ForceLight,
            Theme::Dark => adw::ColorScheme::ForceDark,
        }
    }
}

/// The accent saved as `id`; a missing or unknown one is the default, Gold.
pub fn accent(id: Option<&str>) -> &'static Accent {
    let find = |id: &str| tokens::OLED_ACCENTS.iter().find(|a| a.id == id);
    id.and_then(find).or_else(|| find(tokens::OLED_ACCENT_DEFAULT)).unwrap_or(&tokens::OLED_ACCENTS[0])
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Appearance {
    pub style: Style,
    pub theme: Theme,
    pub accent: &'static Accent,
}

/// The file's shape: plain ids, so one unknown value falls back alone and the others hold.
#[derive(Default, Serialize, Deserialize)]
struct Saved {
    #[serde(default)]
    style: Option<String>,
    #[serde(default)]
    theme: Option<String>,
    #[serde(default)]
    accent: Option<String>,
}

impl Default for Appearance {
    /// What a computer that never opened Appearance gets: the app exactly as it was before Style existed.
    fn default() -> Self {
        Appearance { style: Style::Gtk, theme: Theme::System, accent: accent(None) }
    }
}

impl Appearance {
    fn path() -> PathBuf {
        crate::cache::config_dir().join("appearance.json")
    }

    pub fn load() -> Appearance {
        Self::load_from(&Self::path())
    }

    /// No file, or one that does not parse, is the default.
    pub fn load_from(path: &Path) -> Appearance {
        let saved: Saved = std::fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        Appearance {
            style: Style::from_id(saved.style.as_deref()),
            theme: Theme::from_id(saved.theme.as_deref()),
            accent: accent(saved.accent.as_deref()),
        }
    }

    pub fn save_to(&self, path: &Path) -> std::io::Result<()> {
        let saved = Saved {
            style: Some(self.style.id().into()),
            theme: Some(self.theme.id().into()),
            accent: Some(self.accent.id.into()),
        };
        crate::cache::write_atomic(path, &serde_json::to_vec_pretty(&saved)?, false)
    }

    /// The accent is the OLED style's; the GTK style keeps the desktop's own.
    pub fn shows_accent(&self) -> bool {
        self.style == Style::Oled
    }
}

/// "#rrggbb" as GTK CSS at `percent` opacity.
fn tint(hex: &str, percent: u32) -> String {
    let n = u32::from_str_radix(hex.trim_start_matches('#'), 16).unwrap_or(0);
    format!("rgb({} {} {} / {percent}%)", (n >> 16) & 255, (n >> 8) & 255, n & 255)
}

/// The accent's part of the OLED look in one theme: the fill, the tone for text on the ground, black
/// on the fill, the soft fill behind what is selected, and each swatch's own color for the Accent row.
pub fn accent_css(accent: &Accent, dark: bool) -> String {
    let fill = accent.fill;
    let text = if dark { accent.fill } else { accent.text_light };
    let fg = tokens::OLED_ACCENT_FG;
    let soft = tint(fill, if dark { tokens::OLED_ACCENT_SOFT_DARK } else { tokens::OLED_ACCENT_SOFT_LIGHT });
    let mut css = format!(
        "@define-color accent_bg_color {fill};\n@define-color accent_color {text};\n@define-color accent_fg_color {fg};\n\
         :root {{\n  --accent-bg-color: {fill};\n  --accent-color: {text};\n  --accent-fg-color: {fg};\n  \
         --gnotes-accent-soft: {soft};\n  --gnotes-toast-action: {fill};\n}}\n"
    );
    for a in &tokens::OLED_ACCENTS {
        css.push_str(&format!("button.accent-swatch.swatch-{} {{ background-color: {}; }}\n", a.id, a.fill));
    }
    css
}

// ---- the running app --------------------------------------------------------------------

struct Live {
    look: Cell<Appearance>,
    /// The OLED style's colors for the theme in use, its accent, and its stylesheet.
    colors: gtk::CssProvider,
    accent: gtk::CssProvider,
    sheet: gtk::CssProvider,
    /// The three are on the display.
    on: Cell<bool>,
    /// Called after the look has changed; one that returns false is dropped.
    listeners: RefCell<Vec<Box<dyn Fn() -> bool>>>,
}

thread_local! {
    static LIVE: Rc<Live> = {
        let sheet = gtk::CssProvider::new();
        sheet.load_from_string(include_str!("oled.css"));
        Rc::new(Live {
            look: Cell::new(Appearance::default()),
            colors: gtk::CssProvider::new(),
            accent: gtk::CssProvider::new(),
            sheet,
            on: Cell::new(false),
            listeners: RefCell::new(Vec::new()),
        })
    };
}

fn live() -> Rc<Live> {
    LIVE.with(Rc::clone)
}

/// Above style.css and the document font (both at APPLICATION), whatever order they were added in.
const PRIORITY: u32 = gtk::STYLE_PROVIDER_PRIORITY_APPLICATION + 1;

/// Puts the OLED files on the display, or takes them off: the whole difference between the styles.
fn restyle(live: &Live) {
    let Some(display) = gtk::gdk::Display::default() else { return };
    let look = live.look.get();
    let providers = [&live.colors, &live.accent, &live.sheet];
    if live.on.replace(false) {
        for p in providers {
            gtk::style_context_remove_provider_for_display(&display, p);
        }
    }
    if look.style == Style::Oled {
        let dark = adw::StyleManager::default().is_dark();
        live.colors.load_from_string(if dark { include_str!("tokens-oled-dark.css") } else { include_str!("tokens-oled.css") });
        live.accent.load_from_string(&accent_css(look.accent, dark));
        for p in providers {
            gtk::style_context_add_provider_for_display(&display, p, PRIORITY);
        }
        live.on.set(true);
    }
}

fn notify(live: &Live) {
    // Out of the cell while they run, so one may add another.
    let mut running = live.listeners.take();
    running.retain(|f| f());
    let mut added = live.listeners.borrow_mut();
    running.append(&mut added);
    *added = running;
}

/// A screenshot or test run that names its theme (`GNOTES_STYLE=dark|light`, shot.rs) keeps it.
fn theme_forced() -> bool {
    matches!(std::env::var("GNOTES_STYLE").as_deref(), Ok("dark" | "light"))
}

/// At startup, after style.css is loaded: the saved look, kept right as the desktop goes light or dark.
pub fn init() {
    let live = live();
    let look = Appearance::load();
    live.look.set(look);
    // System is the app as it was: the style manager is left alone.
    if look.theme != Theme::System && !theme_forced() {
        adw::StyleManager::default().set_color_scheme(look.theme.scheme());
    }
    restyle(&live);
    adw::StyleManager::default().connect_dark_notify(|_| {
        let live = self::live();
        restyle(&live);
        notify(&live);
    });
}

pub fn current() -> Appearance {
    live().look.get()
}

/// Calls `f` after the style or the accent has changed, for what CSS does not reach (the colors
/// of a note's text tags). Light and dark have their own signal, the style manager's. `f` returns
/// false once its widget is gone.
pub fn connect_changed(f: impl Fn() -> bool + 'static) {
    live().listeners.borrow_mut().push(Box::new(f));
}

fn change(edit: impl FnOnce(&mut Appearance)) {
    let live = live();
    let before = live.look.get();
    let mut look = before;
    edit(&mut look);
    if look == before {
        return;
    }
    live.look.set(look);
    if let Err(e) = look.save_to(&Appearance::path()) {
        eprintln!("saving appearance: {e}");
    }
    let manager = adw::StyleManager::default();
    let was_dark = manager.is_dark();
    if look.theme != before.theme && !theme_forced() {
        manager.set_color_scheme(look.theme.scheme());
    }
    // Going light or dark restyles and notifies by itself (init).
    if manager.is_dark() == was_dark {
        restyle(&live);
        notify(&live);
    }
}

pub fn set_style(style: Style) {
    change(|a| a.style = style);
}

pub fn set_theme(theme: Theme) {
    change(|a| a.theme = theme);
}

pub fn set_accent(id: &str) {
    let picked = accent(Some(id));
    change(|a| a.accent = picked);
}

// ---- Preferences ------------------------------------------------------------------------

/// Preferences > Appearance: Style, Theme, and with OLED the Accent. Each applies at once.
pub fn group() -> adw::PreferencesGroup {
    let look = current();
    let group = adw::PreferencesGroup::builder().title("Appearance").build();

    let style = adw::ComboRow::builder()
        .title("Style")
        .model(&gtk::StringList::new(&Style::ALL.map(Style::name)))
        .selected(Style::ALL.iter().position(|s| *s == look.style).unwrap_or(0) as u32)
        .build();
    let theme = adw::ComboRow::builder()
        .title("Theme")
        .model(&gtk::StringList::new(&Theme::ALL.map(Theme::name)))
        .selected(Theme::ALL.iter().position(|t| *t == look.theme).unwrap_or(0) as u32)
        .build();
    let accent = accent_row(look.accent);
    accent.set_visible(look.shows_accent());

    let row = accent.clone();
    style.connect_selected_notify(move |s| {
        let picked = Style::ALL.get(s.selected() as usize).copied().unwrap_or(Style::Gtk);
        set_style(picked);
        row.set_visible(current().shows_accent());
    });
    theme.connect_selected_notify(|t| {
        set_theme(Theme::ALL.get(t.selected() as usize).copied().unwrap_or(Theme::System));
    });

    group.add(&style);
    group.add(&theme);
    group.add(&accent);
    group
}

/// "Accent" on a line of its own, the eight swatches spread under it.
fn accent_row(picked: &'static Accent) -> adw::PreferencesRow {
    let title = gtk::Label::builder().label("Accent").xalign(0.0).build();
    let swatches = gtk::Box::builder().orientation(gtk::Orientation::Horizontal).homogeneous(true).build();
    let mut first: Option<gtk::ToggleButton> = None;
    for a in &tokens::OLED_ACCENTS {
        let swatch = gtk::ToggleButton::builder()
            .icon_name("object-select-symbolic")
            .tooltip_text(a.name)
            .halign(gtk::Align::Center)
            .valign(gtk::Align::Center)
            .css_classes(["accent-swatch", &format!("swatch-{}", a.id)])
            .active(a.id == picked.id)
            .build();
        swatch.update_property(&[gtk::accessible::Property::Label(a.name)]);
        match &first {
            Some(f) => swatch.set_group(Some(f)),
            None => first = Some(swatch.clone()),
        }
        swatch.connect_toggled(move |s| {
            if s.is_active() {
                set_accent(a.id);
            }
        });
        swatches.append(&swatch);
    }
    let content = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(tokens::SPACE_XS)
        .margin_top(tokens::SPACE_LG)
        .margin_bottom(tokens::SPACE_MD)
        .margin_start(tokens::SPACE_LG)
        .margin_end(tokens::SPACE_LG)
        .build();
    content.append(&title);
    content.append(&swatches);
    adw::PreferencesRow::builder().title("Accent").activatable(false).child(&content).build()
}

// ---- for gtk/scripts/e2e.mjs (drive.rs) ---------------------------------------------------

/// A color as "#rrggbb".
fn hex(c: gtk::gdk::RGBA) -> String {
    let p = |v: f32| (v * 255.0).round() as u8;
    format!("#{:02x}{:02x}{:02x}", p(c.red()), p(c.green()), p(c.blue()))
}

/// The look in use and what the window really draws with, plus what the open Preferences shows.
pub fn dump(window: &gtk::Widget, dialog: Option<&gtk::Widget>) -> serde_json::Value {
    fn accent_row_shown(w: &gtk::Widget) -> bool {
        if let Some(row) = w.downcast_ref::<adw::PreferencesRow>()
            && row.title() == "Accent"
        {
            return row.is_visible() && row.is_mapped();
        }
        let mut child = w.first_child();
        while let Some(c) = child {
            if accent_row_shown(&c) {
                return true;
            }
            child = c.next_sibling();
        }
        false
    }
    let look = current();
    serde_json::json!({
        "style": look.style.id(),
        "theme": look.theme.id(),
        "accent": look.accent.id,
        "dark": adw::StyleManager::default().is_dark(),
        "text_color": hex(window.color()),
        "accent_color": hex(super::styling::accent()),
        "accent_row": dialog.is_some_and(accent_row_shown),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_computer_that_never_chose_gets_gtk_system_and_gold() {
        let dir = tempfile::tempdir().unwrap();
        let look = Appearance::load_from(&dir.path().join("appearance.json"));
        assert_eq!(look, Appearance::default());
        assert_eq!((look.style, look.theme, look.accent.id), (Style::Gtk, Theme::System, "gold"));
        assert!(!look.shows_accent());
    }

    #[test]
    fn the_choices_and_their_names_in_the_order_shown() {
        assert_eq!(Style::ALL.map(Style::name), ["GTK", "OLED"]);
        assert_eq!(Theme::ALL.map(Theme::name), ["System", "Light", "Dark"]);
        assert_eq!(tokens::OLED_ACCENTS.map(|a| a.name), ["Gold", "Orange", "Red", "Pink", "Purple", "Blue", "Teal", "Green"]);
        assert_eq!(tokens::OLED_ACCENTS[0].fill, "#e9b949");
        // The web client saves the same ids (web/src/lib/appearance.ts).
        assert_eq!(Style::ALL.map(Style::id), ["gtk", "oled"]);
        assert_eq!(Theme::ALL.map(Theme::id), ["system", "light", "dark"]);
    }

    #[test]
    fn what_is_saved_is_read_back() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("config/appearance.json");
        let look = Appearance { style: Style::Oled, theme: Theme::Light, accent: accent(Some("teal")) };
        look.save_to(&path).unwrap();
        assert_eq!(Appearance::load_from(&path), look);
        let text = std::fs::read_to_string(&path).unwrap();
        assert!(text.contains("\"oled\"") && text.contains("\"light\"") && text.contains("\"teal\""), "{text}");
    }

    #[test]
    fn an_unknown_saved_value_is_the_default_one_by_one() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("appearance.json");
        std::fs::write(&path, r#"{"style":"neon","theme":"dark","accent":"mauve","later":1}"#).unwrap();
        let look = Appearance::load_from(&path);
        assert_eq!((look.style, look.theme, look.accent.id), (Style::Gtk, Theme::Dark, "gold"));
        std::fs::write(&path, "not json").unwrap();
        assert_eq!(Appearance::load_from(&path), Appearance::default());
        std::fs::write(&path, r#"{"style":"oled"}"#).unwrap();
        let look = Appearance::load_from(&path);
        assert_eq!((look.style, look.theme, look.accent.id), (Style::Oled, Theme::System, "gold"));
    }

    #[test]
    fn the_accent_row_shows_only_with_oled() {
        let mut look = Appearance::default();
        assert!(!look.shows_accent());
        look.style = Style::Oled;
        assert!(look.shows_accent());
    }

    #[test]
    fn the_theme_maps_to_the_style_manager() {
        assert_eq!(Theme::System.scheme(), adw::ColorScheme::Default);
        assert_eq!(Theme::Light.scheme(), adw::ColorScheme::ForceLight);
        assert_eq!(Theme::Dark.scheme(), adw::ColorScheme::ForceDark);
    }

    #[test]
    fn the_accent_fills_in_both_themes_and_darkens_as_text_on_light() {
        let blue = accent(Some("blue"));
        let dark = accent_css(blue, true);
        assert!(dark.contains("--accent-bg-color: #5b9bf5;") && dark.contains("--accent-color: #5b9bf5;"), "{dark}");
        assert!(dark.contains("--gnotes-accent-soft: rgb(91 155 245 / 16%);"), "{dark}");
        let light = accent_css(blue, false);
        assert!(light.contains("--accent-bg-color: #5b9bf5;") && light.contains("--accent-color: #1a68cc;"), "{light}");
        assert!(light.contains("--gnotes-accent-soft: rgb(91 155 245 / 20%);"), "{light}");
        // Black on every fill, and each swatch's own color for the row.
        assert!(light.contains("--accent-fg-color: #000000;") && light.contains("button.accent-swatch.swatch-green { background-color: #6cc56f; }"));
    }

    fn luminance(hex: &str) -> f64 {
        let n = u32::from_str_radix(hex.trim_start_matches('#'), 16).unwrap();
        let lin = |c: u32| {
            let s = c as f64 / 255.0;
            if s <= 0.03928 { s / 12.92 } else { ((s + 0.055) / 1.055).powf(2.4) }
        };
        0.2126 * lin((n >> 16) & 255) + 0.7152 * lin((n >> 8) & 255) + 0.0722 * lin(n & 255)
    }

    fn contrast(a: &str, b: &str) -> f64 {
        let (la, lb) = (luminance(a), luminance(b));
        (la.max(lb) + 0.05) / (la.min(lb) + 0.05)
    }

    /// A color the generated file sets: `--name: #rrggbb;`.
    fn token<'a>(css: &'a str, name: &str) -> &'a str {
        let at = css.find(&format!("--{name}: ")).unwrap_or_else(|| panic!("{name}")) + name.len() + 4;
        &css[at..at + 7]
    }

    #[test]
    fn every_accent_reads_on_the_ground_in_both_themes() {
        let (light, dark) = (include_str!("tokens-oled.css"), include_str!("tokens-oled-dark.css"));
        for a in &tokens::OLED_ACCENTS {
            for ground in ["window-bg-color", "sidebar-bg-color", "popover-bg-color"] {
                assert!(contrast(a.fill, token(dark, ground)) >= 4.5, "{} on dark {ground}", a.name);
                assert!(contrast(a.text_light, token(light, ground)) >= 4.5, "{} on light {ground}", a.name);
            }
            // Black on the fill.
            assert!(contrast(tokens::OLED_ACCENT_FG, a.fill) >= 4.5, "{}", a.name);
        }
    }

    #[test]
    fn text_reads_on_every_ground_in_both_themes() {
        for css in [include_str!("tokens-oled.css"), include_str!("tokens-oled-dark.css")] {
            for ground in ["window-bg-color", "sidebar-bg-color", "popover-bg-color", "card-bg-color", "dialog-bg-color"] {
                let bg = token(css, ground);
                assert!(contrast(token(css, "window-fg-color"), bg) >= 12.0, "text on {ground}");
                assert!(contrast(token(css, "gnotes-dim-fg"), bg) >= 4.5, "second text on {ground}");
                assert!(contrast(token(css, "gnotes-muted-fg"), bg) >= 4.5, "muted text on {ground}");
                assert!(contrast(token(css, "destructive-color"), bg) >= 4.5, "error text on {ground}");
            }
        }
        assert_eq!(token(include_str!("tokens-oled-dark.css"), "window-bg-color"), "#000000");
    }
}
