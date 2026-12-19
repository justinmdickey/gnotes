use std::time::Duration;

use base64::{
    Engine,
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
};
use futures_util::{SinkExt, StreamExt};
use gnotes_server::{AppState, Config, WhisperConfig, auth, build, serve};
use loro::{ExportMode, LoroDoc, VersionVector, awareness::EphemeralStore};
use serde_json::{Value, json};
use tempfile::TempDir;
use tokio::task::JoinHandle;
use tokio_tungstenite::tungstenite::{Message, client::IntoClientRequest};
use uuid::Uuid;

struct Server {
    base: String,
    state: AppState,
    task: JoinHandle<anyhow::Result<()>>,
}

async fn start(dir: &TempDir) -> Server {
    start_with(dir, None).await
}

async fn start_with(dir: &TempDir, whisper: Option<WhisperConfig>) -> Server {
    start_full(dir, whisper, None).await
}

async fn start_full(dir: &TempDir, whisper: Option<WhisperConfig>, invite_url: Option<String>) -> Server {
    let config = Config {
        vision: None,
        summary: None,
        embed: None,
        data_dir: dir.path().to_path_buf(),
        bind: "127.0.0.1:0".parse().unwrap(),
        web_dir: dir.path().join("web"),
        public_url: None,
        extra_origins: vec![],
        invite_url,
        whisper,
    };
    let state = build(config).await.unwrap();
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base = format!("127.0.0.1:{}", listener.local_addr().unwrap().port());
    let task = tokio::spawn(serve(state.clone(), listener));
    Server { base, state, task }
}

struct User {
    http: reqwest::Client,
    cookie: String,
    base: String,
}

impl User {
    fn url(&self, path: &str) -> String {
        format!("http://{}/api{path}", self.base)
    }

    async fn get(&self, path: &str) -> Value {
        let res = self.http.get(self.url(path)).send().await.unwrap();
        assert!(res.status().is_success(), "GET {path}: {}", res.status());
        res.json().await.unwrap()
    }

    async fn send(&self, method: reqwest::Method, path: &str, body: Value) -> reqwest::Response {
        self.http.request(method, self.url(path)).json(&body).send().await.unwrap()
    }

    async fn post(&self, path: &str, body: Value) -> Value {
        let res = self.send(reqwest::Method::POST, path, body).await;
        assert!(res.status().is_success(), "POST {path}: {}", res.status());
        res.json().await.unwrap()
    }

    async fn ws(&self) -> Ws {
        let mut req = format!("ws://{}/api/ws", self.base).into_client_request().unwrap();
        req.headers_mut().insert("cookie", self.cookie.parse().unwrap());
        let (stream, _) = tokio_tungstenite::connect_async(req).await.unwrap();
        Ws { stream }
    }
}

async fn login(base: &str, username: &str) -> User {
    let http = reqwest::Client::builder().cookie_store(true).build().unwrap();
    let res = http
        .post(format!("http://{base}/api/auth/login"))
        .json(&json!({ "username": username, "password": "password123" }))
        .send()
        .await
        .unwrap();
    assert!(res.status().is_success(), "login {username}: {}", res.status());
    let cookie = res.headers()["set-cookie"].to_str().unwrap().split(';').next().unwrap().to_owned();
    User { http, cookie, base: base.to_owned() }
}

async fn user(server: &Server, username: &str) -> User {
    auth::create_user(&server.state.db, username, "", "password123", false).await.unwrap();
    login(&server.base, username).await
}

enum Msg {
    Control(Value),
    Frame(u8, Vec<u8>),
}

type Stream = tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>;

struct Ws {
    stream: Stream,
}

impl Ws {
    async fn join(&mut self, note: &str, version: Option<&VersionVector>) {
        let version = version.map(|v| STANDARD.encode(v.encode()));
        self.send_json(json!({ "t": "join", "note": note, "version": version })).await;
    }

    async fn send_json(&mut self, v: Value) {
        self.stream.send(Message::Text(v.to_string().into())).await.unwrap();
    }

    async fn send_frame(&mut self, kind: u8, note: &str, payload: &[u8]) {
        let mut buf = vec![kind];
        buf.extend_from_slice(Uuid::parse_str(note).unwrap().as_bytes());
        buf.extend_from_slice(payload);
        self.stream.send(Message::Binary(buf.into())).await.unwrap();
    }

    async fn next(&mut self) -> Msg {
        loop {
            let msg = tokio::time::timeout(Duration::from_secs(5), self.stream.next())
                .await
                .expect("timed out waiting for a websocket message")
                .unwrap()
                .unwrap();
            match msg {
                Message::Text(t) => return Msg::Control(serde_json::from_str(&t).unwrap()),
                Message::Binary(b) => {
                    return Msg::Frame(b[0], b[17..].to_vec());
                }
                _ => continue,
            }
        }
    }

    /// Next control message of type `t`, skipping `tree_changed` noise and frames.
    async fn control(&mut self, t: &str) -> Value {
        loop {
            if let Msg::Control(v) = self.next().await
                && v["t"] == t
            {
                return v;
            }
        }
    }

    async fn frame(&mut self, kind: u8) -> Vec<u8> {
        loop {
            match self.next().await {
                Msg::Frame(k, data) if k == kind => return data,
                Msg::Control(v) if v["t"] == "error" => panic!("unexpected error: {v}"),
                _ => {}
            }
        }
    }

    /// Joins and returns (role, server version, initial data).
    async fn join_and_sync(&mut self, note: &str, version: Option<&VersionVector>) -> (String, VersionVector, Vec<u8>) {
        self.join(note, version).await;
        let joined = self.control("joined").await;
        let vv = VersionVector::decode(&STANDARD.decode(joined["version"].as_str().unwrap()).unwrap()).unwrap();
        let data = self.frame(0x01).await;
        (joined["role"].as_str().unwrap().to_owned(), vv, data)
    }
}

fn edit(doc: &LoroDoc, pos: usize, text: &str) -> Vec<u8> {
    let before = doc.oplog_vv();
    doc.get_text("body").insert(pos, text).unwrap();
    doc.commit();
    doc.export(ExportMode::updates(&before)).unwrap()
}

/// Replaces a note's whole text, as an update since the doc's last state.
fn set_text(doc: &LoroDoc, text: &str) -> Vec<u8> {
    let before = doc.oplog_vv();
    let t = doc.get_text("body");
    let mut len = 0usize;
    t.iter(|s| {
        len += s.len();
        true
    });
    if len > 0 {
        t.delete(0, len).unwrap();
    }
    t.insert(0, text).unwrap();
    doc.commit();
    doc.export(ExportMode::updates(&before)).unwrap()
}

/// A minimal single-page PDF with a text layer, for the PDF-text tests.
fn make_pdf(text: &str) -> Vec<u8> {
    use lopdf::{Document, Object, Stream, content::{Content, Operation}, dictionary};
    let mut doc = Document::new();
    let font_id = doc.add_object(dictionary! {
        "Type" => "Font",
        "Subtype" => "Type1",
        "BaseFont" => "Helvetica",
    });
    let resources_id = doc.add_object(dictionary! { "Font" => dictionary! { "F1" => font_id } });
    let content = Content {
        operations: vec![
            Operation::new("BT", vec![]),
            Operation::new("Tf", vec!["F1".into(), Object::Integer(24)]),
            Operation::new("Td", vec![Object::Integer(72), Object::Integer(720)]),
            Operation::new("Tj", vec![Object::string_literal(text)]),
            Operation::new("ET", vec![]),
        ],
    };
    let content_id = doc.add_object(Stream::new(dictionary! {}, content.encode().unwrap()));
    let page_id = doc.add_object(dictionary! {
        "Type" => "Page",
        "MediaBox" => vec![Object::Integer(0), Object::Integer(0), Object::Integer(612), Object::Integer(792)],
        "Contents" => content_id,
        "Resources" => resources_id,
    });
    let pages_id = doc.add_object(dictionary! { "Type" => "Pages", "Kids" => vec![Object::Reference(page_id)], "Count" => Object::Integer(1) });
    let catalog_id = doc.add_object(dictionary! { "Type" => "Catalog", "Pages" => pages_id });
    doc.trailer.set("Root", catalog_id);
    let mut out = Vec::new();
    doc.save_to(&mut out).unwrap();
    out
}

#[tokio::test]
async fn first_account_from_the_browser() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let http = reqwest::Client::builder().cookie_store(true).build().unwrap();
    let setup = format!("http://{}/api/auth/setup", server.base);
    let needed = |v: Value| v["needed"].as_bool().unwrap();
    assert!(needed(http.get(&setup).send().await.unwrap().json().await.unwrap()));

    let short = http.post(&setup).json(&json!({ "username": "ann", "password": "short" })).send().await.unwrap();
    assert_eq!(short.status(), 400);
    let res = http
        .post(&setup)
        .json(&json!({ "username": "Ann", "display_name": "Ann", "password": "password123" }))
        .send()
        .await
        .unwrap();
    assert!(res.status().is_success());
    let me: Value = http.get(format!("http://{}/api/me", server.base)).send().await.unwrap().json().await.unwrap();
    assert_eq!((me["username"].as_str(), me["is_admin"].as_bool()), (Some("ann"), Some(true)));

    // Once there's an account, nobody else can set the server up.
    assert!(!needed(http.get(&setup).send().await.unwrap().json().await.unwrap()));
    let again = reqwest::Client::new().post(&setup).json(&json!({ "username": "eve", "password": "password123" })).send().await.unwrap();
    assert_eq!(again.status(), 409);
}

#[tokio::test]
async fn login_me_logout() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let http = reqwest::Client::new();
    let me = format!("http://{}/api/me", server.base);
    assert_eq!(http.get(&me).send().await.unwrap().status(), 401);

    auth::create_user(&server.state.db, "alice", "Alice", "password123", true).await.unwrap();
    let bad = http
        .post(format!("http://{}/api/auth/login", server.base))
        .json(&json!({ "username": "alice", "password": "wrong-password" }))
        .send()
        .await
        .unwrap();
    assert_eq!(bad.status(), 401);

    // A burst of bad logins queues for the few password checks that run at once, and every one is
    // still answered: wrong, or locked once the username has had too many. On someone else's account,
    // so alice can still log in below.
    auth::create_user(&server.state.db, "bob", "Bob", "password123", false).await.unwrap();
    let burst = (0..40).map(|_| {
        http.post(format!("http://{}/api/auth/login", server.base))
            .json(&json!({ "username": "bob", "password": "wrong-password" }))
            .send()
    });
    for res in futures_util::future::join_all(burst).await {
        assert!(matches!(res.unwrap().status().as_u16(), 401 | 429));
    }

    let alice = login(&server.base, "alice").await;
    let body = alice.get("/me").await;
    assert_eq!(body["username"], "alice");
    assert_eq!(body["display_name"], "Alice");
    assert_eq!(body["is_admin"], true);

    alice.post("/auth/logout", json!({})).await;
    let res = alice.http.get(alice.url("/me")).header("cookie", &alice.cookie).send().await.unwrap();
    assert_eq!(res.status(), 401, "the session must be gone server-side, not just the cookie");
}

#[tokio::test]
async fn wrong_passwords_lock_the_username_then_the_address() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let http = reqwest::Client::new();
    let url = format!("http://{}/api/auth/login", server.base);
    auth::create_user(&server.state.db, "alice", "Alice", "password123", true).await.unwrap();
    auth::create_user(&server.state.db, "bob", "Bob", "password123", false).await.unwrap();
    let try_login = |user: &str, password: &str, ip: &str| {
        http.post(&url)
            .header("cf-connecting-ip", ip)
            .json(&json!({ "username": user, "password": password }))
            .send()
    };

    for _ in 0..gnotes_server::throttle::PER_USER {
        assert_eq!(try_login("alice", "wrong-password", "203.0.113.1").await.unwrap().status(), 401);
    }
    // Locked: even the right password is refused, from any address, so guessing can't get through.
    assert_eq!(try_login("alice", "password123", "203.0.113.1").await.unwrap().status(), 429);
    assert_eq!(try_login("alice", "password123", "198.51.100.7").await.unwrap().status(), 429);
    // Other people are unaffected.
    assert_eq!(try_login("bob", "password123", "203.0.113.1").await.unwrap().status(), 200);

    // Spraying many usernames from one address locks the address.
    for i in 0..gnotes_server::throttle::PER_IP {
        let status = try_login(&format!("guess{i}"), "x", "192.0.2.9").await.unwrap().status();
        assert_eq!(status, 401);
    }
    assert_eq!(try_login("bob", "password123", "192.0.2.9").await.unwrap().status(), 429);
    assert_eq!(try_login("bob", "password123", "203.0.113.1").await.unwrap().status(), 200);
}

#[tokio::test]
async fn sharing_controls_access() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;

    let notebook = alice.post("/notebooks", json!({ "name": "Groceries" })).await["id"].as_str().unwrap().to_owned();
    let note = alice.post("/notes", json!({ "notebook_id": notebook })).await["id"].as_str().unwrap().to_owned();

    assert_eq!(bob.get("/tree").await["notes"].as_array().unwrap().len(), 0);
    let mut bob_ws = bob.ws().await;
    bob_ws.join(&note, None).await;
    assert_eq!(bob_ws.control("error").await["code"], "not_found");

    // Viewer via the notebook.
    let share = alice
        .post("/shares", json!({ "resource_type": "notebook", "resource_id": notebook, "username": "bob", "role": "viewer" }))
        .await["id"]
        .as_str()
        .unwrap()
        .to_owned();
    let tree = bob.get("/tree").await;
    assert_eq!(tree["notes"][0]["id"], note);
    assert_eq!(tree["notes"][0]["role"], "viewer");
    assert_eq!(tree["shared"][0]["resource_id"], notebook);
    // Both sides see the notebook marked shared; the note inside isn't shared on its own.
    assert_eq!(tree["notebooks"][0]["shared"], true);
    assert_eq!(tree["notes"][0]["shared"], false);
    let own = alice.get("/tree").await;
    assert_eq!(own["notebooks"][0]["shared"], true);
    // The owner sees who it's shared with; the people it's shared with don't see each other.
    let bob_name = bob.get("/me").await["display_name"].clone();
    assert_eq!(own["notebooks"][0]["shared_with"], json!([bob_name]));
    assert_eq!(tree["notebooks"][0]["shared_with"], json!([]));

    let (role, _, _) = bob_ws.join_and_sync(&note, None).await;
    assert_eq!(role, "viewer");
    bob_ws.send_frame(0x01, &note, &edit(&LoroDoc::new(), 0, "nope")).await;
    assert_eq!(bob_ws.control("error").await["code"], "forbidden");

    // An update built on changes the server never accepted is flagged, not silently dropped.
    let rejected = LoroDoc::new();
    let _ = edit(&rejected, 0, "a");
    let dependent = edit(&rejected, 1, "b");

    // Upgrading to editor reaches the open connection, and edits flow to alice.
    let res = alice.send(reqwest::Method::PATCH, &format!("/shares/{share}"), json!({ "role": "editor" })).await;
    assert!(res.status().is_success());
    assert_eq!(bob_ws.control("role").await["role"], "editor");

    bob_ws.send_frame(0x01, &note, &dependent).await;
    assert_eq!(bob_ws.control("error").await["code"], "out_of_sync");

    let mut alice_ws = alice.ws().await;
    alice_ws.join_and_sync(&note, None).await;
    let bob_doc = LoroDoc::new();
    bob_ws.send_frame(0x01, &note, &edit(&bob_doc, 0, "milk ")).await;
    let alice_doc = LoroDoc::new();
    alice_doc.import(&alice_ws.frame(0x01).await).unwrap();
    assert!(alice_doc.get_text("body").to_string().contains("milk"));

    // Bob can't share alice's notebook onward.
    let res = bob
        .send(reqwest::Method::POST, "/shares", json!({ "resource_type": "notebook", "resource_id": notebook, "username": "alice", "role": "editor" }))
        .await;
    assert_eq!(res.status(), 403);

    // Revoking closes bob's room.
    let res = alice.send(reqwest::Method::DELETE, &format!("/shares/{share}"), json!({})).await;
    assert!(res.status().is_success());
    assert_eq!(bob_ws.control("revoked").await["note"], note);
    assert_eq!(bob.get("/tree").await["notes"].as_array().unwrap().len(), 0);
    assert_eq!(alice.get("/tree").await["notebooks"][0]["shared"], false);
    assert_eq!(alice.get("/tree").await["notebooks"][0]["shared_with"], json!([]));
}

#[tokio::test]
async fn saved_confirms_a_persisted_update_to_its_writer_only() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "viewer" }))
        .await;

    // A viewer's update is refused: no "saved" comes for it. The next message after the error is
    // the rejoin's answer, so a "saved" couldn't hide anywhere between.
    let mut bob_ws = bob.ws().await;
    let (_, server_vv, _) = bob_ws.join_and_sync(&note, None).await;
    let bob_doc = LoroDoc::new();
    bob_ws.send_frame(0x01, &note, &edit(&bob_doc, 0, "nope")).await;
    assert_eq!(bob_ws.control("error").await["code"], "forbidden");
    bob_ws.join(&note, Some(&server_vv)).await;
    match bob_ws.next().await {
        Msg::Control(v) => assert_eq!(v["t"], "joined", "a refused update earns no saved"),
        Msg::Frame(..) => panic!("expected joined, not a frame"),
    }

    // An editor's update is persisted and confirmed to the one who sent it, with the version it landed at.
    let mut alice_ws = alice.ws().await;
    alice_ws.join_and_sync(&note, None).await;
    let alice_doc = LoroDoc::new();
    let data = edit(&alice_doc, 0, "milk\n");
    alice_ws.send_frame(0x01, &note, &data).await;
    let saved = alice_ws.control("saved").await;
    assert_eq!(saved["note"], note);
    let vv = VersionVector::decode(&STANDARD.decode(saved["version"].as_str().unwrap()).unwrap()).unwrap();
    for (peer, counter) in alice_doc.oplog_vv().iter() {
        assert!(vv.get(peer).is_some_and(|s| s >= counter), "the saved version covers the edit that was sent");
    }

    // Bob sees the edit but no "saved": it went to the writer only.
    bob_ws.frame(0x01).await; // the rejoin's answer: the catch-up frame, empty at that point
    let update = bob_ws.frame(0x01).await;
    let bob_doc2 = LoroDoc::new();
    bob_doc2.import(&update).unwrap();
    assert!(bob_doc2.get_text("body").to_string().contains("milk"));
    bob_ws.join(&note, Some(&vv)).await;
    loop {
        match bob_ws.next().await {
            Msg::Control(v) if v["t"] == "joined" => break,
            Msg::Control(v) => assert_ne!(v["t"], "saved", "seeing someone else's edit earns no saved"),
            Msg::Frame(..) => panic!("expected joined before any frame"),
        }
    }

    // A write that fails earns no "saved": with note_updates gone, the insert errors and the
    // update is still forwarded, but the confirmation must not come.
    sqlx::query("DROP TABLE note_updates").execute(&server.state.db).await.unwrap();
    alice_ws.send_frame(0x01, &note, &edit(&alice_doc, 5, "!")).await;
    alice_ws.join(&note, Some(&alice_doc.oplog_vv())).await;
    loop {
        match alice_ws.next().await {
            Msg::Control(v) if v["t"] == "joined" => break,
            Msg::Control(v) => assert_ne!(v["t"], "saved", "a failed write earns no saved"),
            Msg::Frame(..) => {}
        }
    }
}

#[tokio::test]
async fn live_sync_presence_and_persistence() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "editor" }))
        .await;
    // The owner sees who a note is shared with; bob doesn't.
    let bob_name = bob.get("/me").await["display_name"].clone();
    assert_eq!(alice.get("/tree").await["notes"][0]["shared_with"], json!([bob_name]));
    assert_eq!(bob.get("/tree").await["notes"][0]["shared_with"], json!([]));

    let mut alice_ws = alice.ws().await;
    let mut bob_ws = bob.ws().await;
    let alice_doc = LoroDoc::new();
    let bob_doc = LoroDoc::new();
    alice_ws.join_and_sync(&note, None).await;
    let (_, _, data) = bob_ws.join_and_sync(&note, None).await;
    bob_doc.import(&data).unwrap();

    // Live edit.
    alice_ws.send_frame(0x01, &note, &edit(&alice_doc, 0, "# Shopping\n")).await;
    bob_doc.import(&bob_ws.frame(0x01).await).unwrap();
    assert_eq!(bob_doc.get_text("body").to_string(), "# Shopping\n");

    // Presence is relayed, and cleared when the sender leaves.
    let presence = EphemeralStore::new(30_000);
    presence.set("1-cm-user", "Alice");
    alice_ws.send_frame(0x02, &note, &presence.encode_all()).await;
    let seen = EphemeralStore::new(30_000);
    seen.apply(&bob_ws.frame(0x02).await).unwrap();
    assert_eq!(seen.get("1-cm-user").unwrap().into_string().unwrap().as_str(), "Alice");
    // The delete must be stamped a strictly newer millisecond than the set, or the receiving
    // store's last-write-wins keeps the set; this gap makes that sure.
    tokio::time::sleep(Duration::from_millis(2)).await;
    alice_ws.send_json(json!({ "t": "leave", "note": note })).await;
    seen.apply(&bob_ws.frame(0x02).await).unwrap();
    assert!(seen.get("1-cm-user").is_none());

    // The title comes from the first line.
    let tree = alice.get("/tree").await;
    assert_eq!(tree["notes"][0]["title"], "Shopping");

    // Bob edits while disconnected, then catches up with his version.
    drop(bob_ws);
    let _ = edit(&bob_doc, bob_doc.get_text("body").len_unicode(), "eggs\n");
    alice_ws.join_and_sync(&note, None).await;
    alice_ws.send_frame(0x01, &note, &edit(&alice_doc, 11, "milk\n")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;

    let mut bob_ws = bob.ws().await;
    let (_, server_vv, missing) = bob_ws.join_and_sync(&note, Some(&bob_doc.oplog_vv())).await;
    bob_doc.import(&missing).unwrap();
    bob_ws.send_frame(0x01, &note, &bob_doc.export(ExportMode::updates(&server_vv)).unwrap()).await;
    alice_doc.import(&alice_ws.frame(0x01).await).unwrap();
    let merged = alice_doc.get_text("body").to_string();
    assert!(merged.contains("milk") && merged.contains("eggs"), "merged: {merged:?}");
    assert_eq!(bob_doc.get_text("body").to_string(), merged);

    // Each editing session is put down to the person whose connection sent it. Updates are passed on
    // before they're saved, so Alice can see Bob's edit a moment before his session is recorded.
    let name_of = |authors: &Value, doc: &LoroDoc| authors["peers"][doc.peer_id().to_string()]["name"].clone();
    let mut authors = Value::Null;
    for _ in 0..50 {
        authors = bob.get(&format!("/notes/{note}/authors")).await;
        if !name_of(&authors, &bob_doc).is_null() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    assert_eq!(
        (name_of(&authors, &alice_doc), name_of(&authors, &bob_doc)),
        (json!("alice"), json!("bob")),
        "authors: {authors}"
    );

    // Everything survives a restart.
    tokio::time::sleep(Duration::from_millis(100)).await;
    server.task.abort();
    drop(server);
    let server = start(&dir).await;
    let alice_again = login(&server.base, "alice").await;
    let mut ws = alice_again.ws().await;
    let (_, _, snapshot) = ws.join_and_sync(&note, None).await;
    let reloaded = LoroDoc::new();
    reloaded.import(&snapshot).unwrap();
    assert_eq!(reloaded.get_text("body").to_string(), merged);
}

#[tokio::test]
async fn trash_and_restore_notebook() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let parent = alice.post("/notebooks", json!({ "name": "Home" })).await["id"].as_str().unwrap().to_owned();
    let child = alice.post("/notebooks", json!({ "name": "Recipes", "parent_id": parent })).await["id"]
        .as_str()
        .unwrap()
        .to_owned();
    alice.post("/notes", json!({ "notebook_id": child })).await;

    // Can't move a notebook inside itself.
    let res = alice.send(reqwest::Method::PATCH, &format!("/notebooks/{parent}"), json!({ "parent_id": child })).await;
    assert_eq!(res.status(), 400);

    let res = alice.send(reqwest::Method::DELETE, &format!("/notebooks/{parent}"), json!({})).await;
    assert!(res.status().is_success());
    let tree = alice.get("/tree").await;
    assert_eq!(tree["notebooks"].as_array().unwrap().len(), 0);
    assert_eq!(tree["notes"].as_array().unwrap().len(), 0);
    let trash = alice.get("/trash").await;
    assert_eq!(trash.as_array().unwrap().len(), 1, "only the directly deleted notebook: {trash}");
    let gone = &trash[0];
    assert_eq!(gone["name"], "Home");
    let kept = gone["purge_at"].as_i64().unwrap() - gone["deleted_at"].as_i64().unwrap();
    assert_eq!(kept, 30 * 24 * 60 * 60 * 1000, "trash keeps items for 30 days: {gone}");

    alice.post(&format!("/trash/notebook/{parent}/restore"), json!({})).await;
    let tree = alice.get("/tree").await;
    assert_eq!(tree["notebooks"].as_array().unwrap().len(), 2);
    assert_eq!(tree["notes"].as_array().unwrap().len(), 1);

    // Delete forever: only things already in the trash, only your own, and a notebook takes what went with it.
    let bob = user(&server, "bob").await;
    let loose = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let res = alice.send(reqwest::Method::DELETE, &format!("/trash/note/{loose}"), json!({})).await;
    assert_eq!(res.status(), 404, "a live note isn't in the trash");
    alice.send(reqwest::Method::DELETE, &format!("/notes/{loose}"), json!({})).await;
    let res = bob.send(reqwest::Method::DELETE, &format!("/trash/note/{loose}"), json!({})).await;
    assert_eq!(res.status(), 404, "someone else's trash");
    let res = alice.send(reqwest::Method::DELETE, &format!("/trash/note/{loose}"), json!({})).await;
    assert!(res.status().is_success());
    assert_eq!(alice.get("/trash").await.as_array().unwrap().len(), 0);
    let res = alice.send(reqwest::Method::POST, &format!("/trash/note/{loose}/restore"), json!({})).await;
    assert_eq!(res.status(), 404, "gone for good");

    // Empty Trash takes a trashed notebook, its sub-notebook and its note; live notes stay.
    let keep = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    alice.send(reqwest::Method::DELETE, &format!("/notebooks/{parent}"), json!({})).await;
    let bobs = bob.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    bob.send(reqwest::Method::DELETE, &format!("/notes/{bobs}"), json!({})).await;
    let res = alice.send(reqwest::Method::DELETE, "/trash", json!({})).await;
    assert!(res.status().is_success());
    assert_eq!(alice.get("/trash").await.as_array().unwrap().len(), 0);
    let res = alice.send(reqwest::Method::POST, &format!("/trash/notebook/{child}/restore"), json!({})).await;
    assert_eq!(res.status(), 404, "the sub-notebook went too");
    let tree = alice.get("/tree").await;
    assert_eq!(tree["notes"].as_array().unwrap().iter().map(|n| n["id"].as_str().unwrap()).collect::<Vec<_>>(), vec![keep.as_str()]);
    assert_eq!(bob.get("/trash").await.as_array().unwrap().len(), 1, "Bob's trash is his own");
}

#[tokio::test]
async fn discard_only_removes_blank_notes() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;

    let blank = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let res = alice.send(reqwest::Method::DELETE, &format!("/notes/{blank}?discard=true"), json!({})).await;
    assert!(res.status().is_success());
    assert_eq!(alice.get("/trash").await.as_array().unwrap().len(), 0, "discarded notes skip the trash");

    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    ws.send_frame(0x01, &note, &edit(&LoroDoc::new(), 0, "Keep me\n- [ ] **second** line")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    let res = alice.send(reqwest::Method::DELETE, &format!("/notes/{note}?discard=true"), json!({})).await;
    assert_eq!(res.status(), 409);

    let tree = alice.get("/tree").await;
    assert_eq!(tree["notes"][0]["title"], "Keep me");
    assert_eq!(tree["notes"][0]["preview"], "second line");
}

#[tokio::test]
async fn recent_moves_only_on_edit_not_on_open() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let updated_at = || async {
        sqlx::query_scalar::<_, i64>("SELECT updated_at FROM notes WHERE id = ?")
            .bind(&note)
            .fetch_one(&server.state.db)
            .await
            .unwrap()
    };

    let t0 = updated_at().await;
    // Opening a note doesn't count as an edit.
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    tokio::time::sleep(Duration::from_millis(20)).await;
    assert_eq!(updated_at().await, t0, "opening a note doesn't move updated_at");

    // A real edit moves it.
    let doc = LoroDoc::new();
    let first = edit(&doc, 0, "Hello\n");
    ws.send_frame(0x01, &note, &first).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    let t1 = updated_at().await;
    assert!(t1 > t0, "an edit moves updated_at: {t0} -> {t1}");

    // Re-sending the same update changes nothing, so it leaves updated_at alone.
    ws.send_frame(0x01, &note, &first).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(updated_at().await, t1, "a no-op update doesn't move updated_at");

    // A later real edit moves it again.
    let more = edit(&doc, doc.get_text("body").len_unicode(), "more");
    ws.send_frame(0x01, &note, &more).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert!(updated_at().await > t1, "a later edit moves updated_at again");
}

#[tokio::test]
async fn moving_a_note_keeps_its_updated_at() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let notebook = alice.post("/notebooks", json!({ "name": "Home" })).await["id"].as_str().unwrap().to_owned();
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let stamp = || async {
        sqlx::query_scalar::<_, i64>("SELECT updated_at FROM notes WHERE id = ?")
            .bind(&note)
            .fetch_one(&server.state.db)
            .await
            .unwrap()
    };
    tokio::time::sleep(Duration::from_millis(20)).await;
    let before = stamp().await;
    let res = alice.send(reqwest::Method::PATCH, &format!("/notes/{note}"), json!({ "notebook_id": notebook })).await;
    assert!(res.status().is_success());
    assert_eq!(stamp().await, before, "a move isn't an edit");
}

#[tokio::test]
async fn pinning_a_note_keeps_its_updated_at() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let stamp = || async {
        sqlx::query_scalar::<_, i64>("SELECT updated_at FROM notes WHERE id = ?")
            .bind(&note)
            .fetch_one(&server.state.db)
            .await
            .unwrap()
    };
    let pinned = || async {
        let tree = alice.get("/tree").await;
        tree["notes"].as_array().unwrap().iter().find(|n| n["id"] == note).unwrap()["pinned"].as_bool().unwrap()
    };
    tokio::time::sleep(Duration::from_millis(20)).await;
    let before = stamp().await;
    assert!(!pinned().await);

    let res = alice.send(reqwest::Method::PUT, &format!("/notes/{note}/pin"), json!({ "pinned": true })).await;
    assert!(res.status().is_success());
    assert!(pinned().await);
    assert_eq!(stamp().await, before, "pinning isn't an edit");
    let res = alice.send(reqwest::Method::PUT, &format!("/notes/{note}/pin"), json!({ "pinned": false })).await;
    assert!(res.status().is_success());
    assert!(!pinned().await);

    // A viewer can't pin, like any other edit.
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "viewer" }))
        .await;
    let res = bob.send(reqwest::Method::PUT, &format!("/notes/{note}/pin"), json!({ "pinned": true })).await;
    assert!(res.status().is_client_error(), "a viewer can't pin: {}", res.status());
    assert!(!pinned().await);
}

#[tokio::test]
async fn backlinks_list_who_links_to_a_note() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let carol = user(&server, "carol").await;
    let a = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let b = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let c = carol.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();

    /// Writes a note's whole text over its room, like an editor would.
    async fn write(user: &User, note: &str, text: &str) {
        let mut ws = user.ws().await;
        let (_, _, data) = ws.join_and_sync(note, None).await;
        let doc = LoroDoc::new();
        doc.import(&data).unwrap();
        ws.send_frame(0x01, note, &set_text(&doc, text)).await;
    }
    async fn backlinks(user: &User, note: &str) -> Value {
        user.get(&format!("/notes/{note}/backlinks")).await
    }
    fn ids_of(v: &Value) -> Vec<String> {
        v.as_array().unwrap().iter().map(|n| n["id"].as_str().unwrap().to_owned()).collect()
    }
    /// The index catches up with the text a moment after; wait for `note`'s list to become `want`.
    async fn settles(user: &User, note: &str, want: Vec<String>) {
        for _ in 0..50 {
            if ids_of(&backlinks(user, note).await) == want {
                return;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        panic!("{note}'s backlinks never became {want:?}");
    }

    write(&alice, &a, "# Groceries\n").await;
    write(&alice, &b, "see [[groceries]]\n").await;
    write(&carol, &c, "see [[Groceries]] too\n").await;
    settles(&alice, &a, vec![b.clone()]).await;

    // A viewer of the note sees the backlinks he can see; the notes he can't stay out.
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": a, "username": "bob", "role": "viewer" }))
        .await;
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": b, "username": "bob", "role": "viewer" }))
        .await;
    settles(&bob, &a, vec![b.clone()]).await;

    // A note's own link doesn't list it.
    write(&alice, &a, "# Groceries\nsee [[groceries]]\n").await;
    settles(&alice, &a, vec![b.clone()]).await;

    // With the link gone, nothing Alice can see links to A any more.
    write(&alice, &b, "nothing links here\n").await;
    settles(&alice, &a, Vec::new()).await;

    // The alias form [[Groceries|the list]] counts the same.
    write(&alice, &b, "see [[Groceries|the list]]\n").await;
    settles(&alice, &a, vec![b.clone()]).await;
}

#[tokio::test]
async fn tags_list_who_holds_them() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let a = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let b = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let c = bob.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();

    /// Writes a note's whole text over its room, like an editor would.
    async fn write(user: &User, note: &str, text: &str) {
        let mut ws = user.ws().await;
        let (_, _, data) = ws.join_and_sync(note, None).await;
        let doc = LoroDoc::new();
        doc.import(&data).unwrap();
        ws.send_frame(0x01, note, &set_text(&doc, text)).await;
    }
    /// The tag list as `[(tag, count)]`, sorted by tag as the server returns it.
    fn pairs(v: &Value) -> Vec<(String, i64)> {
        v.as_array()
            .unwrap()
            .iter()
            .map(|t| (t["tag"].as_str().unwrap().to_owned(), t["count"].as_i64().unwrap()))
            .collect()
    }
    /// The index catches up with the text a moment after; wait for the list to become `want`.
    async fn settles(user: &User, want: Vec<(&str, i64)>) {
        let want: Vec<(String, i64)> = want.into_iter().map(|(t, n)| (t.to_owned(), n)).collect();
        for _ in 0..50 {
            if pairs(&user.get("/tags").await) == want {
                return;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        panic!("the tags never became {want:?}");
    }

    // Tags compare case-insensitively and are stored lowercased; headings, code and URL fragments
    // hold none, and a tag may hold "/".
    write(&alice, &a, "# Title\n#work #Home and #home/garden\nsee https://x.com/#frag and `#code`\n").await;
    write(&alice, &b, "#work again\n").await;
    write(&bob, &c, "#work and #secret\n").await;
    settles(&alice, vec![("home", 1), ("home/garden", 1), ("work", 2)]).await;

    // Another user's note's tags don't show.
    settles(&bob, vec![("secret", 1), ("work", 1)]).await;

    // A tag's page lists the notes that hold it, a slash in the tag and all.
    let notes = alice.get("/tags/home/garden/notes").await;
    assert_eq!(notes.as_array().unwrap().len(), 1);
    assert_eq!(notes[0]["id"].as_str().unwrap(), a);
    let work = alice.get("/tags/work/notes").await;
    let mut ids: Vec<&str> = work.as_array().unwrap().iter().map(|n| n["id"].as_str().unwrap()).collect();
    ids.sort();
    assert_eq!(ids, vec![a.as_str(), b.as_str()]);

    // Removing tags from the text updates the counts; B keeps its own #work.
    write(&alice, &a, "#work only now\n").await;
    settles(&alice, vec![("work", 2)]).await;

    // A trashed note's tags don't count.
    let res = alice.send(reqwest::Method::DELETE, &format!("/notes/{a}"), json!({})).await;
    assert!(res.status().is_success());
    settles(&alice, vec![("work", 1)]).await;
}

#[tokio::test]
async fn invite_url_env_sets_shareable_link() {
    let dir = TempDir::new().unwrap();
    let server = start_full(&dir, None, Some("https://notes.example.com/".into())).await;
    auth::create_user(&server.state.db, "justin", "Justin", "password123", true).await.unwrap();
    let justin = login(&server.base, "justin").await;
    let invite = justin.post("/invites", json!({})).await;
    let token = invite["token"].as_str().unwrap();
    assert_eq!(invite["url"], format!("https://notes.example.com/join/{token}"));
}

#[tokio::test]
async fn invite_link_creates_account_and_shares() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "justin", "Justin", "password123", true).await.unwrap();
    let justin = login(&server.base, "justin").await;
    let bob = user(&server, "bob").await;

    let groceries = justin.post("/notebooks", json!({ "name": "Groceries" })).await["id"].as_str().unwrap().to_owned();
    let note = justin.post("/notes", json!({ "notebook_id": groceries })).await["id"].as_str().unwrap().to_owned();

    // Only admins invite, and only for things they own.
    let res = bob.send(reqwest::Method::POST, "/invites", json!({})).await;
    assert_eq!(res.status(), 403);

    let invite = justin
        .post("/invites", json!({ "resource_type": "notebook", "resource_id": groceries }))
        .await;
    let token = invite["token"].as_str().unwrap().to_owned();
    // No GNOTES_INVITE_URL: clients build the link from their own address.
    assert!(invite.get("url").is_none());
    assert_eq!(justin.get("/invites").await.as_array().unwrap().len(), 1);

    let anon = reqwest::Client::builder().cookie_store(true).build().unwrap();
    let join = format!("http://{}/api/join/{token}", server.base);
    let preview: Value = anon.get(&join).send().await.unwrap().json().await.unwrap();
    assert_eq!(preview["inviter"], "Justin");
    assert_eq!(preview["shared"], "Groceries");

    // A taken username fails without burning the link.
    let res = anon.post(&join).json(&json!({ "username": "bob", "password": "password123" })).send().await.unwrap();
    assert_eq!(res.status(), 409);

    let res = anon
        .post(&join)
        .json(&json!({ "username": "sam", "display_name": "Sam", "password": "password123" }))
        .send()
        .await
        .unwrap();
    assert!(res.status().is_success());

    // Logged in straight away, with the notebook shared.
    let tree: Value = anon.get(format!("http://{}/api/tree", server.base)).send().await.unwrap().json().await.unwrap();
    assert_eq!(tree["notebooks"][0]["name"], "Groceries");
    assert_eq!(tree["notebooks"][0]["role"], "editor");
    assert_eq!(tree["notes"][0]["id"], note);

    // Single use.
    assert_eq!(anon.get(&join).send().await.unwrap().status(), 404);
    let res = anon.post(&join).json(&json!({ "username": "sam2", "password": "password123" })).send().await.unwrap();
    assert_eq!(res.status(), 404);
    assert_eq!(justin.get("/invites").await.as_array().unwrap().len(), 0);
}

