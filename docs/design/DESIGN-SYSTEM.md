# Gnotes design system

One product, three clients: the web app and PWA (`web/`), the Linux app (`gtk/`) and the Android app (`android/`). Each uses its platform's own widgets (the web's Adwaita-like CSS, libadwaita, Material 3). All three share the things on this page: colours, type, icons, names, where things live, how things behave and what the words say.

This page is the source of truth. `tokens.json` beside it is the same information for machines, and `DIVERGENCES.md` lists where the apps do not follow it yet. When this page and an app disagree, the app is wrong, unless the difference is in [What may differ](#what-may-differ-per-platform).

The web app is the reference look. A new pattern is designed there first, then mapped to the other two.

## Contents

1. [Principles](#1-principles)
2. [Tokens](#2-tokens)
3. [How each platform maps the tokens](#3-how-each-platform-maps-the-tokens)
4. [Icons](#4-icons)
5. [Navigation and where things live](#5-navigation-and-where-things-live)
6. [Components and patterns](#6-components-and-patterns)
7. [Words](#7-words)
8. [The parity rule](#8-the-parity-rule)
9. [Adopting the tokens](#9-adopting-the-tokens)

## 1. Principles

1. **Native shell, shared content.** Window chrome, navigation containers, dialogs, menus, switches and pickers come from the platform. What is inside a note, and the facts a row shows, are the same everywhere.
2. **Blue means primary or here.** The accent marks the one main action on a screen and the place you are in (current tab, crumbs, notebook icons). Tools in a header are plain foreground.
3. **Yellow means shared, and only that.** The shared badge is the only yellow thing in the interface. Search matches use the highlighter yellow as a background, never as an icon or button colour.
4. **Red means it removes something, or something is late or broken.**
5. **The note is the same page everywhere.** A note written on one client must look like the same document on the other two: same heading steps, same round checkboxes, same quote bar, same code tint.
6. **Same name, same place.** A feature has one name (see [Words](#7-words)) and lives in the same spot in the structure on every client, even when the container differs (a tab on a phone, a sidebar row on a desktop).
7. **Tokens only.** No colour, size, corner or duration is typed into a component. If a value is missing, add a token.

## 2. Tokens

Values live in [`tokens.json`](tokens.json). The tables here explain what each one is for. Colours are written `#rrggbb`, or `#rrggbb/NN` where NN is opacity in percent.

### 2.1 Colour roles

Surfaces and text come from GNOME's Adwaita palette.

| Role | Light | Dark | Use |
|---|---|---|---|
| `window-bg` | `#fafafb` | `#222226` | The app's ground: lists, settings, the area behind cards |
| `view-bg` | `#ffffff` | `#1d1d20` | The page a note is written on |
| `sidebar-bg` | `#ebebed` | `#2e2e32` | The notebook tree on wide windows |
| `headerbar-bg` | `#ffffff` | `#2e2e32` | Header bars and the bottom tab bar |
| `dialog-bg` | `#fafafb` | `#36363a` | Dialogs and bottom sheets |
| `popover-bg` | `#ffffff` | `#36363a` | Menus, popovers, the floating action button |
| `card-bg` | `#ffffff` | `#ffffff/8` | Boxed lists and cards on the window ground |
| `fg` | `#000006/80` | `#ffffff` | Text and plain icons |
| `dim-fg` | `#000006/55` | `#ffffff/55` | Secondary text: previews, dates, captions, placeholders |
| `border` | `#000006/12` | `#ffffff/15` | Hairlines and dividers |
| `hover` | `#000006/6` | `#ffffff/7` | Pointer over a row or flat button |
| `active` | `#000006/13` | `#ffffff/16` | Pressed, or the selected row |
| `button-bg` | `#000006/8` | `#ffffff/10` | The fill of a plain button or chip (`button-hover`, `button-active` for its states) |
| `entry-bg` | `#000006/8` | `#ffffff/10` | Text fields and the search field |
| `scrim` | `#000006/32` | `#000000/50` | The veil behind a dialog or sheet |

Meaning colours:

| Role | Light | Dark | Use |
|---|---|---|---|
| `accent` | `#0461be` | `#81d0ff` | Blue as text or icon: links, crumbs, notebook icons, the current tab |
| `accent-bg` | `#3584e4` | `#3584e4` | Blue as a fill: the primary action, ticked checkboxes, switches that are on |
| `accent-fg` | `#ffffff` | `#ffffff` | Text on an accent fill |
| `accent-soft` | `#3584e4/14` | `#3584e4/26` | A blue wash: tag pills, your own chat bubble, a focused table cell |
| `destructive` | `#c30000` | `#ff938c` | Red as text or icon: Delete Forever, Empty Trash, errors, late dates |
| `destructive-bg` | `#e01b24` | `#c01c28` | Red as a fill: the confirm button of a destructive dialog |
| `success` / `success-bg` | `#007c3d` / `#2ec27e` | `#78e9ab` / `#26a269` | Connected, saved |
| `warning` / `warning-bg` | `#905300` / `#e5a50a` | `#ffc252` / `#cd9309` | Offline, a summary that is out of date |
| `shared` | `#e5a50a` | `#f6d32d` | The shared badge and nothing else |
| `highlight-bg` / `highlight-fg` | `#f9f06b` / `#000006/85` | `#f6d32d` / `#000006/85` | Search matches |
| `toast-bg` / `toast-fg` / `toast-action` | `#28282c/96` / `#ffffff` / `#99c1f1` | the same | Toasts and the reminder card are dark on both themes; the action (Undo) is light blue |

Two rules about pairs. Use the text colour (`accent`, `destructive`) for words and icons on a surface, and the fill colour (`accent-bg`, `destructive-bg`) under white text. Never put `accent` text on an `accent-bg` fill.

Fixed sets, the same in every client:

| Set | Values | Use |
|---|---|---|
| People | blue `#3584e4`, green `#2ec27e`, orange `#e66100`, purple `#9141ac`, red `#e01b24` | Avatars, remote cursors, who-wrote-what bars. The server picks the colour name per person. |
| Tree guides 1–5 | light `#3584e4 #2ec27e #e5a50a #e66100 #9141ac`, dark `#62a0ea #57e389 #f8e45c #ffa348 #c061cb` | The level lines in the notebook tree, one per depth, repeating |
| Code | `code-bg` `#000006/5` / `#ffffff/6`; keyword `#813d9c` / `#dc8add`; string `#1f7a4a` / `#8ff0a4`; number `#c64600` / `#ffa348`; type `#1a5fb4` / `#99c1f1`; name `#865e3c` / `#f8e45c`; comments in `dim-fg` | Code blocks |

### 2.2 Type

The interface is set at 15 px on the web. Sizes step from there:

| Token | Size | Line | Use |
|---|---|---|---|
| `text-xs` | 12 | 16 | Captions, group titles, dates, badges |
| `text-sm` | 13 | 18 | Previews, secondary lines, chips |
| `text-md` | 15 | 22 | Row titles, buttons, fields: the interface's body |
| `text-lg` | 17 | 24 | Screen titles, and the text of a note |
| `text-xl` | 22 | 28 | Empty-state titles, sheet headlines |
| `text-display` | 26 | 32 | The one large title of a full-page state |

Weights: 400 regular, 600 medium (row titles, chips, toasts), 700 bold (buttons, group titles, inline bold), 800 heavy (note titles and second-level headings).

Faces: Adwaita Sans and Adwaita Mono where they exist. No client ships a font file. The web names the Adwaita faces and falls back to the system face. GTK uses the desktop's interface font, and the desktop's document font for the note text. Android uses the system face and system monospace. This is a deliberate platform difference: the steps and weights carry the family resemblance, the face belongs to the device.

### 2.3 Spacing

One scale. Pick the nearest step; do not invent values between them.

| Token | px / dp | Typical use |
|---|---|---|
| `space-2xs` | 2 | Between a title and its subtitle |
| `space-xs` | 4 | Between an icon and its badge, inside dense toolbars |
| `space-sm` | 6 | Gap between an icon and its label in a button; header bar side padding |
| `space-md` | 8 | Gap between chips; inner padding of small controls |
| `space-lg` | 12 | Gap between an icon and row text; row inner padding; page side padding on GTK |
| `space-xl` | 16 | Page side padding on phones; gap between form fields |
| `space-2xl` | 24 | Between groups; sheet side padding; the note's side gutter |
| `space-3xl` | 32 | Around an empty state |

Platforms keep their own rhythm inside native containers (libadwaita's 6/12/18/24, Material's 4/8/16/24). The scale holds both, so custom layouts on any client land on the same steps.

### 2.4 Corners

| Token | px / dp | Use |
|---|---|---|
| `radius-sm` | 7 | Small bits: inline code, key caps, a tick box inside a card |
| `radius` | 9 | Buttons, fields, code blocks |
| `radius-md` | 12 | Popovers, menus, photos, attachment chips, cards in a chat |
| `radius-lg` | 15 | Boxed lists, dialogs, the top corners of a sheet |
| `radius-pill` | 999 | Chips, pills, toasts, the back button, tags |

### 2.5 Sizes

| Token | Web | GTK | Android | Use |
|---|---|---|---|---|
| `icon` | 16 | 16 | 20 | An icon beside text |
| `icon-touch` | 20 | 16 | 24 | An icon in a touch toolbar, tab bar or phone row |
| `touch` | 44 | 34 | 48 | The smallest tappable box |
| `row` | 52 | 50 | 56 | The smallest height of a one-line row |
| `avatar` | 32 | 32 | 32 | A person in a list (28 in a header, 76 on the profile) |
| `fab-size` | 56 | none | 56 | The floating action button |

These differ on purpose: each is the platform's own comfortable size.

### 2.6 Elevation

Four levels. Dark themes lean on a lighter surface more than on the shadow.

| Level | Web shadow | Android | GTK | Use |
|---|---|---|---|---|
| `sm` | `0 1px 3px` at 10% plus a 1 px `border` ring | 0 dp, 1 dp `border` outline | `.card` / `.boxed-list` | Boxed lists and cards |
| `md` | `0 2px 8px` at 12% | 3 dp | popover | Menus, popovers, toasts |
| `lg` | `0 12px 40px` at 22% | 6 dp | dialog | Dialogs and sheets |
| `fab` | `0 4px 14px` at 22% | 6 dp | none | The floating action button |

Android turns Material's tonal elevation off (`surfaceTint` is transparent): a raised surface gets its colour from the role table above, never from a tint of the accent.

### 2.7 Motion

| Token | Value | Use |
|---|---|---|
| `fast` | 150 ms | Colour and state changes, hover, menus, toasts appearing |
| `slide` | 340 ms | Page pushes, sheets and dialogs |
| `ease-out` | `cubic-bezier(0.25, 0.9, 0.3, 1)` | Everything that enters or moves |
| `ease-spring` | `cubic-bezier(0.34, 1.3, 0.64, 1)` | A small overshoot: the floating button's actions fanning out |

When the system asks for reduced motion, both durations are 0. GTK and Android use their toolkits' own transitions for native containers (navigation pushes, bottom sheets, ripples); the tokens apply to anything hand-animated.

## 3. How each platform maps the tokens

### 3.1 Web: CSS variables

Every token is a custom property on `:root` with the same name as in the tables (`--window-bg`, `--text-sm`, `--radius-md`, `--space-lg`, `--fast`). Dark values sit under `@media (prefers-color-scheme: dark)`. Components use `var(--…)` and nothing else. `web/src/app.css` holds them by hand today; the generated `tokens.css` is the same block.

### 3.1a The OLED style (web and GTK)

Everything on this page describes the **GTK** style, the default. Settings › Appearance › Style offers a second one, **OLED**: the look of the other apps of the suite (black ground, surfaces at `#0e0e0e`, hairlines in place of shadows, one accent from eight, gold by default, Inter). Its values are [`tokens-oled.json`](tokens-oled.json), which holds only what differs from `tokens.json` and generates `web/src/tokens-oled.css`, `web/src/lib/accents.ts`, `gtk/src/ui/tokens-oled.css` and `tokens-oled-dark.css`.

| | Web | GTK |
|---|---|---|
| Chosen style | `data-style="oled"` on `<html>` | three style providers, added only while OLED is chosen |
| Theme: System / Light / Dark | `data-theme` on `<html>`; none for System | `AdwStyleManager` color scheme |
| Accent (OLED only) | `data-accent` on `<html>` | `--accent-bg-color` and the rest, from the chosen swatch |
| Shapes and what tokens cannot say | `web/src/oled.css` | `gtk/src/ui/oled.css` |
| Kept in | `localStorage` (`gnotes.style`, `gnotes.theme`, `gnotes.accent`) | `appearance.json` in the app's config folder |

Rules: the same three rows with the same words on both clients (Style: GTK, OLED. Theme: System, Light, Dark. Accent: Gold, Orange, Red, Pink, Purple, Blue, Teal, Green); the Accent row shows only with OLED; every choice applies at once. Structure, words and behavior never depend on the style: only colors, type and shapes do. On the light theme an accent used as text takes its darker `text-light` tone so it reads at 4.5:1 or better; as a fill it keeps its own color with black on it. With GTK chosen and Theme on System, nothing is set and the app is exactly the stock one. Android has no Style row: it follows Material and the system.

### 3.2 GTK: libadwaita variables first, gnotes variables for the rest

libadwaita already carries most roles, with the same values, and keeps them right under high contrast and custom themes. So the GTK client **uses the Adwaita variable wherever one exists** and never restates its value:

| Role | Use on GTK |
|---|---|
| `window-bg`, `view-bg`, `sidebar-bg`, `headerbar-bg`, `dialog-bg`, `popover-bg`, `card-bg` | `var(--window-bg-color)`, `var(--view-bg-color)`, `var(--sidebar-bg-color)`, `var(--headerbar-bg-color)`, `var(--dialog-bg-color)`, `var(--popover-bg-color)`, `var(--card-bg-color)` |
| `fg` | `var(--window-fg-color)` or `currentColor` |
| `dim-fg` | the `.dim-label` class (`--dim-opacity`) |
| `border` | `var(--border-color)` |
| `hover`, `active`, `button-*`, `entry-bg` | the widget's own states: `.flat`, `.suggested-action`, `.destructive-action`, entries |
| `accent`, `accent-bg`, `accent-fg` | `var(--accent-color)`, `var(--accent-bg-color)`, `var(--accent-fg-color)` |
| `destructive`, `success`, `warning` (+ `-bg`) | `var(--destructive-color)`, `var(--error-color)` for late dates, `var(--success-color)`, `var(--warning-color)` and their `-bg-color` forms |
| `scrim` | `var(--shade-color)` |

What libadwaita has no variable for comes from the generated `tokens.css` as `--gnotes-*`: `--gnotes-shared`, `--gnotes-highlight-bg`, `--gnotes-highlight-fg`, `--gnotes-accent-soft`, `--gnotes-guide-1…5`, `--gnotes-code-*`, `--gnotes-user-*`, `--gnotes-space-*`, `--gnotes-radius-*`. Dark values are in `tokens-dark.css`, loaded while `adw::StyleManager::is_dark()` is true (GTK 4.16 has no dark media query). Things CSS cannot reach (TextTag colours and scales in the note view, drawn checkboxes) read the same values from the generated `tokens.rs`.

Type on GTK uses libadwaita's classes: `.caption` for `text-xs` and `text-sm`, body for `text-md`, `.heading` for group titles, `.title-4` for `text-lg`, `.title-2` for `text-xl`, `.title-1` for `text-display`. Corners and spacing in native widgets are libadwaita's own; `--gnotes-radius-*` is for custom drawing.

### 3.3 Android: Material 3 `ColorScheme`, `Typography`, `Shapes`

`GnotesTheme` builds the scheme from the tokens. **Every slot is set**, so nothing falls back to Material's purple baseline:

| Material slot | Token |
|---|---|
| `primary`, `secondary` | `accent-bg` |
| `onPrimary`, `onSecondary`, `onTertiary` | `accent-fg` |
| `primaryContainer`, `tertiaryContainer` | `accent-soft` |
| `onPrimaryContainer`, `tertiary`, `onTertiaryContainer` | `accent` |
| `secondaryContainer` | `button-bg` |
| `onSecondaryContainer`, `onBackground`, `onSurface` | `fg` |
| `background` | `window-bg` |
| `surface`, `surfaceContainerLowest`, `surfaceBright` | `view-bg` |
| `surfaceDim` | `window-bg` |
| `surfaceContainerLow` | `dialog-bg` (bottom sheets) |
| `surfaceContainer` | `headerbar-bg` (top bar, navigation bar and rail) |
| `surfaceContainerHigh`, `surfaceContainerHighest` | `popover-bg` (dialogs, menus) |
| `surfaceVariant` | `entry-bg` |
| `onSurfaceVariant` | `dim-fg` |
| `outline`, `outlineVariant` | `border` |
| `error` | `destructive` |
| `onError` | `view-bg` |
| `errorContainer` | `destructive-bg` |
| `onErrorContainer` | `#ffffff` |
| `inverseSurface` | `toast-bg` |
| `inverseOnSurface` | `toast-fg` |
| `inversePrimary` | `toast-action` (the Undo label on a toast) |
| `scrim` | `scrim` |
| `surfaceTint` | transparent |

Roles Material has no slot for (`shared`, `highlight-*`, `success`, `warning`, `sidebar-bg`, `card-bg`, guides, code, people) stay on `Gnotes.colors`, as today.

Typography:

| Material style | Token | Weight |
|---|---|---|
| `bodySmall`, `labelSmall`, `labelMedium` | `text-xs` 12/16 | 400 (labels 600) |
| `bodyMedium` | `text-sm` 13/18 | 400 |
| `bodyLarge` | `text-md` 15/22 | 400 |
| `titleSmall` | `text-sm` 13/18 | 700 |
| `titleMedium`, `labelLarge` | `text-md` 15/22 | 600 |
| `titleLarge` | `text-lg` 17/24 | 700 |
| `headlineSmall`, `headlineMedium` | `text-xl` 22/28 | 700 |
| `headlineLarge`, `displaySmall` | `text-display` 26/32 | 800 |

Shapes: `extraSmall` 7, `small` 9, `medium` 12, `large` 15, `extraLarge` 15 (sheets), and `CircleShape` for pills.

### 3.4 Where the system may change the accent

Both native platforms let the person pick a system colour. Gnotes follows it for the accent and for nothing else.

| | May follow the system | Must stay gnotes |
|---|---|---|
| **Android, Material You** (off by default, Settings › Appearance) | `accent`, `accent-bg`, `accent-fg`, `accent-soft`: that is `primary`, `onPrimary`, `primaryContainer`, `onPrimaryContainer`, the `secondary` pair and the `tertiary` family | Every surface and container, `fg`, `dim-fg`, `border`, `error` and its family, `shared`, `highlight`, `success`, `warning`, tree guides, code colours, people colours, the toast |
| **GTK, GNOME accent colour** (always follows the desktop) | `--accent-color`, `--accent-bg-color`, `--accent-fg-color` and `--gnotes-accent-soft` derived from them | Everything `--gnotes-*` except `accent-soft`: shared yellow, highlight, guides, code, people |
| **Web** | Nothing. The web has no system accent; it is always gnotes blue. | |

On Android, take the wallpaper scheme's `primary` family only and copy it into the gnotes scheme. Do not start from the wallpaper scheme and patch it: its tinted surfaces, containers and error colours would come along. Because a person may pick a yellow or red accent, never rely on hue alone to tell "shared" or "destructive" from "primary": the shared badge is always the person icon, and a destructive action always says what it removes.

## 4. Icons

One drawing style, two sources.

- **Web and Android** use the gnotes set in `web/src/lib/icons.ts`: a 16-unit grid, 1.5 round strokes, drawn inside 2.5–13.5. Android's `WebIcons.kt` is generated from that file and must not be edited by hand. Android uses Material's own icons for nothing in the content area; the only allowed Material glyph is the back arrow, because the system owns that gesture's look.
- **GTK** uses GNOME's symbolic icons, as the HIG asks. The table fixes which symbolic icon stands for which gnotes icon, so the same idea has the same picture on every screen.

| Idea | gnotes icon (web, Android) | GTK symbolic icon |
|---|---|---|
| Note | `note` | `text-x-generic-symbolic` |
| Notebook | `folder` | `folder-symbolic` (`folder-open-symbolic` when open) |
| New notebook | `newfolder` | `folder-new-symbolic` |
| Notes (the place) | `folder` | none: a heading |
| Tasks, checklist | `checklist` | `checkbox-checked-symbolic` |
| Scribe, and anything AI | `sparkle` | `starred-symbolic` |
| Shared (the place) | `people` | `folder-publicshare-symbolic` |
| Shared (the badge) | `person`, filled | `avatar-default-symbolic` |
| Share (the action) | `share` | `send-to-symbolic` |
| Search | `search` | `system-search-symbolic` |
| Recent | `clock` | `document-open-recent-symbolic` |
| Today, a date | `calendar` | `x-office-calendar-symbolic` |
| Reminder | `bell` | `alarm-symbolic` |
| Tags | `tag` | `tag-symbolic` (when Tags lands on GTK) |
| Pin | `pin` | `view-pin-symbolic` |
| Trash | `trash` | `user-trash-symbolic` |
| Add | `plus` | `list-add-symbolic` |
| More | `more` | `view-more-symbolic` |
| Move | `move` | `folder-symbolic` |
| Rename, edit | `rename` | `document-edit-symbolic` |
| Photo | `camera` | `camera-photo-symbolic` |
| Voice memo | `mic` | `audio-input-microphone-symbolic` |
| File | `file` | `mail-attachment-symbolic` to add, the file's MIME icon in a note |
| History | `clock` | `document-open-recent-symbolic` |
| Tidy Up | `broom` | `edit-clear-all-symbolic` |
| Offline | `offline` | `network-offline-symbolic` |

The shared badge is one filled person at 12–16 px in `shared` yellow, placed after the name. It is the only icon that is ever yellow. The Shared place uses the two-person `people` icon in the normal tab colours.

GNOME has no sparkle icon, so GTK uses the star for Scribe. If the app later ships its own symbolic icons, the sparkle is the first to add.

## 5. Navigation and where things live

### 5.1 The places

These are the places in gnotes. Each has one name and one icon everywhere.

| Place | What it is | Icon |
|---|---|---|
| **Notes** | Your notebooks and loose notes, as a tree | `folder` |
| **Tasks** | Every open checkbox in every note you can see | `checklist` |
| **Scribe** | The chat with your notes. Shown only when the server has it set up | `sparkle` |
| **Search** | Plain word search | `search` |
| **Shared** | What others share with you, and what you share | `people` |
| **Recent** | Every note, newest first, grouped by day | `clock` |
| **Tags** | Every `#tag`, then the notes holding one | `tag` |
| **Today** | Not a place but an action: opens today's note in the daily notebook | `calendar` |
| **Trash** | Deleted notes and notebooks, kept 30 days | `trash` |
| **Settings** | Your account and the server's settings, behind your avatar | your avatar |

### 5.2 The order

Wherever these are listed together, they keep this order:

**Scribe · Search · Tasks · Recent · Tags · Today · Shared**, then the **Notes** tree, then **Trash** last and apart.

### 5.3 The containers, per platform

| | Web, phone | Web, wide | GTK | Android, phone | Android, wide (840 dp and up) |
|---|---|---|---|---|---|
| Top level | Bottom tab bar: Notes, Tasks, **+**, Scribe, Shared | Sidebar, resizable | Sidebar in a split view; collapses under 640 sp | Bottom navigation bar: Notes, Tasks, Scribe, Shared | Navigation rail, list pane, note pane |
| Without Scribe | The Scribe tab becomes **Search** | Sidebar row Search | Sidebar row Search | The Scribe tab becomes **Search** | Same on the rail |
| New note | The blue **+** in the tab bar; hold for Task, Voice Memo, Photo | New Note button in the header | **+** in the sidebar header, Ctrl+N | Blue floating button on Notes; hold for Task, Voice Memo, Photo | Same |
| Today, Recent, Tags, Trash | Rows in Notes: Today first, then at the end Recent, Tags, Trash | Sidebar rows | Sidebar rows | Rows in Notes: Today first, then at the end Recent, Tags, Trash | Same |
| Search | The field at the top of each notes list | The same field | Sidebar row and Ctrl+F: a search page | The search icon in the top bar: a search screen | Same |
| Settings | Avatar at the top right of each tab | Avatar in the sidebar header | Main menu › Preferences, Ctrl+, | Avatar at the top right of each tab | Same |
| A note's actions | Floating **⋮** button at the bottom right | The same | **⋮** in the header bar | **⋮** in the top bar | Same |
| Back | A chevron naming where it goes; the phone's back button and an edge swipe | Only inside a note | Header bar back button | System back; an arrow in the top bar | Same |

Rules that hold on every platform:

- The four tabs (or their sidebar and rail forms) never change order.
- A notebook you do not own belongs to **Shared**, wherever you opened it from.
- Your avatar opens Settings from every top-level place, in the same corner.
- Every notebook level looks and works the same. Depth shows as a path: tappable crumb pills on the web, the header subtitle on GTK and Android, joined with " › " and starting at **Notes** or **Shared**.
- Opening a note from a list pushes it; Back returns to that list.
- The tab bar hides while you type in a note.

## 6. Components and patterns

Each pattern says what it shows and how it behaves. The widget is the platform's own (see the last column of each table, or [What may differ](#what-may-differ-per-platform)).

### 6.1 Note row

What a note row shows, in this order:

1. **Pin** (only if pinned): the `pin` icon in `accent`, before the title.
2. **Title**, one line, `text-md` at weight 700 (`text-lg` on phones). A note with no title reads **New Note**.
3. **Shared badge** (only if shared or not yours): the yellow person, after the title.
4. **When**, then **preview**, on one `text-sm` line in `dim-fg`. With no text beyond the title the preview reads **No additional text**; in Shared it is the owner's name.
5. **Where** (only in Recent, Search and Shared): the notebook path, `text-xs`, with a small `folder` icon.

When: the time of day if the note changed today ("3:05 PM", following the device's 12- or 24-hour setting), **Yesterday**, then "Oct 3", then "Oct 3, 2025" for another year.

Lists that are sorted by time (Recent, a notebook's notes) are grouped under small headers: **Pinned**, **Today**, **Yesterday**, **Previous 7 Days**, **Previous 30 Days**, then "March 2026".

Row actions are the same list in the same order everywhere: **Pin / Unpin · Move to… · Share… · Move to Trash**. A notebook's are **Export · Move to… · Rename… · Share… · Move to Trash**. People who can only view get what they are allowed (Export, or nothing).

| | Web | GTK | Android |
|---|---|---|---|
| Widget | Rows in a boxed list; no leading icon | `AdwActionRow` in a boxed list with the note icon in front, when at the end | List items with a leading note icon, when at the end |
| Opens actions | Long press or right click | Right click or long press | Long press; swipe right to pin, swipe left to trash |
| Selected (wide) | `accent-soft` with a 3 px `accent-bg` bar | The `current` row style | `accent-soft` |

A notebook row shows the `folder` icon in `accent`, the name, the shared badge, the count of things directly inside, and a chevron.

### 6.2 Sidebar and notebook tree

- Fixed rows first (5.2), then the heading **Notes**, the tree, the heading **Shared with You** when there is anything, and **Trash** at the bottom.
- A tree row: guide lines, icon, name, shared badge, count, expander. Indent is 18 px per level. Each level has a thin guide line in the tree-guide colour for that depth.
- Notebooks start folded. Opening a note unfolds the path to it. Folds you flip by hand are remembered on that device.
- The selected row uses `active` with the icon in `accent` and the name at weight 700.
- Counts are the notebooks and notes directly inside. Tasks shows the number of open tasks.
- Drag a note or notebook onto a notebook, or onto **Notes** for the top level. The target shows `accent-soft`. You cannot drop a notebook into itself.
- Phones have no tree. Each notebook is a screen listing its notebooks, then its notes. The Move dialog is the one place a phone shows the tree, indented 18–20 per level.

### 6.3 The note: editor and Markdown

A note is one page of Markdown. **The first line is the title** and is drawn as a first-level heading whether or not it starts with `#`. An empty first line shows the placeholder **Title**.

The page: `view-bg`, text in `text-lg` (17) at line height 1.55, in a column at most 712 px wide with a 24 px gutter (18 on phones). On GTK the face is the desktop's document font.

| Element | How it is drawn |
|---|---|
| Heading 1 | 1.75× the body size, weight 800, line height 1.25 |
| Heading 2 | 1.35×, weight 800, a little space above |
| Heading 3 (and 4–6) | 1.12×, weight 700 |
| Bold, italic, strike | Weight 700, italic, line-through |
| Bullet | A round dot in `dim-fg`; wrapped lines hang under the text. Indent 1.4 em |
| Numbered item | The number in `dim-fg` at weight 700; same hang |
| Checkbox | A **circle**, about 20 px, with a 1.5 px `dim-fg` outline. Ticked: filled `accent-bg` with a white check. The line's text turns `dim-fg` with a line through it |
| Due date `@2026-12-10` | Off the line being edited, a small pill: `button-bg`, `text-xs`, weight 700, a bell if it has a time, a repeat mark if it repeats. Today: `accent` on `accent-soft`. Late: `destructive` on a 16% red wash. Words as in [7.4](#74-dates-and-times) |
| Inline code | Monospace at 0.92×, on `code-bg`, `radius-sm`, a little side padding |
| Code block | A `code-bg` block with `radius` corners, monospace at 0.85×, line height 1.6, 14 px side padding. Long lines scroll sideways inside the block. The language sits at the top right in `text-xs` `dim-fg` and opens a picker ("Plain text", "Rust (guess)", then the list). Syntax colours are the code tokens, comments `dim-fg` italic |
| Quote | A 3 px bar in `border` at the left, 12 px of padding, the text in `dim-fg`. Not italic |
| Rule `---` | A 1 px `border` line across the column |
| Table | A grid with a 1 px `border` outline and rules, `radius-md` corners, `text-md`. Header row on `hover` at weight 700. Cells padded 8 × 12. Scrolls sideways inside itself. The focused cell has a 2 px `accent-bg` ring. Actions: **Add Row, Add Column, Delete Row, Delete Column, Edit as Text** |
| Kanban board | Columns on `hover` with `radius-lg`, a title and a count; cards on `card-bg` with `radius` and a round checkbox. Actions: **Add Card, Add Column, Edit as Text** |
| Web link, `[[Note link]]` | `accent`, no underline. A link to a note that does not exist: `dim-fg` with a dotted underline |
| `#tag` | `accent` on an `accent-soft` pill; opens the tag's page |
| Photo | Full column width up to a sensible height, `radius-md`, a 1 px `border` ring. Tapping opens it full screen. Actions: **Get Text, Download, Remove from Note** |
| Voice memo | A card with a round `accent-bg` play button, the name, a progress line and the time. Actions: **Transcribe, Download, Remove from Note** |
| File | A chip: `card-bg`, 1 px `border`, `radius-md`, a type icon, the name in `text-sm`, the size in `text-xs` `dim-fg`. Opens or downloads the file |
| Someone else typing | A 2 px caret in their colour with their name on a small tag; their selection at 25% of their colour |

**Marks.** Markdown marks (`#`, `**`, `>`, `- [ ]`, backticks, link brackets) are hidden except on the line the cursor is on, where they show in `dim-fg`. This is live preview, and it is the target for every client. Android cannot do it yet: it opens a note as a rendered page and switches to a plain editor with dimmed marks when you tap. That is a temporary platform difference; both of its modes must still follow the table above.

**Format bar.** The same tools in the same order: Undo, Redo · **Title, Heading, Subheading, Body** · Bold, Italic, Strikethrough, Code · Checklist, Bulleted List, Numbered List · Due Date · Quote · Table, Kanban Board · Photo, File, Voice Memo. A client may drop tools that do not fit (a phone hides Undo and Redo first) but never reorders them or renames them. Paragraph styles are always called Title, Heading, Subheading and Body, never H1 or H2.

**Slash menu** (`/` at the start of a line), where the client has one: Title, Heading, Subheading, Body, Checklist, Bulleted List, Numbered List, Quote · Code Block, Table, Kanban Board, Emoji, Photo, File, Voice Memo · AI Prompt, Tidy Up.

**A note's actions**, in this order, in whatever container the platform uses: Photo, Voice Memo, File · Summary, Edit with AI, Tidy Up · Hide from Tasks / Show in Tasks, Clear Done · History, Pin / Unpin, Move to…, Move to Trash. **Share** is its own button in the header for the owner.

**Above the text**: the notebook chip (a pill with the `folder` icon in `accent`, the path, a chevron) and, for typed notes, the type chip and property grid: a two-column grid, label in `text-sm` `dim-fg` with a kind icon, value beside it, closed by a 1 px rule. A choice value is a pill in one of three styles: plain (`button-bg`), accent (`accent-soft`), strong (`fg` fill with `view-bg` text).

#### Properties of a typed note

The property grid takes no room above the title unless you ask for it.

- **Wide** (the note pane is at least **1040 px / 1040 sp**, the text's 700 column plus the panel): the type and its properties move to a **340 px panel** beside the note. The text column keeps its normal width. Web measures the pane; GTK uses a breakpoint on the note view; Android uses the same width in dp.
- **Narrower**: the type chip and one collapsed line above the title, **the first three values that are set** as small chips on `button-bg` (for example Book · Done · ★★★★★ · Alexandre Dumas), then a chevron. Tapping it opens the full grid inline below the line. Open or collapsed is remembered **per device, not per note**, and starts **collapsed**. When the chips don't fit beside the type chip they move to a line of their own, whole; only on that line does a long value shorten with an ellipsis.
- **No type**: only the small **No type** chip above the title, at every width. No grid, no summary, no panel (unless notes link here by property, in which case the wide panel lists them).

**The panel** is its own surface, the same one as the notebook tree, so the note sits between two matching sides:

- **Surface**: `sidebar-bg`, a 1 px `border` divider on the note's side, `space-lg` above, `space-xl` at the sides, its own scrolling.
- **Header**: the type's icon and name in bold, with a chevron. It is the type chip's home on wide panes: pressing it opens the type picker, and no type chip shows above the title. Someone who can only read sees the icon and name, with no chevron.
- **Grid**: two columns, never name over value. Names take a **104 px** column (`text-sm`, `dim-fg`, kind icon first); values fill the rest. Every value starts on the same line down the panel: text, a date and "Empty" start `space-md` in, and a pill's or a star's edge sits there too.
- **Empty**: the word **Empty** in `dim-fg` at regular weight, never bold. A text value shows no field until you point at it or type in it.
- **Rating**: five stars, outline while unset. The "Not rated yet" hint shows only in the inline grid, where there is room beside the stars.
- **Add property**: `text-sm`, semibold, `dim-fg`, its plus lined up with the kind icons.
- **Linked by Property**: last in the panel, under a 1 px `border` rule with `space-xl` either side of it; with no grid above, it starts the panel with no rule. Its rows line up with the names.

### 6.4 Today

Today is an action, not a screen. It opens the note for the day, titled with the long date, in the **daily notebook** (a notebook called Daily unless Settings names another), and makes the note if there is none. Its failure toast is "Couldn't open today's note". Android's launcher shortcut and widget do the same thing.

### 6.5 Tasks

- Header: **Tasks**, a line of counts ("5 open · 1 overdue · 2 reminders today"), and **New Task**.
- A search field: "Search tasks".
- Scope chips when tasks come from more than one place: one per top notebook A–Z, then **Shared**, **Notes**, **All**. The pick is remembered per device. The active chip is `accent-bg` with `accent-fg`.
- Groups, in order: **Up Next** (reminders due within the hour, and ones from the last day still open), then one section per notebook path, then **Notes**, then **Shared with You**. Inside a group: soonest due first, undated last. **Show N Done / Hide Done** at the end.
- A task row: a round checkbox (the same circle as in a note), the task text, then on a second `text-xs` line the note's title (and "› column" for a board card, "· Every week" for a repeat). The due label sits at the right.
- Ticking shows the toast "Checked off" with **Undo**. A repeating task moves on instead and says "Next: Thu 7:00 PM".
- **New Task** asks "What needs doing?", then **Due** (No Date, Today, Tomorrow, Weekend, Next Week, Pick a Date…), **Remind Me** (No Time, In 10 Minutes, In 30 Minutes, In 1 Hour, At a Time…) and **Repeat** (Never, Every Day, Every Weekday, Every Week, Every Month). It says the task goes to your **Inbox** note. Buttons: Cancel, Add. The date and time pickers are the platform's own.

### 6.6 Search

- Placeholder: "Search all notes" at the top level, "Search in {notebook}" inside one, "Search shared" in Shared.
- Results are normal note rows with a where line. The preview becomes a snippet of up to two lines with the matched words on `highlight-bg`.
- Matching notebooks come before notes.
- With Scribe set up, a row **Ask Scribe** carries the query into a chat.
- Where the server can search by meaning, a two-way switch: **Words** / **Words and Meaning**.

### 6.7 Scribe

- Your question: a right-aligned bubble on `accent-soft` in `fg` at weight 600, with one small corner at the bottom right.
- The answer: plain text on the page, no bubble, with small numbered citation chips (`accent` on `accent-soft`).
- Under the answer, the notes it cited as a boxed list: number, title, a two-line snippet, where.
- A change Scribe made is a card on `view-bg` with a 1 px `border`: an icon for the kind of change, the note's title, what it wrote, and **Undo**. Never tinted yellow or blue.
- Status while working: "Thinking…", "Reading 3 notes…".
- The line under every answer: "Written by AI from your notes. It can get things wrong."
- Composer placeholder: "Ask or tell Scribe…", then "Ask a follow-up…". The send button is round and `accent-bg`.
- **New Chat** appears in the header once a chat exists.

### 6.8 Dialogs, sheets and menus

- One title, at most one sentence of body, and buttons named for what they do ("Rename", "Empty Trash"), never "OK" or "Yes".
- Cancel is always called **Cancel** and comes first; the action comes last. The platform decides left and right.
- The suggested action uses `accent-bg`. A destructive one uses `destructive-bg` and repeats the title's verb.
- **Only permanent loss asks first**: Delete Forever, Empty Trash, revoking a key, disabling a person, deleting a type. Moving to the trash never asks; it shows a toast with **Undo**.
- Menu items that open something needing more input end in "…" (Move to…, Rename…, Share…). Items that act at once do not (Pin, Export, Move to Trash).
- A destructive menu item is last and in `destructive`.

| | Web | GTK | Android |
|---|---|---|---|
| Confirmation | Dialog; a bottom sheet on phones | `AdwAlertDialog` | `AlertDialog` |
| A form or picker (Move, Share, History, New Task) | Dialog; a bottom sheet on phones | `AdwDialog` | Modal bottom sheet |
| Menu | Popover; an action sheet on phones | `GtkPopoverMenu` | Dropdown menu; a bottom sheet for row actions |
| Corners | `radius-lg`; 18 px top corners on a sheet | libadwaita's | `large` shape; `extraLarge` top corners on a sheet |
| Surface | `dialog-bg`, `shadow-lg`, `scrim` behind | libadwaita's | `dialog-bg`, `scrim` behind |

### 6.9 Toasts

- One at a time; a new one replaces the old.
- A short past-tense sentence with no full stop: "Note moved to trash".
- At most one action, usually **Undo**, sometimes **Show** or **Open**.
- About 3 seconds; 5 with an action.
- Bottom centre, above the tab bar and any floating button.
- Dark on both themes (`toast-bg`), a pill on the web. GTK uses `AdwToast`, Android a snackbar.

### 6.10 Empty, loading and error states

**Empty.** An icon in a soft round badge, a title in `text-lg` at weight 800, one sentence in `dim-fg`, and the action that fixes it when there is one. Copy is in [7.5](#75-empty-states).

**Loading.** A small spinner, with a word after a moment if it takes long ("Opening…"). Lists that are already on screen refresh in place without a spinner. Work in progress names itself: "Summarizing…", "Tidying up…", "Transcribing…".

**Errors.** Say what happened in plain words, then what to do if there is something to do. Start with "Couldn't" for a failed action ("Couldn't reach the server"). No codes unless nothing else is known. A failed action is a toast; a screen that cannot load is an empty-state page with **Try Again**.

**Offline.** One quiet line: "Offline · changes sync when you reconnect" (above the tab bar on a phone, at the foot of the sidebar on wide windows, a banner on GTK). Things that cannot be done offline say so when tried: "Tasks can't be added offline yet".

### 6.11 Settings

One scrolling page of titled groups, in the same order on every client. A list that can grow opens as a page of its own behind a row with a chevron. A row: a title in `text-md`, an optional `text-sm` `dim-fg` line under it, and one control at the end.

At the top on web and Android: your name and "@username · Admin".

| Group | Rows |
|---|---|
| **Server** | Account · Address (Android) · Name · Password · Other devices (Sign out others) · This device (Sign out) |
| **Notes** | Daily notebook · Scribe access: Read only, Add, Full · Import notes · Note types › (web and GTK) |
| **Sharing** | API keys › · People › (admins) · AI services › (admins) · Invites › (when any) |
| **Notifications** (web and Android) | Reminders on this device |
| **Appearance** | Style (web and GTK) · Theme · Accent |
| **About** | Keyboard shortcuts (web) · Source · Licenses › |
| **Update** | Version, then whether a newer one is out |

- **Update is always last** and is the only place that shows the version. The web client shows the version alone, since the server updates it. GTK looks for a newer release at most every 6 hours, puts a dot on the main menu, and **Get** opens its page. Android downloads, checks and installs it.
- **An AI service is tested before it is saved.** Connect asks the service first; what it answers wrong is shown and nothing is stored.
- **A page has three states besides its rows**: loading, empty ("No keys yet"), and could not load, which says why and offers **Try again**.
- **Groups are lifted.** GTK style: the boxed list. OLED and Android: `card-bg`, radius 14, a hairline around the group and between its rows. Rows that open something have a chevron and show hover and press. A button has a fill or an outline, never bare text.

## 7. Words

### 7.1 Voice

Plain, short, friendly, second person. Say what a thing does, not how it is built. No exclamation marks. No "please", "sorry" or "successfully". American spelling (color, summarize). Use the typographic forms: "…" as one character, curly quotes around names (“Groceries”), " › " between the parts of a path, " · " between facts on one line.

### 7.2 Capitals

The words are the same on every platform. The capitals follow the platform:

- **Web and GTK: Title Case** for anything that names a place or an action: buttons, menu items, tabs, tooltips, dialog and group titles, empty-state titles ("Move to Trash", "New Notebook", "Trash Is Empty"). Small words (a, the, to, with, from, in) stay lower case unless first.
- **Settings: sentence case on every client**, for its groups, rows and buttons. Dialogs opened from it keep the platform's capitals.
- **Android: sentence case** for the same strings, as Material asks ("Move to trash", "New notebook", "Trash is empty").
- **Everywhere: sentence case** for descriptions, placeholders, toasts, errors and status lines.
- Names of gnotes things keep their capital on every platform: Gnotes, Scribe, Inbox, Daily, and the styles Title, Heading, Subheading, Body.

The glossary gives the Title Case form. Android lowers every word but the first and the names above.

### 7.3 Glossary

| Say | Not | Meaning |
|---|---|---|
| **note** | page, document, file | One Markdown page |
| **notebook** | folder, directory, collection | Holds notes and other notebooks. "Folder" may appear in code and icon names, never on screen |
| **Notes** | Home, All Notes, Library | The place that holds your notebooks and notes; the top of every path |
| **New Note** | Untitled, (no title) | What a note with no title is called, and the action that makes one |
| **Title, Heading, Subheading, Body** | H1, H2, H3, Paragraph | The paragraph styles |
| **Checklist** | Todo list, task list | Lines with checkboxes inside a note |
| **task** | todo, to-do | A checkbox line, seen from Tasks |
| **Tasks** | To-dos, Reminders | The place that lists them |
| **Up Next** | Soon, Upcoming reminders | The first group in Tasks |
| **reminder** | alarm, alert | A task with a time |
| **Inbox** | | The note new tasks go to |
| **Scribe** | Ask, Assistant, AI chat, Chat | The chat with your notes. "Ask" is only a verb: "Ask Scribe" |
| **AI** | | Only for the tools and their settings: Edit with AI, AI Prompt, AI Summaries, AI Services. The model is "the AI"; the feature you talk to is Scribe |
| **Summary** | Summarize (as a menu item), TL;DR | The made summary and the action that shows it |
| **Tidy Up** | Clean Up, Format, Tidy up (web, GTK) | Restructure without removing anything |
| **Edit with AI** | Rewrite, AI Edit | Change the note as you ask |
| **AI Prompt** | Write with AI | The block that writes at one spot |
| **Search** | Find | Word search. "Find by meaning" is called **Words and Meaning** |
| **Shared** | Sharing, Shares | The place |
| **Shared with You / Shared by You** | Shared with Me / by Me | Its two sections |
| **Share…** | Sharing, Collaborate | The action |
| **Can View / Can Edit / Owner** | Viewer, Editor, Read-only | Roles. A note you may only read is marked **View Only** |
| **Stop Sharing** | Unshare, Remove access | Taking a person off |
| **Recent** | History, Latest, All | Every note, newest first |
| **History** | Versions, Revisions | A note's earlier versions |
| **Restore This Version** | Revert, Roll back | |
| **Linked From** | Backlinks | Notes that link to this one |
| **Today** | Daily, Journal | The action that opens the day's note |
| **daily notebook** | Today notebook, journal | The notebook Today uses. Its default name is **Daily** |
| **Pin / Unpin / Pinned** | Favorite, Star | |
| **Move to…** | Move, Relocate | |
| **Rename…** | Edit name | |
| **Export** | Download, Save as | A notebook as a zip |
| **Import Notes** | Upload | |
| **Trash** | Bin, Deleted, Recycle | The place |
| **Move to Trash** | Delete, Remove (for notes and notebooks) | Can be undone for 30 days |
| **Restore** | Put back, Undelete | Out of the trash |
| **Delete Forever** | Delete, Erase, Purge | Cannot be undone |
| **Empty Trash** | Clear trash, Empty | |
| **Delete** | | Only for things that are gone at once: a table row, a card, a note type |
| **Remove** | | Only for taking something off without destroying it elsewhere: Remove from Note, Remove Admin, a reminder's time |
| **Revoke** | Delete key | For API keys |
| **Photo** | Image, Picture | |
| **Voice Memo** | Recording, Audio note | The thing. **Record Voice Memo** is the action; a single file in a note may be called "recording" in a sentence |
| **File** | Attachment, Document | Anything else attached |
| **Get Text** | OCR, Scan | Read the text in a photo |
| **Transcribe** | Speech to text | Write out a voice memo |
| **Sign In / Sign Out** | Log In, Log Out, Login | Also "signed out", "sign in again" |
| **Sign Out Others** | Log Out Others | |
| **Create Account** | Sign Up, Register | |
| **Settings** | Account (as the page name), Options | GTK calls its dialog **Preferences**, as GNOME does. **Server** is the first group, **Update** the last |
| **Name / Username** | Your Name, Display name, Login | |
| **API Key** | Token, Key (alone) | |
| **Read Only / Add Only / Read and Write** | | API key levels. Scribe's levels are **Read Only / Add / Full** |
| **Invite Someone New** | Add user | |
| **Unused Invites** | Pending invites | |
| **Speech-to-Text, Text from Photos, AI Summaries, Semantic Search** | Voice memo transcripts, Reading photos, Summaries and Scribe, Search by meaning | The four AI services |
| **Service URL / Model / API Key** | Address, Endpoint, Key | Their fields |
| **Note Type** | Template, Kind | Gives a note properties. A note with none has **No Type** |
| **property** | field, attribute, metadata | One named value on a typed note |
| **Text, Number, Date, Choice, Rating** | String, Select, Stars | Property kinds |
| **Offline** | Disconnected, No connection | |

### 7.4 Dates and times

| Where | Form |
|---|---|
| A note's when | "3:05 PM" today · "Yesterday" · "Oct 3" · "Oct 3, 2025" |
| A task's due label | "Today" · "Tomorrow" · "Yesterday" · "3 days late" · "Thu" within a week · "Oct 20" beyond. A time follows: "Tomorrow 8:00 AM" |
| Up Next | "In 12 min" · "Now" · "5 min ago" · "2 hr ago" |
| Repeats | "Every day" · "Every weekday" · "Every week" · "Every month" |
| History and Trash | "just now" · "5 min ago" · "2 hours ago" · "3 days ago" · "Oct 3". Trash: "Deleted Oct 3 · 12 days left" (the last day: "last day") |

The clock is 12- or 24-hour as the device is set.

### 7.5 Empty states

| Where | Icon | Title | Text |
|---|---|---|---|
| No note open (wide) | `note` | No Note Selected | Pick a note from the list, or start a new one. |
| Notes, nothing yet | `note` | No Notes Yet | Nothing here yet. |
| An empty notebook | `folder` | Empty Notebook | Nothing here yet. |
| Recent | `clock` | No Notes Yet | Notes you write or open show up here, newest first. |
| Shared | `people` | Nothing Shared Yet | Notes and notebooks you share, and ones people share with you, show up here. |
| Tasks | `checklist` | Nothing to Do | Checkboxes in your notes show up here. Type “- [ ]” in a note, or add one with +. |
| Tasks, no match | `search` | No Results | No open task has “{query}”. |
| Search, before typing | `search` | Search Your Notes | Find notes by any word in them. |
| Search, no match | `search` | No Results | Nothing matches “{query}”. |
| Tags | `tag` | No Tags Yet | Write #something in a note and it shows up here with its notes. |
| A tag with no notes | `tag` | No Notes | No note you can see holds #{tag}. |
| Trash | `trash` | Trash Is Empty | Deleted notes and notebooks stay here for 30 days. |
| Scribe | `sparkle` | Scribe | One sentence saying what it may do at your level, then example questions. |
| Scribe not set up | `sparkle` | Scribe Isn't Set Up | An admin can turn on Semantic Search and AI Summaries in Settings. |
| History | `clock` | (none) | No versions yet. The history starts with the next edit. |
| A note you lost | `people` | No Longer Shared | You no longer have access to this note. |
| A note that is gone | `trash` | Note Not Found | This note doesn't exist or was moved to the trash. |

### 7.6 Toasts and confirmations

| Event | Words | Action |
|---|---|---|
| Note to trash | Note moved to trash | Undo |
| Notebook to trash | “{name}” moved to trash | Undo |
| Moved | Moved to {notebook} | Undo |
| Restored | “{name}” restored | Show |
| Deleted for good | “{name}” deleted forever | |
| Trash emptied | Trash emptied | |
| Task ticked | Checked off | Undo |
| Repeating task ticked | Next: {when} | |
| Task added | Added to Inbox | Show |
| Done tasks cleared | Cleared {n} done | Undo |
| Version restored | Version restored | |
| Tidy Up or Edit with AI applied | Note tidied up · Note edited | Undo |
| Nothing to tidy | This note is already tidy | |
| Photo or memo removed | Photo removed · Voice memo removed | Undo |
| Import done | Imported {n} notes | Show |
| Settings saved | Saved · Name saved · Key copied · Invite link copied | |
| Server unreachable | Couldn't reach the server | |

| Confirmation | Title | Text | Button |
|---|---|---|---|
| Delete one thing | Delete “{name}” Forever? | It can't be restored. | Delete Forever |
| Empty the trash | Empty Trash? | All {n} items in the trash will be deleted forever. This can't be undone. | Empty Trash |
| Revoke a key | Revoke “{name}”? | Anything using this key stops working right away. | Revoke |
| Disable a person | Disable {name}? | They'll be signed out everywhere and can't sign in until you enable the account again. | Disable |
| Delete a type | Delete {name}? | {n} notes use {name}. They keep their values, shown under Other. | Delete Type |

## 8. The parity rule

### 8.1 How a feature lands

1. **Spec first.** A feature that people see starts as a short spec in `docs/specs/` with: its name (added to the glossary here), where it lives (5.2), what it shows, its strings, and any new token. If it needs a new pattern, the pattern is added to this page in the same change.
2. **Web first.** The web app builds it and becomes the reference: screenshots, the exact strings, the behaviour.
3. **Then GTK and Android, within one release of each.** They take the names, order, strings and behaviour from the web and the widgets from their platform.
4. **The parity table is the ledger.** One row per feature in `docs/design/PARITY.md` (web, Linux GTK and Android columns; Android-only notes stay in `android/docs/PARITY.md`): done, partial with what is missing, or not planned with the reason. A feature is not finished until its row is filled in for all three.
5. **A gap is written down, never silent.** If a client cannot have a feature yet, its row says why and that client does not show a dead control for it.
6. **Changing shared things changes all three.** A renamed thing, a reordered menu, a changed string or token is one change across `web/`, `gtk/` and `android/`, or one change plus tracked issues for the other two. Tokens change only in `tokens.json`.
7. **Review asks four questions**: Is every value a token? Is every word in the glossary, with the right capitals for this platform? Is it where 5.2 says? Is the parity row updated?

### 8.2 What must be the same

- Names, the wording of every string (capitals aside), and the order of places, menu items and settings groups.
- What a row shows and in what order; the date and time forms.
- How a note looks inside: headings, lists, checkboxes, code, quotes, tables, links, tags, attachments.
- Colour meanings: blue for primary and here, yellow for shared only, red for loss and lateness.
- The icon for each idea (section 4).
- Behaviour: what asks before acting and what offers Undo; what Today does; how Tasks groups and sorts; what Scribe may do at each level.

### What may differ per platform

- **Widgets and containers**: header bars, tab bars, rails, sidebars, dialogs versus sheets, popovers versus dropdowns, switches, date and time pickers, toasts versus snackbars, the back affordance.
- **Capitals** (7.2) and the one platform word: GTK's **Preferences**.
- **Fonts**, touch sizes and row heights (2.2, 2.5), and each toolkit's own spacing inside native widgets.
- **The accent**, where the system offers one (3.4).
- **Gestures and input**: swipes and long press on touch, right click, drag and drop, keyboard shortcuts and hover on desktop.
- **The new-note button**: the tab bar's + on the web, the floating button on Android, the header's + on GTK.
- **Things only one platform has**: the Android widget, launcher shortcuts, sharing into the app and the updater; GTK's notes kept on this computer, keyboard shortcut window and desktop notifications; the web's install prompt and push notifications.
- **Until the engine allows it**: Android's read-then-edit note view and its lack of live cursors and offline editing.

Anything not on this list is expected to match. To add to the list, change this page in the same commit and say why.

## 9. Adopting the tokens

`scripts/gen-tokens.py` reads `docs/design/tokens.json` and writes one file set per platform. It needs only Python 3.

| Command | What it does |
|---|---|
| `scripts/gen-tokens.py` | Writes previews under `docs/design/generated/`, mirroring the real paths |
| `scripts/gen-tokens.py --apply` | Writes to the real paths below |
| `scripts/gen-tokens.py --check` | Fails if the files on disk are out of date (add `--apply` to check the real paths). For CI |
| `scripts/gen-tokens.py --drift` | Compares `tokens.json` with the hand-written `web/src/app.css` and fails on a mismatch. Use it until the web adopts the generated file |

Nothing imports the generated files yet. Target paths and the steps for each builder:

| Client | Generated file | To adopt |
|---|---|---|
| Web | `web/src/tokens.css` | Run with `--apply`. In `web/src/main.ts` import `./tokens.css` before `./app.css`. Delete the `:root` block, its dark block and the reduced-motion `:root` block from `app.css`, keeping `--safe-top`. Replace literal toast colours in `lib/Overlays.svelte` with `--toast-*`, and the people colours in `app.css` with `--user-*`. Move the editor's heading sizes to `--md-*`. |
| GTK | `gtk/src/ui/tokens.css`, `tokens-dark.css`, `tokens.rs` | In `ui/mod.rs` load `tokens.css` before `style.css`, and load `tokens-dark.css` in a second provider while `StyleManager::is_dark()` (connect to `notify::dark`). Add `mod tokens;`. In `style.css` replace `#e5a50a` with `var(--gnotes-shared)` and the peer colours with `var(--gnotes-user-*)`. In `styling.rs` and `noteview.rs` take heading scales, weights and the checkbox size from `tokens.rs`. In `code.rs` build the syntect theme from `CODE_*`. |
| Android | `android/app/src/main/java/com/erisdor/gnotes/ui/Tokens.kt` | Run with `--apply`. In `Theme.kt` build `GnotesColors`, the `ColorScheme` (every slot, table 3.3), `Typography` and `Shapes` from `GnotesTokens`. Take the Markdown sizes in `MarkdownStyle.kt` and `MarkdownView.kt` from `GnotesTokens.Markdown`. |

After adopting, add `scripts/gen-tokens.py --apply --check` to each client's CI so a hand edit to a generated file, or a token change that was not regenerated, fails the build.
