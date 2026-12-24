// End-to-end checks of the GTK client against a real server: the app runs headless (Sway) and is
// driven by a script (GNOTES_DRIVE, gtk/src/ui/drive.rs), while this side changes things on the
// server as other people would and checks what landed. Prints `ok - …` per check and ends with
// `all checks passed`.
//
// Usage: cargo build -p gnotes-server -p gnotes-gtk && node gtk/scripts/e2e.mjs
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { sleep, startDemo } from "./demo.mjs";

const demo = await startDemo();
const { ann, sam, ids } = demo;
const dir = mkdtempSync(join(tmpdir(), "gnotes-e2e-"));
const f = (name) => join(dir, name);
const dump = (name) => JSON.parse(readFileSync(f(name), "utf8"));

let failed = false;
function check(name, ok, detail) {
  if (ok) console.log(`ok - ${name}`);
  else {
    failed = true;
    console.log(`not ok - ${name}${detail === undefined ? "" : `\n  ${JSON.stringify(detail)}`}`);
  }
}

async function waitFile(name, ms = 30_000) {
  for (let t = 0; t < ms; t += 50) {
    if (existsSync(f(name))) return true;
    await sleep(50);
  }
  throw new Error(`the app never signalled ${name}`);
}
const signal = (name) => writeFileSync(f(name), "");

// Preferences > Appearance: Style, Theme and Accent, each applied at once and kept on this computer.
{
  const saved = join(demo.data, "gtk/.config/appearance.json");
  const step = (n) => ["sleep 700", `dump ${f(`look-${n}.json`)}`];
  const run = demo.runApp({
    // No theme forced from outside: Theme is what is being tested.
    style: "",
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open settings",
        ...step(0),
        `signal ${f("look-fresh")}`,
        `wait-file ${f("look-go")}`,
        "set-combo Theme|Light",
        ...step("1a"),
        "set-combo Theme|Dark",
        ...step(1),
        "set-combo Style|OLED",
        ...step(2),
        "pick-accent Blue",
        ...step(3),
        "set-combo Theme|Light",
        ...step(4),
        "set-combo Style|GTK",
        ...step(5),
        "pick-accent Green",
        "set-combo Style|OLED",
        "set-combo Theme|Dark",
        "sleep 300",
        "quit",
      ].join("\n"),
    },
  });
  await waitFile("look-fresh");
  const untouched = !existsSync(saved);
  signal("look-go");
  const { code, stderr } = await run;
  const look = (n) => (existsSync(f(`look-${n}.json`)) ? dump(`look-${n}.json`).appearance : {});
  const [fresh, gtkDark, oled, blue, oledLight, gtkLight] = [0, 1, 2, 3, 4, 5].map(look);
  check("a first start is the GTK style, following the system, with no Accent row", code === 0 && fresh.style === "gtk" && fresh.theme === "system" && fresh.accent_row === false && untouched, { code, stderr, fresh, untouched });
  // Whatever the desktop prefers, one of Light and Dark is a change.
  const gtkLightFirst = look("1a");
  check(
    "Theme goes light and dark at once in the GTK style",
    gtkLightFirst.dark === false && gtkLightFirst.theme === "light" && gtkLightFirst.text_color !== "#ffffff" && gtkDark.dark === true && gtkDark.style === "gtk" && gtkDark.text_color === "#ffffff" && gtkDark.accent_row === false,
    { gtkLightFirst, gtkDark },
  );
  check("Style switches to OLED at once: the suite's text and gold, and the Accent row", oled.style === "oled" && oled.text_color === "#f2f2f2" && oled.accent_color === "#e9b949" && oled.accent_row === true, oled);
  check("a swatch changes the accent at once", blue.accent === "blue" && blue.accent_color === "#5b9bf5", blue);
  check("OLED has a light theme, with the accent's darker tone for text", oledLight.dark === false && oledLight.text_color === "#161616" && oledLight.accent_color === "#1a68cc", oledLight);
  check(
    "back to GTK: Adwaita's own colors, no Accent row",
    gtkLight.style === "gtk" && gtkLight.accent_row === false && gtkLight.text_color === gtkLightFirst.text_color && gtkLight.accent_color === gtkLightFirst.accent_color && gtkLight.accent_color !== "#1a68cc",
    { gtkLight, gtkLightFirst },
  );
  const file = existsSync(saved) ? JSON.parse(readFileSync(saved, "utf8")) : {};
  // Green was not showing in the GTK style, so it could not be picked: blue holds.
  check("the choices are saved on this computer", file.style === "oled" && file.theme === "dark" && file.accent === "blue", file);
  const again = await demo.runApp({ fresh: false, style: "", env: { GNOTES_DRIVE: ["wait-tree", ...step(6), "quit"].join("\n") } });
  const kept = look(6);
  check("the look is there at the next start", again.code === 0 && kept.style === "oled" && kept.dark === true && kept.text_color === "#f2f2f2" && kept.accent_color === "#5b9bf5", { code: again.code, kept });
  if (process.env.GNOTES_E2E_ONLY === "appearance") {
    console.log(failed ? "some checks failed" : "all checks passed");
    process.exit(failed ? 1 : 0);
  }
}

/** Polls the server until `ok` holds for a note's text. */
async function serverText(id, ok, ms = 5000) {
  let text;
  for (let t = 0; t < ms; t += 200) {
    text = await demo.read(ann, id);
    if (ok(text)) return text;
    await sleep(200);
  }
  return text;
}

// A note Sam lets Ann read but not change.
const readOnly = await sam.note();
await demo.write(sam, readOnly, "# Read only\n\nLook, don't touch.");
await sam.call("POST", "/shares", { resource_type: "note", resource_id: readOnly, username: "ann", role: "viewer" });
await sleep(300);

const samHere = await demo.stay(sam, ids.groceries, "Spinach");

const script = `
wait-tree
wait-row Home
dump ${f("tree.json")}
open note:Groceries
wait-loaded
wait-text Spinach
wait-hidden **Saturday**
cursor 2
wait-shown **Saturday**
signal ${f("preview")}
wait-peer Sam
dump ${f("open.json")}
cursor 0
dump ${f("title-line.json")}
cursor 2
sleep 100
type \\n- [ ] Coffee\\nTea
signal ${f("typed")}
wait-file ${f("remote")}
wait-text Bananas
wait-writer Bananas|Sam
signal ${f("blamed")}
sleep 1200
undo
signal ${f("undone")}
wait-file ${f("undo-checked")}
tick 1
signal ${f("ticked")}
wait-file ${f("garden")}
wait-row Garden
open note:Read only
wait-loaded
dump ${f("viewer.json")}
open search:butter
wait-list Groceries
open recent
wait-list Snippets
new-note
type Fresh idea
type \\n- one\\ntwo
backspace 4
dump ${f("bs-item.json")}
backspace 1
dump ${f("bs-join.json")}
backspace 5
dump ${f("bs-back.json")}
signal ${f("fresh")}
wait-file ${f("fresh-checked")}
type \\n[[Groceries|the list]]
follow 0
wait-text Spinach
dump ${f("followed.json")}
new-note
open note:Groceries
wait-loaded
signal ${f("blank")}
wait-file ${f("server-down")}
wait-status offline
type \\nWritten offline
dump ${f("offline.json")}
new-note
type Made offline
dump ${f("offline-new.json")}
open note:Groceries
wait-text Written offline
signal ${f("offline-typed")}
wait-status online
wait-file ${f("synced")}
quit
`;