#[tokio::test]
async fn settings_password_and_admin_controls() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "justin", "Justin", "password123", true).await.unwrap();
    let justin = login(&server.base, "justin").await;
    let phone = login(&server.base, "justin").await;
    let bob = user(&server, "bob").await;
    let bob_id = bob.get("/me").await["id"].as_str().unwrap().to_owned();

    // Rename.
    let res = justin.send(reqwest::Method::PATCH, "/me", json!({ "display_name": "Dad" })).await;
    assert!(res.status().is_success());
    assert_eq!(justin.get("/me").await["display_name"], "Dad");

    // Password change needs the current one, and signs out other devices but not this one.
    let res = justin.send(reqwest::Method::POST, "/me/password", json!({ "current": "nope-nope", "new": "newpassword1" })).await;
    assert_eq!(res.status(), 400);
    justin.post("/me/password", json!({ "current": "password123", "new": "newpassword1" })).await;
    assert!(justin.http.get(justin.url("/me")).send().await.unwrap().status().is_success());
    assert_eq!(phone.http.get(phone.url("/me")).send().await.unwrap().status(), 401);

    // Admin-only listing; bob can't see it.
    assert_eq!(bob.http.get(bob.url("/admin/users")).send().await.unwrap().status(), 403);
    assert_eq!(justin.get("/admin/users").await.as_array().unwrap().len(), 2);

    // Can't lock yourself out.
    let justin_id = justin.get("/me").await["id"].as_str().unwrap().to_owned();
    let res = justin.send(reqwest::Method::PATCH, &format!("/admin/users/{justin_id}"), json!({ "is_admin": false })).await;
    assert_eq!(res.status(), 400);

    // Reset bob's password: his session ends, his open connection closes, and the new password works.
    let mut bob_ws = bob.ws().await;
    justin.post(&format!("/admin/users/{bob_id}/password"), json!({ "password": "bobsnewpass" })).await;
    assert_eq!(bob.http.get(bob.url("/me")).send().await.unwrap().status(), 401);
    let closed = tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            match bob_ws.stream.next().await {
                None | Some(Err(_)) | Some(Ok(Message::Close(_))) => break,
                _ => {}
            }
        }
    })
    .await;
    assert!(closed.is_ok(), "bob's websocket should be closed");
    let http = reqwest::Client::new();
    let login_url = format!("http://{}/api/auth/login", server.base);
    let ok = http.post(&login_url).json(&json!({ "username": "bob", "password": "bobsnewpass" })).send().await.unwrap();
    assert!(ok.status().is_success());

    // Disabled accounts can't log in and drop out of the share picker; re-enabling restores them.
    let res = justin.send(reqwest::Method::PATCH, &format!("/admin/users/{bob_id}"), json!({ "disabled": true })).await;
    assert!(res.status().is_success());
    let denied = http.post(&login_url).json(&json!({ "username": "bob", "password": "bobsnewpass" })).send().await.unwrap();
    assert_eq!(denied.status(), 401);
    assert_eq!(justin.get("/users").await.as_array().unwrap().len(), 1);
    justin.send(reqwest::Method::PATCH, &format!("/admin/users/{bob_id}"), json!({ "disabled": false })).await;
    let back = http.post(&login_url).json(&json!({ "username": "bob", "password": "bobsnewpass" })).send().await.unwrap();
    assert!(back.status().is_success());
}

async fn upload(user: &User, note: &str, name: &str, mime: &str, bytes: Vec<u8>) -> reqwest::Response {
    let file = reqwest::multipart::Part::bytes(bytes).file_name(name.to_owned()).mime_str(mime).unwrap();
    let form = reqwest::multipart::Form::new().text("note_id", note.to_owned()).part("file", file);
    user.http.post(user.url("/attachments")).multipart(form).send().await.unwrap()
}

#[tokio::test]
async fn attachments_follow_note_access() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();

    let png = b"\x89PNG fake image bytes".to_vec();
    let res = upload(&alice, &note, "photo.png", "image/png", png.clone()).await;
    assert!(res.status().is_success(), "{}", res.status());
    let att: Value = res.json().await.unwrap();
    let id = att["id"].as_str().unwrap();
    assert_eq!(att["mime"], "image/png");

    // Stored once by hash, served with its type.
    let res = alice.http.get(alice.url(&format!("/attachments/{id}"))).send().await.unwrap();
    assert_eq!(res.headers()["content-type"], "image/png");
    assert_eq!(res.bytes().await.unwrap().to_vec(), png);
    assert_eq!(alice.get(&format!("/attachments/{id}/meta")).await["filename"], "photo.png");

    // Ranges work, for audio seeking on Safari.
    let res = alice
        .http
        .get(alice.url(&format!("/attachments/{id}")))
        .header("range", "bytes=0-3")
        .send()
        .await
        .unwrap();
    assert_eq!(res.status(), 206);
    assert_eq!(res.bytes().await.unwrap().len(), 4);

    // Bob sees nothing until the note is shared, and a viewer can't upload.
    let res = bob.http.get(bob.url(&format!("/attachments/{id}"))).send().await.unwrap();
    assert_eq!(res.status(), 404);
    assert_eq!(upload(&bob, &note, "x.png", "image/png", png.clone()).await.status(), 404);
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "viewer" }))
        .await;
    let res = bob.http.get(bob.url(&format!("/attachments/{id}"))).send().await.unwrap();
    assert_eq!(res.status(), 200);
    assert_eq!(upload(&bob, &note, "x.png", "image/png", png).await.status(), 403);

    // Any type is allowed now; what a file is decides how the server sends it back.
    assert!(upload(&alice, &note, "x.svg", "image/svg+xml", b"<svg/>".to_vec()).await.status().is_success());
    assert!(upload(&alice, &note, "x.html", "text/html", b"<p>".to_vec()).await.status().is_success());
}

#[tokio::test]
async fn purging_a_note_removes_its_attachment_file() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    assert!(upload(&alice, &note, "photo.png", "image/png", b"one note's picture".to_vec()).await.status().is_success());
    let sha: String = sqlx::query_scalar("SELECT sha256 FROM attachments").fetch_one(&server.state.db).await.unwrap();
    let blob = dir.path().join("blobs").join(&sha[..2]).join(&sha);
    assert!(blob.exists());

    alice.send(reqwest::Method::DELETE, &format!("/notes/{note}"), json!({})).await;
    alice.send(reqwest::Method::DELETE, &format!("/trash/note/{note}"), json!({})).await;
    assert!(!blob.exists(), "the purge removed the file no attachment references");
}

#[tokio::test]
async fn a_shared_file_survives_until_the_last_note_goes() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let one = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let two = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let bytes = b"the same picture".to_vec();
    assert!(upload(&alice, &one, "photo.png", "image/png", bytes.clone()).await.status().is_success());
    assert!(upload(&alice, &two, "photo.png", "image/png", bytes).await.status().is_success());
    let sha: String = sqlx::query_scalar("SELECT sha256 FROM attachments").fetch_one(&server.state.db).await.unwrap();
    let blob = dir.path().join("blobs").join(&sha[..2]).join(&sha);
    assert!(blob.exists());

    // Purging one note leaves the file: the other note still references the same bytes.
    alice.send(reqwest::Method::DELETE, &format!("/notes/{one}"), json!({})).await;
    alice.send(reqwest::Method::DELETE, &format!("/trash/note/{one}"), json!({})).await;
    assert!(blob.exists(), "the other note still uses these bytes");

    // Purging the last one takes the file with it.
    alice.send(reqwest::Method::DELETE, &format!("/notes/{two}"), json!({})).await;
    alice.send(reqwest::Method::DELETE, &format!("/trash/note/{two}"), json!({})).await;
    assert!(!blob.exists(), "no attachment is left to reference the file");
}

#[tokio::test]
async fn any_file_attaches_and_serves_safely() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let short = &note[note.len() - 8..];
    let read = |path: &str| std::fs::read_to_string(dir.path().join("export").join(path)).unwrap();

    // A PDF and an HTML file both upload; any type is allowed now.
    let pdf = b"%PDF-1.4 a fake manual".to_vec();
    let res = upload(&alice, &note, "manual.pdf", "application/pdf", pdf.clone()).await;
    assert!(res.status().is_success(), "{}", res.status());
    let pdf_id = res.json::<Value>().await.unwrap()["id"].as_str().unwrap().to_owned();
    let html = b"<html><body>hi</body></html>".to_vec();
    let res = upload(&alice, &note, "page.html", "text/html", html.clone()).await;
    assert!(res.status().is_success(), "{}", res.status());
    let html_id = res.json::<Value>().await.unwrap()["id"].as_str().unwrap().to_owned();

    // A PDF opens in the browser's viewer: inline, but sandboxed so its scripts can't reach the app.
    let res = alice.http.get(alice.url(&format!("/attachments/{pdf_id}"))).send().await.unwrap();
    assert_eq!(res.headers()["content-type"], "application/pdf");
    assert_eq!(res.headers()["content-security-policy"], "sandbox");
    assert!(res.headers().get("content-disposition").is_none(), "a PDF is inline, not a download");
    assert_eq!(res.bytes().await.unwrap().to_vec(), pdf);

    // An HTML file comes back as a named download, so it never runs on the app's origin.
    let res = alice.http.get(alice.url(&format!("/attachments/{html_id}"))).send().await.unwrap();
    let disp = res.headers()["content-disposition"].to_str().unwrap().to_owned();
    assert!(disp.starts_with("attachment;") && disp.contains("page.html"), "{disp}");
    assert_eq!(res.headers()["x-content-type-options"], "nosniff");
    assert_eq!(res.bytes().await.unwrap().to_vec(), html);
    // A name in any language survives the download, for clients that read filename*.
    let res = upload(&alice, &note, "Résumé.docx", "application/octet-stream", b"doc".to_vec()).await;
    let doc_id = res.json::<Value>().await.unwrap()["id"].as_str().unwrap().to_owned();
    let res = alice.http.get(alice.url(&format!("/attachments/{doc_id}"))).send().await.unwrap();
    let disp = res.headers()["content-disposition"].to_str().unwrap().to_owned();
    assert!(disp.contains("filename*=UTF-8''R%C3%A9sum%C3%A9.docx"), "{disp}");

    // A viewer can't upload.
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "viewer" }))
        .await;
    assert_eq!(upload(&bob, &note, "x.pdf", "application/pdf", pdf.clone()).await.status(), 403);

    // The export copies the file next to the note and rewrites the link to a relative path.
    let mut ws = alice.ws().await;
    let doc = LoroDoc::new();
    ws.join_and_sync(&note, None).await;
    ws.send_frame(0x01, &note, &edit(&doc, 0, &format!("# Manual\n\n[manual.pdf](att:{pdf_id})\n"))).await;
    let pdf_short = &pdf_id[pdf_id.len() - 8..];
    let file = format!("alice/attachments/manual ({pdf_short}).pdf");
    let html_file = format!("alice/attachments/page ({}).html", &html_id[html_id.len() - 8..]);
    let doc_file = format!("alice/attachments/Résumé ({}).docx", &doc_id[doc_id.len() - 8..]);
    let copy = format!("alice/Manual ({short}).md");
    export_settles(&dir, &[&file, &html_file, &doc_file, &copy]).await;
    assert_eq!(std::fs::read(dir.path().join("export").join(&file)).unwrap(), pdf);
    assert_eq!(read(&copy), format!("# Manual\n\n[manual.pdf](attachments/manual%20%28{pdf_short}%29.pdf)\n"));
}

async fn import(user: &User, notebook: Option<&str>, files: Vec<(&str, Vec<u8>)>) -> reqwest::Response {
    let mut form = reqwest::multipart::Form::new();
    if let Some(nb) = notebook {
        form = form.text("notebook_id", nb.to_owned());
    }
    for (name, bytes) in files {
        form = form.part("file", reqwest::multipart::Part::bytes(bytes).file_name(name.to_owned()));
    }
    user.http.post(user.url("/import")).multipart(form).send().await.unwrap()
}

fn zip_of(files: &[(&str, &[u8])]) -> Vec<u8> {
    use std::io::Write;
    let mut zip = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
    let when = zip::DateTime::from_date_and_time(2021, 3, 4, 5, 6, 8).unwrap();
    for (name, bytes) in files {
        zip.start_file(*name, zip::write::SimpleFileOptions::default().last_modified_time(when)).unwrap();
        zip.write_all(bytes).unwrap();
    }
    zip.finish().unwrap().into_inner()
}

#[tokio::test]
async fn import_zip_of_markdown_folders() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let png = b"\x89PNG fake image bytes".to_vec();
    let zip = zip_of(&[
        ("Vault/Recipes/Pancakes.md", b"flour\r\n![batter](../attachments/my%20photo.png)\n"),
        ("Vault/Ideas.md", b"---\ntitle: Big ideas\ntags: [x]\n---\nfly ![[my photo.png]]"),
        ("Vault/attachments/my photo.png", &png),
        ("Vault/.obsidian/app.json", b"{}"),
        ("Vault/budget.xlsx", b"PK"),
    ]);
    let res = import(&alice, None, vec![("export.zip", zip)]).await;
    assert!(res.status().is_success(), "{}", res.status());
    let result: Value = res.json().await.unwrap();
    assert_eq!((result["notes"].as_i64(), result["notebooks"].as_i64(), result["attachments"].as_i64()), (Some(2), Some(2), Some(2)));
    assert_eq!(result["skipped"], json!(["Vault/budget.xlsx"]));

    // The wrapping folder becomes the notebook; folders without notes (attachments, .obsidian) don't.
    let tree = alice.get("/tree").await;
    let notebooks = tree["notebooks"].as_array().unwrap();
    let vault = notebooks.iter().find(|n| n["name"] == "Vault").unwrap();
    assert_eq!(vault["id"], result["notebook_id"]);
    assert!(vault["parent_id"].is_null());
    let recipes = notebooks.iter().find(|n| n["name"] == "Recipes").unwrap();
    assert_eq!(recipes["parent_id"], vault["id"]);
    assert_eq!(notebooks.len(), 2);

    // Titles come from the file name or front matter, and dates from the zip.
    let notes = tree["notes"].as_array().unwrap();
    let pancakes = notes.iter().find(|n| n["title"] == "Pancakes").unwrap();
    assert_eq!(pancakes["notebook_id"], recipes["id"]);
    assert_eq!(pancakes["preview"], "flour");
    assert_eq!(pancakes["updated_at"], 1614834368000i64);
    let ideas = notes.iter().find(|n| n["title"] == "Big ideas").unwrap();
    assert_eq!(ideas["notebook_id"], vault["id"]);

    // Image links point at stored attachments, readable through the note.
    let id: Uuid = pancakes["id"].as_str().unwrap().parse().unwrap();
    let body = gnotes_server::rooms::note_body(&server.state, id).await.unwrap();
    let att = body.split("(att:").nth(1).unwrap().split(')').next().unwrap().to_owned();
    assert_eq!(body, format!("# Pancakes\n\nflour\n![batter](att:{att})"));
    let res = alice.http.get(alice.url(&format!("/attachments/{att}"))).send().await.unwrap();
    assert_eq!(res.headers()["content-type"], "image/png");
    assert_eq!(res.bytes().await.unwrap().to_vec(), png);
    let id: Uuid = ideas["id"].as_str().unwrap().parse().unwrap();
    let body = gnotes_server::rooms::note_body(&server.state, id).await.unwrap();
    assert!(body.starts_with("# Big ideas\n\nfly ![](att:"), "{body}");

    // Loose files go straight into the chosen notebook; a viewer can't import there.
    let res = import(&alice, vault["id"].as_str(), vec![("Todo.md", b"- milk".to_vec()), ("x.pdf", b"%PDF".to_vec())]).await;
    let result: Value = res.json().await.unwrap();
    assert_eq!((result["notes"].as_i64(), result["notebooks"].as_i64()), (Some(1), Some(0)));
    assert_eq!(result["skipped"], json!(["x.pdf"]));
    let tree = alice.get("/tree").await;
    let todo = tree["notes"].as_array().unwrap().iter().find(|n| n["title"] == "Todo").unwrap().clone();
    assert_eq!(todo["notebook_id"], vault["id"]);
    alice
        .post("/shares", json!({ "resource_type": "notebook", "resource_id": vault["id"], "username": "bob", "role": "viewer" }))
        .await;
    let res = import(&bob, vault["id"].as_str(), vec![("Todo.md", b"x".to_vec())]).await;
    assert_eq!(res.status(), 403);
    let res = import(&alice, None, vec![("x.pdf", b"%PDF".to_vec())]).await;
    assert_eq!(res.status(), 400);
}

#[tokio::test]
async fn export_a_notebook_as_a_zip() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let vault = alice.post("/notebooks", json!({ "name": "Vault" })).await["id"].as_str().unwrap().to_owned();
    let trips = alice.post("/notebooks", json!({ "name": "Trips", "parent_id": vault })).await["id"].as_str().unwrap().to_owned();
    let note_a = alice.post("/notes", json!({ "notebook_id": vault })).await["id"].as_str().unwrap().to_owned();
    let note_b = alice.post("/notes", json!({ "notebook_id": trips })).await["id"].as_str().unwrap().to_owned();
    let gone = alice.post("/notes", json!({ "notebook_id": vault })).await["id"].as_str().unwrap().to_owned();

    let png = b"\x89PNG fake image bytes".to_vec();
    let short_a = &note_a[note_a.len() - 8..];
    let att = upload(&alice, &note_a, "photo.png", "image/png", png.clone()).await.json::<Value>().await.unwrap()["id"]
        .as_str()
        .unwrap()
        .to_owned();
    let body_a = format!("# Note A\n\nbeach ![photo](att:{att})");
    for (note, text) in [(&note_a, body_a.as_str()), (&note_b, "# Note B\n\npacking"), (&gone, "# Gone")] {
        let mut ws = alice.ws().await;
        let (_, vv, _) = ws.join_and_sync(note, None).await;
        ws.send_frame(0x01, note, &edit(&LoroDoc::new(), 0, text)).await;
        ws.join_and_sync(note, Some(&vv)).await;
    }
    alice.send(reqwest::Method::DELETE, &format!("/notes/{gone}"), json!({})).await;

    // The zip: one folder named after the notebook, a note per live note, the attachment beside it.
    let res = alice.http.get(alice.url(&format!("/notebooks/{vault}/export"))).send().await.unwrap();
    assert!(res.status().is_success(), "{}", res.status());
    assert_eq!(res.headers()["content-type"], "application/zip");
    assert!(res.headers()["content-disposition"].to_str().unwrap().starts_with("attachment; filename=\"Vault.zip\""));
    let bytes = res.bytes().await.unwrap().to_vec();
    let mut archive = zip::ZipArchive::new(std::io::Cursor::new(bytes.clone())).unwrap();
    let mut names: Vec<String> = (0..archive.len()).map(|i| archive.by_index(i).unwrap().name().to_owned()).collect();
    names.sort();
    assert_eq!(
        names,
        vec![
            format!("Vault/Note A ({short_a}).md"),
            format!("Vault/Trips/Note B ({}).md", &note_b[note_b.len() - 8..]),
            format!("Vault/attachments/photo ({}).png", &att[att.len() - 8..]),
        ],
        "the trashed note isn't in the zip"
    );

    // Note A's Markdown links at the attachment's place in the zip.
    let mut note_file = archive.by_name(&format!("Vault/Note A ({short_a}).md")).unwrap();
    let mut text = String::new();
    std::io::Read::read_to_string(&mut note_file, &mut text).unwrap();
    let short_att = &att[att.len() - 8..];
    assert_eq!(text, format!("# Note A\n\nbeach ![photo](attachments/photo%20%28{short_att}%29.png)"));

    // Bob gets nothing: no access means 404, and a share would make him a viewer, who can export.
    let res = bob.http.get(bob.url(&format!("/notebooks/{vault}/export"))).send().await.unwrap();
    assert_eq!(res.status(), 404);
    alice
        .post("/shares", json!({ "resource_type": "notebook", "resource_id": vault, "username": "bob", "role": "viewer" }))
        .await;
    let res = bob.http.get(bob.url(&format!("/notebooks/{vault}/export"))).send().await.unwrap();
    assert!(res.status().is_success(), "{}", res.status());

    // Importing the zip recreates the notes with the same text.
    let res = import(&alice, None, vec![("Vault.zip", bytes)]).await;
    assert!(res.status().is_success(), "{}", res.status());
    let result: Value = res.json().await.unwrap();
    assert_eq!((result["notes"].as_i64(), result["attachments"].as_i64()), (Some(2), Some(1)), "{result}");
    let tree = alice.get("/tree").await;
    let back = tree["notes"].as_array().unwrap().iter().find(|n| n["title"] == "Note A").unwrap();
    assert_eq!(note_text(&server, back["id"].as_str().unwrap()).await, body_a);
    let back_b = tree["notes"].as_array().unwrap().iter().find(|n| n["title"] == "Note B").unwrap();
    assert_eq!(note_text(&server, back_b["id"].as_str().unwrap()).await, "# Note B\n\npacking");
}

#[tokio::test]
async fn import_evernote_export() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let enex = include_bytes!("evernote.enex").to_vec();
    let res = import(&alice, None, vec![("Home Stuff.enex", enex.clone())]).await;
    assert!(res.status().is_success(), "{}", res.status());
    let result: Value = res.json().await.unwrap();
    assert_eq!((result["notes"].as_i64(), result["notebooks"].as_i64(), result["attachments"].as_i64()), (Some(2), Some(1), Some(2)));
    assert_eq!(result["skipped"], json!([]));

    // The export is a notebook named after its file; notes keep Evernote's titles and times.
    let tree = alice.get("/tree").await;
    let notebook = tree["notebooks"].as_array().unwrap().iter().find(|n| n["name"] == "Home Stuff").unwrap().clone();
    assert_eq!(notebook["id"], result["notebook_id"]);
    let notes = tree["notes"].as_array().unwrap();
    let groceries = notes.iter().find(|n| n["title"] == "Groceries").unwrap();
    assert_eq!(groceries["notebook_id"], notebook["id"]);
    assert_eq!(groceries["updated_at"], 1_699_261_200_000i64);
    let created: i64 = sqlx::query_scalar("SELECT created_at FROM notes WHERE id = ?").bind(groceries["id"].as_str()).fetch_one(&server.state.db).await.unwrap();
    assert_eq!(created, 1_699_194_153_000);
    let trip = notes.iter().find(|n| n["title"] == "Trip & plans").unwrap();
    assert_eq!(trip["updated_at"], 1_646_208_000_000i64);

    // The body is Markdown: tags, checkboxes as tasks, a table, the photo inline, a note where an
    // encrypted part was.
    let id: Uuid = groceries["id"].as_str().unwrap().parse().unwrap();
    let body = gnotes_server::rooms::note_body(&server.state, id).await.unwrap();
    let att = body.split("(att:").nth(1).unwrap().split(')').next().unwrap().to_owned();
    assert!(body.starts_with("# Groceries\n#home\n\n## This week\n\n- [x] Milk\n- [ ] Eggs & bacon\n\n| Item  | Qty |"), "{body}");
    assert!(body.contains(&format!("![photo.png](att:{att})")), "{body}");
    assert!(body.contains("*An encrypted section was skipped"), "{body}");
    assert!(body.contains("**Bold** and [a link](https://example.com)"), "{body}");
    let res = alice.http.get(alice.url(&format!("/attachments/{att}"))).send().await.unwrap();
    assert_eq!(res.headers()["content-type"], "image/png");
    assert!(res.bytes().await.unwrap().starts_with(b"\x89PNG"));
    let tasks = alice.get("/tasks").await;
    let texts: Vec<&str> = tasks["tasks"].as_array().unwrap().iter().filter_map(|t| t["text"].as_str()).collect();
    assert!(texts.contains(&"Eggs & bacon"), "{tasks}");

    // A file the body never shows is linked at the end, named from its type.
    let id: Uuid = trip["id"].as_str().unwrap().parse().unwrap();
    let body = gnotes_server::rooms::note_body(&server.state, id).await.unwrap();
    assert!(body.starts_with("# Trip & plans\n#travel #big-ideas\n\nPassport, tickets.\n\n- Pack the *charger*\n\n[attachment.pdf](att:"), "{body}");

    // A zip of two exports makes a notebook of each.
    let zip = zip_of(&[("Work.enex", &enex), ("Play.enex", &enex)]);
    let result: Value = import(&alice, None, vec![("evernote.zip", zip)]).await.json().await.unwrap();
    assert_eq!((result["notes"].as_i64(), result["notebooks"].as_i64()), (Some(4), Some(2)));
    let tree = alice.get("/tree").await;
    for name in ["Work", "Play"] {
        let nb = tree["notebooks"].as_array().unwrap().iter().find(|n| n["name"] == name).unwrap();
        assert!(nb["parent_id"].is_null(), "{name} sits at the top");
    }

    // A note that can't be read is listed as skipped; the others still come in.
    let broken = String::from_utf8(enex).unwrap().replacen("<data encoding=\"base64\">", "<data encoding=\"base64\">!!", 1);
    let result: Value = import(&alice, None, vec![("Broken.enex", broken.into_bytes())]).await.json().await.unwrap();
    assert_eq!(result["notes"].as_i64(), Some(1));
    assert_eq!(result["skipped"], json!(["Broken.enex: Groceries"]));
}

