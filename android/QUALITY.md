# Android quality pass (December 2026)

What was wrong with v0.6.0 on a phone, most visible first, and what was done about it. Everything marked fixed was looked
at on an emulator in light and dark, on a phone and at tablet size, against the demo server and a mock AI. The look and the
words follow `docs/design/DESIGN-SYSTEM.md`; colours, type and spacing come from `ui/Tokens.kt` (generated) through
`ui/Theme.kt` and nowhere else.

## Fixed

1. **Settings did not open.** The route was missing, so the tab bar hid and nothing replaced it. Settings is now a real
   screen: boxed groups in the same order and words as the web and Linux apps (Account, Notes, Scribe, Today, Reminders,
   Appearance, Devices, API keys, People, Unused invites, AI services), a version line at the end.
2. **Notes showed raw Markdown.** A note now opens in a reading view (headings, lists, round tick boxes, quotes, code
   cards, tables, links, tags, due dates as small labels) drawn from the design tokens. Tapping text or the pencil opens
   the editor with the cursor where you tapped; Done or Back returns to the reading view. Tick boxes work in both.
3. **Navigation felt wrong.** Each tab keeps its own back stack and scroll position, Back walks up before it leaves, a tab
   tapped twice goes to its top, screens move with Material's shared-axis and fade-through motion, and the system bars
   take the colour of the bar next to them.
4. **Dialogs and sheets jumped.** Every sheet opens at full height in one move (`GSheet`); the updater and AI-service
   dialogs keep one size with progress shown in place; AI sheets reserve their height while they work.
5. **Material purple leaked** into the time picker, the tablet rail and the snackbar. Every Material 3 colour slot is now
   set from the tokens. Material You is off by default and changes only the blue.
6. **Yellow was used for things that are not shared** (the widget's Today button, Scribe's action cards). Yellow now marks
   shared items only.
7. **Tasks was a flat list by date.** It is now the same board as the web and Linux apps: Up next, a section per
   notebook, scope chips (remembered), search, Show done, an Undo toast after a tick. The new-task sheet has Due,
   Remind me and Repeat choices that wrap instead of scrolling off screen.
8. **No Search tab without Scribe.** The third tab is Scribe when the server has it and Search when it does not; the last
   answer is remembered so the tab does not flip at start.
9. **Trash asked first, with out-of-date text.** Moving to trash never asks; a toast offers Undo. Deleting forever and
   emptying the trash still ask, in the glossary's words.
10. **Words drifted from the other apps.** Labels, empty states, toasts and confirmations use the glossary in sentence
    case ("Move to trash", "New note", "Nothing shared yet", "View only"). The note menu has the shared order, with icons,
    and gained Pin and Move to. The format bar says Title, Heading, Subheading, Body.
11. **Every sign-in left another "Gnotes Android" API key on the server.** Signing out now revokes the device's key (best
    effort when offline), and Settings marks that key "This device".
12. **Sign-in stretched across a tablet.** The form keeps a phone's width.
13. **A note's view model leaked and kept polling** after the note closed. Each open note owns its store and is cleared
    when it leaves the stack.

## Still rough

- (Unchanged in 0.8.0, not looked at.) The toast sits over the floating + button for its few seconds instead of pushing it up.
- A due label in the reading view is a square-cornered box; the web's is a pill (Compose cannot round a text span).
- The note menu has no "Hide from Tasks" or "Clear done"; holding + shows no menu; Kanban notes are not drawn as boards;
  there is no offline line under the header.
- List previews now drop Markdown marks; written dates in them are still shown as written.
- The editor still uses the value-based text field with a visual transformation, which the current Compose release marks
  deprecated (about 25 warnings). Moving to the state-based field is its own piece of work; long notes scroll and type
  smoothly on the emulator as they are.

## 0.8.0 notes (typed notes)

- Properties: not yet checked against a real long-press or screen reader; the rating stars announce as a group with
  "n of 5". Phone and tablet, light and dark were looked at on the emulator for the Book note, type picker, select
  editor and wide panel.
- Link properties pick from the notes already loaded in the app; a very large tree is searched client-side.