const run = demo.runApp({ env: { GNOTES_DRIVE: script }, timeout: 120_000 });

try {
  await waitFile("preview");
  check("live preview hides marks, and shows them on the line being edited", true);
  await waitFile("typed");
  let d = dump("tree.json");
  check("signs in from a saved session and lists the tree", ["Home", "Personal", "Snippets", "Family"].every((r) => d.sidebar.includes(r)), d.sidebar);
  d = dump("open.json");
  check("opens a note with its text", d.text.startsWith("# Groceries") && d.title === "Groceries", d);
  check("shows who else has the note open", d.peers.includes("Sam"), d.peers);
  check("the open note is highlighted in the sidebar", d.sidebar.includes("> Groceries"), d.sidebar);
  check("the format bar names the cursor's paragraph style", d.paragraph_style === "Body" && dump("title-line.json").paragraph_style === "Title", [d.paragraph_style, dump("title-line.json").paragraph_style]);

  let text = await serverText(ids.groceries, (t) => t.includes("Tea"));
  let ann_ = samHere.peers().find((p) => p.name === "Ann");
  for (let t = 0; t < 3000 && ann_?.at == null; t += 100) {
    await sleep(100);
    ann_ = samHere.peers().find((p) => p.name === "Ann");
  }
  check("others see your cursor where you're typing", ann_?.at === samHere.text().length && /^user-/.test(ann_?.color), { ann_, len: samHere.text().length });
  check("typing reaches the server", text.includes("- [ ] Coffee"), text);
  check("Enter in a checklist starts the next item", text.endsWith("- [ ] Coffee\n- [ ] Tea"), text.slice(-40));

  // Sam types right at Ann's caret: it stays before his text, as in the PWA, instead of riding along in front of it.
  const end = samHere.text().length;
  samHere.insert(" now", end);
  await sleep(600);
  ann_ = samHere.peers().find((p) => p.name === "Ann");
  check("someone typing at your caret doesn't push it along", ann_?.at === end, { at: ann_?.at, end });
  samHere.delete(end, 4);
  await serverText(ids.groceries, (t) => !t.includes(" now"));

  samHere.insert("\n- [ ] Bananas", samHere.text().indexOf("- [ ] Lemons") + "- [ ] Lemons".length);
  signal("remote");
  await waitFile("blamed");
  check("someone else's edit shows up live", true);
  check("a line someone else wrote is marked as theirs", true);
  await waitFile("undone");
  text = await serverText(ids.groceries, (t) => !t.includes("Coffee"));
  check("undo takes back your own typing", !text.includes("Coffee") && !text.includes("Tea"), text.slice(-60));
  check("undo leaves others' edits alone", text.includes("- [ ] Bananas"), text);
  signal("undo-checked");

  await waitFile("ticked");
  text = await serverText(ids.groceries, (t) => t.includes("- [x] Spinach"));
  check("clicking a checkbox ticks it", text.includes("- [x] Spinach"), text);

  await ann.notebook("Garden");
  signal("garden");
  await waitFile("fresh");
  check("a notebook made elsewhere appears without a restart", true);
  check("Backspace at the start of a list item removes its bullet", dump("bs-item.json").text === "Fresh idea\n- one\n", dump("bs-item.json").text);
  check("the next Backspace joins the line above", dump("bs-join.json").text === "Fresh idea\n- one", dump("bs-join.json").text);
  check("Backspace takes a list item back to nothing, a visible piece at a time", dump("bs-back.json").text === "Fresh idea", dump("bs-back.json").text);
  d = dump("viewer.json");
  check("a note shared to view is read-only", d.editable === false && /read this note/.test(d.banner ?? ""), d);
  check("search lists notes by a word in them", true);
  check("Recent lists notes", true);

  let tree;
  for (let t = 0; t < 5000 && !tree?.notes.some((n) => n.title === "Fresh idea"); t += 200) {
    tree = await ann.tree();
    await sleep(200);
  }
  const fresh = tree.notes.find((n) => n.title === "Fresh idea");
  check("New Note makes a note you can type in", !!fresh, tree.notes.map((n) => n.title));
  signal("fresh-checked");
  await waitFile("followed.json");
  d = dump("followed.json");
  check("a [[Title|alias]] link opens the note it names", d.title === "Groceries", d);

  await waitFile("blank");
  await sleep(800);
  const blanks = (await ann.tree()).notes.filter((n) => !n.title);
  check("a new note left blank is discarded", blanks.length === 0, blanks);

  await demo.stopServer();
  signal("server-down");
  await waitFile("offline-typed");
  d = dump("offline.json");
  check("typing offline keeps the note to push later", d.status === "offline" && d.dirty.includes(ids.groceries) && d.text.endsWith("Written offline"), d);
  check("a banner says the app is offline", d.offline_banner === true && dump("open.json").offline_banner === false, d.offline_banner);
  const made = dump("offline-new.json");
  check("a note made offline is queued", made.queued.includes(made.note), made);
  await demo.startServer();
  text = await serverText(ids.groceries, (t) => t.includes("Written offline"), 15_000);
  check("edits made offline land after reconnecting", text.includes("Written offline"), text.slice(-60));
  let titles = [];
  for (let t = 0; t < 10_000 && !titles.includes("Made offline"); t += 300) {
    titles = (await ann.tree()).notes.map((n) => n.title);
    await sleep(300);
  }
  check("a note made offline is created on reconnect with its text", titles.includes("Made offline"), titles);
  signal("synced");
} catch (e) {
  failed = true;
  console.log(`not ok - ${e.message}`);
}

let { code, stderr } = await run;
check("the app ran and quit cleanly", code === 0, { code, stderr });