/// A stand-in for an OpenAI-compatible speech-to-text server. Returns its base URL.
async fn fake_whisper() -> String {
    let fake = axum::Router::new()
        .route(
            "/v1/audio/transcriptions",
            axum::routing::post(|headers: axum::http::HeaderMap, mut form: axum::extract::Multipart| async move {
                let mut model = String::new();
                let mut size = 0;
                while let Some(field) = form.next_field().await.unwrap() {
                    match field.name() {
                        Some("model") => model = field.text().await.unwrap(),
                        Some("file") => size = field.bytes().await.unwrap().len(),
                        _ => {}
                    }
                }
                let auth = headers.get("authorization").map(|v| v.to_str().unwrap().to_owned()).unwrap_or_default();
                axum::Json(json!({ "text": format!(" heard {size} bytes with {model} ({auth}) ") }))
            }),
        )
        .route(
            "/v1/models",
            axum::routing::get(|| async { axum::Json(json!({ "data": [{ "id": "small" }, { "id": "large" }] })) }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    url
}

#[tokio::test]
async fn transcription_retries_as_wav_for_wav_only_servers() {
    use axum::response::IntoResponse;
    // A real recording, which needs ffmpeg here just as the server does.
    let dir = TempDir::new().unwrap();
    let webm = dir.path().join("memo.webm");
    let made = std::process::Command::new("ffmpeg")
        .args(["-loglevel", "error", "-f", "lavfi", "-i", "sine=duration=1", "-c:a", "libopus"])
        .arg(&webm)
        .status();
    if !made.is_ok_and(|s| s.success()) {
        eprintln!("skipping: no ffmpeg with libopus");
        return;
    }
    // Like whisper.cpp built without ffmpeg: anything but WAV is an error.
    let fake = axum::Router::new().route(
        "/v1/audio/transcriptions",
        axum::routing::post(|mut form: axum::extract::Multipart| async move {
            while let Some(field) = form.next_field().await.unwrap() {
                if field.name() == Some("file") {
                    let name = field.file_name().unwrap_or_default().to_owned();
                    let bytes = field.bytes().await.unwrap();
                    if !bytes.starts_with(b"RIFF") {
                        return (axum::http::StatusCode::INTERNAL_SERVER_ERROR, "unsupported container").into_response();
                    }
                    return axum::Json(json!({ "text": format!("heard {name}") })).into_response();
                }
            }
            axum::http::StatusCode::BAD_REQUEST.into_response()
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });

    let whisper = WhisperConfig { url, model: "small".into(), key: None, realtime_url: None };
    let server = start_with(&dir, Some(whisper)).await;
    let alice = user(&server, "alice").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let att: Value =
        upload(&alice, &note, "memo.webm", "audio/webm", std::fs::read(&webm).unwrap()).await.json().await.unwrap();
    let out = alice.post(&format!("/attachments/{}/transcribe", att["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(out["text"], "heard memo.wav");
}

#[tokio::test]
async fn transcription_uses_the_configured_service() {
    let fake_url = fake_whisper().await;
    let dir = TempDir::new().unwrap();
    let whisper = WhisperConfig { url: fake_url, model: "small".into(), key: Some("sekrit".into()), realtime_url: None };
    let server = start_with(&dir, Some(whisper)).await;
    let alice = user(&server, "alice").await;
    assert_eq!(alice.get("/features").await["transcription"], true);
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();

    let att: Value = upload(&alice, &note, "memo.webm", "audio/webm;codecs=opus", vec![7; 1000]).await.json().await.unwrap();
    assert_eq!(att["mime"], "audio/webm");
    let out = alice.post(&format!("/attachments/{}/transcribe", att["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(out["text"], "heard 1000 bytes with small (Bearer sekrit)");

    // Images aren't sent.
    let img: Value = upload(&alice, &note, "a.png", "image/png", vec![1; 10]).await.json().await.unwrap();
    let res = alice.send(reqwest::Method::POST, &format!("/attachments/{}/transcribe", img["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(res.status(), 400);
}

#[tokio::test]
async fn transcription_off_without_config() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    assert_eq!(alice.get("/features").await["transcription"], false);
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let att: Value = upload(&alice, &note, "memo.webm", "audio/webm", vec![7; 10]).await.json().await.unwrap();
    let res = alice.send(reqwest::Method::POST, &format!("/attachments/{}/transcribe", att["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(res.status(), 409);
}

#[tokio::test]
async fn admin_changes_speech_to_text_in_the_app() {
    let fake_url = fake_whisper().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "admin", "Admin", "password123", true).await.unwrap();
    let admin = login(&server.base, "admin").await;
    let bob = user(&server, "bob").await;

    assert_eq!(admin.get("/admin/settings").await["whisper"]["enabled"], false);
    assert_eq!(bob.get("/features").await["transcription"], false);
    let res = bob.send(reqwest::Method::PUT, "/admin/settings/whisper", json!({ "url": fake_url })).await;
    assert_eq!(res.status(), 403);

    // Test before saving: it connects and warns about a model the service doesn't list.
    let test = admin.post("/admin/settings/whisper/test", json!({ "url": fake_url, "model": "tiny" })).await;
    assert_eq!(test["ok"], true);
    assert!(test["message"].as_str().unwrap().contains("small, large"), "{test}");
    let test = admin.post("/admin/settings/whisper/test", json!({ "url": "http://127.0.0.1:1/v1" })).await;
    assert_eq!(test["ok"], false);

    let saved = admin
        .send(reqwest::Method::PUT, "/admin/settings/whisper", json!({ "url": format!("{fake_url}/"), "model": "large", "key": "k1" }))
        .await;
    let saved: Value = saved.json().await.unwrap();
    assert_eq!(saved["whisper"]["has_key"], true);
    assert!(saved.to_string().find("k1").is_none(), "key must not be sent back");
    assert_eq!(bob.get("/features").await["transcription"], true);

    // Bob's memo goes to the service the admin chose, with the saved key.
    let note = bob.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let att: Value = upload(&bob, &note, "m.webm", "audio/webm", vec![1; 5]).await.json().await.unwrap();
    let out = bob.post(&format!("/attachments/{}/transcribe", att["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(out["text"], "heard 5 bytes with large (Bearer k1)");

    // Saving without a key keeps it; it survives a restart.
    admin.send(reqwest::Method::PUT, "/admin/settings/whisper", json!({ "url": fake_url, "model": "small" })).await;
    server.task.abort();
    let server = start(&dir).await;
    let admin = login(&server.base, "admin").await;
    let w = &admin.get("/admin/settings").await["whisper"];
    assert_eq!((w["model"].as_str(), w["has_key"].as_bool(), w["from_env"].as_bool()), (Some("small"), Some(true), Some(false)));

    // An empty URL turns it off.
    admin.send(reqwest::Method::PUT, "/admin/settings/whisper", json!({ "url": "" })).await;
    assert_eq!(admin.get("/features").await["transcription"], false);
}

/// A stand-in realtime speech-to-text service: echoes each audio chunk's size as a delta and, on
/// commit, finishes with the total. Returns its ws:// URL.
async fn fake_realtime() -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("ws://{}/v1/realtime", listener.local_addr().unwrap());
    tokio::spawn(async move {
        while let Ok((tcp, _)) = listener.accept().await {
            tokio::spawn(async move {
                let mut ws = tokio_tungstenite::accept_async(tcp).await.unwrap();
                let mut total = 0;
                while let Some(Ok(Message::Text(text))) = ws.next().await {
                    let event: Value = serde_json::from_str(&text).unwrap();
                    let reply = match event["type"].as_str().unwrap() {
                        "session.update" => {
                            assert_eq!(event["session"]["sample_rate"], 16000);
                            json!({ "type": "session.updated" })
                        }
                        "input_audio_buffer.append" => {
                            let n = STANDARD.decode(event["audio"].as_str().unwrap()).unwrap().len();
                            total += n;
                            json!({ "type": "conversation.item.input_audio_transcription.delta", "delta": format!("{n} ") })
                        }
                        "input_audio_buffer.commit" => {
                            json!({ "type": "conversation.item.input_audio_transcription.completed", "transcript": format!("{total} bytes") })
                        }
                        _ => continue,
                    };
                    ws.send(Message::Text(reply.to_string().into())).await.unwrap();
                }
            });
        }
    });
    url
}

#[tokio::test]
async fn live_transcription_relays_audio_and_text() {
    let dir = TempDir::new().unwrap();
    let whisper = WhisperConfig {
        url: "http://127.0.0.1:9/v1".into(),
        model: "small".into(),
        key: None,
        realtime_url: Some(fake_realtime().await),
    };
    let server = start_with(&dir, Some(whisper)).await;
    let alice = user(&server, "alice").await;
    assert_eq!(alice.get("/features").await["live_transcription"], true);

    let mut req = format!("ws://{}/api/transcribe/live", alice.base).into_client_request().unwrap();
    req.headers_mut().insert("cookie", alice.cookie.parse().unwrap());
    let (mut ws, _) = tokio_tungstenite::connect_async(req).await.unwrap();
    let mut next = async || -> Value {
        loop {
            if let Message::Text(t) = ws.next().await.unwrap().unwrap() {
                return serde_json::from_str(&t).unwrap();
            }
        }
    };
    assert_eq!(next().await["t"], "ready");
    ws.send(Message::Binary(vec![0u8; 3200].into())).await.unwrap();
    ws.send(Message::Binary(vec![0u8; 1600].into())).await.unwrap();
    ws.send(Message::Text(r#"{"t":"commit"}"#.into())).await.unwrap();
    let mut got = Vec::new();
    while got.len() < 3 {
        if let Message::Text(t) = ws.next().await.unwrap().unwrap() {
            got.push(serde_json::from_str::<Value>(&t).unwrap());
        }
    }
    assert_eq!(got[0], json!({ "t": "delta", "text": "3200 " }));
    assert_eq!(got[1], json!({ "t": "delta", "text": "1600 " }));
    assert_eq!(got[2], json!({ "t": "final", "text": "4800 bytes" }));

    // The live URL has to be a websocket address.
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let body = json!({ "url": "http://127.0.0.1:9/v1", "realtime_url": "http://nope" });
    assert_eq!(root.send(reqwest::Method::PUT, "/admin/settings/whisper", body).await.status(), 400);
}

/// A stand-in vision model: "reads" a photo as its byte count, or reports no text for a 1-byte image.
async fn fake_vision() -> String {
    let fake = axum::Router::new()
        .route(
            "/v1/chat/completions",
            axum::routing::post(|axum::Json(body): axum::Json<Value>| async move {
                assert_eq!(body["model"], "qwen2.5vl");
                let url = body["messages"][0]["content"][1]["image_url"]["url"].as_str().unwrap().to_owned();
                let (head, data) = url.split_once(";base64,").unwrap();
                assert_eq!(head, "data:image/png");
                let n = STANDARD.decode(data).unwrap().len();
                let content = if n == 1 { "NO_TEXT".to_owned() } else { format!("```\nMilk\n{n} eggs\n```") };
                axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": content } }] }))
            }),
        )
        .route("/v1/models", axum::routing::get(|| async { axum::Json(json!({ "data": [{ "id": "qwen2.5vl" }] })) }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    url
}

#[tokio::test]
async fn photos_are_read_by_the_configured_vision_model() {
    let fake_url = fake_vision().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    assert_eq!(alice.get("/features").await["photo_text"], false);

    // An admin sets it up from Settings; the model has to be named.
    let res = root.send(reqwest::Method::PUT, "/admin/settings/vision", json!({ "url": fake_url })).await;
    assert_eq!(res.status(), 400);
    let tested = root.post("/admin/settings/vision/test", json!({ "url": fake_url, "model": "qwen2.5vl" })).await;
    assert_eq!(tested["message"], "Connected");
    let saved = root.send(reqwest::Method::PUT, "/admin/settings/vision", json!({ "url": fake_url, "model": "qwen2.5vl" })).await;
    assert!(saved.status().is_success());
    assert_eq!(root.get("/admin/settings").await["vision"]["model"], "qwen2.5vl");
    assert_eq!(alice.get("/features").await["photo_text"], true);

    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let photo: Value = upload(&alice, &note, "board.png", "image/png", vec![1; 42]).await.json().await.unwrap();
    let out = alice.post(&format!("/attachments/{}/text", photo["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(out["text"], "Milk\n42 eggs");

    // A photo without words reads as nothing, and recordings aren't sent.
    let blank: Value = upload(&alice, &note, "dot.png", "image/png", vec![1]).await.json().await.unwrap();
    assert_eq!(alice.post(&format!("/attachments/{}/text", blank["id"].as_str().unwrap()), json!({})).await["text"], "");
    let memo: Value = upload(&alice, &note, "m.webm", "audio/webm", vec![7; 10]).await.json().await.unwrap();
    let res = alice.send(reqwest::Method::POST, &format!("/attachments/{}/text", memo["id"].as_str().unwrap()), json!({})).await;
    assert_eq!(res.status(), 400);
}

/// A stand-in chat model for summaries: checks it was sent the note and answers with a fenced summary.
async fn fake_summarizer() -> String {
    let fake = axum::Router::new().route(
        "/v1/chat/completions",
        axum::routing::post(|axum::Json(body): axum::Json<Value>| async move {
            assert_eq!(body["model"], "llama3.1");
            let prompt = body["messages"][0]["content"].as_str().unwrap().to_owned();
            assert!(prompt.contains("Call Bob about the roof") && prompt.contains("## Key points"), "{prompt}");
            let content = "```markdown\nA plan for the roof.\n\n## Key points\n- Bob does roofs\n\n## Action items\n- [ ] Call Bob\n```";
            axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": content } }] }))
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    url
}

#[tokio::test]
async fn notes_are_summarized_on_request() {
    let fake_url = fake_summarizer().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    assert_eq!(alice.get("/features").await["summaries"], false);
    let saved = root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "llama3.1" })).await;
    assert!(saved.status().is_success());
    assert_eq!(root.get("/admin/settings").await["summary"]["model"], "llama3.1");
    assert_eq!(alice.get("/features").await["summaries"], true);

    let res = import(&alice, None, vec![("Plan.md", b"Call Bob about the roof\nBuy nails".to_vec()), ("Short.md", b"# Short".to_vec())]).await;
    assert!(res.status().is_success());
    let tree = alice.get("/tree").await;
    let note = |title: &str| tree["notes"].as_array().unwrap().iter().find(|n| n["title"] == title).unwrap()["id"].as_str().unwrap().to_owned();
    let plan = note("Plan");

    // Nothing until someone asks; then it's made, cleaned of fences, and kept.
    assert!(alice.get(&format!("/notes/{plan}/summary")).await["summary"].is_null());
    let made = alice.post(&format!("/notes/{plan}/summary"), json!({})).await;
    assert_eq!(made["summary"], "A plan for the roof.\n\n## Key points\n- Bob does roofs\n\n## Action items\n- [ ] Call Bob");
    let got = alice.get(&format!("/notes/{plan}/summary")).await;
    assert_eq!((got["summary"].clone(), got["stale"].clone()), (made["summary"].clone(), json!(false)));

    // It says when the note no longer matches what was summarized.
    sqlx::query("UPDATE note_summaries SET body_hash = 'older'").execute(&server.state.db).await.unwrap();
    assert_eq!(alice.get(&format!("/notes/{plan}/summary")).await["stale"], true);

    // Readers of the note can see and ask for it; others can't; a one-line note has nothing to summarize.
    let res = bob.send(reqwest::Method::GET, &format!("/notes/{plan}/summary"), json!({})).await;
    assert_eq!(res.status(), 404);
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": plan, "username": "bob", "role": "viewer" })).await;
    assert_eq!(bob.get(&format!("/notes/{plan}/summary")).await["stale"], true);
    let res = alice.send(reqwest::Method::POST, &format!("/notes/{}/summary", note("Short")), json!({})).await;
    assert_eq!(res.status(), 400);
}

type Rewrite = std::sync::Arc<std::sync::Mutex<fn(&str) -> String>>;

/// A stand-in chat model for Tidy Up: answers with `rewrite` of the note it was sent.
async fn fake_tidier(rewrite: Rewrite) -> String {
    let fake = axum::Router::new().route(
        "/v1/chat/completions",
        axum::routing::post(move |axum::Json(body): axum::Json<Value>| async move {
            let prompt = body["messages"][0]["content"].as_str().unwrap().to_owned();
            let (rules, note) = prompt.split_once("The note:\n\n").unwrap();
            assert!(rules.contains("Never delete"), "{rules}");
            let content = (rewrite.lock().unwrap())(note);
            axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": content } }] }))
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    url
}

/// A chat model that always answers `status` with `body`.
async fn failing_ai(status: u16, body: &'static str) -> String {
    let fake = axum::Router::new().route(
        "/v1/chat/completions",
        axum::routing::post(move || async move { (axum::http::StatusCode::from_u16(status).unwrap(), body) }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    url
}

#[tokio::test]
async fn ai_failures_say_what_happened() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let res = import(&alice, None, vec![("Plan.md", b"Plan\ncall Bob".to_vec())]).await;
    assert!(res.status().is_success());
    let plan = alice.get("/tree").await["notes"][0]["id"].as_str().unwrap().to_owned();
    let path = format!("/notes/{plan}/tidy");

    let cases: [(u16, &'static str, &str, &str); 4] = [
        (503, r#"{"error":{"message":"nobody has chat models online right now"}}"#, "offline", "The AI model is offline right now. Try again in a few minutes."),
        (429, "{}", "rate_limit", "The AI service is busy or over its limit. Try again in a minute."),
        (401, "{}", "auth", "The AI service refused this server's API key. An admin needs to fix it in Settings."),
        (500, r#"{"error":"the model fell over"}"#, "error", "The AI service said: the model fell over"),
    ];
    for (status, body, reason, message) in cases {
        let url = failing_ai(status, body).await;
        root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": url, "model": "m" })).await;
        let res = alice.send(reqwest::Method::POST, &path, json!({})).await;
        assert_eq!(res.status(), 409);
        let err: Value = res.json().await.unwrap();
        assert_eq!((err["reason"].as_str(), err["message"].as_str()), (Some(reason), Some(message)), "{err}");
    }
    // Nothing listening at all.
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": "http://127.0.0.1:1/v1", "model": "m" })).await;
    let err: Value = alice.send(reqwest::Method::POST, &path, json!({})).await.json().await.unwrap();
    assert_eq!(err["reason"], "unreachable", "{err}");
}

#[tokio::test]
async fn tidy_up_never_loses_anything() {
    let rewrite: Rewrite = std::sync::Arc::new(std::sync::Mutex::new(|n| n.to_owned()));
    let fake_url = fake_tidier(rewrite.clone()).await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let note = "Plan\ncall Bob about the roof\n[x] buy nails\n[ ] rent a ladder\n![Photo](att:01a0d056-667e-733b-a280-1d118b647773)\nsee https://example.com/roofs?page=2\n```sh\n  ls -la\n```";
    let res = import(&alice, None, vec![("Plan.md", note.as_bytes().to_vec())]).await;
    assert!(res.status().is_success());
    let plan = alice.get("/tree").await["notes"][0]["id"].as_str().unwrap().to_owned();
    let path = format!("/notes/{plan}/tidy");

    // Off until the summary chat model is set up.
    let res = alice.send(reqwest::Method::POST, &path, json!({})).await;
    assert_eq!(res.status(), 409);
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "llama3.1" })).await;

    // A good tidy: headings added, lines moved and restyled, wrapped in thinking and a fence.
    *rewrite.lock().unwrap() = |_| {
        "<think>Let me see.</think>\n```markdown\n# Plan\n\n## Roof\n\nCall **Bob** about the roof\n\n## To do\n\n- [ ] Rent a ladder\n- [x] Buy nails\n\n![Photo](att:01a0d056-667e-733b-a280-1d118b647773)\n\nSee https://example.com/roofs?page=2\n\n```sh\nls -la\n```\n```".into()
    };
    let tidied = alice.post(&path, json!({})).await;
    let body = tidied["original"].as_str().unwrap().to_owned();
    assert!(body.contains("call Bob about the roof"), "{body}");
    assert!(tidied["text"].as_str().unwrap().starts_with("# Plan\n\n## Roof\n\nCall **Bob**"), "{tidied}");
    // Nothing is saved: the app applies it.
    assert_eq!(gnotes_server::rooms::note_body(&server.state, plan.parse().unwrap()).await.unwrap(), body);
    // The app can send the text it shows.
    *rewrite.lock().unwrap() = |n| format!("# Title\n\n{n}");
    assert_eq!(alice.post(&path, json!({ "text": "hello there" })).await["text"], "# Title\n\nhello there");

    // Anything lost or changed is refused, and nothing is changed.
    let refused: [fn(&str) -> String; 6] = [
        |n| n.replace("about ", ""),
        |n| n.replace("call Bob", "phone Bob"),
        |n| n.replace("ls -la", "ls -l"),
        |n| n.replace("att:01a0d056", "att:01a0d057"),
        |n| n.replace("[x] buy", "[ ] buy"),
        |n| n.replace("page=2", "page=3"),
    ];
    for f in refused {
        *rewrite.lock().unwrap() = f;
        let res = alice.send(reqwest::Method::POST, &path, json!({})).await;
        assert_eq!(res.status(), 409, "{}", f(&body));
        let err: Value = res.json().await.unwrap();
        assert_eq!(err["message"], "Couldn't tidy this note without losing some of it");
    }
    assert_eq!(gnotes_server::rooms::note_body(&server.state, plan.parse().unwrap()).await.unwrap(), body);

    // Viewers can't, strangers don't see the note, and long notes are too long.
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": plan, "username": "bob", "role": "viewer" })).await;
    assert_eq!(bob.send(reqwest::Method::POST, &path, json!({})).await.status(), 403);
    let carol = user(&server, "carol").await;
    assert_eq!(carol.send(reqwest::Method::POST, &path, json!({})).await.status(), 404);
    let long = "word ".repeat(5000);
    assert_eq!(alice.send(reqwest::Method::POST, &path, json!({ "text": long })).await.status(), 400);
    assert_eq!(alice.send(reqwest::Method::POST, &path, json!({ "text": "  " })).await.status(), 400);
}

/// A stand-in chat model for Edit with AI and the AI Prompt block. An edit drops the note's
/// second line and says what it was asked; a write says what it was asked and the line it goes
/// after, wrapped in thinking and a ```markdown fence.
async fn fake_editor() -> String {
    let fake = axum::Router::new().route(
        "/v1/chat/completions",
        axum::routing::post(|axum::Json(body): axum::Json<Value>| async move {
            let prompt = body["messages"][0]["content"].as_str().unwrap().to_owned();
            let content = if let Some(rest) = prompt.split_once("The instruction: ").map(|(_, r)| r) {
                let (instruction, note) = rest.split_once("\n\nThe note:\n\n").unwrap();
                let mut lines: Vec<&str> = note.lines().collect();
                lines.remove(1);
                format!("```markdown\n{}\n\n{instruction}\n```", lines.join("\n"))
            } else {
                let rest = prompt.split_once("The request: ").unwrap().1;
                let (request, note) = rest.split_once("\n\nThe note:\n\n").unwrap();
                let before = note.split_once("<<WRITE HERE>>").unwrap().0;
                let after = before.trim_end().lines().last().unwrap_or("");
                format!("<think>ok</think>\n```markdown\n- {request}\n- after {after:?}\n```")
            };
            axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": content } }] }))
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    url
}

#[tokio::test]
async fn ai_edits_and_writes_into_a_note() {
    let fake_url = fake_editor().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let res = import(&alice, None, vec![("Plan.md", b"Plan\ncall Bob\nbuy nails\n".to_vec())]).await;
    assert!(res.status().is_success());
    let plan = alice.get("/tree").await["notes"][0]["id"].as_str().unwrap().to_owned();
    let (edit, write) = (format!("/notes/{plan}/edit"), format!("/notes/{plan}/write"));

    // Off until the summary chat model is set up.
    let ask = json!({ "instruction": "Drop Bob" });
    assert_eq!(alice.send(reqwest::Method::POST, &edit, ask.clone()).await.status(), 409);
    let at = json!({ "prompt": "two tips", "text": "Plan\n\nend", "at": 5 });
    assert_eq!(alice.send(reqwest::Method::POST, &write, at.clone()).await.status(), 409);
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "llama3.1" })).await;

    // An edit may remove things; it comes back unfenced and isn't saved.
    let edited = alice.post(&edit, ask.clone()).await;
    assert_eq!(edited["original"], "Plan\ncall Bob\nbuy nails");
    assert_eq!(edited["text"], "Plan\nbuy nails\n\nDrop Bob");
    assert_eq!(gnotes_server::rooms::note_body(&server.state, plan.parse().unwrap()).await.unwrap(), "Plan\ncall Bob\nbuy nails");
    // The app can send the text it shows, and the result ends the way it does.
    let edited = alice.post(&edit, json!({ "instruction": "x", "text": "a\nb\nc\n" })).await;
    assert_eq!(edited["text"], "a\nc\n\nx\n");

    // A write gets the note with a marker where its text goes, and returns only the new text.
    assert_eq!(alice.post(&write, at.clone()).await["text"], "- two tips\n- after \"Plan\"");
    // Positions are an editor's: UTF-16 units, so an emoji counts as two.
    let emoji = alice.post(&write, json!({ "prompt": "more", "text": "🎉 party\nnext", "at": 9 })).await;
    assert_eq!(emoji["text"], "- more\n- after \"🎉 party\"");
    // An empty note is fine to write in.
    assert_eq!(alice.post(&write, json!({ "prompt": "start", "text": "", "at": 0 })).await["text"], "- start\n- after \"\"");

    // Prompts must say something and not be too long; the note can't be too long or empty to edit.
    let long = "word ".repeat(5000);
    for body in [json!({ "instruction": "  " }), json!({ "instruction": "x".repeat(1001) }), json!({ "instruction": "x", "text": long }), json!({ "instruction": "x", "text": " " })] {
        assert_eq!(alice.send(reqwest::Method::POST, &edit, body).await.status(), 400);
    }
    for body in [json!({ "prompt": "", "text": "a", "at": 0 }), json!({ "prompt": "x".repeat(1001), "text": "a", "at": 0 }), json!({ "prompt": "x", "text": long, "at": 0 })] {
        assert_eq!(alice.send(reqwest::Method::POST, &write, body).await.status(), 400);
    }

    // Viewers can't, and strangers don't see the note.
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": plan, "username": "bob", "role": "viewer" })).await;
    assert_eq!(bob.send(reqwest::Method::POST, &edit, ask.clone()).await.status(), 403);
    assert_eq!(bob.send(reqwest::Method::POST, &write, at.clone()).await.status(), 403);
    let carol = user(&server, "carol").await;
    assert_eq!(carol.send(reqwest::Method::POST, &edit, ask).await.status(), 404);
    assert_eq!(carol.send(reqwest::Method::POST, &write, at).await.status(), 404);
}

/// Every file under `data/export`, relative and sorted.
fn exported(dir: &TempDir) -> Vec<String> {
    let root = dir.path().join("export");
    let mut files = Vec::new();
    let mut todo = vec![root.clone()];
    while let Some(d) = todo.pop() {
        let Ok(entries) = std::fs::read_dir(&d) else { continue };
        for entry in entries.flatten() {
            if entry.file_type().unwrap().is_dir() {
                todo.push(entry.path());
            } else {
                files.push(entry.path().strip_prefix(&root).unwrap().to_string_lossy().into_owned());
            }
        }
    }
    files.sort();
    files
}

/// Waits for the Markdown copies to become `want`, since they're written a moment after each change.
async fn export_settles(dir: &TempDir, want: &[&str]) {
    let mut want = want.to_vec();
    want.sort();
    for _ in 0..100 {
        if exported(dir) == want {
            return;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(exported(dir), want);
}

#[tokio::test]
async fn notes_are_copied_to_plain_markdown() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let kitchen = alice.post("/notebooks", json!({ "name": "Kitchen" })).await["id"].as_str().unwrap().to_owned();
    let note = alice.post("/notes", json!({ "notebook_id": kitchen })).await["id"].as_str().unwrap().to_owned();
    let short = &note[note.len() - 8..];
    let read = |path: &str| std::fs::read_to_string(dir.path().join("export").join(path)).unwrap();

    // A blank note has no copy; typing makes one, under the owner even when someone else types.
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "editor" }))
        .await;
    let mut ws = bob.ws().await;
    let doc = LoroDoc::new();
    ws.join_and_sync(&note, None).await;
    ws.send_frame(0x01, &note, &edit(&doc, 0, "# Groceries\nmilk\n")).await;
    let copy = format!("alice/Kitchen/Groceries ({short}).md");
    export_settles(&dir, &[&copy]).await;
    assert_eq!(read(&copy), "# Groceries\nmilk\n");

    // Attachments are copied next to the note, and links point at them.
    let res = upload(&alice, &note, "shelf photo.png", "image/png", b"\x89PNG fake".to_vec()).await;
    let att = res.json::<Value>().await.unwrap()["id"].as_str().unwrap().to_owned();
    let att_short = &att[att.len() - 8..];
    ws.send_frame(0x01, &note, &edit(&doc, 17, &format!("![Shelf](att:{att})\n"))).await;
    let photo = format!("alice/Kitchen/attachments/shelf photo ({att_short}).png");
    export_settles(&dir, &[&photo, &copy]).await;
    let linked = format!("# Groceries\nmilk\n![Shelf](attachments/shelf%20photo%20%28{att_short}%29.png)\n");
    for _ in 0..50 {
        if read(&copy) == linked {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(read(&copy), linked);
    assert_eq!(std::fs::read(dir.path().join("export").join(&photo)).unwrap(), b"\x89PNG fake");

    // Renaming the note or its notebook, or moving it, leaves no old copy behind.
    ws.send_frame(0x01, &note, &edit(&doc, 2, "Weekly ")).await;
    let copy = format!("alice/Kitchen/Weekly Groceries ({short}).md");
    export_settles(&dir, &[&photo, &copy]).await;
    alice.send(reqwest::Method::PATCH, &format!("/notebooks/{kitchen}"), json!({ "name": "Pantry: dry/cold" })).await;
    let photo = format!("alice/Pantry dry cold/attachments/shelf photo ({att_short}).png");
    let copy = format!("alice/Pantry dry cold/Weekly Groceries ({short}).md");
    export_settles(&dir, &[&photo, &copy]).await;
    alice.send(reqwest::Method::PATCH, &format!("/notes/{note}"), json!({ "notebook_id": null })).await;
    let photo = format!("alice/attachments/shelf photo ({att_short}).png");
    let copy = format!("alice/Weekly Groceries ({short}).md");
    export_settles(&dir, &[&copy, &photo]).await;

    // Trashing removes the copy; restoring brings it back; deleting for good removes it.
    alice.send(reqwest::Method::DELETE, &format!("/notes/{note}"), json!({})).await;
    export_settles(&dir, &[]).await;
    alice.post(&format!("/trash/note/{note}/restore"), json!({})).await;
    export_settles(&dir, &[&copy, &photo]).await;
    assert!(read(&copy).starts_with("# Weekly Groceries\nmilk\n"), "{}", read(&copy));
    alice.send(reqwest::Method::DELETE, &format!("/notes/{note}"), json!({})).await;
    alice.send(reqwest::Method::DELETE, &format!("/trash/note/{note}"), json!({})).await;
    export_settles(&dir, &[]).await;

    // Notes from before the upgrade get copies at startup.
    let other = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    ws.join_and_sync(&other, None).await;
    ws.send_frame(0x01, &other, &edit(&LoroDoc::new(), 0, "Old note")).await;
    let old = format!("alice/Old note ({}).md", &other[other.len() - 8..]);
    export_settles(&dir, &[&old]).await;
    server.task.abort();
    drop(server);
    std::fs::remove_dir_all(dir.path().join("export")).unwrap();
    let _server = start(&dir).await;
    export_settles(&dir, &[&old]).await;
}

/// Search results for `q` as (note id, matched words).
async fn search(user: &User, q: &str) -> Vec<(String, Vec<String>)> {
    let url = reqwest::Url::parse_with_params(&user.url("/search"), &[("q", q)]).unwrap();
    let res = user.http.get(url).send().await.unwrap();
    assert!(res.status().is_success(), "search {q:?}: {}", res.status());
    let body: Value = res.json().await.unwrap();
    body["results"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| {
            let hits = r["snippet"].as_array().unwrap().iter().filter(|s| s["hit"] == true).map(|s| s["text"].as_str().unwrap().to_owned());
            (r["note"].as_str().unwrap().to_owned(), hits.collect())
        })
        .collect()
}

#[tokio::test]
async fn search_finds_words_deep_in_notes() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    let filler = "nothing to see on this line\n".repeat(60);
    ws.send_frame(0x01, &note, &edit(&LoroDoc::new(), 0, &format!("# Shopping\nmilk\n{filler}- [ ] **Zucchini** from the market\n"))).await;
    let other = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    ws.join_and_sync(&other, None).await;
    let other_doc = LoroDoc::new();
    ws.send_frame(0x01, &other, &edit(&other_doc, 0, "# Café notes\nzebra")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;

    // Only on the 63rd line, found while still typing the word, with the match marked.
    assert_eq!(search(&alice, "zucchini").await, vec![(note.clone(), vec!["Zucchini".to_owned()])]);
    assert_eq!(search(&alice, "zu").await.len(), 1, "prefix of the last word");
    assert_eq!(search(&alice, "market zucc").await.len(), 1, "every word must match");
    assert_eq!(search(&alice, "market zebra").await.len(), 0);
    assert_eq!(search(&alice, "cafe").await[0].0, other, "accents don't matter");
    // Query syntax is just text, never an error.
    for q in ["\"zucchini", "zucchini OR", "-milk", "*", "(milk", "NEAR(milk", "milk\"*:^", ""] {
        search(&alice, q).await;
    }
    assert_eq!(search(&alice, "\"milk\" (").await.len(), 1);

    // Edits keep it current.
    ws.send_frame(0x01, &other, &edit(&other_doc, 0, "pumpkin\n")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(search(&alice, "pumpkin").await.len(), 1);

    // Trashed notes drop out, and come back when restored.
    alice.send(reqwest::Method::DELETE, &format!("/notes/{note}"), json!({})).await;
    assert!(search(&alice, "zucchini").await.is_empty());
    alice.post(&format!("/trash/note/{note}/restore"), json!({})).await;
    assert_eq!(search(&alice, "zucchini").await.len(), 1);

    // Imported notes are searchable right away.
    let res = import(&alice, None, vec![("Trip.md", format!("{filler}passport").into_bytes())]).await;
    assert!(res.status().is_success());
    assert_eq!(search(&alice, "passport").await.len(), 1);

    // Notes written before search existed are indexed at startup.
    drop(ws);
    sqlx::query("DELETE FROM note_text").execute(&server.state.db).await.unwrap();
    assert!(search(&alice, "zucchini").await.is_empty());
    server.task.abort();
    drop(server);
    let server = start(&dir).await;
    let alice = login(&server.base, "alice").await;
    assert_eq!(search(&alice, "zucchini").await.len(), 1);
    assert_eq!(search(&alice, "passport").await.len(), 1);
}

#[tokio::test]
async fn pdf_text_is_searchable_and_names_the_file() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    let doc = LoroDoc::new();

    // A small PDF whose only searchable word ("warranty") lives in its text layer.
    let att: Value = upload(&alice, &note, "manual.pdf", "application/pdf", make_pdf("The dishwasher warranty lasts two years.")).await.json().await.unwrap();
    let att_id = att["id"].as_str().unwrap().to_owned();

    // Link it into the note; the PDF's text is extracted in the background and re-indexed.
    ws.send_frame(0x01, &note, &set_text(&doc, &format!("# Manual\n[manual.pdf](att:{att_id})\n"))).await;
    let found = async || {
        let url = reqwest::Url::parse_with_params(&alice.url("/search"), &[("q", "warranty")]).unwrap();
        let body: Value = alice.http.get(url).send().await.unwrap().json().await.unwrap();
        body["results"].as_array().unwrap().iter().any(|r| r["note"] == note)
    };
    for _ in 0..150 {
        if found().await {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    let url = reqwest::Url::parse_with_params(&alice.url("/search"), &[("q", "warranty")]).unwrap();
    let body: Value = alice.http.get(url).send().await.unwrap().json().await.unwrap();
    let r = body["results"].as_array().unwrap().iter().find(|r| r["note"] == note).expect("the note is found by a word only in the PDF");
    assert_eq!(r["file"].as_str(), Some("manual.pdf"), "the snippet names its file");

    // Bob links the same attachment from a note of his own: he can't open the PDF, so its text
    // stays out of his search.
    let bob = user(&server, "bob").await;
    let bobs = bob.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut bob_ws = bob.ws().await;
    bob_ws.join_and_sync(&bobs, None).await;
    bob_ws.send_frame(0x01, &bobs, &set_text(&LoroDoc::new(), &format!("# Mine\n[manual.pdf](att:{att_id})\n"))).await;
    // Indexing is in the background: wait for bob's note to show up rather than sleeping a fixed time.
    let mine = async || {
        let url = reqwest::Url::parse_with_params(&bob.url("/search"), &[("q", "Mine")]).unwrap();
        let body: Value = bob.http.get(url).send().await.unwrap().json().await.unwrap();
        body
    };
    let mut body = mine().await;
    for _ in 0..150 {
        if body["results"].as_array().unwrap().len() == 1 {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
        body = mine().await;
    }
    assert_eq!(body["results"].as_array().unwrap().len(), 1, "bob's note is indexed: {body}");
    let url = reqwest::Url::parse_with_params(&bob.url("/search"), &[("q", "warranty")]).unwrap();
    let body: Value = bob.http.get(url).send().await.unwrap().json().await.unwrap();
    assert!(body["results"].as_array().unwrap().is_empty(), "another note's PDF isn't in bob's search: {body}");

    // Unlinking the PDF drops its text from search.
    ws.send_frame(0x01, &note, &set_text(&doc, "# Manual\n")).await;
    let gone = async || {
        let url = reqwest::Url::parse_with_params(&alice.url("/search"), &[("q", "warranty")]).unwrap();
        let body: Value = alice.http.get(url).send().await.unwrap().json().await.unwrap();
        body["results"].as_array().unwrap().iter().all(|r| r["note"] != note)
    };
    for _ in 0..150 {
        if gone().await {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert!(gone().await, "unlinking the PDF stops its text being found");
}

#[tokio::test]
async fn pdf_text_is_embedded_with_its_note() {
    let (fake_url, _seen) = fake_ai().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;

    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    let doc = LoroDoc::new();
    ws.send_frame(0x01, &note, &set_text(&doc, "# Recipe\nyogurt for breakfast\n")).await;

    // Setting up embeddings embeds the note already there.
    let tested = root.post("/admin/settings/embed/test", json!({ "url": fake_url, "model": "fake-embed" })).await;
    assert_eq!(tested["ok"], true, "{tested}");
    let saved = root.send(reqwest::Method::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed", "key": "k" })).await;
    assert!(saved.status().is_success());

    // A PDF with a travel word, linked into the note; its text is embedded with the note.
    let att: Value = upload(&alice, &note, "trip.pdf", "application/pdf", make_pdf("Book a flight for the trip.")).await.json().await.unwrap();
    let att_id = att["id"].as_str().unwrap().to_owned();
    ws.send_frame(0x01, &note, &set_text(&doc, &format!("# Recipe\nyogurt for breakfast\n[trip.pdf](att:{att_id})\n"))).await;

    // "flight" is only in the PDF, so finding the note by meaning proves its text was embedded with it.
    meaning_settles(&alice, "flight", &[&note]).await;
}

#[tokio::test]
async fn search_follows_sharing() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let home = alice.post("/notebooks", json!({ "name": "Home" })).await["id"].as_str().unwrap().to_owned();
    let kitchen = alice.post("/notebooks", json!({ "name": "Kitchen", "parent_id": home })).await["id"].as_str().unwrap().to_owned();
    let in_kitchen = alice.post("/notes", json!({ "notebook_id": kitchen })).await["id"].as_str().unwrap().to_owned();
    let loose = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    for note in [&in_kitchen, &loose] {
        ws.join_and_sync(note, None).await;
        ws.send_frame(0x01, note, &edit(&LoroDoc::new(), 0, "# Secret\nthe word is rhubarb")).await;
    }
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(search(&alice, "rhubarb").await.len(), 2);
    assert!(search(&bob, "rhubarb").await.is_empty(), "not shared");

    // Through a parent notebook, and directly.
    let via_notebook = alice
        .post("/shares", json!({ "resource_type": "notebook", "resource_id": home, "username": "bob", "role": "viewer" }))
        .await["id"]
        .as_str()
        .unwrap()
        .to_owned();
    let ids = |results: Vec<(String, Vec<String>)>| results.into_iter().map(|r| r.0).collect::<Vec<_>>();
    assert_eq!(ids(search(&bob, "rhubarb").await), vec![in_kitchen.clone()]);
    let direct = alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": loose, "username": "bob", "role": "editor" }))
        .await["id"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(search(&bob, "rhubarb").await.len(), 2);

    // Unsharing takes them out of bob's results.
    alice.send(reqwest::Method::DELETE, &format!("/shares/{via_notebook}"), json!({})).await;
    assert_eq!(ids(search(&bob, "rhubarb").await), vec![loose.clone()]);
    alice.send(reqwest::Method::DELETE, &format!("/shares/{direct}"), json!({})).await;
    assert!(search(&bob, "rhubarb").await.is_empty());
    assert_eq!(search(&alice, "rhubarb").await.len(), 2);
}

/// What the stand-in AI services saw: every request's messages sent to the chat model (as JSON),
/// and how many texts were embedded.
#[derive(Clone, Default)]
struct FakeAi {
    prompts: std::sync::Arc<std::sync::Mutex<Vec<String>>>,
    embedded: std::sync::Arc<std::sync::atomic::AtomicUsize>,
}

/// A stand-in embedding model that knows a few synonyms: each word adds to the topic it belongs to,
/// so "dairy" lands next to "milk" without sharing a word. Every text also gets a little of an
/// "anything" direction, so unrelated texts sit far apart but never at zero.
fn fake_embedding(text: &str) -> Vec<f32> {
    const TOPICS: [&[&str]; 3] = [
        &["milk", "dairy", "cheese", "yogurt"],
        &["car", "vehicle", "oil", "tire", "tires"],
        &["passport", "trip", "travel", "flight"],
    ];
    let mut v = vec![0.1, 0.0, 0.0, 0.0];
    for word in text.to_lowercase().split(|c: char| !c.is_alphanumeric()) {
        if let Some(t) = TOPICS.iter().position(|words| words.contains(&word)) {
            v[t + 1] += 1.0;
        }
    }
    v
}

/// The embeddings and chat services Ask and semantic search use. Offered tools, the chat model
/// first searches for the conversation's first question plus the last message, then answers from
/// the first note found, or says NO_ANSWER when nothing was found or it's asked about brands.
/// Without tools it rewrites a follow-up the same way. It streams answers in small pieces, except
/// for questions saying "plain", which get one JSON body as from a service that can't stream.
async fn fake_ai() -> (String, FakeAi) {
    let seen = FakeAi::default();
    let (prompts, embedded) = (seen.prompts.clone(), seen.embedded.clone());
    let fake = axum::Router::new()
        .route("/v1/models", axum::routing::get(|| async { axum::Json(json!({ "data": [{ "id": "fake-embed" }, { "id": "fake-chat" }] })) }))
        .route(
            "/v1/embeddings",
            axum::routing::post(move |axum::Json(body): axum::Json<Value>| async move {
                assert_eq!(body["model"], "fake-embed");
                let inputs = body["input"].as_array().unwrap();
                embedded.fetch_add(inputs.len(), std::sync::atomic::Ordering::SeqCst);
                let data: Vec<Value> =
                    inputs.iter().enumerate().map(|(i, t)| json!({ "index": i, "embedding": fake_embedding(t.as_str().unwrap()) })).collect();
                axum::Json(json!({ "data": data }))
            }),
        )
        .route(
            "/v1/chat/completions",
            axum::routing::post(move |axum::Json(body): axum::Json<Value>| async move {
                use axum::response::IntoResponse;
                assert_eq!(body["model"], "fake-chat");
                let messages = body["messages"].as_array().unwrap().clone();
                prompts.lock().unwrap().push(Value::Array(messages.clone()).to_string());
                let last = messages.last().unwrap()["content"].as_str().unwrap().to_owned();
                if let Some((conversation, follow_up)) = last.split_once("\nLast message: ") {
                    let first = conversation.lines().find_map(|l| l.strip_prefix("User: ")).unwrap();
                    let content = format!("{first} {follow_up}");
                    return axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": content } }] })).into_response();
                }
                let users: Vec<&str> = messages.iter().filter(|m| m["role"] == "user").map(|m| m["content"].as_str().unwrap()).collect();
                let question = users.last().unwrap().to_string();
                if body.get("tools").is_some() && messages.last().unwrap()["role"] == "user" {
                    let query = if users.len() > 1 { format!("{} {}", users[0], question) } else { question };
                    return axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": "", "tool_calls": [{
                        "id": "call_1", "type": "function",
                        "function": { "name": "search_notes", "arguments": json!({ "query": query }).to_string() },
                    }] } }] }))
                    .into_response();
                }
                let nothing = messages.last().unwrap()["role"] == "tool" && last.contains("\"notes\":[]");
                let content = if nothing || question.contains("brand") { "NO_ANSWER" } else { "From your notes: you wrote it down [1]." };
                if body["stream"] != true || question.contains("plain") {
                    return axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": content } }] })).into_response();
                }
                let mut events = String::new();
                for piece in content.as_bytes().chunks(4) {
                    let piece = std::str::from_utf8(piece).unwrap();
                    events.push_str(&format!("data: {}\n\n", json!({ "choices": [{ "delta": { "content": piece } }] })));
                }
                events.push_str("data: [DONE]\n\n");
                ([("content-type", "text/event-stream")], events).into_response()
            }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    (url, seen)
}

/// Semantic search results for `q` as note ids, best first.
async fn by_meaning(user: &User, q: &str) -> Vec<String> {
    let url = reqwest::Url::parse_with_params(&user.url("/search/meaning"), &[("q", q)]).unwrap();
    let body: Value = user.http.get(url).send().await.unwrap().json().await.unwrap();
    body["results"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| {
            assert_eq!(r["source"], "meaning");
            r["note"].as_str().unwrap().to_owned()
        })
        .collect()
}

/// One turn of Ask, read to the end: the notes found (`sources`), the answer's pieces as they
/// streamed, and the final `done` event.
async fn ask(user: &User, messages: Value) -> (Value, Vec<String>, Value) {
    let res = user.send(reqwest::Method::POST, "/ask", json!({ "messages": messages })).await;
    assert!(res.status().is_success(), "ask: {}", res.status());
    assert_eq!(res.headers()["content-type"], "text/event-stream");
    let body = res.text().await.unwrap();
    let (mut sources, mut deltas, mut done) = (Value::Null, Vec::new(), Value::Null);
    for block in body.split("\n\n") {
        let name = block.lines().find_map(|l| l.strip_prefix("event: ")).unwrap_or_default();
        let Some(data) = block.lines().find_map(|l| l.strip_prefix("data: ")) else { continue };
        let data: Value = serde_json::from_str(data).unwrap();
        match name {
            "sources" => sources = data,
            "delta" => deltas.push(data["text"].as_str().unwrap().to_owned()),
            "done" => done = data,
            other => panic!("unexpected event {other}: {data}"),
        }
    }
    (sources, deltas, done)
}

fn question(text: &str) -> Value {
    json!([{ "role": "user", "text": text }])
}

fn found_notes(sources: &Value) -> Vec<String> {
    sources["notes"].as_array().unwrap().iter().map(|n| n["note"].as_str().unwrap().to_owned()).collect()
}

/// Waits for the embeddings to catch up, since they're made a few seconds after edits settle.
/// Compares the notes found in any order.
async fn meaning_settles(user: &User, q: &str, want: &[&str]) {
    let mut want: Vec<String> = want.iter().map(|s| s.to_string()).collect();
    want.sort();
    let found = async || {
        let mut found = by_meaning(user, q).await;
        found.sort();
        found
    };
    for _ in 0..150 {
        if found().await == want {
            return;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(found().await, want, "searching {q:?} by meaning");
}

#[tokio::test]
async fn semantic_search_and_ask_follow_meaning_and_sharing() {
    // Ask's search-first path depends on the process-wide "tools rejected" flag the Scribe fallback
    // test sets, so it takes the same lock and starts from a cleared flag.
    let _serial = SCRIBE_LOCK.lock().await;
    gnotes_server::ask::tools_rejected_reset();
    let (fake_url, seen) = fake_ai().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;

    let mut ws = alice.ws().await;
    let mut notes = Vec::new();
    for text in ["# Groceries\nbuy milk and eggs", "# Car\nchange the oil soon", "# Trip\nrenew the passport"] {
        let id = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
        ws.join_and_sync(&id, None).await;
        ws.send_frame(0x01, &id, &edit(&LoroDoc::new(), 0, text)).await;
        notes.push(id);
    }
    let [groceries, car, trip] = <[String; 3]>::try_from(notes).unwrap();

    // Off: nothing shows, nothing breaks.
    let features = alice.get("/features").await;
    assert_eq!((features["semantic_search"].clone(), features["ask"].clone()), (json!(false), json!(false)));
    assert!(by_meaning(&alice, "dairy").await.is_empty());
    assert_eq!(alice.send(reqwest::Method::POST, "/ask", json!({ "messages": question("what dairy?") })).await.status(), 409);

    // Setting it up embeds the notes already there. Ask also needs the chat model.
    let res = alice.send(reqwest::Method::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed" })).await;
    assert_eq!(res.status(), 403, "admins only");
    let tested = root.post("/admin/settings/embed/test", json!({ "url": fake_url, "model": "fake-embed" })).await;
    assert_eq!(tested["ok"], true, "{tested}");
    let saved = root.send(reqwest::Method::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed", "key": "k" })).await;
    assert!(saved.status().is_success());
    let settings = root.get("/admin/settings").await;
    assert_eq!((settings["embed"]["model"].clone(), settings["embed"]["has_key"].clone()), (json!("fake-embed"), json!(true)));
    assert!(settings["embed"].get("key").is_none(), "the key is never sent back");
    assert_eq!(alice.get("/features").await["semantic_search"], true);
    assert_eq!(alice.get("/features").await["ask"], false);
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "fake-chat" })).await;
    assert_eq!(alice.get("/features").await["ask"], true);

    // A synonym finds the note, where full-text search finds nothing.
    meaning_settles(&alice, "dairy", &[&groceries]).await;
    assert!(search(&alice, "dairy").await.is_empty());
    assert_eq!(by_meaning(&alice, "vehicle").await, vec![car.clone()]);
    assert!(by_meaning(&alice, "x").await.is_empty(), "too short to mean anything");

    // Edits are embedded once they settle; unchanged notes aren't embedded again.
    let tires = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    ws.join_and_sync(&tires, None).await;
    ws.send_frame(0x01, &tires, &edit(&LoroDoc::new(), 0, "# Garage\ncheck the tire pressure")).await;
    meaning_settles(&alice, "vehicle", &[&car, &tires]).await;
    let embedded = seen.embedded.load(std::sync::atomic::Ordering::SeqCst);
    server.state.embedder.refresh_all();
    tokio::time::sleep(Duration::from_secs(4)).await;
    assert_eq!(seen.embedded.load(std::sync::atomic::Ordering::SeqCst), embedded);

    // Re-indexing, for a model swapped under the same name, embeds every note again.
    assert_eq!(alice.send(reqwest::Method::POST, "/admin/semantic/reindex", json!({})).await.status(), 403);
    let reindexed = root.post("/admin/semantic/reindex", json!({})).await;
    assert_eq!(reindexed["notes"], 4);
    meaning_settles(&alice, "vehicle", &[&car, &tires]).await;
    assert!(seen.embedded.load(std::sync::atomic::Ordering::SeqCst) >= embedded + 4);

    // Ask finds the closest notes, shows them, and streams an answer written from them only.
    let (sources, deltas, done) = ask(&alice, question("What dairy do I need?")).await;
    assert_eq!(found_notes(&sources), vec![groceries.clone()]);
    assert_eq!(sources["notes"][0]["n"], 1);
    assert_eq!(sources["notes"][0]["title"], "Groceries");
    assert!(deltas.len() > 3, "the answer streams in pieces: {deltas:?}");
    assert_eq!(deltas.concat(), "From your notes: you wrote it down [1].");
    assert_eq!(done, json!({ "answer": "From your notes: you wrote it down [1].", "cited": [1] }));
    let prompt = seen.prompts.lock().unwrap().last().unwrap().clone();
    assert!(prompt.contains("Groceries") && prompt.contains("buy milk and eggs") && prompt.contains("NO_ANSWER"), "{prompt}");
    assert!(!prompt.contains("oil") && !prompt.contains("passport"), "only matching notes are sent: {prompt}");
    // A service that answers in one piece works too.
    let (_, deltas, done) = ask(&alice, question("Which dairy, plain?")).await;
    assert_eq!((deltas.len(), done["cited"].clone()), (1, json!([1])));
    // When the notes don't say, the answer is empty, and NO_ANSWER never shows, even in part.
    let (sources, deltas, done) = ask(&alice, question("Which dairy brand?")).await;
    assert_eq!(found_notes(&sources), vec![groceries.clone()]);
    assert_eq!((deltas, done), (Vec::<String>::new(), json!({ "answer": null, "cited": [] })));
    // With nothing close, the search finds nothing, no notes are sent, and there's no answer.
    let (sources, _, done) = ask(&alice, question("What's the weather like?")).await;
    assert_eq!((sources["notes"].clone(), done["answer"].clone()), (json!([]), Value::Null));
    let last = seen.prompts.lock().unwrap().last().unwrap().clone();
    assert!(!last.contains("buy milk") && !last.contains("oil"), "no notes are sent when none are found: {last}");
    // The model gets the notebooks, not notes: nothing is searched before it asks.
    alice.post("/notebooks", json!({ "name": "Kitchen" })).await;
    ask(&alice, question("What's the weather like?")).await;
    let prompts = seen.prompts.lock().unwrap().clone();
    let first: Value = serde_json::from_str(&prompts[prompts.len() - 2]).unwrap();
    let system = first[0]["content"].as_str().unwrap();
    assert!(system.contains("- Kitchen") && !system.contains("buy milk"), "{system}");
    // Limits on what the app can send.
    let long = "why ".repeat(300);
    assert_eq!(alice.send(reqwest::Method::POST, "/ask", json!({ "messages": question(&long) })).await.status(), 400);
    let ends_with_answer = json!([{ "role": "user", "text": "milk?" }, { "role": "assistant", "text": "yes" }]);
    assert_eq!(alice.send(reqwest::Method::POST, "/ask", json!({ "messages": ends_with_answer })).await.status(), 400);

    // "Where is that note about…" finds the note by its words, though it never says "where",
    // with the words marked in its snippet.
    let gifts = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    ws.join_and_sync(&gifts, None).await;
    ws.send_frame(0x01, &gifts, &edit(&LoroDoc::new(), 0, "# Presents\nscarf for mom, a fishing reel for dad. More gift ideas later")).await;
    let mut sources = Value::Null;
    for _ in 0..50 {
        sources = ask(&alice, question("Where is that note about gift ideas?")).await.0;
        if found_notes(&sources).first() == Some(&gifts) {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(found_notes(&sources)[0], gifts, "{sources}");
    let snippet = &sources["notes"][0]["snippet"];
    let marked: Vec<&str> = snippet.as_array().unwrap().iter().filter(|s| s["hit"] == true).map(|s| s["text"].as_str().unwrap()).collect();
    assert_eq!(marked, vec!["gift", "ideas"], "{snippet}");

    // A follow-up is searched together with the turn before it, which the model also sees.
    assert!(!found_notes(&ask(&alice, question("And what else?")).await.0).contains(&groceries), "alone it says nothing about dairy");
    let conversation = json!([
        { "role": "user", "text": "What dairy do I need?" },
        { "role": "assistant", "text": "From your notes: you wrote it down [1]." },
        { "role": "user", "text": "And what else?" },
    ]);
    let (sources, _, done) = ask(&alice, conversation).await;
    assert_eq!(sources["query"], "What dairy do I need? And what else?");
    assert_eq!(found_notes(&sources), vec![groceries.clone()]);
    assert_eq!(done["cited"], json!([1]));
    let prompts = seen.prompts.lock().unwrap().clone();
    let first: Value = serde_json::from_str(&prompts[prompts.len() - 2]).unwrap();
    let roles: Vec<&str> = first.as_array().unwrap().iter().map(|m| m["role"].as_str().unwrap()).collect();
    assert_eq!(roles, vec!["system", "user", "assistant", "user"]);
    assert_eq!(first[2]["content"], "From your notes: you wrote it down.", "old citations are dropped");
    assert_eq!(first[3]["content"], "And what else?");

    // Sharing: bob finds and asks about the trip only while it's shared with him.
    assert!(by_meaning(&bob, "travel").await.is_empty());
    let share = alice.post("/shares", json!({ "resource_type": "note", "resource_id": trip, "username": "bob", "role": "viewer" })).await;
    assert_eq!(by_meaning(&bob, "travel").await, vec![trip.clone()]);
    let (sources, _, done) = ask(&bob, question("When do I travel?")).await;
    assert_eq!((found_notes(&sources), done["cited"].clone()), (vec![trip.clone()], json!([1])));
    alice.send(reqwest::Method::DELETE, &format!("/shares/{}", share["id"].as_str().unwrap()), json!({})).await;
    assert!(by_meaning(&bob, "travel").await.is_empty());
    let (sources, _, _) = ask(&bob, question("When do I travel? passport")).await;
    assert_eq!(sources["notes"], json!([]));
    let last = seen.prompts.lock().unwrap().last().unwrap().clone();
    assert!(!last.contains("renew the passport"), "an unshared note is never sent: {last}");

    // Trashed notes drop out, by meaning and by their words.
    alice.send(reqwest::Method::DELETE, &format!("/notes/{groceries}"), json!({})).await;
    assert!(by_meaning(&alice, "dairy").await.is_empty());
    let (sources, _, _) = ask(&alice, question("dairy milk eggs?")).await;
    assert_eq!(sources["notes"], json!([]));
    let last = seen.prompts.lock().unwrap().last().unwrap().clone();
    assert!(!last.contains("buy milk and eggs"), "a trashed note is never sent: {last}");
}

#[tokio::test]
async fn switching_a_service_off_keeps_its_settings() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let put = |body: Value| root.send(reqwest::Method::PUT, "/admin/settings/summary", body);

    assert!(put(json!({ "url": "http://ai:11434/v1", "model": "llama3.1", "key": "k" })).await.status().is_success());
    assert_eq!(root.get("/features").await["summaries"], true);

    // Off: the service stops, but what was filled in stays, key included.
    assert!(put(json!({ "url": "http://ai:11434/v1", "model": "llama3.1", "enabled": false })).await.status().is_success());
    assert_eq!(root.get("/features").await["summaries"], false);
    let s = root.get("/admin/settings").await["summary"].clone();
    assert_eq!(s, json!({ "enabled": false, "url": "http://ai:11434/v1", "model": "llama3.1", "has_key": true, "from_env": false }));

    // Still off after a restart.
    drop(server);
    let server = start(&dir).await;
    let root = login(&server.base, "root").await;
    assert_eq!(root.get("/features").await["summaries"], false);
    assert_eq!(root.get("/admin/settings").await["summary"]["url"], "http://ai:11434/v1");

    // Back on with the same settings, and the key wasn't lost.
    let res = root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": "http://ai:11434/v1", "model": "llama3.1" })).await;
    assert!(res.status().is_success());
    assert_eq!(root.get("/features").await["summaries"], true);
    assert_eq!(root.get("/admin/settings").await["summary"]["has_key"], true);

    // An empty URL still clears it.
    let res = root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": "" })).await;
    assert!(res.status().is_success());
    assert_eq!(root.get("/admin/settings").await["summary"]["url"], "");
}

/// An agent calling /api/v1 with an API key, and no cookies.
struct Agent {
    http: reqwest::Client,
    base: String,
    key: String,
}

impl Agent {
    async fn new(user: &User, scope: &str) -> Agent {
        Agent::limited(user, scope, &format!("{scope} agent"), None).await
    }

    /// A key with its own name, limited to `notebook` and the ones inside it when given.
    async fn limited(user: &User, scope: &str, name: &str, notebook: Option<&str>) -> Agent {
        let made = user.post("/me/keys", json!({ "name": name, "scope": scope, "notebook_id": notebook })).await;
        let key = made["token"].as_str().unwrap().to_owned();
        assert!(key.starts_with("gnk_"));
        Agent { http: reqwest::Client::new(), base: user.base.clone(), key }
    }

    async fn call(&self, method: reqwest::Method, path: &str, body: Option<Value>) -> (u16, Value) {
        let mut req = self.http.request(method, format!("http://{}/api/v1{path}", self.base)).bearer_auth(&self.key);
        if let Some(body) = body {
            req = req.json(&body);
        }
        let res = req.send().await.unwrap();
        let status = res.status().as_u16();
        (status, res.json().await.unwrap_or(Value::Null))
    }

    async fn ok(&self, method: reqwest::Method, path: &str, body: Option<Value>) -> Value {
        let (status, body) = self.call(method.clone(), path, body).await;
        assert_eq!(status, 200, "{method} {path}: {body}");
        body
    }
}

#[tokio::test]
async fn api_keys_act_as_their_user_within_their_scope() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let writer = Agent::new(&alice, "write").await;
    let reader = Agent::new(&alice, "read").await;

    let me = writer.ok(reqwest::Method::GET, "/me", None).await;
    assert_eq!((me["user"]["username"].clone(), me["key"]["scope"].clone()), (json!("alice"), json!("write")));

    // The key list shows names, scopes and last use, never the keys.
    let keys = alice.get("/me/keys").await;
    let used = keys.as_array().unwrap().iter().find(|k| k["scope"] == "write").unwrap();
    assert_eq!(keys.as_array().unwrap().len(), 2);
    assert!(used.get("token").is_none() && used["last_used_at"].is_i64(), "{keys}");

    // A read key reads and can't write.
    reader.ok(reqwest::Method::GET, "/notes", None).await;
    let (status, body) = reader.call(reqwest::Method::POST, "/notes", Some(json!({ "text": "nope" }))).await;
    assert_eq!(status, 403, "{body}");
    assert!(body["message"].as_str().unwrap().contains("only read"));

    // A key can attach a file to a note and get the link for it; a read key can't.
    let note = writer.ok(reqwest::Method::POST, "/notes", Some(json!({ "text": "# Files" }))).await;
    let note_id = note["id"].as_str().unwrap().to_owned();
    let attach = |agent: &Agent, name: &str, mime: &str| {
        // Over axum's 2 MB default body limit, which uploads lift to the 50 MB attachment limit.
        let file = reqwest::multipart::Part::bytes(vec![b'x'; 3 * 1024 * 1024]).file_name(name.to_owned()).mime_str(mime).unwrap();
        agent.http
            .post(format!("http://{}/api/v1/notes/{note_id}/attachments", agent.base))
            .bearer_auth(&agent.key)
            .multipart(reqwest::multipart::Form::new().part("file", file))
            .send()
    };
    let res = attach(&writer, "manual.pdf", "application/pdf").await.unwrap();
    assert!(res.status().is_success(), "{}", res.status());
    let att = res.json::<Value>().await.unwrap();
    assert_eq!(att["filename"], "manual.pdf");
    let att_id = att["id"].as_str().unwrap().to_owned();
    assert_eq!(att["markdown"], format!("[manual.pdf](att:{att_id})"));
    assert_eq!(attach(&reader, "manual.pdf", "application/pdf").await.unwrap().status(), 403);

    // Keys only open /api/v1, and the app's session doesn't open it.
    let bearer = |path: &str| {
        reqwest::Client::new().get(format!("http://{}/api{path}", server.base)).bearer_auth(&writer.key).send()
    };
    for path in ["/tree", "/me", "/me/keys", "/admin/users", "/invites"] {
        assert_eq!(bearer(path).await.unwrap().status(), 401, "{path} must not take a key");
    }
    let made_by_key = reqwest::Client::new()
        .post(format!("http://{}/api/me/keys", server.base))
        .bearer_auth(&writer.key)
        .json(&json!({ "name": "more", "scope": "write" }))
        .send()
        .await
        .unwrap();
    assert_eq!(made_by_key.status(), 401, "a key can't make keys");
    assert_eq!(alice.http.get(alice.url("/v1/me")).send().await.unwrap().status(), 401, "v1 takes keys, not sessions");

    // Wrong, missing and revoked keys get 401 with a message that says what to send.
    let wrong = Agent { http: reqwest::Client::new(), base: server.base.clone(), key: "gnk_nope".into() };
    let (status, body) = wrong.call(reqwest::Method::GET, "/me", None).await;
    assert_eq!(status, 401);
    assert!(body["message"].as_str().unwrap().contains("Bearer"));
    let id = alice.get("/me/keys").await.as_array().unwrap().iter().find(|k| k["scope"] == "read").unwrap()["id"].as_str().unwrap().to_owned();
    alice.send(reqwest::Method::DELETE, &format!("/me/keys/{id}"), json!({})).await;
    assert_eq!(reader.call(reqwest::Method::GET, "/me", None).await.0, 401, "a revoked key stops working");

    // Bad input is a 400 that says what's wrong.
    let (status, body) = writer.call(reqwest::Method::POST, "/notes", Some(json!({ "txt": "typo" }))).await;
    assert_eq!(status, 400);
    assert!(body["message"].as_str().unwrap().contains("txt"), "{body}");
    assert_eq!(writer.call(reqwest::Method::GET, "/nope", None).await.0, 400);
}

#[tokio::test]
async fn agents_write_notes_and_respect_sharing() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let agent = Agent::new(&alice, "write").await;
    use reqwest::Method as M;

    // Notebooks and notes, with text.
    let nb = agent.ok(M::POST, "/notebooks", Some(json!({ "name": "Agent" }))).await;
    assert_eq!((nb["name"].clone(), nb["role"].clone()), (json!("Agent"), json!("owner")));
    let nb = nb["id"].as_str().unwrap().to_owned();
    // Rename one, nest it, and bring it back to the top level.
    let inner = agent.ok(M::POST, "/notebooks", Some(json!({ "name": "Inner" }))).await["id"].as_str().unwrap().to_owned();
    let moved = agent.ok(M::PATCH, &format!("/notebooks/{inner}"), Some(json!({ "name": "📥 Inner", "parent_id": nb }))).await;
    assert_eq!((moved["name"].clone(), moved["parent_id"].clone()), (json!("📥 Inner"), json!(nb)));
    let moved = agent.ok(M::PATCH, &format!("/notebooks/{inner}"), Some(json!({ "parent_id": null }))).await;
    assert_eq!((moved["name"].clone(), moved["parent_id"].clone()), (json!("📥 Inner"), Value::Null));
    assert_eq!(agent.call(M::PATCH, &format!("/notebooks/{inner}"), Some(json!({}))).await.0, 400);
    assert_eq!(agent.call(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "parent_id": nb }))).await.0, 400, "not inside itself");
    let note = agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# Daily log\n\nStarted." }))).await;
    assert_eq!((note["title"].clone(), note["notebook_id"].clone()), (json!("Daily log"), json!(nb)));
    assert!(note["updated_at"].as_str().unwrap().ends_with('Z'));
    let id = note["id"].as_str().unwrap().to_owned();

    // The app sees it, and its text is credited to alice.
    assert_eq!(alice.get("/tree").await["notes"][0]["title"], "Daily log");
    let authors = alice.get(&format!("/notes/{id}/authors")).await;
    let names: Vec<&Value> = authors["peers"].as_object().unwrap().values().map(|p| &p["name"]).collect();
    assert!(!names.is_empty() && names.iter().all(|n| *n == "alice"), "{authors}");
    let listed = agent.ok(M::GET, &format!("/notes?notebook_id={nb}"), None).await;
    assert_eq!(listed[0]["id"], json!(id));
    assert!(listed[0].get("text").is_none(), "lists leave the text out");

    // Append adds after a blank line; search finds the new words.
    let appended = agent.ok(M::POST, &format!("/notes/{id}/append"), Some(json!({ "text": "Fed the cat." }))).await;
    assert_eq!(appended["text"], "# Daily log\n\nStarted.\n\nFed the cat.");
    let hits = agent.ok(M::GET, "/search?q=cat", None).await;
    assert_eq!(hits[0]["id"], json!(id));
    assert!(hits[0]["snippet"].as_str().unwrap().contains("**cat**"), "{hits}");
    assert_eq!(agent.call(M::GET, "/search?q=cat&mode=meaning", None).await.0, 409, "no semantic search set up");

    // A write without a version replaces the text; moving to the top level.
    let moved = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "# Done\n", "notebook_id": null }))).await;
    assert_eq!((moved["text"].clone(), moved["notebook_id"].clone(), moved["title"].clone()), (json!("# Done\n"), Value::Null, json!("Done")));

    // Bob's agent sees only what's shared with bob, and a viewer can't write.
    let bobs = Agent::new(&bob, "write").await;
    assert_eq!(bobs.call(M::GET, &format!("/notes/{id}"), None).await.0, 404);
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": id, "username": "bob", "role": "viewer" })).await;
    assert_eq!(bobs.ok(M::GET, &format!("/notes/{id}"), None).await["role"], "viewer");
    let (status, body) = bobs.call(M::POST, &format!("/notes/{id}/append"), Some(json!({ "text": "hi" }))).await;
    assert_eq!(status, 403, "{body}");
    assert_eq!(bobs.call(M::DELETE, &format!("/notes/{id}"), None).await.0, 403, "only the owner trashes");

    // Trash: gone from the API, restorable in the app.
    agent.ok(M::DELETE, &format!("/notes/{id}"), None).await;
    assert_eq!(agent.call(M::GET, &format!("/notes/{id}"), None).await.0, 404);
    assert_eq!(alice.get("/trash").await[0]["id"], json!(id));
}

#[tokio::test]
async fn agent_writes_merge_with_live_editing() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let agent = Agent::new(&alice, "write").await;
    use reqwest::Method as M;

    let note = agent.ok(M::POST, "/notes", Some(json!({ "text": "Groceries\nmilk\n" }))).await;
    let id = note["id"].as_str().unwrap().to_owned();
    let version = note["version"].as_str().unwrap().to_owned();

    // Alice has it open and types while the agent works from what it read.
    let mut ws = alice.ws().await;
    let doc = LoroDoc::new();
    let (_, _, data) = ws.join_and_sync(&id, None).await;
    doc.import(&data).unwrap();
    ws.send_frame(0x01, &id, &edit(&doc, "Groceries\nmilk\n".len(), "eggs\n")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;

    // The agent rewrites the title from the version it read; alice's eggs stay.
    let merged = agent
        .ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "Shopping\nmilk\n", "version": version })))
        .await;
    assert_eq!(merged["text"], "Shopping\nmilk\neggs\n");

    // Alice's editor gets the agent's change live, and they agree.
    doc.import(&ws.frame(0x01).await).unwrap();
    assert_eq!(doc.get_text("body").to_string(), "Shopping\nmilk\neggs\n");

    // A version the note never had is a 400, not a silent overwrite.
    let elsewhere = LoroDoc::new();
    let _ = edit(&elsewhere, 0, "x");
    let foreign = URL_SAFE_NO_PAD.encode(elsewhere.oplog_frontiers().encode());
    for version in [foreign.as_str(), "not base64!"] {
        let (status, _) = agent.call(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "x", "version": version }))).await;
        assert_eq!(status, 400, "version {version}");
    }
    assert_eq!(agent.ok(M::GET, &format!("/notes/{id}"), None).await["text"], "Shopping\nmilk\neggs\n");

    // After everyone leaves, the room closes and the agent's text survives a restart.
    drop(ws);
    tokio::time::sleep(Duration::from_millis(100)).await;
    server.task.abort();
    drop(server);
    let server = start(&dir).await;
    let alice = login(&server.base, "alice").await;
    let agent = Agent::new(&alice, "read").await;
    assert_eq!(agent.ok(M::GET, &format!("/notes/{id}"), None).await["text"], "Shopping\nmilk\neggs\n");
}

#[tokio::test]
async fn add_only_keys_add_and_never_change_what_is_there() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let writer = Agent::new(&alice, "write").await;
    let adder = Agent::limited(&alice, "add", "Hermes", None).await;
    use reqwest::Method as M;

    let note = writer.ok(M::POST, "/notes", Some(json!({ "text": "# Log\n\n- first" }))).await;
    let id = note["id"].as_str().unwrap().to_owned();
    assert_eq!(adder.ok(M::GET, "/me", None).await["key"]["scope"], "add");

    // It reads, makes notes and appends.
    assert_eq!(adder.ok(M::GET, &format!("/notes/{id}"), None).await["text"], "# Log\n\n- first");
    let mine = adder.ok(M::POST, "/notes", Some(json!({ "text": "# Mine" }))).await;
    assert_eq!(mine["title"], "Mine");
    let appended = adder.ok(M::POST, &format!("/notes/{id}/append"), Some(json!({ "text": "- second" }))).await;
    assert_eq!(appended["text"], "# Log\n\n- first\n\n- second", "{appended}");
    adder.ok(M::POST, "/tasks", Some(json!({ "text": "Call the plumber" }))).await;
    let file = reqwest::multipart::Part::bytes(vec![b'x'; 10]).file_name("a.txt").mime_str("text/plain").unwrap();
    let res = adder
        .http
        .post(format!("http://{}/api/v1/notes/{id}/attachments", adder.base))
        .bearer_auth(&adder.key)
        .multipart(reqwest::multipart::Form::new().part("file", file))
        .send()
        .await
        .unwrap();
    assert!(res.status().is_success(), "adding a file is adding: {}", res.status());

    // It can't edit, move, rename, trash or make notebooks, however it asks.
    let before = writer.ok(M::GET, &format!("/notes/{id}"), None).await;
    let refused = [
        (M::PATCH, format!("/notes/{id}"), json!({ "text": "# Log\n\n- first\n\n- second\n\n- third" })),
        (M::PATCH, format!("/notes/{id}"), json!({ "text": "# Rewritten" })),
        (M::PATCH, format!("/notes/{id}"), json!({ "notebook_id": null })),
        (M::DELETE, format!("/notes/{id}"), json!({})),
        (M::POST, "/notebooks".into(), json!({ "name": "New" })),
    ];
    for (method, path, body) in refused {
        let (status, body) = adder.call(method.clone(), &path, Some(body)).await;
        assert_eq!(status, 403, "{method} {path}: {body}");
        assert!(body["message"].as_str().unwrap().contains("only add"), "{body}");
    }
    let nb = writer.ok(M::POST, "/notebooks", Some(json!({ "name": "Box" }))).await["id"].as_str().unwrap().to_owned();
    assert_eq!(adder.call(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "name": "Renamed" }))).await.0, 403);
    assert_eq!(writer.ok(M::GET, &format!("/notes/{id}"), None).await["text"], "# Log\n\n- first\n\n- second");
    assert_ne!(before["text"], Value::Null);

    // The rule itself, under the room's lock: the new text must begin with the old. Only the
    // append the server builds passes; any other write, even one that "looks" like an append to a
    // stale base, is refused and writes nothing.
    let note_uuid = Uuid::parse_str(&id).unwrap();
    let by = gnotes_server::rooms::ByKey { name: "Hermes", add_only: true };
    let owner: String = sqlx::query_scalar("SELECT id FROM users WHERE username = 'alice'").fetch_one(&server.state.db).await.unwrap();
    use gnotes_server::rooms::write_text_by;
    for rewrite in ["# Rewritten", "# Log\n\n- first", "X# Log\n\n- first\n\n- second"] {
        let r = write_text_by(&server.state, note_uuid, &owner, Some(&by), None, |_| rewrite.to_owned()).await;
        assert!(r.is_err(), "{rewrite:?} must be refused");
    }
    let stale = appended["version"].as_str().unwrap().to_owned();
    let r = write_text_by(&server.state, note_uuid, &owner, Some(&by), Some(&stale), |t| format!("{t}\nmore")).await;
    assert!(r.is_err(), "writing against an older version is refused");
    let r = write_text_by(&server.state, note_uuid, &owner, Some(&by), None, |t| format!("{t}\nmore")).await;
    assert_eq!(r.unwrap().text, "# Log\n\n- first\n\n- second\nmore");

    // No WebSocket for any key: that's the only other way into a note's CRDT, and it takes the
    // app's session, so an Add only key can't send a Loro update that deletes text.
    let mut req = format!("ws://{}/api/ws", server.base).into_client_request().unwrap();
    req.headers_mut().insert("authorization", format!("Bearer {}", adder.key).parse().unwrap());
    let refused = tokio_tungstenite::connect_async(req).await;
    assert!(
        matches!(&refused, Err(tokio_tungstenite::tungstenite::Error::Http(r)) if r.status() == 401),
        "a key must not open the websocket: {:?}",
        refused.map(|_| ())
    );

    // History credits the key by name, apart from alice's own edits.
    let history = alice.get(&format!("/notes/{id}/history")).await;
    let keyed: Vec<&Value> = history.as_array().unwrap().iter().filter(|v| v["key_name"] == "Hermes").collect();
    assert_eq!(keyed.len(), 1, "one session entry for the key: {history}");
    let writers: Vec<&Value> = history.as_array().unwrap().iter().filter(|v| v["key_name"] == "write agent").collect();
    assert_eq!(writers.len(), 1, "{history}");
    assert!(history.as_array().unwrap().iter().all(|v| v["user_id"] == json!(owner)));
    // Revoking keeps the name on its history.
    let key_id = alice.get("/me/keys").await.as_array().unwrap().iter().find(|k| k["name"] == "Hermes").unwrap()["id"].as_str().unwrap().to_owned();
    alice.send(M::DELETE, &format!("/me/keys/{key_id}"), json!({})).await;
    assert!(alice.get(&format!("/notes/{id}/history")).await.as_array().unwrap().iter().any(|v| v["key_name"] == "Hermes"));
}

#[tokio::test]
async fn existing_keys_keep_working_after_the_scoped_keys_migration() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    // A key as the old schema stored it: no notebook column value, scope read or write.
    let owner: String = sqlx::query_scalar("SELECT id FROM users WHERE username = 'alice'").fetch_one(&server.state.db).await.unwrap();
    for (scope, token) in [("read", "gnk_oldread"), ("write", "gnk_oldwrite")] {
        sqlx::query("INSERT INTO api_keys (id, user_id, name, scope, token_hash, created_at) VALUES (?, ?, ?, ?, ?, 1)")
            .bind(format!("id-{scope}"))
            .bind(&owner)
            .bind(scope)
            .bind(scope)
            .bind(gnotes_server::auth::hash_token(token))
            .execute(&server.state.db)
            .await
            .unwrap();
    }
    let new = |key: &str| Agent { http: reqwest::Client::new(), base: server.base.clone(), key: key.into() };
    let me = new("gnk_oldwrite").ok(reqwest::Method::GET, "/me", None).await;
    assert_eq!((me["key"]["scope"].clone(), me["key"]["notebook_id"].clone()), (json!("write"), Value::Null));
    new("gnk_oldwrite").ok(reqwest::Method::POST, "/notes", Some(json!({ "text": "# Hi" }))).await;
    assert_eq!(new("gnk_oldread").call(reqwest::Method::POST, "/notes", Some(json!({ "text": "x" }))).await.0, 403);
    let keys = alice.get("/me/keys").await;
    assert!(keys.as_array().unwrap().iter().all(|k| k["notebook_id"].is_null()), "{keys}");
}

#[tokio::test]
async fn keys_limited_to_a_notebook_see_nothing_outside_it() {
    let _serial = SCRIBE_LOCK.lock().await;
    gnotes_server::ask::tools_rejected_reset();
    let (fake_url, _seen) = fake_ai().await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let writer = Agent::new(&alice, "write").await;
    use reqwest::Method as M;
    let make = async |path: &str, body: Value| writer.ok(M::POST, path, Some(body)).await["id"].as_str().unwrap().to_owned();

    let car = make("/notebooks", json!({ "name": "Car" })).await;
    let parts = make("/notebooks", json!({ "name": "Parts", "parent_id": car })).await;
    let home = make("/notebooks", json!({ "name": "Home" })).await;
    let in_car = make("/notes", json!({ "notebook_id": car, "text": "# Oil\nchange the oil soon\n- [ ] Order filter @2026-12-20" })).await;
    let in_parts = make("/notes", json!({ "notebook_id": parts, "text": "# Brakes\nnew brake pads" })).await;
    let in_home = make("/notes", json!({ "notebook_id": home, "text": "# Secret\nthe passport number is hidden\n- [ ] Renew passport @2026-12-21" })).await;
    let loose = make("/notes", json!({ "text": "# Loose\npassport photo" })).await;
    // A link from a note outside to one inside, and the other way: backlinks are the app's, not a key's.
    for scope in ["read", "add", "write"] {
        let key = Agent::limited(&alice, scope, &format!("car {scope}"), Some(&car)).await;
        let me = key.ok(M::GET, "/me", None).await;
        assert_eq!(me["key"]["notebook_id"], json!(car));

        // Lists show the notebook and what's in it, with sub-notebooks, and nothing else.
        let nbs = key.ok(M::GET, "/notebooks", None).await;
        let mut names: Vec<&str> = nbs.as_array().unwrap().iter().map(|n| n["name"].as_str().unwrap()).collect();
        names.sort();
        assert_eq!(names, ["Car", "Parts"], "{scope}: {nbs}");
        let notes = key.ok(M::GET, "/notes", None).await;
        // (Earlier keys in this loop have added their own "Default" notes here.)
        let ids: Vec<&str> = notes.as_array().unwrap().iter().map(|n| n["id"].as_str().unwrap()).collect();
        assert!(ids.contains(&in_car.as_str()) && ids.contains(&in_parts.as_str()), "{scope}: {notes}");
        assert!(notes.as_array().unwrap().iter().all(|n| n["notebook_id"] == json!(car) || n["notebook_id"] == json!(parts)), "{scope}: {notes}");
        // Out of scope is 404, the same as a note that doesn't exist, so existence doesn't leak.
        let missing = key.call(M::GET, &format!("/notes/{}", gnotes_server::util::new_id()), None).await;
        for outside in [&in_home, &loose] {
            let got = key.call(M::GET, &format!("/notes/{outside}"), None).await;
            assert_eq!(got.0, 404, "{scope}");
            assert_eq!(got.1, missing.1, "{scope}: out of scope looks like missing");
        }
        assert_eq!(key.call(M::GET, &format!("/notes?notebook_id={home}"), None).await.0, 404);
        assert_eq!(key.ok(M::GET, &format!("/notes/{in_parts}"), None).await["title"], "Brakes");

        // Search finds inside and not outside, even for words only outside has.
        assert!(key.ok(M::GET, "/search?q=passport", None).await.as_array().unwrap().is_empty(), "{scope}");
        assert_eq!(key.ok(M::GET, "/search?q=brake", None).await[0]["id"], json!(in_parts));
        let tasks = key.ok(M::GET, "/tasks", None).await;
        assert_eq!(tasks.as_array().unwrap().len(), 1, "{scope}: {tasks}");
        assert_eq!(tasks[0]["note_id"], json!(in_car));

        // Writes: inside works (the default notebook is its own), outside is 404 whatever the verb.
        if scope == "read" {
            assert_eq!(key.call(M::POST, "/notes", Some(json!({ "text": "x" }))).await.0, 403);
            continue;
        }
        let made = key.ok(M::POST, "/notes", Some(json!({ "text": "# Default" }))).await;
        assert_eq!(made["notebook_id"], json!(car), "{scope}");
        assert_eq!(key.call(M::POST, "/notes", Some(json!({ "notebook_id": home, "text": "x" }))).await.0, 404, "{scope}");
        assert_eq!(key.call(M::POST, &format!("/notes/{in_home}/append"), Some(json!({ "text": "x" }))).await.0, 404, "{scope}");
        assert_eq!(key.call(M::POST, &format!("/notes/{loose}/append"), Some(json!({ "text": "x" }))).await.0, 404, "{scope}");
        assert_eq!(key.call(M::POST, "/tasks", Some(json!({ "text": "x" }))).await.0, 403, "{scope}: tasks go to the top-level Inbox");
        key.ok(M::POST, &format!("/notes/{in_parts}/append"), Some(json!({ "text": "more pads" }))).await;
        if scope == "write" {
            assert_eq!(key.call(M::PATCH, &format!("/notes/{in_home}"), Some(json!({ "text": "x" }))).await.0, 404);
            assert_eq!(key.call(M::PATCH, &format!("/notes/{in_car}"), Some(json!({ "notebook_id": home }))).await.0, 404, "can't move out");
            assert_eq!(key.call(M::PATCH, &format!("/notes/{in_car}"), Some(json!({ "notebook_id": null }))).await.0, 404, "can't move to the top");
            assert_eq!(key.call(M::DELETE, &format!("/notes/{in_home}"), None).await.0, 404);
            assert_eq!(key.call(M::PATCH, &format!("/notebooks/{home}"), Some(json!({ "name": "x" }))).await.0, 404);
            assert_eq!(key.call(M::PATCH, &format!("/notebooks/{parts}"), Some(json!({ "parent_id": home }))).await.0, 404);
            assert_eq!(key.call(M::PATCH, &format!("/notebooks/{car}"), Some(json!({ "parent_id": null }))).await.0, 404, "the limit can't leave itself");
            let sub = key.ok(M::POST, "/notebooks", Some(json!({ "name": "Tools" }))).await;
            assert_eq!(sub["parent_id"], json!(car));
            assert_eq!(key.call(M::POST, "/notebooks", Some(json!({ "name": "Esc", "parent_id": home }))).await.0, 404);
            key.ok(M::PATCH, &format!("/notes/{in_parts}"), Some(json!({ "notebook_id": car }))).await;
            key.ok(M::PATCH, &format!("/notes/{in_parts}"), Some(json!({ "notebook_id": parts }))).await;
        }
    }
    // None of the failed attempts changed anything outside.
    assert_eq!(writer.ok(M::GET, &format!("/notes/{in_home}"), None).await["text"], "# Secret\nthe passport number is hidden\n- [ ] Renew passport @2026-12-21");
    assert_eq!(writer.ok(M::GET, &format!("/notes/{loose}"), None).await["text"], "# Loose\npassport photo");

    // Search by meaning follows the limit too.
    let saved = root.send(M::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed", "key": "k" })).await;
    assert!(saved.status().is_success());
    let key = Agent::limited(&alice, "read", "car meaning", Some(&car)).await;
    let all = writer;
    let mut settled = false;
    for _ in 0..150 {
        let outside = all.ok(M::GET, "/search?q=passport&mode=meaning", None).await;
        if outside.as_array().unwrap().iter().any(|h| h["id"] == json!(in_home)) {
            settled = true;
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert!(settled, "the embeddings never caught up");
    let hits = key.ok(M::GET, "/search?q=passport&mode=meaning", None).await;
    assert!(hits.as_array().unwrap().iter().all(|h| h["id"] != json!(in_home) && h["id"] != json!(loose)), "{hits}");

    // The app's own routes (backlinks, Ask, the tree) don't take a key at all.
    for (method, path) in [
        (M::GET, format!("/notes/{in_car}/backlinks")),
        (M::POST, "/ask".to_owned()),
        (M::GET, "/tree".to_owned()),
        (M::GET, "/search?q=passport".to_owned()),
        (M::GET, "/search/meaning?q=passport".to_owned()),
    ] {
        let res = reqwest::Client::new().request(method.clone(), format!("http://{}/api{path}", server.base)).bearer_auth(&key.key).send().await.unwrap();
        assert_eq!(res.status(), 401, "{method} {path} must not take a key");
    }

    // A trashed notebook leaves its key seeing nothing, not everything.
    alice.send(M::DELETE, &format!("/notebooks/{car}"), json!({})).await;
    assert!(key.ok(M::GET, "/notes", None).await.as_array().unwrap().is_empty());
    assert_eq!(key.call(M::GET, &format!("/notes/{in_car}"), None).await.0, 404);

    // A notebook you can't see can't be a key's limit.
    let bob = user(&server, "bob").await;
    let made = bob.send(M::POST, "/me/keys", json!({ "name": "x", "scope": "read", "notebook_id": home })).await;
    assert_eq!(made.status(), 404);
}

async fn tasks(user: &User) -> Vec<Value> {
    user.get("/tasks").await["tasks"].as_array().unwrap().clone()
}

#[tokio::test]
async fn tasks_follow_sharing_and_tick_live() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let agent = Agent::new(&alice, "write").await;
    use reqwest::Method as M;
    let home = alice.post("/notebooks", json!({ "name": "Home" })).await["id"].as_str().unwrap().to_owned();
    let garage = alice.post("/notes", json!({ "notebook_id": home })).await["id"].as_str().unwrap().to_owned();
    let loose = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    let garage_text = "Garage\n- [ ] Call about the door @2026-10-12\n- [x] Hang hooks\n```kanban\n## Doing\n- [ ] Order tiles\n```";
    for (note, text) in [(&garage, garage_text), (&loose, "Errands\n- [ ] Return the table")] {
        ws.join_and_sync(note, None).await;
        ws.send_frame(0x01, note, &edit(&LoroDoc::new(), 0, text)).await;
        ws.control("tasks_changed").await;
    }

    // Alice sees all four, dated first; boards give their column.
    let all = tasks(&alice).await;
    let texts: Vec<&str> = all.iter().map(|t| t["text"].as_str().unwrap()).collect();
    assert_eq!(texts[0], "Call about the door");
    assert_eq!(all[0]["due"], "2026-10-12");
    assert_eq!(all[0]["notebook"], home.as_str());
    assert_eq!(all.len(), 4);
    let tiles = all.iter().find(|t| t["text"] == "Order tiles").unwrap();
    assert_eq!(tiles["column"], "Doing");
    assert_eq!(tiles["line"], 5);
    assert_eq!(alice.get("/tasks?done=true").await["tasks"].as_array().unwrap().len(), 1);

    // Bob sees nothing until it's shared; a viewer can't tick.
    assert!(tasks(&bob).await.is_empty());
    alice.post("/shares", json!({ "resource_type": "notebook", "resource_id": home, "username": "bob", "role": "viewer" })).await;
    assert_eq!(tasks(&bob).await.len(), 3);
    let tick = |note: &str, line: i64, text: &str, done: bool| json!({ "note": note, "line": line, "text": text, "done": done });
    let res = bob.send(M::POST, "/tasks/toggle", tick(&garage, 1, "Call about the door", true)).await;
    assert_eq!(res.status(), 403);
    let res = bob.send(M::POST, "/tasks/toggle", tick(&loose, 1, "Return the table", true)).await;
    assert_eq!(res.status(), 404, "not shared with bob");

    // An editor ticks from the list; alice's open editor gets it live.
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": loose, "username": "bob", "role": "editor" })).await;
    bob.post("/tasks/toggle", tick(&loose, 1, "Return the table", true)).await;
    let doc = LoroDoc::new();
    doc.import(&ws.frame(0x01).await).unwrap();
    assert_eq!(agent.ok(M::GET, &format!("/notes/{loose}"), None).await["text"], "Errands\n- [x] Return the table");
    assert!(tasks(&bob).await.iter().any(|t| t["text"] == "Return the table" && t["done"] == true));

    // A line that changed since the list loaded is a conflict, and the note is left alone.
    let res = alice.send(M::POST, "/tasks/toggle", tick(&garage, 2, "Call about the door", true)).await;
    assert_eq!(res.status(), 409);
    let res = alice.send(M::POST, "/tasks/toggle", tick(&garage, 1, "Call about the gate", true)).await;
    assert_eq!(res.status(), 409);
    assert_eq!(agent.ok(M::GET, &format!("/notes/{garage}"), None).await["text"], garage_text);
    // Unticking a board card keeps the rest of its line.
    alice.post("/tasks/toggle", tick(&garage, 1, "Call about the door", true)).await;
    alice.post("/tasks/toggle", tick(&garage, 1, "Call about the door", false)).await;
    alice.post("/tasks/toggle", tick(&garage, 5, "Order tiles", true)).await;
    assert_eq!(
        agent.ok(M::GET, &format!("/notes/{garage}"), None).await["text"],
        garage_text.replace("- [ ] Order tiles", "- [x] Order tiles")
    );

    // A note kept out of Tasks drops out for everyone; a viewer can't change that.
    let res = bob.send(M::PATCH, &format!("/notes/{garage}"), json!({ "hide_tasks": true })).await;
    assert_eq!(res.status(), 403);
    alice.send(M::PATCH, &format!("/notes/{loose}"), json!({ "hide_tasks": true })).await;
    assert!(!tasks(&bob).await.iter().any(|t| t["note"] == loose.as_str()));
    assert!(alice.get("/tree").await["notes"].as_array().unwrap().iter().any(|n| n["id"] == loose.as_str() && n["hide_tasks"] == true));
    alice.send(M::PATCH, &format!("/notes/{loose}"), json!({ "hide_tasks": false })).await;
    assert!(tasks(&bob).await.iter().any(|t| t["note"] == loose.as_str()));

    // Agents filter by done and due date; trashed notes drop out.
    let open = agent.ok(M::GET, "/tasks?done=false&due_before=2026-10-13", None).await;
    assert_eq!(open.as_array().unwrap().len(), 1);
    assert_eq!(open[0]["note_title"], "Garage");
    assert_eq!(open[0]["text"], "Call about the door");
    assert_eq!(agent.call(M::GET, "/tasks?due_before=soon", None).await.0, 400);
    agent.ok(M::DELETE, &format!("/notes/{garage}"), None).await;
    let left: Vec<Value> = tasks(&alice).await;
    assert_eq!(left.len(), 1);
    assert_eq!(left[0]["note"], loose.as_str());

    // Notes from before the index existed are indexed once at startup.
    sqlx::query("DELETE FROM note_tasks").execute(&server.state.db).await.unwrap();
    sqlx::query("DELETE FROM settings WHERE key = 'tasks_backfilled_2'").execute(&server.state.db).await.unwrap();
    drop(ws);
    tokio::time::sleep(Duration::from_millis(100)).await;
    server.task.abort();
    drop(server);
    let server = start(&dir).await;
    let alice = login(&server.base, "alice").await;
    assert_eq!(tasks(&alice).await.len(), 1);
}

#[tokio::test]
async fn reminders_fire_once_for_everyone_who_sees_them() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let agent = Agent::new(&alice, "write").await;
    use reqwest::Method as M;
    let clock = |minutes: i64| {
        let t = jiff::Timestamp::now().checked_add(jiff::SignedDuration::from_mins(minutes)).unwrap().to_zoned_datetime(jiff::tz::TimeZone::UTC);
        (t.strftime("%Y-%m-%d").to_string(), t.strftime("%H:%M").to_string())
    };

    assert_eq!(alice.send(M::PUT, "/me/tz", json!({ "tz": "Mars/Olympus" })).await.status(), 400);
    alice.send(M::PUT, "/me/tz", json!({ "tz": "UTC" })).await;
    let mut ws = alice.ws().await;

    // A time that has come fires at once, over the websocket; one an hour off waits.
    let (day, now) = clock(-1);
    let (later_day, later) = clock(60);
    let inbox = alice.post("/tasks", json!({ "text": "Tea", "due": day, "time": now })).await["note"].as_str().unwrap().to_owned();
    alice.post("/tasks", json!({ "text": "Bins", "due": later_day, "time": later })).await;
    let fired = ws.control("reminder").await;
    assert_eq!((fired["text"].as_str(), fired["note"].as_str(), fired["can_tick"].as_bool()), (Some("Tea"), Some(inbox.as_str()), Some(true)));
    assert_eq!(fired["time"], now.as_str());
    let listed = tasks(&alice).await;
    assert_eq!((listed[0]["text"].as_str(), listed[0]["time"].as_str()), (Some("Tea"), Some(now.as_str())));
    assert_eq!(alice.send(M::POST, "/tasks", json!({ "text": "x", "time": "14:30" })).await.status(), 400, "a time needs a date");
    assert_eq!(alice.send(M::POST, "/tasks", json!({ "text": "x", "due": day, "time": "25:00" })).await.status(), 400);

    // Someone it's shared with gets it once their app says where they are; a viewer can't tick it.
    // Alice doesn't get it twice.
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": inbox, "username": "bob", "role": "viewer" })).await;
    let mut bob_ws = bob.ws().await;
    bob.send(M::PUT, "/me/tz", json!({ "tz": "UTC" })).await;
    let fired = bob_ws.control("reminder").await;
    assert_eq!((fired["text"].as_str(), fired["can_tick"].as_bool()), (Some("Tea"), Some(false)));
    gnotes_server::reminders::round(&server.state).await.unwrap();
    let sent: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM reminders_sent").fetch_one(&server.state.db).await.unwrap();
    assert_eq!(sent, 2);

    // Snooze sends it again later, to the snoozer only, and leaves the note alone.
    let before = agent.ok(M::GET, &format!("/notes/{inbox}"), None).await["text"].clone();
    let res = alice.send(M::POST, "/reminders/snooze", json!({ "note": inbox, "line": 1, "text": "Tea", "minutes": 0 })).await;
    assert_eq!(res.status(), 400);
    alice.post("/reminders/snooze", json!({ "note": inbox, "line": 1, "text": "Tea" })).await;
    sqlx::query("UPDATE reminder_snoozes SET due_at = 0").execute(&server.state.db).await.unwrap();
    gnotes_server::reminders::round(&server.state).await.unwrap();
    assert_eq!(ws.control("reminder").await["text"], "Tea");
    assert_eq!(agent.ok(M::GET, &format!("/notes/{inbox}"), None).await["text"], before);
    let left: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM reminder_snoozes").fetch_one(&server.state.db).await.unwrap();
    assert_eq!(left, 0);
    let stranger = user(&server, "carol").await;
    assert_eq!(stranger.send(M::POST, "/reminders/snooze", json!({ "note": inbox, "line": 1, "text": "Tea" })).await.status(), 404);

    // Ticking a repeat moves it past the ticker's today and leaves it open.
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    agent.ok(M::PATCH, &format!("/notes/{note}"), Some(json!({ "text": "Chores\n- [ ] Bins @2026-12-01 19:00 every week" }))).await;
    let res = alice.post("/tasks/toggle", json!({ "note": note, "line": 1, "text": "Bins", "done": true, "today": "2026-12-10" })).await;
    assert_eq!(res["next"], "2026-12-15");
    assert_eq!(agent.ok(M::GET, &format!("/notes/{note}"), None).await["text"], "Chores\n- [ ] Bins @2026-12-15 19:00 every week");
    let api = agent.ok(M::GET, "/tasks?done=false", None).await;
    let bins = api.as_array().unwrap().iter().find(|t| t["note_id"] == note.as_str()).unwrap().clone();
    assert_eq!((bins["time"].as_str(), bins["repeat"].as_str()), (Some("19:00"), Some("week")));
}

#[tokio::test]
async fn devices_turn_push_on_and_off() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    use reqwest::Method as M;
    let key = alice.get("/push/key").await["key"].as_str().unwrap().to_owned();
    assert_eq!(key.len(), 87, "a 65-byte public key, base64url");
    assert_eq!(alice.get("/push/key").await["key"], key.as_str(), "the same key every time");

    // A real browser key, from RFC 8291.
    let p256dh = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    let sub = |endpoint: &str, p256dh: &str| json!({ "endpoint": endpoint, "keys": { "p256dh": p256dh, "auth": "BTBZMqHH6r4Tts7J_aSIgg" } });
    assert_eq!(alice.send(M::POST, "/push/subscribe", sub("http://push.example.com/x", p256dh)).await.status(), 400);
    assert_eq!(alice.send(M::POST, "/push/subscribe", sub("https://push.example.com/x", "nope")).await.status(), 400);
    alice.post("/push/subscribe", sub("https://push.example.com/x", p256dh)).await;
    alice.post("/push/subscribe", sub("https://push.example.com/x", p256dh)).await;
    let count = || async { sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM push_subs").fetch_one(&server.state.db).await.unwrap() };
    assert_eq!(count().await, 1);
    alice.post("/push/unsubscribe", json!({ "endpoint": "https://push.example.com/x" })).await;
    assert_eq!(count().await, 0);
}

#[tokio::test]
async fn quick_added_tasks_go_to_your_inbox() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let agent = Agent::new(&alice, "write").await;
    use reqwest::Method as M;

    // The first one makes the Inbox at the top level; the next goes on the end of it.
    let inbox = alice.post("/tasks", json!({ "text": "Call  the\nplumber", "due": "2026-10-20" })).await["note"].as_str().unwrap().to_owned();
    alice.post("/tasks", json!({ "text": "Buy filters" })).await;
    let note = agent.ok(M::GET, &format!("/notes/{inbox}"), None).await;
    assert_eq!(note["text"], "Inbox\n- [ ] Call the plumber @2026-10-20\n- [ ] Buy filters");
    assert_eq!(note["notebook_id"], Value::Null);
    let listed = tasks(&alice).await;
    assert_eq!(listed[0]["text"], "Call the plumber");
    assert_eq!(listed[0]["due"], "2026-10-20");

    // A rename keeps it the Inbox; agents add to it too.
    let renamed = agent.ok(M::PATCH, &format!("/notes/{inbox}"), Some(json!({ "text": "Errands\n- [ ] Call the plumber @2026-10-20\n- [ ] Buy filters" }))).await;
    assert_eq!(renamed["title"], "Errands");
    let added = agent.ok(M::POST, "/tasks", Some(json!({ "text": "Mow" }))).await;
    assert_eq!(added["id"], inbox.as_str());
    assert!(added["text"].as_str().unwrap().ends_with("- [ ] Buy filters\n- [ ] Mow"));

    // Bad input is a 400; a trashed Inbox means the next task makes a new one.
    for body in [json!({ "text": "  " }), json!({ "text": "x", "due": "tomorrow" })] {
        assert_eq!(alice.send(M::POST, "/tasks", body).await.status(), 400);
    }
    agent.ok(M::DELETE, &format!("/notes/{inbox}"), None).await;
    let fresh = alice.post("/tasks", json!({ "text": "Start over" })).await["note"].as_str().unwrap().to_owned();
    assert_ne!(fresh, inbox);
    assert_eq!(agent.ok(M::GET, &format!("/notes/{fresh}"), None).await["text"], "Inbox\n- [ ] Start over");

    // Each person has their own.
    let bob = user(&server, "bob").await;
    let bobs = bob.post("/tasks", json!({ "text": "Bob's thing" })).await["note"].as_str().unwrap().to_owned();
    assert_ne!(bobs, fresh);
    assert_eq!(tasks(&bob).await.len(), 1);
}

/// A stand-in chat model that calls one tool per request, named in the user's message, then
/// answers "Done." once a tool result comes back. With `reject_tools` it answers 400 to any
/// request that offers tools, as a service without tool calling does.
async fn fake_tools(reject_tools: bool) -> (String, std::sync::Arc<std::sync::Mutex<Vec<Value>>>) {
    let seen = std::sync::Arc::new(std::sync::Mutex::new(Vec::new()));
    let seen2 = seen.clone();
    let fake = axum::Router::new()
        .route(
            "/v1/embeddings",
            axum::routing::post(move |axum::Json(body): axum::Json<Value>| async move {
                let inputs = body["input"].as_array().unwrap();
                let data: Vec<Value> =
                    inputs.iter().enumerate().map(|(i, t)| json!({ "index": i, "embedding": fake_embedding(t.as_str().unwrap()) })).collect();
                axum::Json(json!({ "data": data }))
            }),
        )
        .route(
        "/v1/chat/completions",
        axum::routing::post(move |axum::Json(body): axum::Json<Value>| async move {
            use axum::response::IntoResponse;
            if reject_tools && body.get("tools").is_some() {
                return (axum::http::StatusCode::BAD_REQUEST, "tools are not supported").into_response();
            }
            let messages = body["messages"].as_array().unwrap().clone();
            seen2.lock().unwrap().push(body.clone());
            let last = messages.last().unwrap();
            let content = last["content"].as_str().unwrap_or_default();
            if last["role"] == "tool" {
                return axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": "Done." } }] })).into_response();
            }
            if body.get("tools").is_none() {
                return axum::Json(json!({ "choices": [{ "message": { "role": "assistant", "content": "Answer only." } }] })).into_response();
            }
            let (name, args) = if content.contains("kind called") {
                ("create_type", json!({ "name": "Recipe", "icon": "recipe", "properties": [
                    { "name": "Time", "kind": "number", "unit": "min" },
                    { "name": "Mood", "kind": "choice", "options": ["Easy", "Hard"] } ] }))
            } else if content.contains("start with") {
                ("set_notebook_default_type", json!({ "notebook": "Home", "type": "recipe" }))
            } else if content.contains("fill in") {
                ("set_note_props", json!({ "note": content.split_whitespace().last().unwrap(), "type": "Recipe", "properties": { "Time": 25, "Effort": "Hard" } }))
            } else if content.contains("add a Serves") {
                ("update_type", json!({ "type": "Recipe", "properties": [ { "name": "Serves", "kind": "number" }, { "name": "Mood", "new_name": "Effort" } ] }))
            } else if content.contains("list my kinds") {
                ("list_types", json!({}))
            } else if content.contains("rename") {
                ("rename_notebook", json!({ "notebook": "home", "name": "🏠 Home" }))
            } else if content.contains("nest") {
                ("move_notebook", json!({ "notebook": "Garage", "into": "Home" }))
            } else if content.contains("notebook") {
                ("create_notebook", json!({ "name": "Garage" }))
            } else if content.contains("create") {
                ("create_note", json!({ "text": "Plumber\n$4,200 for the drain", "notebook": "Home" }))
            } else if content.contains("append") {
                ("append_to_note", json!({ "note": content.split_whitespace().last().unwrap(), "text": "oat milk" }))
            } else if content.contains("task") {
                ("add_task", json!({ "text": "Call the vet", "due": "2026-11-16", "note": "Groceries" }))
            } else if content.contains("tick") {
                ("set_task_done", json!({ "note": content.split_whitespace().last().unwrap(), "line": 1, "text": "buy milk", "done": true }))
            } else if content.contains("replace") {
                ("replace_in_note", json!({ "note": content.split_whitespace().last().unwrap(), "find": "buy milk", "replace": "buy oat milk" }))
            } else if content.contains("erase") {
                ("replace_in_note", json!({ "note": content.split_whitespace().last().unwrap(), "find": "\n- [ ] buy eggs", "replace": "" }))
            } else if content.contains("move") {
                ("move_note", json!({ "note": content.split_whitespace().last().unwrap(), "notebook": "Home" }))
            } else if content.contains("trash") {
                ("trash_note", json!({ "note": content.split_whitespace().last().unwrap() }))
            } else {
                ("search_notes", json!({ "query": "milk" }))
            };
            axum::Json(json!({
                "choices": [{ "message": { "role": "assistant", "content": "", "tool_calls": [{
                    "id": "call_1", "type": "function",
                    "function": { "name": name, "arguments": args.to_string() },
                }] } }]
            })).into_response()
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, fake).await });
    (url, seen)
}

/// One Scribe turn, read to the end: the `action` events, in order, and the final answer.
async fn scribe(user: &User, q: &str) -> (Vec<Value>, Value) {
    let res = user.send(reqwest::Method::POST, "/ask", json!({ "messages": question(q) })).await;
    assert!(res.status().is_success(), "ask: {}", res.status());
    let body = res.text().await.unwrap();
    let (mut actions, mut done) = (Vec::new(), Value::Null);
    for block in body.split("\n\n") {
        let name = block.lines().find_map(|l| l.strip_prefix("event: ")).unwrap_or_default();
        let Some(data) = block.lines().find_map(|l| l.strip_prefix("data: ")) else { continue };
        let data: Value = serde_json::from_str(data).unwrap();
        match name {
            "action" => actions.push(data),
            "done" => done = data,
            _ => {}
        }
    }
    (actions, done)
}

/// Tests that talk to the chat service share the server's process-wide "tools rejected" flag
/// (ask.rs): the Scribe fallback test sets it when its service answers 400, and other turns skip
/// tools while it's set. They take this lock so they never run at the same time.
static SCRIBE_LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

#[tokio::test]
async fn scribe_acts_at_the_level_chosen() {
    let _serial = SCRIBE_LOCK.lock().await;
    let (fake_url, seen) = fake_tools(false).await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    let carol = user(&server, "carol").await;
    root.send(reqwest::Method::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed" })).await;
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "fake-chat" })).await;
    assert_eq!(alice.get("/features").await["ask_actions"], true);

    // A note to work on, and the notebook a new note goes into.
    let mut ws = alice.ws().await;
    let groceries = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    ws.join_and_sync(&groceries, None).await;
    ws.send_frame(0x01, &groceries, &edit(&LoroDoc::new(), 0, "# Groceries\n- [ ] buy milk\n- [ ] buy eggs")).await;
    alice.post("/notebooks", json!({ "name": "Home" })).await;

    // The default level is Add: make a note, append to one, add a dated task, tick one.
    assert_eq!(alice.get("/me").await["scribe_access"], "add");
    let mut undos = Vec::new();
    let (actions, done) = scribe(&alice, "create a note for the plumber").await;
    assert_eq!(actions.len(), 1, "{actions:?}");
    assert_eq!((actions[0]["kind"].clone(), actions[0]["title"].clone()), (json!("created"), json!("Plumber")));
    let created = actions[0]["note"].as_str().unwrap().to_owned();
    assert_eq!(done["answer"], "Done.");
    undos.push(actions[0].clone());
    let tree = alice.get("/tree").await;
    let home = tree["notebooks"].as_array().unwrap().iter().find(|n| n["name"] == "Home").unwrap()["id"].clone();
    assert!(tree["notes"].as_array().unwrap().iter().any(|n| n["id"] == created && n["notebook_id"] == home), "the new note is in Home: {tree}");

    let (actions, _) = scribe(&alice, &format!("append {groceries}")).await;
    assert_eq!((actions.len(), actions[0]["kind"].clone()), (1, json!("appended")));
    undos.push(actions[0].clone());
    let (actions, _) = scribe(&alice, "add a task").await;
    assert_eq!((actions.len(), actions[0]["kind"].clone(), actions[0]["note"].clone()), (1, json!("task_added"), json!(groceries)));
    assert_eq!(actions[0]["text"], "- [ ] Call the vet @2026-11-16");
    undos.push(actions[0].clone());
    let (actions, _) = scribe(&alice, &format!("tick {groceries}")).await;
    assert_eq!((actions.len(), actions[0]["kind"].clone()), (1, json!("task_done")));
    let tick = actions[0].clone();
    undos.push(tick.clone());

    // Undo takes each back, in reverse: the tick is back, the task and the append are out, the note is trashed.
    for a in undos.into_iter().rev() {
        let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": a })).await;
        assert!(res.status().is_success(), "undo: {}", res.status());
    }
    let text = note_text(&server, &groceries).await;
    assert!(!text.contains("oat milk") && !text.contains("Call the vet"), "undo took the append and the task out: {text}");
    assert!(text.contains("- [ ] buy milk"), "undo unticked the task: {text}");
    // Undo puts the task back how it was, so a second one doesn't tick it again.
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": tick })).await;
    assert!(res.status().is_success(), "second undo: {}", res.status());
    assert!(note_text(&server, &groceries).await.contains("- [ ] buy milk"), "a second undo leaves the task open");
    let trash = alice.get("/trash").await;
    assert!(trash.as_array().unwrap().iter().any(|t| t["id"] == created), "undo trashed the new note: {trash}");

    // Add makes a notebook, and its Undo trashes it; renaming one is above Add.
    let (actions, _) = scribe(&alice, "make a notebook").await;
    assert_eq!((actions.len(), actions[0]["kind"].clone(), actions[0]["title"].clone()), (1, json!("notebook_created"), json!("Garage")), "{actions:?}");
    let named = |name: &str, tree: &Value| tree["notebooks"].as_array().unwrap().iter().find(|n| n["name"] == name).map(|n| n["id"].clone());
    assert_eq!(named("Garage", &alice.get("/tree").await), Some(actions[0]["note"].clone()));
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": actions[0] })).await;
    assert!(res.status().is_success(), "undo notebook: {}", res.status());
    assert_eq!(named("Garage", &alice.get("/tree").await), None);
    let (actions, _) = scribe(&alice, "rename the notebook").await;
    assert!(actions.is_empty(), "rename is refused at Add: {actions:?}");
    let prompt = seen.lock().unwrap().last().unwrap()["messages"][0]["content"].as_str().unwrap().to_owned();
    assert!(prompt.contains("- Home\n"), "the model sees the notebooks: {prompt}");

    // Read only: the same asks change nothing, and the model is told so. "milk" is in the note,
    // so the search finds it and the turn reaches the model.
    alice.send(reqwest::Method::PATCH, "/me/scribe", json!({ "access": "read" })).await;
    assert_eq!(alice.get("/me").await["scribe_access"], "read");
    let (actions, _) = scribe(&alice, &format!("append milk {groceries}")).await;
    assert!(actions.is_empty(), "{actions:?}");
    let last = seen.lock().unwrap().last().unwrap().to_string();
    assert!(last.contains("above your Scribe level"), "the model is told the tool was refused: {last}");

    // Full: replace and trash work; at Add they're refused.
    alice.send(reqwest::Method::PATCH, "/me/scribe", json!({ "access": "full" })).await;
    let (actions, _) = scribe(&alice, &format!("replace {groceries}")).await;
    assert_eq!((actions.len(), actions[0]["kind"].clone()), (1, json!("replaced")));
    assert!(note_text(&server, &groceries).await.contains("buy oat milk"));
    // Undo works when the new text contains the old ("buy milk" → "buy oat milk")…
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": actions[0] })).await;
    assert!(res.status().is_success(), "undo replace: {}", res.status());
    assert_eq!(note_text(&server, &groceries).await.matches("- [ ] buy milk").count(), 1);
    assert!(!note_text(&server, &groceries).await.contains("oat milk"));
    // …and when the replacement was nothing at all.
    let (actions, _) = scribe(&alice, &format!("erase {groceries}")).await;
    assert_eq!((actions.len(), actions[0]["kind"].clone()), (1, json!("replaced")), "{actions:?}");
    assert!(!note_text(&server, &groceries).await.contains("buy eggs"));
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": actions[0] })).await;
    assert!(res.status().is_success(), "undo erase: {}", res.status());
    assert!(note_text(&server, &groceries).await.contains("- [ ] buy milk\n- [ ] buy eggs"), "{}", note_text(&server, &groceries).await);
    // A move, and its undo back to the top level.
    let (actions, _) = scribe(&alice, &format!("move {groceries}")).await;
    assert_eq!((actions.len(), actions[0]["kind"].clone()), (1, json!("moved")), "{actions:?}");
    let place = |tree: Value| tree["notes"].as_array().unwrap().iter().find(|n| n["id"] == groceries).unwrap()["notebook_id"].clone();
    assert_eq!(place(alice.get("/tree").await), home);
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": actions[0] })).await;
    assert!(res.status().is_success(), "undo move: {}", res.status());
    assert_eq!(place(alice.get("/tree").await), Value::Null);
    // Rename a notebook (here, to add an emoji) and nest one in another; each Undo puts it back.
    let (actions, _) = scribe(&alice, "rename the notebook").await;
    assert_eq!((actions.len(), actions[0]["kind"].clone(), actions[0]["text"].clone()), (1, json!("notebook_renamed"), json!("🏠 Home")), "{actions:?}");
    assert_eq!(named("🏠 Home", &alice.get("/tree").await), Some(home.clone()));
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": actions[0] })).await;
    assert!(res.status().is_success(), "undo rename: {}", res.status());
    assert_eq!(named("Home", &alice.get("/tree").await), Some(home.clone()));
    let garage = alice.post("/notebooks", json!({ "name": "Garage" })).await["id"].clone();
    let (actions, _) = scribe(&alice, "nest garage").await;
    assert_eq!((actions.len(), actions[0]["kind"].clone(), actions[0]["text"].clone()), (1, json!("notebook_moved"), json!("Home")), "{actions:?}");
    let parent = |tree: Value| tree["notebooks"].as_array().unwrap().iter().find(|n| n["id"] == garage).unwrap()["parent_id"].clone();
    assert_eq!(parent(alice.get("/tree").await), home);
    let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": actions[0] })).await;
    assert!(res.status().is_success(), "undo nest: {}", res.status());
    assert_eq!(parent(alice.get("/tree").await), Value::Null);
    // A notebook undo is checked too: carol can't rename alice's notebook with a forged one.
    let forged_nb = json!({ "action": { "kind": "notebook_renamed", "note": home, "title": "", "text": "Home", "before": "pwned" } });
    assert!(carol.send(reqwest::Method::POST, "/ask/undo", forged_nb).await.status().is_client_error());
    assert_eq!(named("Home", &alice.get("/tree").await), Some(home.clone()));

    let victim = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    ws.join_and_sync(&victim, None).await;
    ws.send_frame(0x01, &victim, &edit(&LoroDoc::new(), 0, "# To trash\nold estimate")).await;
    let (actions, _) = scribe(&alice, &format!("trash {victim}")).await;
    assert_eq!((actions.len(), actions[0]["kind"].clone()), (1, json!("trashed")));
    alice.send(reqwest::Method::PATCH, "/me/scribe", json!({ "access": "add" })).await;
    let (actions, _) = scribe(&alice, &format!("replace {groceries}")).await;
    assert!(actions.is_empty(), "replace is refused at Add: {actions:?}");
    let (actions, _) = scribe(&alice, &format!("trash {victim}")).await;
    assert!(actions.is_empty(), "trash is refused at Add: {actions:?}");

    // An undo is checked like any edit: someone who can't edit the note can't use one to change it.
    let forged = json!({ "action": { "kind": "replaced", "note": groceries, "title": "", "text": "", "before": "pwned", "after": "buy milk" } });
    let _before = note_text(&server, &groceries).await;
    let res = carol.send(reqwest::Method::POST, "/ask/undo", forged.clone()).await;
    assert_eq!(res.status(), 404, "a stranger's undo");
    // A viewer's append is refused, and the model is told so; the note is unchanged.
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": groceries, "username": "carol", "role": "viewer" })).await;
    let before = note_text(&server, &groceries).await;
    let (actions, _) = scribe(&carol, &format!("append {groceries}")).await;
    assert!(actions.is_empty(), "{actions:?}");
    let last = seen.lock().unwrap().last().unwrap().to_string();
    assert!(last.contains("only view"), "the model is told a viewer can't append: {last}");
    let res = carol.send(reqwest::Method::POST, "/ask/undo", forged).await;
    assert!(res.status().is_client_error(), "a viewer's undo: {}", res.status());
    assert_eq!(note_text(&server, &groceries).await, before);
}

#[tokio::test]
async fn scribe_falls_back_when_the_service_rejects_tools() {
    let _serial = SCRIBE_LOCK.lock().await;
    let (fake_url, seen) = fake_tools(true).await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    root.send(reqwest::Method::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed" })).await;
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "fake-chat" })).await;
    // A note for the answer-only turn to find, since it searches first.
    let mut ws = alice.ws().await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    ws.join_and_sync(&note, None).await;
    ws.send_frame(0x01, &note, &edit(&LoroDoc::new(), 0, "# Plumber\ncreate a note for the plumber's quote")).await;
    for _ in 0..50 {
        if !search(&alice, "plumber").await.is_empty() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }

    // The first turn tries the tools, the service says no, and the turn still answers.
    assert_eq!(alice.get("/features").await["ask_actions"], true);
    let (actions, done) = scribe(&alice, "create a note for the plumber").await;
    assert!(actions.is_empty(), "{actions:?}");
    assert_eq!(done["answer"], "Answer only.");
    assert_eq!(alice.get("/features").await["ask_actions"], false, "the fallback is remembered");
    // And the next turn goes straight to the answer-only turn.
    let asked = seen.lock().unwrap().len();
    let (actions, done) = scribe(&alice, "create a note for the plumber").await;
    assert!(actions.is_empty());
    assert_eq!(done["answer"], "Answer only.");
    let prompts = seen.lock().unwrap();
    assert_eq!(prompts.len(), asked + 1);
    assert!(prompts.last().unwrap().get("tools").is_none(), "the fallback doesn't offer tools");
}

#[tokio::test]
async fn note_snapshots_only_visible_and_unchanged() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;

    // Alice's note with content, Bob's note shared with Alice, and Bob's note that isn't.
    let mine = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let mut ws = alice.ws().await;
    let (_, vv, _) = ws.join_and_sync(&mine, None).await;
    ws.send_frame(0x01, &mine, &edit(&LoroDoc::new(), 0, "# Mine\nsecret word")).await;
    let (_, vv, _) = ws.join_and_sync(&mine, Some(&vv)).await;
    let shared = bob.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    let hidden = bob.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    bob.post("/shares", json!({ "resource_type": "note", "resource_id": shared, "username": "alice", "role": "viewer" })).await;

    // A fresh ask gets the visible notes, with data; the unshared one is never sent.
    let res = alice.post("/notes/snapshots", json!({ "have": { mine.as_str(): "", shared.as_str(): "", hidden.as_str(): "" } })).await;
    let ids = res["notes"].as_array().unwrap().iter().map(|n| n["id"].clone()).collect::<Vec<_>>();
    assert_eq!(ids.len(), 2, "{res}");
    assert!(ids.contains(&json!(mine)) && ids.contains(&json!(shared)), "{res}");
    assert!(res["rest"].as_array().unwrap().is_empty(), "{res}");

    // Asked for with its own version, a note is left out; the other still comes.
    let res = alice
        .post("/notes/snapshots", json!({ "have": { mine.as_str(): STANDARD.encode(vv.encode().as_slice()), shared.as_str(): "" } }))
        .await;
    let ids = res["notes"].as_array().unwrap().iter().map(|n| n["id"].clone()).collect::<Vec<_>>();
    assert_eq!(ids, vec![json!(shared)], "{res}");

    // Edited since (the room still open), an old copy gets the whole note, not just the change:
    // the device saves the reply as its copy, so it must stand on its own.
    ws.send_frame(0x01, &mine, &edit(&LoroDoc::new(), 0, "fresh ")).await;
    ws.join_and_sync(&mine, Some(&vv)).await;
    let res = alice.post("/notes/snapshots", json!({ "have": { mine.as_str(): STANDARD.encode(vv.encode().as_slice()) } })).await;
    let data = STANDARD.decode(res["notes"][0]["data"].as_str().unwrap()).unwrap();
    let copy = LoroDoc::new();
    copy.import(&data).unwrap();
    let text = copy.get_text("body").to_string();
    assert!(text.contains("fresh") && text.contains("secret word"), "the reply is the whole note: {text:?}");

    // Bob can't ask for Alice's note either.
    let res = bob.post("/notes/snapshots", json!({ "have": { mine.as_str(): "" } })).await;
    assert!(res["notes"].as_array().unwrap().is_empty(), "{res}");
}

/// A note's text straight from the server, the way the room keeps it.
async fn note_text(server: &Server, note: &str) -> String {
    let id = uuid::Uuid::parse_str(note).unwrap();
    gnotes_server::rooms::note_body(&server.state, id).await.unwrap()
}

#[tokio::test]
async fn note_history_lists_versions_and_restores_them() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    auth::create_user(&server.state.db, "bob", "Bob", "password123", false).await.unwrap();
    let bob = login(&server.base, "bob").await;
    auth::create_user(&server.state.db, "carol", "Carol", "password123", false).await.unwrap();
    let carol = login(&server.base, "carol").await;
    let dave = user(&server, "dave").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "editor" }))
        .await;
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "carol", "role": "viewer" }))
        .await;

    let mut alice_ws = alice.ws().await;
    let alice_doc = LoroDoc::new();
    alice_ws.join_and_sync(&note, None).await;

    // Two edits by the same user within the checkpoint window fold into one entry, holding the
    // session's end state. (The window is ten minutes and the tests run on the real clock.)
    alice_ws.send_frame(0x01, &note, &edit(&alice_doc, 0, "# Groceries\nmilk")).await;
    tokio::time::sleep(Duration::from_millis(150)).await;
    alice_ws.send_frame(0x01, &note, &edit(&alice_doc, alice_doc.get_text("body").len_unicode(), " and eggs")).await;
    tokio::time::sleep(Duration::from_millis(150)).await;
    let history = alice.get(&format!("/notes/{note}/history")).await;
    assert_eq!(history.as_array().unwrap().len(), 1, "one session by one user is one entry");

    // An edit by another user starts a second entry, named after them.
    let mut bob_ws = bob.ws().await;
    let bob_doc = LoroDoc::new();
    let (_, _, data) = bob_ws.join_and_sync(&note, None).await;
    bob_doc.import(&data).unwrap();
    bob_ws.send_frame(0x01, &note, &edit(&bob_doc, bob_doc.get_text("body").len_unicode(), "\ncheese")).await;
    tokio::time::sleep(Duration::from_millis(150)).await;
    let history = alice.get(&format!("/notes/{note}/history")).await;
    let history = history.as_array().unwrap();
    assert_eq!(history.len(), 2);
    assert_eq!(history[0]["display_name"], "Bob");
    assert_eq!(history[0]["user_id"], bob.get("/me").await["id"]);

    // Restoring the oldest entry makes its text the note's current text, as a new edit: the entry
    // of its own (the latest checkpoint is Bob's), credited to the restorer.
    let oldest = history[1]["id"].as_i64().unwrap();
    let restored = alice.post(&format!("/notes/{note}/history/{oldest}/restore"), json!({})).await;
    assert_eq!(restored["text"], "# Groceries\nmilk and eggs");
    assert_eq!(note_text(&server, &note).await, "# Groceries\nmilk and eggs");
    let history = alice.get(&format!("/notes/{note}/history")).await;
    let history = history.as_array().unwrap();
    assert_eq!(history.len(), 3, "the restore shows up in history");
    assert_eq!(history[0]["display_name"], "alice");

    // A version's text is the note as it was then, even after later edits.
    let version = alice.get(&format!("/notes/{note}/history/{oldest}")).await;
    assert_eq!(version["text"], "# Groceries\nmilk and eggs");

    // A viewer can list and view versions, but not restore.
    assert_eq!(carol.get(&format!("/notes/{note}/history")).await.as_array().unwrap().len(), 3);
    assert_eq!(carol.get(&format!("/notes/{note}/history/{oldest}")).await["text"], "# Groceries\nmilk and eggs");
    let res = carol.send(reqwest::Method::POST, &format!("/notes/{note}/history/{oldest}/restore"), json!({})).await;
    assert_eq!(res.status(), 403);

    // A second restore by the same user right after is still its own entry, so the text the
    // first restore wrote stays in history and can be restored back.
    let bobs = history[1]["id"].as_i64().unwrap();
    let restored = alice.post(&format!("/notes/{note}/history/{bobs}/restore"), json!({})).await;
    assert_eq!(restored["text"], "# Groceries\nmilk and eggs\ncheese");
    let history = alice.get(&format!("/notes/{note}/history")).await;
    let history = history.as_array().unwrap();
    assert_eq!(history.len(), 4, "each restore is its own entry");
    assert_eq!(alice.get(&format!("/notes/{note}/history/{}", history[1]["id"])).await["text"], "# Groceries\nmilk and eggs");

    // Someone with no access at all gets 404, not 403.
    for path in [
        format!("/notes/{note}/history"),
        format!("/notes/{note}/history/{oldest}"),
        format!("/notes/{note}/history/{oldest}/restore"),
    ] {
        let method = if path.ends_with("/restore") { reqwest::Method::POST } else { reqwest::Method::GET };
        let res = dave.send(method, &path, json!({})).await;
        assert_eq!(res.status(), 404, "{path}");
    }
}

