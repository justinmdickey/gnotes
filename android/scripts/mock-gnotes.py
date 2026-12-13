#!/usr/bin/env python3
"""A tiny fake gnotes server for checking the note editor on an emulator. Never a real server, no real data.

  python3 scripts/mock-gnotes.py [port]        (default 18491; run it on the build host, the emulator reaches it as 10.0.2.2:<port>)

Sign in as any user with any password. It serves one notebook with one note, and a PATCH of a note names the version it was
based on and is merged with whatever was written since, character by character, like the real server does. A second writer:

  curl -s -X POST localhost:18491/_mock/remote -d '{"find":"two","insert":" (from elsewhere)"}'   # insert after the first match
  curl -s -X POST localhost:18491/_mock/status -d '{"code":404}'                                    # every note save now answers 404 (0 = ok)
  curl -s -X POST localhost:18491/_mock/delay  -d '{"ms":3000}'                                     # hold each save this long (typing during a save)
  curl -s localhost:18491/_mock/note                                                                # the note as the server has it
  curl -s -X POST localhost:18491/_mock/set -d '{"text":"# Title\\nbody"}'                           # replace the editable note's text (a new version)
  curl -s 'localhost:18491/_mock/note?id=<id>'                                                      # any note's text (extras, and notes the app made)
Every other note is editable too (last write wins) and POST /api/v1/notes makes new ones, so Today and New note work.
"""
import difflib, json, sys, threading, time, urllib.parse, uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.Lock()
DELETED = []                                            # ids the app trashed or deleted, newest last (GET /_mock/deleted)
HISTORY = ["# Shopping\nmilk\neggs\nbread\n"]          # HISTORY[i] is the note's text at version "v<i>"
STATE = {"status": 0, "delay_ms": 0}
NOTE_ID = "11111111-1111-1111-1111-111111111111"
BOOK_ID = "22222222-2222-2222-2222-222222222222"


def hunks(a, b):
    return [(i1, i2, b[j1:j2]) for tag, i1, i2, j1, j2 in difflib.SequenceMatcher(None, a, b, autojunk=False).get_opcodes() if tag != "equal"]


def merge(base, local, remote):
    """Three-way: both sides' changes kept; at a spot both changed, remote's new text then local's."""
    items = sorted([(h, True) for h in hunks(base, local)] + [(h, False) for h in hunks(base, remote)], key=lambda x: (x[0][0], x[0][1]))
    out, pos, i = [], 0, 0
    while i < len(items):
        s, e = items[i][0][0], items[i][0][1]
        cluster = [items[i]]
        i += 1
        while i < len(items) and (items[i][0][0] < e or items[i][0][0] == s):
            cluster.append(items[i]); e = max(e, items[i][0][1]); i += 1
        out.append(base[pos:s])
        if len({m for _, m in cluster}) == 1:
            at = s
            for (a, b, t), _ in cluster:
                out.append(base[at:a]); out.append(t); at = b
        else:
            seen = set()
            for (h, m) in [c for c in cluster if not c[1]] + [c for c in cluster if c[1]]:
                if h not in seen:
                    seen.add(h); out.append(h[2])
        pos = e
    out.append(base[pos:])
    return "".join(out)


def note_json():
    text = HISTORY[-1]
    return {"id": NOTE_ID, "notebook_id": BOOK_ID, "title": text.splitlines()[0].lstrip("# ") if text else "", "owner": "demo", "role": "owner",
            "updated_at": "2026-12-10T00:00:00Z", "pinned": False, "version": f"v{len(HISTORY) - 1}", "text": text, "type": None, "properties": []}


# A few extra notebooks and notes (made-up) so the list screens have something to show; the first note stays the editable one.
EXTRA_BOOKS = [("33333333-0000-0000-0000-000000000001", "Home"), ("33333333-0000-0000-0000-000000000002", "Garden"), ("33333333-0000-0000-0000-000000000003", "Reading")]
EXTRA_NOTES = [
    ("44444444-0000-0000-0000-000000000001", EXTRA_BOOKS[0][0], "Shelf plans", "# Shelf plans\nMeasure the alcove.\n- [ ] buy brackets\n- [x] sand the boards\n"),
    ("44444444-0000-0000-0000-000000000002", EXTRA_BOOKS[0][0], "Weekend jobs", "# Weekend jobs\n- [ ] gutters\n- [ ] shelf\n"),
    ("44444444-0000-0000-0000-000000000003", EXTRA_BOOKS[1][0], "Tomatoes", "# Tomatoes\nStart seeds in March.\n"),
    ("44444444-0000-0000-0000-000000000004", EXTRA_BOOKS[2][0], "Book list", "# Book list\nThe Overstory\nPiranesi\n"),
]