// Notebooks, moving, the trash and sharing, as the sidebar's menus and the Share dialog do them.
const treeRun = demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "make-notebook Recipes",
      "wait-row Recipes",
      "rename-notebook Recipes|Cookbook",
      "wait-row Cookbook",
      "move-note Snippets|Cookbook",
      "open notebook:Cookbook",
      "wait-row Snippets",
      "trash-note Pantry",
      `signal ${f("trashed")}`,
      `wait-file ${f("trash-checked")}`,
      "restore Pantry",
      "sleep 800",
      "share-note Snippets|sam|viewer",
      "drag-note Plumber|Personal",
      "sleep 800",
      `dump ${f("tree2.json")}`,
      "quit",
    ].join("\n"),
  },
});
await waitFile("trashed").catch(() => {});
let t2 = await ann.tree();
for (let t = 0; t < 5000 && t2.notes.some((n) => n.title === "Pantry"); t += 200) {
  await sleep(200);
  t2 = await ann.tree();
}
check("Move to Trash takes a note out of the tree", !t2.notes.some((n) => n.title === "Pantry"), t2.notes.map((n) => n.title));
signal("trash-checked");
({ code, stderr } = await treeRun);
check("the tree's actions ran", code === 0, { code, stderr });
t2 = await ann.tree();
const cookbook = t2.notebooks.find((n) => n.name === "Cookbook");
check("New Notebook and Rename work", !!cookbook && !t2.notebooks.some((n) => n.name === "Recipes"), t2.notebooks.map((n) => n.name));
check("Move to puts a note in another notebook", t2.notes.find((n) => n.title === "Snippets")?.notebook_id === cookbook?.id);
check("Restore brings a note back from the trash", t2.notes.some((n) => n.title === "Pantry"));
check("dragging a note onto a notebook moves it", t2.notes.find((n) => n.title === "Plumber")?.notebook_id === t2.notebooks.find((n) => n.name === "Personal")?.id);
const samTree = await sam.tree();
check("Share gives someone else the note", samTree.notes.some((n) => n.title === "Snippets" && n.role === "viewer"), samTree.notes.map((n) => [n.title, n.role]));

// Photos and recordings.
({ code, stderr } = await demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "open note:Plumber",
      "wait-loaded",
      "wait-media 1",
      `dump ${f("memo.json")}`,
      "open note:Snippets",
      "wait-loaded",
      `add-file ${join(demo.root, "web/public/icon-192.png")}`,
      "wait-media 1",
      `dump ${f("photo.json")}`,
      "quit",
    ].join("\n"),
  },
}));
check("photos and recordings ran", code === 0, { code, stderr });
check("a recording shows a play button", existsSync(f("memo.json")) && dump("memo.json").media[0] === "▶  Play Recording".trim(), existsSync(f("memo.json")) && dump("memo.json").media);
const snippetsText = await serverText(ids.snippets, (t) => t.includes("att:"));
check("Add Photo uploads it and links it in the note", /!\[icon-192\]\(att:[0-9a-f-]+\)/.test(snippetsText), snippetsText.slice(-80));
check("the photo shows in the note", existsSync(f("photo.json")) && dump("photo.json").media.includes("photo"), existsSync(f("photo.json")) && dump("photo.json").media);

// The "/" menu and emoji.
({ code, stderr } = await demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "open note:Snippets",
      "wait-loaded",
      "type \\n/che",
      "wait-menu",
      "pick Checklist",
      "type Buy coffee",
      "type \\nLunch was :taco:",
      "sleep 200",
      "type \\n:smil",
      "wait-menu",
      "pick :smile:",
      "code-lang 0|python",
      "move-line 4|2",
      "type \\n/table",
      "wait-menu",
      "pick Table",
      "sleep 600",
      "quit",
    ].join("\n"),
  },
}));
check("the slash menu and emoji ran", code === 0, { code, stderr });
const slashed = await demo.read(ann, ids.snippets);
check("the / menu sets a line's style", slashed.includes("- [ ] Buy coffee"), slashed.slice(-200));
check("typing :taco: makes the emoji", slashed.includes("Lunch was 🌮"));
check("the emoji list puts in the one picked", slashed.includes("😄"));
check("a code block's language can be picked", slashed.includes("```python\nkubectl"), slashed);
check("dragging a block's grip moves it, whole", slashed.startsWith("# Snippets\n\n```python\nkubectl get pods -A\nflux reconcile kustomization apps\n```\nHandy commands"), slashed.slice(0, 120));
check("the / menu adds a table", slashed.includes("| Column 1 | Column 2 | Column 3 |"));

// Tasks: every checkbox from every note, ticked from the list, opened at its line; Hide from Tasks,
// Clear Done and a ticked item sinking, in the note; New Task adds to the Inbox.
const day = (n) => {
  const d = new Date(Date.now() + n * 864e5);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
};
const chores = await ann.note(ids.home);
await demo.write(ann, chores, `# Chores\n- [ ] Mow the lawn @${day(0)}\n- [ ] Fix the gate\n- [ ] Rake leaves`);
await sleep(500);
({ code, stderr } = await demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "open tasks",
      "wait-list Mow the lawn",
      `dump ${f("tasks.json")}`,
      "task-tick Fix the gate",
      "sleep 1500",
      "task-open Rake leaves",
      "wait-loaded",
      "wait-jumped Rake leaves",
      `dump ${f("jumped.json")}`,
      "tick 0",
      "sleep 600",
      `dump ${f("sunk.json")}`,
      "note-action clear-done",
      "sleep 800",
      "note-action hide-tasks",
      "sleep 1200",
      "open tasks",
      "sleep 1500",
      `dump ${f("hidden.json")}`,
      `add-task Call the vet|${day(1)}`,
      "wait-list Call the vet",
      `dump ${f("added.json")}`,
      "task-scope Home",
      "wait-list Lemons",
      `dump ${f("scoped.json")}`,
      "quit",
    ].join("\n"),
  },
}));
check("the Tasks run ran", code === 0, { code, stderr });
const listed = existsSync(f("tasks.json")) ? dump("tasks.json") : {};
check("Tasks lists checkboxes from your notes, with Tasks in the sidebar", ["Mow the lawn", "Fix the gate", "Rake leaves"].every((t) => listed.list?.includes(t)) && listed.sidebar?.some((l) => l.replace(/^> /, "") === "Tasks"), [listed.list, listed.sidebar]);
const jumped = existsSync(f("jumped.json")) ? dump("jumped.json") : {};
check("a task opens its note", jumped.title === "Chores", jumped.title);
const sunk = existsSync(f("sunk.json")) ? dump("sunk.json").text : "";
check("ticking from Tasks checks it off in the note", sunk.includes("- [x] Fix the gate"), sunk);
check("a ticked item sinks below the open ones", sunk.endsWith("- [ ] Rake leaves\n- [x] Mow the lawn @" + day(0)), sunk);
const cleared = await serverText(chores, (t) => !t.includes("[x]"));
check("Clear Done takes out ticked items", cleared === "# Chores\n- [ ] Rake leaves", cleared);
const hiddenList = existsSync(f("hidden.json")) ? dump("hidden.json").list : [];
check("Hide from Tasks takes a note's tasks off Tasks", !hiddenList.includes("Rake leaves"), hiddenList);
const added = existsSync(f("added.json")) ? dump("added.json").list : [];
check("New Task adds to the Inbox and shows in Tasks", added.includes("Call the vet"), added);
const scoped = existsSync(f("scoped.json")) ? dump("scoped.json").list : [];
check("a top notebook's chip shows only its tasks", scoped.includes("Lemons") && !scoped.includes("Call the vet") && !scoped.includes("Sam: write the release notes"), scoped);