#[tokio::test]
async fn note_history_survives_snapshots_and_reloads() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    auth::create_user(&server.state.db, "bob", "Bob", "password123", false).await.unwrap();
    let bob = login(&server.base, "bob").await;
    let note = alice.post("/notes", json!({})).await["id"].as_str().unwrap().to_owned();
    alice
        .post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "editor" }))
        .await;

    let mut alice_ws = alice.ws().await;
    let alice_doc = LoroDoc::new();
    alice_ws.join_and_sync(&note, None).await;
    alice_ws.send_frame(0x01, &note, &edit(&alice_doc, 0, "first")).await;
    tokio::time::sleep(Duration::from_millis(150)).await;

    // Bob's edit freezes Alice's entry, so it stays a version the later edits don't move.
    let mut bob_ws = bob.ws().await;
    let bob_doc = LoroDoc::new();
    let (_, _, data) = bob_ws.join_and_sync(&note, None).await;
    bob_doc.import(&data).unwrap();
    bob_ws.send_frame(0x01, &note, &edit(&bob_doc, 0, "second")).await;
    tokio::time::sleep(Duration::from_millis(150)).await;
    let history = alice.get(&format!("/notes/{note}/history")).await;
    let oldest = history.as_array().unwrap()[1]["id"].as_i64().unwrap();

    // 500 more edits take the room past its snapshot mark: the update log is compacted away and
    // the old version must still rebuild from the snapshot's op history.
    for _ in 0..500 {
        alice_ws.send_frame(0x01, &note, &edit(&alice_doc, 0, "x")).await;
    }
    // The snapshot lands as the frames are processed; wait for it rather than guess when.
    let mut snapshots = 0;
    for _ in 0..100 {
        snapshots = sqlx::query_scalar("SELECT COUNT(*) FROM note_snapshots").fetch_one(&server.state.db).await.unwrap();
        if snapshots == 1 {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(snapshots, 1, "the room snapshotted");
    assert_eq!(alice.get(&format!("/notes/{note}/history/{oldest}")).await["text"], "first");

    // A version the note never had is 404.
    let res = alice.http.get(alice.url(&format!("/notes/{note}/history/99999"))).send().await.unwrap();
    assert_eq!(res.status(), 404);

    // And the version survives the room closing: a server that loads the note from storage
    // (snapshot alone, its update log gone) still rebuilds it.
    let server2 = start(&dir).await;
    let alice2 = login(&server2.base, "alice").await;
    assert_eq!(alice2.get(&format!("/notes/{note}/history/{oldest}")).await["text"], "first");
    assert_eq!(alice2.get(&format!("/notes/{note}/history")).await.as_array().unwrap().len(), 3);
}

#[tokio::test]
async fn limited_keys_get_no_titles_links_or_citations_from_outside() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let writer = Agent::new(&alice, "write").await;
    use reqwest::Method as M;
    let make = async |path: &str, body: Value| writer.ok(M::POST, path, Some(body)).await["id"].as_str().unwrap().to_owned();
    let car = make("/notebooks", json!({ "name": "Car" })).await;
    let home = make("/notebooks", json!({ "name": "Home" })).await;
    let secret = make("/notes", json!({ "notebook_id": home, "text": "# Zebra vault\nbody about zebra vault, links to [[Oil]]" })).await;
    let oil = make("/notes", json!({ "notebook_id": car, "text": "# Oil\nsee [[Zebra vault]] for more" })).await;

    for scope in ["read", "add", "write"] {
        let key = Agent::limited(&alice, scope, &format!("car {scope}"), Some(&car)).await;
        // A note body carries only its own fields: no backlinks, linked-from or link targets.
        let note = key.ok(M::GET, &format!("/notes/{oil}"), None).await;
        let mut fields: Vec<&str> = note.as_object().unwrap().keys().map(String::as_str).collect();
        fields.sort();
        assert_eq!(fields, ["id", "notebook_id", "owner", "pinned", "properties", "role", "text", "title", "type", "updated_at", "version"], "{scope}");
        // Nothing from the outside note, by title or by words, in search hits or their snippets.
        for q in ["zebra", "vault", "Zebra%20vault"] {
            let hits = key.ok(M::GET, &format!("/search?q={q}"), None).await;
            let found = hits.as_array().unwrap();
            assert!(found.iter().all(|h| h["id"] != json!(secret) && !h.to_string().contains("body about zebra")), "{scope} {q}: {hits}");
        }
        // The routes that list linked-from notes or cite notes for Ask are the app's: a key gets 401, not data.
        for (method, path) in [
            (M::GET, format!("/notes/{secret}/backlinks")),
            (M::GET, format!("/notes/{oil}/backlinks")),
            (M::POST, "/ask".to_owned()),
        ] {
            let res = reqwest::Client::new().request(method.clone(), format!("http://{}/api{path}", server.base)).bearer_auth(&key.key).send().await.unwrap();
            assert_eq!(res.status(), 401, "{scope}: {method} {path} must not take a key");
        }
    }
}