# Nested notebooks three levels deep, loose top-level notes and a few dozen more notes, for the Notes tree.
NESTED = [  # (id, parent index in EXTRA_BOOKS or None for another nested one, name)
    ("33333333-0000-0000-0000-000000000011", EXTRA_BOOKS[0][0], "Kitchen"),
    ("33333333-0000-0000-0000-000000000012", "33333333-0000-0000-0000-000000000011", "Appliances"),
    ("33333333-0000-0000-0000-000000000013", "33333333-0000-0000-0000-000000000012", "Manuals"),
    ("33333333-0000-0000-0000-000000000014", EXTRA_BOOKS[1][0], "Beds"),
    ("33333333-0000-0000-0000-000000000015", "33333333-0000-0000-0000-000000000014", "Raised bed"),
    ("33333333-0000-0000-0000-000000000016", EXTRA_BOOKS[2][0], "Fiction"),
]
_places = [None, None, None] + [n[0] for n in NESTED] + [b[0] for b in EXTRA_BOOKS] * 3
for k in range(5, 50):
    place = _places[k % len(_places)]
    EXTRA_NOTES.append((f"44444444-0000-0000-0000-{k:012d}", place, f"Note {k:02d} {['ideas', 'plan', 'draft', 'list', 'recipe'][k % 5]}", f"# Note {k:02d}\nSome words for note {k}.\n"))


TEXTS = {i: x for i, b, t, x in EXTRA_NOTES}      # every extra note's current text (editable, last write wins)
CREATED = []                                     # notes the app made: (id, notebook_id)
MADE_BOOKS = []                                  # notebooks the app made: (id, parent, name)


def title_of(text):
    return text.splitlines()[0].lstrip("# ") if text else ""


def tree_json():
    text = HISTORY[-1]
    books = [{"id": i, "parent_id": None, "name": n, "owner": "demo", "role": "owner", "updated_at": 1} for i, n in EXTRA_BOOKS]
    books += [{"id": i, "parent_id": p, "name": n, "owner": "demo", "role": "owner", "updated_at": 1} for i, p, n in NESTED]
    books += [{"id": i, "parent_id": p, "name": n, "owner": "demo", "role": "owner", "updated_at": 1} for i, p, n in MADE_BOOKS]
    notes = [{"id": i, "notebook_id": b, "title": title_of(TEXTS[i]) or t, "preview": TEXTS[i].splitlines()[1] if len(TEXTS[i].splitlines()) > 1 else "", "owner": "demo", "role": "owner",
              "updated_at": int(time.time() * 1000) - k * 3600000, "shared": False, "shared_with": [], "hide_tasks": False, "pinned": k == 0}
             for k, (i, b, t, x) in enumerate(EXTRA_NOTES)]
    notes += [{"id": i, "notebook_id": b, "title": title_of(TEXTS[i]), "preview": "", "owner": "demo", "role": "owner", "updated_at": int(time.time() * 1000),
               "shared": False, "shared_with": [], "hide_tasks": False, "pinned": False} for i, b in CREATED]
    # One notebook someone else shared read-only: the tree must not offer a + on it.
    books.append({"id": "33333333-0000-0000-0000-000000000099", "parent_id": None, "name": "Library", "owner": "sam", "role": "viewer", "updated_at": 1, "shared": True})
    return {"notebooks": [{"id": BOOK_ID, "parent_id": None, "name": "Lists", "owner": "demo", "role": "owner", "updated_at": 1}] + books,
            "notes": notes + [{"id": NOTE_ID, "notebook_id": BOOK_ID, "title": note_json()["title"], "preview": "milk", "owner": "demo", "role": "owner",
                       "updated_at": int(time.time() * 1000), "shared": False, "shared_with": [], "hide_tasks": False, "pinned": False}],
            "shared": []}


def snip(text, q):
    body = " ".join(l for l in text.splitlines()[1:] if l.strip()) or text
    k = body.lower().find(q)
    if k < 0: return [{"text": body[:80], "hit": False}]
    return [{"text": body[:k], "hit": False}, {"text": body[k:k + len(q)], "hit": True}, {"text": body[k + len(q):][:60], "hit": False}]