// Reminders: a task with a time moves up to Up Next near it, a repeat says so and moves on when
// ticked, and the server's reminder shows as an alert whose Done ticks the task and whose Snooze
// leaves it open.
const at = (min) => {
  const d = new Date(Date.now() + min * 6e4);
  const p = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
};
const timed = await ann.note(ids.home);
await demo.write(ann, timed, `# Routine\n- [ ] Stretch @${at(30)}\n- [ ] Water plants @${day(-3)} 08:00 every day`);
await sleep(500);
({ code, stderr } = await demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "open tasks",
      "wait-task Up Next: Stretch",
      "wait-task Water plants | Routine · Every day | 3 days late",
      "signal " + f("upnext"),
      "task-tick Water plants",
      "sleep 1500",
      "add-task Call mom|timer 0",
      "wait-dialog Call mom",
      "signal " + f("alerted"),
      "respond done",
      "sleep 1200",
      "add-task Feed the cat|timer 0",
      "wait-dialog Feed the cat",
      "respond snooze",
      "sleep 1200",
      "quit",
    ].join("\n"),
  },
}));
check("the Reminders run ran", code === 0, { code, stderr });
check("a timed task moves up to Up Next, and a repeat says so", existsSync(f("upnext")), stderr);
const routine = await serverText(timed, (t) => t.includes(`@${day(1)} 08:00 every day`));
check("ticking a repeat moves it to its next date, still open", routine.includes(`- [ ] Water plants @${day(1)} 08:00 every day`), routine);
check("the server's reminder shows as an alert", existsSync(f("alerted")), stderr);
const inboxId = (await ann.call("GET", "/tasks")).tasks.find((t) => t.text === "Feed the cat")?.note;
const inbox = inboxId ? await serverText(inboxId, (t) => t.includes("- [x] Call mom")) : "";
check("the alert's Done ticks the task", inbox.includes("- [x] Call mom"), inbox);
check("the alert's Snooze leaves it open", inbox.includes("- [ ] Feed the cat"), inbox);

// Tables and boards, drawn as widgets.
({ code, stderr } = await demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "open note:Plans",
      "wait-loaded",
      "sleep 500",
      "block-focus 0|4",
      "block-entry 0|4|Olive",
      "block-action 0|table.row",
      "sleep 500",
      "block-focus 1|1",
      "block-entry 1|1|Buy primer",
      "block-focus 1|2",
      "block-entry 1|2|Move the sofa",
      "sleep 300",
      "block-click 1|Add Card|1",
      "sleep 500",
      `dump ${f("blocks.json")}`,
      "cursor 3",
      "sleep 500",
      `dump ${f("into-table.json")}`,
      "block-link 0|6",
      "sleep 500",
      `dump ${f("table-link.json")}`,
      "quit",
    ].join("\n"),
  },
}));
check("tables and boards ran", code === 0, { code, stderr });
const plans = await demo.read(ann, ids.plans);
check("typing in a table cell changes just that cell", plans.includes("| Kitchen | Olive | May |"), plans);
check("Add Row after typing in a cell keeps what was typed", /\| Kitchen \| Olive \| May \|\n\| \[\[Snippets\\\|Hall\]\] \| White \| June \|\n\|  \|  \|  \|/.test(plans), plans);
check("editing one card after another keeps both", plans.includes("- [ ] Buy primer\n- Move the sofa"), plans);
check("Add Card on a board adds a card to its column", /## Doing\n- Patch the wall\n- New card/.test(plans), plans);
const blocks = dump("blocks.json").blocks;
check("redrawn tables and boards leave nothing behind", blocks[0] === 2 && blocks[1] === 2, blocks);
check("the cursor steps over a table instead of opening its Markdown", dump("into-table.json").blocks[1] === 2, dump("into-table.json").blocks);
check("clicking a [[link]] in a table cell opens its note", dump("table-link.json").title === "Snippets", dump("table-link.json").title);

// Preferences > Update: a newer tag is on offer, the same one isn't, and a server that's down says nothing by itself.
{
  let tags = [{ name: "android-v99.0.0" }, { name: "v98.0.0" }, { name: "v97.0.0" }];
  const releases = createServer((_, res) => res.end(JSON.stringify(tags)));
  await new Promise((ok) => releases.listen(0, "127.0.0.1", ok));
  const look = async (url) => {
    const run = await demo.runApp({ env: { GNOTES_UPDATE_URL: url, GNOTES_DRIVE: ["wait-tree", "sleep 700", `dump ${f("update.json")}`, "quit"].join("\n") } });
    check("the update check ran", run.code === 0, run);
    return dump("update.json").update;
  };
  const url = `http://127.0.0.1:${releases.address().port}`;
  check("a newer version is on offer, Android's aside", (await look(url)) === "98.0.0 available", dump("update.json").update);
  tags = [{ name: "android-v99.0.0" }];
  check("without a newer version it's up to date", (await look(url)) === "Up to date", dump("update.json").update);
  releases.close();
  check("a failed automatic check says nothing", (await look("http://127.0.0.1:9")) === "", dump("update.json").update);
}

// Settings: your name, API keys, invites, AI services and import.
const vision = createServer((req, res) => {
  req.resume();
  res.setHeader("content-type", "application/json");
  res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: "ok" } }], data: [{ id: "stand-in" }] }));
});
await new Promise((ok) => vision.listen(0, "127.0.0.1", ok));
const visionPort = vision.address().port;
writeFileSync(f("Imported.md"), "# Imported note\n\nFrom a Markdown file.");
({ code, stderr } = await demo.runApp({
  env: {
    GNOTES_DRIVE: [
      "wait-tree",
      "set-name Annie",
      `make-key Agent|read|${f("key.txt")}`,
      "make-key Spare|write|/dev/null",
      "make-key Hermes|add|/dev/null|Kitchen",
      "revoke-key Spare",
      `invite ${f("invite.txt")}`,
      // Vision answers, Semantic Search doesn't: only the first is saved.
      `connect-service vision|http://127.0.0.1:${visionPort}/v1|stand-in`,
      "connect-service embed|http://127.0.0.1:9/v1|stand-in",
      "save-service summary|http://127.0.0.1:9/v1|stand-in",
      "sleep 500",
      `import ${f("Imported.md")}`,
      "wait-row Imported note",
      `dump ${f("settings.json")}`,
      "quit",
    ].join("\n"),
  },
}));
check("settings ran", code === 0, { code, stderr });
const settingsDump = existsSync(f("settings.json")) ? dump("settings.json") : {};
check("a new name shows in the app and on the server", settingsDump.user === "Annie" && (await ann.call("GET", "/me")).display_name === "Annie", settingsDump.user);
const keyToken = existsSync(f("key.txt")) ? readFileSync(f("key.txt"), "utf8") : "";
const keyRes = await fetch(`${demo.base}/api/v1/me`, { headers: { authorization: `Bearer ${keyToken}` } });
check("an API key made in Settings works", keyRes.ok, keyRes.status);
const keys = await ann.call("GET", "/me/keys");
check("revoking a key removes it", keys.length === 2 && keys.some((k) => k.name === "Agent") && !keys.some((k) => k.name === "Spare"), keys.map((k) => k.name));
const hermes = keys.find((k) => k.name === "Hermes");
check("an Add only key limited to a notebook is made in Settings", hermes?.scope === "add" && hermes.notebook_name === "Kitchen", hermes);
check("saving AI Summaries turns summaries on", settingsDump.features?.summaries === true, settingsDump.features);
check("Import brings in Markdown files", (await ann.tree()).notes.some((n) => n.title === "Imported note"));
const services = await ann.call("GET", "/admin/settings");
check("an AI service is saved once its test passes", services.vision.enabled && services.vision.url.includes(`:${visionPort}/`), services.vision);
check("one that doesn't answer isn't saved", !services.embed.enabled && services.embed.url === "" && /connect-service: /.test(stderr), services.embed);
vision.close();
await ann.call("PUT", "/admin/settings/vision", { url: "", model: "" });
await ann.call("PUT", "/admin/settings/summary", { url: "", model: "" });