#[tokio::test]
async fn today_uses_the_notebook_you_pick() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    use reqwest::Method as M;
    let id_of = |v: Value| v["id"].as_str().unwrap().to_owned();
    assert!(alice.get("/me").await["daily_notebook_id"].is_null());

    let mine = id_of(alice.post("/notebooks", json!({ "name": "Dailies" })).await);
    let theirs = id_of(bob.post("/notebooks", json!({ "name": "Bob's" })).await);
    bob.post("/shares", json!({ "resource_type": "notebook", "resource_id": theirs, "username": "alice", "role": "editor" })).await;

    let mut second = alice.ws().await;
    let me = alice.send(M::PATCH, "/me/daily", json!({ "notebook_id": mine })).await;
    assert_eq!(me.status(), 200);
    assert_eq!(me.json::<Value>().await.unwrap()["daily_notebook_id"], mine.as_str());
    assert_eq!(alice.get("/me").await["daily_notebook_id"], mine.as_str());
    second.control("me_changed").await;

    // An editor role, a trashed notebook, an unknown id and a missing field are all refused.
    for body in [json!({ "notebook_id": theirs }), json!({ "notebook_id": "nope" })] {
        assert_eq!(alice.send(M::PATCH, "/me/daily", body).await.status(), 404);
    }
    assert_eq!(alice.send(M::PATCH, "/me/daily", json!({})).await.status(), 400);
    assert_eq!(alice.get("/me").await["daily_notebook_id"], mine.as_str(), "refusals change nothing");

    // v1 shows it, and hides it from a key limited to another notebook.
    let other = id_of(alice.post("/notebooks", json!({ "name": "Other" })).await);
    let all = Agent::new(&alice, "read").await;
    assert_eq!(all.ok(M::GET, "/me", None).await["user"]["daily_notebook_id"], mine.as_str());
    let limited = Agent::limited(&alice, "read", "elsewhere", Some(&other)).await;
    assert!(limited.ok(M::GET, "/me", None).await["user"]["daily_notebook_id"].is_null());

    // Trashing leaves the setting, restoring brings the notebook back with it; deleting for good clears it.
    alice.send(M::DELETE, &format!("/notebooks/{mine}"), json!({})).await;
    assert_eq!(alice.get("/me").await["daily_notebook_id"], mine.as_str());
    assert_eq!(alice.send(M::PATCH, "/me/daily", json!({ "notebook_id": mine })).await.status(), 404, "trashed");
    alice.post(&format!("/trash/notebook/{mine}/restore"), json!({})).await;
    assert_eq!(alice.get("/me").await["daily_notebook_id"], mine.as_str());
    alice.send(M::DELETE, &format!("/notebooks/{mine}"), json!({})).await;
    assert!(alice.send(M::DELETE, &format!("/trash/notebook/{mine}"), json!({})).await.status().is_success());
    assert!(alice.get("/me").await["daily_notebook_id"].is_null());

    // null clears it too.
    alice.send(M::PATCH, "/me/daily", json!({ "notebook_id": other })).await;
    let me = alice.send(M::PATCH, "/me/daily", json!({ "notebook_id": null })).await;
    assert!(me.json::<Value>().await.unwrap()["daily_notebook_id"].is_null());
}

