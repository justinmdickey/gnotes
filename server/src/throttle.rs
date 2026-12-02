//! Slows down password guessing now that the server can face the internet: after too many wrong
//! passwords for one username, or from one address, logins are refused for a while. Kept in memory,
//! so a restart forgets it; that's fine for a lock measured in minutes.

use std::{
    collections::HashMap,
    sync::Mutex,
    time::{Duration, Instant},
};

use axum::http::HeaderMap;

/// How long a lock lasts, counted from the last wrong password.
pub const WINDOW: Duration = Duration::from_secs(15 * 60);
/// Wrong passwords for one username before it's locked.
pub const PER_USER: u32 = 5;
/// Wrong passwords from one address, across usernames, before it's locked. Higher than
/// `PER_USER` because a household shares one address.
pub const PER_IP: u32 = 20;

#[derive(Default)]
pub struct LoginThrottle {
    /// key -> (wrong passwords, when the last one was)
    fails: Mutex<HashMap<String, (u32, Instant)>>,
}

impl LoginThrottle {
    fn keys(username: &str, ip: Option<&str>) -> Vec<(String, u32)> {
        let mut keys = vec![(format!("u:{username}"), PER_USER)];
        if let Some(ip) = ip {
            keys.push((format!("ip:{ip}"), PER_IP));
        }
        keys
    }

    /// Whether this username or address is locked right now.
    pub fn blocked(&self, username: &str, ip: Option<&str>) -> bool {
        let mut fails = self.fails.lock().unwrap();
        let now = Instant::now();
        fails.retain(|_, (_, last)| now.duration_since(*last) < WINDOW);
        Self::keys(username, ip).iter().any(|(k, max)| fails.get(k).is_some_and(|(n, _)| n >= max))
    }

    pub fn failed(&self, username: &str, ip: Option<&str>) {
        let mut fails = self.fails.lock().unwrap();
        let now = Instant::now();
        for (k, _) in Self::keys(username, ip) {
            let entry = fails.entry(k).or_insert((0, now));
            entry.0 += 1;
            entry.1 = now;
        }
    }

    /// A right password clears the username's count (not the address's: one person getting in
    /// shouldn't reset someone else guessing from the same place).
    pub fn succeeded(&self, username: &str) {
        self.fails.lock().unwrap().remove(&format!("u:{username}"));
    }
}

/// The caller's address as the proxy in front reports it: Cloudflare's tunnel sets
/// `CF-Connecting-IP`, Traefik sets `X-Forwarded-For`. `None` for a direct connection, which only
/// happens on the local network, so only the per-username limit applies there.
pub fn client_ip(headers: &HeaderMap) -> Option<String> {
    let get = |name: &str| headers.get(name).and_then(|v| v.to_str().ok()).map(str::trim).filter(|s| !s.is_empty());
    get("cf-connecting-ip")
        .or_else(|| get("x-forwarded-for").and_then(|v| v.split(',').next()).map(str::trim))
        .or_else(|| get("x-real-ip"))
        .map(str::to_owned)
}