// Joining with that invite link.
const link = existsSync(f("invite.txt")) ? readFileSync(f("invite.txt"), "utf8").trim() : "";
check("an invite link is made", link.startsWith(`${demo.base}/join/`), link);
({ code, stderr } = await demo.runApp({
  signedIn: false,
  env: { GNOTES_JOIN: `${link} carol Carol password123`, GNOTES_DRIVE: `wait-status online\ndump ${f("joined.json")}\nquit` },
}));
check("joining with an invite link makes the account and signs in", code === 0 && existsSync(f("joined.json")) && dump("joined.json").user === "Carol", { code, stderr });

// A brand-new server: the first account is made from the app.
const empty = await demo.startEmptyServer();
({ code, stderr } = await demo.runApp({
  signedIn: false,
  env: { GNOTES_SETUP: `${empty} admin Admin password123`, GNOTES_DRIVE: `wait-status online\ndump ${f("setup.json")}\nquit` },
}));
const setupDump = existsSync(f("setup.json")) ? dump("setup.json") : {};
check("a new server's first account is made from sign-in", code === 0 && setupDump.user === "Admin", { code, stderr, setupDump });

// The AI tools, against stand-in services on a server of their own.
{
  const aiDemo = await startDemo({ ai: true });
  const aiAnn = aiDemo.ann;
  // Full, so Scribe can rename a notebook.
  await aiAnn.call("PATCH", "/me/scribe", { access: "full" });
  // Sam's open note in the main demo is irrelevant here; this one starts clean.
  const aiStart = Date.now();
  // A small PDF, to attach as a file (not a photo).
  const pdf = f("warranty.pdf");
  writeFileSync(pdf, "%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 300 200]>>endobj\nxref\n0 4\ntrailer<</Size 4/Root 1 0 R>>\nstartxref\n9\n%%EOF\n");
  ({ code, stderr } = await aiDemo.runApp({
    timeout: 180_000,
    env: {
      GNOTES_AUDIO_SRC: "audiotestsrc is-live=true wave=sine",
      GNOTES_DRIVE: [
        "wait-tree",
        "open note:Groceries",
        "wait-loaded",
        "summary",
        "wait-summary Key points",
        `dump ${f("summary.json")}`,
        "tidy",
        "wait-text ## To buy",
        "open note:Pantry",
        "wait-loaded",
        "edit-ai Make it all bullets",
        "wait-text ## Action items",
        "cursor 0",
        "ai-write Add two more staples",
        "wait-text Olive oil",
        "open note:Snippets",
        "wait-loaded",
        "record-start",
        "sleep 1000",
        "record-stop",
        "wait-text Call the plumber about the sink.",
        "record-start",
        "live-delta Remember",
        "live-delta the",
        "live-final Remember the milk.",
        "record-stop",
        "wait-text Remember the milk.",
        "open note:Plumber",
        "wait-loaded",
        "wait-media 1",
        "open note:Groceries",
        "wait-loaded",
        `add-file ${join(demo.root, "web/public/icon-192.png")}`,
        "wait-media 1",
        "get-text 0",
        "wait-text RICE 2 KG",
        "wait-row Scribe",
        "open ask:what do I still need to buy for the groceries?",
        "wait-answer spinach",
        `dump ${f("ask.json")}`,
        "cite 1",
        "wait-loaded",
        `dump ${f("cited.json")}`,
        "open ask:add a line to Groceries",
        "wait-action E2E Scribe added this line",
        `dump ${f("scribe.json")}`,
        "open ask:add an emoji to Home",
        "wait-action 🏠 Home",
        // The demo's file shows as a row; a dropped photo is still a photo, and a dropped PDF a file.
        "open note:Dishwasher",
        "wait-loaded",
        "wait-files 1",
        `add-file ${join(demo.root, "web/public/icon-192.png")}`,
        "wait-media 1",
        `add-file ${pdf}`,
        "wait-files 2",
        // A row hides its link's Markdown, which shows again with the cursor on its line.
        "wait-hidden [manual.pdf](att:",
        "cursor 4",
        "wait-shown [manual.pdf](att:",
        `dump ${f("file.json")}`,
        "quit",
      ].join("\n"),
    },
  }));
  check("the AI tools ran", code === 0, { code, stderr, seconds: (Date.now() - aiStart) / 1000 });
  check("the Summary view shows the note's summary", existsSync(f("summary.json")) && /Spinach, lemons and milk/.test(dump("summary.json").summary_text));
  const tidied = await aiDemo.read(aiAnn, aiDemo.ids.groceries);
  check("Tidy Up applies the tidied note", tidied.includes("## To buy") && tidied.includes("- [x] Apples"), tidied);
  const edited = await aiDemo.read(aiAnn, aiDemo.ids.pantry);
  check("Edit with AI applies the change", edited.includes("## Action items"), edited);
  const memos = await aiDemo.read(aiAnn, aiDemo.ids.snippets);
  check("a voice memo is recorded, uploaded and transcribed under its player", /!\[Voice memo\]\(att:[0-9a-f-]+\)\nCall the plumber about the sink\./.test(memos), memos);
  check("a live transcript is written as it's heard, under the player", /!\[Voice memo\]\(att:[0-9a-f-]+\)\nRemember the milk\./.test(memos), memos);
  const read = await aiDemo.read(aiAnn, aiDemo.ids.groceries);
  check("Get Text puts a photo's text under it", /att:[0-9a-f-]+\)\n+RICE 2 KG/.test(read), read.slice(-120));
  check("Ask shows in the sidebar and streams an answer", existsSync(f("ask.json")) && /spinach, lemons and milk/.test(dump("ask.json").dialog_text + JSON.stringify(dump("ask.json"))));
  check("an answer's citation opens its note", existsSync(f("cited.json")) && dump("cited.json").title === "Groceries", existsSync(f("cited.json")) && dump("cited.json").title);
  check("the AI Prompt writes at the cursor", /# Pantry\n- Olive oil\n- Coffee beans/.test(edited), edited.slice(0, 80));
  const scribed = await aiDemo.read(aiAnn, aiDemo.ids.groceries);
  check("a Scribe turn that adds a line shows its action row", existsSync(f("scribe.json")) && scribed.includes("E2E Scribe added this line"), scribed.slice(-80));
  const renamed = (await aiAnn.tree()).notebooks.map((n) => n.name);
  check("a Scribe turn renames a notebook, without a search, and shows its row", renamed.includes("🏠 Home") && !renamed.includes("Home"), renamed);
  const withFile = await aiDemo.read(aiAnn, aiDemo.ids.dishwasher);
  const attMatch = withFile.match(/^\[warranty\.pdf\]\(att:([0-9a-f-]+)\)$/m);
  const fileRes = attMatch ? await fetch(`${aiDemo.base}/api/attachments/${attMatch[1]}`, { headers: { cookie: `gnotes_session=${aiAnn.token}` } }) : null;
  check("a dropped PDF is a file link on its own line, on the server, and shows as a row", existsSync(f("file.json")) && !!attMatch && fileRes?.ok === true, { attMatch: !!attMatch, ok: fileRes?.ok });
  check("a dropped photo is still embedded as a photo", /!\[[^\]]*\]\(att:[0-9a-f-]+\)/.test(withFile), withFile.slice(-200));
}

