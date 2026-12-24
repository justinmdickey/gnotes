// Screenshots of the GTK client, headless: a throwaway server with demo data (demo.mjs), the app
// signed in on a headless Sway (no window on your screen), one PNG per screen. The app renders
// each PNG itself (GNOTES_SHOT, gtk/src/ui/shot.rs), so it shows exactly what GTK drew.
//
// Usage: cargo build -p gnotes-server -p gnotes-gtk && node gtk/scripts/shot.mjs [options] [screen...]
//   screens: login local local:settings home note:<title> notebook:<name> recent search:<query> shared trash
//            share:<title> move:<title> new-notebook menu shortcuts notemenu:<title> styles:<title> scribe tasks new-task
//            reminder (a reminder's alert)   (default: home note:Groceries)
//            settings:appearance (Preferences, scrolled to Appearance) settings:update (scrolled to the end) settings[:keys|people|ai|types] (Preferences, or one of its pages) picktype:<title> (a note's type picker)
//            view:<name> (a saved view as a table; "Bookshelf" is seeded)
//   --narrow | --wide     window size (default: both)
//   --size <w>x<h>        one window size of your own, named by its size (for example 1920x1080)
//   --dark | --light      theme (default: both)
//   --oled [--accent <id>] the OLED style of Preferences > Appearance (files are named gtk-oled-…), with that accent
//   --update             a newer version is out (Preferences > Update and the main menu's dot)
//   --ai                  stand-in AI services, for summary:<title> tidy:<title> editai:<title> scribe
//   --my-theme            your own GTK config (gtk.css, fonts) instead of stock Adwaita
//   --out <dir>           where PNGs go (default: /tmp/gnotes-shots)
// Needs web/node_modules (loro-crdt, to write the demo notes) and sway.
import { mkdirSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { homedir } from "node:os";
import { join } from "node:path";
import { startDemo } from "./demo.mjs";

const args = process.argv.slice(2);
const flag = (f) => args.includes(f);
const outIdx = args.indexOf("--out");
const out = outIdx >= 0 ? args[outIdx + 1] : "/tmp/gnotes-shots";
const sizeIdx = args.indexOf("--size");
const accentIdx = args.indexOf("--accent");
const appearance = flag("--oled") ? { style: "oled", ...(accentIdx >= 0 ? { accent: args[accentIdx + 1] } : {}) } : undefined;
const screens = args.filter((a, i) => !a.startsWith("--") && !["--out", "--size", "--accent"].includes(args[i - 1]));
const targets = screens.length ? screens : ["home", "note:Groceries"];
const sizes = sizeIdx >= 0 ? [[args[sizeIdx + 1], args[sizeIdx + 1]]] : [...(flag("--narrow") ? [] : [["wide", "1280x800"]]), ...(flag("--wide") ? [] : [["narrow", "400x820"]])];
const styles = [...(flag("--light") ? [] : ["dark"]), ...(flag("--dark") ? [] : ["light"])];

const demo = await startDemo({ ai: flag("--ai") });
// Sam keeps Groceries open with the cursor in it, so the app has someone to show.
const sam = await demo.stay(demo.sam, demo.ids.groceries, "Spinach");
// A line Sam wrote, which Groceries marks as his.
sam.insert("\n- [ ] Bananas", sam.text().indexOf("- [ ] Lemons") + "- [ ] Lemons".length);

// Reminders to show in Tasks: one in the coming hour (Up Next), one tomorrow that repeats.
const at = (min) => {
  const d = new Date(Date.now() + min * 6e4);
  const p = (n) => String(n).padStart(2, "0");
  return [`${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`, `${p(d.getHours())}:${p(d.getMinutes())}`];
};
const routine = await demo.ann.note(demo.ids.home);
await demo.write(demo.ann, routine, `# Routine\n- [ ] Stretch @${at(25).join(" ")}\n- [ ] Water the plants @${at(24 * 60)[0]} 08:00 every day`);
const reminder = { note: routine, line: 1, text: "Stretch", title: "Routine", due: at(25)[0], time: at(25)[1], repeat: null, can_tick: true };

// A Book note with its properties, for the typed-note screens.
await demo.ann.call("POST", "/types/starter", {});
const book = await demo.ann.note(demo.ids.home);
await demo.write(demo.ann, book, "# The Overstory\n\nNine strangers, each summoned by trees.");
await demo.ann.call("PATCH", `/notes/${book}/props`, { type: "Book", properties: { Author: "Richard Powers", Status: "Reading", Rating: 4, Started: "2026-11-12" } });

// A Book barely filled in: no rating, no date.
const blank = await demo.ann.note(demo.ids.home);
await demo.write(demo.ann, blank, "# Piranesi\n\nThe House, its halls and its tides.");
await demo.ann.call("PATCH", `/notes/${blank}/props`, { type: "Book", properties: { Author: "Susanna Clarke", Status: "Reading" } });

// A shelf of Books and a saved view over them, for the view screens.
for (const [t, a, st, r, d] of [
  ["The Count of Monte Cristo", "Alexandre Dumas", "Done", 5, "2026-09-02"],
  ["Braiding Sweetgrass", "Robin Wall Kimmerer", "Done", 5, "2026-10-08"],
  ["Project Hail Mary", "Andy Weir", "Done", 4, "2026-07-19"],
  ["A Gentleman in Moscow", "Amor Towles", "Done", 3, "2026-05-30"],
  ["The Left Hand of Darkness", "Ursula K. Le Guin", "To read", null, null],
]) {
  const id = await demo.ann.note(demo.ids.home);
  await demo.write(demo.ann, id, `# ${t}\n\nNotes.`);
  await demo.ann.call("PATCH", `/notes/${id}/props`, { type: "Book", properties: { Author: a, Status: st, ...(r ? { Rating: r } : {}), ...(d ? { Started: d } : {}) } });
}
{
  const bookType = (await demo.ann.call("GET", "/types")).types.find((t) => t.name === "Book");
  const pid = (n) => bookType.properties.find((p) => p.name === n).id;
  await demo.ann.call("POST", "/views", { name: "Bookshelf", query: { type_id: bookType.id, where: [], sort: [{ field: pid("Rating"), dir: "desc" }] }, layout: { kind: "table", columns: [pid("Author"), pid("Status"), pid("Rating"), pid("Started"), "tags"] } });
  await demo.ann.call("POST", "/views", { name: "All books", query: { type_id: bookType.id, where: [], sort: [{ field: pid("Rating"), dir: "desc" }] }, layout: { kind: "board", columns: [], group_by: bookType.properties.find((p) => p.name === "Status").id } });
  // A tall column for "view:Tall books": nine Done books, so the board has to grow past the window.
  if (targets.includes("view:Tall books")) {
    for (const [t, a] of [["Dune", "Frank Herbert"], ["Emma", "Jane Austen"], ["Ulysses", "James Joyce"], ["Walden", "Henry David Thoreau"], ["Middlemarch", "George Eliot"]]) {
      const id = await demo.ann.note(demo.ids.home);
      await demo.write(demo.ann, id, `# ${t}\n\nNotes.`);
      await demo.ann.call("PATCH", `/notes/${id}/props`, { type: "Book", properties: { Author: a, Status: "Done", Rating: 4, Started: "2026-06-01" } });
    }
    await demo.ann.call("POST", "/views", { name: "Tall books", query: { type_id: bookType.id, where: [], sort: [{ field: pid("Rating"), dir: "desc" }] }, layout: { kind: "board", columns: [], group_by: bookType.properties.find((p) => p.name === "Status").id } });
  }
}

// A car and a service pointing at it, for the relationship screens.
const car = await demo.ann.note(demo.ids.home);
await demo.write(demo.ann, car, "# Audi TT\n\nThe daily. #car");
const service = await demo.ann.note(demo.ids.home);
await demo.write(demo.ann, service, "# Timing belt and water pump\n\nDone at the garage. #car #service");
await demo.ann.call("PATCH", `/notes/${service}/props`, { type: "Car service", properties: { Date: "2026-11-20", Odometer: 84200, Cost: 640, "Belongs to": car } });

await demo.ann.call("PUT", `/notes/${car}/pin`, { pinned: true });

// A board with long cards in four columns, only for `note:Board` (it would change the other screens' lists).
if (targets.includes("note:Board")) {
  const board = await demo.ann.note(demo.ids.home);
  await demo.write(demo.ann, board, [
    "# Board",
    "",
    "A status board, like a team keeps.",
    "",
    "```kanban",
    "## Working on",
    "- Move the printer queue to the new server and check that scans still arrive by email",
    "- [ ] Write the release notes for the Android client",
    "",
    "## Up next",
    "- Look into why the speech server restarts overnight when the backup runs",
    "- Replace the **hallway** light switch and test the new `dimmer` module",
    "- [ ] Order a spare power supply for the media server",
    "- Plan the winter garden beds",
    "",
    "## Waiting on you",
    "- Decide whether the old laptop gets Linux or goes to recycling",
    "- Pick a date for the router firmware update",
    "",
    "## Done this week",
    "- [x] Fixed the garage door sensor",
    "- [x] Updated the photo archive mirror",
    "- ~~Cancelled~~ the second phone line",
    "```",
    "",
    "## After the board",
    "",
    "Some more text below it.",
  ].join("\n"));
}

mkdirSync(out, { recursive: true });
const updates = createServer((_, res) => res.end('[{"name":"v99.0.0"}]'));
if (flag("--update")) await new Promise((ok) => updates.listen(0, "127.0.0.1", ok));
const saved = [];
for (const target of targets) {
  for (const style of styles) {
    for (const [sizeName, size] of sizes) {
      const file = join(out, `gtk-${appearance ? `oled-${appearance.accent ? appearance.accent + "-" : ""}` : ""}${target.replace(/[^\w.-]+/g, "_")}-${sizeName}-${style}.png`);
      rmSync(file, { force: true });
      // `scribe`: a Scribe turn that makes a change (needs --ai), given time to finish.
      const openTarget = target === "scribe" ? "ask:add a line to Groceries" : target;
      const { code, stderr } = await demo.runApp({
        // local[:screen]: notes on this computer, then that screen.
        signedIn: target !== "login" && !target.startsWith("local"),
        style,
        size,
        appearance,
        env: {
          ...(target.startsWith("local")
            ? { GNOTES_LOCAL: "1", GNOTES_OPEN: target.split(":").slice(1).join(":") || "home", GNOTES_SHOT: file }
            : target === "reminder"
              ? { GNOTES_DRIVE: ["wait-tree", `remind ${JSON.stringify(reminder)}`, "sleep 600", `shot ${file}`, "quit"].join("\n") }
              : target === "settings:appearance"
                ? { GNOTES_DRIVE: ["wait-tree", "open settings", "sleep 800", "show-row Style", "sleep 500", `shot ${file}`, "quit"].join("\n") }
              : target === "settings:update"
                ? { GNOTES_DRIVE: ["wait-tree", "open settings", "sleep 800", "show-row Version", "sleep 500", `shot ${file}`, "quit"].join("\n") }
              : { GNOTES_OPEN: openTarget, GNOTES_SHOT: file }),
          ...(target === "scribe" ? { GNOTES_SHOT_DELAY: "6000" } : {}),
          ...(flag("--update") ? { GNOTES_UPDATE_URL: `http://127.0.0.1:${updates.address().port}` } : {}),
          ...(flag("--my-theme") ? { XDG_CONFIG_HOME: join(homedir(), ".config") } : {}),
        },
        timeout: 20_000,
      });
      if (code !== 0 || stderr) console.error(`${target}: exit ${code}\n${stderr}`);
      saved.push(file);
    }
  }
}
sam.stop();
console.log(saved.join("\n"));
process.exit(0);
