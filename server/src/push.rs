//! Web Push: notifications on a phone or computer even when the app is closed.
//! The server holds one VAPID key pair (made on first use, kept in `settings`), each browser that
//! turns reminders on sends its subscription (`push_subs`), and `send` encrypts a message for it
//! (RFC 8291, aes128gcm) and posts it to its push service with a signed VAPID token (RFC 8292).

use aes_gcm::{Aes128Gcm, KeyInit, aead::Aead};
use axum::{Json, extract::State};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD as B64};
use hkdf::Hkdf;
use p256::{
    PublicKey, SecretKey,
    ecdsa::{Signature, SigningKey, signature::Signer},
    elliptic_curve::sec1::ToSec1Point,
};
use serde::{Deserialize, Serialize};
use serde_json::json;
use sha2::Sha256;

use crate::{
    AppState,
    auth::CurrentUser,
    error::{ApiResult, AppError},
    util::now_ms,
};

/// Settings key holding the VAPID private key, base64url.
const VAPID_KEY: &str = "vapid_private_key";

/// The server's VAPID key pair, made the first time it's needed.
pub async fn vapid(db: &sqlx::SqlitePool) -> anyhow::Result<SecretKey> {
    let saved: Option<String> = sqlx::query_scalar("SELECT value FROM settings WHERE key = ?").bind(VAPID_KEY).fetch_optional(db).await?;
    if let Some(saved) = saved {
        return Ok(SecretKey::from_slice(&B64.decode(saved)?)?);
    }
    let key = random_secret();
    // Two first uses at once both insert; the loser's key is dropped and it reads the winner's.
    sqlx::query("INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO NOTHING")
        .bind(VAPID_KEY)
        .bind(B64.encode(key.to_bytes()))
        .execute(db)
        .await?;
    let saved: String = sqlx::query_scalar("SELECT value FROM settings WHERE key = ?").bind(VAPID_KEY).fetch_one(db).await?;
    Ok(SecretKey::from_slice(&B64.decode(saved)?)?)
}

fn random_secret() -> SecretKey {
    loop {
        let mut bytes = [0u8; 32];
        getrandom::fill(&mut bytes).expect("the OS gives random bytes");
        if let Ok(key) = SecretKey::from_slice(&bytes) {
            return key;
        }
    }
}

/// A public key as the 65-byte uncompressed point browsers and push services use.
fn raw_public(key: &PublicKey) -> Vec<u8> {
    key.to_sec1_point(false).as_bytes().to_vec()
}

/// A browser's push subscription, as `PushSubscription.toJSON()` gives it.
#[derive(Deserialize, Serialize, Clone, Debug)]
pub struct Subscription {
    pub endpoint: String,
    pub keys: SubKeys,
}

#[derive(Deserialize, Serialize, Clone, Debug)]
pub struct SubKeys {
    pub p256dh: String,
    pub auth: String,
}

/// `payload` encrypted for a browser's keys, as the body of a push message (RFC 8291 + RFC 8188,
/// one record).
pub fn encrypt(sub: &SubKeys, payload: &[u8]) -> anyhow::Result<Vec<u8>> {
    let mut salt = [0u8; 16];
    getrandom::fill(&mut salt)?;
    encrypt_with(sub, payload, &random_secret(), salt)
}

/// `encrypt` with a given key pair and salt, which are random in real use.
fn encrypt_with(sub: &SubKeys, payload: &[u8], ours: &SecretKey, salt: [u8; 16]) -> anyhow::Result<Vec<u8>> {
    let ua_raw = B64.decode(sub.p256dh.trim_end_matches('='))?;
    let ua_public = PublicKey::from_sec1_bytes(&ua_raw)?;
    let auth = B64.decode(sub.auth.trim_end_matches('='))?;
    let as_raw = raw_public(&ours.public_key());
    let shared = p256::ecdh::diffie_hellman(ours.to_nonzero_scalar(), ua_public.as_affine());

    let mut key_info = b"WebPush: info\0".to_vec();
    key_info.extend_from_slice(&ua_raw);
    key_info.extend_from_slice(&as_raw);
    let mut ikm = [0u8; 32];
    Hkdf::<Sha256>::new(Some(&auth), shared.raw_secret_bytes().as_slice())
        .expand(&key_info, &mut ikm)
        .map_err(|_| anyhow::anyhow!("hkdf"))?;

    let prk = Hkdf::<Sha256>::new(Some(&salt), &ikm);
    let (mut cek, mut nonce) = ([0u8; 16], [0u8; 12]);
    prk.expand(b"Content-Encoding: aes128gcm\0", &mut cek).map_err(|_| anyhow::anyhow!("hkdf"))?;
    prk.expand(b"Content-Encoding: nonce\0", &mut nonce).map_err(|_| anyhow::anyhow!("hkdf"))?;

    // One record, so it ends with the last-record delimiter and no padding.
    let mut plain = payload.to_vec();
    plain.push(2);
    let sealed = Aes128Gcm::new_from_slice(&cek)
        .map_err(|_| anyhow::anyhow!("aes key"))?
        .encrypt(&nonce.into(), plain.as_slice())
        .map_err(|_| anyhow::anyhow!("aes-gcm"))?;

    let mut body = salt.to_vec();
    body.extend_from_slice(&4096u32.to_be_bytes());
    body.push(as_raw.len() as u8);
    body.extend_from_slice(&as_raw);
    body.extend_from_slice(&sealed);
    Ok(body)
}