// Today opens the day's note in "Daily", or in the notebook picked in Preferences once that changes.
{
  const dateTitle = new Date().toLocaleDateString("en-US", { weekday: "long", year: "numeric", month: "long", day: "numeric" });
  const inNotebook = async (name) => {
    const tree = await ann.tree();
    const nb = tree.notebooks.find((n) => n.name === name && n.role === "owner");
    return tree.notes.filter((n) => nb && n.notebook_id === nb.id && n.title === dateTitle).length;
  };
  const journal = await ann.notebook("Journal");
  const todayRun = demo.runApp({
    env: {
      GNOTES_DRIVE: ["wait-tree", "wait-row Home", "today", "sleep 1500", `signal ${f("today-1")}`, `wait-file ${f("today-set")}`, "sleep 1000", "today", "sleep 1500", `signal ${f("today-2")}`, "quit"].join("\n"),
    },
  });
  await waitFile("today-1");
  check("Today makes the day's note in Daily when no notebook is picked", (await inNotebook("Daily")) === 1 && (await inNotebook("Journal")) === 0, await inNotebook("Daily"));
  await ann.call("PATCH", "/me/daily", { notebook_id: journal });
  signal("today-set");
  await waitFile("today-2");
  check("after the setting changes through the API, Today makes the note in the picked notebook", (await inNotebook("Journal")) === 1 && (await inNotebook("Daily")) === 1, { journal: await inNotebook("Journal"), daily: await inNotebook("Daily") });
  await todayRun;
  await ann.call("PATCH", "/me/daily", { notebook_id: null });
}

// Typed notes: the app gives a note a type and fills its properties; the server holds them, and
// a value changed through the API shows in the app.
{
  await ann.call("POST", "/types/starter", {});
  const book = await ann.note();
  await demo.write(ann, book, "# The Overstory\n\nTrees.");
  const runTyped = demo.runApp({
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open note:The Overstory",
        "wait-loaded",
        "wait-type No type",
        "set-type Book",
        "wait-type Book",
        "set-prop Author=Richard Powers",
        "set-prop Status=Reading",
        "set-prop Rating=4",
        "wait-prop Author: Richard Powers",
        "wait-prop Status: Reading",
        `signal ${f("typed-set")}`,
        `wait-file ${f("typed-api")}`,
        "wait-prop Author: Hal Clement",
        `dump ${f("typed.json")}`,
        "quit",
      ].join("\n"),
    },
  });
  await waitFile("typed-set");
  let typed;
  for (let t = 0; t < 8000; t += 200) {
    typed = await ann.call("PATCH", `/notes/${book}/props`, { properties: {} });
    if (Object.keys(typed.props ?? {}).length >= 3) break;
    await sleep(200);
  }
  const bookType = (await ann.call("GET", "/types")).types.find((t) => t.name === "Book");
  check("a type given in the app reaches the server", typed.type_id === bookType.id, typed);
  const values = Object.values(typed.props ?? {});
  check("values filled in the app reach the server", values.includes("Richard Powers") && values.includes(4) && Object.keys(typed.props).length === 3, typed.props);
  check("setting a type leaves the note's text alone", (await demo.read(ann, book)).startsWith("# The Overstory"), await demo.read(ann, book));
  await ann.call("PATCH", `/notes/${book}/props`, { properties: { Author: "Hal Clement" } });
  signal("typed-api");
  ({ code, stderr } = await runTyped);
  check("a value changed through the API shows in the app", code === 0, { code, stderr });
  if (code === 0) {
    const narrow = dump("typed.json").props_layout;
    check("a narrow window shows a one-line summary of the first values, collapsed", !narrow.side_shown && narrow.chip_shown && narrow.summary_shown && !narrow.inline_open && narrow.summary.join("|") === "Hal Clement|Reading|\u2605\u2605\u2605\u2605", narrow);
    // The same note in a wide window: the type and its properties move into a 340px panel beside the text.
    ({ code, stderr } = await demo.runApp({
      env: {
        GNOTES_SIZE: "2000x900",
        GNOTES_DRIVE: ["wait-tree", "open note:The Overstory", "wait-loaded", "sleep 1500", `dump ${f("typed-wide.json")}`, "quit"].join("\n"),
      },
    }));
    const wide = code === 0 ? dump("typed-wide.json").props_layout : {};
    check("a wide window puts the type and its properties in a 340px side panel, with no chip or summary above the text", code === 0 && wide.side_shown && Math.abs(wide.side_width - 340) <= 2 && !wide.summary_shown && !wide.chip_shown, { code, stderr, wide });
  }
}

// A date range property: a range set through the API shows in the app, a start alone set in the app reaches the
// server as a range with an open finish, and clearing it removes the value.
{
  const year = new Date().getFullYear();
  await ann.call("POST", "/types", { name: "Reading log", properties: [{ name: "Dates", kind: "daterange" }] });
  const logNote = await ann.note();
  await demo.write(ann, logNote, "# Piranesi\n\nMirrors.");
  await ann.call("PATCH", `/notes/${logNote}/props`, { type: "Reading log", properties: { Dates: { start: `${year}-03-03`, end: `${year}-03-09` } } });
  const runRange = demo.runApp({
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open note:Piranesi",
        "wait-loaded",
        "wait-type Reading log",
        "wait-prop Dates: Mar 3 \u2192 Mar 9",
        `set-prop Dates=${year}-04-01/`,
        "wait-prop Dates: Started Apr 1",
        `signal ${f("range-set")}`,
        `wait-file ${f("range-api")}`,
        "wait-prop Dates: Finished Apr 20",
        `set-prop Dates=`,
        `signal ${f("range-cleared")}`,
        "sleep 800",
        "quit",
      ].join("\n"),
    },
  });
  await waitFile("range-set");
  let ranged;
  for (let t = 0; t < 8000; t += 200) {
    ranged = await ann.call("PATCH", `/notes/${logNote}/props`, { properties: {} });
    if (Object.values(ranged.props ?? {}).some((v) => Array.isArray(v) && v[1] === "")) break;
    await sleep(200);
  }
  check("a start set in the app is kept with an open finish", JSON.stringify(Object.values(ranged.props)) === JSON.stringify([[`${year}-04-01`, ""]]), ranged.props);
  await ann.call("PATCH", `/notes/${logNote}/props`, { properties: { Dates: { start: null, end: `${year}-04-20` } } });
  signal("range-api");
  await waitFile("range-cleared");
  let gone;
  for (let t = 0; t < 8000; t += 200) {
    gone = await ann.call("PATCH", `/notes/${logNote}/props`, { properties: {} });
    if (Object.keys(gone.props ?? {}).length === 0) break;
    await sleep(200);
  }
  check("clearing the range in the app removes it", Object.keys(gone.props ?? {}).length === 0, gone.props);
  ({ code, stderr } = await runRange);
  check("a date range shows in the app, whichever end is set", code === 0, { code, stderr });
}