def extra_json(i, b):
    return {"id": i, "notebook_id": b, "title": title_of(TEXTS[i]), "owner": "demo", "role": "owner", "updated_at": "2026-12-10T00:00:00Z", "pinned": False,
            "version": f"e{len(TEXTS[i])}", "text": TEXTS[i], "type": None, "properties": []}


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}") if n else {}

    def send(self, code, obj, headers=None):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(data)))
        for k, v in (headers or {}).items(): self.send_header(k, v)
        self.end_headers(); self.wfile.write(data)

    def do_GET(self):
        p = self.path.split("?")[0]
        with LOCK:
            if p.startswith("/api/search"):
                q = self.path.split("q=")[-1].replace("%20", " ").lower()
                q = urllib.parse.unquote_plus(q)
                pool = [(i, title_of(TEXTS[i]) or t, TEXTS[i]) for i, b, t, x in EXTRA_NOTES] + [(i, title_of(TEXTS[i]), TEXTS[i]) for i, b in CREATED] + [(NOTE_ID, note_json()["title"], HISTORY[-1])]
                hits = [(i, t, x) for i, t, x in pool if q and (q in t.lower() or q in x.lower())]
                kind = "meaning" if "meaning" in p else "text"
                return self.send(200, {"results": [{"note": i, "title": t, "snippet": snip(x, q), "source": kind} for i, t, x in hits]})
            if p == "/_mock/deleted": return self.send(200, {"deleted": DELETED})
            if p == "/api/health": return self.send(200, {"ok": True})
            if p == "/_mock/note":
                nid = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).get("id", [None])[0]
                if nid: return self.send(200, {"text": TEXTS.get(nid)})
                return self.send(200, {"text": HISTORY[-1], "version": f"v{len(HISTORY) - 1}"})
            if p == "/api/tree": return self.send(200, tree_json())
            for i, b, t, x in EXTRA_NOTES:
                if p == f"/api/v1/notes/{i}": return self.send(200, extra_json(i, b))
            for i, b in CREATED:
                if p == f"/api/v1/notes/{i}": return self.send(200, extra_json(i, b))
            if p == f"/api/v1/notes/{NOTE_ID}": return self.send(200, note_json())
            if p == "/api/me": return self.send(200, {"id": "u1", "username": "demo", "display_name": "demo"})
            if p == "/api/features": return self.send(200, {"version": "mock", "semantic_search": True})
            if p in ("/api/tasks",): return self.send(200, {"tasks": []})
            if p in ("/api/types",): return self.send(200, {"types": []})
            if p in ("/api/views",): return self.send(200, {"views": []})
            if p in ("/api/tags", "/api/trash", "/api/users", "/api/invites") or p.endswith("/backlinks"): return self.send(200, [])
            if p.endswith("/relations"): return self.send(200, {"groups": []})
            return self.send(200, {})

    def do_POST(self):
        p, b = self.path, self.body()
        with LOCK:
            if p == "/api/auth/login": return self.send(200, {"id": "u1", "username": b.get("username", "demo"), "display_name": "demo"}, {"Set-Cookie": "gnotes_session=mock; Path=/"})
            if p == "/api/me/keys": return self.send(200, {"token": "mock-token", "key": {"id": "k1"}})
            if p == "/_mock/remote":
                t = HISTORY[-1]; at = t.find(b["find"]) + len(b["find"])
                HISTORY.append(t[:at] + b["insert"] + t[at:]); return self.send(200, {"version": f"v{len(HISTORY) - 1}"})
            if p == "/_mock/set":
                HISTORY.append(b["text"]); return self.send(200, {"version": f"v{len(HISTORY) - 1}"})
            if p == "/api/v1/notes":
                i = str(uuid.uuid4()); CREATED.append((i, b.get("notebook_id"))); TEXTS[i] = b.get("text", "")
                return self.send(200, extra_json(i, b.get("notebook_id")))
            if p.startswith("/api/notebooks") or p == "/api/v1/notebooks":
                i = str(uuid.uuid4()); MADE_BOOKS.append((i, b.get("parent_id"), b.get("name", "Notebook"))); return self.send(200, {"id": i, "name": b.get("name")})
            if p == "/_mock/status": STATE["status"] = int(b["code"]); return self.send(200, STATE)
            if p == "/_mock/delay": STATE["delay_ms"] = int(b["ms"]); return self.send(200, STATE)
            if p == "/api/types/starter": return self.send(200, {"types": []})
            return self.send(200, {})

    def do_DELETE(self):
        # Trashing a note (DELETE /api/v1/notes/<id>) or deleting it for good (DELETE /api/trash/note/<id>): either way it leaves the lists.
        m = self.path.split("?")[0].rsplit("/", 1)[-1]
        with LOCK:
            CREATED[:] = [(i, b) for i, b in CREATED if i != m]
            DELETED.append(m)
        return self.send(200, {})

    def do_PATCH(self):
        b = self.body()
        delay = STATE["delay_ms"]
        if delay: time.sleep(delay / 1000)
        with LOCK:
            if self.path.split("?")[0] == f"/api/v1/notes/{NOTE_ID}":
                if STATE["status"]: return self.send(STATE["status"], {"message": "mock refusal"})
                if "text" in b:
                    k = int(b.get("version", f"v{len(HISTORY) - 1}")[1:])
                    if k >= len(HISTORY): return self.send(400, {"message": "That version isn't one this note has had"})   # e.g. after a mock restart
                    base = HISTORY[k]
                    merged = merge(base, b["text"], HISTORY[-1])
                    if merged != HISTORY[-1]: HISTORY.append(merged)
                return self.send(200, note_json())
            m = self.path.split("?")[0].rsplit("/", 1)[-1]
            if m in TEXTS:
                if "text" in b: TEXTS[m] = b["text"]
                return self.send(200, extra_json(m, next((bb for i, bb, _, _ in EXTRA_NOTES if i == m), next((bb for i, bb in CREATED if i == m), None))))
            return self.send(200, {})


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18491
    ThreadingHTTPServer(("127.0.0.1", port), H).serve_forever()