/// The `Authorization` header for a push service: a VAPID token for its origin, signed with our key.
fn vapid_header(key: &SecretKey, endpoint: &str, subject: &str) -> anyhow::Result<String> {
    let url = reqwest::Url::parse(endpoint)?;
    let aud = url.origin().ascii_serialization();
    let exp = now_ms() / 1000 + 12 * 60 * 60;
    let head = B64.encode(br#"{"typ":"JWT","alg":"ES256"}"#);
    let claims = B64.encode(serde_json::to_vec(&json!({ "aud": aud, "exp": exp, "sub": subject }))?);
    let signing = format!("{head}.{claims}");
    let sig: Signature = SigningKey::from(key).sign(signing.as_bytes());
    let k = B64.encode(raw_public(&key.public_key()));
    Ok(format!("vapid t={signing}.{}, k={k}", B64.encode(sig.to_bytes())))
}

/// What happened to one message.
#[derive(Debug, PartialEq, Eq)]
pub enum Sent {
    Ok,
    /// The browser unsubscribed or the subscription expired; forget it.
    Gone,
    Failed,
}

/// Sends `payload` (JSON the service worker reads) to one subscription. Lives for 12 hours at the
/// push service if the device is off.
pub async fn send(state: &AppState, sub: &Subscription, payload: &serde_json::Value) -> Sent {
    let result = async {
        let key = vapid(&state.db).await?;
        let subject = match &state.config.public_url {
            Some(url) if url.starts_with("https://") => url.clone(),
            _ => "mailto:gnotes@example.com".to_owned(),
        };
        let body = encrypt(&sub.keys, &serde_json::to_vec(payload)?)?;
        let res = state
            .http
            .post(&sub.endpoint)
            .header("Authorization", vapid_header(&key, &sub.endpoint, &subject)?)
            .header("Content-Encoding", "aes128gcm")
            .header("Content-Type", "application/octet-stream")
            .header("TTL", "43200")
            .header("Urgency", "high")
            .timeout(std::time::Duration::from_secs(20))
            .body(body)
            .send()
            .await?;
        anyhow::Ok(res.status())
    }
    .await;
    match result {
        Ok(s) if s.is_success() => Sent::Ok,
        Ok(s) if s.as_u16() == 404 || s.as_u16() == 410 => Sent::Gone,
        Ok(s) => {
            tracing::warn!("push to {} answered {s}", host(&sub.endpoint));
            Sent::Failed
        }
        Err(e) => {
            tracing::warn!("push to {}: {e:#}", host(&sub.endpoint));
            Sent::Failed
        }
    }
}

/// The push service's host, for logs; the rest of the endpoint identifies the device.
fn host(endpoint: &str) -> String {
    reqwest::Url::parse(endpoint).ok().and_then(|u| u.host_str().map(str::to_owned)).unwrap_or_default()
}

/// Sends `payload` to every device `user` turned reminders on for, forgetting ones that are gone.
/// Returns how many got it.
pub async fn send_to_user(state: &AppState, user: &str, payload: &serde_json::Value) -> anyhow::Result<usize> {
    let rows: Vec<(String, String, String)> = sqlx::query_as("SELECT endpoint, p256dh, auth FROM push_subs WHERE user_id = ?")
        .bind(user)
        .fetch_all(&state.db)
        .await?;
    let mut ok = 0;
    for (endpoint, p256dh, auth) in rows {
        let sub = Subscription { endpoint, keys: SubKeys { p256dh, auth } };
        match send(state, &sub, payload).await {
            Sent::Ok => ok += 1,
            Sent::Gone => {
                sqlx::query("DELETE FROM push_subs WHERE endpoint = ?").bind(&sub.endpoint).execute(&state.db).await?;
            }
            Sent::Failed => {}
        }
    }
    Ok(ok)
}

/// `GET /push/key`: the server's VAPID public key, for `pushManager.subscribe`.
pub async fn public_key(State(state): State<AppState>, CurrentUser(_): CurrentUser) -> ApiResult<Json<serde_json::Value>> {
    let key = vapid(&state.db).await?;
    Ok(Json(json!({ "key": B64.encode(raw_public(&key.public_key())) })))
}

/// `POST /push/subscribe {endpoint, keys: {p256dh, auth}}`: this device gets reminders. A device
/// that was someone else's (a shared computer) moves to the caller.
pub async fn subscribe(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(sub): Json<Subscription>) -> ApiResult<Json<serde_json::Value>> {
    let url = reqwest::Url::parse(&sub.endpoint).map_err(|_| AppError::BadRequest("endpoint is a URL".into()))?;
    if url.scheme() != "https" {
        return Err(AppError::BadRequest("endpoint is an https URL".into()));
    }
    let key_ok = B64.decode(sub.keys.p256dh.trim_end_matches('=')).ok().is_some_and(|k| PublicKey::from_sec1_bytes(&k).is_ok());
    let auth_ok = B64.decode(sub.keys.auth.trim_end_matches('=')).is_ok_and(|a| a.len() == 16);
    if !key_ok || !auth_ok {
        return Err(AppError::BadRequest("keys aren't a push subscription's".into()));
    }
    sqlx::query(
        "INSERT INTO push_subs (user_id, endpoint, p256dh, auth, created_at) VALUES (?, ?, ?, ?, ?)
         ON CONFLICT(endpoint) DO UPDATE SET user_id = excluded.user_id, p256dh = excluded.p256dh, auth = excluded.auth",
    )
    .bind(&me.id)
    .bind(&sub.endpoint)
    .bind(&sub.keys.p256dh)
    .bind(&sub.keys.auth)
    .bind(now_ms())
    .execute(&state.db)
    .await?;
    Ok(Json(json!({ "ok": true })))
}

#[derive(Deserialize)]
pub struct Endpoint {
    pub endpoint: String,
}

/// `POST /push/unsubscribe {endpoint}`: this device stops getting reminders.
pub async fn unsubscribe(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(e): Json<Endpoint>) -> ApiResult<Json<serde_json::Value>> {
    sqlx::query("DELETE FROM push_subs WHERE endpoint = ? AND user_id = ?").bind(&e.endpoint).bind(&me.id).execute(&state.db).await?;
    Ok(Json(json!({ "ok": true })))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Decrypts what `encrypt` made the way a browser would, with the browser's private key.
    #[test]
    fn a_browser_can_read_what_we_encrypt() {
        let ua = random_secret();
        let mut auth = [0u8; 16];
        getrandom::fill(&mut auth).unwrap();
        let keys = SubKeys { p256dh: B64.encode(raw_public(&ua.public_key())), auth: B64.encode(auth) };
        let body = encrypt(&keys, b"{\"title\":\"Tea\"}").unwrap();

        let salt = &body[..16];
        assert_eq!(u32::from_be_bytes(body[16..20].try_into().unwrap()), 4096);
        let idlen = body[20] as usize;
        let as_raw = &body[21..21 + idlen];
        let sealed = &body[21 + idlen..];
        let as_public = PublicKey::from_sec1_bytes(as_raw).unwrap();
        let shared = p256::ecdh::diffie_hellman(ua.to_nonzero_scalar(), as_public.as_affine());
        let mut info = b"WebPush: info\0".to_vec();
        info.extend_from_slice(&raw_public(&ua.public_key()));
        info.extend_from_slice(as_raw);
        let mut ikm = [0u8; 32];
        Hkdf::<Sha256>::new(Some(&auth), shared.raw_secret_bytes().as_slice()).expand(&info, &mut ikm).unwrap();
        let prk = Hkdf::<Sha256>::new(Some(salt), &ikm);
        let (mut cek, mut nonce) = ([0u8; 16], [0u8; 12]);
        prk.expand(b"Content-Encoding: aes128gcm\0", &mut cek).unwrap();
        prk.expand(b"Content-Encoding: nonce\0", &mut nonce).unwrap();
        let plain = Aes128Gcm::new_from_slice(&cek).unwrap().decrypt(&nonce.into(), sealed).unwrap();
        assert_eq!(plain, b"{\"title\":\"Tea\"}\x02");
    }

    /// RFC 8291, Appendix A.
    #[test]
    fn matches_the_rfc_example() {
        let keys = SubKeys {
            p256dh: "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4".into(),
            auth: "BTBZMqHH6r4Tts7J_aSIgg".into(),
        };
        let ours = SecretKey::from_slice(&B64.decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw").unwrap()).unwrap();
        let salt: [u8; 16] = B64.decode("DGv6ra1nlYgDCS1FRnbzlw").unwrap().try_into().unwrap();
        let body = encrypt_with(&keys, b"When I grow up, I want to be a watermelon", &ours, salt).unwrap();
        assert_eq!(
            B64.encode(body),
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN"
        );
    }

    #[test]
    fn vapid_tokens_verify_with_the_public_key() {
        use p256::ecdsa::{VerifyingKey, signature::Verifier};
        let key = random_secret();
        let header = vapid_header(&key, "https://push.example.com/send/abc", "mailto:a@b.c").unwrap();
        let token = header.strip_prefix("vapid t=").unwrap().split(", k=").next().unwrap();
        let (signed, sig) = token.rsplit_once('.').unwrap();
        let sig = Signature::from_slice(&B64.decode(sig).unwrap()).unwrap();
        VerifyingKey::from(key.public_key()).verify(signed.as_bytes(), &sig).unwrap();
        let claims: serde_json::Value = serde_json::from_slice(&B64.decode(signed.split('.').nth(1).unwrap()).unwrap()).unwrap();
        assert_eq!(claims["aud"], "https://push.example.com");
    }
}