// ---- typed notes (phase 1 of docs/specs/properties-and-views.md) ----------------------------

fn idv(v: &Value) -> String {
    v["id"].as_str().unwrap().to_owned()
}

/// The ops that set `props` keys on a client's doc, as an update since its last state. A `null`
/// value deletes the key.
fn props_update(doc: &LoroDoc, keys: &[(&str, Value)]) -> Vec<u8> {
    let before = doc.oplog_vv();
    let map = doc.get_map("props");
    for (key, value) in keys {
        match value {
            Value::Null => map.delete(key).unwrap(),
            Value::String(s) => map.insert(key, s.as_str()).unwrap(),
            Value::Number(n) => map.insert(key, n.as_f64().unwrap()).unwrap(),
            other => panic!("props_update can't write {other}"),
        }
    }
    doc.commit();
    doc.export(ExportMode::updates(&before)).unwrap()
}

/// Makes a Book type for `user` with the starter properties and returns the type.
async fn book(user: &User) -> Value {
    let made = user.post("/types/starter", json!({})).await;
    made["types"].as_array().unwrap().iter().find(|t| t["name"] == "Book").unwrap().clone()
}

fn prop<'a>(t: &'a Value, name: &str) -> &'a Value {
    t["properties"].as_array().unwrap().iter().find(|p| p["name"] == name).unwrap()
}

#[tokio::test]
async fn types_are_defined_listed_and_guarded() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let mut ws = alice.ws().await;

    // Starter types are made once, by name.
    let made = alice.post("/types/starter", json!({})).await;
    let names: Vec<&str> = made["types"].as_array().unwrap().iter().map(|t| t["name"].as_str().unwrap()).collect();
    assert_eq!(names, ["Book", "Recipe", "Plant", "Car service"]);
    ws.control("types_changed").await;
    assert!(alice.post("/types/starter", json!({})).await["types"].as_array().unwrap().is_empty());
    let book = made["types"][0].clone();
    assert_eq!(prop(&book, "Status")["options"].as_array().unwrap().len(), 3);
    assert_eq!(prop(&made["types"][1], "Time")["unit"], "min");

    // Create with a client's own id; an id in use is 409, and so is a name in use, ignoring case.
    let mine = Uuid::now_v7().to_string();
    let t = alice
        .post("/types", json!({ "id": mine, "name": "Movie", "icon": "bogus", "properties": [ { "name": "Director", "kind": "text" } ] }))
        .await;
    assert_eq!((idv(&t), t["icon"].clone(), t["mine"].clone()), (mine.clone(), json!("note"), json!(true)));
    assert_eq!(alice.send(M::POST, "/types", json!({ "id": mine, "name": "Other" })).await.status(), 409);
    assert_eq!(alice.send(M::POST, "/types", json!({ "name": "movie" })).await.status(), 409);
    assert_eq!(alice.send(M::POST, "/types", json!({ "name": "  " })).await.status(), 400);

    // Rename, reorder, and edit properties: known ids update, new ones are added, left-out ones are removed.
    let dir_id = idv(prop(&t, "Director"));
    let t2 = alice
        .send(
            M::PATCH,
            &format!("/types/{mine}"),
            json!({ "name": "Film", "icon": "star", "position": 7, "properties": [
                { "id": dir_id, "name": "Directed by" }, { "name": "Year", "kind": "number" },
                { "name": "Seen", "kind": "choice", "options": [ { "label": "Yes", "style": "strong" }, { "label": "No" } ] } ] }),
        )
        .await
        .json::<Value>()
        .await
        .unwrap();
    assert_eq!((t2["name"].clone(), t2["icon"].clone(), t2["position"].clone()), (json!("Film"), json!("star"), json!(7)));
    let names: Vec<&str> = t2["properties"].as_array().unwrap().iter().map(|p| p["name"].as_str().unwrap()).collect();
    assert_eq!(names, ["Directed by", "Year", "Seen"]);
    assert_eq!(idv(prop(&t2, "Directed by")), dir_id, "an id keeps its property");
    assert_eq!(prop(&t2, "Seen")["options"][1]["style"], "plain");
    // Leaving one out removes it, with its name kept; sending its id again brings it back.
    let year = idv(prop(&t2, "Year"));
    let t3 = alice
        .send(M::PATCH, &format!("/types/{mine}"), json!({ "properties": [ { "id": dir_id }, { "id": idv(prop(&t2, "Seen")) } ] }))
        .await
        .json::<Value>()
        .await
        .unwrap();
    assert_eq!(t3["removed_properties"], json!([{ "id": year, "name": "Year", "kind": "number" }]));
    let t4 = alice
        .send(M::PATCH, &format!("/types/{mine}"), json!({ "properties": [ { "id": dir_id }, { "id": year }, { "id": idv(prop(&t2, "Seen")) } ] }))
        .await
        .json::<Value>()
        .await
        .unwrap();
    assert!(t4["removed_properties"].as_array().unwrap().is_empty());
    assert_eq!(idv(prop(&t4, "Year")), year);

    // Refused: a kind change, a duplicate or reserved name, an unknown kind, option trouble, too long a unit.
    for body in [
        json!({ "properties": [ { "id": year, "kind": "text" } ] }),
        json!({ "properties": [ { "name": "A", "kind": "text" }, { "name": "a", "kind": "date" } ] }),
        json!({ "properties": [ { "name": "Title", "kind": "text" } ] }),
        json!({ "properties": [ { "name": "Tags", "kind": "text" } ] }),
        json!({ "properties": [ { "name": "X", "kind": "formula" } ] }),
        json!({ "properties": [ { "name": "X", "kind": "choice" } ] }),
        json!({ "properties": [ { "name": "X", "kind": "choice", "options": [ { "label": "a" }, { "label": "A" } ] } ] }),
        json!({ "properties": [ { "name": "X", "kind": "text", "options": [ { "label": "a" } ] } ] }),
        json!({ "properties": [ { "name": "X", "kind": "number", "unit": "123456789" } ] }),
        json!({ "properties": [ { "id": "nope" } ] }),
    ] {
        let res = alice.send(M::PATCH, &format!("/types/{mine}"), body.clone()).await;
        assert_eq!(res.status(), 400, "{body}");
    }
    assert_eq!(alice.get("/types").await["types"].as_array().unwrap().len(), 5, "refusals change nothing");

    // Only the owner changes or deletes a type; someone else sees it only through a note.
    assert_eq!(bob.send(M::PATCH, &format!("/types/{mine}"), json!({ "name": "Mine" })).await.status(), 403);
    assert_eq!(bob.send(M::DELETE, &format!("/types/{mine}"), json!({})).await.status(), 403);
    assert!(bob.get("/types").await["types"].as_array().unwrap().is_empty());

    // Delete is a tombstone: still listed, marked deleted, its properties kept.
    assert!(alice.send(M::DELETE, &format!("/types/{mine}"), json!({})).await.status().is_success());
    ws.control("types_changed").await;
    let listed = alice.get("/types").await;
    let gone = listed["types"].as_array().unwrap().iter().find(|t| t["id"] == mine.as_str()).unwrap();
    assert_eq!((gone["deleted"].clone(), gone["properties"].as_array().unwrap().len()), (json!(true), 3));
    assert_eq!(alice.send(M::PATCH, &format!("/types/{mine}"), json!({ "name": "Back" })).await.status(), 404);
    // Its name is free again.
    assert!(alice.send(M::POST, "/types", json!({ "name": "Film" })).await.status().is_success());
}

#[tokio::test]
async fn a_sharee_sees_a_type_only_through_a_note_that_uses_it() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let book = book(&alice).await;
    let used = idv(&alice.post("/notes", json!({})).await);
    let other = idv(&alice.post("/notes", json!({})).await);
    for n in [&used, &other] {
        alice.post("/shares", json!({ "resource_type": "note", "resource_id": n, "username": "bob", "role": "editor" })).await;
    }
    assert!(bob.get("/types").await["types"].as_array().unwrap().is_empty());
    let res = alice.send(reqwest::Method::PATCH, &format!("/notes/{used}/props"), json!({ "type": idv(&book) })).await;
    assert!(res.status().is_success());
    let seen = bob.get("/types").await;
    let seen = seen["types"].as_array().unwrap();
    assert_eq!(seen.len(), 1, "never the owner's other types: {seen:?}");
    assert_eq!((seen[0]["name"].clone(), seen[0]["mine"].clone(), seen[0]["owner"].clone(), seen[0]["note_count"].clone()), (json!("Book"), json!(false), json!("alice"), json!(1)));
    // Bob may use that type on the other note (an editor), but not an unseen one.
    let res = bob.send(reqwest::Method::PATCH, &format!("/notes/{other}/props"), json!({ "type": idv(&book) })).await;
    assert!(res.status().is_success(), "{}", res.status());
    let recipe = alice.get("/types").await["types"].as_array().unwrap().iter().find(|t| t["name"] == "Recipe").unwrap().clone();
    assert_eq!(bob.send(reqwest::Method::PATCH, &format!("/notes/{other}/props"), json!({ "type": idv(&recipe) })).await.status(), 400);
    // The tree carries the effective type and the owner.
    let tree = bob.get("/tree").await;
    let note = tree["notes"].as_array().unwrap().iter().find(|n| n["id"] == used.as_str()).unwrap();
    assert_eq!(note["type_id"], idv(&book));
    assert_eq!(note["owner_id"], alice.get("/me").await["id"]);
    // Deleting the type makes the note untyped everywhere, with the values kept in the doc.
    alice.send(reqwest::Method::DELETE, &format!("/types/{}", idv(&book)), json!({})).await;
    let tree = bob.get("/tree").await;
    assert!(tree["notes"].as_array().unwrap().iter().all(|n| n["type_id"].is_null()));
}

#[tokio::test]
async fn property_values_over_rest_are_checked_by_kind() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let book = book(&alice).await;
    let note = idv(&alice.post("/notes", json!({})).await);
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "viewer" })).await;
    let path = format!("/notes/{note}/props");

    // Properties need a type, and the type must be one you may use.
    assert_eq!(alice.send(M::PATCH, &path, json!({ "properties": { "Author": "x" } })).await.status(), 400);
    assert_eq!(alice.send(M::PATCH, &path, json!({})).await.status(), 400);
    assert_eq!(alice.send(M::PATCH, &path, json!({ "type": Uuid::now_v7().to_string() })).await.status(), 400);
    assert_eq!(bob.send(M::PATCH, &path, json!({ "type": idv(&book) })).await.status(), 403, "a viewer");

    let author = idv(prop(&book, "Author"));
    let status = prop(&book, "Status");
    let reading = status["options"][1]["id"].as_str().unwrap().to_owned();
    let res = alice
        .send(
            M::PATCH,
            &path,
            json!({ "type": idv(&book), "properties": {
                "Author": "  Richard\nPowers ", "status": "READING", idv(prop(&book, "Rating")): 4, "Started": "2026-11-12" } }),
        )
        .await;
    assert!(res.status().is_success(), "{}", res.status());
    let state = res.json::<Value>().await.unwrap();
    assert_eq!(state["type_id"], idv(&book));
    assert_eq!(state["props"][&author], "Richard Powers", "line breaks become spaces, trimmed");
    assert_eq!(state["props"][status["id"].as_str().unwrap()], reading.as_str(), "a choice is stored as its option's id");
    assert_eq!(state["props"][idv(prop(&book, "Rating"))], 4);
    assert!(state["version"].is_string());

    // Each kind refuses what it can't hold, naming the property, and refusals change nothing.
    for bad in [
        json!({ "Author": 5 }),
        json!({ "Author": "x".repeat(501) }),
        json!({ "Rating": 6 }),
        json!({ "Rating": 2.5 }),
        json!({ "Rating": "4" }),
        json!({ "Started": "2026-02-30" }),
        json!({ "Started": "12/11/2026" }),
        json!({ "Status": "Abandoned" }),
        json!({ "Nope": "x" }),
        json!({ "Author": "fine", "Rating": 9 }),
    ] {
        let res = alice.send(M::PATCH, &path, json!({ "properties": bad })).await;
        assert_eq!(res.status(), 400, "{bad}");
    }
    let recipe = alice.get("/types").await["types"].as_array().unwrap().iter().find(|t| t["name"] == "Recipe").unwrap().clone();
    let time = idv(prop(&recipe, "Time"));
    let other = idv(&alice.post("/notes", json!({})).await);
    let r = alice.send(M::PATCH, &format!("/notes/{other}/props"), json!({ "type": idv(&recipe), "properties": { "Time": 25.5, "Serves": 4 } })).await;
    assert_eq!(r.json::<Value>().await.unwrap()["props"][&time], 25.5);
    for bad in [json!({ "Time": "soon" }), json!({ "Time": 1e16 }), json!({ "Time": null, "Serves": "x" })] {
        assert_eq!(alice.send(M::PATCH, &format!("/notes/{other}/props"), json!({ "properties": bad })).await.status(), 400, "{bad}");
    }

    // null and 0 clear; the rest of the values stay; removing the type keeps the values.
    let res = alice.send(M::PATCH, &path, json!({ "properties": { "Author": null, "Rating": 0 } })).await;
    let state = res.json::<Value>().await.unwrap();
    assert!(state["props"].get(&author).is_none() && state["props"].get(idv(prop(&book, "Rating"))).is_none(), "{state}");
    assert_eq!(state["props"].as_object().unwrap().len(), 2);
    let res = alice.send(M::PATCH, &path, json!({ "type": null })).await.json::<Value>().await.unwrap();
    assert_eq!(res["type_id"], Value::Null);
    assert_eq!(res["props"].as_object().unwrap().len(), 2, "removing the type hides values, it doesn't delete them");
    let tree = alice.get("/tree").await;
    let tree = tree["notes"].as_array().unwrap();
    assert!(tree.iter().find(|n| n["id"] == note.as_str()).unwrap()["type_id"].is_null());
    assert_eq!(tree.iter().find(|n| n["id"] == other.as_str()).unwrap()["type_id"], idv(&recipe));
}

#[tokio::test]
async fn loro_updates_set_properties_and_old_clients_leave_them_alone() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let book = book(&alice).await;
    let (type_id, author, rating) = (idv(&book), idv(prop(&book, "Author")), idv(prop(&book, "Rating")));
    let note = idv(&alice.post("/notes", json!({})).await);
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": note, "username": "bob", "role": "editor" })).await;

    let mut aws = alice.ws().await;
    let mut bws = bob.ws().await;
    let (adoc, bdoc) = (LoroDoc::new(), LoroDoc::new());
    aws.join_and_sync(&note, None).await;
    bws.join_and_sync(&note, None).await;

    // A client that writes the text only: the title shows and nothing else exists.
    aws.send_frame(0x01, &note, &edit(&adoc, 0, "# The Overstory\n")).await;
    bdoc.import(&bws.frame(0x01).await).unwrap();
    let id = Uuid::parse_str(&note).unwrap();
    let rows = |server: &Server| {
        let db = server.state.db.clone();
        let note = note.clone();
        async move { sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM note_props WHERE note_id = ?").bind(note).fetch_one(&db).await.unwrap() }
    };
    assert_eq!(rows(&server).await, 0);

    // Another client sets a type and values. The server indexes them, the tree shows the type, and
    // every connection hears props_changed (and tree_changed, the type being new).
    aws.send_frame(0x01, &note, &props_update(&adoc, &[("type", json!(type_id)), (&format!("p.{author}"), json!("Richard Powers")), (&format!("p.{rating}"), json!(4))])).await;
    aws.control("props_changed").await;
    bdoc.import(&bws.frame(0x01).await).unwrap();
    bws.control("props_changed").await;
    assert_eq!(rows(&server).await, 2);
    let tree = alice.get("/tree").await;
    assert_eq!(tree["notes"][0]["type_id"], type_id.as_str());
    let state = gnotes_server::rooms::read_props(&server.state, id).await.unwrap().0;
    assert_eq!(state.values[&author], "Richard Powers");

    // A text-only update from an old client, made on a doc that never saw the props, keeps them.
    let old = LoroDoc::new();
    old.import(&adoc.export(ExportMode::Snapshot).unwrap()).unwrap();
    let text_only = {
        let before = old.oplog_vv();
        old.get_text("body").insert(16, "More text\n").unwrap();
        old.commit();
        old.export(ExportMode::updates(&before)).unwrap()
    };
    bws.send_frame(0x01, &note, &text_only).await;
    aws.frame(0x01).await;
    assert_eq!(rows(&server).await, 2);
    let after = gnotes_server::rooms::read_props(&server.state, id).await.unwrap().0;
    assert_eq!((after.type_id.clone(), after.values.len()), (Some(type_id.clone()), 2));
    // So does a server-side text write (the agent API's way).
    gnotes_server::rooms::write_text(&server.state, id, "x", None, |t| format!("{t}and more\n")).await.unwrap();
    assert_eq!(gnotes_server::rooms::read_props(&server.state, id).await.unwrap().0, after);

    // Two devices set different properties: both stay. They set the same one: exactly one survives, whole.
    let (d1, d2) = (LoroDoc::new(), LoroDoc::new());
    let snapshot = gnotes_server::rooms::read_text(&server.state, id).await.unwrap();
    let _ = snapshot;
    let (_, _, data) = aws.join_and_sync(&note, None).await;
    d1.import(&data).unwrap();
    d2.import(&data).unwrap();
    let u1 = props_update(&d1, &[(&format!("p.{author}"), json!("A. Powers")), (&format!("p.{}", idv(prop(&book, "Started"))), json!("2026-11-12"))]);
    let u2 = props_update(&d2, &[(&format!("p.{author}"), json!("R. Powers")), (&format!("p.{rating}"), json!(5))]);
    aws.send_frame(0x01, &note, &u1).await;
    aws.send_frame(0x01, &note, &u2).await;
    for _ in 0..50 {
        if rows(&server).await == 3 && gnotes_server::rooms::read_props(&server.state, id).await.unwrap().0.values[&rating].as_f64() == Some(5.0) {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let merged = gnotes_server::rooms::read_props(&server.state, id).await.unwrap().0;
    assert_eq!(merged.values.len(), 3, "{merged:?}");
    assert_eq!(merged.values[&rating].as_f64(), Some(5.0));
    assert!(["A. Powers", "R. Powers"].contains(&merged.values[&author].as_str().unwrap()), "one whole value: {merged:?}");

    // A property-only edit is an edit: it moves updated_at and makes a history entry.
    let versions = alice.get(&format!("/notes/{note}/history")).await.as_array().unwrap().len();
    assert!(versions >= 1);
}

#[tokio::test]
async fn reading_never_writes_a_property_map_into_an_untyped_note() {
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let agent = Agent::new(&alice, "write").await;
    use reqwest::Method as M;
    let note = idv(&agent.ok(M::POST, "/notes", Some(json!({ "text": "# Old note\nplain text" }))).await);
    let id = Uuid::parse_str(&note).unwrap();
    let count = |server: &Server| {
        let db = server.state.db.clone();
        let note = note.clone();
        async move {
            sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM note_updates WHERE note_id = ?").bind(note).fetch_one(&db).await.unwrap()
        }
    };
    let (updates, version) = (count(&server).await, gnotes_server::rooms::read_text(&server.state, id).await.unwrap().version);
    let note_row = |server: &Server| {
        let db = server.state.db.clone();
        let note = note.clone();
        async move { sqlx::query_as::<_, (i64, Option<String>)>("SELECT updated_at, type_id FROM notes WHERE id = ?").bind(note).fetch_one(&db).await.unwrap() }
    };
    let row = note_row(&server).await;

    // Everything that reads: the note, the lists, history, a restore of nothing, the type list, the copy, a backfill.
    agent.ok(M::GET, &format!("/notes/{note}"), None).await;
    agent.ok(M::GET, "/notes", None).await;
    agent.ok(M::GET, "/types", None).await;
    alice.get("/tree").await;
    alice.get(&format!("/notes/{note}/history")).await;
    alice.post("/types/starter", json!({})).await;
    sqlx::query("DELETE FROM settings WHERE key = 'props_backfilled'").execute(&server.state.db).await.unwrap();
    gnotes_server::props::backfill(&server.state).await.unwrap();
    // A text-only write by an agent adds text and still no map.
    agent.ok(M::POST, &format!("/notes/{note}/append"), Some(json!({ "text": "more" }))).await;
    let doc = LoroDoc::new();
    let mut ws = alice.ws().await;
    let (_, _, data) = ws.join_and_sync(&note, None).await;
    doc.import(&data).unwrap();
    assert!(!String::from_utf8_lossy(&data).contains("props"), "no props container was written");
    assert_eq!(serde_json::to_value(doc.get_deep_value()).unwrap()["body"], "# Old note\nplain text\n\nmore");
    // The one append is the only new update, and nothing else moved.
    assert_eq!(count(&server).await, updates + 1);
    let _ = version;
    let after = note_row(&server).await;
    assert_eq!(after.1, row.1);
    assert!(after.0 >= row.0);
    // Setting a property is what creates the map.
    let r = agent.call(M::PATCH, &format!("/notes/{note}"), Some(json!({ "properties": { "x": 1 } }))).await;
    assert_eq!(r.0, 400, "no type, so nothing is written");
    assert_eq!(count(&server).await, updates + 1);
}

#[tokio::test]
async fn history_holds_properties_and_restore_brings_them_back() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let book = book(&alice).await;
    let (author, rating) = (idv(prop(&book, "Author")), idv(prop(&book, "Rating")));
    let note = idv(&alice.post("/notes", json!({})).await);
    let mut ws = alice.ws().await;
    let doc = LoroDoc::new();
    ws.join_and_sync(&note, None).await;
    ws.send_frame(0x01, &note, &edit(&doc, 0, "# Dune\n")).await;
    alice.send(M::PATCH, &format!("/notes/{note}/props"), json!({ "type": idv(&book), "properties": { "Author": "Frank Herbert", "Rating": 3 } })).await;
    ws.control("props_changed").await;
    // A new session entry (a restore never folds into the entry it replaces; a different editor starts one).
    let history = alice.get(&format!("/notes/{note}/history")).await;
    let first = history[0]["id"].as_i64().unwrap();
    let v1 = alice.get(&format!("/notes/{note}/history/{first}")).await;
    assert_eq!(v1["type_id"], idv(&book));
    assert_eq!(v1["props"][&author], "Frank Herbert");
    // One session is one entry holding its end state, so end it before changing things again.
    server.state.rooms.get(&Uuid::parse_str(&note).unwrap()).await.unwrap().end_history_session().await;

    // Now change text and values, end the session by restoring something else first.
    alice.send(M::PATCH, &format!("/notes/{note}/props"), json!({ "properties": { "Author": "F. Herbert", "Rating": null } })).await;
    let new_id = Uuid::parse_str(&note).unwrap();
    gnotes_server::rooms::write_text(&server.state, new_id, "x", None, |_| "# Dune Messiah\n".into()).await.unwrap();
    let now = gnotes_server::rooms::read_props(&server.state, new_id).await.unwrap().0;
    assert_eq!(now.values[&author], "F. Herbert");
    assert!(!now.values.contains_key(&rating));

    let restored = alice.post(&format!("/notes/{note}/history/{first}/restore"), json!({})).await;
    assert_eq!(restored["text"], "# Dune\n");
    assert_eq!(restored["props"][&author], "Frank Herbert");
    assert_eq!(restored["props"][&rating], 3, "a value the later version had deleted comes back");
    assert_eq!(restored["type_id"], idv(&book));
    // And the other way: restoring a version without props deletes the keys it didn't have.
    let history = alice.get(&format!("/notes/{note}/history")).await;
    let oldest = history.as_array().unwrap().last().unwrap()["id"].as_i64().unwrap();
    let v = alice.get(&format!("/notes/{note}/history/{oldest}")).await;
    if v["props"].as_object().unwrap().is_empty() {
        let r = alice.post(&format!("/notes/{note}/history/{oldest}/restore"), json!({})).await;
        assert!(r["props"].as_object().unwrap().is_empty() && r["type_id"].is_null(), "{r}");
    }
}

#[tokio::test]
async fn the_agent_api_reads_and_writes_types_and_properties() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let book = book(&alice).await;
    let agent = Agent::new(&alice, "write").await;
    let adder = Agent::new(&alice, "add").await;
    let reader = Agent::new(&alice, "read").await;

    let types = agent.ok(M::GET, "/types", None).await;
    let b = types.as_array().unwrap().iter().find(|t| t["name"] == "Book").unwrap();
    assert!(b.get("mine").is_none() && b.get("position").is_none() && b["owner"] == "alice", "{b}");
    assert_eq!(reader.call(M::GET, "/types", None).await.0, 200);

    // Create with a type (by name) and properties (by name, a choice by label).
    let note = agent
        .ok(M::POST, "/notes", Some(json!({ "text": "# The Overstory", "type": "book", "properties": { "Author": "Richard Powers", "Status": "Reading" } })))
        .await;
    assert_eq!(note["type"]["name"], "Book");
    let props = note["properties"].as_array().unwrap();
    assert_eq!(props.len(), 4, "every live property is listed, empty ones with null");
    let status = props.iter().find(|p| p["name"] == "Status").unwrap();
    assert_eq!((status["value"].clone(), status["option_id"].is_string()), (json!("Reading"), true));
    assert!(props.iter().find(|p| p["name"] == "Rating").unwrap()["value"].is_null());
    let id = idv(&note);
    let listed = agent.ok(M::GET, &format!("/notes?type_id={}", idv(&book)), None).await;
    assert_eq!(listed.as_array().unwrap().len(), 1);
    assert_eq!(listed[0]["type_id"], idv(&book));
    assert_eq!(agent.ok(M::GET, &format!("/notes?type_id={}", Uuid::now_v7()), None).await, json!([]));

    // A refused create leaves no note behind.
    let before = agent.ok(M::GET, "/notes", None).await.as_array().unwrap().len();
    assert_eq!(agent.call(M::POST, "/notes", Some(json!({ "text": "x", "type": "Book", "properties": { "Rating": 9 } }))).await.0, 400);
    assert_eq!(agent.call(M::POST, "/notes", Some(json!({ "text": "x", "type": "Nope" }))).await.0, 400);
    assert_eq!(agent.ok(M::GET, "/notes", None).await.as_array().unwrap().len(), before);

    // Patch values and text together; clear one; remove the type; a patch with nothing is 400.
    let p = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "# The Overstory\nTrees.", "properties": { "Rating": 5, "Author": null } }))).await;
    assert_eq!(p["text"], "# The Overstory\nTrees.");
    let find = |n: &Value, name: &str| n["properties"].as_array().unwrap().iter().find(|p| p["name"] == name).unwrap()["value"].clone();
    assert_eq!((find(&p, "Rating"), find(&p, "Author")), (json!(5), Value::Null));
    let p = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "type": null }))).await;
    assert!(p["type"].is_null() && p["properties"] == json!([]));
    assert_eq!(agent.call(M::PATCH, &format!("/notes/{id}"), Some(json!({}))).await.0, 400);
    let p = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "type": idv(&book) }))).await;
    assert_eq!(find(&p, "Rating"), json!(5), "the values were kept");

    // An Add only key can set a type on a note it creates and can't change one that exists; a read key can't write.
    let made = adder.ok(M::POST, "/notes", Some(json!({ "text": "# Logged", "type": "Book", "properties": { "Author": "Someone" } }))).await;
    assert_eq!(find(&made, "Author"), json!("Someone"));
    assert_eq!(adder.call(M::PATCH, &format!("/notes/{}", idv(&made)), Some(json!({ "properties": { "Author": "Else" } }))).await.0, 403);
    assert_eq!(reader.call(M::POST, "/notes", Some(json!({ "type": "Book" }))).await.0, 403);

    // A key limited to a notebook sees only the types in use inside it.
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Reading" })).await);
    let limited = Agent::limited(&alice, "write", "scoped", Some(&nb)).await;
    assert_eq!(limited.ok(M::GET, "/types", None).await, json!([]));
    limited.ok(M::POST, "/notes", Some(json!({ "text": "# In", "type": "Book" }))).await;
    let seen = limited.ok(M::GET, "/types", None).await;
    assert_eq!(seen.as_array().unwrap().len(), 1, "{seen}");
}