// Saved views: a table of one type's notes, filtered, sorted, saved, copied, renamed and deleted in the
// app, with the server holding the views.
{
  await ann.call("POST", "/types/starter", {});
  for (const [title, time] of [["Pasta e fagioli", 40], ["Overnight oats", 5], ["Lentil soup", 25], ["Pancakes", 20], ["Braised short ribs", 180], ["Shakshuka", 25]]) {
    const id = await ann.note();
    await demo.write(ann, id, `# ${title}\n\nGood.`);
    await ann.call("PATCH", `/notes/${id}/props`, { type: "Recipe", properties: { Time: time } });
  }
  const runView = demo.runApp({
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open view:new",
        "wait-view-title New View",
        "view-type Recipe",
        "wait-view-count 6 recipes",
        `dump ${f("view-all.json")}`,
        "view-filter Time lt 30",
        "wait-view-count 4 of 6 recipes",
        "view-sort Time asc",
        "wait-view-first Overnight oats",
        `dump ${f("view-filtered.json")}`,
        "view-save Quick dinners",
        "wait-view-title Quick dinners",
        "wait-view-state Saved",
        `dump ${f("view-saved.json")}`,
        "view-remove-cond 0",
        "wait-view-state Edited",
        "wait-view-count 6 recipes",
        "view-save-new All recipes",
        "wait-view-title All recipes",
        "wait-view-state Saved",
        "view-rename Every recipe",
        "wait-view-title Every recipe",
        `signal ${f("v-mid")}`,
        `wait-file ${f("v-go")}`,
        "view-row Pancakes",
        "wait-loaded",
        "wait-type Recipe",
        `dump ${f("view-row.json")}`,
        "open view:Every recipe",
        "wait-view-count 6 recipes",
        "view-new-note",
        "wait-loaded",
        "wait-type Recipe",
        `dump ${f("view-new.json")}`,
        "open view:Every recipe",
        "wait-view-title Every recipe",
        "view-delete",
        "sleep 800",
        `dump ${f("view-deleted.json")}`,
        "quit",
      ].join("\n"),
    },
  });
  await waitFile("v-mid");
  const midViews = (await ann.call("GET", "/views")).views;
  const midNames = midViews.map((v) => v.name).sort();
  check("the server holds the saved views: the copy, renamed, and the original", midNames.join(",") === "Every recipe,Quick dinners", midNames);
  check("Save as New leaves the first view's filter alone", midViews.find((v) => v.name === "Quick dinners")?.query.where.length === 1, midViews);
  check("and the copy has no filter", midViews.find((v) => v.name === "Every recipe")?.query.where.length === 0, midViews);
  signal("v-go");
  ({ code, stderr } = await runView);
  check("the app runs the whole view flow", code === 0, { code, stderr });
  if (code === 0) {
    const all = dump("view-all.json").view, filtered = dump("view-filtered.json").view, saved = dump("view-saved.json").view;
    check("a view over Recipe lists all six, with the type's columns", all.heads.join(",") === "Title,Time,Serves,Source,Last made" && all.rows.length === 6, all);
    check("a number column shows its unit", all.rows.some((r) => r[0] === "Pasta e fagioli" && r[1] === "40 min"), all.rows);
    check("a Time-under-30 filter shows as a chip in plain words and narrows to 4 of 6", filtered.count === "4 of 6 recipes" && filtered.chips.some((c) => c.startsWith("Time is under 30")), filtered);
    check("sorting by Time puts the quickest first", filtered.rows[0][0] === "Overnight oats" && filtered.rows[1][0] === "Pancakes", filtered.rows.map((r) => r[0]));
    check("Save View names it, and the bar says Saved", saved.title === "Quick dinners" && saved.state === "Saved" && !saved.save_shown, saved);
    const dd = dump("view-row.json");
    check("a row opens its note", dd.title === "Pancakes" || dd.text?.startsWith("# Pancakes"), dd.title);
    const made = dump("view-new.json");
    check("New Recipe from a view makes a note already typed Recipe", made.note && made.text !== undefined, made.note);
    const after = (await ann.call("GET", "/views")).views.map((v) => v.name);
    check("Delete View removes it from the server", !after.includes("Every recipe") && after.includes("Quick dinners"), after);
    check("and the sidebar lists the remaining view under Views", dump("view-deleted.json").sidebar.some((l) => l.includes("Quick dinners")), dump("view-deleted.json").sidebar);
  }
}

