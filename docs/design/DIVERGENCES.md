# Where the three gnotes apps differ today

An audit of the web app (`web/`), the Linux app (`gtk/`) and the Android app (`android/`) against [DESIGN-SYSTEM.md](DESIGN-SYSTEM.md), made 2026-12-09.

**How it was made.** By reading the code on `main` plus the two open branches where the newest UI lives (`android-parity` for Android, `props-spec` for typed notes), and from three existing screenshots of the web and GTK settings. No app was run for this audit, so anything about how a screen feels in motion is unchecked. File references are to the branch named; line numbers move, so most are given by file and symbol.

**How to read it.** Each row says what differs, what to do, and who does it. **Align** means bring the named client to the spec. **Keep** means the difference is the platform's own way and stays. Priority: **P1** is visible in the first minute or breaks a colour meaning; **P2** is noticed in a week of use; **P3** is polish.

## Summary

| # | Area | Verdict | Priority | Work lands in |
|---|---|---|---|---|
| 1 | A note looks different inside each app | Align | P1 | Android, GTK, a little web |
| 2 | Colours leak or mean the wrong thing | Align | P1 | Android, GTK |
| 3 | Tasks is a different screen on Android | Align | P1 | Android |
| 4 | The same thing has different names | Align | P1 | All three |
| 5 | Places are missing or sit elsewhere | Align | P1 | GTK, Android |
| 6 | Trash asks on Android, offers Undo elsewhere | Align | P2 | Android |
| 7 | Note rows show different things | Align the content, keep the widgets | P2 | GTK, Android |
| 8 | Note and row actions differ in list and order | Align | P2 | GTK, Android |
| 9 | Scribe looks different | Align | P2 | Android, GTK |
| 10 | Toasts | Align words, keep widgets | P2 | All three |
| 11 | Empty states | Align words | P2 | Android |
| 12 | Settings layout and row names | Align order and names, keep containers | P2 | All three |
| 13 | Typed notes | Align | P2 | GTK, web, Android |
| 14 | Literal values instead of tokens | Align | P3 | All three |
| 15 | Search is in the list on web, a screen elsewhere | Keep, align the words | P3 | GTK, Android |
| 16 | New-note button | Keep, add the hold menu | P3 | Android |
| 17 | Motion | Align | P3 | Android |
| 18 | Icons | Mostly keep | P3 | Android |

## 1. A note looks different inside each app (P1, align)

The note is the product. It should be the same page everywhere and it is not.

| Element | Web | GTK | Android | Do |
|---|---|---|---|---|
| Checkbox | Circle, fills blue | Circle, fills blue | Reading view: a 21 dp **rounded square**. Tasks: the Material square checkbox | Android draws the circle in both places |
| Heading sizes | 1.75 / 1.35 / 1.12 × body, weights 800 / 800 / 700 | 1.75 / 1.4 / 1.18, weights 800 / 700 / 700 | Editor: fixed 22 / 19 / 17 sp | GTK and Android take the scale and weights from the tokens |
| Body text | 17 px, line height 1.55 | Document font, column 720 | 16 sp / 25 sp | Android to 17 sp and 1.55; GTK column to 712 |
| Quote | 3 px neutral bar, dim text, upright | Bar at 25% of the text colour, dim | **Blue** bar at 55%, **italic** | Android: neutral bar, upright. Blue is not for decoration |
| Code colours | The six code tokens | **syntect themes** (base16-ocean.dark, InspiredGitHub), unrelated to the palette | Card on the entry colour with a border | GTK builds its syntect theme from the code tokens; Android uses `code-bg` with no border |
| Code block corner | 9 | 10 | 10 | All `radius` (9) |
| Inline code | 0.92×, no background | Tag with background | Background | Web adds the `code-bg` chip |
| Rule `---` | Not drawn | Not drawn | Drawn | Web and GTK draw a 1 px line |
| Kanban board | Drawn, editable | Drawn | Drawn and editable; cards move through a long-press "Move to" menu, no drag; no "Edit as Markdown" button | Touch: a menu is the reliable way to move a card |
| List markers | Dim | Dim | **Blue, bold** | Android: dim |
| How you edit | Live preview, marks hidden off the cursor line | Live preview | Reading view, then tap for a plain editor | Keep for now (needs a Kotlin editor engine); both modes must follow the table |
| Format bar | Title / Heading / Subheading / Body, then the rest | Paragraph style menu, same names | **H1, H2**, then the rest; no Table, no attachments | Android renames to Title and Heading, adds Subheading, keeps the order |