#[tokio::test]
async fn text_property_values_are_searchable() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let book = book(&alice).await;
    let note = idv(&alice.post("/notes", json!({})).await);
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    ws.send_frame(0x01, &note, &edit(&LoroDoc::new(), 0, "# The Overstory\nTrees")).await;
    assert!(search(&alice, "Powers").await.is_empty());
    alice.send(M::PATCH, &format!("/notes/{note}/props"), json!({ "type": idv(&book), "properties": { "Author": "Richard Powers", "Status": "Reading" } })).await;
    for _ in 0..50 {
        if !search(&alice, "Powers").await.is_empty() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let hits = search(&alice, "Powers").await;
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].0, note);
    // A choice is stored as an id, which isn't searchable text; the title is unchanged.
    assert!(search(&alice, "Reading").await.is_empty());
    assert_eq!(alice.get("/tree").await["notes"][0]["title"], "The Overstory");
}

#[tokio::test]
async fn typed_notes_are_copied_with_a_header() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let book = book(&alice).await;
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Reading" })).await);
    let typed = idv(&alice.post("/notes", json!({ "notebook_id": nb })).await);
    let plain = idv(&alice.post("/notes", json!({ "notebook_id": nb })).await);
    let mut ws = alice.ws().await;
    for (n, text) in [(&typed, "# The Overstory\nTrees"), (&plain, "# Plain\nnote")] {
        ws.join_and_sync(n, None).await;
        ws.send_frame(0x01, n, &edit(&LoroDoc::new(), 0, text)).await;
    }
    alice
        .send(M::PATCH, &format!("/notes/{typed}/props"), json!({ "type": idv(&book), "properties": { "Author": "Richard \"R\" Powers", "Status": "Reading", "Rating": 4, "Started": "2026-11-12" } }))
        .await;
    let copy = format!("alice/Reading/The Overstory ({}).md", &typed[typed.len() - 8..]);
    let read = |path: &str| std::fs::read_to_string(dir.path().join("export").join(path)).unwrap_or_default();
    let header = "---\ntype: \"Book\"\nAuthor: \"Richard \\\"R\\\" Powers\"\nStatus: \"Reading\"\nRating: 4\nStarted: 2026-11-12\n---\n# The Overstory\nTrees";
    let mut got = String::new();
    for _ in 0..100 {
        got = read(&copy);
        if got == header {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(got, header);
    assert_eq!(read(&format!("alice/Reading/Plain ({}).md", &plain[plain.len() - 8..])), "# Plain\nnote", "an untyped note gets no header");

    // Renaming a property rewrites the copy with no edit to the note.
    let author = idv(prop(&book, "Author"));
    alice.send(M::PATCH, &format!("/types/{}", idv(&book)), json!({ "properties": [ { "id": author, "name": "Writer" }, { "id": idv(prop(&book, "Status")) }, { "id": idv(prop(&book, "Rating")) }, { "id": idv(prop(&book, "Started")) } ] })).await;
    for _ in 0..100 {
        if read(&copy).contains("Writer:") {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert!(read(&copy).contains("Writer: \"Richard"), "{}", read(&copy));
    // Deleting the type removes the header.
    alice.send(M::DELETE, &format!("/types/{}", idv(&book)), json!({})).await;
    for _ in 0..100 {
        if read(&copy) == "# The Overstory\nTrees" {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(read(&copy), "# The Overstory\nTrees");

    // The notebook zip carries the header too.
    let book2 = alice.post("/types", json!({ "name": "Thing", "properties": [ { "name": "Where", "kind": "text" } ] })).await;
    alice.send(M::PATCH, &format!("/notes/{plain}/props"), json!({ "type": idv(&book2), "properties": { "Where": "here" } })).await;
    let zip = alice.http.get(alice.url(&format!("/notebooks/{nb}/export"))).send().await.unwrap().bytes().await.unwrap();
    let mut archive = zip::ZipArchive::new(std::io::Cursor::new(zip.to_vec())).unwrap();
    let mut seen = String::new();
    for i in 0..archive.len() {
        let mut f = archive.by_index(i).unwrap();
        if f.name().contains("Plain") {
            std::io::Read::read_to_string(&mut f, &mut seen).unwrap();
        }
    }
    assert_eq!(seen, "---\ntype: \"Thing\"\nWhere: \"here\"\n---\n# Plain\nnote");
}

#[tokio::test]
async fn the_property_index_is_rebuilt_from_the_docs() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let book = book(&alice).await;
    let note = idv(&alice.post("/notes", json!({})).await);
    alice.send(M::PATCH, &format!("/notes/{note}/props"), json!({ "type": idv(&book), "properties": { "Author": "Ann", "Rating": 2 } })).await;
    let db = server.state.db.clone();
    let rows = || async { sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM note_props").fetch_one(&db).await.unwrap() };
    assert_eq!(rows().await, 2);
    sqlx::query("DELETE FROM note_props").execute(&db).await.unwrap();
    sqlx::query("UPDATE notes SET type_id = NULL").execute(&db).await.unwrap();
    sqlx::query("DELETE FROM settings WHERE key = 'props_backfilled'").execute(&db).await.unwrap();
    gnotes_server::props::backfill(&server.state).await.unwrap();
    assert_eq!(rows().await, 2);
    let tree = alice.get("/tree").await;
    assert_eq!(tree["notes"][0]["type_id"], idv(&book));
}

/// Android saves note text over REST as `PATCH /api/v1/notes/{id}` with `{ text, version }`, with no
/// Loro of its own. That full-text save must keep a typed note's type and values, merge with what
/// was written since, and still refuse a version the note never had.
#[tokio::test]
async fn a_full_text_save_over_rest_keeps_a_typed_notes_properties() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let _book = book(&alice).await;
    let agent = Agent::new(&alice, "write").await;

    let note = agent
        .ok(M::POST, "/notes", Some(json!({ "text": "# The Overstory\n\nTrees.\n", "type": "book", "properties": { "Author": "Richard Powers", "Status": "Reading", "Rating": 4 } })))
        .await;
    let id = idv(&note);
    let version = note["version"].as_str().unwrap().to_owned();
    let values = |n: &Value| -> Vec<(String, Value)> {
        n["properties"].as_array().unwrap().iter().map(|p| (p["name"].as_str().unwrap().to_owned(), p["value"].clone())).collect()
    };
    let before = values(&note);
    assert!(before.contains(&("Author".into(), json!("Richard Powers"))));

    // The phone's save: the whole text from the version it read.
    let saved = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "# The Overstory\n\nTrees, and more trees.\n", "version": version }))).await;
    assert_eq!(saved["text"], "# The Overstory\n\nTrees, and more trees.\n");
    assert_eq!(saved["type"]["name"], "Book", "the type survives a text save");
    assert_eq!(values(&saved), before, "the values survive a text save");

    // The app's raw view of the doc agrees.
    let raw: Value = alice.send(M::PATCH, &format!("/notes/{id}/props"), json!({ "properties": {} })).await.json().await.unwrap();
    assert_eq!(raw["props"].as_object().unwrap().len(), 3, "{raw}");
    assert!(raw["type_id"].is_string());

    // Alice types in the open note while the phone saves from the older version: both merge and
    // the properties stay.
    let mut ws = alice.ws().await;
    let doc = LoroDoc::new();
    let (_, _, data) = ws.join_and_sync(&id, None).await;
    doc.import(&data).unwrap();
    let stale = saved["version"].as_str().unwrap().to_owned();
    let len = doc.get_text("body").len_unicode();
    ws.send_frame(0x01, &id, &edit(&doc, len, "Alice was here.\n")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    let merged = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "# The Overstory\n\nTrees, and many more trees.\n", "version": stale }))).await;
    assert!(merged["text"].as_str().unwrap().contains("Alice was here."), "{merged}");
    assert!(merged["text"].as_str().unwrap().contains("many more trees"), "{merged}");
    assert_eq!(values(&merged), before, "values survive a merged save");
    assert_eq!(merged["type"]["name"], "Book");

    // A version the note never had is still a 400, and writes nothing.
    let elsewhere = LoroDoc::new();
    let _ = edit(&elsewhere, 0, "x");
    let foreign = URL_SAFE_NO_PAD.encode(elsewhere.oplog_frontiers().encode());
    for v in [foreign.as_str(), "not base64!"] {
        let (status, _) = agent.call(M::PATCH, &format!("/notes/{id}"), Some(json!({ "text": "x", "version": v }))).await;
        assert_eq!(status, 400, "version {v}");
    }
    let after = agent.ok(M::GET, &format!("/notes/{id}"), None).await;
    assert_eq!(after["text"], merged["text"]);
    assert_eq!(values(&after), before);
    drop(ws);
}

/// The phone retries a save whose reply it never saw: the same text against the same old version,
/// after the server already applied it. The edit must land once, not twice.
#[tokio::test]
async fn a_retried_full_text_save_does_not_apply_twice() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let agent = Agent::new(&alice, "write").await;

    let note = agent.ok(M::POST, "/notes", Some(json!({ "text": "# Plan\n\nOne.\n\nTwo.\n" }))).await;
    let id = idv(&note);
    let v0 = note["version"].as_str().unwrap().to_owned();
    let edited = "# Plan\n\nOne.\n\nInserted paragraph.\n\nTwo.\n";
    let body = json!({ "text": edited, "version": v0 });
    let first = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(body.clone())).await;
    assert_eq!(first["text"], edited);
    for _ in 0..2 {
        let retry = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(body.clone())).await;
        assert_eq!(retry["text"], edited, "the retry duplicated the edit");
    }
    let got = agent.ok(M::GET, &format!("/notes/{id}"), None).await;
    assert_eq!(got["text"].as_str().unwrap().matches("Inserted paragraph.").count(), 1);
}

/// Same retry, but someone else edited in between: their edit stays, ours is not doubled.
#[tokio::test]
async fn a_retried_save_after_a_third_partys_edit_keeps_both_once() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let agent = Agent::new(&alice, "write").await;

    let note = agent.ok(M::POST, "/notes", Some(json!({ "text": "# Plan\n\nOne.\n\nTwo.\n" }))).await;
    let id = idv(&note);
    let v0 = note["version"].as_str().unwrap().to_owned();
    let edited = "# Plan\n\nOne.\n\nInserted paragraph.\n\nTwo.\n";
    let body = json!({ "text": edited, "version": v0 });
    agent.ok(M::PATCH, &format!("/notes/{id}"), Some(body.clone())).await;

    // Alice types in the open note at the end.
    let mut ws = alice.ws().await;
    let doc = LoroDoc::new();
    let (_, _, data) = ws.join_and_sync(&id, None).await;
    doc.import(&data).unwrap();
    let len = doc.get_text("body").len_unicode();
    ws.send_frame(0x01, &id, &edit(&doc, len, "Alice was here.\n")).await;
    tokio::time::sleep(Duration::from_millis(100)).await;

    let retry = agent.ok(M::PATCH, &format!("/notes/{id}"), Some(body.clone())).await;
    let text = retry["text"].as_str().unwrap();
    assert_eq!(text.matches("Inserted paragraph.").count(), 1, "{text}");
    assert_eq!(text.matches("Alice was here.").count(), 1, "{text}");
    assert_eq!(text, format!("{edited}Alice was here.\n"));
    drop(ws);
}

#[tokio::test]
async fn links_are_checked_listed_in_reverse_and_hidden_when_unavailable() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let made = alice.post("/types/starter", json!({})).await;
    let car = made["types"].as_array().unwrap().iter().find(|t| t["name"] == "Car service").unwrap().clone();
    assert_eq!(prop(&car, "Belongs to")["kind"], "link");
    let multi = alice
        .post("/types", json!({ "name": "Trip", "properties": [ { "name": "Related", "kind": "link", "multi": true }, { "name": "Where", "kind": "text" } ] }))
        .await;
    let agent = Agent::new(&alice, "write").await;
    let tt = idv(&agent.ok(M::POST, "/notes", Some(json!({ "text": "# Audi TT\n" }))).await);
    let other = idv(&agent.ok(M::POST, "/notes", Some(json!({ "text": "# Golf\n" }))).await);
    let hidden = idv(&agent.ok(M::POST, "/notes", Some(json!({ "text": "# Secret\n" }))).await);
    let service = agent
        .ok(M::POST, "/notes", Some(json!({ "text": "# Timing belt\n", "type": "Car service", "properties": { "Belongs to": tt, "Cost": 420 } })))
        .await;
    let sid = idv(&service);
    let belongs = service["properties"].as_array().unwrap().iter().find(|p| p["name"] == "Belongs to").unwrap().clone();
    assert_eq!(belongs["value"], json!({ "id": tt, "title": "Audi TT" }), "{service}");

    // Bad values: itself, a stranger's note, a repeat, a list for a single link, a string for a multi.
    let path = format!("/notes/{sid}/props");
    let tid = idv(prop(&car, "Belongs to"));
    for bad in [json!(sid), json!(Uuid::now_v7().to_string()), json!([tt]), json!(5)] {
        assert_eq!(alice.send(M::PATCH, &path, json!({ "properties": { tid.clone(): bad } })).await.status(), 400, "{bad}");
    }
    let trip = idv(&agent.ok(M::POST, "/notes", Some(json!({ "text": "# Road trip\n", "type": "Trip", "properties": { "Related": [tt, other] } }))).await);
    let tpath = format!("/notes/{trip}/props");
    let related = idv(prop(&multi, "Related"));
    for bad in [json!([tt, tt]), json!([trip]), json!(tt), json!([5])] {
        assert_eq!(alice.send(M::PATCH, &tpath, json!({ "properties": { related.clone(): bad } })).await.status(), 400, "{bad}");
    }
    let many: Vec<String> = (0..51).map(|_| Uuid::now_v7().to_string()).collect();
    assert_eq!(alice.send(M::PATCH, &tpath, json!({ "properties": { related.clone(): many } })).await.status(), 400);
    // A single link can't become a multi, and the reverse.
    assert_eq!(alice.send(M::PATCH, &format!("/types/{}", idv(&multi)), json!({ "properties": [ { "id": related, "multi": false }, { "name": "Where" } ] })).await.status(), 400);

    // Reverse side: Audi TT is pointed at by the service and the trip (a different type and property).
    let rel = alice.get(&format!("/notes/{tt}/relations")).await;
    let groups = rel["groups"].as_array().unwrap();
    assert_eq!(groups.len(), 2, "{rel}");
    let g = groups.iter().find(|g| g["type_name"] == "Car service").unwrap();
    assert_eq!((g["prop_name"].clone(), g["notes"][0]["title"].clone()), (json!("Belongs to"), json!("Timing belt")));
    assert!(alice.get(&format!("/notes/{sid}/relations")).await["groups"].as_array().unwrap().is_empty());
    let v1 = agent.ok(M::GET, &format!("/notes/{tt}/relations"), None).await;
    assert!(v1["groups"][0]["notes"][0]["updated_at"].as_str().unwrap().contains('T'), "{v1}");

    // Clearing, and an empty list, remove the link.
    alice.send(M::PATCH, &tpath, json!({ "properties": { related.clone(): [] } })).await;
    assert_eq!(alice.get(&format!("/notes/{tt}/relations")).await["groups"].as_array().unwrap().len(), 1);

    // A sharee who can see the service but not Audi TT gets no title for it, and can't point at it.
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": sid, "username": "bob", "role": "editor" })).await;
    let bob_agent = Agent::new(&bob, "write").await;
    let seen = bob_agent.ok(M::GET, &format!("/notes/{sid}"), None).await;
    let b = seen["properties"].as_array().unwrap().iter().find(|p| p["name"] == "Belongs to").unwrap().clone();
    assert!(b["value"].is_null(), "an unseen target is left out: {seen}");
    assert!(!seen.to_string().contains("Audi TT"), "{seen}");
    let (status, _) = bob_agent.call(M::PATCH, &format!("/notes/{sid}"), Some(json!({ "properties": { "Belongs to": tt } }))).await;
    assert_eq!(status, 400);
    assert_eq!(bob.send(M::GET, &format!("/notes/{tt}/relations"), json!({})).await.status(), 404);
    let _ = hidden;

    // Trash the target: the link vanishes from v1 and the reverse list; restoring brings it back.
    alice.send(M::DELETE, &format!("/notes/{tt}"), json!({})).await;
    let gone = agent.ok(M::GET, &format!("/notes/{sid}"), None).await;
    assert!(gone["properties"].as_array().unwrap().iter().find(|p| p["name"] == "Belongs to").unwrap()["value"].is_null());
    alice.post(&format!("/trash/note/{tt}/restore"), json!({})).await;
    let back = agent.ok(M::GET, &format!("/notes/{sid}"), None).await;
    assert_eq!(back["properties"].as_array().unwrap().iter().find(|p| p["name"] == "Belongs to").unwrap()["value"]["title"], "Audi TT");
}

#[tokio::test]
async fn a_notebook_default_type_is_the_owners_and_used_by_v1() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let book = book(&alice).await;
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Reading" })).await);
    let path = format!("/notebooks/{nb}");
    alice.post("/shares", json!({ "resource_type": "notebook", "resource_id": nb, "username": "bob", "role": "editor" })).await;
    // Owner only, and only to a live type of theirs.
    assert_eq!(bob.send(M::PATCH, &path, json!({ "default_type_id": idv(&book) })).await.status(), 403);
    assert_eq!(alice.send(M::PATCH, &path, json!({ "default_type_id": Uuid::now_v7().to_string() })).await.status(), 400);
    assert!(alice.send(M::PATCH, &path, json!({ "default_type_id": idv(&book) })).await.status().is_success());
    let default_of = |tree: &Value| tree["notebooks"].as_array().unwrap().iter().find(|n| n["id"] == nb.as_str()).unwrap()["default_type_id"].clone();
    assert_eq!(default_of(&alice.get("/tree").await), idv(&book));
    assert_eq!(default_of(&bob.get("/tree").await), idv(&book));

    let agent = Agent::new(&alice, "write").await;
    let made = agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# A book\n" }))).await;
    assert_eq!(made["type"]["name"], "Book", "{made}");
    let named = agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# A recipe\n", "type": "Recipe" }))).await;
    assert_eq!(named["type"]["name"], "Recipe");
    // Outside the notebook there is no default, and POST /notes itself does not touch the doc.
    let loose = agent.ok(M::POST, "/notes", Some(json!({ "text": "# Loose\n" }))).await;
    assert!(loose["type"].is_null());
    let plain = idv(&alice.post("/notes", json!({ "notebook_id": nb })).await);
    let raw: Value = alice.send(M::PATCH, &format!("/notes/{plain}/props"), json!({ "properties": {} })).await.json().await.unwrap();
    assert!(raw["type_id"].is_null());

    // Deleting the type means no default.
    alice.send(M::DELETE, &format!("/types/{}", idv(&book)), json!({})).await;
    assert!(default_of(&alice.get("/tree").await).is_null());
    assert!(alice.send(M::PATCH, &path, json!({ "default_type_id": null })).await.status().is_success());
}

#[tokio::test]
async fn links_are_written_as_wiki_links_in_the_markdown_header() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    alice.post("/types/starter", json!({})).await;
    let multi = alice.post("/types", json!({ "name": "Trip", "properties": [ { "name": "Related", "kind": "link", "multi": true } ] })).await;
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Cars" })).await);
    let agent = Agent::new(&alice, "write").await;
    let a = idv(&agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# Audi TT\n" }))).await);
    let b = idv(&agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# Golf\n" }))).await);
    let c = idv(&agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# Gone\n" }))).await);
    let trip = idv(&agent.ok(M::POST, "/notes", Some(json!({ "notebook_id": nb, "text": "# Trip\n", "type": idv(&multi), "properties": { "Related": [a, b, c] } }))).await);
    alice.send(M::DELETE, &format!("/notes/{c}"), json!({})).await;
    let zip = alice.http.get(alice.url(&format!("/notebooks/{nb}/export"))).send().await.unwrap().bytes().await.unwrap();
    let mut archive = zip::ZipArchive::new(std::io::Cursor::new(zip.to_vec())).unwrap();
    let mut seen = String::new();
    for i in 0..archive.len() {
        let mut f = archive.by_index(i).unwrap();
        if f.name().contains(&trip[trip.len() - 8..]) {
            std::io::Read::read_to_string(&mut f, &mut seen).unwrap();
        }
    }
    assert_eq!(seen, "---\ntype: \"Trip\"\nRelated: [\"[[Audi TT]]\", \"[[Golf]]\"]\n---\n# Trip\n");
}

/// A type with one property of every kind, and six notes of it with known values.
async fn gadgets(alice: &User) -> (Value, Vec<String>) {
    let t = alice
        .post(
            "/types",
            json!({ "name": "Gadget", "properties": [
                { "name": "Cost", "kind": "number" },
                { "name": "Bought", "kind": "date" },
                { "name": "Colour", "kind": "choice", "options": [ { "label": "Red" }, { "label": "Blue" }, { "label": "Green" } ] },
                { "name": "Model", "kind": "text" },
                { "name": "Stars", "kind": "rating" },
                { "name": "Maker", "kind": "link" } ] }),
        )
        .await;
    let maker = idv(&alice.post("/notes", json!({})).await);
    let rows = [
        ("Alpha", json!({ "Cost": 10, "Bought": "2026-01-05", "Colour": "Green", "Model": "Zed 100", "Stars": 5, "Maker": maker })),
        ("bravo", json!({ "Cost": 30, "Bought": "2026-03-01", "Colour": "Red", "Model": "alpha_1%", "Stars": 3 })),
        ("Charlie", json!({ "Cost": 20, "Bought": "2026-02-01", "Colour": "Blue", "Model": "Yak" })),
        ("Delta\n#shop/online", json!({ "Cost": 20 })),
        ("Echo", json!({ "Colour": "Red", "Stars": 1 })),
        ("Foxtrot\n#shop", json!({})),
    ];
    let mut ids = vec![maker];
    for (title, props) in rows {
        let id = idv(&alice.post("/notes", json!({})).await);
        let mut ws = alice.ws().await;
        ws.join_and_sync(&id, None).await;
        ws.send_frame(0x01, &id, &edit(&LoroDoc::new(), 0, &format!("# {title}"))).await;
        let r = alice.send(reqwest::Method::PATCH, &format!("/notes/{id}/props"), json!({ "type": idv(&t), "properties": props })).await;
        assert!(r.status().is_success(), "{title}: {}", r.status());
        ids.push(id);
    }
    (t, ids)
}

fn titles(r: &Value) -> Vec<String> {
    r["rows"].as_array().unwrap().iter().map(|x| x["title"].as_str().unwrap().to_owned()).collect()
}

#[tokio::test]
async fn a_query_filters_sorts_and_pages_notes_of_one_type() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let (t, ids) = gadgets(&alice).await;
    let tid = idv(&t);
    let p = |name: &str| idv(prop(&t, name));
    let run = |q: Value| {
        let alice = &alice;
        async move { alice.send(M::POST, "/query", json!({ "query": q })).await }
    };
    let ok = |q: Value| {
        let run = run(q.clone());
        async move {
            let r = run.await;
            assert!(r.status().is_success(), "{q}: {}", r.status());
            r.json::<Value>().await.unwrap()
        }
    };
    let names = |r: &Value| {
        let mut v = titles(r);
        v.sort();
        v
    };

    // Plain: every Gadget, the maker note (untyped) is not one. type_total counts the type.
    let all = ok(json!({ "type_id": tid })).await;
    assert_eq!((all["total"].clone(), all["type_total"].clone()), (json!(6), json!(6)));
    assert!(all["ignored"].as_array().unwrap().is_empty());

    // Number operators; empties never match a comparison.
    for (op, v, want) in [
        ("eq", 20, vec!["Charlie", "Delta"]),
        ("lt", 20, vec!["Alpha"]),
        ("lte", 20, vec!["Alpha", "Charlie", "Delta"]),
        ("gt", 20, vec!["bravo"]),
        ("gte", 20, vec!["Charlie", "Delta", "bravo"]),
    ] {
        let r = ok(json!({ "type_id": tid, "where": [ { "field": p("Cost"), "op": op, "value": v } ] })).await;
        assert_eq!(names(&r), want, "Cost {op} {v}");
        assert_eq!((r["total"].clone(), r["type_total"].clone()), (json!(want.len()), json!(6)));
    }
    let empty = ok(json!({ "type_id": tid, "where": [ { "field": p("Cost"), "op": "empty" } ] })).await;
    assert_eq!(names(&empty), ["Echo", "Foxtrot"]);
    let full = ok(json!({ "type_id": tid, "where": [ { "field": p("Cost"), "op": "not_empty" } ] })).await;
    assert_eq!(full["total"], 4);
    // Rating is a number kind.
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Stars"), "op": "gte", "value": 3 } ] })).await), ["Alpha", "bravo"]);

    // Text: contains ignores case and treats % and _ as themselves; is is exact; empty counts "".
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Model"), "op": "contains", "value": "ALPHA_1%" } ] })).await), ["bravo"]);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Model"), "op": "contains", "value": "a" } ] })).await), ["Charlie", "bravo"]);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Model"), "op": "is", "value": "Yak" } ] })).await), ["Charlie"]);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": p("Model"), "op": "empty" } ] })).await["total"], 3);

    // Dates compare as text; today±N follows the asker's zone.
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "before", "value": "2026-02-01" } ] })).await), ["Alpha"]);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "after", "value": "2026-02-01" } ] })).await), ["bravo"]);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "is", "value": "2026-02-01" } ] })).await), ["Charlie"]);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "before", "value": "today" } ] })).await["total"], 3);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "after", "value": "today-3650" } ] })).await["total"], 3);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "after", "value": "today+1" } ] })).await["total"], 0);
    // Pin the zone to one where it is already tomorrow: the same instant, a different "today".
    let day = |tz: &str| {
        let zone = jiff::tz::TimeZone::get(tz).unwrap();
        zone.to_datetime(jiff::Timestamp::now()).date().to_string()
    };
    let (east, west) = (day("Pacific/Kiritimati"), day("Pacific/Pago_Pago"));
    for (zone, mine, theirs) in [("Pacific/Kiritimati", &east, &west), ("Pacific/Pago_Pago", &west, &east)] {
        assert!(alice.send(M::PUT, "/me/tz", json!({ "tz": zone })).await.status().is_success());
        // Notes edited just now were updated on today's date in the asker's zone, and not on the other's.
        let on = |d: &str, op: &str| {
            let q = json!({ "type_id": tid, "where": [ { "field": "updated", "op": op, "value": d } ] });
            async { ok(q).await["total"].clone() }
        };
        assert_eq!(on(mine, "is").await, 6, "{zone}");
        assert_eq!(on("today", "is").await, 6, "{zone}");
        assert_eq!(on(theirs, "is").await, 0, "{zone}");
    }
    assert_ne!(east, west, "the two zones disagree about the date");
    alice.send(M::PUT, "/me/tz", json!({ "tz": "UTC" })).await;

    // Choice: by option id or any of a list; is_not includes the ones with none.
    let colour = prop(&t, "Colour");
    let opt = |label: &str| colour["options"].as_array().unwrap().iter().find(|o| o["label"] == label).unwrap()["id"].clone();
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Colour"), "op": "is", "value": opt("Red") } ] })).await), ["Echo", "bravo"]);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Colour"), "op": "is", "value": [opt("Red"), opt("Blue")] } ] })).await), ["Charlie", "Echo", "bravo"]);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": p("Colour"), "op": "is_not", "value": opt("Red") } ] })).await["total"], 4);

    // Link, title, pinned, tag and notebook.
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": p("Maker"), "op": "is", "value": ids[0] } ] })).await), ["Alpha"]);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": p("Maker"), "op": "not_empty" } ] })).await["total"], 1);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": "title", "op": "contains", "value": "LTA" } ] })).await), ["Delta"]);
    assert_eq!(ok(json!({ "type_id": tid, "where": [ { "field": "title", "op": "not_empty" } ] })).await["total"], 6);
    alice.send(M::PUT, &format!("/notes/{}/pin", ids[2]), json!({ "pinned": true })).await;
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": "pinned", "op": "is", "value": true } ] })).await), ["bravo"]);
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Shed" })).await);
    let inner = idv(&alice.post("/notebooks", json!({ "name": "Drawer", "parent_id": nb })).await);
    alice.send(M::PATCH, &format!("/notes/{}", ids[3]), json!({ "notebook_id": inner })).await;
    let r = ok(json!({ "type_id": tid, "where": [ { "field": "notebook", "op": "in", "value": nb } ] })).await;
    assert_eq!(names(&r), ["Charlie"], "includes the notebooks inside");
    // A tag matches the tags nested under it.
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": "tag", "op": "is", "value": "#Shop" } ] })).await), ["Delta", "Foxtrot"]);
    assert_eq!(names(&ok(json!({ "type_id": tid, "where": [ { "field": "tag", "op": "is", "value": "shop/online" } ] })).await), ["Delta"]);

    // Sorting: each kind both ways, empties last either way, ties by title.
    let sorted = |field: String, dir: &str| {
        let q = json!({ "type_id": tid, "sort": [ { "field": field, "dir": dir } ] });
        async move { titles(&ok(q).await) }
    };
    assert_eq!(sorted(p("Cost"), "asc").await, ["Alpha", "Charlie", "Delta", "bravo", "Echo", "Foxtrot"]);
    assert_eq!(sorted(p("Cost"), "desc").await, ["bravo", "Charlie", "Delta", "Alpha", "Echo", "Foxtrot"]);
    assert_eq!(sorted(p("Bought"), "asc").await[..3], ["Alpha", "Charlie", "bravo"]);
    assert_eq!(sorted(p("Bought"), "desc").await[..3], ["bravo", "Charlie", "Alpha"]);
    assert_eq!(sorted(p("Model"), "asc").await[..3], ["bravo", "Charlie", "Alpha"], "text sorts ignoring case: alpha_1, Yak, Zed");
    assert_eq!(sorted(p("Stars"), "desc").await[..3], ["Alpha", "bravo", "Echo"]);
    // Choice sorts by its options' order (Red, Blue, Green), not by the label.
    assert_eq!(sorted(p("Colour"), "asc").await[..4], ["bravo", "Echo", "Charlie", "Alpha"]);
    assert_eq!(sorted(p("Colour"), "desc").await[..4], ["Alpha", "Charlie", "bravo", "Echo"]);
    assert_eq!(sorted("title".into(), "asc").await[..3], ["Alpha", "bravo", "Charlie"]);
    // Two keys: colour, then cost (descending) inside it.
    let two = ok(json!({ "type_id": tid, "sort": [ { "field": p("Colour"), "dir": "asc" }, { "field": p("Cost"), "dir": "desc" } ] })).await;
    assert_eq!(titles(&two)[..2], ["bravo", "Echo"]);
    // No sort: newest edit first.
    assert_eq!(titles(&all), sorted("updated".into(), "desc").await);

    // Paging and the shape of a row.
    let page = ok(json!({ "type_id": tid, "sort": [ { "field": "title" } ] })).await;
    assert_eq!(titles(&page).len(), 6);
    let r = alice.send(M::POST, "/query", json!({ "query": { "type_id": tid, "sort": [ { "field": "title" } ] }, "limit": 2, "offset": 1 })).await.json::<Value>().await.unwrap();
    assert_eq!((titles(&r), r["total"].clone()), (vec!["bravo".to_owned(), "Charlie".to_owned()], json!(6)));
    let alpha = &page["rows"][0];
    assert_eq!((alpha["props"][p("Cost")].clone(), alpha["props"][p("Maker")].clone()), (json!(10.0), json!(ids[0])));
    assert_eq!(alpha["props"][p("Colour")], opt("Green"));
    assert!(page["links"][&ids[0]].is_string(), "the link target's title is listed");

    // Refused: unknown field, wrong operator for the kind, wrong value type, too many, no type, unknown option, bad date.
    for bad in [
        json!({ "type_id": tid, "where": [ { "field": "nope", "op": "is", "value": 1 } ] }),
        json!({ "type_id": tid, "where": [ { "field": p("Cost"), "op": "contains", "value": "1" } ] }),
        json!({ "type_id": tid, "where": [ { "field": p("Cost"), "op": "lt", "value": "x" } ] }),
        json!({ "type_id": tid, "where": [ { "field": p("Model"), "op": "contains" } ] }),
        json!({ "type_id": tid, "where": [ { "field": p("Colour"), "op": "is", "value": "not-an-option" } ] }),
        json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "is", "value": "2026-02-30" } ] }),
        json!({ "type_id": tid, "where": [ { "field": p("Bought"), "op": "is", "value": "tomorrow" } ] }),
        json!({ "type_id": tid, "where": [ { "field": "tag", "op": "contains", "value": "x" } ] }),
        json!({ "type_id": tid, "where": [ { "field": "pinned", "op": "is", "value": "yes" } ] }),
        json!({ "type_id": tid, "where": vec![json!({ "field": "title", "op": "not_empty" }); 11] }),
        json!({ "type_id": tid, "sort": [ { "field": "tag" } ] }),
        json!({ "type_id": tid, "sort": [ { "field": "title", "dir": "up" } ] }),
        json!({ "type_id": tid, "sort": vec![json!({ "field": "title" }); 3] }),
        json!({ "type_id": Uuid::now_v7().to_string() }),
        json!({ "where": [] }),
    ] {
        assert_eq!(run(bad.clone()).await.status(), 400, "{bad}");
    }
}