// Saved views as a board: a column per Status option, moving a card sets Status on the server, and
// "New Book" in a column makes a Book with that Status.
{
  const bookType = (await ann.call("GET", "/types")).types.find((t) => t.name === "Book");
  const pid = (n) => bookType.properties.find((p) => p.name === n).id;
  const status = bookType.properties.find((p) => p.name === "Status");
  const opt = (label) => status.options.find((o) => o.label === label).id;
  const books = {};
  for (const [title, st] of [["Dune", "To read"], ["Piranesi Board", "Reading"], ["Emma", "Reading"], ["Ulysses", "Done"], ["Walden", "To read"]]) {
    const id = await ann.note();
    await demo.write(ann, id, `# ${title}\n\nA book.`);
    await ann.call("PATCH", `/notes/${id}/props`, { type: "Book", properties: { Status: st, Author: "Someone" } });
    books[title] = id;
  }
  await ann.call("POST", "/views", { name: "Shelf board", query: { type_id: bookType.id, where: [{ field: pid("Author"), op: "is", value: "Someone" }], sort: [] }, layout: { kind: "board", columns: [], group_by: status.id } });
  const runBoard = demo.runApp({
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open view:Shelf board",
        "wait-view-title Shelf board",
        "sleep 2000",
        `dump ${f("board-1.json")}`,
        "view-move Walden|Done",
        "sleep 1500",
        `dump ${f("board-2.json")}`,
        "view-move Dune|Reading",
        "sleep 1200",
        `dump ${f("board-3.json")}`,
        "view-kind table",
        "sleep 800",
        `dump ${f("board-table.json")}`,
        "view-kind board",
        "sleep 800",
        "view-new-in Reading",
        "wait-loaded",
        "sleep 800",
        `dump ${f("board-new.json")}`,
        "quit",
      ].join("\n"),
    },
  });
  ({ code, stderr } = await runBoard);
  check("the app runs the board flow", code === 0, { code, stderr });
  if (code === 0) {
    const one = dump("board-1.json").view.board, two = dump("board-2.json").view.board, tbl = dump("board-table.json").view;
    check("a Book board has a column per Status option, in order", one.columns.map((c) => c.name).join(",") === "To read,Reading,Done", one.columns.map((c) => c.name));
    check("its cards sit in their columns", one.columns[0].cards.includes("Dune") && one.columns[1].cards.includes("Piranesi Board") && one.columns[2].cards.includes("Ulysses"), one.columns);
    check("moving Walden to Done shows it there at once", two.columns[2].cards.includes("Walden") && !two.columns[0].cards.includes("Walden"), two.columns);
    const three = dump("board-3.json").view.board;
    check("the view-move command moves Dune to Reading", three.columns[1].cards.includes("Dune"), three.columns);
    const done = (await ann.call("POST", "/query", { query: { type_id: bookType.id, where: [{ field: status.id, op: "is", value: opt("Done") }], sort: [] } })).rows.map((r) => r.title);
    check("and the server holds Walden's new Status", done.includes("Walden"), done);
    check("Table switches back to the table, with its columns", tbl.kind === "table" && tbl.heads.includes("Author") && tbl.board === null, tbl);
    // An untitled note is cleaned up when the app closes, so read the new note as it opened.
    const made = dump("board-new.json");
    check("New Book in Reading opens a new note already typed, with Status Reading", made.note && made.props_layout.chip_shown && made.props_layout.summary.join("|") === "Reading", made.props_layout);
    const saved = (await ann.call("GET", "/views")).views.find((v) => v.name === "Shelf board");
    check("the saved view is still a board on the server", saved.layout.kind === "board" && saved.layout.group_by === status.id, saved.layout);
  }
}

// Relationships: a link property set in the app reaches the server, and the linked note lists it.
{
  const car = await ann.note();
  await demo.write(ann, car, "# Audi TT\n\nThe car.");
  const svc = await ann.note();
  await demo.write(ann, svc, "# Timing belt\n\nDone.");
  const runLink = demo.runApp({
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open note:Timing belt",
        "wait-loaded",
        "set-type Car service",
        "wait-type Car service",
        "set-prop Belongs to=Audi TT",
        "wait-prop Belongs to: Audi TT",
        "open note:Audi TT",
        "wait-loaded",
        "wait-related Car service \u00b7 Belongs to: Timing belt",
        `dump ${f("linked.json")}`,
        "quit",
      ].join("\n"),
    },
  });
  ({ code, stderr } = await runLink);
  const linked = await ann.call("PATCH", `/notes/${svc}/props`, { properties: {} });
  check("a link set in the app reaches the server", Object.values(linked.props ?? {}).some((v) => v === car || (Array.isArray(v) && v.includes(car))), linked);
  check("the linked note lists the note that points at it", code === 0, { code, stderr });
}

// Places: Tags lists a tag, and Pin pins the open note for everyone's lists.
{
  const trip = await ann.note();
  await demo.write(ann, trip, "# Road trip\n\nPlan the route #roadtrip");
  const runPlaces = demo.runApp({
    env: {
      GNOTES_DRIVE: [
        "wait-tree",
        "open tags",
        "wait-list #roadtrip",
        "open note:Road trip",
        "wait-loaded",
        "pin",
        "wait-pinned Road trip",
        "quit",
      ].join("\n"),
    },
  });
  ({ code, stderr } = await runPlaces);
  const pinned = (await ann.tree()).notes.find((n) => n.id === trip)?.pinned;
  check("Tags lists a tag with notes, and Pin pins the open note on the server", code === 0 && pinned === true, { code, stderr, pinned });
}

// Notes on this computer: no server to set up, then moved to one.
({ code, stderr } = await demo.runApp({
  signedIn: false,
  env: {
    GNOTES_LOCAL: "1",
    GNOTES_DRIVE: ["wait-status online", "make-notebook Ideas", "wait-row Ideas", "new-note", "type Written here first", "sleep 800", `dump ${f("local.json")}`, "quit"].join("\n"),
  },
}));
const localDump = existsSync(f("local.json")) ? dump("local.json") : {};
check("Start Writing opens notes on this computer, with no server", code === 0 && localDump.local === true && localDump.status === "online", { code, stderr, localDump });
({ code, stderr } = await demo.runApp({
  fresh: false,
  signedIn: false,
  env: {
    GNOTES_DRIVE: [
      "wait-row Ideas",
      "open note:Written here first",
      "wait-text Written here first",
      `move-to-server ${demo.base} sam password123`,
      "wait-row Family",
      `dump ${f("moved.json")}`,
      "quit",
    ].join("\n"),
  },
}));
const movedDump = existsSync(f("moved.json")) ? dump("moved.json") : {};
check("notes on this computer are there at the next start", code === 0, { code, stderr });
check("Move to a Server switches the app to the server", movedDump.local === false && movedDump.user === "Sam", movedDump);
const samNotes = await sam.tree();
check("Move to a Server takes the notes and notebooks along", samNotes.notes.some((n) => n.title === "Written here first") && samNotes.notebooks.some((n) => n.name === "Ideas"), samNotes.notes.map((n) => n.title));

// Signing in through the form, then starting again signed in, then starting with no server.
({ code, stderr } = await demo.runApp({
  signedIn: false,
  env: { GNOTES_LOGIN: `${demo.base} ann password123`, GNOTES_DRIVE: `wait-tree\nwait-row Home\nquit` },
}));
check("signs in with a server, username and password", code === 0, { code, stderr });
check("keeps the session for next time", existsSync(join(demo.data, "gtk/.config/session.json")));
({ code, stderr } = await demo.runApp({ fresh: false, signedIn: false, env: { GNOTES_DRIVE: `wait-tree\nwait-row Home\nopen note:Groceries\nwait-loaded\nquit` } }));
check("starts signed in after a restart", code === 0, { code, stderr });
await demo.stopServer();
({ code, stderr } = await demo.runApp({
  fresh: false,
  signedIn: false,
  env: { GNOTES_DRIVE: `wait-tree\nwait-status offline\nopen note:Groceries\nwait-text Written offline\ndump ${f("cold.json")}\nquit` },
}));
const cold = existsSync(f("cold.json")) ? dump("cold.json") : {};
check("with no server, starts into the notes kept on this computer", code === 0 && cold.editable === true, { code, stderr, cold });
await demo.startServer();
samHere.stop();
if (failed) {
  console.log("some checks failed");
  process.exit(1);
}
console.log("all checks passed");
process.exit(0);