References: `web/src/Editor.svelte` (Markdown CSS, about lines 1720–2215); `gtk/src/ui/styling.rs`, `gtk/src/ui/noteview.rs`, `gtk/src/ui/code.rs`; `android/.../ui/MarkdownStyle.kt`, `MarkdownView.kt`, `MarkdownDoc.kt` (`android-parity`, the last two uncommitted there when read).

## 2. Colours leak or mean the wrong thing (P1, align)

| What | Where | Do |
|---|---|---|
| Only 16 Material slots are set. The rest fall back to Material's **purple** baseline: the time picker, navigation rail labels, the snackbar | `android/.../ui/Theme.kt` | Set every slot from table 3.3 of the spec |
| "Match your wallpaper" takes the **whole** wallpaper scheme and only puts back the background, although its comment says it replaces only the blue | `Theme.kt`, the dynamic colour branch | Start from the gnotes scheme and copy in only the primary family (spec 3.4) |
| Yellow is used for things that are not shared: Scribe's change cards (yellow at 20%), the widget's **Today** button (`#E5A50A`) | Android Scribe screen; the Glance widget | Cards go neutral; the Today button goes blue |
| The widget has its own hard-coded colours | Android widget | Read `GnotesTokens` |
| The shared badge is a literal `#e5a50a` with no dark value (dark should be `#f6d32d`) | `gtk/src/ui/style.css` | `var(--gnotes-shared)` |
| People colours and tree guide colours are literals | `gtk/src/ui/style.css`, `gtk/src/ui/note.rs` (about lines 53–58) | `--gnotes-user-*`, `--gnotes-guide-*` |
| Scribe's question bubble is solid blue with white text on Android, soft blue with normal text on the web | Android Scribe screen | `accent-soft` with `fg` |

## 3. Tasks is a different screen on Android (P1, align)

| | Web and GTK | Android | Do |
|---|---|---|---|
| Groups | **Up Next**, then one section per notebook, then Notes, Shared with You | **Overdue / Today / Upcoming / No date** | Android adopts the notebook grouping with Up Next. Lateness already shows on each row's due label |
| Scope chips | One per top notebook, Shared, Notes, All | None | Add |
| Counts line | "5 open · 1 overdue · 2 reminders today" | None | Add |
| Done tasks | "Show N Done" | Not shown | Add |
| Hide a note from Tasks | Yes | No | Add to the note menu |
| Ticking | Toast "Checked off" + Undo | Snackbar "**Done**" + Undo | "Checked off" |
| New Task | Web: chips for Due, Remind Me, Repeat. GTK: three combo rows | Platform pickers | Keep the widgets; same three questions, same option names, in that order |

## 4. The same thing has different names (P1, align)

