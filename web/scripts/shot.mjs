// Screenshots of real screens, for looking at a UI change instead of guessing.
// Starts a throwaway server with demo data, logs in, and saves one PNG per screen.
//
// Usage: npm run build && cargo build -p gnotes-server && node scripts/shot.mjs [options] [screen...]
//   screens: home recent tasks shared account[:<group>] settings:keys|people|ai|types|licenses trash notebook:<name> note:<title> edit:<title> search:<query>
//            ask (the Ask tab, empty; without --ai, the page saying it isn't set up)
//            find:<query> (typed in Ask's field, not sent, with --ai)
//            ask:<question>[|<follow-up>...] (with --ai; --full sets Scribe to Full) service:<form> (a Settings service form, e.g. service:embed)
//            keys (Account's API Keys) keys:new (its New API Key dialog) keys:scoped (that dialog with Add only and a notebook picked)
//            history:<title> (a note's History) history:<title>|open (the newest entry from an API key, opened)
//            fab:<title> (a note with its actions open) tidy:<title> (Tidy Up's preview, with --ai)
//            editai:<title>[|<instruction>] (Edit with AI asking, or its preview for that, with --ai)
//            prompt:<title>[|<prompt>] (an AI Prompt block at the end of the note, or writing that, with --ai)
//            newtask[:<chip>] (Tasks' New Task sheet, with a chip like "In 10 min" picked)
//            picktype:<title> (a note's type picker; note:<title> shows its property grid; settings:types)
//            view:<name> (a saved view as a table; "Bookshelf" is seeded; view:new is an unsaved one)
//            remind:<title>|<task> (a note's Reminder sheet for that task) alert (a reminder coming in on Tasks)
//            (default: home notebook:Kitchen note:Groceries account)
//   --phone | --desktop   viewport (default: both); --wide: a 1900px window (properties in a side panel)
//   --props-open          start with the properties summary opened (collapsed by default)
//   --dark | --light      color scheme (default: dark)
//   --oled [--accent <id>] the OLED style of Settings > Appearance (files get "-oled" in their names), with that accent
//   --ai                  stand-in AI services: summaries, embeddings and Ask
//   --out <dir>           where PNGs go (default: /tmp/gnotes-shots)
//   --offline             visit each screen, then stop the server and shoot them offline
// Env: CHROME (default /usr/bin/chromium).
import { spawn, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import puppeteer from "puppeteer-core";

const args = process.argv.slice(2);
const flag = (f) => args.includes(f);
const outIdx = args.indexOf("--out");
const out = outIdx >= 0 ? args[outIdx + 1] : "/tmp/gnotes-shots";
const screens = args.filter((a, i) => !a.startsWith("--") && args[i - 1] !== "--out" && args[i - 1] !== "--accent");
const targets = screens.length ? screens : ["home", "notebook:Kitchen", "note:Groceries", "account"];

// A minimal single-page PDF with a text layer (a valid xref), so a search can find its words.
function makePdf(text) {
  const objects = [];
  objects[1] = "<< /Type /Catalog /Pages 2 0 R >>";
  objects[2] = "<< /Type /Pages /Kids [3 0 R] /Count 1 >>";
  objects[3] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>";
  const stream = `BT /F1 24 Tf 72 720 Td (${text}) Tj ET`;
  objects[4] = `<< /Length ${stream.length} >>\nstream\n${stream}\nendstream`;
  objects[5] = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>";
  let pdf = "%PDF-1.4\n";
  const offsets = [0];
  for (let i = 1; i <= 5; i++) {
    offsets[i] = pdf.length;
    pdf += `${i} 0 obj\n${objects[i]}\nendobj\n`;
  }
  const xrefPos = pdf.length;
  pdf += "xref\n0 6\n0000000000 65535 f \n";
  for (let i = 1; i <= 5; i++) pdf += `${String(offsets[i]).padStart(10, "0")} 00000 n \n`;
  pdf += `trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${xrefPos}\n%%EOF\n`;
  return new TextEncoder().encode(pdf);
}
const viewports = flag("--wide") ? [["wide", { width: 1900, height: 900 }]] : [
  ...(flag("--desktop") ? [] : [["phone", { width: 390, height: 844, isMobile: true, hasTouch: true, deviceScaleFactor: 2 }]]),
  ...(flag("--phone") ? [] : [["desktop", { width: 1280, height: 800 }]]),
  ...(flag("--tablet") ? [["tablet", { width: 820, height: 1180, hasTouch: true }]] : []),
];
const scheme = flag("--light") ? "light" : "dark";
// Settings > Appearance, as this device would have saved it.
const oled = flag("--oled");
const accentIdx = args.indexOf("--accent");
const accent = accentIdx >= 0 ? args[accentIdx + 1] : null;
const offline = flag("--offline");

const root = resolve(import.meta.dirname, "../..");
const bin = join(root, "target/debug/gnotes-server");
const data = mkdtempSync(join(tmpdir(), "gnotes-shot-"));
const port = 19000 + Math.floor(Math.random() * 1000);
const base = `http://127.0.0.1:${port}`;
const env = { ...process.env, GNOTES_DATA_DIR: data, GNOTES_BIND: `127.0.0.1:${port}`, GNOTES_WEB_DIR: join(root, "web/dist") };
// --ai: stand-in summary, embeddings and chat services, so search by meaning and Ask have something to show.
// Embeddings know a few topics ("dairy" lands on milk); the chat model answers Ask from the notes it's
// given, streamed a few words at a time.
let ai;
if (flag("--ai")) {
  const topics = [
    ["milk", "dairy", "eggs", "cheese", "bread", "groceries", "breakfast", "buy"],
    ["rice", "beans", "flour", "pantry", "staples", "dry", "cook"],
    ["npm", "build", "code", "console", "run", "script", "program"],
  ];
  // Topic words weigh in on their topic; any other word is its own (hashed) direction.
  const embedding = (text) => {
    const v = new Array(3 + 64).fill(0);
    for (const w of text.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter(Boolean)) {
      const t = topics.findIndex((words) => words.includes(w));
      if (t >= 0) v[t] += 3;
      else v[3 + ([...w].reduce((h, c) => (h * 31 + c.charCodeAt(0)) >>> 0, 7) % 64)] += 1;
    }
    return v;
  };
  ai = createServer((req, res) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      res.setHeader("content-type", "application/json");
      const body = chunks.length ? JSON.parse(Buffer.concat(chunks).toString()) : {};
      if (req.url.endsWith("/embeddings")) {
        res.end(JSON.stringify({ data: body.input.map((t, index) => ({ index, embedding: embedding(t) })) }));
      } else if (req.url.endsWith("/chat/completions")) {
        const [first] = body.messages;
        const last = body.messages.at(-1).content;
        if (first.role === "system") {
          const users = body.messages.filter((m) => m.role === "user").map((m) => m.content);
          const asked = users.at(-1);
          const call = (calls) =>
            res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: "", tool_calls: calls.map(([name, args], i) => ({ id: `call_${i}`, type: "function", function: { name, arguments: JSON.stringify(args) } })) } }] }));
          const acted = body.messages.some((m) => m.role === "tool");
          // Scribe, asked for emojis: renames each top-level notebook it was shown, then says so.
          if (body.tools?.length && /emoji/i.test(asked)) {
            if (acted) return void res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: "Added an emoji to each of your top notebooks." } }] }));
            const emoji = { Home: "🏠", Personal: "👤" };
            const tops = [...first.content.matchAll(/^- ([^/\n(]+?)(?: \(view only\))?$/gm)].map((m) => m[1]).filter((n) => emoji[n]);
            return call(tops.map((n) => ["rename_notebook", { notebook: n, name: `${emoji[n]} ${n}` }]));
          }
          // Scribe searches first: the conversation's first question plus the follow-up.
          if (body.tools?.length && !acted) return call([["search_notes", { query: users.length > 1 ? `${users[0]} ${asked}` : asked }]]);
          // Ask: a sentence for each note it knows, cited by its number.
          const lines = { Groceries: "You still need milk, eggs and bread", Pantry: "Rice, beans and flour are in the pantry" };
          const known = body.tools?.length
            ? body.messages.filter((m) => m.role === "tool").flatMap((m) => JSON.parse(m.content).notes ?? []).map((n) => [n.n, n.title])
            : [...first.content.matchAll(/^\[(\d+)\] (\w+)$/gm)].map((m) => [m[1], m[2]]);
          const said = known.filter(([, t]) => lines[t]).map(([n, t]) => `${lines[t]} [${n}].`);
          res.setHeader("content-type", "text/event-stream");
          for (const text of (said.join(" ") || "NO_ANSWER").match(/.{1,8}/g)) {
            res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: text } }] })}\n\n`);
          }
          res.end("data: [DONE]\n\n");
          return;
        }
        // Edit with AI: every line after the title becomes a bullet, and action items go at the end.
        const edit = last.match(/^The instruction: (.*)\n\nThe note:\n\n([\s\S]*)$/m);
        if (edit) {
          const [first, ...rest] = edit[2].split("\n");
          const items = rest.filter((l) => l.trim()).map((l) => `- ${l.replace(/^\s*([-*]|\d+\.)\s+(\[[ x]\]\s+)?/, "")}`);
          const content = [first, "", ...items, "", "## Action items", "", "- [ ] Go shopping on Saturday"].join("\n");
          res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] }));
          return;
        }
        // The AI Prompt block: a few lines that fit a grocery list, slowly, so the shot catches it writing.
        if (last.includes("<<WRITE HERE>>")) {
          const content = "- Olive oil\n- Coffee beans\n- Butter";
          setTimeout(() => res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] })), 4000);
          return;
        }
        // Tidy Up: a title mark, a heading, and plain lines as bullets.
        const [, note] = last.split("The note:\n\n");
        if (note !== undefined) {
          const [first, ...rest] = note.split("\n");
          const items = rest.map((l) => (!l.trim() || /^\s*([-*]|\d+\.|```)/.test(l) ? l : `- ${l}`));
          const content = [first.startsWith("#") ? first : `# ${first}`, "", "## To buy", "", ...items].join("\n");
          res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] }));
          return;
        }
        // A follow-up stands on its own as the first question plus the follow-up.
        const followUp = last.split("\nLast message: ");
        const content =
          followUp.length === 2
            ? `${followUp[0].split("\n").find((l) => l.startsWith("User: ")).slice(6)} ${followUp[1]}`
            : "A shopping list.\n\n## Key points\n- Milk, eggs and bread";
        res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] }));
      } else res.end(JSON.stringify({ data: [] }));
    });
  }).listen(port + 1, "127.0.0.1");
  const url = `http://127.0.0.1:${port + 1}/v1`;
  Object.assign(env, { GNOTES_EMBED_URL: url, GNOTES_EMBED_MODEL: "stub-embed", GNOTES_SUMMARY_URL: url, GNOTES_SUMMARY_MODEL: "stub-chat" });
}
for (const [name, display, admin] of [["alice", "Alice", ["--admin"]], ["bob", "Bob", []]]) {
  const r = spawnSync(bin, ["create-user", name, "--display-name", display, ...admin], { env: { ...env, GNOTES_PASSWORD: "password123" } });
  if (r.status !== 0) throw new Error(`create-user ${name}: ${r.stderr}`);
}
const server = spawn(bin, [], { env, stdio: "ignore" });
const settle = (ms = 500) => new Promise((r) => setTimeout(r, ms));

