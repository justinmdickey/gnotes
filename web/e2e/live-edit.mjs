// Two browsers, two accounts, one note: sharing, live edits and remote cursors.
// Usage: npm run build && cargo build -p gnotes-server && node e2e/live-edit.mjs
// Env: CHROME (default /usr/bin/chromium), SHOTS (directory for screenshots, optional).
import { spawn, spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { createHash } from "node:crypto";

// A minimal single-page PDF with a text layer (a valid xref), for the PDF-text check.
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
import { createServer } from "node:http";
import net from "node:net";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import puppeteer from "puppeteer-core";

const root = resolve(import.meta.dirname, "../..");
const bin = join(root, "target/debug/gnotes-server");
const data = mkdtempSync(join(tmpdir(), "gnotes-e2e-"));
const port = 18000 + Math.floor(Math.random() * 1000);
const base = `http://127.0.0.1:${port}`;
// A stand-in speech-to-text service: answers every transcription request the same way.
// It's also the chat model: a photo always reads as a short shopping list, a note (text only)
// summarizes to a fixed summary, and a question (Ask) gets a one-line answer citing note [1],
// streamed a few characters at a time, each a moment later. A follow-up is rewritten as the first
// question plus the follow-up. Tidy Up adds a heading and makes plain lines bullets. Edit with AI
// drops the note's last line and says what it was asked at the end. The AI Prompt block gets two
// bullets in a ```markdown fence, or fails when asked to "break". And the embedding model: dairy words land together; any other word is its own
// direction (hashed), so texts only come close when they share a word or are both about dairy.
const whisper = createServer((req, res) => {
  const chunks = [];
  req.on("data", (c) => chunks.push(c));
  req.on("end", () => {
    res.setHeader("content-type", "application/json");
    if (req.url.endsWith("/chat/completions")) {
      const body = JSON.parse(Buffer.concat(chunks).toString());
      const photo = Array.isArray(body.messages[0].content);
      const last = body.messages.at(-1).content;
      // Scribe's tool loop: a question that makes a note gets one create_note call, once.
      const all = body.messages.map((m) => (typeof m.content === "string" ? m.content : "")).join(" ");
      if (!body.messages.some((m) => m.role === "tool") && Array.isArray(body.tools) && body.tools.length && all.includes("Make a note called E2E Scribe Note")) {
        setTimeout(() =>
          res.end(
            JSON.stringify({
              choices: [
                {
                  message: {
                    role: "assistant",
                    content: null,
                    tool_calls: [{ id: "call_1", type: "function", function: { name: "create_note", arguments: JSON.stringify({ text: "E2E Scribe Note\n- Milk" }) } }],
                  },
                },
              ],
            }),
          ),
        );
        return;
      }
      // Scribe, asked for an emoji on a notebook, renames it, once, without searching.
      const users = body.messages.filter((m) => m.role === "user").map((m) => m.content);
      if (!body.messages.some((m) => m.role === "tool") && body.tools?.some((t) => t.function.name === "rename_notebook") && users.at(-1).includes("emoji to E2E Shelf")) {
        const call = { id: "call_rename", type: "function", function: { name: "rename_notebook", arguments: JSON.stringify({ notebook: "E2E Shelf", name: "📚 E2E Shelf" }) } };
        return void res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: null, tool_calls: [call] } }] }));
      }
      if (body.messages.some((m) => m.role === "tool") && users.at(-1).includes("emoji to E2E Shelf")) {
        return void res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: "Renamed it." } }] }));
      }
      // Scribe searches first: the conversation's first question plus the follow-up.
      if (Array.isArray(body.tools) && body.tools.length && !body.messages.some((m) => m.role === "tool")) {
        const query = users.length > 1 ? `${users[0]} ${users.at(-1)}` : users.at(-1);
        const call = { id: "call_search", type: "function", function: { name: "search_notes", arguments: JSON.stringify({ query }) } };
        return void res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: null, tool_calls: [call] } }] }));
      }
      if (body.messages[0].role === "system") {
        const content = users.at(-1).includes("cheese") ? "Cheese is on your list too [1]." : "You have milk and cheese on your list [1].";
        res.setHeader("content-type", "text/event-stream");
        const pieces = content.match(/.{1,6}/g).map((text) => `data: ${JSON.stringify({ choices: [{ delta: { content: text } }] })}\n\n`);
        let i = 0;
        const next = () => (i < pieces.length ? (res.write(pieces[i++]), setTimeout(next, 60)) : res.end("data: [DONE]\n\n"));
        setTimeout(next, 800);
        return;
      }
      const edit = !photo && last.match(/^The instruction: (.*)\n\nThe note:\n\n([\s\S]*)$/m);
      if (edit) {
        const content = `${edit[2].split("\n").slice(0, -1).join("\n")}\n\nEdited: ${edit[1]}`;
        setTimeout(() => res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] })), 800);
        return;
      }
      if (!photo && last.includes("<<WRITE HERE>>")) {
        const request = last.match(/^The request: (.*)$/m)[1];
        if (request.includes("break")) {
          res.statusCode = 500;
          return void res.end("{}");
        }
        const content = "```markdown\n- Olive oil\n- Coffee beans\n```";
        setTimeout(() => res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] })), 800);
        return;
      }
      // Tidy Up: a heading under the title, and plain lines outside code as bullets.
      const [, note] = photo ? [] : last.split("The note:\n\n");
      if (note !== undefined) {
        let code = false;
        const [first, ...rest] = note.split("\n");
        const lines = rest.map((l) => {
          if (l.startsWith("```")) code = !code;
          return code || l.startsWith("```") || !l.trim() || /^\s*([-*#>|!]|\d+\.)/.test(l) ? l : `- ${l}`;
        });
        const content = ["<think>Tidying.</think>", first, "", "## To buy", "", ...lines].join("\n");
        setTimeout(() => res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] })), 800);
        return;
      }
      const followUp = !photo && last.split("\nLast message: ");
      const content = photo
        ? "SHOPPING LIST\nOat milk"
        : followUp.length === 2
          ? `${followUp[0].split("\n").find((l) => l.startsWith("User: ")).slice(6)} ${followUp[1]}`
          : "Things to buy this week.\n\n## Key points\n- **Milk** and eggs\n\n## Action items\n- [ ] Buy bread";
      setTimeout(() => res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content } }] })), 800);
    } else if (req.url.endsWith("/embeddings")) {
      const dairy = ["milk", "dairy", "cheese", "butter", "yogurt"];
      const embed = (t) => {
        const v = new Array(65).fill(0);
        for (const w of t.toLowerCase().split(/\W+/).filter(Boolean)) {
          if (dairy.includes(w)) v[0] += 3;
          else v[1 + ([...w].reduce((h, c) => (h * 31 + c.charCodeAt(0)) >>> 0, 7) % 64)] += 1;
        }
        return v;
      };
      const { input } = JSON.parse(Buffer.concat(chunks).toString());
      res.end(JSON.stringify({ data: input.map((t, index) => ({ index, embedding: embed(t) })) }));
    } else res.end(JSON.stringify({ text: "remember the milk" }));
  });
}).listen(port + 1, "127.0.0.1");
// A stand-in realtime speech-to-text service, speaking just enough websocket to stream a few words
// back while audio arrives and the full sentence when the recording is committed.
const realtime = createServer().listen(port + 2, "127.0.0.1");
realtime.on("upgrade", (req, sock) => {
  const accept = createHash("sha1").update(req.headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest("base64");
  sock.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
  const send = (obj) => {
    const data = Buffer.from(JSON.stringify(obj));
    const head = data.length < 126 ? Buffer.from([0x81, data.length]) : Buffer.from([0x81, 126, data.length >> 8, data.length & 255]);
    sock.write(Buffer.concat([head, data]));
  };
  const words = ["remember ", "the ", "milk "];
  let chunks = 0;
  let buf = Buffer.alloc(0);
  sock.on("error", () => {});
  sock.on("data", (d) => {
    buf = Buffer.concat([buf, d]);
    for (;;) {
      if (buf.length < 2) return;
      let len = buf[1] & 0x7f;
      let off = 2;
      if (len === 126) [len, off] = [buf.readUInt16BE(2), 4];
      else if (len === 127) [len, off] = [Number(buf.readBigUInt64BE(2)), 10];
      const mask = buf.subarray(off, off + 4);
      off += 4;
      if (buf.length < off + len) return;
      const payload = Buffer.from(buf.subarray(off, off + len)).map((b, i) => b ^ mask[i % 4]);
      const op = buf[0] & 0x0f;
      buf = buf.subarray(off + len);
      if (op === 8) return void sock.end();
      if (op !== 1) continue;
      const event = JSON.parse(payload.toString());
      if (event.type === "session.update") send({ type: "session.updated" });
      else if (event.type === "input_audio_buffer.append" && ++chunks % 4 === 0 && chunks / 4 <= words.length)
        send({ type: "conversation.item.input_audio_transcription.delta", delta: words[chunks / 4 - 1] });
      else if (event.type === "input_audio_buffer.commit")
        send({ type: "conversation.item.input_audio_transcription.completed", transcript: "Remember the milk and the eggs." });
    }
  });
});
const env = {
  ...process.env,
  GNOTES_DATA_DIR: data,
  GNOTES_BIND: `127.0.0.1:${port}`,
  GNOTES_WEB_DIR: join(root, "web/dist"),
};

function createUser(name, display) {
  const r = spawnSync(bin, ["create-user", name, "--display-name", display], { env: { ...env, GNOTES_PASSWORD: "password123" } });
  if (r.status !== 0) throw new Error(`create-user ${name}: ${r.stderr}`);
}
let server = spawn(bin, [], { env, stdio: "inherit" });

async function waitForServer() {
  for (let i = 0; i < 50; i++) {
    try {
      if ((await fetch(`${base}/api/health`)).ok) return;
    } catch {}
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error("server didn't start");
}

// A pass-through to the server, on its own port: Alice's page talks to the server through it, so
// the e2e can take just her offline (drop its connections) while the others keep reaching the
// server. Chrome's offline emulation alone can't close an open WebSocket, so this is the outage.
const port2 = port + 1000;
const base2 = `http://127.0.0.1:${port2}`;
let passthroughUp = true;
const passthroughSocks = new Set();
const passthrough = net.createServer((sock) => {
  if (!passthroughUp) return sock.destroy();
  const upstream = net.connect(port, "127.0.0.1");
  const pair = [sock, upstream];
  passthroughSocks.add(pair);
  const kill = (why) => {
    if (!passthroughSocks.has(pair)) return;
    passthroughSocks.delete(pair);
    sock.destroy();
    upstream.destroy();
  };
  sock.on("close", () => kill("sock-close"));
  sock.on("error", (e) => kill("sock-error:" + e.code));
  upstream.on("close", () => kill("up-close"));
  upstream.on("error", (e) => kill("up-error:" + e.code));
  sock.pipe(upstream);
  upstream.pipe(sock);
});
passthrough.listen(port2, "127.0.0.1");
function aliceOffline() {
  passthroughUp = false;
  for (const pair of passthroughSocks) pair[0].destroy();
}
function aliceOnline() {
  passthroughUp = true;
}

function check(cond, msg) {
  if (!cond) throw new Error(`FAILED: ${msg}`);
  console.log(`ok - ${msg}`);
}

// Dialogs animate out, so wait for them to leave before clicking what's underneath.
const closed = (page) => page.waitForFunction(() => !document.querySelector("dialog"));
// The phone tab bar slides in and out, so it counts as there only once it has its full height.
const tabbarSettled = (page) => page.waitForFunction(() => (document.querySelector(".tabbar")?.getBoundingClientRect().height ?? 0) >= 50);

/**
 * After a reload the app opens at once from what the device saved, then the server's answer re-lays the lists, so a click aimed
 * before that lands on whatever moved into its place. Waits until the page is connected and the sidebar's rows have stopped moving.
 */
async function reloaded(page) {
  await page.waitForSelector("nav .row");
  await page.waitForFunction(() => document.querySelector("nav footer")?.textContent.includes("Connected"), { timeout: 15000 });
  let last = "";
  let still = 0;
  for (let i = 0; i < 100 && still < 5; i++) {
    const now = await page.evaluate(() => [...document.querySelectorAll("nav .row")].map((r) => `${r.textContent.trim()}@${Math.round(r.getBoundingClientRect().top)}`).join("|"));
    still = now === last ? still + 1 : 0;
    last = now;
    await new Promise((r) => setTimeout(r, 100));
  }
}

/** Polls [fn] until it returns true; fails the run with [what] if it hasn't by the deadline. Waits on state, never on a fixed time. */
async function until(what, fn, timeout = 60000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    if (await fn()) return;
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`FAILED: timed out waiting for ${what}`);
}

const text = (page) => page.$eval(".cm-content", (el) => el.innerText);

/** The labels in the note's actions: a ⋮ menu in the header on wide screens, the floating button on phones. */
async function openNoteActions(page) {
  const trigger = ".editor header button[aria-label='More'], .editor button[aria-label='Note actions']";
  await page.waitForSelector(trigger);
  await page.click(trigger);
  await page.waitForSelector("[role=menuitem]");
  return page.evaluate(() => [...document.querySelectorAll("[role=menuitem]")].map((b) => b.textContent.trim()));
}

/** Picks one of the note's actions. */
async function noteAction(page, label) {
  await openNoteActions(page);
  await page.evaluate((l) => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.includes(l)).click(), label);
}

/** The note with a table and a kanban board, for screenshots. */
let plansId;

/** Sidebar rows lit as drop targets at the end of the last drag. */
let dragLit = [];

/** A real mouse drag from one element to another, the way HTML drag and drop sees it. */
async function dragTo(page, from, to, shot) {
  const box = async (sel) => (await page.waitForSelector(sel)).boundingBox();
  const a = await box(from);
  const b = await box(to);
  await page.mouse.move(a.x + a.width / 2, a.y + a.height / 2);
  await page.mouse.down();
  for (let i = 1; i <= 10; i++) await page.mouse.move(a.x + a.width / 2 + ((b.x - a.x) * i) / 10, a.y + a.height / 2 + ((b.y - a.y) * i) / 10);
  await page.mouse.move(b.x + 40, b.y + b.height / 2);
  await new Promise((r) => setTimeout(r, 100));
  if (shot && process.env.SHOTS) await page.screenshot({ path: join(process.env.SHOTS, `${shot}.png`) });
  dragLit = await page.evaluate(() => [...document.querySelectorAll("nav li.drop .label")].map((l) => l.textContent));
  await page.mouse.up();
}

async function login(browser, username) {
  const ctx = await browser.createBrowserContext();
  const page = await ctx.newPage();
  await page.setViewport({ width: 1280, height: 800 });
  page.on("pageerror", (e) => console.error(`[${username}] page error:`, e.message));
  await page.goto(base);
  await page.waitForSelector("input[name=username]");
  await page.type("input[name=username]", username);
  await page.type("input[name=password]", "password123");
  await page.click("button[type=submit]");
  await page.waitForSelector("nav");
  return page;
}