| Idea | Web | GTK | Android | The spec says |
|---|---|---|---|---|
| Entering and leaving | Log In / Log Out; prose "signed out" | Login page **Sign In**, menu **Log Out** | Sign in / Sign out | **Sign In / Sign Out** everywhere |
| Other sessions | Log Out Others | Log Out Others | Sign out other devices | Sign Out Others |
| Capitals | Title Case, with slips ("Invite someone new", "New note") | Title Case | Sentence case, with slips ("Move to Trash" beside "Move to trash") | Title Case on web and GTK, sentence case on Android, no slips (spec 7.2). **Keep** the platform difference |
| The settings page | "Settings" on desktop, "Account" on phone | Preferences | Settings | Settings; GTK keeps Preferences |
| Your name | Name | Your Name | Name | Name |
| Where Today writes | Daily notebook | Daily notebook | Today notebook | Daily Notebook |
| Shared's first section | Shared with Me | Shared with You | (section titles differ) | Shared with You / Shared by You |
| The AI services | Speech-to-Text, Text from Photos, AI Summaries, Semantic Search | Same | Voice memo transcripts, Reading photos, Summaries and Scribe, Search by meaning | The web names |
| Scribe's permission | (group "Scribe") | What Scribe may do | Scribe may | What Scribe May Do |
| Invites | Unused Invites | (under People) | Pending invites | Unused Invites |
| Attach a file | File | Add File… | Attach file… | File (in the note's actions) |
| AI writing at a spot | AI Prompt | Write with AI Here… | Write with AI… | AI Prompt |
| Search placeholder | Search all notes | Search notes | Search notes | "Search all notes" at the top, "Search in {notebook}" inside one |
| Scribe placeholder | Ask or tell Scribe… | Ask Scribe… | Ask Scribe | Ask or tell Scribe… |
| Meaning search switch | — | — | Words / Words + meaning | Words / Words and Meaning |

The web is not the winner on every row: "Log In" changes to "Sign In" there, and "Shared with Me" to "Shared with You". The full list is the glossary in the spec (7.3).

## 5. Places are missing or sit elsewhere (P1, align)

| What | State | Do |
|---|---|---|
| **Tags** | Web and Android have it. GTK has no Tags page | Add to GTK, in the sidebar between Recent and Today |
| **History** | Web and Android. Not on GTK | Add to GTK's note menu |
| **Pin** | Web and Android. Not on GTK | Add to GTK: row menu, note menu, the Pinned group |
| Sidebar order | Web: Scribe, Search, Tasks, Recent, Tags, Today, Shared. GTK: the same without Tags | Already matches once Tags lands |
| Android's fourth tab without Scribe | The Scribe tab just disappears, leaving three | Show **Search** in its place, as the web does |
| Avatar | Web: on every tab. Android: a menu on Notes, but on Tasks it jumps straight to Settings; absent on others | One avatar, same corner, same menu on every top-level screen |
| Offline | Web: footer line. GTK: banner. Android: **nothing** | Android shows the offline line |
| Shared icon | Web `people`; GTK `folder-publicshare-symbolic`; Android `people` | Keep (closest stock GNOME icon) |
| Notebook path | Web: tappable crumb pills. GTK and Android: subtitle text | Keep |
| Tablet layout | Android: rail + list + note at 840 dp. Web: sidebar + list + note at 700 px. GTK: split view at 640 sp | Keep |

## 6. Trash asks on Android, offers Undo elsewhere (P2, align)

Web and GTK move a note to the trash at once and show a toast with **Undo**. Android first shows a dialog, "Move to trash?", whose body still says "You can restore it from the trash on the web for 30 days", which stopped being true when Android got its own Trash. Remove the dialog and use the snackbar with Undo. The spec's rule: only permanent loss asks first.

Android's dialogs also put the confirm button before Cancel in code; Material lays that out correctly, so **keep**, but the button must be named for the action, not "OK".

## 7. Note rows show different things (P2)

| | Web | GTK | Android | Do |
|---|---|---|---|---|
| Leading icon | None | Note icon | Note icon | **Keep** |
| Where the time sits | Start of the second line | End of the row | End of the row | **Keep** |
| Title weight | 700 | The stock row title | 600 | Android to 700; GTK keeps the stock `AdwActionRow` title |
| No-title name | New Note | New Note | "Untitled" in most places, "New note" in one | "New Note" (Android: "New note") |
| No-text preview | No additional text | (empty) | (empty) | "No additional text" |
| Time format | "3:05 PM", Yesterday, "Oct 3" | "Just now", "5 min ago", then the same | As web | GTK drops the relative forms in rows |
| Day groups in Recent | Pinned, Today, Yesterday, Previous 7 Days… | **None** | Present | Add to GTK |
| Swipe | None | None | Right to pin, left to trash | **Keep** (touch only) |
| Notebook row count | Shown | Shown | Shown | — |

## 8. Note and row actions differ in list and order (P2, align)

The note's menu, as built today:

- **Web** (floating button): Photo, Voice Memo, File, Summary, Edit with AI, Tidy Up, Hide from Tasks, Clear Done, History, Pin, Move to…, Move to Trash.
- **GTK** (header menu): Summary, Edit with AI…, Tidy Up, Write with AI Here…, Add Photo…, Add File…, Record Voice Memo, Hide from Tasks, Clear Done, Move to…, Move to Trash.
- **Android** (dropdown): Summary, Tidy up, Edit with AI…, Write with AI…, Add photo…, Attach file…, Record voice memo…, Linked from…, History…, Share…, Move to trash.

Three orders, three sets of labels. Use the web's order and words on all three (spec 6.3). Android lacks Pin, Move to…, Hide from Tasks and Clear Done in this menu; GTK lacks History and Pin; the web lacks Linked From in the menu (it shows it under the note; **keep**, and the other two may keep a menu entry until they draw it under the note too). Where the container sits (floating button, header, top bar) is the platform's choice: **keep**.

Row menus already match on web and Android (Pin, Move to…, Share…, Move to Trash). GTK's lacks Pin.

## 9. Scribe looks different (P2, align)

Bubble and change-card colours are covered in section 2. Also: the placeholder differs on all three (section 4), and Android titles an untitled cited note "Untitled" where the others say "New Note". The disclaimer line under answers should be the same sentence everywhere: "Written by AI from your notes. It can get things wrong."

## 10. Toasts (P2)

| | Web | GTK | Android |
|---|---|---|---|
| Look | A dark pill, colours hard-coded in `web/src/lib/Overlays.svelte` | Stock `AdwToast` | Snackbar on an unset `inverseSurface` |
| Note to trash | Note moved to trash | Moved to the trash | Moved to trash |
| Task ticked | Checked off | Checked off | Done |

**Keep** the widgets. **Align** the words to the table in spec 7.6, move the web's literals to the new `toast-*` tokens, and set Android's inverse slots from the same tokens.

## 11. Empty states (P2, align the words)

Web and GTK use the same Title Case titles and nearly the same sentences. Android wrote its own: "No matches" for "No Results", "Deleted notes and notebooks **wait** here for 30 days." for "stay here". Android should take the strings from spec 7.5 (in sentence case) and use the same icon-in-a-badge layout.

## 12. Settings layout and row names (P2)

- **Web**: one centred column, avatar on top, groups Account, Notes, Scribe, Today, Reminders, Devices, API Keys, People, AI Services, Unused Invites.
- **GTK**: a Preferences dialog with pages Account / People / AI Services (and Note Types on `props-spec`); Import Notes lives in the main menu as well.
- **Android**: one flat list: Account, API keys, Pending invites, Import, "AI services (admin)", "People (admin)". It has a "Colours" row the others have no need for.

**Keep** the containers. **Align** the group order and names to spec 6.11: Android moves Import under **Notes**, renames "Colours" to **Appearance › Use wallpaper colors**, drops "(admin)" from titles (non-admins simply do not see those groups), and puts its groups in the web's order. GTK's pages keep the same group order within and across pages.

## 13. Typed notes (P2, align)

Typed notes are being built on `props-spec` now, which makes this the cheapest moment to align.

- **GTK** adds the classes `type-chip`, `props-grid`, `prop-row`, `status-pill`, `pill-accent`, `pill-strong`, `pill-plain`, and `gtk/src/ui/style.css` has **no rules for any of them**, so they render unstyled.
- **Web** `PropGrid`, `TypePicker` and `TypeEditor` use 12, 13 and 15 px literals instead of the type tokens, and the strong pill is a literal `rgb(0 0 6 / 80%)` that will not turn in dark mode.
- **Android** has no typed notes at all; its parity table says so.

The three pill styles are defined in spec 6.3: plain (`button-bg`), accent (`accent-soft`), strong (`fg` fill, `view-bg` text).

## 14. Literal values instead of tokens (P3, align)

- Web: `--text-secondary` is used in `web/src/NoteList.svelte` (about line 798) but is not defined anywhere, so that text falls back to its inherited colour. Use `--dim-fg`.
- Web: 18 px sheet corners, toast colours, `#99c1f1`.
- Web spacing uses 10 and 14 px often (37 and 31 times). The scale has 8, 12 and 16. Do not chase these one by one; fix them when a component is next touched.
- GTK: margins are mostly 12, 24, 18 and 6, close to the scale. 18 becomes 16.
- Android: dp values 8, 12, 24, 16, 4 already fit the scale.

`scripts/gen-tokens.py --drift` reports no mismatch between `tokens.json` and the web's hand-written tokens today.

## 15. Search (P3, keep)

On the web, search is the field at the top of each list. GTK and Android open a search page. Each is the platform's habit, so **keep**; align the placeholder and the empty-state words (section 4, spec 6.6). Android's "Words + meaning" becomes "Words and meaning"; the web and GTK gain the same switch when they offer the choice.

## 16. New-note button (P3, keep)

The web has a blue **+** in the middle of the tab bar and a neutral floating button for the open note's actions. Android has a blue floating button for a new note and a top-bar menu for the note's actions. GTK has a **+** in the header. All are native: **keep**. One gap: holding the web's + offers Task, Voice Memo and Photo; Android's button should do the same. Android also hides the button on Shared; so does the web's meaning (you cannot make a note at the top of Shared), so that matches.

## 17. Motion (P3, align)

The web has two durations (150 ms, 340 ms) and two curves, and turns them off for reduced motion. Android defines none and uses Compose defaults. Use `GnotesTokens.Motion` for screen pushes and sheets. GTK uses libadwaita's own: **keep**.

## 18. Icons (P3)

Android uses Material's stock icons for back, add, more, close and play beside the gnotes set. System affordances (back, more, close) may stay Material: **keep**. Content icons (add, play) should come from the gnotes set. GTK's star for Scribe stays until the app ships its own sparkle.

## Not checked

- Nothing here was compared on a running app. The rows about colour fallbacks on Android (purple in the time picker and rail) come from which slots the theme leaves unset, not from a screenshot.
- GTK and Android in dark mode, and all three at large font sizes.
- Whether the web already draws `---` or inline code backgrounds in a newer branch than `main` and `props-spec`.
- The Android reading view files were uncommitted work on `android-parity` when read and may have changed since.

## Status: web and GTK aligned (props-spec, 2026-12-10)

Done for **web and GTK**; Android is the Android agent's and is untouched here.

| Row | Done |
|---|---|
| 1 Note | Both draw Markdown from the tokens: heading sizes and weights (`--md-*` / `tokens.rs`), line height 1.55, column 712, round 20 px checkboxes, a drawn `---` rule (dashes return while the cursor is on the line), inline code on the `code-bg` chip, GTK's syntax colours built from the six code tokens. Still **keep**: GTK's `line-height` is set by CSS on the note view only. |
| 2 Colours | GTK shared badge is `var(--gnotes-shared)` (dark `#f6d32d`), peer colours are `--gnotes-user-*`. Web toasts use `--toast-*` and people colours `--user-*`. GTK's tree guide colours are not drawn from tokens yet (the sidebar draws none). |
| 4 Names | Web: Sign In / Sign Out / Sign Out Others, Shared with You / Shared by You, Invite Someone New, Daily Notebook, New Note, New Notebook, Settings as the page title. GTK: Sign Out, Sign Out Others, Name, Daily Notebook, What Scribe May Do, Ask or tell Scribe…, Search all notes. |
| 5 Places | GTK has Tags (sidebar, between Recent and Today, with a page per tag), History (note menu: versions, preview, Restore This Version) and Pin / Unpin (note menu and row menu, a pin mark on rows, the Pinned group). Hidden on notes kept on this computer, which have no server. |
| 6 Trash | Web and GTK say "Note moved to trash" and "“{name}” moved to trash". |
| 7 Rows | GTK's Recent has the Pinned / Today / Yesterday / Previous 7 Days / Previous 30 Days / month groups, and its rows drop the "5 min ago" forms. |
| 8 Actions | GTK's note menu follows the web's order and words: Photo, Voice Memo, File · Summary, Edit with AI, Tidy Up, AI Prompt · Hide from Tasks, Clear Done · History, Pin, Move to…, Move to Trash. |
| 11 Empty states | GTK's empty-state texts end in a full stop, as spec 7.5. |
| 13 Typed notes | Done in the previous phase (type chip, grid, pills on tokens). |
| 14 Literals | Web: `app.css` no longer holds the token blocks (`tokens.css` is imported first); `--text-secondary` is `--dim-fg`. GTK loads `tokens.css` and `tokens-dark.css`. |

## Saved views: Table/Board switch (keep)

The web puts the Table/Board switch in the top bar; GTK puts it beside the count in the page body, because a header bar holding the switch, New and the menu cut the view's name to "Boo…" at phone width. The design system leaves where a container sits to the platform ("Where the container sits (floating button, header, top bar) is the platform's choice: **keep**"), so the two stay different. The board hint also differs by width on both clients: the drag sentence on a wide pane, "Use ⋮ › Move to to change a book's status." above the board on a narrow one.

## Android redesign (2026-12-10, branch android-redesign)

Android-only decisions that deliberately differ from the generated tokens; the shared tokens are untouched.

- **Two themes, dark only.** Settings has one choice, Theme: Adwaita or OLED, default Adwaita. Light theme, wallpaper colours and the avatar are gone. Layout is identical in both.
- **Adwaita** is the existing dark token set (libadwaita 1.6+ dark surfaces: window #222226, view #1d1d20, cards and header bar #2e2e32) with the accent text/icon colour #78aeed (libadwaita blue 2 on dark). Accent fill is #3584e4 (blue 3) with white on it (about 3.8:1, large and bold text only). Values are in `Theme.kt`, checked in `ThemeContrastTest`.
- **OLED** is pure black with neutral dark greys (cards #141414, borders #262626, text #F2F2F2) in `Theme.kt`; it is not in `tokens.json` because only Android has it.
- **Editor.** One rich WYSIWYG mode over the unchanged Markdown string (`RichText`, `RichStyle`); tables are view-only there and shown as a text grid. "Edit as Markdown" (menu) and "Open notes in Markdown" (setting) switch to the raw view.
- **Search** is one box: words and meaning run together and are merged on the client, exact titles first.