async function login(page) {
  for (let i = 0; i < 50; i++) {
    try {
      if ((await fetch(`${base}/api/health`)).ok) break;
    } catch {}
    await settle(100);
  }
  await page.goto(base);
  await page.type("input[name=username]", "alice");
  await page.type("input[name=password]", "password123");
  await page.click("button[type=submit]");
  await page.waitForSelector("nav");
}

/** Notebooks Home › Kitchen and Home › Garage, two loose notes, a note in Kitchen, Home and Groceries shared with Bob, and a note and notebook in the trash. */
async function seed(page) {
  const ids = await page.evaluate(async () => {
    const post = (path, body) =>
      fetch(`/api${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) }).then((r) => r.json());
    const home = (await post("/notebooks", { name: "Home", parent_id: null })).id;
    const kitchen = (await post("/notebooks", { name: "Kitchen", parent_id: home })).id;
    const garage = (await post("/notebooks", { name: "Garage", parent_id: home })).id;
    const personal = (await post("/notebooks", { name: "Personal", parent_id: null })).id;
    await post("/shares", { resource_type: "notebook", resource_id: home, username: "bob", role: "editor" });
    return { kitchen, garage, personal };
  });
  // Note text only exists through the editor, so type it in.
  const write = async (hash, text) => {
    await page.evaluate((h) => (location.hash = h), hash);
    await settle(300);
    await page.click(".pane.list header button[aria-label='New Note']");
    await page.waitForSelector(".cm-content[contenteditable=true]");
    await page.keyboard.type(text);
    await settle(600);
  };
  // Lists continue on Enter, so only the first item gets its marker.
  await write("#/", "# Groceries\nmilk\n- [ ] eggs\nbread");
  // Tasks with due dates, one late and one today, for the Tasks tab.
  const day = (n) => {
    const d = new Date(Date.now() + n * 864e5);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
  };
  await write(`#/nb/${ids.garage}`, `# Garage\nThe door sticks when it's cold.\n- [ ] Call about the door quote @${day(-2)}\nBuy a furnace filter @${day(0)}\nHang the bike hooks @${day(4)}`);
  // Reminders: one in minutes, one within the hour, and repeats.
  const at = (minutes) => {
    const d = new Date(Date.now() + minutes * 6e4);
    const p = (n) => String(n).padStart(2, "0");
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  };
  await write(`#/nb/${ids.kitchen}`, `# Remodel\n- [ ] Order tile samples @${day(0)}\nPick cabinet hardware @${day(5)}\nWater the herbs @${day(1)} 08:00 every day`);
  await write(
    `#/nb/${ids.personal}`,
    `# Errands\n- [ ] Renew the passport @${day(10)}\nReturn the library books\nCall the dentist @${at(38)}\nTake the laundry out @${at(9)}\nTake out recycling @${day(2)} 19:00 every week`,
  );
  await write(`#/nb/${ids.kitchen}`, "# Pantry\nrice, beans, flour\nRestock from [the co-op](https://example.com/co-op) or https://example.org/bulk");
  // Code blocks: one labeled, one left for the guesser.
  await write("#/", '# Snippets\nRun this first:\n```bash\nnpm run build\n```\nThen:\n```\n// say hi\nconst greet = (name) => `Hello ${name}`;\nconsole.log(greet("Ada"), 42);\n```\nAnd Lua:\n```\nlocal M = {}\nfunction M.setup(opts)\nfor k, v in pairs(opts) do print(k, v) end\nend\nreturn M\n```\nDone.');
  await write("#/", "# Old packing list\nsocks");
  // A note with a photo and a file, so a shot shows a file chip next to a photo.
  await page.evaluate((h) => (location.hash = h), "#/");
  await settle(300);
  await page.click(".pane.list header button[aria-label='New Note']");
  await page.waitForSelector(".cm-content[contenteditable=true]");
  await page.keyboard.type("# Files\n");
  await settle(400);
  const attIds = await page.evaluate(async (pdfBytes) => {
    const noteId = location.hash.split("/note/")[1];
    const up = (name, mime, file) => {
      const f = new FormData();
      f.append("note_id", noteId);
      f.append("file", file, name);
      return fetch("/api/attachments", { method: "POST", body: f }).then((r) => r.json());
    };
    // A real 120x90 image, so the photo embed is clearly visible in the shot.
    const cv = document.createElement("canvas");
    cv.width = 120;
    cv.height = 90;
    const ctx = cv.getContext("2d");
    ctx.fillStyle = "#7a6cf5";
    ctx.fillRect(0, 0, 120, 90);
    const blob = await new Promise((r) => cv.toBlob(r, "image/png"));
    const [photo, pdf] = await Promise.all([
      up("photo.png", "image/png", new File([blob], "photo.png", { type: "image/png" })),
      up("manual.pdf", "application/pdf", new File([new Uint8Array(pdfBytes)], "manual.pdf", { type: "application/pdf" })),
    ]);
    return [photo.id, pdf.id];
  }, Array.from(makePdf("The dishwasher warranty lasts two years.")));
  await page.keyboard.type(`![Photo](att:${attIds[0]})\n[manual.pdf](att:${attIds[1]})`);
  await settle(600);
  await page.evaluate(() => document.activeElement?.blur());
  // Wait for the PDF's text to be extracted and indexed, so a search finds it by a word only in the PDF.
  await page.waitForFunction(async () => (await fetch("/api/search?q=warranty").then((r) => r.json())).results.length > 0, { timeout: 15000, polling: 500 });
  // The notes are embedded a few seconds after typing stops.
  if (flag("--ai")) {
    await page.waitForFunction(async () => (await fetch("/api/search/meaning?q=dairy").then((r) => r.json())).results.length > 0, { timeout: 20000, polling: 500 });
  }
  // API keys for the Account screen, and an agent adding a line to Pantry for its History.
  await page.evaluate(async () => {
    const json = { "content-type": "application/json" };
    const tree = await fetch("/api/tree").then((r) => r.json());
    const nb = (name) => tree.notebooks.find((n) => n.name === name)?.id ?? null;
    const make = async (name, scope, notebook_id) => {
      let r = await fetch("/api/me/keys", { method: "POST", headers: json, body: JSON.stringify({ name, scope, notebook_id }) });
      // A server from before Add only and notebook limits: the closest key it has.
      if (!r.ok) r = await fetch("/api/me/keys", { method: "POST", headers: json, body: JSON.stringify({ name, scope: "write" }) });
      return (await r.json()).token;
    };
    await make("Backup script", "read", null);
    const coding = await make("Coding agent", "write", null);
    // A Book and a Recipe with their properties, for the typed-note screens.
    await fetch("/api/types/starter", { method: "POST", headers: json, body: "{}" });
    const typed = (body) => fetch("/api/v1/notes", { method: "POST", headers: { ...json, authorization: `Bearer ${coding}` }, body: JSON.stringify(body) });
    await typed({ notebook_id: nb("Personal"), text: "# The Overstory\n\nNine strangers, each summoned by trees.", type: "Book", properties: { Author: "Richard Powers", Status: "Reading", Rating: 4, Started: "2026-11-12" } });
    await typed({ notebook_id: nb("Personal"), text: "# Piranesi\n\nThe House, its halls and its tides.", type: "Book", properties: { Author: "Susanna Clarke", Status: "Reading" } });
    const shelf = [
      ["The Count of Monte Cristo", "Alexandre Dumas", "Done", 5, "2026-09-02"],
      ["Braiding Sweetgrass", "Robin Wall Kimmerer", "Done", 5, "2026-10-08"],
      ["Piranesi 2: The Halls", "Susanna Clarke", "Reading", null, "2026-12-01"],
      ["Project Hail Mary", "Andy Weir", "Done", 4, "2026-07-19"],
      ["The Left Hand of Darkness", "Ursula K. Le Guin", "To read", null, null],
      ["A Gentleman in Moscow", "Amor Towles", "Done", 3, "2026-05-30"],
    ];
    for (const [t, a, st, r, d] of shelf) {
      await typed({ notebook_id: nb("Personal"), text: `# ${t}\n\nNotes.`, type: "Book", properties: { Author: a, Status: st, ...(r ? { Rating: r } : {}), ...(d ? { Started: d } : {}) } });
    }
    await typed({ notebook_id: nb("Kitchen"), text: "# Shakshuka\n\nSimmer the tomatoes, then the eggs.", type: "Recipe", properties: { Time: 25, Serves: 4, Source: "Grandma", "Last made": "2026-11-30" } });
    // A saved view of Books, best first, for the view screens.
    const types = (await (await fetch("/api/types", { headers: json })).json()).types;
    const book = types.find((t) => t.name === "Book");
    const pid = (n) => book.properties.find((p) => p.name === n)?.id;
    await fetch("/api/views", { method: "POST", headers: json, body: JSON.stringify({ name: "Bookshelf", query: { type_id: book.id, where: [], sort: [{ field: pid("Rating"), dir: "desc" }] }, layout: { kind: "table", columns: [pid("Author"), pid("Status"), pid("Rating"), pid("Started"), "tags"] } }) });
    // The same books as a board by Status, for the board screens.
    await fetch("/api/views", { method: "POST", headers: json, body: JSON.stringify({ name: "All books", query: { type_id: book.id, where: [], sort: [{ field: pid("Rating"), dir: "desc" }] }, layout: { kind: "board", columns: [], group_by: pid("Status") } }) });
    // A car and a service that points at it, for the relationship screens.
    const carRes = await typed({ notebook_id: nb("Personal"), text: "# Audi TT\n\nThe daily." });
    const car = await carRes.json().catch(() => ({}));
    await typed({ notebook_id: nb("Personal"), text: "# Timing belt and water pump\n\nDone at the garage.", type: "Car service", properties: { Date: "2026-11-20", Odometer: 84200, Cost: 640, "Belongs to": car.id ?? null } });
    const hermes = await make("Hermes", "add", nb("Kitchen"));
    await make("Recipe clipper", "add", nb("Kitchen"));
    await make("Kitchen display", "read", nb("Kitchen"));
    const pantry = tree.notes.find((n) => n.title === "Pantry").id;
    await new Promise((r) => setTimeout(r, 800));
    await fetch(`/api/v1/notes/${pantry}/append`, { method: "POST", headers: { ...json, authorization: `Bearer ${hermes}` }, body: JSON.stringify({ text: "- Oats\n- Lentils" }) });
  });
  await page.evaluate(async () => {
    const tree = await fetch("/api/tree").then((r) => r.json());
    const del = (path) => fetch(`/api${path}`, { method: "DELETE" });
    await del(`/notes/${tree.notes.find((n) => n.title === "Old packing list").id}`);
    const groceries = tree.notes.find((n) => n.title === "Groceries").id;
    await fetch("/api/shares", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ resource_type: "note", resource_id: groceries, username: "bob", role: "viewer" }) });
    // A shopping list is a list, not tasks, so it stays out of Tasks.
    await fetch(`/api/notes/${groceries}`, { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify({ hide_tasks: true }) });
    const old = await fetch("/api/notebooks", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ name: "Archive", parent_id: null }) }).then((r) => r.json());
    await del(`/notebooks/${old.id}`);
  });
}

