//! The GTK app: sign-in, then the sidebar and the open note side by side.

// Boxed callbacks are how GTK code hands actions around.
#![allow(clippy::type_complexity)]

mod ai;
mod appearance;
mod complete;
mod ask;
mod code;
mod dialogs;
mod drive;
mod editor;
mod lists;
mod login;
mod markdown;
mod noteview;
mod props;
mod reminders;
mod settings;
mod shot;
mod sidebar;
mod store;
mod tables;
mod tasks;
mod tokens;
mod types;
mod updates;
mod views;
mod styling;
mod window;

use adw::prelude::*;

pub const APP_ID: &str = "com.erisdor.Gnotes";

/// A person as a dot with their initial in their user color, as the PWA shows them. `size` is 24, 26 or 32.
pub fn person(name: &str, color: &str, size: i32) -> gtk::Label {
    let initial: String = name.trim().chars().next().map(|c| c.to_uppercase().collect()).unwrap_or_default();
    gtk::Label::builder()
        .label(initial)
        .tooltip_text(name)
        .valign(gtk::Align::Center)
        .halign(gtk::Align::Center)
        .css_classes(["peer", color, &format!("size-{size}")])
        .build()
}

/// The app icon, where the icon theme finds it even when the app isn't installed.
fn install_icon() {
    let dir = crate::cache::data_dir().join("icons");
    let path = dir.join("hicolor/scalable/apps").join(format!("{APP_ID}.svg"));
    let svg = include_bytes!("../../data/com.erisdor.Gnotes.svg");
    if std::fs::read(&path).ok().as_deref() != Some(&svg[..]) {
        let _ = std::fs::create_dir_all(path.parent().expect("icon folder"));
        let _ = std::fs::write(&path, svg);
    }
    gtk::IconTheme::for_display(&gtk::gdk::Display::default().expect("display")).add_search_path(dir);
}

/// Note text in the desktop's document font, as GNOME's Text Editor has it, kept up to date.
fn follow_document_font() {
    let css = gtk::CssProvider::new();
    gtk::style_context_add_provider_for_display(
        &gtk::gdk::Display::default().expect("display"),
        &css,
        gtk::STYLE_PROVIDER_PRIORITY_APPLICATION,
    );
    let load = move |manager: &adw::StyleManager| {
        let font = gtk::pango::FontDescription::from_string(&manager.document_font_name());
        let family = font.family().map(|f| f.replace('"', "")).unwrap_or_else(|| "sans-serif".into());
        let mut rule = format!("font-family: \"{family}\";");
        // An empty note's view is in the title's look (the h1 tag's scale, styling.rs), so the
        // cursor sits on the "Title" hint at the title's size, with nothing yet to tag.
        let mut title_size = "175%".to_owned();
        if font.size() > 0 {
            let size = font.size() as f64 / gtk::pango::SCALE as f64;
            let unit = if font.is_size_absolute() { "px" } else { "pt" };
            rule.push_str(&format!(" font-size: {size}{unit};"));
            title_size = format!("{}{unit}", size * 1.75);
        }
        css.load_from_string(&format!(
            ".note-text {{ {rule} }}\n.note-text.empty-title {{ font-size: {title_size}; font-weight: 800; }}"
        ));
    };
    let manager = adw::StyleManager::default();
    load(&manager);
    manager.connect_document_font_name_notify(load);
}

pub fn run() -> gtk::glib::ExitCode {
    // Start the runtime before any window, so the first request doesn't wait for it.
    let _ = crate::runtime();
    let app = adw::Application::builder().application_id(APP_ID).build();
    // A run with its own folder (tests, screenshots) is its own instance, not a second window of yours.
    if std::env::var_os("GNOTES_GTK_DIR").is_some() {
        app.set_flags(gtk::gio::ApplicationFlags::NON_UNIQUE);
    }
    app.connect_startup(|_| {
        install_icon();
        shot::force_style();
        gtk::Window::set_default_icon_name(APP_ID);
        // The design tokens first (docs/design), then the dark values while the theme is dark, then ours.
        let display = gtk::gdk::Display::default().expect("display");
        let tokens = gtk::CssProvider::new();
        tokens.load_from_string(include_str!("tokens.css"));
        gtk::style_context_add_provider_for_display(&display, &tokens, gtk::STYLE_PROVIDER_PRIORITY_APPLICATION);
        let dark = gtk::CssProvider::new();
        dark.load_from_string(include_str!("tokens-dark.css"));
        let follow = move |manager: &adw::StyleManager| {
            let display = gtk::gdk::Display::default().expect("display");
            gtk::style_context_remove_provider_for_display(&display, &dark);
            if manager.is_dark() {
                gtk::style_context_add_provider_for_display(&display, &dark, gtk::STYLE_PROVIDER_PRIORITY_APPLICATION);
            }
        };
        follow(&adw::StyleManager::default());
        adw::StyleManager::default().connect_dark_notify(follow);
        let css = gtk::CssProvider::new();
        css.load_from_string(include_str!("style.css"));
        gtk::style_context_add_provider_for_display(
            &gtk::gdk::Display::default().expect("display"),
            &css,
            gtk::STYLE_PROVIDER_PRIORITY_APPLICATION,
        );
        follow_document_font();
        // Last, so the OLED style, when it is the one chosen, sits above all of the above.
        appearance::init();
    });
    app.connect_activate(|app| {
        if let Some(win) = app.active_window() {
            win.present();
            return;
        }
        window::Window::new(app).present();
        updates::check_if_due();
    });
    app.run()
}
