# Gnotes

Self-hosted Markdown notes with live shared editing. Write on your phone or desktop, share a note or a whole notebook with other people on your server, and watch each other type. Works offline, installs as an app, and keeps a plain Markdown copy of every note.

![A shared note open on desktop, with someone else typing in it](docs/screenshots/desktop.png)

## Features

- **Live shared editing** — write on your phone or desktop, share a note or a whole notebook, and watch each other type. Edits merge automatically, even offline.
- **Links** — type `[[Title]]` to link to another note, or paste a web address or `[text](url)`; tap either to open. Each note lists the notes that link to it.
- **Tags, pins and Today** — write `#word` to tag a note and browse by tag, pin notes to the top, and open a note for the day in one tap.
- **History** — see who changed a note and when, view any earlier version, and restore it.
- **Ask your notes** — a chat that finds notes by word or meaning and answers from them, with links to the sources.
- **AI in the note** — summarize it, tidy up its structure, or rewrite it as you ask.
- **Voice memos & photos** — record a memo and watch it transcribe live; attach a photo and pull out its text.
- **Works offline, installs as an app** — an installable app that keeps editing with no connection.
- **Plain Markdown** — every note keeps a plain `.md` copy; import from Obsidian, Bear, Evernote or a folder, and export any notebook as a zip.
- **Agent API** — let a script or agent read and write your notes with an API key.
- **GNOME app** — a native GTK client for Linux desktops, with the same live editing and offline copies.

The AI features (Ask, summaries, tidy, transcription, photo text) are optional — an admin turns them on in **Settings › AI Services** with any OpenAI-compatible endpoint, local or hosted.

## Run your own

You need Docker and a domain (or Tailscale) for HTTPS.

**1. Start it.**

```sh
docker run -d --name gnotes --restart unless-stopped \
  -p 127.0.0.1:8080:8080 -v gnotes-data:/data \
  -e GNOTES_PUBLIC_URL=https://notes.example.com \
  ghcr.io/justinmdickey/gnotes:latest
```

Or with Compose: `docker compose up -d` using [`docker-compose.yml`](docker-compose.yml).

**2. Make yourself an admin.** Do this before the server is reachable from the internet.

```sh
docker exec -it gnotes gnotes-server create-user alice --admin
```

**3. Put it behind HTTPS.** Phones need HTTPS to install the app, work offline and record voice memos. With [Caddy](https://caddyserver.com) on the same host:

```caddyfile
notes.example.com {
	reverse_proxy localhost:8080
}
```

**4. Invite people.** There's no open sign-up. Go to **Account › People › Invite Someone New** and send them the link.

Tailscale instead of a public domain, settings, optional AI features, backups and upgrades: [docs/SELF-HOSTING.md](docs/SELF-HOSTING.md).

## The GNOME app

On Arch Linux, install the native client from the AUR with `yay -S gnotes-gtk`. On another Linux desktop with GTK 4 and libadwaita, build and install it with `gtk/install.sh` (it goes in `~/.local`). Then open **Gnotes** from your apps. **Start Writing** keeps your notes on that computer, with nothing to set up; **Move to a Server** takes them to your own server whenever you want them on other devices or to share them. Signed in to a server, it does what the web app does on a desktop, edits live alongside it, and keeps working offline.

## The Android app

A native Android client (`android/`, Kotlin and Jetpack Compose, Android 10 or newer). Download `gnotes-X.Y.Z.apk` from the newest `android-v*` release on [the releases page](https://git.erisdor.com/justin/gnotes/releases), allow installing from your browser or file manager once, and open it. Sign in with your server's address, username and password; the app then makes its own API key (**Account › API Keys** lists it, and you can revoke it there). You can browse notebooks, open, edit and create notes and notebooks, and move notes to the trash. Edits are saved a moment after you stop typing and merged with edits made elsewhere. Live cursors, offline editing, search, tasks and sharing are not in the app yet.

It updates itself: the round account button at the top right has **Check for updates** looks for a newer release, checks its sha256 and installs it. If the server hosting the releases only lets signed-in users read, it asks once for a read-only token. Build, test and release steps: [`android/README.md`](android/README.md).

To let an agent or script read and write your notes, make an API key in **Account › API Keys**: [docs/API.md](docs/API.md).

## Development

How to run it locally, check changes and the project rules: [`AGENTS.md`](AGENTS.md). How it's built and why: [`docs/DESIGN.md`](docs/DESIGN.md).

There's no end-to-end encryption, so whoever runs the server can read its notes.

## License

MIT. See [`LICENSE`](LICENSE).