let tree;
let views;

async function go(page, target) {
  const [kind, ...rest] = target.split(":");
  const arg = rest.join(":");
  // Offline there's no /tree to ask, so the last one fetched online names the screens.
  tree = offline && tree ? tree : await page.evaluate(() => fetch("/api/tree").then((r) => r.json()));
  views = offline && views ? views : await page.evaluate(() => fetch("/api/views").then((r) => r.json()).then((v) => v.views ?? v));
  const hash = {
    home: "#/",
    recent: "#/all",
    tasks: "#/tasks",
    shared: "#/shared",
    account: "#/settings",
    trash: "#/trash",
    search: "#/",
    ask: "#/ask",
    find: "#/ask",
    service: "#/settings/ai",
    keys: "#/settings/keys",
    settings: `#/settings/${arg}`,
    notebook: `#/nb/${tree.notebooks.find((n) => n.name === arg)?.id}`,
    note: `#/note/${tree.notes.find((n) => n.title === arg)?.id}`,
    edit: `#/note/${tree.notes.find((n) => n.title === arg)?.id}`,
    fab: `#/note/${tree.notes.find((n) => n.title === arg)?.id}`,
    tidy: `#/note/${tree.notes.find((n) => n.title === arg)?.id}`,
    editai: `#/note/${tree.notes.find((n) => n.title === arg.split("|")[0])?.id}`,
    prompt: `#/note/${tree.notes.find((n) => n.title === arg.split("|")[0])?.id}`,
    newtask: "#/tasks",
    remind: `#/note/${tree.notes.find((n) => n.title === arg.split("|")[0])?.id}`,
    history: `#/note/${tree.notes.find((n) => n.title === arg.split("|")[0])?.id}`,
    view: `#/view/${views.find((v) => v.name === arg)?.id ?? "new"}`,
    picktype: `#/note/${tree.notes.find((n) => n.title === arg)?.id}`,
    alert: "#/tasks",
  }[kind];
  if (!hash || hash.endsWith("undefined")) throw new Error(`unknown screen ${target}`);
  if ((kind === "find" || (kind === "ask" && arg)) && !flag("--ai")) throw new Error(`${target} needs --ai: without it Ask has no field to type in`);
  // No dialog left over from the screen before.
  if (await page.$("dialog")) {
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => !document.querySelector("dialog"));
  }
  // Nor open note actions or an AI Prompt block.
  if (await page.$("[role=menuitem], .cm-ai-prompt")) {
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => !document.querySelector("[role=menuitem], .cm-ai-prompt"));
  }
  await page.evaluate((h) => (location.hash = h), hash);
  if (kind === "search") {
    await page.waitForSelector(".pane.list .search input");
    // Start from an empty field, whatever the screen before left.
    await page.$eval(".pane.list .search input", (el) => el.select());
    await page.keyboard.press("Backspace");
    await page.type(".pane.list .search input", arg);
  }
  // Without --ai, Ask has no field: the page says it isn't set up, and that's the shot.
  if ((kind === "ask" || kind === "find") && flag("--ai")) {
    // --full: Scribe at its Full level, so it can rename and move.
    if (flag("--full"))
      await page.evaluate(() => fetch("/api/me/scribe", { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify({ access: "full" }) }));
    // Start from a new conversation and an empty field, whatever the screen before left.
    await page.waitForSelector(".pane.list .composer input");
    if (await page.$(".pane.list .new-chat")) await page.click(".pane.list .new-chat");
    await page.$eval(".pane.list .composer input", (el) => el.select());
    await page.keyboard.press("Backspace");
  }
  if (kind === "find") await page.type(".pane.list .composer input", arg);
  // Shot as you'd see it with the keyboard down.
  if (kind === "ask" || kind === "find") await page.evaluate(() => document.activeElement?.blur());
  if (kind === "ask" && arg) {
    // The question, then each follow-up after "|" once the answer before it is done.
    const done = (n) =>
      page.waitForFunction((n) => document.querySelectorAll(".pane.list .turn").length === n && !document.querySelector(".pane.list .turn[aria-busy=true]"), { timeout: 8000 }, n);
    for (const [i, text] of arg.split("|").entries()) {
      await page.type(".pane.list .composer input", text);
      await page.keyboard.press("Enter");
      await done(i + 1);
    }
  }
  if (kind === "account" && arg) {
    // account:<group>: that group's title at the top, e.g. account:Scribe.
    await page.waitForFunction((t) => [...document.querySelectorAll(".group-title")].some((h) => h.textContent.trim() === t), {}, arg);
    await page.evaluate((t) => [...document.querySelectorAll(".group-title")].find((h) => h.textContent.trim() === t).scrollIntoView({ block: "start" }), arg);
  }
  if (kind === "service") {
    await page.waitForSelector(`.service.${arg}`);
    await page.evaluate((name) => document.querySelector(`.service.${name}`).scrollIntoView({ block: "center" }), arg);
  }
  if (kind === "keys") {
    await page.waitForSelector(".keys");
    await page.evaluate(() => document.querySelector(".keys").scrollIntoView({ block: "center" }));
    if (arg === "new" || arg === "scoped") {
      await page.evaluate(() => [...document.querySelectorAll(".keys button")].find((b) => b.textContent.includes("New API Key")).click());
      await page.waitForSelector("#new-key input");
    }
    // keys:scoped: named, Add only, limited to Kitchen.
    if (arg === "scoped") {
      await page.type("#new-key input", "Hermes");
      await page.evaluate(() => document.querySelector("#new-key input[name=scope][value=add]").click());
      await page.evaluate(() => document.querySelector("#new-key input[name=where]:not(:checked)").click());
      await page.waitForSelector("#new-key select");
      await page.select("#new-key select", await page.evaluate(() => [...document.querySelectorAll("#new-key option")].find((o) => o.textContent.trim() === "Kitchen").value));
    }
  }
  // Typing: the cursor in the note, with the format bar (on phones, the keyboard bar) up.
  // The note's actions: the floating button on phones, the headerbar's ⋮ menu on wide screens.
  if (kind === "fab" || kind === "tidy" || kind === "editai" || kind === "history") {
    await page.waitForSelector(".editor button[aria-label='Note actions'], .editor header button[aria-label='More']");
    await settle(300);
    await page.click(".editor button[aria-label='Note actions'], .editor header button[aria-label='More']");
    await page.waitForSelector("[role=menuitem]");
  }
  // A note's type picker, opened from its chip.
  if (kind === "picktype") {
    await page.waitForSelector(".type-chip");
    await settle(300);
    await page.click(".type-chip");
    await settle(500);
  }
  const action = (label) => page.evaluate((l) => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.includes(l)).click(), label);
  if (kind === "history") {
    await action("History");
    await page.waitForSelector("dialog .boxed-list .row");
    if (arg.split("|")[1] === "open") {
      await page.evaluate(() => document.querySelectorAll("dialog .boxed-list .row")[1].click());
      await page.waitForSelector("dialog .version-text");
    }
  }
  if (kind === "tidy") {
    await action("Tidy Up");
    await page.waitForSelector("dialog .tidy-page .cm-content", { timeout: 8000 });
  }
  if (kind === "editai") {
    await action("Edit with AI");
    await page.waitForSelector("dialog .ai-ask input");
    const [, instruction] = arg.split("|");
    if (instruction) {
      await page.type("dialog .ai-ask input", instruction);
      await page.keyboard.press("Enter");
      await page.waitForSelector("dialog .tidy-page .cm-content", { timeout: 8000 });
    }
  }
  // The AI Prompt block, from the "/" menu on a new line at the end of the note.
  if (kind === "prompt") {
    await page.waitForSelector(".cm-content[contenteditable=true]");
    await settle(300);
    await page.click(".cm-content");
    await page.keyboard.down("Control");
    await page.keyboard.press("End");
    await page.keyboard.up("Control");
    await page.keyboard.press("Enter");
    await page.keyboard.type("/ai");
    await page.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent.includes("AI Prompt"));
    await settle(150);
    await page.keyboard.press("Enter");
    await page.waitForFunction(() => document.activeElement?.closest(".cm-ai-prompt"));
    const [, prompt] = arg.split("|");
    if (prompt) {
      await page.keyboard.type(prompt);
      await page.keyboard.press("Enter");
      await page.waitForSelector(".cm-ai-prompt.busy");
    }
  }
  if (kind === "edit") {
    await page.waitForSelector(".cm-content[contenteditable=true]");
    await page.click(".cm-content");
  }
  if (kind === "newtask") {
    await page.waitForSelector("button[aria-label='New task']");
    await settle(300);
    await page.click("section header button[aria-label='New task']");
    await page.waitForSelector("dialog input");
    await page.type("dialog input", "Take the laundry out");
    if (arg) await page.evaluate((label) => [...document.querySelectorAll("dialog .chip")].find((c) => c.textContent.trim() === label)?.click(), arg);
  }
  if (kind === "remind") {
    const [, task] = arg.split("|");
    await page.waitForSelector(".cm-content[contenteditable=true]");
    await settle(400);
    await page.evaluate((task) => {
      const line = [...document.querySelectorAll(".cm-line")].find((l) => l.textContent.includes(task));
      line?.querySelector(".cm-due")?.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true }));
    }, task);
    await page.waitForSelector("dialog .chip");
  }
  if (kind === "alert") {
    await page.evaluate(async () => {
      const d = new Date(Date.now() - 6e4);
      const p = (n) => String(n).padStart(2, "0");
      const due = `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
      await fetch("/api/tasks", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ text: "Move the car", due, time: `${p(d.getHours())}:${p(d.getMinutes())}` }) });
    });
    await page.waitForSelector(".reminder-alert", { timeout: 10000 });
  }
  await settle();
}

let browser;
try {
  mkdirSync(out, { recursive: true });
  browser = await puppeteer.launch({ executablePath: process.env.CHROME ?? "/usr/bin/chromium", args: ["--no-sandbox", "--disable-gpu"] });
  const seeder = await browser.newPage();
  await seeder.setViewport({ width: 1280, height: 800 });
  await login(seeder);
  await seed(seeder);
  const cookies = await seeder.browserContext().cookies();
  const pages = [];
  for (const [name, viewport] of viewports) {
    const page = await browser.newPage();
    await page.browserContext().setCookie(...cookies);
    await page.setViewport(viewport);
    if (flag("--props-open")) await page.evaluateOnNewDocument(() => localStorage.setItem("gnotes.props-open", "1"));
    await page.emulateMediaFeatures([{ name: "prefers-color-scheme", value: scheme }]);
    if (oled) await page.evaluateOnNewDocument((a) => (localStorage.setItem("gnotes.style", "oled"), a && localStorage.setItem("gnotes.accent", a)), accent);
    await page.goto(base);
    await page.waitForSelector("nav");
    pages.push([name, page]);
  }
  if (offline) {
    // Opening each screen once saves its notes on the device; then the server goes away.
    for (const [, page] of pages) for (const target of targets) await go(page, target);
    await settle(1200);
    server.kill();
    await settle(1500);
  }
  for (const [name, page] of pages) {
    // Only the tab in front can be shot.
    await page.bringToFront();
    for (const target of targets) {
      await go(page, target);
      const file = join(out, `${name}-${oled ? `oled${accent ? "-" + accent : ""}-` : ""}${scheme}${offline ? "-offline" : ""}-${target.replace(/[^a-z0-9]+/gi, "-").toLowerCase()}.png`);
      await page.screenshot({ path: file });
      console.log(file);
    }
    await page.close();
  }
} finally {
  await browser?.close();
  server.kill();
  ai?.close();
  rmSync(data, { recursive: true, force: true });
}
