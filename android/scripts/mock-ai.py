#!/usr/bin/env python3
"""A fake OpenAI-compatible service for checking the AI screens against the demo server. Never a real model.

  python3 scripts/mock-ai.py [port]      (default 18481; run it on the build host beside the demo server)

Then, as the demo admin, point the server's summary, vision and whisper services at http://127.0.0.1:<port> (any model name,
no key). It answers /chat/completions and /audio/transcriptions with canned text shaped like what the server's prompts ask for.
"""
import json, re, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def reply(content):
    if isinstance(content, list):  # text plus an image: the photo reader
        return "MOCK PHOTO TEXT: Sample line one\nSample line two"
    if content.startswith("Summarize the note below"):
        return "## Summary\n\n- A mock summary of the note.\n- It has a couple of points."
    if content.startswith("Improve the structure"):
        note = content.split("The note:\n\n", 1)[-1]
        return note if note.lstrip().startswith("#") else "# Tidied\n\n" + note
    if content.startswith("Change the Markdown note"):
        note = content.split("The note:\n\n", 1)[-1]
        return note.rstrip("\n") + "\n\n- [ ] Added by the mock edit\n"
    if content.startswith("Write Markdown for the note"):
        return "Mock paragraph written at the cursor."
    if content.startswith("Rewrite the user's last message"):
        return "pantry"
    return "NO_ANSWER"


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send_json(self, obj, code=200):
        data = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self.send_json({"data": [{"id": "mock"}]})

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        if self.path.endswith("/audio/transcriptions"):
            return self.send_json({"text": "This is a mock voice memo transcript."})
        if self.path.endswith("/embeddings"):
            inp = json.loads(body).get("input", [])
            inp = [inp] if isinstance(inp, str) else inp
            def vec(t):  # a crude bag-of-letters vector: similar words give similar directions
                v = [0.0] * 26
                for c in str(t).lower():
                    if "a" <= c <= "z":
                        v[ord(c) - 97] += 1
                n = sum(x * x for x in v) ** 0.5 or 1
                return [x / n for x in v]
            return self.send_json({"data": [{"index": i, "embedding": vec(t)} for i, t in enumerate(inp)]})
        if self.path.endswith("/chat/completions"):
            req = json.loads(body)
            msgs = req.get("messages", [])
            last = msgs[-1]["content"] if msgs else ""
            if req.get("tools"):  # Scribe: search first (or add when asked), then answer from the result
                user = next((m["content"] for m in reversed(msgs) if m["role"] == "user"), "")
                tools_seen = [m for m in msgs if m["role"] == "tool"]
                adding = user.lower().startswith("add ")
                call = None
                if not tools_seen:
                    call = ("search_notes", {"query": "Groceries" if adding else "pantry"})
                elif adding and len(tools_seen) == 1:
                    found = re.search(r'"id":\s*"([0-9a-f-]{36})"[^}]*"title":\s*"Groceries"', tools_seen[0]["content"])
                    if found:
                        call = ("append_to_note", {"note": found.group(1), "text": "- [ ] Milk (mock)"})
                if call:
                    msg = {"role": "assistant", "content": None, "tool_calls": [{"id": "c%d" % len(tools_seen), "type": "function", "function": {"name": call[0], "arguments": json.dumps(call[1])}}]}
                else:
                    msg = {"role": "assistant", "content": "Done. Your pantry note lists rice, olive oil and salt. [1]"}
                return self.send_json({"choices": [{"message": msg}]})
            if msgs and msgs[0].get("role") == "system" and "numbered notes" in str(msgs[0]["content"]):
                text = "Your pantry note lists rice, olive oil and salt. [1]"
            else:
                text = reply(last)
            return self.send_json({"choices": [{"message": {"role": "assistant", "content": text}}]})
        self.send_json({"error": "not found"}, 404)


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18481
    ThreadingHTTPServer(("127.0.0.1", port), H).serve_forever()