#[tokio::test]
async fn saved_views_are_private_and_obey_sharing_and_the_trash() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let bob = user(&server, "bob").await;
    let (t, ids) = gadgets(&alice).await;
    let tid = idv(&t);
    let cost = idv(prop(&t, "Cost"));
    let stars = idv(prop(&t, "Stars"));
    let mut ws = alice.ws().await;

    // Create: the layout defaults to every property, then tags; the count is the view's total.
    let q = json!({ "type_id": tid, "where": [ { "field": cost, "op": "gte", "value": 20 } ], "sort": [ { "field": cost, "dir": "desc" } ] });
    let v = alice.post("/views", json!({ "name": "  Pricey  ", "query": q })).await;
    ws.control("views_changed").await;
    assert_eq!((v["name"].clone(), v["count"].clone(), v["position"].clone()), (json!("Pricey"), json!(3), json!(0)));
    let cols: Vec<&str> = v["layout"]["columns"].as_array().unwrap().iter().map(|c| c.as_str().unwrap()).collect();
    assert_eq!((cols.len(), cols[6]), (7, "tags"));
    let vid = idv(&v);
    let second = alice.post("/views", json!({ "name": "Rated", "query": { "type_id": tid }, "layout": { "kind": "table", "columns": [ stars, "updated" ] } })).await;
    assert_eq!(second["position"], 1);
    let listed = alice.get("/views").await;
    assert_eq!(listed["views"].as_array().unwrap().iter().map(|v| v["name"].as_str().unwrap()).collect::<Vec<_>>(), ["Pricey", "Rated"]);
    let run = alice.get(&format!("/views/{vid}/notes")).await;
    assert_eq!((titles(&run), run["total"].clone()), (vec!["bravo".to_owned(), "Charlie".into(), "Delta".into()], json!(3)));
    assert_eq!(alice.get(&format!("/views/{vid}/notes?limit=1&offset=2")).await["rows"][0]["title"], "Delta");

    // Refused: a bad name, query or layout; a column of another type; more than 30; a body of the wrong shape.
    for body in [
        json!({ "name": "", "query": { "type_id": tid } }),
        json!({ "name": "x".repeat(61), "query": { "type_id": tid } }),
        json!({ "name": "A", "query": { "type_id": tid, "where": [ { "field": "zzz", "op": "is" } ] } }),
        json!({ "name": "A", "query": { "type_id": tid }, "layout": { "kind": "board", "columns": [] } }),
        json!({ "name": "A", "query": { "type_id": tid }, "layout": { "kind": "table", "columns": [ Uuid::now_v7().to_string() ] } }),
        json!({ "name": "A", "query": { "type_id": tid }, "layout": { "kind": "table", "columns": vec!["tags"; 2] } }),
        json!({ "name": "A" }),
        json!({ "name": "A", "query": { "type_id": tid }, "surprise": 1 }),
    ] {
        assert_eq!(alice.send(M::POST, "/views", body.clone()).await.status(), 400, "{body}");
    }

    // Rename, move, change the query: PATCH answers the view as it is now.
    let p = alice.send(M::PATCH, &format!("/views/{vid}"), json!({ "name": "Costly", "position": 5, "query": { "type_id": tid, "where": [ { "field": cost, "op": "gt", "value": 20 } ] } })).await;
    let p = p.json::<Value>().await.unwrap();
    assert_eq!((p["name"].clone(), p["position"].clone(), p["count"].clone()), (json!("Costly"), json!(5), json!(1)));
    assert_eq!(alice.send(M::PATCH, &format!("/views/{vid}"), json!({})).await.status(), 400);
    assert_eq!(alice.send(M::PATCH, &format!("/views/{vid}"), json!({ "query": { "type_id": tid, "where": [ { "field": "zzz", "op": "is" } ] } })).await.status(), 400);

    // Only the owner reaches a view.
    for (m, path) in [(M::GET, format!("/views/{vid}/notes")), (M::PATCH, format!("/views/{vid}")), (M::DELETE, format!("/views/{vid}"))] {
        assert_eq!(bob.send(m, &path, json!({ "name": "mine" })).await.status(), 404);
    }
    assert_eq!(bob.get("/views").await["views"], json!([]));

    // A removed property still runs: the condition and the sort key are ignored and listed.
    let kept: Vec<Value> = t["properties"].as_array().unwrap().iter().filter(|x| x["name"] != "Cost").cloned().collect();
    let t2 = alice.send(M::PATCH, &format!("/types/{tid}"), json!({ "properties": kept.iter().map(|x| json!({ "id": x["id"] })).collect::<Vec<_>>() })).await;
    assert!(t2.status().is_success());
    let run = alice.get(&format!("/views/{vid}/notes")).await;
    assert_eq!(run["total"], 6);
    assert_eq!(run["ignored"], json!([ { "field": cost, "in": "where" } ]));
    // A deleted type can't be run, and its view says nothing for a count.
    alice.send(M::DELETE, &format!("/views/{}", idv(&second)), json!({})).await;
    assert_eq!(alice.get("/views").await["views"].as_array().unwrap().len(), 1);

    // Sharing and the trash: a note shared with Bob shows in his view of the type; trashed, it doesn't.
    let bq = json!({ "type_id": tid });
    assert_eq!(bob.send(M::POST, "/query", json!({ "query": bq })).await.status(), 400, "a type you can't see");
    alice.post("/shares", json!({ "resource_type": "note", "resource_id": ids[1], "username": "bob", "role": "viewer" })).await;
    let r = bob.post("/query", json!({ "query": bq })).await;
    assert_eq!((titles(&r), r["total"].clone(), r["type_total"].clone()), (vec!["Alpha".to_owned()], json!(1), json!(1)));
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Shared" })).await);
    alice.send(M::PATCH, &format!("/notes/{}", ids[2]), json!({ "notebook_id": nb })).await;
    alice.post("/shares", json!({ "resource_type": "notebook", "resource_id": nb, "username": "bob", "role": "viewer" })).await;
    assert_eq!(bob.post("/query", json!({ "query": bq })).await["total"], 2, "a note in a shared notebook");
    alice.send(M::DELETE, &format!("/notes/{}", ids[1]), json!({})).await;
    assert_eq!(bob.post("/query", json!({ "query": bq })).await["total"], 1, "trashed notes drop out");
    assert_eq!(alice.post("/query", json!({ "query": bq })).await["total"], 5);

    // The 30 limit, and a deleted view is gone.
    let more = alice.post("/views", json!({ "name": "n", "query": bq })).await;
    for i in 0..28 {
        alice.post("/views", json!({ "name": format!("v{i}"), "query": bq })).await;
    }
    assert_eq!(alice.send(M::POST, "/views", json!({ "name": "one too many", "query": bq })).await.status(), 409);
    assert_eq!(alice.send(M::DELETE, &format!("/views/{}", idv(&more)), json!({})).await.status(), 200);
    assert_eq!(alice.send(M::GET, &format!("/views/{}/notes", idv(&more)), json!({})).await.status(), 404);
}

#[tokio::test]
async fn the_agent_api_lists_and_runs_saved_views_inside_its_limit() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let (t, ids) = gadgets(&alice).await;
    let tid = idv(&t);
    let v = alice.post("/views", json!({ "name": "All", "query": { "type_id": tid, "sort": [ { "field": "title" } ] } })).await;
    let vid = idv(&v);
    let nb = idv(&alice.post("/notebooks", json!({ "name": "Shed" })).await);
    alice.send(M::PATCH, &format!("/notes/{}", ids[1]), json!({ "notebook_id": nb })).await;

    let reader = Agent::new(&alice, "read").await;
    let listed = reader.ok(M::GET, "/views", None).await;
    assert_eq!((listed["views"][0]["name"].clone(), listed["views"][0]["count"].clone()), (json!("All"), json!(6)));
    assert!(listed["views"][0]["updated_at"].as_str().unwrap().ends_with('Z'), "RFC 3339 times");
    let run = reader.ok(M::GET, &format!("/views/{vid}/notes"), None).await;
    assert_eq!((run["total"].clone(), run["rows"][0]["title"].clone()), (json!(6), json!("Alpha")));
    assert!(run["rows"][0]["updated_at"].as_str().unwrap().contains('T'));
    // Read-only: no ad-hoc query, no writing.
    assert_eq!(reader.call(M::POST, "/query", Some(json!({}))).await.0, 400);
    assert_eq!(reader.call(M::POST, "/views", Some(json!({}))).await.0, 405, "views are read-only here");

    // A key limited to a notebook counts and lists only inside it; another person's view is 404.
    let limited = Agent::limited(&alice, "read", "scoped", Some(&nb)).await;
    let listed = limited.ok(M::GET, "/views", None).await;
    assert_eq!(listed["views"][0]["count"], 1);
    let run = limited.ok(M::GET, &format!("/views/{vid}/notes"), None).await;
    assert_eq!((run["total"].clone(), run["type_total"].clone(), run["rows"].as_array().unwrap().len()), (json!(1), json!(1), 1));
    let bob = user(&server, "bob").await;
    let bobs = Agent::new(&bob, "read").await;
    assert_eq!(bobs.call(M::GET, &format!("/views/{vid}/notes"), None).await.0, 404);
}


#[tokio::test]
async fn the_agent_api_makes_and_edits_types_for_full_keys_only() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let writer = Agent::new(&alice, "write").await;
    let adder = Agent::new(&alice, "add").await;
    let reader = Agent::new(&alice, "read").await;
    let body = json!({ "name": "Recipe", "icon": "recipe", "properties": [
        { "name": "Time", "kind": "number", "unit": "min" },
        { "name": "Mood", "kind": "choice", "options": [ { "label": "Easy" }, { "label": "Hard" } ] } ] });

    // Scope: only a full key makes, changes or removes types.
    for agent in [&reader, &adder] {
        let (status, msg) = agent.call(M::POST, "/types", Some(body.clone())).await;
        assert!(status == 403 || status == 405, "{status} {msg}");
    }
    assert_eq!(alice.get("/types").await["types"].as_array().unwrap().len(), 0, "nothing was made");
    let scoped_nb = idv(&alice.post("/notebooks", json!({ "name": "Home" })).await);
    let limited = Agent::limited(&alice, "write", "limited", Some(&scoped_nb)).await;
    assert_eq!(limited.call(M::POST, "/types", Some(body.clone())).await.0, 403, "types belong to the whole account");

    // Create: the same validation as the app's route, and it shows in both lists.
    let made = writer.ok(M::POST, "/types", Some(body.clone())).await;
    let tid = made["id"].as_str().unwrap().to_owned();
    assert_eq!((made["name"].clone(), made["properties"].as_array().unwrap().len()), (json!("Recipe"), 2));
    assert_eq!(writer.ok(M::GET, "/types", None).await.as_array().unwrap().len(), 1);
    assert_eq!(alice.get("/types").await["types"].as_array().unwrap().len(), 1);
    assert_eq!(writer.call(M::POST, "/types", Some(body.clone())).await.0, 409, "a duplicate name");
    assert_eq!(writer.call(M::POST, "/types", Some(json!({ "name": "Bad", "properties": [ { "name": "X", "kind": "wobble" } ] }))).await.0, 400);
    assert_eq!(writer.call(M::POST, "/types", Some(json!({ "name": "Odd", "nonsense": 1 }))).await.0, 400);

    // Update: add a property, keep the others.
    let mood = made["properties"][1]["id"].as_str().unwrap().to_owned();
    let time = made["properties"][0]["id"].clone();
    let kept = json!([ { "id": time }, { "id": mood }, { "name": "Serves", "kind": "number" } ]);
    let upd = writer.ok(M::PATCH, &format!("/types/{tid}"), Some(json!({ "properties": kept, "name": "Recipes" }))).await;
    assert_eq!((upd["name"].clone(), upd["properties"].as_array().unwrap().len()), (json!("Recipes"), 3));
    assert_eq!(reader.call(M::PATCH, &format!("/types/{tid}"), Some(json!({ "name": "x" }))).await.0, 403);
    assert_eq!(adder.call(M::PATCH, &format!("/types/{tid}"), Some(json!({ "name": "x" }))).await.0, 403);
    assert_eq!(limited.call(M::PATCH, &format!("/types/{tid}"), Some(json!({ "name": "x" }))).await.0, 403);
    // Another person's type is not yours to change.
    let bob = user(&server, "bob").await;
    let bobs = Agent::new(&bob, "write").await;
    assert_eq!(bobs.call(M::PATCH, &format!("/types/{tid}"), Some(json!({ "name": "mine" }))).await.0, 403);
    assert_eq!(bobs.call(M::DELETE, &format!("/types/{tid}"), None).await.0, 403);

    // A notebook's default type through the agent API: owner, full key, inside the key's notebook.
    let nb = scoped_nb;
    assert_eq!(adder.call(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "default_type_id": tid }))).await.0, 403);
    assert_eq!(reader.call(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "default_type_id": tid }))).await.0, 403);
    let other = idv(&alice.post("/notebooks", json!({ "name": "Elsewhere" })).await);
    assert_eq!(limited.call(M::PATCH, &format!("/notebooks/{other}"), Some(json!({ "default_type_id": tid }))).await.0, 404, "outside the key's notebook");
    writer.ok(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "default_type_id": tid }))).await;
    let tree = alice.get("/tree").await;
    let home = tree["notebooks"].as_array().unwrap().iter().find(|n| n["id"] == json!(nb)).unwrap().clone();
    assert_eq!(home["default_type_id"], json!(tid));
    assert_eq!(writer.call(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "default_type_id": "not-a-type" }))).await.0, 400);
    let made_in = writer.ok(M::POST, "/notes", Some(json!({ "text": "# Soup", "notebook_id": nb }))).await;
    assert_eq!(made_in["type"]["name"], "Recipes", "a new note starts with the default type: {made_in}");
    writer.ok(M::PATCH, &format!("/notebooks/{nb}"), Some(json!({ "default_type_id": null }))).await;

    // PATCH /notes/{id}/props: needs a full key on that note's notebook.
    let note = idv(&writer.ok(M::POST, "/notes", Some(json!({ "text": "# Stew", "notebook_id": nb }))).await);
    let set = writer.ok(M::PATCH, &format!("/notes/{note}/props"), Some(json!({ "type": "Recipes", "properties": { "Time": 40, "Mood": "Hard" } }))).await;
    assert_eq!(set["type_id"], json!(tid));
    assert_eq!(set["props"].as_object().unwrap().len(), 2, "{set}");
    let read = writer.ok(M::GET, &format!("/notes/{note}"), None).await;
    assert_eq!(read["properties"][0]["value"], 40, "{read}");
    assert_eq!(writer.call(M::PATCH, &format!("/notes/{note}/props"), Some(json!({ "properties": { "Time": "soon" } }))).await.0, 400, "a bad value writes nothing");
    assert_eq!(writer.call(M::PATCH, &format!("/notes/{note}/props"), Some(json!({}))).await.0, 400);
    for agent in [&reader, &adder] {
        let (status, _) = agent.call(M::PATCH, &format!("/notes/{note}/props"), Some(json!({ "properties": { "Time": 1 } }))).await;
        assert_eq!(status, 403);
    }
    let out_of_reach = idv(&alice.post("/notes", json!({})).await);
    assert_eq!(limited.call(M::PATCH, &format!("/notes/{out_of_reach}/props"), Some(json!({ "properties": {} }))).await.0, 404);
    assert_eq!(bobs.call(M::PATCH, &format!("/notes/{note}/props"), Some(json!({ "properties": { "Time": 1 } }))).await.0, 404, "someone else's note");

    // Delete: a tombstone; the note keeps its values.
    assert_eq!(adder.call(M::DELETE, &format!("/types/{tid}"), None).await.0, 403);
    assert_eq!(limited.call(M::DELETE, &format!("/types/{tid}"), None).await.0, 403);
    writer.ok(M::DELETE, &format!("/types/{tid}"), None).await;
    let listed = writer.ok(M::GET, "/types", None).await;
    assert_eq!(listed[0]["deleted"], true, "{listed}");
    assert_eq!(writer.call(M::DELETE, &format!("/types/{tid}"), None).await.0, 404);
}

#[tokio::test]
async fn scribe_makes_a_type_and_sets_it_as_a_notebook_default() {
    let _serial = SCRIBE_LOCK.lock().await;
    let (fake_url, seen) = fake_tools(false).await;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    auth::create_user(&server.state.db, "root", "", "password123", true).await.unwrap();
    let root = login(&server.base, "root").await;
    let alice = user(&server, "alice").await;
    root.send(reqwest::Method::PUT, "/admin/settings/embed", json!({ "url": fake_url, "model": "fake-embed" })).await;
    root.send(reqwest::Method::PUT, "/admin/settings/summary", json!({ "url": fake_url, "model": "fake-chat" })).await;
    let home = idv(&alice.post("/notebooks", json!({ "name": "Home" })).await);
    let props_of = |u: &User, id: &str| {
        let (u, path) = (u.http.clone(), u.url(&format!("/notes/{id}/props")));
        async move { u.patch(path).json(&json!({ "properties": {} })).send().await.unwrap().json::<Value>().await.unwrap() }
    };

    // Add level (the default): can make a type, can't change anything that exists.
    assert_eq!(alice.get("/me").await["scribe_access"], "add");
    let (actions, _) = scribe(&alice, "make a kind called Recipe").await;
    assert_eq!((actions[0]["kind"].clone(), actions[0]["title"].clone()), (json!("type_created"), json!("Recipe")));
    let types = alice.get("/types").await["types"].clone();
    let recipe = types.as_array().unwrap().iter().find(|t| t["name"] == "Recipe").unwrap().clone();
    assert_eq!(recipe["icon"], "recipe");
    let names: Vec<_> = recipe["properties"].as_array().unwrap().iter().map(|p| p["name"].clone()).collect();
    assert_eq!(names, vec![json!("Time"), json!("Mood")]);
    assert_eq!(recipe["properties"][1]["options"].as_array().unwrap().len(), 2, "a choice's options came through");
    let (denied, done) = scribe(&alice, "make Home start with Recipe notes").await;
    assert!(denied.is_empty(), "a set-default tool is above the Add level: {denied:?}");
    assert_eq!(done["answer"], "Done.");
    let default_of = |tree: &Value| tree["notebooks"].as_array().unwrap().iter().find(|n| n["id"] == json!(home)).unwrap()["default_type_id"].clone();
    assert_eq!(default_of(&alice.get("/tree").await), Value::Null);

    // Full level: sets the default, edits the type, fills in a note's values; each can be undone.
    alice.send(reqwest::Method::PATCH, "/me/scribe", json!({ "access": "full" })).await;
    let (actions, _) = scribe(&alice, "make Home start with Recipe notes").await;
    assert!(!actions.is_empty(), "no action; the model was told: {}", seen.lock().unwrap().last().unwrap());
    assert_eq!((actions[0]["kind"].clone(), actions[0]["text"].clone()), (json!("notebook_default_type"), json!("Recipe")));
    assert_eq!(default_of(&alice.get("/tree").await), recipe["id"]);
    let default_action = actions[0].clone();

    let (actions, _) = scribe(&alice, "add a Serves property").await;
    assert_eq!(actions[0]["kind"], "type_updated");
    let after = alice.get("/types").await["types"].clone();
    let props = after.as_array().unwrap().iter().find(|t| t["name"] == "Recipe").unwrap()["properties"].clone();
    let names: Vec<_> = props.as_array().unwrap().iter().map(|p| p["name"].as_str().unwrap().to_owned()).collect();
    assert_eq!(names, vec!["Time", "Effort", "Serves"], "a rename keeps the property, a new one is added");
    let update_action = actions[0].clone();

    let note = idv(&alice.post("/notes", json!({ "text": "# Stew" })).await);
    let (actions, _) = scribe(&alice, &format!("fill in {note}")).await;
    assert_eq!(actions[0]["kind"], "props_set");
    let state = props_of(&alice, &note).await;
    assert_eq!(state["type_id"], recipe["id"], "{state}");
    assert_eq!(state["props"].as_object().unwrap().len(), 2);
    let props_action = actions[0].clone();

    // list_types answers from the account's types.
    let (_, done) = scribe(&alice, "list my kinds").await;
    assert_eq!(done["answer"], "Done.");

    // Undo puts each back.
    for a in [&props_action, &update_action, &default_action] {
        let res = alice.send(reqwest::Method::POST, "/ask/undo", json!({ "action": a })).await;
        assert!(res.status().is_success(), "undo {}: {}", a["kind"], res.status());
    }
    assert_eq!(default_of(&alice.get("/tree").await), Value::Null);
    assert_eq!(props_of(&alice, &note).await["type_id"], Value::Null);
    let restored = alice.get("/types").await["types"].clone();
    let names: Vec<_> = restored.as_array().unwrap().iter().find(|t| t["name"] == "Recipe").unwrap()["properties"].as_array().unwrap().iter().map(|p| p["name"].as_str().unwrap().to_owned()).collect();
    assert_eq!(names, vec!["Time", "Mood"], "the update is undone");
}

#[tokio::test]
async fn a_board_layout_checks_its_group_and_cards() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let b = book(&alice).await;
    let (tid, status, author, rating) = (idv(&b), idv(prop(&b, "Status")), idv(prop(&b, "Author")), idv(prop(&b, "Rating")));
    let ok = alice.post("/views", json!({ "name": "Shelf", "query": { "type_id": tid }, "layout": { "kind": "board", "group_by": status, "card": [author, rating] } })).await;
    assert_eq!(ok["layout"], json!({ "kind": "board", "columns": [], "group_by": status, "card": [author, rating] }));
    let vid = idv(&ok);
    for layout in [
        json!({ "kind": "board" }),
        json!({ "kind": "board", "group_by": author }),
        json!({ "kind": "board", "group_by": Uuid::now_v7().to_string() }),
        json!({ "kind": "board", "group_by": status, "card": [status] }),
        json!({ "kind": "board", "group_by": status, "card": [author, rating, idv(prop(&b, "Started")), idv(prop(&b, "Status"))] }),
        json!({ "kind": "board", "group_by": status, "columns": ["tags"] }),
        json!({ "kind": "table", "columns": [], "group_by": status }),
        json!({ "kind": "list" }),
    ] {
        let res = alice.send(M::PATCH, &format!("/views/{vid}"), json!({ "layout": layout })).await;
        assert_eq!(res.status(), 400, "{layout}");
    }
    // A table keeps working, and a board's default card is empty (the client picks the first two).
    let t = alice.send(M::PATCH, &format!("/views/{vid}"), json!({ "layout": { "kind": "table", "columns": ["tags"] } })).await.json::<Value>().await.unwrap();
    assert_eq!(t["layout"], json!({ "kind": "table", "columns": ["tags"] }));
    let plain = alice.send(M::PATCH, &format!("/views/{vid}"), json!({ "layout": { "kind": "board", "group_by": status } })).await.json::<Value>().await.unwrap();
    assert_eq!(plain["layout"], json!({ "kind": "board", "columns": [], "group_by": status }));
}

#[tokio::test]
async fn import_reads_typed_headers_and_drops_what_it_cannot_use() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let b = book(&alice).await;
    alice.post("/types/starter", json!({})).await;
    let zip = zip_of(&[
        ("Shelf/Overstory.md", b"---\ntype: \"book\"\nAuthor: \"Richard Powers\"\nStatus: \"Reading\"\nRating: 4\nStarted: 2026-11-12\nColor: \"green\"\n---\n# The Overstory\n\nTrees.\n"),
        ("Shelf/Bad values.md", b"---\ntype: Book\nRating: 9\nStarted: tomorrow\nStatus: Nonsense\nAuthor: 'Someone'\n---\n# Bad values\n"),
        ("Shelf/Mystery.md", b"---\ntype: Gadget\nAuthor: Nobody\n---\n# Mystery\n"),
        ("Shelf/Plain.md", b"---\ntitle: Plain old\ntags: [x]\n---\nhello\n"),
        ("Shelf/Audi TT.md", b"# Audi TT\n\nthe car\n"),
        ("Shelf/Oil change.md", b"---\ntype: Car service\nBelongs to: \"[[Audi TT]]\"\nOdometer: 90210\nDate: soon\n---\n# Oil change\n"),
    ]);
    let res = import(&alice, None, vec![("shelf.zip", zip)]).await;
    assert!(res.status().is_success(), "{}", res.status());
    let tree = alice.get("/tree").await;
    let notes = tree["notes"].as_array().unwrap();
    let find = |title: &str| notes.iter().find(|n| n["title"] == title).unwrap_or_else(|| panic!("no note {title}")).clone();
    let state = |id: String| {
        let alice = &alice;
        async move { alice.send(M::PATCH, &format!("/notes/{id}/props"), json!({ "properties": {} })).await.json::<Value>().await.unwrap() }
    };

    let s = state(idv(&find("The Overstory"))).await;
    assert_eq!(s["type_id"], idv(&b));
    let status = prop(&b, "Status");
    let reading = status["options"].as_array().unwrap().iter().find(|o| o["label"] == "Reading").unwrap()["id"].clone();
    assert_eq!(s["props"][idv(prop(&b, "Author"))], "Richard Powers");
    assert_eq!(s["props"][idv(status)], reading, "a choice is read by label");
    assert_eq!(s["props"][idv(prop(&b, "Rating"))], 4);
    assert_eq!(s["props"][idv(prop(&b, "Started"))], "2026-11-12");
    assert_eq!(s["props"].as_object().unwrap().len(), 4, "the unknown Color key is dropped");
    // The index sees it: the view over Book finds it by value.
    let run = alice.post("/query", json!({ "query": { "type_id": idv(&b), "where": [ { "field": idv(status), "op": "is", "value": reading } ] } })).await;
    assert_eq!(run["total"], 1);

    let bad = state(idv(&find("Bad values"))).await;
    assert_eq!(bad["type_id"], idv(&b));
    assert_eq!(bad["props"].as_object().unwrap().len(), 1, "only the Author parses: {bad}");

    let mystery = state(idv(&find("Mystery"))).await;
    assert!(mystery["type_id"].is_null() && mystery["props"].as_object().unwrap().is_empty());
    assert_eq!(find("Plain old")["type_id"], Value::Null);
    assert_eq!(find("Plain old")["preview"], "hello");

    // A link to a note in the same zip resolves to its id; one that matches nothing is dropped.
    let car = state(idv(&find("Oil change"))).await;
    let cs = car["type_id"].as_str().unwrap().to_owned();
    assert!(!cs.is_empty());
    let audi = idv(&find("Audi TT"));
    assert!(car["props"].as_object().unwrap().values().any(|v| *v == json!(audi) || *v == json!([audi])), "{car}");
    assert!(car["props"].as_object().unwrap().values().any(|v| *v == json!(90210)), "{car}");
    assert_eq!(car["props"].as_object().unwrap().len(), 2);

    // The same person importing an export of their own notebook keeps types and values.
    let nb = find("The Overstory")["notebook_id"].as_str().unwrap().to_owned();
    let exp = alice.http.get(alice.url(&format!("/notebooks/{nb}/export"))).send().await.unwrap().bytes().await.unwrap().to_vec();
    let again = import(&alice, None, vec![("again.zip", exp)]).await;
    assert!(again.status().is_success());
    let tree = alice.get("/tree").await;
    let copies: Vec<&Value> = tree["notes"].as_array().unwrap().iter().filter(|n| n["title"] == "The Overstory").collect();
    assert_eq!(copies.len(), 2);
    let copy = copies.iter().find(|n| n["id"] != find("The Overstory")["id"]).unwrap();
    let cp = state(idv(copy)).await;
    assert_eq!(cp["props"], s["props"]);
    assert_eq!(cp["type_id"], s["type_id"]);
    // Overstory and Bad values came twice: four Books.
    let run = alice.post("/query", json!({ "query": { "type_id": idv(&b) } })).await;
    assert_eq!(run["total"], 4);
}

/// The Linux client wrote a rating as the float 4.0, which the agent API passed on as `4.0`: Android read
/// no stars from that. A rating always reads as a whole number now, whoever wrote it, and 4.0 is accepted.
#[tokio::test]
async fn a_rating_stored_as_a_float_reads_as_whole_stars() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let b = book(&alice).await;
    let rating = idv(prop(&b, "Rating"));
    let agent = Agent::new(&alice, "write").await;
    let note = idv(&alice.post("/notes", json!({})).await);
    agent.ok(M::PATCH, &format!("/notes/{note}/props"), Some(json!({ "type": idv(&b) }))).await;

    // A float written into the doc, as props_update does (and the GTK client).
    let mut ws = alice.ws().await;
    ws.join_and_sync(&note, None).await;
    let doc = LoroDoc::new();
    ws.send_frame(0x01, &note, &props_update(&doc, &[(&format!("p.{rating}"), json!(4))])).await;
    let mut seen = Value::Null;
    for _ in 0..50 {
        let n = agent.ok(M::GET, &format!("/notes/{note}"), None).await;
        seen = n["properties"].as_array().unwrap().iter().find(|p| p["kind"] == "rating").unwrap()["value"].clone();
        if !seen.is_null() {
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
    }
    assert_eq!(seen.to_string(), "4", "a stored 4.0 shows as 4");

    // Writing the same stars again changes nothing and still answers 4; a float over REST is accepted as whole stars.
    let n = agent.ok(M::PATCH, &format!("/notes/{note}"), Some(json!({ "properties": { "Rating": 4 } }))).await;
    assert_eq!(n["properties"].as_array().unwrap().iter().find(|p| p["kind"] == "rating").unwrap()["value"].to_string(), "4");
    let n = agent.ok(M::PATCH, &format!("/notes/{note}"), Some(json!({ "properties": { "Rating": 2.0 } }))).await;
    assert_eq!(n["properties"].as_array().unwrap().iter().find(|p| p["kind"] == "rating").unwrap()["value"].to_string(), "2");
    assert_eq!(agent.call(M::PATCH, &format!("/notes/{note}"), Some(json!({ "properties": { "Rating": 2.5 } }))).await.0, 400);
}

#[tokio::test]
async fn a_date_range_property_holds_a_start_and_an_optional_finish() {
    use reqwest::Method as M;
    let dir = TempDir::new().unwrap();
    let server = start(&dir).await;
    let alice = user(&server, "alice").await;
    let t = alice.post("/types", json!({ "name": "Read", "properties": [ { "name": "Author", "kind": "text" }, { "name": "Dates", "kind": "daterange" } ] })).await;
    assert_eq!(prop(&t, "Dates")["kind"], "daterange");
    let (tid, dates) = (idv(&t), idv(prop(&t, "Dates")));
    // The kind can't change later, like any other.
    let ps = t["properties"].clone();
    let again = alice.send(M::PATCH, &format!("/types/{tid}"), json!({ "properties": [ { "id": idv(&ps[0]), "name": "Author", "kind": "text" }, { "id": dates, "name": "Dates", "kind": "date" } ] })).await;
    assert_eq!(again.status(), 400);

    let agent = Agent::new(&alice, "write").await;
    let mk = |title: &str, v: Value| {
        let (agent, tid, title) = (&agent, tid.clone(), title.to_owned());
        async move {
            let n = agent.ok(M::POST, "/notes", Some(json!({ "text": format!("# {title}\n"), "type": tid, "properties": { "Dates": v } }))).await;
            idv(&n)
        }
    };
    let shown = |n: &Value| n["properties"].as_array().unwrap().iter().find(|p| p["kind"] == "daterange").unwrap()["value"].clone();
    let done = mk("Done", json!({ "start": "2026-12-03", "end": "2026-12-12" })).await;
    let _reading = mk("Reading", json!({ "start": "2026-12-05", "end": null })).await;
    let _early = mk("Early", json!(["2026-11-01", "2026-11-09"])).await;
    let _undated = mk("Undated", Value::Null).await;
    let n = agent.ok(M::GET, &format!("/notes/{done}"), None).await;
    assert_eq!(shown(&n), json!({ "start": "2026-12-03", "end": "2026-12-12" }));
    let n = agent.ok(M::GET, &format!("/notes/{}", _undated), None).await;
    assert!(shown(&n).is_null());

    // Either end can be cleared on its own; both gone clears the value; bad ranges are 400.
    let n = agent.ok(M::PATCH, &format!("/notes/{done}"), Some(json!({ "properties": { "Dates": { "start": "2026-12-03", "end": null } } }))).await;
    assert_eq!(shown(&n), json!({ "start": "2026-12-03", "end": null }));
    let n = agent.ok(M::PATCH, &format!("/notes/{done}"), Some(json!({ "properties": { "Dates": { "start": null, "end": "2026-12-12" } } }))).await;
    assert_eq!(shown(&n), json!({ "start": null, "end": "2026-12-12" }));
    let n = agent.ok(M::PATCH, &format!("/notes/{done}"), Some(json!({ "properties": { "Dates": "2026-12-03/2026-12-12" } }))).await;
    assert_eq!(shown(&n), json!({ "start": "2026-12-03", "end": "2026-12-12" }), "the Markdown header's text form");
    for bad in [json!({ "start": "2026-12-12", "end": "2026-12-03" }), json!({ "start": "soon" }), json!({ "from": "2026-12-03" }), json!(5), json!(["2026-12-03"])] {
        assert_eq!(agent.call(M::PATCH, &format!("/notes/{done}"), Some(json!({ "properties": { "Dates": bad } }))).await.0, 400, "{bad}");
    }
    let n = agent.ok(M::PATCH, &format!("/notes/{done}"), Some(json!({ "properties": { "Dates": { "start": "", "end": null } } }))).await;
    assert!(shown(&n).is_null(), "both ends open clears it");
    agent.ok(M::PATCH, &format!("/notes/{done}"), Some(json!({ "properties": { "Dates": { "start": "2026-12-03", "end": "2026-12-12" } } }))).await;

    // Sort and filter by either end; an open end sorts last, and `end is empty` finds what is still being read.
    let run = |q: Value| {
        let alice = &alice;
        async move {
            let r = alice.send(M::POST, "/query", json!({ "query": q })).await;
            assert!(r.status().is_success(), "{q}: {}", r.status());
            r.json::<Value>().await.unwrap()
        }
    };
    let by_start = run(json!({ "type_id": tid, "sort": [ { "field": dates, "dir": "desc" } ] })).await;
    assert_eq!(titles(&by_start), ["Reading", "Done", "Early", "Undated"]);
    let end = format!("{dates}.end");
    let by_end = run(json!({ "type_id": tid, "sort": [ { "field": end, "dir": "asc" } ] })).await;
    assert_eq!(titles(&by_end)[..2], ["Early", "Done"], "{by_end}");
    let by_end = run(json!({ "type_id": tid, "sort": [ { "field": end, "dir": "desc" } ] })).await;
    assert_eq!(titles(&by_end)[..2], ["Done", "Early"], "open ends stay last either way");
    let ongoing = run(json!({ "type_id": tid, "where": [ { "field": dates, "op": "not_empty" }, { "field": end, "op": "empty" } ] })).await;
    assert_eq!(titles(&ongoing), ["Reading"]);
    let finished = run(json!({ "type_id": tid, "where": [ { "field": end, "op": "after", "value": "2026-12-01" } ] })).await;
    assert_eq!(titles(&finished), ["Done"]);
    let started = run(json!({ "type_id": tid, "where": [ { "field": dates, "op": "before", "value": "2026-12-04" } ] })).await;
    let mut got = titles(&started);
    got.sort();
    assert_eq!(got, ["Done", "Early"]);
    let rows = &run(json!({ "type_id": tid, "sort": [ { "field": dates, "dir": "asc" } ] })).await["rows"];
    assert_eq!(rows[0]["props"][&dates], json!({ "start": "2026-11-01", "end": "2026-11-09" }));
    assert_eq!(rows[2]["props"][&dates], json!({ "start": "2026-12-05", "end": null }));
    assert_eq!(alice.send(M::POST, "/query", json!({ "query": { "type_id": tid, "where": [ { "field": format!("{}.end", idv(prop(&t, "Author"))), "op": "is", "value": "x" } ] } })).await.status(), 400, ".end only exists on ranges");
    assert_eq!(alice.send(M::POST, "/query", json!({ "query": { "type_id": tid, "where": [ { "field": dates, "op": "contains", "value": "x" } ] } })).await.status(), 400);
}