let browser;
try {
  await waitForServer();
  browser = await puppeteer.launch({
    executablePath: process.env.CHROME ?? "/usr/bin/chromium",
    // A fake microphone, allowed without a prompt, for the voice memo test.
    args: ["--no-sandbox", "--disable-gpu", "--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream"],
  });
  // A fresh server asks for its first account on the login screen; Alice makes it and is the admin.
  const alice = await (await browser.createBrowserContext()).newPage();
  await alice.setViewport({ width: 1280, height: 800 });
  alice.on("pageerror", (e) => console.error("[alice] page error:", e.message));
  await alice.goto(base2);
  await alice.waitForSelector("input[name=name]");
  await alice.type("input[name=name]", "Alice");
  check((await alice.$eval("input[name=username]", (el) => el.value)) === "alice", "first-run setup suggests a username from the name");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "first-run.png") });
  await alice.type("input[name=password]", "password123");
  await alice.click("button[type=submit]");
  await alice.waitForSelector("nav");
  check((await (await fetch(`${base}/api/auth/setup`)).json()).needed === false, "first-run setup makes the first account");

  // Alice writes a note and shares it with Bob.
  await alice.click(".list header button[aria-label='New Note']");
  await alice.waitForSelector(".cm-content[contenteditable=true]");
  await alice.click(".cm-content");
  await alice.keyboard.type("# Groceries\nmilk");
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "Groceries", { timeout: 5000 });
  check(true, "title follows the first line");

  // Undo and redo, from the keyboard and the format bar. A pause ends an undo step.
  const undoState = () => alice.evaluate(() => ["Undo", "Redo"].map((l) => document.querySelector(`.format button[aria-label=${l}]`).disabled).join(","));
  const press = async (...keys) => {
    for (const k of keys.slice(0, -1)) await alice.keyboard.down(k);
    await alice.keyboard.press(keys.at(-1));
    for (const k of keys.slice(0, -1).reverse()) await alice.keyboard.up(k);
  };
  /** Settings' pages: opens one from the main page, and goes back to it. */
  const settingsPage = async (name) => {
    await alice.waitForSelector(`[data-page=${name}]`);
    await alice.$eval(`[data-page=${name}]`, (b) => b.click());
    await alice.waitForFunction((n) => location.hash === `#/settings/${n}` && !document.querySelector("[data-page]"), {}, name);
  };
  const settingsBack = async () => {
    await alice.$eval(".settings-layer .back, .tab-page .back-icon", (b) => b.click());
    await alice.waitForSelector("[data-page=keys]");
  };
  const oats = (has) => alice.waitForFunction((has) => document.querySelector(".cm-content").innerText.includes("milk oats") === has && document.querySelector(".cm-content").innerText.includes("milk"), { timeout: 3000 }, has);
  await new Promise((r) => setTimeout(r, 1100));
  await alice.keyboard.type(" oats");
  await press("Control", "z");
  await oats(false);
  check(true, "Ctrl+Z takes back the last thing typed");
  await press("Control", "Shift", "Z");
  await oats(true);
  check(true, "Ctrl+Shift+Z redoes it");
  await press("Control", "z");
  await oats(false);
  await press("Control", "y");
  await oats(true);
  check(true, "Ctrl+Y redoes too");
  check((await undoState()) === "false,true", "with nothing undone, Redo is disabled");
  await alice.click(".format button[aria-label=Undo]");
  await oats(false);
  await alice.click(".format button[aria-label=Redo]");
  await oats(true);
  await alice.click(".format button[aria-label=Undo]");
  await oats(false);
  check((await undoState()) === "false,false", "the Undo and Redo buttons step through the same history");

  // Alone on the server, Share says so and makes inviting someone the main action.
  await alice.click("button[aria-label='Share']");
  await alice.waitForSelector("dialog .empty");
  check(
    await alice.evaluate(() => document.querySelector("dialog .empty").textContent.trim() === "No one else is on this server yet" && document.querySelector("dialog button.invite").matches(".suggested")),
    "with no one else on the server, Share says so and Invite is the suggested button",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "share-alone.png") });
  await alice.click("dialog .actions button");
  await closed(alice);

  createUser("bob", "Bob");
  const bob = await login(browser, "bob");
  await alice.click("button[aria-label='Share']");
  await alice.waitForSelector("dialog button.add");
  await alice.click("dialog button.add");
  await alice.waitForFunction(() => document.querySelector("dialog ul")?.textContent.includes("Bob"));
  await alice.click("dialog .actions button");
  await closed(alice);
  check(true, "alice shared the note with bob");
  await alice.waitForFunction(() => [...document.querySelectorAll(".note")].some((b) => b.textContent.includes("Groceries") && b.querySelector(".shared-badge")));
  check(true, "a shared note shows the shared badge");

  const sharedRow = "[...document.querySelectorAll('nav:not(.tabbar) button')].find((b) => b.textContent.trim().startsWith('Shared'))";
  // Bob sees it appear without reloading, and opens it.
  await bob.waitForFunction(`!!${sharedRow}`);
  await bob.evaluate(`${sharedRow}.click()`);
  await bob.waitForFunction(() => [...document.querySelectorAll(".group-title")].some((h) => h.textContent === "Shared with You"));
  check(
    await bob.evaluate(() => ![...document.querySelectorAll(".group-title")].some((h) => h.textContent === "Shared by You")),
    "Shared with You lists what others shared, with no Shared by You when you've shared nothing",
  );
  await bob.waitForFunction(() => [...document.querySelectorAll("li button")].some((b) => b.textContent.includes("Groceries")));
  await bob.evaluate(() => [...document.querySelectorAll("li button")].find((b) => b.textContent.includes("Groceries")).click());
  await bob.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("milk"));
  check(true, "bob loads alice's text");

  // Bob types at the end; Alice sees it live.
  await bob.click(".cm-content");
  await bob.keyboard.down("Control");
  await bob.keyboard.press("End");
  await bob.keyboard.up("Control");
  await bob.keyboard.type("\neggs");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("eggs"), { timeout: 5000 });
  check(true, "bob's edit reaches alice live");

  // Alice types too; both converge.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type(" and bread");
  await bob.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"), { timeout: 5000 });
  // Online, the header's "Saved" only appears once the server confirms it holds the edit.
  await alice.waitForFunction(() => [...document.querySelectorAll(".save-state")].some((e) => e.textContent.trim() === "Saved"), { timeout: 5000 });
  check(true, "online, the note header's Saved waits for the server's confirmation");
  // Blur both so no line shows its raw Markdown, then compare what each person sees.
  for (const p of [alice, bob]) await p.evaluate(() => document.activeElement?.blur());
  const [a, b] = [await text(alice), await text(bob)];
  check(a === b, `both editors converge (${JSON.stringify(a)})`);

  // Remote cursor and presence avatar.
  await alice.waitForFunction(() => document.querySelector(".loro-cursor")?.style.getPropertyValue("--name") === '"Bob"', { timeout: 5000 });
  check(true, "alice sees bob's cursor labelled Bob");
  await bob.waitForSelector(".peers .avatar[title='Alice is here']", { timeout: 15000 });
  check(true, "bob sees alice in the presence list");

  // Alice types right where Bob's cursor is: her text goes after it, as it does on his screen, instead of pushing it along.
  for (const p of [bob, alice]) {
    await p.click(".cm-content");
    await p.keyboard.down("Control");
    await p.keyboard.press("End");
    await p.keyboard.up("Control");
  }
  const bobCursorLeft = () => alice.evaluate(() => document.querySelector(".loro-cursor")?.style.left);
  // Wait for Bob's cursor to have arrived at the end of the text, not just for some cursor of his to
  // exist: his earlier position is still drawn until his Ctrl+End reaches Alice, and reading it then
  // makes the check below compare the old position with the new one (the flake this used to be).
  await alice.waitForFunction(
    () => {
      const view = document.querySelector(".cm-content")?.cmTile?.root.view;
      const cursor = document.querySelector(".loro-cursor");
      const end = view?.coordsAtPos(view.state.doc.length);
      return !!cursor && !!end && Math.abs(cursor.getBoundingClientRect().left - end.left) < 6;
    },
    { timeout: 5000 },
  );
  const leftBefore = await bobCursorLeft();
  await alice.keyboard.type("XYZ");
  await bob.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("XYZ"), { timeout: 5000 });
  await new Promise((r) => setTimeout(r, 300));
  check((await bobCursorLeft()) === leftBefore, `bob's cursor stays put when alice types at it (${leftBefore} → ${await bobCursorLeft()})`);
  for (let i = 0; i < 3; i++) await alice.keyboard.press("Backspace");
  await bob.waitForFunction(() => !document.querySelector(".cm-content")?.innerText.includes("XYZ"), { timeout: 5000 });

  // Alice's own second tab on the note shows no cursor or avatar of hers: only other people.
  const alice2 = await alice.browserContext().newPage();
  await alice2.setViewport({ width: 1280, height: 800 });
  await alice2.goto(alice.url());
  await alice2.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("milk"));
  await alice2.click(".cm-content");
  await alice2.keyboard.type(" ");
  await alice2.keyboard.press("Backspace");
  await new Promise((r) => setTimeout(r, 800));
  check(
    await alice.evaluate(() => ![...document.querySelectorAll(".loro-cursor")].some((c) => c.style.getPropertyValue("--name") === '"Alice"') && !document.querySelector(".peers .avatar[title='Alice is here']")),
    "your own other tab shows no cursor or avatar of yours",
  );
  check(await alice2.evaluate(() => !!document.querySelector(".peers .avatar[title='Bob is here']")), "your other tab still shows the other person");
  await alice2.close();
  await alice.bringToFront();

  // Who wrote what: in a shared note, a line someone else typed in last gets a bar in their color.
  await bob.click(".cm-content");
  await bob.keyboard.down("Control");
  await bob.keyboard.press("End");
  await bob.keyboard.up("Control");
  await bob.keyboard.type("\ncheese");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("cheese"), { timeout: 5000 });
  await bob.evaluate(() => document.activeElement?.blur());
  const blameOf = (t) => alice.evaluate((t) => [...document.querySelectorAll(".cm-line")].find((l) => l.textContent.includes(t))?.querySelector(".cm-blame")?.title ?? "", t);
  await alice.waitForFunction(() => [...document.querySelectorAll(".cm-line")].find((l) => l.textContent.includes("cheese"))?.querySelector(".cm-blame")?.title.startsWith("Bob"), { timeout: 8000 });
  const [titleBy, cheeseBy] = [await blameOf("Groceries"), await blameOf("cheese")];
  check(titleBy === "" && cheeseBy.startsWith("Bob ·"), `in a shared note, lines someone else wrote get a bar and yours don't (${cheeseBy})`);
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-blame.png") });
  // Search reads whole notes on the server: "cheese" is past the title and preview, and half-typed.
  for (const p of [alice, bob]) {
    await p.evaluate(() => (location.hash = "#/all"));
    await p.waitForSelector(".pane.list .search input", { visible: true });
    await p.type(".pane.list .search input", "chee");
    await p.waitForFunction(
      () => [...document.querySelectorAll(".pane.list .note")].some((b) => b.textContent.includes("Groceries") && b.querySelector(".snippet mark")?.textContent === "cheese"),
      { timeout: 5000 },
    );
  }
  check(true, "search finds a word deep in a note, for its owner and who it's shared with, and marks it");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-search-deep.png") });
  for (const p of [alice, bob]) {
    await p.click(".pane.list .search .clear");
    await p.goBack();
    await p.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("cheese"));
  }
  // Alice's Shared page lists what she shared, and with whom.
  await alice.evaluate(`${sharedRow}.click()`);
  await alice.waitForFunction(() => [...document.querySelectorAll(".group-title")].some((h) => h.textContent === "Shared by You"));
  check(
    await alice.evaluate(() =>
      [...document.querySelectorAll(".pane.list .note")].some((b) => b.textContent.includes("Groceries") && b.textContent.includes("Shared with Bob")),
    ),
    "Shared lists a note you shared, and who it's shared with",
  );
  check(
    await alice.evaluate(() => ![...document.querySelectorAll(".group-title")].some((h) => h.textContent === "Shared with You")),
    "with nothing shared with you, Shared has no Shared with You section",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "shared-by-me.png") });

  await alice.goBack();
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("cheese"));
  // Wiki links: [[Title]] links to the note with that title; a missing one reads as such.
  await alice.click(".pane.editor header button[aria-label='New Note']");
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "New Note" && document.activeElement?.matches(".cm-content[contenteditable=true]"));
  await alice.keyboard.type("# Recipes\nSee [[Groceries]] for the list.\nAlso a [[Nope]] that isn't a note.\nEven [[Recipes]], this very note, links nowhere.\nMore at [the cookbook](https://example.com/cook) or https://example.org/plain today.");
  await alice.evaluate(() => document.activeElement?.blur());
  await alice.waitForFunction(
    () =>
      [...document.querySelectorAll(".cm-wikilink")].some((l) => l.textContent === "Groceries" && !l.classList.contains("cm-wikilink-missing")) &&
        [...document.querySelectorAll(".cm-wikilink")].some((l) => l.textContent === "Nope" && l.classList.contains("cm-wikilink-missing")),
    { timeout: 5000 },
  );
  check(true, "a [[link]] to a note renders as a link, and a missing one reads as such");
  // A self-link reads as missing, like one to a note the reader can't see. Wait for the tree to
  // pick up this note's own title first, so the link really resolves against it and not by absence.
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .note")].some((b) => b.textContent.includes("Recipes")), { timeout: 5000 });
  check(
    await alice
      .waitForFunction(
        () => [...document.querySelectorAll(".cm-wikilink")].some((l) => l.textContent === "Recipes" && l.classList.contains("cm-wikilink-missing")),
        { timeout: 5000 },
      )
      .then(() => true, () => false),
    "a [[link]] to this very note reads as missing",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-wikilink.png") });
  // Web links: [text](url) reads as its text, a bare address as itself, and a click opens a new tab.
  check(
    await alice.waitForFunction(() => {
      const line = [...document.querySelectorAll(".cm-line")].find((l) => l.textContent.includes("cookbook"));
      const links = [...line.querySelectorAll(".cm-link")].map((l) => [l.textContent, l.dataset.href]);
      return (
        line.innerText === "More at the cookbook or https://example.org/plain today." &&
        links.some(([t, h]) => t === "the cookbook" && h === "https://example.com/cook") &&
        links.some(([t, h]) => t === "https://example.org/plain" && h === "https://example.org/plain")
      );
    }, { timeout: 5000 }).then(() => true, () => false),
    "a [text](url) link reads as its text and a bare address as itself, both in the link color",
  );
  await alice.evaluate(() => {
    window.__opened = [];
    window.open = (url, target) => void window.__opened.push([url, target]);
    [...document.querySelectorAll(".cm-link")].find((l) => l.textContent === "the cookbook").click();
  });
  check(
    await alice.evaluate(() => JSON.stringify(window.__opened) === JSON.stringify([["https://example.com/cook", "_blank"]])),
    "clicking a web link opens it in a new tab",
  );
  // Clicking the link opens the note it points at.
  await alice.evaluate(() => [...document.querySelectorAll(".cm-wikilink")].find((l) => l.textContent === "Groceries").click());
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "Groceries" && document.querySelector(".cm-content")?.innerText.includes("milk"), { timeout: 5000 });
  check(true, "clicking a [[link]] opens the note it points at");
  const groceriesHash = await alice.evaluate(() => location.hash);
  // The "Linked From" section under Groceries lists Recipes, which links here; tapping it opens Recipes.
  await alice.waitForFunction(() => [...document.querySelectorAll(".backlink-title")].some((t) => t.textContent === "Recipes"), { timeout: 5000 });
  check(true, "a note lists the notes that link to it under Linked From");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-backlinks.png") });
  await alice.evaluate(() => [...document.querySelectorAll(".backlink")].find((b) => b.textContent.includes("Recipes")).click());
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "Recipes", { timeout: 5000 });
  check(true, "clicking a Linked From entry opens the note that links here");
  // Tags: #word in a note tags it; the Tags page lists every tag with its count, and a tag's page lists its notes.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type("\n#errands");
  await alice.evaluate(() => document.activeElement?.blur());
  await alice.waitForFunction(() => [...document.querySelectorAll(".cm-tag")].some((t) => t.textContent === "#errands"), { timeout: 5000 });
  check(true, "a #tag shows as a tag in the editor");
  // The Tags page, from the sidebar on desktop, lists it with its count.
  await alice.evaluate(() => (location.hash = "#/tags"));
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .place-row")].some((r) => r.textContent.includes("errands") && r.textContent.includes("1")), { timeout: 5000 });
  check(true, "the Tags page lists a tag with its count");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-tags.png") });
  // Tapping the tag lists the notes that hold it; one opens its note.
  await alice.evaluate(() => [...document.querySelectorAll(".pane.list .place-row")].find((r) => r.textContent.includes("errands"))?.click());
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .note")].some((b) => b.textContent.includes("Recipes")), { timeout: 5000 });
  check(true, "a tag's page lists the notes that hold it");
  await alice.evaluate(() => [...document.querySelectorAll(".pane.list .note")].find((b) => b.textContent.includes("Recipes"))?.click());
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "Recipes", { timeout: 5000 });
  check(true, "clicking a note in a tag's page opens it");
  await alice.evaluate((h) => (location.hash = h), groceriesHash);
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "Groceries");
  // The headerbar's title is the tree's and can lead the reopened note's text; wait for the line.
  await alice.waitForFunction(() => [...document.querySelectorAll(".cm-line")].some((l) => l.textContent.includes("milk")), { timeout: 10000 });
  // Pointing at a line's grip says who wrote it.
  const milk = await alice.evaluate(() => {
    const r = [...document.querySelectorAll(".cm-line")].find((l) => l.textContent.includes("milk")).getBoundingClientRect();
    return { x: r.x, y: r.y, height: r.height };
  });
  await alice.mouse.move(milk.x + 40, milk.y + milk.height / 2);
  await alice.waitForFunction(() => document.querySelector(".cm-drag-grip.shown")?.title.startsWith("You ·"));
  check(true, "a line's grip says who wrote it");
  await alice.mouse.move(5, 5);

  // The checklist button turns the current line into a task; tapping the circle ticks it for everyone.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.press("Enter");
  await alice.keyboard.type("butter");
  await alice.click("button[aria-label='Checklist']");
  // Pressing a format button on an empty line leaves the cursor ready to type after the marker.
  await alice.keyboard.press("Enter");
  await alice.keyboard.type("jam");
  await alice.keyboard.press("Enter");
  await alice.keyboard.press("Enter");
  await alice.evaluate(() => [...document.querySelectorAll(".bar button")].find((b) => b.textContent.trim() === "Heading").click());
  await alice.keyboard.type("Later");
  await alice.evaluate(() => document.activeElement?.blur());
  // Marks hide once the editor has processed the blur.
  await alice.waitForFunction(() => [...document.querySelectorAll(".cm-line")].some((l) => l.innerText.trim() === "Later"), { timeout: 2000 }).catch(() => {});
  const lines = await alice.$$eval(".cm-line", (els) => els.map((el) => ({ text: el.innerText, h2: el.classList.contains("cm-h2"), box: !!el.querySelector(".cm-checkbox") })));
  const jam = lines.find((l) => l.text.includes("jam"));
  const later = lines.find((l) => l.text.includes("Later"));
  check(jam?.box && jam.text.trim() === "jam", `typing after Checklist lands in the item (${JSON.stringify(jam)})`);
  check(later?.h2 && later.text.trim() === "Later", `typing after Heading lands in the heading (${JSON.stringify(later)})`);
  await alice.waitForSelector(".cm-checkbox:not(.checked)");
  await alice.$eval(".cm-checkbox", (el) => el.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
  await bob.waitForSelector(".cm-checkbox.checked", { timeout: 5000 });
  check(true, "checklist item created and ticked live");
  const ticked = await alice.evaluate(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString());
  check(ticked.includes("- [ ] jam\n- [x] butter"), `a ticked item sinks below the open ones in its list (${JSON.stringify(ticked.slice(-40))})`);

  // Backspace deletes what you see: a list item's text, then its bullet, then the line break.
  const doc = () => alice.evaluate(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString());
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type("\n- one\ntwo");
  for (let i = 0; i < 4; i++) await alice.keyboard.press("Backspace");
  check((await doc()) === `${ticked}\n- one\n`, "Backspace at the start of a list item removes its bullet");
  await alice.keyboard.press("Backspace");
  check((await doc()) === `${ticked}\n- one`, "the next Backspace joins the line above");
  await alice.keyboard.press("Home");
  await alice.keyboard.press("Backspace");
  check((await doc()) === `${ticked}one`, "Backspace before a list item joins it to the line above without its bullet");
  await alice.keyboard.press("End");
  for (let i = 0; i < 3; i++) await alice.keyboard.press("Backspace");
  await alice.keyboard.type("\n- one");
  await alice.keyboard.press("Home");
  await alice.keyboard.press("ArrowLeft");
  await alice.keyboard.press("Delete");
  check((await doc()) === `${ticked}one`, `Delete at the end of a line joins the next one without its bullet (${JSON.stringify((await doc()).slice(-20))})`);
  for (let i = 0; i < 3; i++) await alice.keyboard.press("Delete");
  check((await doc()) === ticked, "the note is back as it was");

  // ---- Tables and kanban boards (lib/tables.ts, lib/kanban.ts) ----
  // Alice builds both in a new note; Bob, who can only view it, watches them change live.
  const markdown = (page) => page.evaluate(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString());
  await alice.click(".pane.editor header button[aria-label='New Note']");
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "New Note" && document.activeElement?.matches(".cm-content[contenteditable=true]"));
  await alice.keyboard.type("Plans\n");
  plansId = await alice.evaluate(() => location.hash.split("/note/")[1]);
  await alice.evaluate((id) => fetch("/api/shares", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ resource_type: "note", resource_id: id, username: "bob", role: "viewer" }) }), plansId);
  await bob.waitForFunction((id) => fetch("/api/tree").then((r) => r.json()).then((t) => t.notes.some((n) => n.id === id)), {}, plansId);
  await bob.evaluate((id) => (location.hash = `#/shared/note/${id}`), plansId);
  await bob.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("Plans"));

  await alice.click("button[aria-label='Insert table']");
  await alice.waitForSelector(".cm-table-cell[data-r='-1'][data-c='0']:focus");
  await alice.keyboard.type("Item");
  await alice.click(".cm-table-cell[data-r='0'][data-c='0']");
  await alice.keyboard.type("Milk");
  await alice.keyboard.press("Tab");
  await alice.keyboard.type("2");
  await alice.waitForFunction(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString().includes("| Milk | 2 |  |"));
  check((await markdown(alice)).includes("| Item | Column 2 | Column 3 |\n| --- | --- | --- |\n| Milk | 2 |  |\n"), "typing in table cells writes them into the Markdown table");
  await alice.click(".cm-table-tools button[aria-label='Add row']");
  await alice.keyboard.type("6");
  await alice.waitForFunction(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString().includes("|  | 6 |  |"));
  const tableLines = (await markdown(alice)).split("\n").filter((l) => l.startsWith("|"));
  check(tableLines.length === 5 && tableLines[3] === "|  | 6 |  |", `Add row puts a row under the cell being edited (${JSON.stringify(tableLines)})`);
  // Inline formatting in a cell: **bold**, *italic* and `code` show when the cell isn't being edited.
  await alice.click(".cm-table-cell[data-r='2'][data-c='0']");
  await alice.keyboard.type("**Bold** *italic* `code`");
  await alice.click(".cm-table-cell[data-r='2'][data-c='1']");
  await alice.waitForFunction(
    () => {
      const el = document.querySelector(".cm-table-cell[data-r='2'][data-c='0']");
      return !!el && /<strong>Bold<\/strong>/.test(el.innerHTML) && /<em>italic<\/em>/.test(el.innerHTML) && /<code>code<\/code>/.test(el.innerHTML);
    },
    { timeout: 5000 },
  );
  check(true, "a table cell shows its inline formatting (bold, italic, code)");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-table-formatting.png") });
  await bob.waitForFunction(() => document.querySelector(".cm-table-cell[data-r='1'][data-c='1']")?.textContent === "6", { timeout: 5000 });
  check(await bob.evaluate(() => !document.querySelector(".cm-table-widget [contenteditable]") && !document.querySelector(".cm-table-tools")), "a viewer sees the table live, without editing tools");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-table-editing.png") });
  await alice.keyboard.press("Escape");

  await alice.click(".cm-line");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.click("button[aria-label='Insert board']");
  await alice.waitForSelector(".cm-kanban-card.editing .cm-kanban-text:focus");
  await alice.keyboard.type("Bread");
  await alice.keyboard.press("Escape");
  await alice.click(".cm-kanban-col[data-col='1'] .cm-kanban-add");
  await alice.waitForSelector(".cm-kanban-card[data-col='1'].editing .cm-kanban-text:focus");
  await alice.keyboard.type("Butter");
  await alice.keyboard.press("Escape");
  check((await markdown(alice)).includes("```kanban\n## To do\n- Bread\n\n## Doing\n- Butter\n\n## Done\n```"), "a new board takes its first card, and Add card adds one to its column");
  const card = await (await alice.$(".cm-kanban-card[data-col='0'][data-card='0']")).boundingBox();
  const done = await (await alice.$(".cm-kanban-col[data-col='2']")).boundingBox();
  await alice.mouse.move(card.x + card.width / 2, card.y + card.height / 2);
  await alice.mouse.down();
  await alice.mouse.move(done.x + done.width / 2, done.y + done.height / 2, { steps: 12 });
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-board-drag.png") });
  await alice.mouse.up();
  await alice.waitForFunction(() => document.querySelector(".cm-kanban-col[data-col='2'] .cm-kanban-text")?.textContent === "Bread");
  check((await markdown(alice)).includes("## To do\n\n## Doing\n- Butter\n\n## Done\n- Bread\n```"), "dragging a card to another column moves its line there");
  await bob.waitForFunction(() => document.querySelector(".cm-kanban-col[data-col='2'] .cm-kanban-text")?.textContent === "Bread", { timeout: 5000 });
  check(await bob.evaluate(() => !document.querySelector(".cm-kanban-widget [contenteditable]") && !document.querySelector(".cm-kanban-add")), "a viewer sees the card move live, without editing tools");
  await alice.click(".cm-kanban-col[data-col='1'] .cm-kanban-text");
  await alice.waitForSelector(".cm-kanban-card[data-col='1'].editing .cm-kanban-text:focus");
  await alice.keyboard.type(" **bold** `code` <b>x</b> [a](javascript:alert(1)) [ok](https://example.com/a_b_c)");
  await alice.keyboard.press("Escape");
  const cardShown = await alice.evaluate(() => {
    const el = document.querySelector(".cm-kanban-col[data-col='1'] .cm-kanban-text");
    return { html: el.innerHTML, bold: el.querySelector("strong")?.textContent, code: el.querySelector("code")?.textContent, hrefs: [...el.querySelectorAll("a")].map((a) => a.getAttribute("href")), tags: [...el.querySelectorAll("*")].map((n) => n.tagName).join(",") };
  });
  check(cardShown.bold === "bold" && cardShown.code === "code" && cardShown.hrefs.join() === "https://example.com/a_b_c" && !cardShown.tags.includes("B,") && !cardShown.tags.endsWith("B") && cardShown.html.includes("&lt;b&gt;x&lt;/b&gt;") && cardShown.html.includes("javascript:alert(1)"), "a card shows its Markdown as formatting, escaped, with links only for http(s) addresses");
  check((await markdown(alice)).includes("- Butter **bold** `code` <b>x</b> [a](javascript:alert(1)) [ok](https://example.com/a_b_c)\n"), "the stored card text stays the raw Markdown");
  await alice.click(".cm-kanban-col[data-col='1'] .cm-kanban-text", { offset: { x: 4, y: 4 } });
  await alice.waitForSelector(".cm-kanban-card[data-col='1'].editing .cm-kanban-text:focus");
  check(await alice.evaluate(() => document.querySelector(".cm-kanban-col[data-col='1'] .cm-kanban-text").textContent.startsWith("Butter **bold** `code`")), "editing a card shows its raw Markdown again");
  await alice.keyboard.press("Escape");
  // Back to the note the section started from, fully open (its role arrives with the join).
  for (const p of [alice, bob]) await p.click("nav .note-row ::-p-text(Groceries)");
  await alice.waitForSelector("button[aria-label='Share']");
  for (const p of [alice, bob]) await p.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("jam"));
  // ---- end of tables and kanban boards ----

  // Revoking removes access live.
  await alice.click("button[aria-label='Share']");
  await alice.waitForSelector("dialog button[aria-label='Remove Bob']");
  await alice.click("dialog button[aria-label='Remove Bob']");
  await alice.waitForSelector("dialog button.add");
  await bob.waitForFunction(() => document.querySelector(".lost")?.textContent.includes("no longer have access"), { timeout: 5000 });
  check(true, "bob loses access when alice unshares");

  // Invite Someone New from the same dialog; they join from the link and see the note.
  await alice.click("dialog button.invite");
  const link = await alice.waitForSelector("dialog input.link").then((el) => el.evaluate((i) => i.value));
  await alice.click("dialog .actions button");
  await closed(alice);
  check(link.startsWith(`${base2}/join/`), "invite link created");
  const carol = await (await browser.createBrowserContext()).newPage();
  await carol.setViewport({ width: 390, height: 844 });
  await carol.goto(link);
  await carol.waitForFunction(() => document.body.innerText.includes("Alice invited you"));
  await carol.type("input[name=name]", "Carol");
  await carol.type("input[name=password]", "password123");
  await carol.click("button[type=submit]");
  await carol.waitForSelector("nav");
  // The link carried her in through Alice's port; onto the server's own, so Alice's outages leave her online.
  await carol.goto(`${base}/#/`);
  await carol.waitForSelector("nav");
  await carol.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Shared")).click());
  await carol.waitForFunction(() => [...document.querySelectorAll("li button")].some((b) => b.textContent.includes("Groceries")));
  check(true, "invitee joins from the link and sees the shared note");

  // The phone back button walks back through screens: note -> list -> notebooks.
  await carol.evaluate(() => [...document.querySelectorAll("li button")].find((b) => b.textContent.includes("Groceries")).click());
  await carol.waitForSelector(".cm-content");
  await carol.goBack();
  await carol.waitForFunction(() => location.hash === "#/shared");
  await carol.goBack();
  await carol.waitForFunction(() => location.hash === "#/");
  check(true, "back button goes note -> list -> the previous tab");

  // A new note that's left blank is thrown away, like Apple Notes.
  const count = () => alice.$$eval("li button .note-title", (els) => els.length);
  const before = await count();
  // With a note open on a wide screen, New note sits in the note's headerbar and other notes are in the sidebar.
  await alice.click(".pane.editor header button[aria-label='New Note']");
  await alice.waitForFunction((n) => document.querySelectorAll("li button .note-title").length === n + 1, {}, before);
  await alice.waitForSelector(".cm-content[contenteditable=true]");
  await alice.click("nav .note-row ::-p-text(Groceries)");
  await alice.waitForFunction((n) => document.querySelectorAll("li button .note-title").length === n, { timeout: 5000 }, before);
  check(true, "blank new note is discarded on leaving");

  // Content survives a reload.
  await alice.reload();
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
  check(true, "alice's note reloads from the server");

  // ---- Offline (lib/offline.ts): with the server stopped, saved notes open and take edits, then merge back. ----
  // Carol (phone) has the shared note open too, so edits on both sides have to merge.
  await carol.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Shared")).click());
  await carol.waitForFunction(() => [...document.querySelectorAll("li button")].some((b) => b.textContent.includes("Groceries")));
  await carol.evaluate(() => [...document.querySelectorAll("li button")].find((b) => b.textContent.includes("Groceries")).click());
  await carol.waitForSelector(".cm-content[contenteditable=true]");
  await alice.waitForFunction(() => !!navigator.serviceWorker?.controller, { timeout: 10000 });
  // Tasks seen once online is kept on the device, so it opens with no server too.
  await alice.click("nav .row ::-p-text(Tasks)");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task .text")].some((t) => t.textContent === "jam"), { timeout: 15000 });
  await alice.click("nav .note-row ::-p-text(Groceries)");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
  // Snapshots are saved a moment after the last change.
  await new Promise((r) => setTimeout(r, 1200));
  const stopped = new Promise((r) => server.once("exit", r));
  server.kill();
  await stopped;
  await carol.waitForSelector(".offline-bar", { visible: true, timeout: 5000 });
  await alice.waitForFunction(() => document.querySelector("nav footer")?.textContent.includes("Offline"), { timeout: 5000 });
  check(true, "losing the server shows Offline: a strip on the phone, the sidebar footer on desktop");
  if (process.env.SHOTS) await carol.screenshot({ path: join(process.env.SHOTS, "phone-offline.png") });
  const typeAtEnd = async (page, words) => {
    await page.click(".cm-content");
    await page.keyboard.down("Control");
    await page.keyboard.press("End");
    await page.keyboard.up("Control");
    await page.keyboard.type(words);
  };
  await typeAtEnd(carol, "\ncarol offline");
  // A reload with no server: the app shell comes from the service worker, the account, tree and note from the device.
  await alice.reload();
  await alice.waitForFunction(() => document.querySelector(".cm-content[contenteditable=true]")?.innerText.includes("bread"), { timeout: 10000 });
  check(await alice.evaluate(() => document.querySelector("nav")?.innerText.includes("Groceries")), "with the server stopped, the app reopens with its tree and the saved note, editable");
  await typeAtEnd(alice, "\nalice offline");
  await new Promise((r) => setTimeout(r, 1200));
  // A note made offline gets its id here and waits to be sent.
  await alice.click(".pane.editor header button[aria-label='New Note']");
  await alice.waitForSelector(".cm-content[contenteditable=true]");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.trim() === "");
  await alice.keyboard.type("# Packed offline\nsocks");
  // The lists follow a note's title only once the debounced save has written the device copy;
  // "Saved on this device" in the note's header is that save done.
  await alice.waitForFunction(() => document.querySelector(".save-state")?.textContent?.includes("Saved on this device"), { timeout: 15000 });
  await alice.waitForFunction(() => document.querySelector("nav")?.innerText.includes("Packed offline"), { timeout: 5000 });
  check(true, "a note made offline opens for typing and is listed by its title");
  // Offline, a task in a note kept on this device still ticks from Tasks, and goes up on reconnecting.
  await alice.click("nav .row ::-p-text(Tasks)");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task .text")].some((t) => t.textContent === "jam"), { timeout: 5000 });
  await alice.evaluate(() => [...document.querySelectorAll(".pane.list .task")].find((t) => t.querySelector(".text").textContent === "jam").querySelector(".box").click());
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task")].some((t) => t.querySelector(".text").textContent === "jam" && t.querySelector(".box").getAttribute("aria-checked") === "true"), { timeout: 5000 });
  check(true, "offline, a task in a note kept on this device checks off from Tasks");
  await new Promise((r) => setTimeout(r, 600));
  await alice.click("nav .note-row ::-p-text(Packed offline)");
  await alice.waitForFunction(() => /note\/[0-9a-f-]{36}/.test(location.hash) && document.querySelector(".cm-content")?.innerText.includes("socks"));
  await new Promise((r) => setTimeout(r, 1200));
  server = spawn(bin, [], { env, stdio: "inherit" });
  await waitForServer();
  // Carol's open note rejoins; Alice's closed one is pushed up in the background; the new note is made with its own id.
  await carol.waitForFunction(() => document.querySelector(".cm-content").innerText.includes("alice offline"), { timeout: 30000 });
  const offlineNote = await alice.evaluate(() => location.hash.match(/note\/([0-9a-f-]{36})/)[1]);
  await alice.waitForFunction(
    async (id) => (await fetch("/api/tree").then((r) => r.json())).notes.some((n) => n.id === id && n.title === "Packed offline"),
    { timeout: 30000, polling: 500 },
    offlineNote,
  );
  await alice.click("nav .note-row ::-p-text(Groceries)");
  await alice.waitForFunction(() => /carol offline[\s\S]*alice offline|alice offline[\s\S]*carol offline/.test(document.querySelector(".cm-content")?.innerText ?? ""), { timeout: 15000 });
  check(true, "back online, edits made offline on both sides merge, and the note made offline reaches the server");
  await alice.waitForFunction(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString().includes("- [x] jam"), { timeout: 15000 });
  check(true, "a task ticked offline is ticked on the server once back online");
  await alice.evaluate(async (id) => {
    await fetch(`/api/notes/${id}`, { method: "DELETE" });
    await fetch(`/api/trash/note/${id}`, { method: "DELETE" });
  }, offlineNote);
  // ---- end of offline ----

  // ---- Every note offline (#52): a pass saves the whole tree; a never-opened note opens, searches and ticks offline. ----
  const aliceId = await alice.evaluate(async () => (await fetch("/api/me").then((r) => r.json())).id);
  const hasCopy = (uid, nid) =>
    new Promise((resolve) => {
      const q = indexedDB.open(`gnotes-${uid}`, 1);
      q.onsuccess = () => {
        const req = q.result.transaction("notes", "readonly").objectStore("notes").getAllKeys();
        req.onsuccess = () => resolve(req.result.includes(nid));
      };
    });
  // Carol (phone) makes a note with a task and a word in its body, and shares it with Alice.
  await carol.evaluate(() => document.activeElement?.blur());
  await carol.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Notes")).click());
  await carol.evaluate(() => document.querySelector(".tabbar button[aria-label='New Note']").click());
  await carol.waitForSelector(".cm-content[contenteditable=true]");
  await new Promise((r) => setTimeout(r, 1000)); // the old note's editor slides away first
  await carol.click(".cm-content");
  await carol.keyboard.type("# Offline pantry\nwalnuts\n- [ ] buy walnuts");
  await carol.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("buy walnuts"), { timeout: 5000 });
  // The pass fetches from the server, so wait for the server to have the whole line before sharing.
  await carol.waitForFunction(async () => (await fetch("/api/tasks").then((r) => r.json())).tasks.some((t) => t.text === "buy walnuts"), { timeout: 10000, polling: 500 });
  const sharedNote = await carol.evaluate(() => location.hash.match(/note\/([0-9a-f-]{36})/)[1]);
  await carol.evaluate(() => document.activeElement?.blur());
  await carol.waitForSelector("button[aria-label='Share']", { timeout: 5000 });
  await carol.evaluate(() => document.querySelector("button[aria-label='Share']").click());
  await carol.waitForSelector("dialog button.add");
  await carol.evaluate(() => [...document.querySelectorAll("dialog .boxed li")].find((li) => li.textContent.includes("Alice")).querySelector("button.add").click());
  await carol.waitForFunction(() => [...document.querySelectorAll("dialog .boxed .who")].some((w) => w.textContent.includes("Alice")), { timeout: 5000 });
  await carol.evaluate(() => document.querySelector("dialog .actions button").click());
  await closed(carol);
  check(true, "carol shared her note with alice");
  // Alice's pass saves it: a note never opened on this device ends up on it.
  await alice.waitForFunction(hasCopy, { timeout: 60000, polling: 1000 }, aliceId, sharedNote);
  check(true, "the pass saves every note: a note never opened on this device is on it");
  // The Tasks list, seen online, has the new task for the offline tick.
  await alice.click("nav .row ::-p-text(Tasks)");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task .text")].some((t) => t.textContent === "buy walnuts"), { timeout: 10000 });
  // Offline: a never-opened note opens with its text.
  aliceOffline();
  await alice.setOfflineMode(true);
  await alice.waitForFunction(() => document.querySelector("nav footer")?.textContent.includes("Offline"), { timeout: 5000 });
  await alice.click("nav .row ::-p-text(Shared)");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .note")].some((b) => b.textContent.includes("Offline pantry")), { timeout: 5000 });
  await alice.evaluate(() => [...document.querySelectorAll(".pane.list .note")].find((b) => b.textContent.includes("Offline pantry")).click());
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("walnuts"), { timeout: 10000 });
  check(true, "offline, a note never opened on this device opens with its text");
  // The list's search finds it by a word in its body.
  await alice.click("nav .row ::-p-text(Shared)");
  await alice.type(".pane.list .search input", "walnuts");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .note")].some((c) => c.textContent.includes("Offline pantry")), { timeout: 5000 });
  check(true, "offline, the list's search finds a note by a word in its body");
  await alice.click(".pane.list .search .clear");
  // One of its tasks ticks offline, and syncs on reconnect.
  await alice.click("nav .row ::-p-text(Tasks)");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task")].some((t) => t.querySelector(".text")?.textContent === "buy walnuts" && t.querySelector(".box")?.getAttribute("aria-checked") === "false"), { timeout: 5000 });
  await alice.evaluate(() => [...document.querySelectorAll(".pane.list .task")].find((t) => t.querySelector(".text").textContent === "buy walnuts").querySelector(".box").click());
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task")].some((t) => t.querySelector(".text")?.textContent === "buy walnuts" && t.querySelector(".box")?.getAttribute("aria-checked") === "true"), { timeout: 5000 });
  check(true, "offline, a task in a note the pass saved checks off from Tasks");
  aliceOnline();
  await alice.setOfflineMode(false);
  await alice.waitForFunction(async () => (await fetch("/api/tasks").then((r) => r.json())).tasks.some((t) => t.text === "buy walnuts" && t.done), { timeout: 30000, polling: 500 });
  check(true, "back online, the ticked task is on the server");
  // A note unshared while offline is gone from the device after reconnect.
  aliceOffline();
  await alice.setOfflineMode(true);
  await alice.waitForFunction(() => document.querySelector("nav footer")?.textContent.includes("Offline"), { timeout: 5000 });
  await carol.evaluate(() => document.activeElement?.blur());
  await carol.waitForSelector("button[aria-label='Share']", { timeout: 5000 });
  await carol.evaluate(() => document.querySelector("button[aria-label='Share']").click());
  await carol.waitForSelector("button[aria-label='Remove Alice']");
  await carol.evaluate(() => document.querySelector("button[aria-label='Remove Alice']").click());
  await carol.evaluate(() => document.querySelector("dialog .actions button").click());
  await closed(carol);
  aliceOnline();
  await alice.setOfflineMode(false);
  // The pass that runs on reconnect drops the copy of the note she can no longer see.
  await alice.waitForFunction(
    async (uid, nid) => {
      return await new Promise((resolve) => {
        const q = indexedDB.open(`gnotes-${uid}`, 1);
        q.onsuccess = () => {
          const req = q.result.transaction("notes", "readonly").objectStore("notes").getKey(nid);
          req.onsuccess = () => resolve(!req.result);
          req.onerror = () => resolve(false);
        };
        q.onerror = () => resolve(false);
      });
    },
    { timeout: 60000, polling: 1000 },
    aliceId,
    sharedNote,
  );
  check(true, "a note unshared while offline is gone from the device after reconnect");
  // Clean up the shared note.
  await carol.evaluate(async (id) => {
    await fetch(`/api/notes/${id}`, { method: "DELETE" });
    await fetch(`/api/trash/note/${id}`, { method: "DELETE" });
  }, sharedNote);
  // Back to the note the later checks start from.
  await alice.click("nav .note-row ::-p-text(Groceries)");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
  // Carol too: the live checks that follow watch her copy of it.
  await carol.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Shared")).click());
  await carol.evaluate(() => [...document.querySelectorAll("li button")].find((b) => b.textContent.includes("Groceries")).click());
  await carol.waitForFunction(() => document.querySelector(".cm-content")?.cmTile.root.view.state.doc.toString().includes("bread"), { timeout: 10000 });

  // Beside the text is still the editor: a drag that starts out in the left margin selects from the line's start.
  const title = await (await alice.$(".cm-line")).boundingBox();
  await alice.mouse.move(title.x - 120, title.y + title.height / 2);
  await alice.mouse.down();
  await alice.mouse.move(title.x + 60, title.y + title.height / 2, { steps: 6 });
  await alice.mouse.up();
  const picked = await alice.evaluate(() => document.getSelection().toString());
  check(picked.length >= 1 && "Groceries".startsWith(picked), `a drag from the margin selects from the line start ("${picked}")`);
  await alice.mouse.click(title.x + title.width + 200, title.y + title.height / 2);

  // Before any AI service is set up, the sidebar's top row is Search: it puts the cursor in the Notes list's search, and nothing offers to ask.
  const noteHash = await alice.evaluate(() => location.hash);
  await alice.click("nav .row ::-p-text(Search)");
  await alice.waitForFunction(() => location.hash === "#/" && document.activeElement === document.querySelector(".pane.list .search input"));
  await alice.keyboard.type("bread");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .note")].some((c) => c.textContent.includes("Groceries") && c.querySelector(".snippet mark")));
  check(
    await alice.evaluate(() => !document.querySelector(".pane.list .ask") && ![...document.querySelectorAll("nav .row")].some((r) => r.textContent.trim() === "Scribe")),
    "without AI services the sidebar's Search row opens the Notes list's search, which finds notes as you type and offers nothing about asking",
  );
  await alice.click(".pane.list .search .clear");
  await alice.evaluate((h) => (location.hash = h), noteHash);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
  // On wide screens the note's actions are a ⋮ menu in the headerbar, not a floating button; the AI ones need the AI chat model.
  check(
    await alice.evaluate(() => !!document.querySelector(".editor header button[aria-label='More']") && !document.querySelector(".editor .fab-box")),
    "on a wide screen the note's actions are in a headerbar menu, with no floating button",
  );
  check(
    await alice.evaluate(() => {
      const menu = getComputedStyle(document.querySelector(".editor header button[aria-label='More']")).backgroundColor;
      const probe = document.body.appendChild(Object.assign(document.createElement("div"), { style: "background: var(--accent)" }));
      const accent = getComputedStyle(probe).backgroundColor;
      probe.remove();
      return menu !== accent;
    }),
    "the note's actions button is neutral, leaving blue to the main action",
  );
  const plain = await openNoteActions(alice);
  // This note has a ticked checklist item, so it also offers Hide from Tasks and Clear Done.
  check(plain.join(",") === "Photo,Voice Memo,File,Hide from Tasks,Clear Done,History,Pin,Move to…,Move to Trash", `without AI, the note's actions are Photo, Voice Memo, File, its Tasks actions, History, Pin, Move to… and Move to Trash (${plain})`);
  await alice.keyboard.press("Escape");
  await alice.waitForFunction(() => !document.querySelector("[role=menuitem]"));
  check(await alice.evaluate(() => document.activeElement?.matches("button[aria-label='More']")), "Escape closes the note's actions, back on their button");

  // Settings: an admin resets Bob's password, and Bob's open app drops to the login screen.
  await alice.click("nav button[aria-label='Settings']");
  await alice.waitForSelector(".settings-layer .version");
  const sections = await alice.evaluate(() => [...document.querySelectorAll(".settings-layer .group-title")].map((h) => h.textContent));
  check(sections.join(",") === "Server,Notes,Sharing,Notifications,Appearance,About,Update", `Settings has its sections in order, Update last (${sections})`);
  check((await alice.$eval(".version", (el) => el.textContent)) === "dev", "Update shows the version");
  // A page that can't load says so and tries again.
  let peopleDown = true;
  await alice.setRequestInterception(true);
  const peopleRoute = (q) => (peopleDown && q.url().endsWith("/api/admin/users") ? q.respond({ status: 500, contentType: "application/json", body: "{}" }) : q.continue());
  alice.on("request", peopleRoute);
  await settingsPage("people");
  await alice.waitForFunction(() => document.querySelector(".waiting")?.textContent.includes("Couldn't load people"));
  peopleDown = false;
  await alice.click(".waiting button");
  await alice.waitForSelector("button[aria-label='Manage Bob']");
  check(true, "a page that couldn't load says so, and Try again loads it");
  alice.off("request", peopleRoute);
  await alice.setRequestInterception(false);
  await alice.click("button[aria-label='Manage Bob']");
  await alice.evaluate(() => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.includes("Reset Password")).click());
  await alice.type("#reset-password input", "bobsnewpass");
  await alice.click("dialog button[form=reset-password]");
  await closed(alice);
  await alice.waitForFunction(() => document.body.innerText.includes("password was reset"));
  await bob.waitForFunction(() => document.body.innerText.includes("You were signed out"), { timeout: 10000 });
  check(true, "admin reset signs the user out of their open app");

  await settingsBack();
  await settingsPage("keys");
  await alice.waitForFunction(() => document.querySelector(".keys")?.textContent.includes("No keys yet"));
  // API Keys: make one, it's shown once and works on /api/v1, then revoking it shuts it out.
  await alice.evaluate(() => [...document.querySelectorAll(".keys button")].find((b) => b.textContent.includes("New API key")).click());
  await alice.waitForSelector("#new-key input");
  await alice.type("#new-key input[placeholder^=Name]", "Script");
  await alice.click("#new-key input[value=write]");
  await alice.click("dialog button[form=new-key]");
  await alice.waitForFunction(() => document.querySelector("dialog input[aria-label='API key']")?.value.startsWith("gnk_"));
  const apiKey = await alice.$eval("dialog input[aria-label='API key']", (i) => i.value);
  await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent === "Done").click());
  await closed(alice);
  check(
    await alice.evaluate(() => [...document.querySelectorAll(".keys li")].some((li) => li.textContent.includes("Script") && li.textContent.includes("Read and write"))),
    "a new API key is listed by name and scope, after being shown once",
  );
  const viaKey = (key) =>
    alice.evaluate((key) => fetch("/api/v1/me", { headers: { authorization: `Bearer ${key}` }, credentials: "omit" }).then((r) => r.status), key);
  check((await viaKey(apiKey)) === 200, "the key works on the agent API");
  await alice.evaluate(() => [...document.querySelectorAll(".keys li")].find((li) => li.textContent.includes("Script")).querySelector("button.destructive").click());
  await alice.waitForSelector("dialog[open]");
  await alice.evaluate(() => [...document.querySelectorAll("dialog[open] button")].find((b) => b.textContent.trim() === "Revoke").click());
  await closed(alice);
  await alice.waitForFunction(() => ![...document.querySelectorAll(".keys li")].some((li) => li.textContent.includes("Script")));
  check((await viaKey(apiKey)) === 401, "revoking a key takes it off the list and shuts it out");

  // An Add only key limited to one notebook: made in the dialog, listed with both, and the server holds to it.
  // Two notebooks of its own, and one note in the second, all gone again afterwards.
  const [scoped, elsewhere] = await alice.evaluate(async () => {
    const post = (path, body) => fetch(`/api${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) }).then((r) => r.json());
    const a = await post("/notebooks", { name: "Scope test A" });
    const b = await post("/notebooks", { name: "Scope test B" });
    await post("/notes", { notebook_id: b.id });
    return [{ id: a.id, name: "Scope test A" }, { id: b.id, name: "Scope test B" }];
  });
  await alice.evaluate(() => [...document.querySelectorAll(".keys button")].find((b) => b.textContent.includes("New API key")).click());
  await alice.waitForSelector("#new-key input");
  await alice.type("#new-key input[placeholder^=Name]", "Hermes");
  await alice.click("#new-key input[value=add]");
  check(await alice.evaluate(() => !document.querySelector("#new-key select")), "the notebook list shows only once One notebook is picked");
  await alice.evaluate(() => document.querySelector("#new-key input[name=where]:not(:checked)").click());
  await alice.waitForSelector("#new-key select");
  await alice.select("#new-key select", scoped.id);
  await alice.click("dialog button[form=new-key]");
  await alice.waitForFunction(() => document.querySelector("dialog input[aria-label='API key']")?.value.startsWith("gnk_"));
  const addKey = await alice.$eval("dialog input[aria-label='API key']", (i) => i.value);
  await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent === "Done").click());
  await closed(alice);
  check(
    await alice.evaluate(
      (name) => [...document.querySelectorAll(".keys li")].some((li) => li.textContent.includes("Hermes") && li.textContent.includes("Add only") && li.textContent.includes(name)),
      scoped.name,
    ),
    "the key is listed as Add only, with its notebook",
  );
  const callV1 = (key, method, path, body) =>
    alice.evaluate(
      (key, method, path, body) =>
        fetch(`/api/v1${path}`, { method, credentials: "omit", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" }, body: body && JSON.stringify(body) }).then(async (r) => [r.status, await r.json().catch(() => null)]),
      key, method, path, body,
    );
  const [madeStatus, made] = await callV1(addKey, "POST", "/notes", { text: "# From Hermes" });
  check(madeStatus === 200 && made.notebook_id === scoped.id, "an Add only key makes notes, in its own notebook");
  check((await callV1(addKey, "POST", `/notes/${made.id}/append`, { text: "- a line" }))[0] === 200, "and adds to the end of one");
  check((await callV1(addKey, "PATCH", `/notes/${made.id}`, { text: "# Rewritten" }))[0] === 403, "but can't rewrite one");
  check((await callV1(addKey, "DELETE", `/notes/${made.id}`))[0] === 403, "or trash it");
  const [, listed] = await callV1(addKey, "GET", "/notebooks");
  check(listed.every((n) => n.id === scoped.id || n.parent_id), "it sees only its notebook and the ones inside it");
  const outside = await alice.evaluate((id) => fetch("/api/tree").then((r) => r.json()).then((t) => t.notes.find((n) => n.notebook_id === id)?.id ?? null), elsewhere.id);
  if (outside) check((await callV1(addKey, "GET", `/notes/${outside}`))[0] === 404, "a note in another notebook is a 404 to it");
  const history = await alice.evaluate((id) => fetch(`/api/notes/${id}/history`).then((r) => r.json()), made.id);
  check(history.some((v) => v.key_name === "Hermes"), "its edits are credited to the key in the note's history");
  await alice.evaluate(() => [...document.querySelectorAll(".keys li")].find((li) => li.textContent.includes("Hermes")).querySelector("button.destructive").click());
  await alice.waitForSelector("dialog[open]");
  await alice.evaluate(() => [...document.querySelectorAll("dialog[open] button")].find((b) => b.textContent.trim() === "Revoke").click());
  await closed(alice);
  await alice.evaluate(async (ids) => {
    for (const id of ids) {
      await fetch(`/api/notebooks/${id}`, { method: "DELETE" });
      await fetch(`/api/trash/notebook/${id}`, { method: "DELETE" });
    }
  }, [scoped.id, elsewhere.id]);

  await settingsBack();
  await settingsPage("ai");
  await alice.waitForSelector(".embed .switch");
  // AI services start folded away behind a switch; switching one on opens its form.
  check(
    await alice.evaluate(() => [".stt", ".vision", ".summaries", ".embed"].every((c) => !document.querySelector(`${c} input`))),
    "AI services are folded away while off",
  );
  for (const c of [".stt", ".vision", ".summaries", ".embed"]) await alice.click(`${c} .switch`);
  // The admin points speech-to-text at a service from Settings, tests it and saves it.
  // A service that doesn't answer isn't saved.
  await alice.type(".stt input[type=url]", "http://127.0.0.1:9/v1");
  await alice.click(".stt button[type=submit]");
  await alice.waitForSelector(".stt .status.bad", { timeout: 15000 });
  check(
    await alice.evaluate(async () => (await (await fetch("/api/admin/settings")).json()).whisper.url === ""),
    "an AI service that fails its test isn't saved",
  );
  await alice.$eval(".stt input[type=url]", (i) => {
    i.value = "";
    i.dispatchEvent(new Event("input", { bubbles: true }));
  });
  await alice.type(".stt input[type=url]", `http://127.0.0.1:${port + 1}/v1`);
  await alice.type(".stt input[placeholder^='Optional, e.g. ws']", `ws://127.0.0.1:${port + 2}/v1/realtime`);
  await alice.click(".stt button[type=submit]");
  await alice.waitForFunction(() => document.querySelector(".stt .status")?.textContent.includes("live transcription works"), { timeout: 8000 });
  await alice.waitForFunction(() => document.body.innerText.includes("Speech-to-text saved"));
  check(true, "admin sets up speech-to-text in settings");
  await alice.type(".vision input[type=url]", `http://127.0.0.1:${port + 1}/v1`);
  await alice.type(".vision input[placeholder='qwen2.5vl']", "qwen2.5vl");
  await alice.click(".vision button[type=submit]");
  await alice.waitForFunction(() => document.body.innerText.includes("Text from photos saved"));
  check(true, "admin sets up text from photos in settings");
  await alice.type(".summaries input[type=url]", `http://127.0.0.1:${port + 1}/v1`);
  await alice.type(".summaries input[placeholder='llama3.1']", "llama3.1");
  await alice.click(".summaries button[type=submit]");
  await alice.waitForFunction(() => document.body.innerText.includes("Summaries saved"));
  check(true, "admin sets up summaries in settings");
  await alice.type(".embed input[type=url]", `http://127.0.0.1:${port + 1}/v1`);
  await alice.type(".embed input[placeholder='nomic-embed-text']", "nomic-embed-text");
  await alice.click(".embed button[type=submit]");
  await alice.waitForFunction(() => document.body.innerText.includes("Semantic search saved"));
  check(true, "admin sets up semantic search in settings");
  // Switching a running service off folds it away but keeps its settings; switching it back on restores them.
  await alice.click(".vision .switch");
  await alice.waitForFunction(() => document.body.innerText.includes("Text from photos turned off") && !document.querySelector(".vision input"));
  await alice.click(".vision .switch");
  await alice.waitForFunction(() => document.querySelector(".vision .status")?.classList.contains("ok"));
  check(
    await alice.$eval(".vision input[type=url]", (i, url) => i.value === url, `http://127.0.0.1:${port + 1}/v1`),
    "switching a service off and on keeps its settings",
  );
  // Re-index asks first, then starts over.
  await alice.evaluate(() => [...document.querySelectorAll(".embed button")].find((b) => b.textContent === "Re-index").click());
  await alice.waitForSelector("dialog[open]");
  await alice.evaluate(() => [...document.querySelectorAll("dialog[open] button")].find((b) => b.textContent.trim() === "Re-index").click());
  await closed(alice);
  await alice.waitForFunction(() => /Re-indexing \d+ notes?/.test(document.body.innerText));
  check(true, "Re-index embeds every note again");
  await settingsBack();
  // Appearance: Style, Theme and Accent, each applied at once and saved on this device.
  {
    const look = () =>
      alice.evaluate(() => {
        const root = document.documentElement;
        const probe = document.body.appendChild(Object.assign(document.createElement("div"), { style: "color: var(--accent); background: var(--window-bg)" }));
        const out = {
          attrs: [root.dataset.style ?? null, root.dataset.theme ?? null, root.dataset.accent ?? null],
          saved: ["style", "theme", "accent"].map((k) => localStorage.getItem(`gnotes.${k}`)),
          picked: [document.querySelector("#style-pick")?.value, document.querySelector("#theme-pick")?.value],
          accent: getComputedStyle(probe).color,
          ground: getComputedStyle(probe).backgroundColor,
          font: getComputedStyle(root).fontFamily,
          accentRow: !!document.querySelector(".settings-layer .accent-row"),
        };
        probe.remove();
        return out;
      });
    const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
    const fresh = await look();
    check(
      same(fresh.attrs, [null, null, null]) && same(fresh.saved, [null, null, null]) && same(fresh.picked, ["gtk", "system"]) && !fresh.accentRow && fresh.ground === "rgb(250, 250, 251)",
      "a device that never chose has the GTK style, the system theme and no Accent row",
    );
    await alice.select("#theme-pick", "dark");
    const gtkDark = await look();
    check(gtkDark.ground === "rgb(34, 34, 38)" && !gtkDark.accentRow && same(gtkDark.attrs, [null, "dark", null]), "Theme goes dark at once in the GTK style");
    await alice.select("#style-pick", "oled");
    const oled = await look();
    check(
      oled.ground === "rgb(0, 0, 0)" && oled.accent === "rgb(233, 185, 73)" && oled.accentRow && oled.font.startsWith('"Inter Variable"'),
      "Style switches to OLED at once: black, gold, Inter, and the Accent row shows",
    );
    check((await alice.$$eval(".accent-row .swatch", (b) => b.map((x) => x.getAttribute("aria-label")).join(" "))) === "Gold Orange Red Pink Purple Blue Teal Green", "the Accent row has the suite's eight swatches");
    await alice.click('.accent-row .swatch[aria-label="Blue"]');
    const blue = await look();
    check(blue.accent === "rgb(91, 155, 245)" && (await alice.$eval('.swatch[aria-label="Blue"]', (b) => b.getAttribute("aria-checked"))) === "true", "a swatch changes the accent at once");
    await alice.select("#theme-pick", "light");
    const oledLight = await look();
    check(oledLight.ground === "rgb(241, 241, 238)" && oledLight.accent === "rgb(26, 104, 204)", "OLED has a light theme, with the accent's darker tone for text");
    check(same(oledLight.saved, ["oled", "light", "blue"]), "the choices are saved on this device");
    if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-settings-oled.png") });
    await alice.reload();
    await reloaded(alice);
    await alice.waitForSelector("#style-pick");
    const kept = await look();
    check(same(kept.attrs, ["oled", "light", "blue"]) && same(kept.picked, ["oled", "light"]) && kept.ground === oledLight.ground && kept.accent === oledLight.accent && kept.accentRow, "the look is there after a reload");
    await alice.select("#style-pick", "gtk");
    const gtkLight = await look();
    check(!gtkLight.accentRow && gtkLight.ground === fresh.ground && gtkLight.accent === fresh.accent && gtkLight.font === fresh.font, "back to GTK at once: Adwaita's colors and font, no Accent row");
    await alice.select("#theme-pick", "system");
    check(same((await look()).attrs, [null, null, null]), "GTK with the system theme puts nothing on the page");
  }
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-settings.png") });
  await alice.click(".settings-layer .back");
  await alice.waitForFunction(() => !document.querySelector(".settings-layer"));
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));

  // Summarize, in the note's actions, makes a summary in a sheet the first time, and says when the note has moved on.
  check(await alice.evaluate(() => !document.querySelector(".editor [role=tablist]")), "the note has no Note / Summary row of its own");
  check((await openNoteActions(alice)).includes("Summarize"), "with no summary yet, the note's actions offer to Summarize");
  await alice.evaluate(() => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.includes("Summarize")).click());
  await alice.waitForSelector("dialog .summary-state .spinner");
  await alice.waitForFunction(() => document.querySelector("dialog .summary-page .cm-content")?.innerText.includes("Things to buy this week."), { timeout: 5000 });
  check(
    await alice.evaluate(() => {
      const page = document.querySelector("dialog .summary-page");
      return !!page.querySelector(".cm-checkbox") && page.innerText.includes("Key points") && !page.innerText.includes("##") && document.querySelector("dialog h2").textContent === "Summary";
    }),
    "Summarize makes a summary, drawn like a note, in a sheet over it",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-summary.png") });
  await alice.click("dialog ::-p-text(Close)");
  await closed(alice);
  await alice.reload();
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
  await new Promise((r) => setTimeout(r, 300));
  check((await openNoteActions(alice)).includes("Summary"), "once a note has a summary, the action reads Summary before it's opened");
  await alice.keyboard.press("Escape");
  await alice.waitForFunction(() => !document.querySelector("[role=menuitem]"));
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type(" and jam");
  await new Promise((r) => setTimeout(r, 600));
  await noteAction(alice, "Summary");
  await alice.waitForFunction(() => document.querySelector("dialog .summary-state")?.innerText.includes("changed since"), { timeout: 5000 });
  check(true, "reopening Summary after an edit says the note has changed");
  await alice.click("dialog ::-p-text(Update)");
  await alice.waitForFunction(() => document.querySelector("dialog .summary-state")?.innerText.includes("Made"), { timeout: 5000 });
  check(true, "Update makes a fresh summary");
  await alice.click("dialog ::-p-text(Close)");
  await closed(alice);
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  for (let i = 0; i < 8; i++) await alice.keyboard.press("Backspace");

  // The note's actions with AI: Edit with AI and Tidy Up come first. Tapping outside closes them.
  await new Promise((r) => setTimeout(r, 600));
  const untidy = await markdown(alice);
  const withAI = await openNoteActions(alice);
  check(withAI.join(",") === "Photo,Voice Memo,File,Summary,Edit with AI,Tidy Up,Hide from Tasks,Clear Done,History,Pin,Move to…,Move to Trash", `with AI, the note's actions add Summary, Edit with AI and Tidy Up (${withAI})`);
  if (process.env.SHOTS) await (await new Promise((r) => setTimeout(r, 400)), alice.screenshot({ path: join(process.env.SHOTS, "desktop-note-actions.png") }));
  await alice.mouse.click(400, 300);
  await alice.waitForFunction(() => !document.querySelector("[role=menuitem]"));
  check(true, "tapping outside closes the note's actions");


  // Tidy Up, from the note's actions: a rendered preview, then Apply writes it into the note, and Undo takes it back.
  await noteAction(alice, "Tidy Up");
  await alice.waitForSelector("dialog .tidy-state .spinner");
  await alice.waitForFunction(() => document.querySelector("dialog .tidy-page .cm-content")?.innerText.includes("To buy"), { timeout: 5000 });
  check(await alice.evaluate(() => !document.querySelector("dialog .tidy-page").innerText.includes("##")), "Tidy Up shows the tidied note, drawn like a note");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-tidy.png") });
  check(await markdown(alice) === untidy, "the note doesn't change until Apply");
  await alice.click("dialog ::-p-text(Apply)");
  await closed(alice);
  const tidied = await markdown(alice);
  check(tidied.includes("\n\n## To buy\n\n") && tidied.split("\n")[0] === untidy.split("\n")[0], `Apply writes the tidied note in (${JSON.stringify(tidied.slice(0, 60))})`);
  await alice.click(".toast ::-p-text(Undo)");
  await alice.waitForFunction((t) => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString() === t, { timeout: 3000 }, untidy);
  check(true, "the toast's Undo puts the note back as it was");
  // The same from the slash menu, by another of its words.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type(" /form");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "Tidy Up");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-slash-tidy.png") });
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => document.querySelector("dialog .tidy-page .cm-content")?.innerText.includes("To buy"), { timeout: 5000 });
  check(await markdown(alice) === `${untidy} `, "/format finds Tidy Up in the slash menu, which takes its words out and opens the preview");
  await alice.click("dialog ::-p-text(Cancel)");
  await closed(alice);
  check(await markdown(alice) === `${untidy} `, "Cancel leaves the note as it was");
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.press("Backspace");

  // Edit with AI: say what to change, see the result like Tidy Up's, and Apply it; it may remove things.
  await new Promise((r) => setTimeout(r, 600));
  await noteAction(alice, "Edit with AI");
  await alice.waitForFunction(() => document.activeElement?.matches("dialog .ai-ask input"));
  check(
    await alice.evaluate(() => document.querySelector("dialog h2").textContent === "Edit with AI" && document.querySelectorAll("dialog .ai-chip").length >= 3 && document.querySelector("dialog button[form=ai-edit]").disabled),
    "Edit with AI asks what to change, with ideas to tap, and can't start on nothing",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-edit-ai.png") });
  await alice.keyboard.type("Drop the last line");
  await alice.keyboard.press("Enter");
  await alice.waitForSelector("dialog .tidy-state .spinner");
  await alice.waitForFunction(() => document.querySelector("dialog .tidy-page .cm-content")?.innerText.includes("Edited: Drop the last line"), { timeout: 5000 });
  check(await alice.evaluate(() => document.querySelector("dialog .tidy-hint").textContent.includes("Drop the last line")), "the edit shows in the same preview, saying what was asked");
  check(await alice.evaluate(() => document.activeElement?.textContent.trim() === "Apply"), "a ready preview puts focus on Apply, not Cancel");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-edit-ai-preview.png") });
  check(await markdown(alice) === untidy, "the note doesn't change until Apply");
  await alice.click("dialog ::-p-text(Apply)");
  await closed(alice);
  const edited = await markdown(alice);
  const untidyLines = untidy.split("\n");
  check(edited === `${untidyLines.slice(0, -1).join("\n")}\n\nEdited: Drop the last line`, `Apply writes the edit in, last line gone (${JSON.stringify(edited.slice(-40))})`);
  await alice.click(".toast ::-p-text(Undo)");
  await alice.waitForFunction((t) => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString() === t, { timeout: 3000 }, untidy);
  check(true, "Undo takes the edit back");
  // An idea chip asks straight away; Cancel leaves the note alone.
  await noteAction(alice, "Edit with AI");
  await alice.waitForSelector("dialog .ai-chip");
  await alice.click("dialog .ai-chip");
  await alice.waitForFunction(() => document.querySelector("dialog .tidy-page .cm-content")?.innerText.includes("Edited: Make it all bullets"), { timeout: 5000 });
  check(true, "an idea chip asks for that change");
  await alice.click("dialog ::-p-text(Cancel)");
  await closed(alice);
  check(await markdown(alice) === untidy, "Cancel leaves the note as it was");

  // The AI Prompt block: from the / menu, a field in the note that isn't part of its text; Enter writes there.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type("\n/write");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "AI Prompt");
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => document.activeElement?.closest(".cm-ai-prompt"));
  check(await markdown(alice) === `${untidy}\n`, "/write opens an AI Prompt block with the cursor in it, and it isn't in the note's text");
  await carol.waitForFunction((t) => document.querySelector(".cm-content")?.cmTile.root.view.state.doc.toString() === t, { timeout: 5000 }, `${untidy}\n`);
  check(await carol.evaluate(() => !document.querySelector(".cm-ai-prompt")), "someone else in the note doesn't see the AI Prompt block");
  // Escape takes it away; so does Enter with nothing typed.
  await alice.keyboard.press("Escape");
  await alice.waitForFunction(() => !document.querySelector(".cm-ai-prompt") && document.activeElement?.matches(".cm-content"));
  await alice.keyboard.type("/ai");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "AI Prompt");
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => document.activeElement?.closest(".cm-ai-prompt"));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => !document.querySelector(".cm-ai-prompt"));
  check(await markdown(alice) === `${untidy}\n`, "Escape or an empty Enter removes the AI Prompt block, leaving the note as it was");
  // A failed request says why and keeps the prompt.
  await alice.keyboard.type("/ai");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "AI Prompt");
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => document.activeElement?.closest(".cm-ai-prompt"));
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-ai-prompt.png") });
  await alice.keyboard.type("break it");
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => [...document.querySelectorAll(".toast")].some((t) => t.textContent.includes("AI")) && !document.querySelector(".cm-ai-prompt.busy"), { timeout: 8000 });
  check(
    await alice.evaluate(() => document.querySelector(".cm-ai-prompt input")?.value === "break it" && !!document.activeElement?.closest(".cm-ai-prompt")),
    "when writing fails, a toast says so and the prompt stays to try again",
  );
  await alice.keyboard.down("Control");
  await alice.keyboard.press("a");
  await alice.keyboard.up("Control");
  await alice.keyboard.type("two more things");
  await alice.keyboard.press("Enter");
  await alice.waitForSelector(".cm-ai-prompt.busy");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-ai-prompt-writing.png") });
  await alice.waitForFunction(() => !document.querySelector(".cm-ai-prompt"), { timeout: 5000 });
  const written = await markdown(alice);
  check(written === `${untidy}\n- Olive oil\n- Coffee beans`, `the answer replaces the field as text in the note (${JSON.stringify(written.slice(-40))})`);
  await alice.keyboard.down("Control");
  await alice.keyboard.press("z");
  await alice.keyboard.up("Control");
  await alice.waitForFunction((t) => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString() === `${t}\n`, { timeout: 3000 }, untidy);
  check(true, "one Undo takes the written text back");
  await alice.keyboard.press("Backspace");
  // Opened on a fresh list item, the field takes that item's place instead of leaving an empty one above it.
  await alice.keyboard.type("\n- jam\n");
  // The list's new item settles before the menu is asked for.
  await new Promise((r) => setTimeout(r, 300));
  await alice.keyboard.type("/ai");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "AI Prompt");
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => document.activeElement?.closest(".cm-ai-prompt"));
  check(
    await alice.evaluate(() => {
      const markerOnly = (l) => /^[-•]?$/.test(l.textContent.trim());
      const item = document.querySelector(".cm-ai-prompt").previousElementSibling;
      return markerOnly(item) && item.offsetHeight === 0 && ![...document.querySelectorAll(".cm-line")].some((l) => l.textContent.trim() && markerOnly(l) && l.offsetHeight > 0);
    }),
    "an AI Prompt opened on a fresh list item hides that empty item while it's open",
  );
  await alice.keyboard.press("Escape");
  for (let i = 0; i < 12 && (await markdown(alice)) !== untidy; i++) await alice.keyboard.press("Backspace");
  check(await markdown(alice) === untidy, "Escape gives the empty item back, and it deletes like any other");

  // Finding by meaning is Scribe's: "dairy" isn't in Groceries, but milk and cheese are. The list's search is words only, and offers Scribe.
  await alice.evaluate(() => document.activeElement?.blur());
  // Notes are embedded a few seconds after typing stops.
  await alice.waitForFunction(async () => (await fetch("/api/search/meaning?q=dairy").then((r) => r.json())).results.length > 0, { timeout: 40000, polling: 500 });
  await alice.evaluate(() => (location.hash = "#/all"));
  await alice.waitForSelector(".pane.list .search input", { visible: true });
  await alice.type(".pane.list .search input", "dairy");
  await alice.waitForSelector(".pane.list .status .pill");
  // Give the word search time to answer, too.
  await new Promise((r) => setTimeout(r, 600));
  check(
    await alice.evaluate(() => !document.querySelector(".pane.list .note") && !document.querySelector(".pane.list .meaning") && document.querySelector(".pane.list .status").textContent.includes("No Results")),
    "a list's search finds notes by their words only, and offers Scribe when none match",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-search-ask.png") });
  await alice.click(".pane.list .status .pill");
  // The row opens the Scribe screen and asks it there. The notes found show as cards first; the answer streams in under the question after.
  await alice.waitForSelector(".pane.list .turn .card", { timeout: 5000 });
  check(
    await alice.evaluate(
      () =>
        location.hash === "#/ask" &&
        document.querySelector(".pane.list .question").textContent === "dairy" &&
        !document.querySelector(".pane.list .answer") &&
        document.querySelector(".pane.list .card").textContent.includes("Groceries") &&
        !!document.querySelector(".pane.list .card .snippet") &&
        document.querySelector("nav .row.selected")?.textContent.trim() === "Scribe",
    ),
    "a list's Ask Scribe row opens the Scribe screen, lit in the sidebar, which shows the notes it found as cards before the answer",
  );
  await alice.waitForSelector(".pane.list .turn[aria-busy=true] .answer", { timeout: 5000 });
  check(true, "the answer shows while it's still being written");
  await alice.waitForSelector(".pane.list .turn[aria-busy=false] .answer", { timeout: 5000 });
  check(await alice.evaluate(() => document.querySelector(".pane.list .answer").textContent.includes("milk and cheese on your list")), "the answer comes from the notes found");
  check(await alice.evaluate(() => !!document.querySelector(".pane.list .answer .cite")), "Scribe streams an answer from your notes with a numbered link");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-ask.png") });
  // A follow-up builds on the question before; both stay in the conversation.
  await alice.type(".pane.list .composer input", "and the cheese?");
  await alice.keyboard.press("Enter");
  await alice.waitForSelector(".pane.list .turn:nth-child(2)[aria-busy=false]", { timeout: 8000 });
  check(
    await alice.evaluate(() => {
      const [first, second] = document.querySelectorAll(".pane.list .turn");
      const cards = second.querySelectorAll(".card");
      return (
        first.querySelector(".answer").textContent.includes("milk and cheese") &&
        second.querySelector(".question").textContent === "and the cheese?" &&
        second.querySelector(".answer").textContent.includes("Cheese is on your list too") &&
        // Once answered, only the note it cites is left, with the word asked about marked.
        cards.length === 1 &&
        cards[0].textContent.includes("Groceries") &&
        cards[0].querySelector(".snippet mark")?.textContent === "cheese"
      );
    }),
    "a follow-up is answered from the notes the conversation is about, under the first answer",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-ask-follow-up.png") });
  await alice.click(".pane.list .turn:last-child .card");
  await alice.waitForFunction(() => location.hash.startsWith("#/ask/note/") && document.querySelector(".cm-content")?.innerText.includes("cheese"));
  check(true, "a Scribe card opens its note");
  // Later checks start from the note opened from Recent, as before.
  const askedNote = await alice.evaluate(() => location.hash.replace("#/ask/", "#/all/"));
  // The sidebar's Ask row, at the top, opens the same screen in the main pane, the conversation still there.
  check(await alice.evaluate(() => document.querySelector("nav .scroll .row")?.textContent.trim() === "Scribe"), "with AI set up, the sidebar's top row is Scribe");
  await alice.click("nav .row ::-p-text(Scribe)");
  await alice.waitForFunction(() => location.hash === "#/ask" && document.querySelectorAll(".pane.list .turn").length === 2);
  check(true, "the sidebar's Scribe row opens the Scribe screen with the conversation kept");
  // New Chat starts over; typing a question lists nothing until it's sent.
  await alice.click(".pane.list .new-chat");
  await alice.waitForFunction(() => !document.querySelector(".pane.list .turn") && document.querySelector(".pane.list .composer input").placeholder === "Ask or tell Scribe…");
  await alice.type(".pane.list .composer input", "dairy");
  await new Promise((r) => setTimeout(r, 600));
  check(await alice.evaluate(() => !document.querySelector(".pane.list .card")), "New Chat starts over, and Scribe lists nothing until a question is sent");
  await alice.evaluate(() => {
    const input = document.querySelector(".pane.list .composer input");
    input.value = "";
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
  await alice.evaluate((h) => (location.hash = h), askedNote);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("cheese"));

  // Scribe acts at the level chosen in Account. At Read only, the same question answers without acting: no card, no note.
  await alice.goto(`${base2}/#/settings`);
  await alice.waitForSelector("#scribe-access");
  await alice.select("#scribe-access", "read");
  await alice.waitForFunction(() => document.body.innerText.includes("Scribe saved"));
  await alice.click(".settings-layer .back");
  await alice.waitForFunction(() => !document.querySelector(".settings-layer"));
  await alice.evaluate(() => (location.hash = "#/ask"));
  await alice.waitForSelector(".pane.list .composer input");
  await alice.type(".pane.list .composer input", "Make a note called E2E Scribe Note about the milk");
  await alice.keyboard.press("Enter");
  await alice.waitForSelector(".pane.list .turn[aria-busy=false]", { timeout: 15000 });
  check(
    await alice.evaluate(async () => !document.querySelector(".pane.list .action") && !(await fetch("/api/tree").then((r) => r.json())).notes.some((n) => n.title === "E2E Scribe Note")),
    "at Read only, Scribe answers without acting: no card, no note made",
  );
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-scribe-read.png") });
  // At Add, the same question makes the note, with a card to undo it.
  await alice.goto(`${base2}/#/settings`);
  await alice.waitForSelector("#scribe-access");
  await alice.select("#scribe-access", "add");
  await alice.waitForFunction(() => document.body.innerText.includes("Scribe saved"));
  await alice.click(".settings-layer .back");
  await alice.waitForFunction(() => !document.querySelector(".settings-layer"));
  await alice.evaluate(() => (location.hash = "#/ask"));
  await alice.waitForSelector(".pane.list .composer input");
  await alice.type(".pane.list .composer input", "Make a note called E2E Scribe Note about the milk");
  await alice.keyboard.press("Enter");
  await alice.waitForSelector(".pane.list .turn .action", { timeout: 15000 });
  check(await alice.evaluate(() => document.querySelector(".pane.list .action .t")?.textContent === "E2E Scribe Note"), "at Add, Scribe's change shows as a card with the note's title and an Undo");
  await alice.waitForSelector(".pane.list .turn[aria-busy=false]", { timeout: 15000 });
  const scribeNote = await alice.evaluate(async () => (await fetch("/api/tree").then((r) => r.json())).notes.find((n) => n.title === "E2E Scribe Note")?.id);
  check(!!scribeNote, "the note Scribe made is in the tree");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-scribe-action.png") });
  await alice.click(".pane.list .action button::-p-text(Undo)");
  await alice.waitForFunction(
    async (id) => !(await fetch("/api/tree").then((r) => r.json())).notes.some((n) => n.id === id),
    { timeout: 15000, polling: 500 },
    scribeNote,
  );
  await alice.waitForFunction(() => !!document.querySelector(".pane.list .action.undone"), { timeout: 5000 });
  check(true, "Undo takes Scribe's note back and strikes the card");
  // Undo trashed the note; take it out of the trash so the Trash checks start clean.
  await alice.evaluate(async (id) => {
    await fetch(`/api/trash/note/${id}`, { method: "DELETE" });
  }, scribeNote);
  // At Full, Scribe renames a notebook without searching first: its card shows the old and new
  // names, Undo puts the name back, and the card opens the notebook.
  const shelf = await alice.evaluate(async () => {
    await fetch("/api/me/scribe", { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify({ access: "full" }) });
    const r = await fetch("/api/notebooks", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ name: "E2E Shelf" }) });
    return (await r.json()).id;
  });
  await alice.reload();
  await alice.waitForSelector(".pane.list .composer input");
  await alice.type(".pane.list .composer input", "Add an emoji to E2E Shelf");
  await alice.keyboard.press("Enter");
  await alice.waitForSelector(".pane.list .turn:last-child[aria-busy=false]", { timeout: 15000 });
  const renamed = await alice.evaluate(() => {
    const turn = document.querySelector(".pane.list .turn:last-child");
    return [turn.querySelector(".action .t")?.textContent, turn.querySelector(".action .sub")?.textContent, turn.querySelector(".answer")?.textContent, !!turn.querySelector(".cards")].join("|");
  });
  check(renamed === "E2E Shelf|📚 E2E Shelf|Renamed it.|false", `at Full, Scribe renames a notebook without a search, shown as a card (${renamed})`);
  const shelfName = () => alice.evaluate(async (id) => (await fetch("/api/tree").then((r) => r.json())).notebooks.find((n) => n.id === id)?.name, shelf);
  check((await shelfName()) === "📚 E2E Shelf", "the notebook has its new name");
  await alice.click(".pane.list .turn:last-child .action button::-p-text(Undo)");
  await alice.waitForFunction(() => !!document.querySelector(".pane.list .turn:last-child .action.undone"), { timeout: 5000 });
  check((await shelfName()) === "E2E Shelf", "Undo puts the notebook's name back");
  await alice.click(".pane.list .turn:last-child .action .body");
  await alice.waitForFunction((id) => location.hash === `#/nb/${id}`, { timeout: 5000 }, shelf);
  check(true, "a notebook's card opens the notebook");
  await alice.evaluate(async (id) => {
    await fetch("/api/me/scribe", { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify({ access: "add" }) });
    await fetch(`/api/notebooks/${id}`, { method: "DELETE" });
    await fetch(`/api/trash/notebook/${id}`, { method: "DELETE" });
  }, shelf);
  // Back to the note the later checks start from.
  await alice.evaluate((h) => (location.hash = h), askedNote);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("cheese"));

  // An Evernote export picked in Settings becomes a notebook of its notes, with photos and checkboxes.
  await alice.click("nav button[aria-label='Settings']");
  const [enexPicker] = await Promise.all([alice.waitForFileChooser(), alice.click(".settings-layer ::-p-text(Import…)")]);
  await enexPicker.accept([join(root, "server/tests/evernote.enex")]);
  await alice.waitForFunction(() => document.querySelector(".toast")?.innerText.includes("Imported 2 notes"), { timeout: 10000 });
  await alice.click(".toast ::-p-text(Show)");
  await alice.waitForFunction(() => !document.querySelector(".settings-layer") && document.querySelector(".hero h1")?.textContent === "evernote");
  await alice.click(".pane.list .note-title ::-p-text(Groceries)");
  await alice.waitForSelector(".cm-attachment img", { timeout: 5000 });
  check(await alice.evaluate(() => document.querySelector(".cm-content").innerText.includes("Eggs & bacon")), "an imported Evernote note shows its photo and checkboxes");
  await alice.click("nav .row ::-p-text(Tasks)");
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task .text")].some((t) => t.textContent === "Eggs & bacon"), { timeout: 5000 });
  check(true, "an Evernote checkbox shows in Tasks");
  await alice.evaluate((h) => (location.hash = h), askedNote);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("cheese"));

  // A zip picked in Settings becomes a notebook with its folders inside, and the toast's Show opens it.
  const beforeImport = await alice.evaluate(() => location.hash);
  const vault = join(data, "vault");
  mkdirSync(join(vault, "Vault/Trips"), { recursive: true });
  writeFileSync(join(vault, "Vault/Trips/Lisbon.md"), "pastel de nata");
  writeFileSync(join(vault, "Vault/Ideas.md"), "# Ideas\nfly");
  spawnSync("zip", ["-qr", join(data, "Vault.zip"), "Vault"], { cwd: vault });
  await alice.click("nav button[aria-label='Settings']");
  const [importer] = await Promise.all([alice.waitForFileChooser(), alice.click(".settings-layer ::-p-text(Import…)")]);
  await importer.accept([join(data, "Vault.zip")]);
  await alice.waitForFunction(() => document.querySelector(".toast")?.innerText.includes("Imported 2 notes"), { timeout: 5000 });
  await alice.click(".toast ::-p-text(Show)");
  await alice.waitForFunction(() => !document.querySelector(".settings-layer") && document.querySelector(".hero h1")?.textContent === "Vault");
  check(await alice.evaluate(() => document.body.innerText.includes("Trips") && document.body.innerText.includes("Ideas")), "an imported zip becomes a notebook with its folders and notes");

  // Markdown dropped on the window lands in the folder you're in, even dropped on the editor.
  if (process.env.SHOTS) {
    // Keep a drag going while the shot is taken; the overlay leaves when dragover stops.
    await alice.evaluate(() => {
      const dt = new DataTransfer();
      dt.items.add(new File(["x"], "x.md"));
      window.__drag = setInterval(() => document.body.dispatchEvent(new DragEvent("dragover", { dataTransfer: dt, bubbles: true, cancelable: true })), 50);
    });
    await alice.waitForSelector(".drop-target");
    await new Promise((r) => setTimeout(r, 300));
    await alice.screenshot({ path: join(process.env.SHOTS, "desktop-drop-import.png") });
    await alice.evaluate(() => clearInterval(window.__drag));
    await alice.waitForFunction(() => !document.querySelector(".drop-target"));
  }
  await alice.evaluate(() => {
    const dt = new DataTransfer();
    dt.items.add(new File(["- tent\n- stove"], "Camping.md", { type: "text/markdown" }));
    const at = document.querySelector(".cm-content") ?? document.body;
    at.dispatchEvent(new DragEvent("dragover", { dataTransfer: dt, bubbles: true, cancelable: true }));
    at.dispatchEvent(new DragEvent("drop", { dataTransfer: dt, bubbles: true, cancelable: true }));
  });
  await alice.waitForFunction(() => [...document.querySelectorAll(".note-title")].some((t) => t.textContent.trim() === "Camping"), { timeout: 5000 });
  check(await alice.evaluate(() => document.querySelector(".hero h1")?.textContent === "Vault" && !document.querySelector(".drop-target")), "dropped Markdown imports into the open notebook");

  // The sidebar lists a folder's notebooks first, then its notes A–Z, and a note row opens the note.
  const sidebar = () => alice.evaluate(() => [...document.querySelectorAll("nav .row .label")].map((l) => l.textContent));
  await alice.waitForFunction(() => [...document.querySelectorAll("nav .note-row .label")].some((l) => l.textContent === "Camping"));
  const nbIdOf = (name) => alice.evaluate((name) => fetch("/api/tree").then((r) => r.json()).then((t) => t.notebooks.find((n) => n.name === name).id), name);
  // Folders start folded; going to Vault unfolded it, but Trips inside stays folded.
  const rows = await sidebar();
  const at = (name) => rows.indexOf(name);
  check(at("Vault") < at("Trips") && at("Trips") < at("Camping") && at("Camping") < at("Ideas") && at("Lisbon") === -1, `sidebar shows folders, then notes, with sub-folders folded (${rows})`);
  check(rows[0] === "Scribe" && rows[1] === "Tasks" && rows[2] === "Recent" && rows.at(-1) === "Trash", "the sidebar starts with Scribe, Tasks and Recent and ends with Trash, after the folders");
  await alice.click("nav button[aria-label=\"Show what's in Trips\"]");
  await alice.waitForFunction(() => [...document.querySelectorAll("nav .note-row .label")].some((l) => l.textContent === "Lisbon"));
  check(true, "unfolding a notebook shows its notes");
  const saved = await alice.evaluate(() => JSON.parse(localStorage.getItem("gnotes.folds")));
  check(JSON.stringify(saved) === JSON.stringify([await nbIdOf("Trips")]), "only folders unfolded by hand are remembered");

  // The sidebar's edge drags wider, and the width comes back after a reload.
  const edge = await (await alice.$(".resize")).boundingBox();
  await alice.mouse.move(edge.x + 4, 300);
  await alice.mouse.down();
  await alice.mouse.move(edge.x + 84, 300, { steps: 5 });
  await alice.mouse.up();
  const wide = await alice.evaluate(() => document.querySelector(".pane.sidebar").getBoundingClientRect().width);
  check(Math.abs(wide - 340) <= 2, `the sidebar drags wider (${wide}px)`);
  await alice.reload();
  await reloaded(alice);
  check(Math.abs((await alice.evaluate(() => document.querySelector(".pane.sidebar").getBoundingClientRect().width)) - 340) <= 2, "the sidebar keeps its width after a reload");
  await alice.click(".resize", { count: 2 });
  await alice.waitForFunction(() => Math.abs(document.querySelector(".pane.sidebar").getBoundingClientRect().width - 260) <= 2);
  await alice.click("nav .note-row ::-p-text(Ideas)");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("fly"));
  check(await alice.evaluate(() => document.querySelector("nav .row.selected .label")?.textContent === "Ideas"), "a sidebar note opens and takes the highlight from its folder");

  // Wide screens in a folder use two panes: the note covers the folder's page, and Back returns to it.
  const panes = () => alice.evaluate(() => ["list", "editor"].filter((p) => getComputedStyle(document.querySelector(`.pane.${p}`)).display !== "none"));
  check(JSON.stringify(await panes()) === '["editor"]', "an open note fills the main pane in a folder");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-two-pane-note.png") });
  await alice.click(".pane.editor header button[aria-label='Back to Vault']");
  await alice.waitForFunction(() => !location.hash.includes("/note/"));
  check(JSON.stringify(await panes()) === '["list"]', "Back shows the folder's page in its place");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-two-pane-folder.png") });
  await alice.click("nav .row ::-p-text(Recent)");
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Recent");
  check(JSON.stringify(await panes()) === '["list"]', "Recent fills the main pane like a folder");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-two-pane-recent.png") });
  await alice.click(".pane.list .note ::-p-text(Ideas)");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("fly"));
  check(JSON.stringify(await panes()) === '["editor"]', "a note opened from Recent covers it");
  await alice.click(".pane.editor header button[aria-label='Back to Recent']");
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Recent" && !location.hash.includes("/note/"));
  await alice.click("nav .row ::-p-text(Vault)");
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Vault");

  // Pointing at a folder in the sidebar shows a + that makes a notebook or a note inside it.
  await alice.hover("nav li:has(button[aria-label='New in Vault'])");
  await alice.click("nav button[aria-label='New in Vault']");
  await alice.waitForSelector(".popover [role=menuitem]");
  if (process.env.SHOTS) await (await new Promise((r) => setTimeout(r, 300)), alice.screenshot({ path: join(process.env.SHOTS, "desktop-sidebar-add.png") }));
  if (process.env.SHOTS) {
    // A row without sub-notebooks, in dark: the + sits where its count was.
    await alice.keyboard.press("Escape");
    await alice.emulateMediaFeatures([{ name: "prefers-color-scheme", value: "dark" }]);
    await alice.hover("nav li:has(button[aria-label='New in Trips'])");
    await new Promise((r) => setTimeout(r, 300));
    await alice.screenshot({ path: join(process.env.SHOTS, "desktop-sidebar-add-dark.png"), clip: { x: 0, y: 0, width: 600, height: 260 } });
    await alice.emulateMediaFeatures([]);
    await alice.click("nav button[aria-label='New in Vault']");
    await alice.waitForSelector(".popover [role=menuitem]");
  }
  await alice.click(".popover ::-p-text(New Notebook)");
  await alice.type("dialog input", "Packing");
  await alice.click("dialog button[type=submit]");
  await closed(alice);
  // You stay where you were: the new row shows in the list, and the toast's Open goes inside.
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .folder-row .name")].some((e) => e.textContent.trim() === "Packing"));
  check(await alice.evaluate(() => document.querySelector(".hero h1")?.textContent === "Vault" && document.querySelector(".toast")?.innerText.includes("Created Packing")), "making a notebook stays on the list, shows its row and says Created");
  await alice.click(".toast ::-p-text(Open)");
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Packing" && document.querySelector(".hero .crumbs")?.textContent.includes("Vault"));
  check(true, "the sidebar + makes a notebook inside the folder you point at, and Open goes inside");
  // The empty folder page offers New Note itself; it opens a note in this folder, and leaving it blank puts the page back.
  await alice.click(".pane.list .status button.suggested");
  await alice.waitForSelector(".pane.editor .cm-content[contenteditable=true]");
  await alice.click(".pane.editor header button[aria-label='Back to Packing']");
  await alice.waitForFunction(() => document.querySelector(".pane.list .status")?.textContent.includes("Empty Notebook"));
  check(true, "New Note on an empty folder page opens a note in that folder");
  await alice.hover("nav li:has(button[aria-label='New in Packing'])");
  await alice.click("nav button[aria-label='New in Packing']");
  await alice.click(".popover ::-p-text(New Note)");
  await alice.waitForSelector(".pane.editor .cm-content[contenteditable=true]");
  await alice.keyboard.type("Socks");
  await alice.waitForFunction(() => [...document.querySelectorAll(".note-title")].some((t) => t.textContent.trim() === "Socks"));
  check(await alice.evaluate(() => document.querySelector(".hero h1")?.textContent === "Packing"), "the sidebar + makes a note inside the folder you point at");

  // Pinning a note from its actions puts it at the top of the folder's list, with a pin glyph on its row:
  // a newer note "Later" goes in first, then the older "Socks" is pinned above it.
  // Socks is still open in the editor, so wait for the new, empty note to replace it before typing.
  const socksHash = await alice.evaluate(() => location.hash);
  await alice.hover("nav li:has(button[aria-label='New in Packing'])");
  await alice.click("nav button[aria-label='New in Packing']");
  await alice.click(".popover ::-p-text(New Note)");
  await alice.waitForFunction((h) => location.hash !== h && document.querySelector(".pane.editor .cm-content[contenteditable=true]")?.textContent.trim() === "", {}, socksHash);
  await alice.focus(".pane.editor .cm-content");
  await alice.keyboard.type("Later");
  await alice.waitForFunction(() => [...document.querySelectorAll(".note-title")].some((t) => t.textContent.trim() === "Later"));
  await alice.click(".pane.editor header button[aria-label='Back to Packing']");
  await alice.waitForFunction(() => document.querySelector(".pane.list .note")?.textContent.includes("Later"));
  await alice.evaluate(() => [...document.querySelectorAll(".pane.list .note")].find((b) => b.textContent.includes("Socks")).click());
  await alice.waitForFunction(() => document.querySelector(".pane.editor .cm-content[contenteditable=true]")?.textContent.includes("Socks"));
  // The note's role arrives a moment after it opens; until then its menu has only the insert actions.
  for (let i = 0; i < 20; i++) {
    if ((await openNoteActions(alice)).includes("Pin")) break;
    await alice.keyboard.press("Escape");
    await alice.waitForFunction(() => !document.querySelector("[role=menuitem]"));
    await new Promise((r) => setTimeout(r, 250));
  }
  await alice.evaluate(() => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.trim() === "Pin").click());
  await alice.click(".pane.editor header button[aria-label='Back to Packing']");
  await alice.waitForFunction(() => {
    const rows = [...document.querySelectorAll(".pane.list .note")];
    return rows[0]?.querySelector(".pin-badge") && rows[0].textContent.includes("Socks") && rows[1]?.textContent.includes("Later") && !rows[1].querySelector(".pin-badge");
  });
  check(true, "pinning a note puts it at the top of its folder's list, with a pin glyph");

  // Desktop drag and drop: a note from the list and a notebook in the sidebar move onto sidebar folders.
  const tree = () => alice.evaluate(() => fetch("/api/tree").then((r) => r.json()));
  const nbId = async (name) => (await tree()).notebooks.find((n) => n.name === name).id;
  const socks = (await tree()).notes.find((n) => n.title === "Socks").id;
  await dragTo(alice, "nav .note-row ::-p-text(Socks)", "nav li:has(button[aria-label='New in Trips']) .row", "desktop-drag-note");
  await alice.waitForFunction(() => document.querySelector(".toast")?.innerText.includes("Moved to Trips"));
  check((await tree()).notes.find((n) => n.id === socks).notebook_id === (await nbId("Trips")), "a note dragged onto a sidebar notebook moves there");
  if (process.env.SHOTS) await alice.emulateMediaFeatures([{ name: "prefers-color-scheme", value: "dark" }]);
  await dragTo(alice, "nav li:has(button[aria-label='New in Packing']) .row", "nav li:has(button[aria-label='New in Notes']) .row", "desktop-drag-notebook-dark");
  if (process.env.SHOTS) await alice.emulateMediaFeatures([]);
  check(dragLit.length === 1 && dragLit[0] === "Notes", `only the folder under the drag lights up (${dragLit})`);
  await alice.waitForFunction(() => document.querySelector(".toast")?.innerText.includes("Moved to Notes"));
  check((await tree()).notebooks.find((n) => n.name === "Packing").parent_id === null, "a notebook dragged onto Notes moves to the top");
  await alice.click(".toast ::-p-text(Undo)");
  await alice.waitForFunction(async (vault) => (await fetch("/api/tree").then((r) => r.json())).notebooks.find((n) => n.name === "Packing").parent_id === vault, {}, await nbId("Vault"));
  check(true, "Undo puts a dragged notebook back");
  await dragTo(alice, "nav li:has(button[aria-label='New in Vault']) .row", "nav li:has(button[aria-label='New in Trips']) .row");
  await new Promise((r) => setTimeout(r, 400));
  check((await tree()).notebooks.find((n) => n.name === "Vault").parent_id === null, "a notebook can't be dropped inside itself");
  // Nested rows carry a colored line per level, and Collapse All folds every notebook under the heading.
  check(await alice.evaluate(() => [...document.querySelectorAll("nav .row")].find((r) => r.textContent.trim() === "Lisbon")?.querySelectorAll(".guide").length === 2), "a row two levels down shows two level lines");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-sidebar-guides.png") });
  await alice.click("nav button[aria-label='Collapse all in Notes']");
  await alice.waitForFunction(() => ![...document.querySelectorAll("nav .row .guide")].length);
  check(await alice.evaluate(() => !document.querySelector("nav button[aria-label='Collapse all in Notes']")), "Collapse All folds every notebook, then steps aside");
  await alice.evaluate((hash) => (location.hash = hash), beforeImport);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));

  // Inside a nested notebook the list shows its path and name, and its notes show a notebook chip.
  const kitchen = await alice.evaluate(async () => {
    const post = (path, body) => fetch(`/api${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) }).then((r) => r.json());
    const home = await post("/notebooks", { name: "Home", parent_id: null });
    const kitchen = await post("/notebooks", { name: "Kitchen", parent_id: home.id });
    return kitchen.id;
  });
  await alice.evaluate((id) => (location.hash = `#/nb/${id}`), kitchen);
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Kitchen" && document.querySelector(".hero .crumbs")?.textContent.includes("Home"));
  check(true, "nested notebook shows its path and name");
  // A shared notebook says so under its name: who it's shared with for the owner, who shared it for the others.
  createUser("dave", "Dave");
  const club = await alice.evaluate(async () => {
    const post = (path, body) => fetch(`/api${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) }).then((r) => r.json());
    const club = (await post("/notebooks", { name: "Club", parent_id: null })).id;
    const share = (await post("/shares", { resource_type: "notebook", resource_id: club, username: "dave", role: "editor" })).id;
    return { club, share };
  });
  await alice.evaluate((id) => (location.hash = `#/nb/${id}`), club.club);
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Club" && document.querySelector(".hero-text .dim")?.textContent.startsWith("Shared with Dave"));
  check(true, "the owner's shared notebook says who it's shared with");
  const dave = await login(browser, "dave");
  await dave.evaluate((id) => (location.hash = `#/nb/${id}`), club.club);
  await dave.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Club");
  const daveSub = await dave.$eval(".hero-text .dim", (e) => e.textContent);
  check(daveSub === "Shared by Alice · can edit", `a notebook shared with you says who shared it (${daveSub})`);
  // Shared sits up top with Tasks, Recent, Tags and Today, with its own icon, and what's shared with you folds under it.
  const daveTop = await dave.evaluate(() =>
    [...document.querySelectorAll("nav .scroll > .group:first-child .row")].map((r) => [r.querySelector(".label").textContent, !!r.querySelector("svg")]),
  );
  check(
    JSON.stringify(daveTop.slice(1).map(([l]) => l)) === '["Tasks","Recent","Tags","Today","Shared","Club"]' && daveTop.every(([, icon]) => icon),
    `Shared is a top row with an icon, the shared notebook under it (${JSON.stringify(daveTop)})`,
  );
  if (process.env.SHOTS) await dave.screenshot({ path: join(process.env.SHOTS, "desktop-sidebar-shared.png") });
  await dave.browserContext().close();
  await alice.evaluate((id) => fetch(`/api/shares/${id}`, { method: "DELETE" }), club.share);
  await alice.evaluate((id) => (location.hash = `#/nb/${id}`), kitchen);
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Kitchen");
  // The notebook menu floats above the editor pane instead of being clipped by the list.
  await alice.click(".list header button[aria-label='Notebook menu']");
  await alice.waitForSelector(".popover [role=menuitem]");
  check(
    await alice.evaluate(() => {
      const pop = document.querySelector(".popover");
      return pop.parentElement === document.body && [...pop.querySelectorAll("[role=menuitem]")].every((it) => {
        const b = it.getBoundingClientRect();
        return pop.contains(document.elementFromPoint(b.right - 6, b.top + b.height / 2));
      });
    }),
    "the notebook menu sits above every pane",
  );
  await alice.keyboard.press("Escape");
  await alice.waitForFunction(() => !document.querySelector(".popover"));
  // A code block without a language gets colors from a best guess; its picker writes the language after the fence.
  await alice.click(".list header button[aria-label='New Note']");
  await alice.waitForSelector(".cm-content[contenteditable=true]");
  await alice.keyboard.type("Snippets\n```\nconst greet = (name) => name;\n```\nend");
  await alice.evaluate(() => document.activeElement?.blur());
  await alice.waitForFunction(() => document.querySelector(".cm-code .tok-keyword")?.textContent === "const", { timeout: 5000 });
  check(
    await alice.$eval(".cm-code-lang select", (s) => s.options[s.selectedIndex].text === "JavaScript (guess)" && !document.querySelector(".cm-content").innerText.includes("```")),
    "an unlabeled code block is colored as its guessed language, with the fences hidden",
  );
  await alice.select(".cm-code-lang select", "python");
  await alice.waitForFunction(() => document.querySelector(".cm-code-lang select")?.value === "python");
  // The picker is drawn from the text, so a new selection that sticks means the fence changed.
  check(await alice.$eval(".cm-code-lang select", (s) => s.options[s.selectedIndex].text === "Python"), "the language picker sets the block's language");
  await alice.select(".cm-code-lang select", "lua");
  await alice.waitForFunction(() => document.querySelector(".cm-code-lang select")?.value === "lua");
  check(await alice.$eval(".cm-code-lang select", (s) => s.options[s.selectedIndex].text === "Lua"), "the picker offers Lua");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-code-block.png") });
  // "/" opens a menu of styles and things to add; typing narrows it and Enter picks.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type("\n/");
  await alice.waitForSelector(".cm-slash li");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-slash-menu.png") });
  await alice.keyboard.type("subh");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "Subheading");
  // The menu ignores Enter for a moment after it changes, so a fast typist doesn't pick by accident.
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.keyboard.type("Later");
  await alice.waitForFunction(() => [...document.querySelectorAll(".cm-line.cm-h3")].some((l) => l.textContent.includes("Later")));
  check(await alice.evaluate(() => !document.querySelector(".cm-slash") && !document.querySelector(".cm-content").innerText.includes("/")), "the slash menu turns the line into a subheading and takes the slash with it");
  await alice.keyboard.type(" /code");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "Code Block");
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.keyboard.type("SELECT 1 FROM t;");
  await alice.evaluate(() => document.activeElement?.blur());
  await alice.waitForFunction(() => document.querySelectorAll(".cm-code-lang").length === 2);
  check(await alice.$$eval(".cm-code-lang select", (s) => s[1].options[s[1].selectedIndex].text === "SQL (guess)"), "the slash menu adds a code block under the line, ready to type into");
  const sql = await alice.evaluateHandle(() => [...document.querySelectorAll(".cm-code")].find((l) => l.textContent.includes("SELECT")));
  await sql.click();
  await alice.keyboard.press("End");
  await alice.keyboard.type(" /");
  await new Promise((r) => setTimeout(r, 300));
  check(!(await alice.$(".cm-slash")), "a slash inside code is just a slash");
  for (let i = 0; i < 2; i++) await alice.keyboard.press("Backspace");
  for (const [word, label, widget] of [["table", "table", ".cm-table-widget"], ["kanban", "kanban board", ".cm-kanban-widget"]]) {
    // Back into the note's text from wherever the last insert left the cursor.
    await alice.evaluate(() => document.activeElement?.blur());
    await (await alice.evaluateHandle(() => [...document.querySelectorAll(".cm-line")].find((l) => l.textContent === "end"))).click();
    await alice.keyboard.down("Control");
    await alice.keyboard.press("End");
    await alice.keyboard.up("Control");
    await alice.keyboard.type(`\n/${word}`);
    await alice.waitForFunction((w) => document.querySelector(".cm-slash li[aria-selected]")?.textContent.toLowerCase() === w, {}, label);
    await new Promise((r) => setTimeout(r, 150));
    await alice.keyboard.press("Enter");
    await alice.waitForSelector(widget, { timeout: 5000 });
  }
  check(true, "the slash menu adds a table and a board");
  // The Divider writes a rule on its own line, with the caret on the empty line under it.
  await alice.evaluate(() => document.activeElement?.blur());
  await (await alice.evaluateHandle(() => [...document.querySelectorAll(".cm-line")].find((l) => l.textContent === "end"))).click();
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  await alice.keyboard.type("\n/div");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "Divider");
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(
    () => {
      const view = document.querySelector(".cm-content").cmTile.root.view;
      const line = view.state.doc.lineAt(view.state.selection.main.head);
      return view.state.doc.line(line.number - 1).text === "---" && line.text === "";
    },
    { timeout: 3000 },
  );
  check(await alice.evaluate(() => !document.querySelector(".cm-slash")), "/div leaves a rule on its own line with the caret on the empty line under it, and closes the menu");
  // Emoji by name: ":tac" opens a list, and a whole ":thumbsup:" turns into the emoji as you type it.
  await alice.evaluate(() => document.activeElement?.blur());
  await (await alice.evaluateHandle(() => [...document.querySelectorAll(".cm-line")].find((l) => l.textContent === "end"))).click();
  await alice.keyboard.press("End");
  await alice.keyboard.type(" :tac");
  await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent.includes(":taco:"), { timeout: 5000 });
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-emoji.png") });
  await new Promise((r) => setTimeout(r, 150));
  await alice.keyboard.press("Enter");
  await alice.keyboard.type(" :thumbsup: at 10:30");
  await alice.waitForFunction(() => [...document.querySelectorAll(".cm-line")].some((l) => l.textContent === "end 🌮 👍 at 10:30"), { timeout: 3000 });
  check(true, "emoji come from :name, and a whole :name: turns into one, leaving times alone");
  // Pointing at a block shows a grip beside it; dragging the grip moves the block, nested items and all.
  await alice.keyboard.down("Control");
  await alice.keyboard.press("End");
  await alice.keyboard.up("Control");
  // Lists continue on Enter; two spaces before the marker nest an item.
  await alice.keyboard.type("\n- one\ntwo\n");
  await alice.keyboard.press("Home");
  await alice.keyboard.type("  ");
  await alice.keyboard.press("End");
  // Enter on an empty nested item steps back out a level.
  await alice.keyboard.type("two child\n\nthree");
  await alice.evaluate(() => document.activeElement?.blur());
  const lineBox = (t) => alice.evaluate((t) => {
    const r = [...document.querySelectorAll(".cm-line")].find((l) => l.textContent.replace("•", "").trim() === t).getBoundingClientRect();
    return { x: r.x, y: r.y, w: r.width, h: r.height };
  }, t);
  // The note refetches its lists when the tree changes after the blur, which can re-lay out the editor
  // under a resting pointer, so point again until the grip shows.
  let two;
  for (let i = 0; i < 20; i++) {
    two = await lineBox("two");
    await alice.mouse.move(two.x + 59, two.y + two.h / 2);
    await alice.mouse.move(two.x + 60, two.y + two.h / 2);
    if (await alice.waitForSelector(".cm-drag-grip.shown", { timeout: 500 }).then(() => true, () => false)) break;
  }
  await alice.waitForSelector(".cm-drag-grip.shown", { timeout: 2000 });
  const grip = await (await alice.$(".cm-drag-grip")).boundingBox();
  check(Math.abs(grip.y + grip.height / 2 - (two.y + two.h / 2)) < 4 && grip.x + grip.width <= two.x + 30, "pointing at a list item shows a grip beside it");
  check(await alice.$eval(".cm-drag-grip.shown", (g) => g.title === "Drag to move"), "a note only you edit doesn't say who wrote each line");
  // No pause after typing: a drag is its own undo step even less than a second after the typing.
  // Measure again after the wait: a late refetch can shift the lines, and a stale grip position
  // would pick up the wrong block.
  const two2 = await lineBox("two");
  await alice.mouse.move(two2.x + 59, two2.y + two2.h / 2);
  await alice.mouse.move(two2.x + 60, two2.y + two2.h / 2);
  await alice.waitForFunction((y) => { const g = document.querySelector(".cm-drag-grip.shown")?.getBoundingClientRect(); return g && Math.abs(g.y + g.height / 2 - y) < 4; }, { timeout: 3000 }, two2.y + two2.h / 2);
  const grip2 = await (await alice.$(".cm-drag-grip")).boundingBox();
  Object.assign(grip, grip2);
  const one = await lineBox("one");
  await alice.mouse.move(grip.x + grip.width / 2, grip.y + grip.height / 2);
  await alice.mouse.down();
  for (let i = 1; i <= 8; i++) await alice.mouse.move(grip.x + grip.width / 2, grip.y + grip.height / 2 + ((one.y + 2 - grip.y - grip.height / 2) * i) / 8);
  await alice.waitForSelector(".cm-drop-marker.shown");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-drag-block.png") });
  await alice.mouse.up();
  const order = await alice.$$eval(".cm-line", (ls) => ls.map((l) => l.textContent.replace("•", "").trim()).filter((t) => ["one", "two", "two child", "three"].includes(t)).join(","));
  check(order === "two,two child,one,three", `dragging a list item's grip moves it with its nested item (${order})`);
  // Click a plain line: the middle of the note can be a board's title field, which has its own undo.
  const three = await lineBox("three");
  await alice.mouse.click(three.x + 80, three.y + three.h / 2);
  await alice.waitForFunction(() => document.activeElement?.classList.contains("cm-content"));
  await alice.keyboard.down("Control");
  await alice.keyboard.press("z");
  await alice.keyboard.up("Control");
  await alice.evaluate(() => document.activeElement?.blur());
  const undone = await alice.$$eval(".cm-line", (ls) => ls.map((l) => l.textContent.replace("•", "").trim()).filter((t) => ["one", "two", "two child", "three"].includes(t)).join(","));
  check(undone === "one,two,two child,three", `one Ctrl+Z puts a dragged block back (${undone})`);
  // The note covers the folder's page; Back returns to it.
  await alice.goBack();
  await alice.waitForSelector(".list header button[aria-label='New Note']", { visible: true });
  await alice.click(".list header button[aria-label='New Note']");
  await alice.waitForSelector(".cm-content[contenteditable=true]");
  // A new note takes focus once its content is ready; typing before that goes nowhere.
  await alice.waitForFunction(() => document.activeElement?.classList.contains("cm-content"));
  // The "Title" hint is drawn by the line, not an inline widget that would push the caret off the title.
  check(await alice.$eval(".cm-line", (l) => l.classList.contains("cm-title-empty") && !l.querySelector("[contenteditable=false]")), "an empty title line has only the caret on it");
  await alice.keyboard.type("Pantry");
  // The text has to be on the server before the page moves on, or the note comes back empty.
  await alice.waitForFunction(async () => (await (await fetch("/api/tree")).json()).notes.some((n) => n.title === "Pantry"), { timeout: 10000 });
  await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.trim() === "Home › Kitchen");
  check(true, "a note in a notebook shows the notebook chip");
  if (process.env.SHOTS) await (await new Promise((r) => setTimeout(r, 400)), alice.screenshot({ path: join(process.env.SHOTS, "desktop-notebook.png") }));

  // Folders: make a sub-notebook from the notebook menu, see it listed in its parent, and move a note into it.
  const pantry = await alice.evaluate(() => location.hash.match(/note\/([0-9a-f-]{36})/)[1]);
  await alice.evaluate(() => {
    const kitchen = location.hash.match(/nb\/([0-9a-f-]{36})/)[1];
    location.hash = `#/nb/${kitchen}`;
  });
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Kitchen");
  await alice.click(".hero .crumbs button.crumb:not(.root)");
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Home");
  await alice.click(".pane.list header button[aria-label='New Notebook']");
  await alice.type("#new-notebook input", "Garage");
  await alice.click("dialog button[form=new-notebook]");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Home" && [...document.querySelectorAll(".pane.list .folder-row .name")].some((e) => e.textContent.trim() === "Garage"));
  check(true, "a notebook is made inside another the same way as at the top");
  await alice.waitForFunction(() => {
    const names = [...document.querySelectorAll(".pane.list .folder-row .name")].map((e) => e.textContent.trim());
    return names.join(",") === "Garage,Kitchen";
  });
  check(true, "a notebook lists its sub-notebooks as folders");
  // A right-click on a row offers its actions in place, without opening it or the browser's own menu.
  const listHash = await alice.evaluate(() => location.hash);
  await alice.click(".pane.list .folder-row ::-p-text(Kitchen)", { button: "right" });
  await alice.waitForSelector(".popover[aria-label=Kitchen] [role=menuitem]");
  const folderActions = await alice.$$eval(".popover [role=menuitem]", (els) => els.map((e) => e.textContent.trim()).join(","));
  check(folderActions === "Export,Move to…,Rename…,Share…,Move to Trash" && (await alice.evaluate(() => location.hash)) === listHash, `right-clicking a notebook row shows its actions and stays put (${folderActions})`);
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-row-menu.png") });
  await alice.keyboard.press("Escape");
  await alice.waitForFunction(() => !document.querySelector(".popover"));
  // Export downloads the notebook as a zip the app's own Import reads back.
  const exportStatus = await alice.evaluate(async () => {
    const id = (await (await fetch("/api/tree")).json()).notebooks.find((n) => n.name === "Kitchen").id;
    const r = await fetch(`/api/notebooks/${id}/export`);
    return [r.status, r.headers.get("content-type")];
  });
  check(exportStatus[0] === 200 && exportStatus[1] === "application/zip", `a notebook's export downloads as a zip (${exportStatus.join(", ")})`);
  await alice.evaluate((id) => (location.hash = `${location.hash}/note/${id}`), pantry);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("Pantry"));
  await noteAction(alice, "Move to…");
  await alice.waitForSelector("dialog [aria-label=Destinations]");
  await alice.evaluate(() => [...document.querySelectorAll("dialog [aria-label=Destinations] button")].find((b) => b.textContent.trim() === "Garage").click());
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.trim() === "Home › Garage");
  check(true, "a note moves to another notebook");
  // Moving from the sheet has Undo, like a drag.
  await alice.click(".toast ::-p-text(Undo)");
  await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.trim() === "Home › Kitchen");
  check(true, "Undo in the Move to toast puts the note back");
  // The sheet makes a notebook to move into, in one go.
  await noteAction(alice, "Move to…");
  await alice.waitForSelector("dialog [aria-label=Destinations]");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-move-sheet.png") });
  await alice.click("dialog ::-p-text(New Notebook…)");
  await alice.type("#move-new-notebook input", "Bins");
  await alice.click("dialog button[form=move-new-notebook]");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.trim() === "Bins" && document.querySelector(".toast")?.innerText.includes("Moved to Bins"));
  check(true, "New Notebook in the Move sheet makes the notebook and moves the note into it");
  // From a row in Recent, the row's own menu moves it back to Garage, without opening it.
  await alice.evaluate(() => (location.hash = "#/all"));
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Recent");
  await alice.click(".pane.list .note ::-p-text(Pantry)", { button: "right" });
  await alice.waitForSelector(".popover [role=menuitem]");
  const noteActions = await alice.$$eval(".popover [role=menuitem]", (els) => els.map((e) => e.textContent.trim()).join(","));
  check(noteActions === "Pin,Move to…,Share…,Move to Trash", `right-clicking a note row shows its actions (${noteActions})`);
  await alice.click(".popover ::-p-text(Move to…)");
  await alice.waitForSelector("dialog [aria-label=Destinations]");
  await alice.evaluate(() => [...document.querySelectorAll("dialog [aria-label=Destinations] button")].find((b) => b.textContent.trim() === "Garage").click());
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".toast")?.innerText.includes("Moved to Garage"));
  check(await alice.evaluate(() => location.hash === "#/all"), "Move to… from a note row's menu moves it, staying on the list");
  await alice.evaluate((id) => (location.hash = `#/all/note/${id}`), pantry);
  await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.trim() === "Home › Garage");

  // Trash: a deleted note waits in the Trash screen and Restore puts it back where it was.
  await noteAction(alice, "Move to Trash");
  await alice.waitForFunction(() => [...document.querySelectorAll(".toast")].some((t) => t.textContent.includes("moved to trash")));
  await alice.evaluate(() => [...document.querySelectorAll("nav .row")].find((b) => b.textContent.trim() === "Trash").click());
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Trash" && document.querySelector(".boxed-list .row")?.textContent.includes("Pantry"));
  check(await alice.evaluate(() => /Deleted .+ · 30 days left/.test(document.querySelector(".boxed-list .row small").textContent)), "the Trash screen lists a deleted note with when it goes for good");
  await alice.evaluate(() => [...document.querySelectorAll(".boxed-list .row")].find((r) => r.textContent.includes("Pantry")).querySelector("button").click());
  await alice.waitForFunction(() => [...document.querySelectorAll(".toast")].some((t) => t.textContent.includes("restored")) && !document.querySelector(".boxed-list"));
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-trash-empty.png") });
  await alice.click(".toast ::-p-text(Show)");
  await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.trim() === "Home › Garage");
  check(true, "Restore on the Trash screen puts the note back in its notebook");

  // Delete Forever takes one item out of the trash for good; Empty Trash takes the rest. Both ask first.
  await alice.evaluate(async () => {
    const post = (path) => fetch(`/api${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: "{}" }).then((r) => r.json());
    for (let i = 0; i < 3; i++) await fetch(`/api/notes/${(await post("/notes")).id}`, { method: "DELETE" });
  });
  await alice.evaluate(() => [...document.querySelectorAll("nav .row")].find((b) => b.textContent.trim() === "Trash").click());
  await alice.waitForFunction(() => document.querySelectorAll(".boxed-list .row").length === 3);
  await alice.click(".boxed-list .row button[aria-label$='forever']");
  await alice.waitForSelector("dialog .destructive-action");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-trash-delete-forever.png") });
  await alice.click("dialog ::-p-text(Cancel)");
  await closed(alice);
  check((await alice.$$(".boxed-list .row")).length === 3, "Cancel keeps the item");
  await alice.click(".boxed-list .row button[aria-label$='forever']");
  await alice.click("dialog .destructive-action");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelectorAll(".boxed-list .row").length === 2);
  check((await (await fetch(`${base}/api/trash`, { headers: { cookie: (await alice.cookies()).map((c) => `${c.name}=${c.value}`).join("; ") } })).json()).length === 2, "Delete Forever removes one item from the trash for good");
  await alice.click("button.empty");
  await alice.click("dialog .destructive-action");
  await closed(alice);
  await alice.waitForFunction(() => document.body.innerText.includes("Trash Is Empty") && !document.querySelector("button.empty"));
  check(true, "Empty Trash deletes the rest and shows the empty state");

  // Deep down, the middle levels fold into a "…" crumb that still reaches them.
  const deepest = await alice.evaluate(async () => {
    const post = (path, body) => fetch(`/api${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) }).then((r) => r.json());
    const tree = await fetch("/api/tree").then((r) => r.json());
    let parent = tree.notebooks.find((n) => n.name === "Garage").id;
    for (const name of ["Shelf", "Box", "Bag", "Pocket"]) parent = (await post("/notebooks", { name, parent_id: parent })).id;
    return parent;
  });
  await alice.evaluate((id) => (location.hash = `#/nb/${id}`), deepest);
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Pocket" && document.querySelector(".hero .crumb.more"));
  const shown = await alice.$$eval(".hero .crumbs button.crumb:not(.root):not(.more)", (els) => els.map((e) => e.textContent.trim()).join(","));
  check(shown === "Home,Box,Bag", `a deep path shows the top and nearest levels (${shown})`);
  check(await alice.evaluate(() => !document.querySelector(".hero .crumbs > :last-child.sep")), "the path ends at its nearest level, without a trailing separator");
  await alice.click(".hero .crumb.more");
  await alice.waitForFunction(() => [...document.querySelectorAll("[role=menuitem]")].some((b) => b.textContent.includes("Garage")));
  await alice.evaluate(() => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.includes("Shelf")).click());
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Shelf");
  check(true, "the folded levels open from the … crumb");
  await alice.evaluate((id) => (location.hash = `#/all/note/${id}`), pantry);
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("Pantry"));

  // A photo picked from the format bar uploads and shows inline.
  // A photo-sized picture of a shopping list, drawn in the page.
  const png = join(data, "list.png");
  const listPng = await alice.evaluate(() => {
    const c = Object.assign(document.createElement("canvas"), { width: 320, height: 200 });
    const g = c.getContext("2d");
    g.fillStyle = "#f6f1e3";
    g.fillRect(0, 0, 320, 200);
    g.fillStyle = "#333";
    g.font = "bold 26px sans-serif";
    g.fillText("SHOPPING LIST", 24, 70);
    g.font = "22px sans-serif";
    g.fillText("Oat milk", 24, 120);
    return c.toDataURL("image/png").split(",")[1];
  });
  writeFileSync(png, Buffer.from(listPng, "base64"));
  const [chooser] = await Promise.all([alice.waitForFileChooser(), alice.click("button[aria-label='Add photo']")]);
  await chooser.accept([png]);
  await alice.waitForFunction(() => document.querySelector(".cm-attachment img")?.naturalWidth === 320, { timeout: 5000 });
  check(true, "a picked photo uploads and shows in the note");
  const [fromActions] = await Promise.all([alice.waitForFileChooser({ timeout: 3000 }), noteAction(alice, "Photo")]);
  await fromActions.cancel();
  check(true, "Photo in the note's actions opens the photo picker");
  // Reading its text is on demand: nothing happens until Get Text, shown while pointing at the photo.
  await new Promise((r) => setTimeout(r, 1200));
  check(await alice.evaluate(() => !document.querySelector(".cm-content").innerText.includes("SHOPPING LIST") && !document.querySelector(".cm-attachment.reading")), "a photo isn't read until asked");
  await alice.hover(".cm-attachment img");
  await alice.waitForFunction(() => getComputedStyle(document.querySelector(".is-image .cm-att-tools")).opacity === "1");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-photo-get-text.png") });
  check(
    await alice.evaluate(() => {
      const a = document.querySelector(".is-image .cm-att-tools .tool-download");
      return a?.getAttribute("href")?.startsWith("/api/attachments/") && a.getAttribute("download") === "list.png";
    }),
    "a photo's tools offer a download of the original file",
  );
  await alice.click(".is-image .cm-att-tools .tool-read");
  await alice.waitForSelector(".cm-attachment.reading .cm-reading", { timeout: 5000 });
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-photo-reading.png") });
  await alice.waitForFunction(() => document.querySelector(".cm-content").innerText.includes("SHOPPING LIST"), { timeout: 5000 });
  check(
    await alice.evaluate(() => {
      const lines = [...document.querySelectorAll(".cm-line")];
      const at = lines.findIndex((l) => l.querySelector(".cm-attachment img"));
      return lines[at + 1]?.textContent === "SHOPPING LIST" && lines[at + 2]?.textContent === "Oat milk" && !document.querySelector(".cm-attachment.reading");
    }),
    "Get Text writes the photo's text under it",
  );
  // Delete takes the photo out of the note, keeping the text under it, and Undo puts it back.
  await alice.hover(".cm-attachment img");
  await alice.click(".is-image .cm-att-tools .tool-delete");
  await alice.waitForFunction(() => !document.querySelector(".cm-attachment.is-image") && document.querySelector(".toast")?.innerText.includes("Photo removed"));
  check(await alice.evaluate(() => document.querySelector(".cm-content").innerText.includes("SHOPPING LIST")), "deleting a photo removes it and keeps its text");
  await alice.click(".toast ::-p-text(Undo)");
  await alice.waitForFunction(() => document.querySelector(".cm-attachment.is-image img")?.naturalWidth === 320);
  check(true, "Undo brings the photo back");

  // Voice Memo in the note's actions starts recording, without the keyboard or format bar.
  await noteAction(alice, "Voice Memo");
  await alice.waitForSelector(".recorder .stop:not([disabled])");
  check(await alice.evaluate(() => !document.querySelector(".editor header button[aria-label='More']")), "Voice Memo in the note's actions starts recording, and the actions button steps aside");
  await alice.click(".recorder button[aria-label='Discard recording']");
  await alice.waitForFunction(() => !document.querySelector(".recorder") && !document.querySelector(".cm-listening"));
  // A voice memo records, embeds a player, and gets its transcript underneath.
  // With the cursor on the title, the memo goes on the line right under it, marked before any words come.
  await alice.click(".cm-content");
  await alice.keyboard.down("Control");
  await alice.keyboard.press("Home");
  await alice.keyboard.up("Control");
  await alice.click("button[aria-label='Record voice memo']");
  await alice.waitForSelector(".recorder .stop:not([disabled])");
  check(await alice.evaluate(() => !document.querySelector("dialog")), "recording shows a small bar, not a dialog over the note");
  check(
    await alice.evaluate(() => !!document.querySelector(".cm-line:first-child .cm-listening") && !document.querySelector(".cm-content").innerText.includes("remember")),
    "a marker shows where the memo will go before any words arrive",
  );
  // With a live URL set, words land in the note while still recording.
  await alice.waitForFunction(() => document.querySelector(".cm-content").innerText.includes("remember the"), { timeout: 8000 });
  check(await alice.evaluate(() => document.querySelector(".recorder .tag.on")?.textContent.trim() === "Live"), "the live transcript writes into the note while recording");
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-recording-live.png") });
  // The bar's input menu lists the browser's inputs and offers meeting audio; a pick is remembered.
  await alice.click(".recorder button[aria-label='Audio input']");
  await alice.waitForSelector(".popover [role=menuitemradio]");
  const inputs = await alice.$$eval(".popover [role=menuitemradio]", (els) => els.map((e) => [e.textContent.trim(), e.getAttribute("aria-checked")]));
  const meetingOffered = await alice.evaluate(() => [...document.querySelectorAll(".popover [role=menuitem]")].some((e) => e.textContent.includes("Add Meeting Audio")));
  if (process.env.SHOTS) await alice.screenshot({ path: join(process.env.SHOTS, "desktop-recording-inputs.png") });
  check(inputs.length >= 2 && inputs.filter(([, on]) => on === "true").length === 1 && meetingOffered, `the input menu lists inputs with one checked, and meeting audio (${JSON.stringify(inputs)})`);
  const other = inputs.find(([, on]) => on !== "true")[0];
  const pick = await alice.evaluateHandle((label) => [...document.querySelectorAll(".popover [role=menuitemradio]")].find((e) => e.textContent.trim() === label), other);
  await pick.click();
  await alice.waitForFunction(() => !!localStorage.getItem("gnotes.mic") && !document.querySelector(".popover"));
  await alice.click(".recorder button[aria-label='Audio input']");
  await alice.waitForSelector(".popover [role=menuitemradio]");
  check(
    await alice.evaluate((label) => [...document.querySelectorAll(".popover [role=menuitemradio]")].find((e) => e.getAttribute("aria-checked") === "true")?.textContent.trim() === label, other),
    "switching input mid-recording takes effect and is remembered",
  );
  await alice.keyboard.press("Escape");
  await alice.waitForFunction(() => !document.querySelector(".popover"));
  await alice.click(".recorder .stop");
  await alice.waitForSelector(".cm-audio", { timeout: 5000 });
  await alice.waitForFunction(() => document.querySelector(".cm-content").innerText.includes("Remember the milk and the eggs."), { timeout: 5000 });
  check(
    await alice.evaluate(() => {
      const text = document.querySelector(".cm-content").innerText;
      return !text.includes("remember the milk") && text.split("Remember the milk").length === 2;
    }),
    "stopping swaps in the final transcript under the recording",
  );
  check(
    await alice.evaluate(() => {
      const lines = [...document.querySelectorAll(".cm-line")];
      return !!lines[1]?.querySelector(".cm-audio") && lines[2]?.textContent.trim() === "Remember the milk and the eggs." && !document.querySelector(".cm-listening");
    }),
    "the memo lands where the cursor was: player under the title, transcript under it",
  );
  check(true, "a voice memo embeds a player with its transcript");
  // A memo's player has a speed button, and its tools can transcribe the whole recording again.
  await alice.click(".cm-audio-speed");
  check(await alice.evaluate(() => document.querySelector(".cm-audio-speed").textContent === "1.5×"), "the memo's speed button steps to 1.5×");
  await alice.click(".cm-audio-speed");
  await alice.click(".cm-audio-speed");
  await alice.hover(".cm-audio");
  if (process.env.SHOTS) await (await new Promise((r) => setTimeout(r, 250)), alice.screenshot({ path: join(process.env.SHOTS, "desktop-memo-tools.png") }));
  await alice.click(".is-audio .cm-att-tools .tool-transcribe");
  await alice.waitForFunction(() => document.querySelector(".cm-content").innerText.includes("remember the milk"), { timeout: 5000 });
  check(
    await alice.evaluate(() => {
      const lines = [...document.querySelectorAll(".cm-line")];
      const at = lines.findIndex((l) => l.querySelector(".cm-audio"));
      return lines[at + 1]?.textContent === "remember the milk";
    }),
    "Transcribe adds the recording's transcript under the player",
  );
  if (process.env.SHOTS) {
    await closed(alice);
    await alice.click(".cm-audio-play");
    await alice.waitForSelector(".cm-audio.playing");
    await (await alice.$(".cm-audio")).screenshot({ path: join(process.env.SHOTS, "audio-playing.png") });
    await alice.screenshot({ path: join(process.env.SHOTS, "desktop-attachments.png") });
  }

  // A note that starts with a photo offers a title line above it, and styles leave embeds alone.
  await closed(alice);
  await alice.click(".pane.editor header button[aria-label='New Note']");
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "New Note");
  await alice.waitForSelector(".cm-content[contenteditable=true]");
  const photoId = await alice.evaluate(async () => {
    const form = new FormData();
    form.append("note_id", location.hash.split("/note/")[1]);
    const png = Uint8Array.from(atob("iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEklEQVR4nGP4z8CAFWEXHbQSACj/P8Fu7N9hAAAAAElFTkSuQmCC"), (c) => c.charCodeAt(0));
    form.append("file", new File([png], "p.png", { type: "image/png" }));
    return (await fetch("/api/attachments", { method: "POST", body: form }).then((r) => r.json())).id;
  });
  await alice.keyboard.type(`![Photo](att:${photoId})`);
  await alice.evaluate(() => document.activeElement?.blur());
  await alice.waitForSelector(".cm-title-hint.add");
  await alice.click(".cm-content");
  await alice.evaluate(() => [...document.querySelectorAll(".bar button")].find((b) => b.textContent.trim() === "Title").click());
  await alice.evaluate(() => document.activeElement?.blur());
  await alice.waitForSelector(".cm-attachment img");
  const raw = await alice.$eval(".cm-content", (el) => el.innerText);
  check(!raw.includes("att:"), "the Title style leaves a photo line alone");
  await alice.$eval(".cm-title-hint.add", (el) => el.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
  await alice.keyboard.type("Holiday");
  await alice.waitForFunction(() => document.querySelector(".editor .headerbar .title strong")?.textContent === "Holiday", { timeout: 5000 });
  check(await alice.$(".cm-attachment img") !== null, "“Add a title” puts a title above a leading photo");
  await alice.evaluate(() => (location.hash = "#/all"));
  await alice.waitForFunction(() => [...document.querySelectorAll("li button")].some((b) => b.textContent.includes("Groceries")));
  await alice.evaluate(() => [...document.querySelectorAll("li button")].find((b) => b.textContent.includes("Groceries")).click());

  if (process.env.SHOTS) {
    // Let slide and fade animations settle first.
    const shot = async (name) => (await new Promise((r) => setTimeout(r, 450)), alice.screenshot({ path: join(process.env.SHOTS, `${name}.png`) }));
    await alice.click(".cm-content");
    await shot("desktop-editing");
    await alice.evaluate(() => document.activeElement?.blur());
    await shot("desktop");
    // Switching to mobile emulation reloads the page.
    await alice.setViewport({ width: 390, height: 844, isMobile: true, hasTouch: true });
    await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
    await shot("phone-editor");
    check(await alice.evaluate(() => !document.querySelector(".editor header .title.shown")), "on a phone the headerbar leaves the title to the note's first line");
    const noteUrl = alice.url();
    await alice.goto(`${base2}/#/settings`);
    await alice.waitForSelector("[data-page=people]");
    await shot("phone-settings");
    await settingsPage("ai");
    await alice.waitForSelector(".stt");
    await shot("phone-settings-stt");
    await settingsBack();
    await settingsPage("keys");
    await alice.waitForSelector(".keys");
    await shot("phone-settings-keys");
    await alice.evaluate(() => [...document.querySelectorAll(".keys button")].find((b) => b.textContent.includes("New API key")).click());
    await alice.waitForSelector("#new-key input");
    await shot("phone-api-key");
    await alice.type("#new-key input[placeholder^=Name]", "Claude agent");
    await alice.tap("dialog button[form=new-key]");
    await alice.waitForSelector("dialog input[aria-label='API key']");
    await shot("phone-api-key-made");
    await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent === "Done").click());
    await closed(alice);
    await alice.goto(noteUrl);
    await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("bread"));
    await alice.tap(".editor header button[aria-label='Share']");
    await alice.waitForSelector("dialog button.add");
    await shot("phone-share");
    await alice.tap("dialog .actions button");
    await closed(alice);
    check(
      await alice.evaluate(() => {
        const fab = document.querySelector(".editor button[aria-label='Note actions']").getBoundingClientRect();
        return fab.bottom <= document.querySelector(".tabbar").getBoundingClientRect().top && fab.right > innerWidth - 40;
      }),
      "on a phone the note's actions button sits at the bottom right, above the tab bar",
    );
    check(
      await alice.evaluate(() => innerHeight - parseFloat(getComputedStyle(document.querySelector(".toasts")).bottom) <= document.querySelector(".fab-box").getBoundingClientRect().top),
      "on a phone, toasts on a note show above its actions button",
    );
    await alice.tap(".cm-content");
    await alice.waitForFunction(() => !document.querySelector(".editor button[aria-label='Note actions']"));
    check(true, "on a phone the note's actions button steps aside while typing");
    await shot("phone-editing");
    // Typing a long note on a phone keeps the cursor clear of the format bar, with room below it.
    await alice.keyboard.down("Control");
    await alice.keyboard.press("End");
    await alice.keyboard.up("Control");
    for (let i = 0; i < 40; i++) await alice.keyboard.type(`\nline ${i}`);
    await new Promise((r) => setTimeout(r, 700));
    const gap = await alice.evaluate(() => {
      const caret = [...document.querySelectorAll(".cm-line")].at(-1).getBoundingClientRect();
      const bar = document.querySelector(".format").getBoundingClientRect();
      return Math.round(bar.top - caret.bottom);
    });
    await shot("phone-typing-long");
    check(gap >= 100, `cursor stays above the phone format bar with room (${gap}px)`);
    await alice.waitForSelector(".editor header .title.shown");
    check(await alice.$eval(".editor header .title.shown", (t) => t.textContent.trim() === "Groceries"), "once the title line scrolls away, the phone headerbar shows the note's title");
    await shot("phone-typing-long");
    check(
      await alice.evaluate(() => {
        const color = (l) => getComputedStyle(document.querySelector(`.format button[aria-label='${l}']`)).color;
        return color("Add photo") === color("Undo") && color("Record voice memo") === color("Undo") && !document.querySelector("button[aria-label='Hide keyboard']");
      }),
      "the phone format bar's photo and memo buttons are plain like its other tools, with no second way to hide the keyboard",
    );
    await alice.tap("button[aria-label='Text styles']");
    await alice.waitForSelector(".format .bar.more-after:not(.more-before)");
    await shot("phone-editing-styles");
    await alice.evaluate(() => document.querySelector(".format .bar").scrollBy(1000, 0));
    await alice.waitForSelector(".format .bar.more-before:not(.more-after)");
    check(true, "the phone's text styles row fades out on the side it continues past");
    await shot("phone-editing-styles-end");
    await alice.tap("button[aria-label='Text styles']");
    await alice.keyboard.type("\n/");
    await alice.waitForSelector(".cm-slash li");
    await shot("phone-slash-menu");
    await alice.keyboard.press("Escape");
    for (let i = 0; i < 2; i++) await alice.keyboard.press("Backspace");
    // On a touch screen the grip sits beside the line with the cursor.
    await alice.waitForSelector(".cm-drag-grip.shown");
    check(true, "on a phone the line being typed on shows its grip");
    await shot("phone-drag-grip");
    // Done at the top puts the keyboard away.
    await alice.tap(".editor header button.done");
    await tabbarSettled(alice);
    check(await alice.evaluate(() => !document.querySelector(".cm-editor.cm-focused")), "Done hides the phone keyboard");
    await alice.click(".editor .back-icon");
    await new Promise((r) => setTimeout(r, 500));
    await shot("phone-list");
    await alice.emulateMediaFeatures([{ name: "prefers-color-scheme", value: "dark" }]);
    // The tab bar is the way between sections; Notes opens the top folder.
    await alice.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Notes")).click());
    await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Notes");
    // The top of Notes carries the app's icon and name, in the middle of the headerbar even with New Notebook on one side.
    const brand = await alice.evaluate(() => {
      const bar = document.querySelector(".pane.list .headerbar").getBoundingClientRect();
      const title = document.querySelector(".pane.list .headerbar .brand");
      const box = title?.getBoundingClientRect();
      return { text: title?.textContent.trim(), icon: !!title?.querySelector("img[src='/icon.svg']")?.naturalWidth, off: box ? box.left + box.width / 2 - (bar.left + bar.width / 2) : NaN };
    });
    check(brand.text === "Gnotes" && brand.icon && Math.abs(brand.off) <= 2, `the phone's Notes headerbar centers the app icon and name (${brand.off.toFixed(1)}px off)`);
    await shot("phone-home-dark");
    await alice.type(".search input", "pantry");
    await alice.waitForFunction(() => [...document.querySelectorAll(".note .where")].some((w) => w.textContent.includes("Home › Garage")));
    check(true, "searching from the top finds notes anywhere and says where they are");
    await shot("phone-search-dark");
    // The Notes tab drops the search and goes back to the plain list.
    await alice.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Notes")).click());
    await alice.waitForFunction(() => document.querySelector(".search input")?.value === "" && !!document.querySelector(".pane.list .folder-row"));
    check(true, "the Notes tab clears a search");
    // A long-press on a row opens its actions as a sheet; a quick swipe over it is just a scroll.
    const homeRow = await (await alice.waitForSelector(".pane.list .folder-row ::-p-text(Home)")).boundingBox();
    const rowHash = await alice.evaluate(() => location.hash);
    await alice.touchscreen.touchStart(homeRow.x + 40, homeRow.y + homeRow.height / 2);
    for (let i = 1; i <= 4; i++) await alice.touchscreen.touchMove(homeRow.x + 40, homeRow.y + homeRow.height / 2 - i * 15);
    await new Promise((r) => setTimeout(r, 700));
    await alice.touchscreen.touchEnd();
    await new Promise((r) => setTimeout(r, 300));
    check(await alice.evaluate(() => !document.querySelector("dialog")), "a moving finger on a row doesn't open its actions");
    // The swipe may have scrolled the list, so find the row again.
    const heldRow = await (await alice.waitForSelector(".pane.list .folder-row ::-p-text(Home)")).boundingBox();
    await alice.touchscreen.touchStart(heldRow.x + 40, heldRow.y + heldRow.height / 2);
    await new Promise((r) => setTimeout(r, 700));
    await alice.touchscreen.touchEnd();
    await alice.waitForSelector("dialog [role=menu][aria-label=Home] [role=menuitem]");
    await new Promise((r) => setTimeout(r, 400));
    const sheetActions = await alice.$$eval("dialog [role=menuitem]", (els) => els.map((e) => e.textContent.trim()).join(","));
    check(sheetActions === "Export,Move to…,Rename…,Share…,Move to Trash" && (await alice.evaluate(() => location.hash)) === rowHash, `a long-press on a phone row opens its actions as a sheet, without opening the row (${sheetActions})`);
    await shot("phone-row-menu-dark");
    await alice.tap("dialog .actions button");
    await closed(alice);
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .folder-row")].find((b) => b.textContent.includes("Home")).click());
    await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Home");
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .folder-row")].find((b) => b.textContent.includes("Kitchen")).click());
    await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Kitchen");
    await shot("phone-subfolder-dark");
    await alice.click(".list .back-icon");
    await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Home");
    await shot("phone-folders-dark");
    await alice.evaluate((id) => (location.hash = `#/nb/${id}`), deepest);
    await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent === "Pocket");
    await shot("phone-deep-dark");
    // The + in the tab bar makes a note in one tap, inside the folder you're in.
    const inPocket = await alice.evaluate(() => document.querySelectorAll(".note").length);
    await alice.tap(".tabbar .compose");
    await alice.waitForSelector(".pane.editor .cm-content[contenteditable=true]");
    await alice.keyboard.type("Lint");
    await alice.waitForFunction(() => document.querySelector(".notebook-chip")?.textContent.includes("Pocket"));
    check(inPocket === 0, "the tab bar + makes a note in the current folder");
    await alice.evaluate(() => document.activeElement?.blur());
    await shot("phone-compose-dark");
    // The recording bar floats above the format bar on a phone, with the note still in view.
    await alice.tap(".cm-content");
    await alice.waitForSelector("button[aria-label='Record voice memo']", { visible: true });
    await alice.tap("button[aria-label='Record voice memo']");
    await alice.waitForSelector(".recorder .stop:not([disabled])");
    await shot("phone-recording-dark");
    await alice.tap(".recorder button[aria-label='Discard recording']");
    await alice.waitForFunction(() => !document.querySelector(".recorder"));
    check(await alice.evaluate(() => !document.querySelector(".cm-listening") && !document.querySelector(".cm-content").innerText.includes("remember")), "discarding takes back the marker and any live text");
    // Holding the tab bar's + offers a new note, a task, a voice memo or a photo; a memo note starts recording straight away.
    const hold = async () => {
      await tabbarSettled(alice);
      const plus = await (await alice.waitForSelector(".tabbar .compose")).boundingBox();
      await alice.touchscreen.touchStart(plus.x + plus.width / 2, plus.y + plus.height / 2);
      await new Promise((r) => setTimeout(r, 650));
      await alice.touchscreen.touchEnd();
      await alice.waitForSelector("dialog [role=menu]");
      await new Promise((r) => setTimeout(r, 400));
      return alice.evaluate(() => [...document.querySelectorAll("dialog [role=menuitem]")].map((b) => b.textContent.trim()).join(","));
    };
    const lint = await alice.evaluate(() => location.hash);
    const offered = await hold();
    check(offered === "New Note,Task,Voice Memo,Photo" && (await alice.evaluate(() => location.hash)) === lint, `holding the tab bar + offers New Note, Task, Voice Memo and Photo, without making a note (${offered})`);
    await shot("phone-compose-menu-dark");
    await alice.tap("dialog ::-p-text(Voice Memo)");
    await alice.waitForSelector(".recorder .stop:not([disabled])");
    check((await alice.evaluate(() => location.hash)) !== lint, "Voice Memo from the + makes a note and starts recording in one step");
    await shot("phone-compose-memo-dark");
    await alice.tap(".recorder button[aria-label='Discard recording']");
    await alice.waitForFunction(() => !document.querySelector(".recorder"));
    await hold();
    const [picker] = await Promise.all([alice.waitForFileChooser({ timeout: 3000 }), alice.tap("dialog ::-p-text(Photo)")]);
    await picker.accept([png]);
    await alice.waitForFunction(() => document.querySelector(".cm-attachment img")?.naturalWidth === 320, { timeout: 5000 });
    check(true, "Photo from the + makes a note with the picked photo in it");
    // A note with a photo and a memo: on a touch screen their tools are always there.
    await alice.evaluate(async () => {
      const tree = await fetch("/api/tree").then((r) => r.json());
      location.hash = `#/all/note/${tree.notes.find((n) => n.title === "Pantry").id}`;
    });
    await alice.waitForSelector(".cm-attachment.is-image img");
    await alice.evaluate(() => document.activeElement?.blur());
    // A memo player and a photo fit the line, so the note never pans sideways.
    const sideways = () => alice.evaluate(() => [document.scrollingElement, document.querySelector(".pane.editor .scroll")].every((el) => el.scrollWidth <= el.clientWidth));
    check(await sideways(), "a note with a memo and a photo doesn't scroll sideways on a phone");
    await shot("phone-attachments-dark");
    // A long code line scrolls sideways inside its block, all its lines together, and never widens the page.
    await alice.evaluate(async () => {
      const tree = await fetch("/api/tree").then((r) => r.json());
      location.hash = `#/all/note/${tree.notes.find((n) => n.title === "Snippets").id}`;
    });
    await alice.waitForSelector(".cm-code-body");
    await (await alice.evaluateHandle(() => [...document.querySelectorAll(".cm-code-body")].find((l) => l.textContent.includes("const greet")))).tap();
    await alice.keyboard.press("End");
    await alice.keyboard.type(" // a long comment that runs well past the edge of a phone\nreturn greet;");
    await alice.tap(".editor header button.done");
    await tabbarSettled(alice);
    const code = await alice.evaluate(async () => {
      const lines = [...document.querySelectorAll(".cm-code-body")];
      const long = lines.find((l) => l.textContent.includes("a long comment"));
      const other = lines.find((l) => l.textContent.includes("return greet"));
      long.scrollLeft = 80;
      await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
      return { scrolls: long.scrollWidth > long.clientWidth, oneLine: Math.abs(long.offsetHeight - other.offsetHeight) < 2, together: other.scrollLeft === long.scrollLeft && long.scrollLeft > 0 };
    });
    check(code.scrolls && code.oneLine && code.together, `a long code line stays one line and scrolls sideways with its block (${JSON.stringify(code)})`);
    check(await sideways(), "a note with a long code line doesn't scroll sideways on a phone");
    await shot("phone-code-scrolled-dark");
    await alice.evaluate(async () => {
      const tree = await fetch("/api/tree").then((r) => r.json());
      location.hash = `#/all/note/${tree.notes.find((n) => n.title === "Pantry").id}`;
    });
    await alice.waitForSelector(".cm-attachment.is-image img");
    // Summarize on a phone, from the note's actions, on a note with plenty in it.
    await noteAction(alice, "Summarize");
    await alice.waitForFunction(() => document.querySelector("dialog .summary-page .cm-content")?.innerText.includes("Things to buy"), { timeout: 5000 });
    await shot("phone-summary-dark");
    await alice.tap("dialog ::-p-text(Close)");
    await closed(alice);
    // Tidy Up on a phone: the note's actions fanned out, then the preview as a bottom sheet with Apply in reach.
    await openNoteActions(alice);
    await shot("phone-note-actions-dark");
    check(
      await alice.evaluate(() => [...document.querySelectorAll(".editor [role=menuitem]")].every((b) => b.getBoundingClientRect().right <= innerWidth && b.getBoundingClientRect().top > 0)),
      "on a phone the note's actions fit on screen above their button",
    );
    check(
      await alice.evaluate(() => {
        const labels = [...document.querySelectorAll(".editor [role=menuitem]")].map((b) => b.textContent.trim());
        return labels.includes("Photo") && labels.includes("Voice Memo");
      }),
      "on a phone the note's actions offer Photo and Voice Memo, with the keyboard down",
    );
    await alice.evaluate(() => [...document.querySelectorAll("[role=menuitem]")].find((b) => b.textContent.includes("Tidy Up")).click());
    await alice.waitForFunction(() => document.querySelector("dialog .tidy-page .cm-content")?.innerText.includes("To buy"), { timeout: 5000 });
    await shot("phone-tidy-dark");
    check(
      await alice.evaluate(() => {
        const apply = [...document.querySelectorAll("dialog button")].find((b) => b.textContent.trim() === "Apply").getBoundingClientRect();
        return apply.bottom <= innerHeight && apply.top > innerHeight / 2;
      }),
      "on a phone, Tidy Up's preview is a bottom sheet with Apply in thumb reach",
    );
    await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent.trim() === "Cancel").click());
    await closed(alice);
    // Edit with AI on a phone: a bottom sheet asking what to change, then the same preview.
    await noteAction(alice, "Edit with AI");
    await alice.waitForSelector("dialog .ai-chip");
    await shot("phone-edit-ai-dark");
    await alice.type("dialog .ai-ask input", "Make it shorter");
    await alice.keyboard.press("Enter");
    await alice.waitForFunction(() => document.querySelector("dialog .tidy-page .cm-content")?.innerText.includes("Edited: Make it shorter"), { timeout: 5000 });
    await shot("phone-edit-ai-preview-dark");
    await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent.trim() === "Cancel").click());
    await closed(alice);
    // The AI Prompt block on a phone: typing in it counts as typing, so the tab bar and the actions button stay away.
    await alice.tap(".cm-line"); // The title line: the middle of this note is a photo, which taps open full size.
    await alice.keyboard.down("Control");
    await alice.keyboard.press("End");
    await alice.keyboard.up("Control");
    await alice.keyboard.type("\n/ai");
    await alice.waitForFunction(() => document.querySelector(".cm-slash li[aria-selected]")?.textContent === "AI Prompt");
    await new Promise((r) => setTimeout(r, 150));
    await alice.keyboard.press("Enter");
    await alice.waitForFunction(() => document.activeElement?.closest(".cm-ai-prompt"));
    await shot("phone-ai-prompt-dark");
    check(
      await alice.evaluate(() => !document.querySelector(".tabbar") && !document.querySelector(".editor button[aria-label='Note actions']") && !!document.querySelector(".editor button.done")),
      "on a phone, typing in the AI Prompt block keeps the keyboard layout: Done up top, no tab bar or actions button",
    );
    const box = await alice.evaluate(() => {
      const r = document.querySelector(".cm-ai-prompt").getBoundingClientRect();
      return { left: r.left, right: r.right };
    });
    check(box.left >= 0 && box.right <= 390, `the AI Prompt block fits the phone's width (${box.left}–${box.right})`);
    await alice.keyboard.type("two more things");
    await alice.keyboard.press("Enter");
    await alice.waitForSelector(".cm-ai-prompt.busy");
    await shot("phone-ai-prompt-writing-dark");
    await alice.waitForFunction(() => !document.querySelector(".cm-ai-prompt"), { timeout: 5000 });
    await alice.keyboard.down("Control");
    await alice.keyboard.press("z");
    await alice.keyboard.up("Control");
    await alice.keyboard.press("Backspace");
    await alice.tap(".editor header button.done");
    await tabbarSettled(alice);
    // The tab bar is Notes, Tasks, +, Scribe, Shared; Account is your avatar at the top right of each tab.
    const tabs = await alice.evaluate(() => [...document.querySelectorAll(".tabbar > *")].map((t) => t.textContent.trim() || "+").join(","));
    check(tabs === "Notes,Tasks,+,Scribe,Shared", `the phone tab bar is Notes, Tasks, +, Scribe, Shared (${tabs})`);
    // Tasks: a checkbox typed in any note shows on the Tasks tab, by due date, with where it lives.
    const today = new Date();
    const todayIso = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}-${String(today.getDate()).padStart(2, "0")}`;
    // The Evernote import's checkboxes would be a second place with tasks; this starts from one.
    await alice.evaluate(async () => {
      const tree = await fetch("/api/tree").then((r) => r.json());
      for (const nb of tree.notebooks.filter((n) => n.name === "evernote")) await fetch(`/api/notebooks/${nb.id}`, { method: "DELETE" });
    });
    await alice.tap(".tabbar .compose");
    await alice.waitForFunction(() => document.activeElement?.matches(".pane.editor .cm-content[contenteditable=true]"));
    await alice.keyboard.type(`Errands\n- [ ] Return the folding table @${todayIso}`);
    await (await alice.waitForSelector(".editor header button.done", { visible: true })).tap();
    await tabbarSettled(alice);
    await alice.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Tasks")).click());
    await alice.waitForFunction(() => location.hash === "#/tasks" && document.querySelector(".pane.list .hero h1")?.textContent === "Tasks");
    await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task .text")].some((t) => t.textContent === "Return the folding table"), { timeout: 5000 });
    const errand = () =>
      alice.evaluate(() => {
        const row = [...document.querySelectorAll(".pane.list .task")].find((t) => t.querySelector(".text").textContent === "Return the folding table");
        const group = row?.closest("ul")?.previousElementSibling?.textContent;
        return row && { group, where: row.querySelector(".where").textContent, due: row.querySelector(".due")?.textContent, done: row.querySelector(".box").getAttribute("aria-checked") };
      });
    const before = await errand();
    check(before.group === "Notes" && before.due === "Today" && before.where === "Errands", `a task shows under its notebook (loose notes: Notes) with its note and when it's due (${JSON.stringify(before)})`);
    const chips = await alice.evaluate(() => [...document.querySelectorAll(".pane.list .chips .chip")].map((c) => c.textContent.trim()).join(","));
    check(!chips, `with tasks in one place only, Tasks has no chips to pick from (${chips})`);
    // Moved into a notebook, its tasks show under that notebook.
    await alice.evaluate(async () => {
      const tree = await fetch("/api/tree").then((r) => r.json());
      const home = tree.notebooks.find((n) => n.name === "Home" && !n.parent_id).id;
      const errands = tree.notes.find((n) => n.title === "Errands").id;
      await fetch(`/api/notes/${errands}`, { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify({ notebook_id: home }) });
    });
    await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .group-title")].some((h) => h.textContent === "Home"), { timeout: 5000 });

    check(await alice.evaluate(() => document.querySelector(".tabbar .tab.on")?.textContent.includes("Tasks")), "the Tasks tab is lit on Tasks");
    await shot("phone-tasks-dark");
    // Ticking it from the list changes the note itself; Undo puts it back.
    const serverDone = () => alice.evaluate(() => fetch("/api/tasks").then((r) => r.json()).then((r) => r.tasks.find((t) => t.text === "Return the folding table")?.done));
    await alice.tap(".pane.list .task .box");
    await alice.waitForFunction(async () => (await fetch("/api/tasks").then((r) => r.json())).tasks.some((t) => t.text === "Return the folding table" && t.done), { timeout: 5000, polling: 200 });
    check((await errand()).done === "true", "ticking a task from Tasks checks it off in its note");
    await alice.waitForSelector(".toast button");
    await alice.tap(".toast button");
    await alice.waitForFunction(async () => (await fetch("/api/tasks").then((r) => r.json())).tasks.some((t) => t.text === "Return the folding table" && !t.done), { timeout: 5000, polling: 200 });
    check((await serverDone()) === false, "Undo unticks it again");
    // Tapping its text opens the note at that line, with Tasks to go back to.
    await alice.waitForFunction(() => !document.querySelector(".toast"), { timeout: 15000 });
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .task .what")].find((b) => b.textContent.includes("Return the folding table")).click());
    await alice.waitForFunction(() => location.hash.startsWith("#/tasks/note/") && !!document.querySelector(".pane.editor .cm-jumped"), { timeout: 5000 });
    check(await alice.evaluate(() => document.querySelector(".pane.editor .cm-jumped")?.textContent.includes("Return the folding table")), "a task's text opens its note with that line lit");
    check(await alice.evaluate(() => document.querySelector(".pane.editor .cm-due.today")?.textContent === "Today"), "a task's due date reads as a day in the note");
    // On a checklist item, the keyboard bar's calendar sets when it's due.
    // The cursor on the task's line, as tapping it would put it there (a tap here lands mid-slide).
    await alice.evaluate(() => {
      const v = document.querySelector(".pane.editor .cm-content").cmTile.root.view;
      const line = [...Array(v.state.doc.lines)].map((_, i) => v.state.doc.line(i + 1)).find((l) => l.text.includes("Return the folding"));
      v.dispatch({ selection: { anchor: line.to } });
      v.focus();
    });
    await alice.waitForSelector(".bar button[aria-label='Due date and reminder']", { visible: true });
    // Emulated taps don't reach the keyboard bar's buttons here (any of them), so this clicks.
    await alice.click(".bar button[aria-label='Due date and reminder']");
    await alice.waitForSelector("dialog .chip ::-p-text(Tomorrow)");
    await shot("phone-due-menu-dark");
    await alice.tap("dialog .chip ::-p-text(Tomorrow)");
    await alice.tap("dialog .actions ::-p-text(Done)");
    const tomorrow = new Date(Date.now() + 864e5);
    const tomorrowIso = `${tomorrow.getFullYear()}-${String(tomorrow.getMonth() + 1).padStart(2, "0")}-${String(tomorrow.getDate()).padStart(2, "0")}`;
    await alice.waitForFunction((d) => document.querySelector(".pane.editor .cm-content").cmTile.root.view.state.doc.toString().includes(`- [ ] Return the folding table @${d}`), { timeout: 5000 }, tomorrowIso);
    check(true, "the keyboard bar's calendar moves a task's due date");
    await closed(alice);
    await alice.click(".pane.editor .back-icon");
    await alice.waitForFunction(() => location.hash === "#/tasks" && document.querySelector(".pane.list .hero h1")?.textContent === "Tasks");
    check(true, "Back from the note returns to Tasks");
    // Holding + and picking Task adds one to your Inbox without opening a note.
    await tabbarSettled(alice);
    const plus = await (await alice.waitForSelector(".tabbar .compose")).boundingBox();
    await alice.touchscreen.touchStart(plus.x + plus.width / 2, plus.y + plus.height / 2);
    await new Promise((r) => setTimeout(r, 650));
    await alice.touchscreen.touchEnd();
    await alice.waitForSelector("dialog [role=menu]");
    await new Promise((r) => setTimeout(r, 400));
    await alice.tap("dialog ::-p-text(Task)");
    // The menu's sheet makes way for the New Task one, so wait for its field, not for no dialog.
    await alice.waitForFunction(() => document.activeElement?.matches("dialog input[aria-label=Task]"), { timeout: 5000 });
    await alice.keyboard.type("Pick up the dry cleaning");
    await alice.tap("dialog ::-p-text(Tomorrow)");
    await shot("phone-new-task-dark");
    await alice.keyboard.press("Enter");
    await closed(alice);
    await alice.waitForFunction(
      () => {
        const row = [...document.querySelectorAll(".pane.list .task")].find((t) => t.querySelector(".text").textContent === "Pick up the dry cleaning");
        return row?.closest("ul")?.previousElementSibling?.textContent === "Notes" && row.querySelector(".where").textContent === "Inbox" && row.querySelector(".due").textContent === "Tomorrow";
      },
      { timeout: 5000 },
    );
    check((await alice.evaluate(() => location.hash)) === "#/tasks", "holding + and picking Task adds it to the Inbox, due when you chose, and you stay on Tasks");
    // With tasks in two places, a chip per top notebook, then All, which shows each notebook's section.
    await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .chips .chip")].map((c) => c.textContent.trim()).join(",") === "Home,Notes,All", { timeout: 5000 });
    check(await alice.evaluate(() => ["Home", "Notes"].every((t) => [...document.querySelectorAll(".pane.list .group-title")].some((h) => h.textContent === t))), "a chip per top notebook with tasks, then All, which shows each notebook's section");
    await shot("phone-tasks-chips-dark");
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .chips .chip")].find((c) => c.textContent.trim() === "Notes").click());
    await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .group-title")].every((h) => h.textContent === "Notes"));
    check(await alice.evaluate(() => localStorage.getItem("gnotes.tasks.scope") === "notes"), "picking a chip shows just that place's tasks, and is remembered");
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .chips .chip")].find((c) => c.textContent.trim() === "All").click());

    // Reminders. A timer from New Task lands in Up Next with a countdown.
    const newTask = async (text, ...chips) => {
      await alice.$eval(".pane.list .headerbar button[aria-label='New task']", (b) => b.click());
      await alice.waitForFunction(() => document.activeElement?.matches("dialog input[aria-label=Task]"), { timeout: 5000 });
      await alice.keyboard.type(text);
      for (const chip of chips) await alice.evaluate((label) => [...document.querySelectorAll("dialog .chip")].find((c) => c.textContent.trim() === label).click(), chip);
    };
    await newTask("Steep the tea", "In 10 min");
    check(await alice.evaluate(() => document.querySelector("dialog .summary")?.textContent.includes("Reminds you in 10 minutes")), "picking a timer says when it will remind you");
    await shot("phone-new-timer-dark");
    await alice.keyboard.press("Enter");
    // The first task with a time offers notifications, once.
    await alice.waitForSelector("dialog ::-p-text(Get reminders on this phone?)", { timeout: 5000 });
    await shot("phone-ask-push-dark");
    await alice.tap("dialog ::-p-text(Not Now)");
    await closed(alice);
    check(await alice.evaluate(() => localStorage.getItem("gnotes.reminders.asked") === "1"), "the first task with a time offers notifications, and only once");
    await alice.waitForFunction(
      () => {
        const head = [...document.querySelectorAll(".pane.list .group-title")].find((h) => h.textContent.includes("Up Next"));
        const row = head?.nextElementSibling?.querySelector(".task");
        return row?.querySelector(".text").textContent === "Steep the tea" && /^(\d+ min|\d+:\d\d)$/.test(row.querySelector(".due.pill")?.textContent.trim() ?? "");
      },
      { timeout: 5000 },
    );
    check(true, "a timer shows in Up Next with a countdown");
    await shot("phone-up-next-dark");
    // A repeat ticked from Tasks stays open and moves to its next date.
    await newTask("Water the plants", "Tomorrow", "Daily");
    await alice.keyboard.press("Enter");
    await closed(alice);
    const plants = () => alice.evaluate(() => fetch("/api/tasks").then((r) => r.json()).then((r) => r.tasks.find((t) => t.text === "Water the plants")));
    await alice.waitForFunction(() => [...document.querySelectorAll(".pane.list .task")].some((t) => t.textContent.includes("Water the plants") && t.querySelector(".where").textContent.includes("Every day")), { timeout: 5000 });
    check((await plants()).repeat === "day", "a repeat from New Task is written in the line and shows on its row");
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .task")].find((t) => t.textContent.includes("Water the plants")).querySelector(".box").click());
    const after = new Date(Date.now() + 2 * 864e5);
    const afterIso = `${after.getFullYear()}-${String(after.getMonth() + 1).padStart(2, "0")}-${String(after.getDate()).padStart(2, "0")}`;
    await alice.waitForFunction(async (d) => (await fetch("/api/tasks").then((r) => r.json())).tasks.some((t) => t.text === "Water the plants" && t.due === d && !t.done), { timeout: 5000, polling: 200 }, afterIso);
    check(await alice.evaluate(() => document.querySelector(".toast")?.textContent.startsWith("Next:")), "ticking a repeat keeps it open, moves it to its next date, and says when");
    // A reminder that comes due while the app is open shows as a card until it's dealt with.
    const dueNow = (text) =>
      alice.evaluate(async (text) => {
        const d = new Date(Date.now() - 6e4);
        const p = (n) => String(n).padStart(2, "0");
        const body = { text, due: `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`, time: `${p(d.getHours())}:${p(d.getMinutes())}` };
        await fetch("/api/tasks", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
      }, text);
    await dueNow("Move the car");
    await alice.waitForSelector(".reminder-alert", { timeout: 10000 });
    check(await alice.evaluate(() => /Move the car.*Inbox/.test(document.querySelector(".reminder-alert").textContent)), "a reminder that comes due shows in the open app, with its note");
    await shot("phone-reminder-alert-dark");
    await alice.tap(".reminder-alert .snooze");
    await alice.waitForFunction(() => !document.querySelector(".reminder-alert") && document.querySelector(".toast")?.textContent.includes("Snoozed"), { timeout: 5000 });
    check(true, "Snooze puts it away for 10 minutes");
    await dueNow("Feed the cat");
    await alice.waitForFunction(() => document.querySelector(".reminder-alert")?.textContent.includes("Feed the cat"), { timeout: 10000 });
    await alice.tap(".reminder-alert .suggested");
    await alice.waitForFunction(async () => (await fetch("/api/tasks").then((r) => r.json())).tasks.some((t) => t.text === "Feed the cat" && t.done), { timeout: 5000, polling: 200 });
    check(await alice.evaluate(() => !document.querySelector(".reminder-alert")), "Done on a reminder ticks its task");
    // Nothing left to come due later in the run.
    await alice.evaluate(async () => {
      const { tasks } = await fetch("/api/tasks").then((r) => r.json());
      for (const t of tasks.filter((t) => t.time && !t.done))
        await fetch("/api/tasks/toggle", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ note: t.note, line: t.line, text: t.text, done: true }) });
    });
    await alice.waitForFunction(() => ![...document.querySelectorAll(".pane.list .group-title")].some((h) => h.textContent.includes("Up Next")), { timeout: 5000 });
    await alice.waitForFunction(() => !document.querySelector(".toast"), { timeout: 15000 });

    // A list note can keep its checkboxes out of Tasks, from its actions; Tasks says some are hidden.
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .task .what")].find((b) => b.textContent.includes("Return the folding table")).click());
    await alice.waitForSelector(".pane.editor .cm-content");
    await noteAction(alice, "Hide from Tasks");
    await alice.waitForSelector(".pane.editor .hidden-tasks");
    await alice.click(".pane.editor .back-icon");
    await alice.waitForFunction(() => location.hash === "#/tasks");
    await alice.waitForFunction(
      () => !document.querySelector(".pane.list .task .text") || ![...document.querySelectorAll(".pane.list .task .text")].some((t) => t.textContent === "Return the folding table"),
      { timeout: 5000 },
    );
    check(await alice.evaluate(() => document.querySelector(".pane.list .hidden-note")?.textContent.includes("1 note is hidden")), "Hide from Tasks takes a note's tasks off Tasks, and Tasks says one note is hidden");
    // Clear Done takes the ticked items out of a note in one step.
    await alice.evaluate(() => [...document.querySelectorAll(".pane.list .task .what")].find((b) => b.textContent.includes("Pick up the dry cleaning")).click());
    await alice.waitForSelector(".pane.editor .cm-checkbox");
    await alice.$eval(".pane.editor .cm-checkbox", (el) => el.dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
    await alice.waitForSelector(".pane.editor .cm-checkbox.checked");
    await noteAction(alice, "Clear Done");
    await alice.waitForFunction(() => !document.querySelector(".pane.editor .cm-checkbox.checked"));
    const inbox = await alice.evaluate(() => document.querySelector(".pane.editor .cm-content").cmTile.root.view.state.doc.toString());
    check(!inbox.includes("dry cleaning"), `Clear Done removes ticked items (${JSON.stringify(inbox)})`);
    await alice.click(".pane.editor .back-icon");
    await alice.waitForFunction(() => location.hash === "#/tasks");
    // Let the pane finish sliding back before measuring its headerbar.
    await new Promise((r) => setTimeout(r, 500));
    const avatar = await alice.evaluate(() => {
      const bar = document.querySelector(".pane.list .headerbar").getBoundingClientRect();
      const button = document.querySelector(".pane.list .headerbar .account").getBoundingClientRect();
      const face = document.querySelector(".pane.list .headerbar .account .avatar").getBoundingClientRect();
      const touch = parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--icon-touch"));
      return { right: Math.round(bar.right - button.right), size: button.height, face: face.width, touch };
    });
    check(avatar.right <= 8 && avatar.size >= 44 && avatar.face === avatar.touch, `the avatar sits at the top right, touch-sized, its face icon-sized (${JSON.stringify(avatar)})`);
    await alice.$eval(".pane.list .headerbar .account", (b) => b.click());
    await alice.waitForFunction(() => document.querySelector(".tab-page h1")?.textContent === "Settings");
    check(await alice.evaluate(() => !!document.querySelector(".tabbar") && !document.querySelector(".tabbar .tab.on")), "the avatar opens Account, with the tab bar still there and no tab lit");
    await shot("phone-account-dark");
    check(await alice.evaluate(() => ![...document.querySelectorAll(".tab-page li")].some((li) => li.textContent.includes("Trash"))), "Account no longer has a Trash entry");
    check(
      await alice.evaluate(() => [...document.querySelectorAll(".tab-page li")].some((li) => li.textContent.includes("Reminders on this phone") && li.querySelector("[role=switch]"))),
      "Account has a switch for notifications on this phone",
    );
    // The name is an entry row: its pencil puts the cursor in it, and Save appears once it changes.
    await alice.tap(".tab-page .entry-row .edit");
    check(await alice.evaluate(() => document.activeElement?.id === "display-name"), "the pencil on the Name row puts the cursor in it");
    const saveName = async (to) => {
      await alice.$eval("#display-name", (el) => el.select());
      await alice.keyboard.type(to);
      await alice.waitForSelector(".tab-page .entry-row button.suggested");
      await alice.tap(".tab-page .entry-row button.suggested");
      await alice.waitForFunction((to) => document.querySelector(".tab-page .profile strong")?.textContent === to && !document.querySelector(".tab-page .entry-row button"), {}, to);
    };
    await saveName("Alice Liddell");
    await saveName("Alice");
    check(true, "the name is edited in place and saved from its row");
    // Its "Name saved" toasts would cover the fields tapped next.
    await alice.waitForFunction(() => !document.querySelector(".toast"), { timeout: 15000 });
    await alice.$eval(".tab-page .scroll", (el) => el.scrollTo(0, 200));
    await alice.waitForFunction(() => document.querySelector(".tab-page .headerbar .title.shown")?.textContent === "Settings");
    check(true, "Account's title moves into the headerbar once it scrolls away");
    await alice.$eval(".tab-page .scroll", (el) => el.scrollTo(0, 0));
    await alice.$eval(".tab-page .back-icon", (b) => b.click());
    await alice.waitForFunction(() => !document.querySelector(".tab-page") && document.querySelector(".pane.list .hero h1")?.textContent === "Tasks");
    check(true, "Account's back chevron returns to the tab it was opened from");
    await alice.$eval(".pane.list .headerbar .account", (b) => b.click());
    await alice.waitForFunction(() => document.querySelector(".tab-page h1")?.textContent === "Settings");
    await alice.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Shared")).click());
    await alice.waitForFunction(() => !document.querySelector(".tab-page") && location.hash === "#/shared");
    check(true, "another tab leaves Account");
    // The Notes tab ends with Today, Recent, Tags and Trash, as on the desktop sidebar; Trash keeps Notes lit and Back returns there.
    await alice.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Notes")).click());
    await alice.waitForFunction(() => document.querySelector(".pane.list .hero h1")?.textContent === "Notes");
    check(await alice.evaluate(() => /^\s*Today\s*Recent\s*Tags\s*Trash\s*$/.test(document.querySelector(".pane.list .scroll > :last-child")?.textContent ?? "")), "Today, Recent, Tags and Trash are the last rows on the phone's Notes screen");
    await alice.click(".pane.list .trash-link li:last-child button");
    await alice.waitForFunction(() => document.querySelector(".pane.list .hero h1")?.textContent === "Trash");
    check(await alice.evaluate(() => document.querySelector(".tabbar .tab.on")?.textContent.includes("Notes")), "Trash opens from the Notes tab and keeps it lit");
    await shot("phone-trash-dark");
    await alice.click(".pane.list .back-icon");
    await alice.waitForFunction(() => document.querySelector(".pane.list .hero h1")?.textContent === "Notes" && location.hash === "#/");
    check(true, "Back from Trash returns to Notes");

    // Ask, a tab of its own: sending chats about your notes, follow-ups continue it, and Back leaves.
    await alice.evaluate(() => [...document.querySelectorAll(".tabbar button")].find((b) => b.textContent.includes("Scribe")).click());
    await alice.waitForFunction(() => location.hash === "#/ask" && document.querySelector(".tabbar .tab.on")?.textContent.includes("Scribe") && !!document.querySelector(".pane.list .headerbar .account"));
    check(await alice.evaluate(() => document.querySelector(".pane.list .status")?.textContent.includes("Scribe")), "the Scribe tab opens on a plain page with its field");
    await shot("phone-ask-dark");
    await alice.tap(".pane.list .composer input");
    await alice.keyboard.type("cheese");
    // The tab bar slides away (its exit is animated), so give it a moment.
    await alice.waitForFunction(() => !document.querySelector(".tabbar"), { timeout: 2000 }).catch(() => {});
    check(await alice.evaluate(() => !document.querySelector(".tabbar") && !document.querySelector(".pane.list .card")), "typing a question in Ask, the tab bar steps aside for the keyboard");
    await shot("phone-ask-typing-dark");
    await alice.keyboard.press("Enter");
    await alice.waitForSelector(".pane.list .turn[aria-busy=false] .answer", { timeout: 8000 });
    await alice.tap(".pane.list .composer input");
    await alice.keyboard.type("and the cheese?");
    await alice.keyboard.press("Enter");
    await alice.waitForSelector(".pane.list .turn:nth-child(2)[aria-busy=false] .answer", { timeout: 8000 });
    await new Promise((r) => setTimeout(r, 500));
    const pinned = await alice.evaluate(() => {
      const field = document.querySelector(".pane.list .composer").getBoundingClientRect();
      const tabs = document.querySelector(".tabbar")?.getBoundingClientRect();
      const scroll = document.querySelector(".pane.list .scroll");
      return { gap: tabs ? Math.round(tabs.top - field.bottom) : NaN, scrolls: getComputedStyle(scroll).overflowY === "auto" && !scroll.contains(document.querySelector(".pane.list .composer")), turns: document.querySelectorAll(".pane.list .turn").length };
    });
    check(pinned.turns === 2 && pinned.gap >= 0 && pinned.gap <= 2 && pinned.scrolls, `sending chats and a follow-up continues it, the chat scrolling over a field pinned above the tab bar (${JSON.stringify(pinned)})`);
    await shot("phone-ask-chat-dark");
    await alice.emulateMediaFeatures([]);
    await shot("phone-ask-chat");
    await alice.emulateMediaFeatures([{ name: "prefers-color-scheme", value: "dark" }]);
    await alice.goBack();
    await alice.waitForFunction(() => location.hash === "#/" && document.querySelector(".pane.list .hero h1")?.textContent === "Notes");
    check(true, "the back button leaves Ask");

    // ---- Tables and kanban boards on a phone ----
    await alice.evaluate((id) => (location.hash = `#/all/note/${id}`), plansId);
    await alice.waitForSelector(".cm-kanban-card");
    await shot("phone-table-board-dark");
    check(await sideways(), "a wide board scrolls inside itself, not the page");
    // A finger holds a card still for a moment, then drags it to another column.
    const butter = await (await alice.$(".cm-kanban-col[data-col='1'] .cm-kanban-card")).boundingBox();
    const todo = await (await alice.$(".cm-kanban-col[data-col='0']")).boundingBox();
    await alice.touchscreen.touchStart(butter.x + 30, butter.y + butter.height / 2);
    await new Promise((r) => setTimeout(r, 500));
    for (let i = 1; i <= 8; i++) await alice.touchscreen.touchMove(butter.x + 30 + ((todo.x + 40 - butter.x - 30) * i) / 8, butter.y + butter.height / 2);
    await shot("phone-board-drag-dark");
    await alice.touchscreen.touchEnd();
    await alice.waitForFunction(() => document.querySelector(".cm-kanban-col[data-col='0'] .cm-kanban-text")?.textContent === "Butter");
    check((await markdown(alice)).includes("## To do\n- Butter\n\n## Doing\n\n## Done\n- Bread"), "a long press drags a card to another column on a phone");
    await alice.emulateMediaFeatures([]);
    await shot("phone-table-board");
    await alice.tap(".cm-table-cell[data-r='0'][data-c='0']");
    await shot("phone-table-editing");
    await alice.evaluate(() => document.activeElement?.blur());
    await alice.evaluate(() => document.querySelector(".cm-kanban").scrollBy(1000, 0));
    await shot("phone-board-scrolled");
    await alice.setViewport({ width: 1280, height: 800 });
    await alice.waitForSelector(".cm-kanban-card");
    await shot("desktop-table-board");
    await alice.emulateMediaFeatures([{ name: "prefers-color-scheme", value: "dark" }]);
    await shot("desktop-table-board-dark");
  }

  // ---- File attachments (#53) ----
  // A PDF dropped on a note becomes a file chip with its name and size; the server has the file.
  const fileNoteId = await alice.evaluate(() => fetch("/api/notes", { method: "POST", headers: { "content-type": "application/json" }, body: "{}" }).then((r) => r.json()).then((n) => n.id));
  await alice.evaluate((id) => (location.hash = `#/note/${id}`), fileNoteId);
  // The new note's editor replaces the open note's in one swap; a drop before the swap puts the
  // chip in the old note, and the old note leaves with it. Wait for the new, empty editor.
  await alice.waitForFunction(() => {
    const c = document.querySelector(".cm-content[contenteditable=true]");
    return c !== null && c.innerText.trim() === "";
  }, { timeout: 10000 });
  await alice.evaluate(() => {
    const dt = new DataTransfer();
    dt.items.add(new File([new Uint8Array([0x25, 0x50, 0x44, 0x46])], "manual.pdf", { type: "application/pdf" }));
    const at = document.querySelector(".cm-content");
    at.dispatchEvent(new DragEvent("dragover", { dataTransfer: dt, bubbles: true, cancelable: true }));
    at.dispatchEvent(new DragEvent("drop", { dataTransfer: dt, bubbles: true, cancelable: true }));
  });
  await alice.waitForSelector(".cm-file", { timeout: 5000 });
  await alice.waitForFunction(() => (document.querySelector(".cm-file-size")?.textContent ?? "").trim() !== "", { timeout: 5000 });
  const chip = await alice.evaluate(() => ({
    name: document.querySelector(".cm-file-name")?.textContent,
    size: document.querySelector(".cm-file-size")?.textContent,
  }));
  check(chip.name === "manual.pdf" && /B|KB|MB/.test(chip.size ?? ""), `a dropped PDF becomes a file chip with its name and size (${JSON.stringify(chip)})`);
  const served = await alice.evaluate(async () => {
    const m = (document.querySelector(".cm-content").cmTile.root.view.state.doc.toString().match(/att:([0-9a-f-]{36})/) ?? [])[1];
    if (!m) return "no-link";
    const r = await fetch(`/api/attachments/${m}`);
    return r.ok ? `ok:${r.headers.get("content-security-policy")}` : `status:${r.status}`;
  });
  check(served === "ok:sandbox", `the server has the dropped file, served as a sandboxed PDF (${served})`);
  // The same file linked in a sentence reads as a link; a click opens the file, not an att: address.
  const opened = await alice.evaluate(async () => {
    const view = document.querySelector(".cm-content").cmTile.root.view;
    const id = view.state.doc.toString().match(/att:([0-9a-f-]{36})/)[1];
    view.dispatch({ changes: { from: view.state.doc.length, insert: `\nSee [the manual](att:${id}) first.\n` } });
    view.contentDOM.blur();
    await new Promise((r) => setTimeout(r, 200));
    const urls = [];
    const real = window.open;
    window.open = (url) => (urls.push(url), null);
    document.querySelector(`.cm-link[data-href="att:${id}"]`)?.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true }));
    window.open = real;
    return urls[0] === `/api/attachments/${id}` ? "ok" : String(urls[0]);
  });
  check(opened === "ok", `a file link in a sentence opens the file (${opened})`);

  // ---- PDF text in search (#54) ----
  // A PDF's text is searchable; a snippet that comes from it names the file.
  const pdfNoteId = await alice.evaluate(() => fetch("/api/notes", { method: "POST", headers: { "content-type": "application/json" }, body: "{}" }).then((r) => r.json()).then((n) => n.id));
  const pdfAtt = await alice.evaluate(async (id, bytes, name) => {
    const f = new FormData();
    f.append("note_id", id);
    f.append("file", new File([new Uint8Array(bytes)], name, { type: "application/pdf" }));
    return (await fetch("/api/attachments", { method: "POST", body: f })).json();
  }, pdfNoteId, Array.from(makePdf("The dishwasher warranty lasts two years.")), "manual.pdf");
  await alice.evaluate((id) => (location.hash = `#/note/${id}`), pdfNoteId);
  await alice.waitForSelector(".cm-content[contenteditable=true]", { timeout: 5000 });
  await new Promise((r) => setTimeout(r, 300));
  await alice.evaluate(() => document.querySelector(".cm-content")?.focus());
  await alice.keyboard.type(`[manual.pdf](att:${pdfAtt.id})`);
  // Wait for the background extraction and re-index: the note is found by a word only in the PDF.
  await alice.waitForFunction(
    async (id) => ((await (await fetch(`/api/search?q=warranty`)).json()).results ?? []).some((x) => x.note === id),
    { timeout: 15000 },
    pdfNoteId,
  );
  await alice.evaluate(() => (location.hash = "#/all"));
  await alice.waitForSelector(".pane.list .search input", { visible: true });
  await alice.type(".pane.list .search input", "warranty");
  await alice.waitForFunction(
    () => [...document.querySelectorAll(".pane.list .note")].some((b) => b.querySelector(".file-from")?.textContent?.includes("manual.pdf")),
    { timeout: 5000 },
  );
  check(true, "a search that matches a PDF's text names the file before the snippet");
  await alice.click(".pane.list .search .clear");

  // ---- Note history (#5) ----
  // One entry per editing session. A fresh note shared with Hal (a new account: Bob
  // was signed out by the password reset) keeps whose text is whose clear: Alice's first
  // session, Hal's edit, then more from Alice.
  await alice.evaluate(() => fetch("/api/admin/users", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username: "hal", display_name: "Hal", password: "password123" }) }));
  const hal = await login(browser, "hal");
  const histId = await alice.evaluate(() => fetch("/api/notes", { method: "POST", headers: { "content-type": "application/json" }, body: "{}" }).then((r) => r.json()).then((n) => n.id));
  await alice.evaluate((id) => fetch("/api/shares", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ resource_type: "note", resource_id: id, username: "hal", role: "editor" }) }), histId);
  await alice.evaluate((id) => (location.hash = `#/note/${id}`), histId);
  await alice.waitForSelector(".cm-content[contenteditable=true]", { timeout: 5000 });
  await new Promise((r) => setTimeout(r, 300));
  await alice.evaluate(() => document.querySelector(".cm-content")?.focus());
  await alice.keyboard.type("# History check\nFirst version");
  await new Promise((r) => setTimeout(r, 600));
  await hal.evaluate((id) => (location.hash = `#/shared/note/${id}`), histId);
  const halSees = await hal.waitForFunction(() => document.querySelector(".cm-content")?.cmTile?.root.view.state.doc.toString().includes("First version"), { timeout: 8000 }).then(() => true, () => false);
  if (!halSees) console.log("DEBUG history", await hal.evaluate(() => JSON.stringify({ hash: location.hash, title: document.querySelector(".editor .headerbar .title strong")?.textContent, text: document.querySelector(".cm-content")?.innerText, body: document.body.innerText.slice(0, 300) })), await alice.evaluate(async (id) => JSON.stringify({ hash: location.hash, text: document.querySelector(".cm-content")?.innerText, note: await fetch(`/api/notes/${id}`).then((r) => r.status) }), histId));
  check(halSees, "a note shared for history opens for Hal with Alice's text");
  await hal.evaluate(() => {
    const v = document.querySelector(".cm-content").cmTile.root.view;
    v.dispatch({ changes: { from: v.state.doc.length, insert: "\nHal was here" } });
  });
  await alice.waitForFunction(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString().includes("Hal was here"), { timeout: 5000 });
  await new Promise((r) => setTimeout(r, 300));
  await alice.evaluate(() => {
    const v = document.querySelector(".cm-content").cmTile.root.view;
    v.dispatch({ changes: { from: v.state.doc.length, insert: "\nMore from Alice" } });
    v.contentDOM.blur();
  });
  await new Promise((r) => setTimeout(r, 600));
  await noteAction(alice, "History");
  await alice.waitForSelector("dialog .boxed-list .row");
  const histRows = await alice.evaluate(() => [...document.querySelectorAll("dialog .boxed-list .row")].map((b) => b.textContent.trim()));
  check(histRows.length >= 3 && histRows.some((r) => r.includes("Hal")), `History lists Current and the note's saved versions, by who made them (${histRows.join(" | ")})`);
  // The earliest entry is Alice's first session; restoring it puts the note back to that text.
  await alice.evaluate(() => [...document.querySelectorAll("dialog .boxed-list .row")].at(-1).click());
  await alice.waitForSelector("dialog .version-text");
  check(
    await alice.evaluate(() => document.querySelector("dialog .version-text").textContent.trim() === "# History check\nFirst version"),
    "an older version shows the note as it was then, read-only",
  );
  await alice.click("dialog ::-p-text(Restore This Version)");
  await closed(alice);
  await alice.waitForFunction(() => [...document.querySelectorAll(".toast")].some((t) => t.textContent.includes("Version restored")), { timeout: 5000 });
  await alice.waitForFunction(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString() === "# History check\nFirst version", { timeout: 5000 });
  check(true, "Restore This Version makes the old text the note's current text, as a new edit");

  // ---- Today's note ----
  // The Today row opens today's note in the Daily notebook, making either when missing, with the
  // date as a heading; tapping it again opens that same note instead of making a second one.
  const today = new Date().toLocaleDateString(undefined, { weekday: "long", year: "numeric", month: "long", day: "numeric" });
  const clickToday = () =>
    alice.evaluate(() => [...document.querySelectorAll(".pane.sidebar .row")].find((r) => r.querySelector(".label")?.textContent === "Today")?.click());
  await clickToday();
  await alice.waitForFunction((t) => document.querySelector(".pane.editor .headerbar .title strong")?.textContent === t, { timeout: 8000 }, today);
  check(
    await alice.$eval(".pane.editor .notebook-chip", (e) => e.textContent.includes("Daily")),
    "Today opens today's note, titled with the date, in the Daily notebook",
  );
  // The list shows the note once its title has synced, which is what the next tap matches on.
  await alice.waitForFunction(
    (t) => [...document.querySelectorAll(".pane.list .note")].some((b) => b.querySelector(".t")?.textContent === t),
    { timeout: 8000 },
    today,
  );
  const todayHash = await alice.evaluate(() => location.hash);
  await clickToday();
  await new Promise((r) => setTimeout(r, 800));
  const after = await alice.evaluate((t) => ({
    hash: location.hash,
    rows: [...document.querySelectorAll(".pane.list .note")].filter((b) => b.querySelector(".t")?.textContent === t).length,
  }), today);
  check(after.hash === todayHash && after.rows === 1, `Today again opens the same note, making no second one (${after.hash} vs ${todayHash})`);

  // The Daily notebook is a setting. Picking another one in Settings moves Today there, and "Daily" gets no new note.
  const journal = await alice.evaluate(() =>
    fetch("/api/notebooks", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ name: "Journal" }) }).then((r) => r.json()),
  );
  const notesIn = (name) =>
    alice.evaluate(async (name, t) => {
      const tree = await fetch("/api/tree").then((r) => r.json());
      const nb = tree.notebooks.find((n) => n.name === name);
      return tree.notes.filter((n) => n.notebook_id === nb?.id && n.title === t).length;
    }, name, today);
  await alice.evaluate(() => (location.hash = "#/settings"));
  await alice.waitForSelector("#daily-notebook");
  check(await alice.$eval("#daily-notebook", (s) => s.value === ""), "Settings starts with Today on the default notebook");
  await alice.waitForFunction((id) => [...document.querySelectorAll("#daily-notebook option")].some((o) => o.value === id), { timeout: 8000 }, journal.id);
  await alice.select("#daily-notebook", journal.id);
  await alice.waitForFunction(() => [...document.querySelectorAll(".toast")].some((t) => t.textContent.includes("Saved")), { timeout: 5000 });
  await alice.evaluate(() => (location.hash = "#/"));
  await alice.waitForSelector(".pane.sidebar");
  await clickToday();
  await alice.waitForFunction(() => document.querySelector(".pane.editor .notebook-chip")?.textContent.includes("Journal"), { timeout: 8000 });
  // The title reaches the server's tree once the heading's text has synced.
  for (let i = 0; i < 50 && (await notesIn("Journal")) < 1; i++) await new Promise((r) => setTimeout(r, 100));
  check((await notesIn("Journal")) === 1 && (await notesIn("Daily")) === 1, "Today makes the note in the picked notebook and leaves Daily alone");
  // Trashing the picked notebook sends Today back to Daily, which already holds today's note.
  await alice.evaluate((id) => fetch(`/api/notebooks/${id}`, { method: "DELETE" }), journal.id);
  await alice.waitForFunction(() => ![...document.querySelectorAll(".pane.sidebar .row .label, .pane.list .label")].some((l) => l.textContent === "Journal"), { timeout: 8000 });
  await clickToday();
  await alice.waitForFunction(() => document.querySelector(".pane.editor .notebook-chip")?.textContent.includes("Daily"), { timeout: 8000 });
  check((await notesIn("Daily")) === 1, "with the picked notebook trashed, Today falls back to Daily");

  // ---- Typed notes (properties) ----
  // Starter types from the picker, a Book on a note with four empty properties, each kind filled and
  // kept across a reload, a second account seeing the values live, offline edits syncing, and a viewer.
  const newNote = () => alice.evaluate(() => fetch("/api/notes", { method: "POST", headers: { "content-type": "application/json" }, body: "{}" }).then((r) => r.json()).then((n) => n.id));
  const openNote = async (id) => {
    await alice.evaluate((id) => (location.hash = `#/note/${id}`), id);
    await alice.waitForSelector(".cm-content[contenteditable=true]", { timeout: 5000 });
    await new Promise((r) => setTimeout(r, 300));
    await alice.evaluate(() => document.querySelector(".cm-content")?.focus());
  };
  const labels = () => alice.evaluate(() => [...document.querySelectorAll(".propgrid .prop-label")].map((l) => l.textContent.trim()));
  const pickType = async (page, name) => {
    await page.click(".pane.editor .type-chip");
    await page.waitForSelector("dialog .choice");
    await page.evaluate((n) => [...document.querySelectorAll("dialog .choice")].find((c) => c.querySelector(".lbl").textContent.trim().startsWith(n)).click(), name);
    await page.click("dialog .actions .suggested");
    await closed(page);
  };
  await alice.evaluate(() => localStorage.setItem("gnotes.props-open", "1"));
  const bookId = await newNote();
  await openNote(bookId);
  await alice.keyboard.type("The Overstory");
  check(await alice.$eval(".pane.editor .type-chip", (e) => e.textContent.includes("No type")), "an untyped note's chip reads No type");
  check((await labels()).length === 0, "an untyped note has no property grid");
  await alice.click(".pane.editor .type-chip");
  await alice.waitForSelector("dialog .choice");
  await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent.includes("Add Starter Types")).click());
  await alice.waitForFunction(() => [...document.querySelectorAll("dialog .choice")].some((c) => c.textContent.includes("Book")), { timeout: 8000 });
  check(await alice.evaluate(() => ![...document.querySelectorAll("dialog button")].some((b) => b.textContent.includes("Add Starter Types"))), "Add Starter Types goes away once you have them");
  await alice.evaluate(() => [...document.querySelectorAll("dialog .choice")].find((c) => c.querySelector(".lbl").textContent.trim().startsWith("Book")).click());
  await alice.click("dialog .actions .suggested");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelectorAll(".propgrid .prop-label").length >= 4, { timeout: 5000 });
  const bookLabels = await labels();
  check(bookLabels.join(",") === "Author,Status,Rating,Started", `setting Book shows its four empty properties (${bookLabels})`);
  check(await alice.$eval(".pane.editor .type-chip", (e) => e.textContent.includes("Book")), "the chip names the type");
  const overstory = await alice.evaluate(() => document.querySelector(".cm-content").cmTile.root.view.state.doc.toString());
  check(overstory === "The Overstory", `the note's text is untouched by the type (${JSON.stringify(overstory)})`);

  // Where the properties live: a one-line summary that opens the grid, remembered per device; a
  // 340px side panel, which names the type, when the note pane is at least 1040px wide.
  check(await alice.evaluate(() => !!document.querySelector(".propsummary") && !document.querySelector(".propanel")), "narrow: a summary line, no side panel");
  await alice.click(".propsummary");
  await alice.waitForFunction(() => !document.querySelector(".propgrid"), { timeout: 3000 });
  check(await alice.evaluate(() => localStorage.getItem("gnotes.props-open") === "0"), "collapsing is remembered on the device");
  const bookTwo = await newNote();
  await openNote(bookTwo);
  await pickType(alice, "Book");
  await alice.waitForSelector(".propsummary", { timeout: 5000 });
  check(await alice.evaluate(() => !document.querySelector(".propgrid") && document.querySelector(".propsummary").getAttribute("aria-expanded") === "false"), "another note stays collapsed (per device, not per note)");
  await alice.click(".propsummary");
  await alice.waitForSelector(".propgrid .prop-label", { timeout: 3000 });
  await alice.setViewport({ width: 1900, height: 900 });
  await alice.waitForSelector(".propanel .propgrid .prop-label", { timeout: 5000 });
  const panel = await alice.evaluate(() => ({
    w: Math.round(document.querySelector(".propanel").getBoundingClientRect().width),
    summary: !!document.querySelector(".propsummary"),
    head: document.querySelector(".propanel .panel-type")?.textContent.includes("Book") ?? false,
    chip: !!document.querySelector(".note-head .type-chip"),
    inline: !!document.querySelector(".propgrid.inline"),
    col: (() => { const c = document.querySelector(".column .cm-content"); const cs = getComputedStyle(c); return Math.round(c.getBoundingClientRect().width - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight)); })(),
  }));
  check(panel.w >= 338 && panel.w <= 342, `wide: the panel is about 340px (${panel.w})`);
  check(panel.head && !panel.chip, `wide: the panel's header names the type, in place of the chip above the title (${JSON.stringify(panel)})`);
  check(!panel.summary && !panel.inline, "wide: no summary line and no inline grid");
  check(panel.col <= 760, `wide: the text column keeps its normal width (${panel.col})`);
  await alice.setViewport({ width: 1280, height: 800 });
  await alice.waitForSelector(".propsummary", { timeout: 5000 });
  await openNote(bookId);
  await alice.evaluate(() => localStorage.setItem("gnotes.props-open", "1"));
  await alice.evaluate(() => (location.hash = "#/"));
  await openNote(bookId);
  await alice.waitForSelector(".propgrid .prop-label", { timeout: 5000 });

  // Each kind.
  await alice.type(".propgrid input[aria-label=Author]", "Richard Powers");
  await alice.keyboard.press("Enter");
  await alice.click(".propgrid button[aria-label^='Status']");
  await alice.waitForSelector("[role=menuitemradio]");
  await alice.evaluate(() => [...document.querySelectorAll("[role=menuitemradio]")].find((b) => b.textContent.includes("Reading")).click());
  await alice.waitForFunction(() => !document.querySelector("[role=menuitemradio]"), { timeout: 3000 });
  await alice.evaluate(() => document.querySelector(".propgrid button[aria-label='4 stars']").click());
  await alice.evaluate(() => {
    const el = document.querySelector(".propgrid input[type=date]");
    el.value = "2026-11-12";
    el.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await alice.waitForFunction(() => document.querySelector(".propgrid .datebtn")?.textContent.includes("2026"), { timeout: 3000 });
  const dateText = await alice.$eval(".propgrid .datebtn", (e) => e.textContent.trim());
  check(/Nov 12, 2026/.test(dateText), `a date shows as Nov 12, 2026 (${dateText})`);
  const noteState = (id) => alice.evaluate((id) => fetch(`/api/notes/${id}/props`, { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify({ properties: {} }) }).then((r) => r.json()), id);
  let st;
  for (let i = 0; i < 40; i++) {
    st = await noteState(bookId);
    if (Object.keys(st.props).length >= 4) break;
    await new Promise((r) => setTimeout(r, 150));
  }
  check(Object.keys(st.props).length === 4 && Object.values(st.props).includes("Richard Powers") && Object.values(st.props).includes(4), `the server holds all four values (${JSON.stringify(st.props)})`);
  await alice.reload();
  await alice.waitForFunction(() => document.querySelector(".propgrid input[aria-label=Author]")?.value === "Richard Powers", { timeout: 8000 });
  const bookShown = await alice.evaluate(() => ({
    author: document.querySelector(".propgrid input[aria-label=Author]")?.value,
    status: document.querySelector(".propgrid .status")?.textContent.trim(),
    stars: document.querySelectorAll(".propgrid .starglyph:not(.off)").length,
  }));
  check(bookShown.author === "Richard Powers" && bookShown.status === "Reading" && bookShown.stars === 4, `values survive a reload (${JSON.stringify(bookShown)})`);
  // Undo never takes a property back.
  await alice.evaluate(() => document.querySelector(".cm-content").focus());
  await alice.keyboard.down("Control");
  await alice.keyboard.press("z");
  await alice.keyboard.up("Control");
  await new Promise((r) => setTimeout(r, 300));
  check((await alice.evaluate(() => document.querySelectorAll(".propgrid .starglyph:not(.off)").length)) === 4, "Undo leaves property values alone");

  // A number with its unit, on a Recipe.
  const recipeId = await newNote();
  await openNote(recipeId);
  await alice.keyboard.type("Shakshuka");
  await pickType(alice, "Recipe");
  await alice.waitForSelector(".propgrid input.number");
  await alice.type(".propgrid input.number", "25");
  await alice.keyboard.press("Enter");
  await alice.waitForFunction(() => document.querySelector(".propgrid input.number")?.value === "25 min", { timeout: 3000 });
  check(true, "a number shows with its unit (25 min)");

  // Another account, live. Hal edits the Book; Alice sees it.
  await openNote(bookId);
  await alice.waitForSelector(".propgrid input[aria-label=Author]");
  await alice.evaluate((id) => fetch("/api/shares", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ resource_type: "note", resource_id: id, username: "hal", role: "editor" }) }), bookId);
  await hal.evaluate(() => localStorage.setItem("gnotes.props-open", "1"));
  await hal.evaluate((id) => (location.hash = `#/shared/note/${id}`), bookId);
  await hal.waitForFunction(() => document.querySelector(".propgrid input[aria-label=Author]")?.value === "Richard Powers", { timeout: 10000 });
  check(true, "a sharee sees the type and its values through the note");
  await hal.click(".propgrid button[aria-label='5 stars']");
  await alice.waitForFunction(() => document.querySelectorAll(".propgrid .starglyph:not(.off)").length === 5, { timeout: 8000 });
  check(true, "a property edited by someone else shows live");
  check(await hal.$eval(".propgrid", (g) => !g.textContent.includes("Add property")), "someone else's type has no Add property");

  // A viewer sees the values and no editors.
  await alice.evaluate((id) => fetch("/api/shares", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ resource_type: "note", resource_id: id, username: "hal", role: "viewer" }) }), recipeId);
  await hal.evaluate((id) => (location.hash = `#/shared/note/${id}`), recipeId);
  await hal.waitForFunction(() => document.querySelector(".propgrid .prop-value")?.textContent.includes("25 min"), { timeout: 10000 });
  const viewerGrid = await hal.evaluate(() => ({ inputs: document.querySelectorAll(".propgrid input").length, chipButton: !!document.querySelector(".pane.editor .type-chip") }));
  check(viewerGrid.inputs === 0 && !viewerGrid.chipButton, `a viewer sees values and no editors (${JSON.stringify(viewerGrid)})`);

  // Offline: a value changes with no connection and syncs on reconnect.
  await hal.evaluate((id) => (location.hash = `#/shared/note/${id}`), bookId);
  await hal.waitForFunction(() => document.querySelectorAll(".propgrid .starglyph:not(.off)").length === 5, { timeout: 10000 });
  await openNote(bookId);
  aliceOffline();
  await alice.waitForFunction(() => document.body.innerText.includes("Needs a connection") || document.querySelector(".propgrid .add-prop:disabled"), { timeout: 15000 });
  check(true, "Add property says it needs a connection while offline");
  await alice.click(".propgrid button[aria-label='2 stars']");
  aliceOnline();
  await hal.waitForFunction(() => document.querySelectorAll(".propgrid .starglyph:not(.off)").length === 2, { timeout: 30000 });
  check(true, "a value changed offline syncs when the connection returns");

  // Take the type off: the values stay and show under Other; put it back and they return.
  await pickType(alice, "No type");
  await alice.waitForFunction(() => document.querySelectorAll(".propgrid").length === 0, { timeout: 5000 });
  check(await alice.$eval(".pane.editor .type-chip", (e) => e.textContent.includes("No type")), "removing the type leaves No type");
  await pickType(alice, "Book");
  await alice.waitForFunction(() => document.querySelector(".propgrid input[aria-label=Author]")?.value === "Richard Powers", { timeout: 5000 });
  check(true, "putting the type back brings the values back");

  // A new property from the note appears on other Books.
  await alice.click(".propgrid .add-prop");
  await alice.waitForSelector(".propgrid .add-pop input");
  await alice.type(".propgrid .add-pop input", "Pages");
  await alice.evaluate(() => [...document.querySelectorAll(".propgrid .add-pop .menu-item")].find((b) => b.textContent.includes("Number")).click());
  await alice.click(".propgrid .add-pop .suggested");
  await alice.waitForFunction(() => [...document.querySelectorAll(".propgrid .prop-label")].some((l) => l.textContent.includes("Pages")), { timeout: 8000 });
  await hal.waitForFunction(() => [...document.querySelectorAll(".propgrid .prop-label")].some((l) => l.textContent.includes("Pages")), { timeout: 8000 });
  check(true, "a property added from a note appears on every Book, live");

  // A date range: start only, then both ends, then a clear, and it survives a reload.
  await alice.click(".propgrid .add-prop");
  await alice.waitForSelector(".propgrid .add-pop input");
  await alice.type(".propgrid .add-pop input", "Read");
  await alice.evaluate(() => [...document.querySelectorAll(".propgrid .add-pop .menu-item")].find((b) => b.textContent.includes("Date range")).click());
  await alice.click(".propgrid .add-pop .suggested");
  await alice.waitForSelector(".propgrid button[aria-label='Read: choose dates']", { timeout: 8000 });
  const rangeText = () => alice.$eval(".propgrid button[aria-label='Read: choose dates']", (e) => e.textContent.trim());
  const rangeApi = async () => {
    const r = await noteState(bookId);
    const v = Object.values(r.props ?? {}).find((x) => Array.isArray(x) && x.length === 2);
    return v ? { start: v[0] || null, end: v[1] || null } : null;
  };
  const clickDone = () => alice.evaluate(() => [...document.querySelectorAll("dialog .actions button")].find((b) => b.textContent === "Done").click());
  check((await rangeText()) === "Empty", "a new date range is empty");
  // Clicking through the DOM in one step: a late props refresh can swap the button between the
  // selector resolving and the mouse event landing, and the click is lost with the old node.
  const openRange = () => alice.evaluate(() => document.querySelector(".propgrid button[aria-label='Read: choose dates']").click());
  await openRange();
  await alice.waitForSelector(".month button[data-day]");
  check((await alice.$$(".month")).length === 2, "the range picker shows two months");
  const dayBtn = (n) => alice.evaluate((n) => { const b = [...document.querySelectorAll(".month button[data-day]")][n]; b.click(); return b.dataset.day; }, n);
  const d1 = await dayBtn(2);
  await clickDone();
  await alice.waitForFunction(() => document.querySelector(".propgrid button[aria-label='Read: choose dates']")?.textContent.startsWith("Started"), { timeout: 5000 });
  check(true, `a start alone reads as Started (${await rangeText()})`);
  await openRange();
  await alice.waitForSelector(".month button[data-day]");
  const d2 = await dayBtn(9);
  await clickDone();
  await alice.waitForFunction(() => document.querySelector(".propgrid button[aria-label='Read: choose dates']")?.textContent.includes("→"), { timeout: 5000 });
  check(true, `start then finish reads as a range (${await rangeText()})`);
  let rv;
  for (let i = 0; i < 40; i++) {
    rv = await rangeApi();
    if (rv?.end) break;
    await new Promise((r) => setTimeout(r, 150));
  }
  check(rv?.start === d1 && rv?.end === d2, `the server holds the range (${JSON.stringify(rv)} vs ${d1}, ${d2})`);
  await alice.reload();
  await alice.waitForFunction(() => document.querySelector(".propgrid button[aria-label='Read: choose dates']")?.textContent.includes("→"), { timeout: 8000 });
  check(true, "a date range survives a reload");
  await openRange();
  await alice.waitForSelector("button[aria-label='Clear the finish']");
  await alice.click("button[aria-label='Clear the finish']");
  await clickDone();
  await alice.waitForFunction(() => document.querySelector(".propgrid button[aria-label='Read: choose dates']")?.textContent.startsWith("Started"), { timeout: 5000 });
  check(true, "clearing the finish leaves the start");
  await alice.waitForFunction(() => !document.querySelector("dialog"), { timeout: 5000 });
  await alice.click(".propgrid button[aria-label='Clear Read']");
  await alice.waitForFunction(() => document.querySelector(".propgrid button[aria-label='Read: choose dates']")?.textContent.trim() === "Empty", { timeout: 5000 });
  check(true, "clearing the range empties it");

  // ---- Relationships (phase 2): a Car service belongs to a car, the car lists its services ----
  const api2 = (method, path, body) => alice.evaluate((method, path, body) => fetch(`/api${path}`, { method, headers: { "content-type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) }).then((r) => r.json().catch(() => ({}))), method, path, body);
  const titled = async (text) => {
    const id = await newNote();
    await openNote(id);
    await alice.keyboard.type(text);
    return id;
  };
  const carId = await titled("Audi TT");
  const serviceId = await titled("Timing belt and water pump");
  await pickType(alice, "Car service");
  await alice.waitForFunction(() => [...document.querySelectorAll(".propgrid .prop-label")].some((l) => l.textContent.includes("Belongs to")), { timeout: 5000 });
  await alice.click(".propgrid button[aria-label^='Belongs to']");
  await alice.waitForSelector("dialog input[type=search]");
  await alice.type("dialog input[type=search]", "Audi");
  await alice.waitForFunction(() => [...document.querySelectorAll("dialog .row .label")].some((l) => l.textContent.trim() === "Audi TT"), { timeout: 5000 });
  check(await alice.evaluate(() => ![...document.querySelectorAll("dialog .row .label")].some((l) => l.textContent.includes("Timing belt"))), "the link picker leaves out the note itself");
  await alice.evaluate(() => [...document.querySelectorAll("dialog .row")].find((r) => r.textContent.includes("Audi TT")).click());
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".propgrid .chip-title")?.textContent === "Audi TT", { timeout: 5000 });
  check(true, "picking a note shows it as a chip");
  let svc;
  for (let i = 0; i < 40; i++) {
    svc = await noteState(serviceId);
    if (Object.values(svc.props).includes(carId)) break;
    await new Promise((r) => setTimeout(r, 150));
  }
  check(Object.values(svc.props).includes(carId), "the server holds the link as the note's id");
  await openNote(carId);
  await alice.waitForFunction(() => document.querySelector(".relations")?.textContent.includes("Timing belt and water pump"), { timeout: 8000 });
  const rel = await alice.$eval(".relations", (e) => e.textContent.replace(/\s+/g, " "));
  check(rel.includes("Linked by Property") && rel.includes("Car service · Belongs to"), `the car lists the service under Linked by Property (${rel})`);
  await alice.evaluate(() => document.querySelector(".relations .backlink").click());
  await alice.waitForFunction(() => document.querySelector(".propgrid .chip-title")?.textContent === "Audi TT", { timeout: 5000 });
  check(true, "a related row opens the note");
  await alice.click(".propgrid .chip-open");
  await alice.waitForFunction(() => document.querySelector(".cm-content")?.innerText.includes("Audi TT") && !document.querySelector(".propgrid"), { timeout: 5000 });
  check(true, "a chip opens its note");
  await openNote(serviceId);
  await alice.click(".propgrid .chip-x");
  await alice.waitForFunction(() => !document.querySelector(".propgrid .chip"), { timeout: 5000 });
  await openNote(carId);
  await alice.waitForFunction(() => !document.querySelector(".relations"), { timeout: 8000 });
  check(true, "removing the link takes the service off the car's list");

  // Trashing the target leaves a dim, unclickable Unavailable note.
  await openNote(serviceId);
  await alice.click(".propgrid button[aria-label^='Belongs to']");
  await alice.waitForSelector("dialog input[type=search]");
  await alice.type("dialog input[type=search]", "Audi");
  await alice.waitForFunction(() => [...document.querySelectorAll("dialog .row .label")].some((l) => l.textContent.trim() === "Audi TT"), { timeout: 5000 });
  await alice.evaluate(() => [...document.querySelectorAll("dialog .row")].find((r) => r.textContent.includes("Audi TT")).click());
  await closed(alice);
  await alice.waitForSelector(".propgrid .chip-title");
  await api2("DELETE", `/notes/${carId}`);
  await alice.waitForFunction(() => document.querySelector(".propgrid .chip.gone .chip-title")?.textContent === "Unavailable note", { timeout: 8000 });
  check(await alice.evaluate(() => !document.querySelector(".propgrid .chip.gone button.chip-open")), "a trashed target reads Unavailable note and doesn't open");

  // A notebook's default type: a note made there starts as that type.
  const types = (await api2("GET", "/types")).types;
  const plantType = types.find((t) => t.name === "Plant").id;
  const gardenId = (await api2("POST", "/notebooks", { name: "Garden" })).id;
  await api2("PATCH", `/notebooks/${gardenId}`, { default_type_id: plantType });
  await alice.evaluate((id) => (location.hash = `#/nb/${id}`), gardenId);
  await alice.waitForSelector(".pane.list .status button.suggested", { timeout: 8000 });
  await new Promise((r) => setTimeout(r, 600));
  await alice.click(".pane.list .status button.suggested");
  await alice.waitForSelector(".pane.editor .cm-content[contenteditable=true]");
  await alice.waitForFunction(() => [...document.querySelectorAll(".propgrid .prop-label")].some((l) => l.textContent.includes("Bed")), { timeout: 5000 });
  await alice.waitForFunction(() => document.querySelector(".pane.editor .type-chip")?.textContent.includes("Plant"), { timeout: 5000 });
  check(true, "a note made in a notebook with a default type starts as that type");
  await alice.keyboard.type("Tomatoes");
  // The text has to be on the server before the outage, or the cut can take it with it.
  await until("the first default-typed note's text on the server", async () => (await api2("GET", "/tree")).notes.some((n) => n.notebook_id === gardenId && n.title === "Tomatoes"));
  // Offline too: the type goes into the note on the device and syncs later.
  aliceOffline();
  await alice.click(".pane.editor header button[aria-label='New Note']");
  await alice.waitForFunction(() => [...document.querySelectorAll(".propgrid .prop-label")].some((l) => l.textContent.includes("Bed")), { timeout: 8000 });
  await alice.keyboard.type("Basil");
  await alice.waitForFunction(() => document.querySelector(".pane.editor .type-chip")?.textContent.includes("Plant"), { timeout: 5000 });
  check(true, "a note made offline in that notebook starts typed too");
  aliceOnline();
  let plants = 0;
  // The device reconnects on its own backoff, then sends the note made offline: wait for that to land.
  await until("both default-typed notes to reach the server", async () => {
    const tree = await api2("GET", "/tree");
    plants = tree.notes.filter((n) => n.notebook_id === gardenId && n.type_id === plantType).length;
    return plants >= 2;
  }).catch(() => {});
  check(plants === 2, `both default-typed notes hold the type on the server (${plants})`);


  // The type editor in Settings.
  await alice.evaluate(() => (location.hash = "#/settings/types"));
  await alice.waitForSelector(".types .row-btn");
  const typeRows = await alice.evaluate(() => [...document.querySelectorAll(".types .row-btn")].map((b) => b.textContent.trim().replace(/\s+/g, " ")));
  check(typeRows.some((r) => r.startsWith("Book") && r.includes("Pages")), `Settings lists the types with their properties (${typeRows[0]})`);
  await alice.evaluate(() => [...document.querySelectorAll(".types .row-btn")].find((b) => b.textContent.includes("Book")).click());
  await alice.waitForSelector("dialog #type-form");
  await alice.evaluate(() => [...document.querySelectorAll("dialog .actions button")].find((b) => b.textContent.includes("Delete Type")).click());
  await alice.waitForFunction(() => document.body.innerText.includes("They keep their values"), { timeout: 3000 });
  check(true, "Delete Type asks first and says the notes keep their values");
  await alice.evaluate(() => [...document.querySelectorAll("dialog button")].filter((b) => b.textContent.trim() === "Cancel").at(-1)?.click());

  // ---- Saved views (a table of one type's notes) ----
  const recipes = [["Pasta e fagioli", 40, "2026-11-02"], ["Overnight oats", 5, "2026-11-20"], ["Lentil soup", 25, "2026-10-10"], ["Pancakes", 20, "2026-12-01"], ["Braised short ribs", 180, "2026-09-14"]];
  const seedKey = await alice.evaluate(() => fetch("/api/me/keys", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ name: "Seeder", scope: "write" }) }).then((r) => r.json()).then((k) => k.token));
  for (const [title, time, made] of recipes) {
    const status = await alice.evaluate((key, title, time, made) => fetch("/api/v1/notes", { method: "POST", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" }, credentials: "omit", body: JSON.stringify({ text: `# ${title}\n\nGood.`, type: "Recipe", properties: { Time: time, "Last made": made } }) }).then((r) => r.status), seedKey, title, time, made);
    if (status >= 300) throw new Error(`seeding ${title}: ${status}`);
  }
  await alice.evaluate(() => (location.hash = "#/"));
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.sidebar .label")].some((l) => l.textContent.trim() === "New View"), { timeout: 8000 });
  check(true, "the sidebar offers a New View under Views");
  await alice.evaluate(() => [...document.querySelectorAll(".pane.sidebar .row")].find((r) => r.textContent.includes("New View")).click());
  await alice.waitForSelector(".filterbar", { timeout: 8000 });
  const chipText = () => alice.evaluate(() => [...document.querySelectorAll(".filterbar .chip")].map((c) => c.textContent.trim().replace(/\s+/g, " ")));
  const typeChip = (await chipText())[0];
  check(typeChip.startsWith("Type is"), `a new view starts with a Type chip (${typeChip})`);
  // The first type is whatever the account lists first; switch to Recipe.
  await alice.evaluate(() => [...document.querySelectorAll(".filterbar button.chip")].find((b) => b.getAttribute("aria-label") === "Type")?.click());
  await alice.waitForSelector("[role=menu] [role=menuitem], [role=menu] [role=menuitemradio], .menu .menu-item", { timeout: 3000 });
  await alice.evaluate(() => [...document.querySelectorAll("[role=menu] *, .menu .menu-item")].find((e) => e.textContent.trim() === "Recipe" && e.children.length < 3)?.click());
  await alice.waitForFunction(() => document.querySelector(".hero .count")?.textContent.trim() === "6 recipes", { timeout: 10000 }).catch(() => {});
  const countAll = await alice.$eval(".hero .count", (e) => e.textContent.trim());
  check(/^6 recipes$/.test(countAll), `the table counts every Recipe (${countAll})`);
  const tableTitles = () => alice.evaluate(() => [...document.querySelectorAll(".tablebox tbody tr .title-col")].map((c) => c.textContent.trim()));
  check((await tableTitles()).length === 6, "six rows, one per recipe");
  const heads = await alice.evaluate(() => [...document.querySelectorAll(".tablebox thead th")].map((h) => h.textContent.trim()));
  check(heads.join(",") === "Title,Time,Serves,Source,Last made", `columns are the type's properties, Tags hidden while no recipe has one (${heads})`);
  check(await alice.evaluate(() => [...document.querySelectorAll(".tablebox tbody tr")].some((r) => r.textContent.includes("Pasta e fagioli") && r.textContent.includes("40 min"))), "a number column shows its unit");
  // A filter: Time is under 30.
  await alice.evaluate(() => [...document.querySelectorAll(".filterbar button.chip")].find((b) => b.getAttribute("aria-label") === "Add a filter").click());
  await alice.waitForSelector("[role=menu]", { timeout: 3000 });
  await alice.evaluate(() => [...document.querySelectorAll("[role=menu] *")].find((e) => e.textContent.trim() === "Time" && e.children.length < 3)?.click());
  await alice.waitForSelector("dialog #cond-form select[aria-label=Operator]", { timeout: 3000 });
  await alice.select("dialog #cond-form select[aria-label=Operator]", "lt");
  await alice.type("dialog #cond-form input[aria-label=Value]", "30");
  await alice.click("dialog .actions .suggested");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".hero .count")?.textContent.includes("of 6"), { timeout: 8000 });
  check((await alice.$eval(".hero .count", (e) => e.textContent.trim())) === "4 of 6 recipes", "Time is under 30 narrows the table to 4 of 6");
  const chips = await chipText();
  check(chips.some((t) => t.startsWith("Time is under 30")), `the condition shows as a chip in plain words (${JSON.stringify(chips)})`);
  // Sort.
  await alice.evaluate(() => [...document.querySelectorAll(".filterbar button.chip")].find((b) => b.getAttribute("aria-label") === "Sort").click());
  await alice.waitForSelector("[role=menu]", { timeout: 3000 });
  await alice.evaluate(() => [...document.querySelectorAll("[role=menu] *")].find((e) => e.textContent.trim() === "Time: Lowest first" && e.children.length < 3)?.click());
  await alice.waitForFunction(() => document.querySelector(".tablebox tbody tr .title-col")?.textContent.trim() === "Overnight oats", { timeout: 8000 });
  const sorted = await tableTitles();
  check(sorted[0] === "Overnight oats" && sorted[1] === "Pancakes" && sorted.slice(2).sort().join("|") === "Lentil soup|Shakshuka", `sorted by Time, lowest first (${sorted})`);
  // Save.
  check(await alice.evaluate(() => document.querySelector(".statebar")?.textContent.includes("Not saved yet")), "a new view says it isn't saved");
  await alice.evaluate(() => [...document.querySelectorAll(".statebar button")].find((b) => b.textContent.includes("Save View")).click());
  await alice.waitForSelector("dialog input", { timeout: 3000 });
  await alice.type("dialog input", "Quick dinners");
  await alice.keyboard.press("Enter");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".statebar.empty") && location.hash.startsWith("#/view/") && !location.hash.endsWith("/new"), { timeout: 8000 }).catch(async () => {
    throw new Error(`FAILED: after Save View the bar says ${JSON.stringify(await alice.evaluate(() => [document.querySelector(".statebar")?.textContent, location.hash, document.querySelector(".hero h1")?.textContent]))} ${JSON.stringify(await alice.evaluate(() => fetch("/api/views").then((r) => r.text())))}`);
  });
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.sidebar .row")].some((r) => r.textContent.includes("Quick dinners")), { timeout: 8000 });
  const sideRow = await alice.evaluate(() => [...document.querySelectorAll(".pane.sidebar .row")].find((r) => r.textContent.includes("Quick dinners")).textContent.trim().replace(/\s+/g, " "));
  check(/Quick dinners/.test(sideRow), `Save View adds it to the sidebar (${sideRow})`);
  // Persisted: reload and it's there, the same.
  await alice.reload();
  await alice.waitForSelector(".tablebox tbody tr", { timeout: 15000 });
  check((await alice.$eval(".hero .count", (e) => e.textContent.trim())) === "4 of 6 recipes", "after a reload the saved view runs the same question");
  // Change it: the bar says Edited, Save as New leaves the original alone.
  await alice.evaluate(() => [...document.querySelectorAll(".filterbar .chip-x")][0].click());
  await alice.waitForFunction(() => document.querySelector(".statebar .edited"), { timeout: 5000 });
  await alice.waitForFunction(() => document.querySelector(".hero .count")?.textContent.trim() === "6 recipes", { timeout: 8000 });
  check(true, "removing the filter marks the view Edited and shows all six");
  await alice.evaluate(() => [...document.querySelectorAll(".statebar button")].find((b) => b.textContent.includes("Save as New")).click());
  await alice.waitForSelector("dialog input", { timeout: 3000 });
  await alice.evaluate(() => (document.querySelector("dialog input").value = ""));
  await alice.type("dialog input", "All recipes");
  await alice.keyboard.press("Enter");
  await closed(alice);
  await alice.waitForFunction(() => [...document.querySelectorAll(".pane.sidebar .row")].some((r) => r.textContent.includes("All recipes")), { timeout: 8000 });
  const savedViews = await alice.evaluate(() => fetch("/api/views").then((r) => r.json()));
  const names = (savedViews.views ?? savedViews).map((v) => v.name).sort();
  check(names.join(",") === "All recipes,Quick dinners", `Save as New makes a second view (${names})`);
  const quick = (savedViews.views ?? savedViews).find((v) => v.name === "Quick dinners");
  check(quick.query.where.length === 1, "and leaves the first one's filter alone");
  // Rename and delete.
  await alice.evaluate(() => [...document.querySelectorAll("[aria-label='View menu']")].at(-1).click());
  await alice.waitForSelector("[role=menu]", { timeout: 3000 });
  await alice.evaluate(() => [...document.querySelectorAll("[role=menu] *")].find((e) => e.textContent.trim() === "Rename" && e.children.length < 3).click());
  await alice.waitForSelector("dialog input", { timeout: 3000 });
  await alice.evaluate(() => (document.querySelector("dialog input").value = ""));
  await alice.type("dialog input", "Every recipe");
  await alice.keyboard.press("Enter");
  await closed(alice);
  await alice.waitForFunction(() => document.querySelector(".hero h1")?.textContent.trim() === "Every recipe", { timeout: 8000 });
  check(true, "Rename changes the view's title");
  // A row opens its note; New Recipe makes a typed note.
  await alice.click(".tablebox tbody tr");
  await alice.waitForSelector(".cm-content[contenteditable=true]", { timeout: 8000 });
  check(await alice.$eval(".pane.editor .type-chip", (e) => e.textContent.includes("Recipe")), "a row opens its note");
  await alice.evaluate(() => history.back());
  await alice.waitForSelector(".hero h1", { timeout: 8000 });
  await alice.click("header .new");
  await alice.waitForSelector(".cm-content[contenteditable=true]", { timeout: 8000 });
  await alice.waitForFunction(() => document.querySelector(".pane.editor .type-chip")?.textContent.includes("Recipe"), { timeout: 8000 });
  check(true, "New Recipe from a view makes a note already typed Recipe");
  await alice.evaluate(() => [...document.querySelectorAll(".pane.sidebar .row")].find((r) => r.textContent.includes("Every recipe"))?.click());
  await alice.waitForSelector(".hero h1", { timeout: 8000 });
  await alice.evaluate(() => [...document.querySelectorAll("[aria-label='View menu']")].at(-1).click());
  await alice.waitForSelector("[role=menu]", { timeout: 3000 });
  await alice.evaluate(() => [...document.querySelectorAll("[role=menu] *")].find((e) => e.textContent.trim() === "Delete View" && e.children.length < 3).click());
  await alice.waitForSelector("dialog", { timeout: 3000 });
  await alice.evaluate(() => [...document.querySelectorAll("dialog button")].find((b) => b.textContent.includes("Delete"))?.click());
  await alice.waitForFunction(() => ![...document.querySelectorAll(".pane.sidebar .row")].some((r) => r.textContent.includes("Every recipe")), { timeout: 8000 });
  check(true, "Delete View removes it from the sidebar");

  // ---- Board: a view's notes as cards in columns by a choice property ----
  {
    const api = (page, method, path, body) => page.evaluate((method, path, body) => fetch(`/api${path}`, { method, headers: { "content-type": "application/json" }, body: body ? JSON.stringify(body) : undefined }).then(async (r) => ({ status: r.status, body: await r.json().catch(() => null) })), method, path, body);
    const types = (await api(alice, "GET", "/types")).body.types;
    const book = types.find((t) => t.name === "Book");
    const statusProp = book.properties.find((p) => p.name === "Status");
    const optId = (label) => statusProp.options.find((o) => o.label === label).id;
    const shelf = [["Dune", "To read"], ["Piranesi", "Reading"], ["Emma", "Reading"], ["Ulysses", "Done"], ["Walden", "To read"]];
    const ids = {};
    for (const [title, status] of shelf) {
      const r = await alice.evaluate((key, title, status) => fetch("/api/v1/notes", { method: "POST", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" }, credentials: "omit", body: JSON.stringify({ text: `# ${title}\n\nA book.`, type: "Book", properties: { Status: status, Author: "Someone" } }) }).then((r) => r.json()), seedKey, title, status);
      ids[title] = r.id;
    }
    const made = await api(alice, "POST", "/views", { name: "Shelf board", query: { type_id: book.id, where: [], sort: [] }, layout: { kind: "board", columns: [], group_by: statusProp.id } });
    if (made.status >= 300) throw new Error(`creating the board view: ${made.status}`);
    const viewId = made.body.id;
    await alice.evaluate((id) => (location.hash = `#/view/${id}`), viewId);
    await alice.waitForSelector(".board .col", { timeout: 10000 });
    // Other tests leave Books behind, so count only this shelf's titles; the header count covers them all.
    const mine = new Set(shelf.map((s) => s[0]).concat(["New Note"]));
    const cols = () => alice.evaluate((mine) => [...document.querySelectorAll(".board .col")].map((c) => { const cards = [...c.querySelectorAll(".card strong")].map((s) => s.textContent.trim()); return { name: c.querySelector(".status").textContent.trim(), n: c.querySelector(".n").textContent.trim(), total: cards.length, cards: cards.filter((t) => mine.includes(t)) }; }), [...mine]);
    await alice.waitForFunction(() => document.querySelectorAll(".board .card").length >= 5, { timeout: 10000 });
    const first = await cols();
    check(first.map((c) => c.name).join(",") === "To read,Reading,Done" && first.every((c) => c.n === String(c.total)), `a Book board has one column per Status option, each with its count (${first.map((c) => `${c.name}:${c.n}`)})`);
    check(first[0].cards.length === 2 && first[1].cards.length === 2 && first[2].cards.length === 1, "this shelf's books are 2, 2 and 1");
    check(first[0].cards.includes("Dune") && first[1].cards.includes("Piranesi"), "cards sit in their column");
    check((await alice.$eval(".board .card", (c) => c.textContent)).includes("Someone"), "a card shows its first property under the title");
    check(await alice.evaluate(() => /Dragging a card to another column changes that book's status/.test(document.querySelector(".hint")?.textContent ?? "")), "the board says what dragging changes");

    // Drag Walden to Done.
    const drag = (title, column) => alice.evaluate((title, column) => {
      const card = [...document.querySelectorAll(".board .card")].find((c) => c.textContent.includes(title));
      const col = [...document.querySelectorAll(".board .col")].find((c) => c.querySelector(".status").textContent.trim() === column);
      const dt = new DataTransfer();
      const fire = (el, t) => el.dispatchEvent(new DragEvent(t, { bubbles: true, cancelable: true, dataTransfer: dt }));
      fire(card, "dragstart"); fire(col, "dragover"); fire(col, "drop"); fire(card, "dragend");
    }, title, column);
    await drag("Walden", "Done");
    await alice.waitForFunction(() => [...document.querySelectorAll(".board .col")].find((c) => c.querySelector(".status").textContent.trim() === "Done")?.textContent.includes("Walden"), { timeout: 8000 });
    let walden = false;
    for (let i = 0; i < 20 && !walden; i++) {
      walden = (await api(alice, "POST", "/query", { query: { type_id: book.id, where: [{ field: statusProp.id, op: "is", value: optId("Done") }], sort: [] } })).body.rows.some((r) => r.title === "Walden");
      if (!walden) await new Promise((r) => setTimeout(r, 300));
    }
    check(walden, "dragging a card to Done sets the note's Status on the server");
    const hist = async () => {
      for (let i = 0; i < 20; i++) {
        const list = (await api(alice, "GET", `/notes/${ids.Walden}/history`)).body;
        for (const v of list) {
          const ver = (await api(alice, "GET", `/notes/${ids.Walden}/history/${v.id}`)).body;
          if (ver.props?.[statusProp.id] === optId("Done")) return true;
        }
        await new Promise((r) => setTimeout(r, 500));
      }
      return false;
    };
    check(await hist(), "and the move is in the note's History");

    // New Book in the Reading column makes a Book with Status Reading.
    await alice.evaluate(() => [...document.querySelectorAll(".board .col")].find((c) => c.querySelector(".status").textContent.trim() === "Reading").querySelector(".newbtn").click());
    await alice.waitForSelector(".cm-content", { timeout: 10000 });
    await alice.evaluate((id) => (location.hash = `#/view/${id}`), viewId);
    await alice.waitForSelector(".board .col", { timeout: 10000 });
    await alice.waitForFunction(() => [...document.querySelectorAll(".board .card strong")].some((s) => s.textContent.trim() === "New Note"), { timeout: 10000 });
    const reading = (await cols()).find((c) => c.name === "Reading");
    check(reading.cards.includes("New Note"), `New Book in Reading makes a Book with Status Reading (${reading.cards})`);

    // At phone width a card's menu moves it. The width change is a resize the app answers live:
    // wait until the board has laid itself out for the phone (no card is mouse-draggable now),
    // or the layout's own resize event can close the menu right after it opens.
    await alice.setViewport({ width: 390, height: 800 });
    await alice.waitForFunction(() => !document.querySelector(".board .card[draggable=true]"), { timeout: 10000 });
    await alice.evaluate(() => [...document.querySelectorAll(".board .card")].find((c) => c.textContent.includes("Emma")).parentElement.querySelector(".more button").click());
    const menuItems = () => alice.evaluate(() => [...document.querySelectorAll("[role=menu] [role=menuitem], [role=menu] [role=menuitemradio], [role=menu] button")].map((e) => e.textContent.trim()).filter(Boolean));
    let items = [];
    await until("a card's menu to list the columns", async () => ((items = await menuItems()), items.length > 0), 5000);
    check(items.includes("Move to Done") && items.includes("Move to To read"), `a card's menu lists the columns (${items})`);
    await alice.evaluate(() => [...document.querySelectorAll("[role=menu] *")].find((e) => e.textContent.trim() === "Move to Done" && e.children.length < 3)?.click());
    await alice.waitForFunction(() => [...document.querySelectorAll(".board .col")].find((c) => c.querySelector(".status").textContent.trim() === "Done")?.textContent.includes("Emma"), { timeout: 8000 });
    let emma = false;
    for (let i = 0; i < 20 && !emma; i++) {
      emma = (await api(alice, "POST", "/query", { query: { type_id: book.id, where: [{ field: statusProp.id, op: "is", value: optId("Done") }], sort: [] } })).body.rows.some((r) => r.title === "Emma");
      if (!emma) await new Promise((r) => setTimeout(r, 300));
    }
    check(emma, "Move to Done from the card menu sets Status at phone width");
    await alice.setViewport({ width: 1280, height: 800 });

    // A viewer's card doesn't move.
    await api(alice, "POST", "/shares", { resource_type: "note", resource_id: ids.Dune, username: "dave", role: "viewer" });
    const dave = await login(browser, "dave");
    const bv = await api(dave, "POST", "/views", { name: "Dave's books", query: { type_id: book.id, where: [], sort: [] }, layout: { kind: "board", columns: [], group_by: statusProp.id } });
    if (bv.status >= 300) throw new Error(`dave's board view: ${bv.status} ${JSON.stringify(bv.body)}`);
    await dave.evaluate((id) => (location.hash = `#/view/${id}`), bv.body.id);
    await dave.waitForSelector(".board .card", { timeout: 10000 });
    check(await dave.evaluate(() => document.querySelectorAll(".board .card").length >= 1 && !document.querySelector(".board .card[draggable=true]") && !document.querySelector(".board .more")), "a viewer's card isn't draggable and has no Move menu");
  }

  console.log("all checks passed");
} finally {
  await browser?.close();
  server.kill();
  passthrough.close();
  whisper.close();
  realtime.close();
  rmSync(data, { recursive: true, force: true });
}
