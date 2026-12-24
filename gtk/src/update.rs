//! Is there a newer release? Asks the project's public tags at most every six hours; never downloads or installs anything,
//! the package manager (or `gtk/install.sh`) does that. Wording and flow are the Android app's (Preferences > Update).

use serde::Deserialize;

pub const SOURCE_URL: &str = "https://github.com/justinmdickey/gnotes";
const API_URL: &str = "https://api.github.com/repos/justinmdickey/gnotes";
/// An automatic check runs at most this often (seconds).
pub const EVERY: i64 = 6 * 3600;

const UNREACHABLE: &str = "Can't reach the update server";

#[derive(Debug, Clone, PartialEq)]
pub struct Release {
    pub version: String,
    /// The release's page.
    pub url: String,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub enum State {
    /// A development build: only the version is shown.
    Disabled,
    #[default]
    Idle,
    Checking,
    UpToDate,
    Available(Release),
    /// The check the user asked for failed.
    Failed(String),
}

impl State {
    pub fn release(&self) -> Option<&Release> {
        match self {
            State::Available(r) => Some(r),
            _ => None,
        }
    }

    /// Second line of "Check for updates".
    pub fn check_line(&self) -> &str {
        match self {
            State::Checking => "Checking…",
            State::UpToDate => "Up to date",
            State::Failed(m) => m,
            _ => "",
        }
    }
}

/// Where to ask, or `None` when this build isn't a release (`GNOTES_UPDATE_URL` points one at a fake server).
pub fn endpoint() -> Option<String> {
    if let Some(u) = std::env::var("GNOTES_UPDATE_URL").ok().filter(|u| !u.is_empty() && cfg!(debug_assertions)) {
        return Some(u);
    }
    (!cfg!(debug_assertions) && parts(crate::VERSION).is_some()).then(|| API_URL.to_owned())
}

/// `last` is 0 when the last check found an update, so the next start looks again and the dot is back.
pub fn due(last: i64, now: i64) -> bool {
    last <= 0 || now < last || now - last >= EVERY
}

/// "2.18.0" as numbers; what `git describe` adds after a dash (commits past the tag) doesn't count.
fn parts(v: &str) -> Option<[u64; 3]> {
    let mut it = v.split('-').next()?.split('.').map(|p| p.parse::<u64>().ok());
    let out = [it.next()??, it.next()??, it.next()??];
    it.next().is_none().then_some(out)
}

#[derive(Deserialize)]
struct Tag {
    name: String,
}

/// The highest `vX.Y.Z` tag above `current`, whatever order the list comes in. Android's own tags (`android-v…`) and
/// anything with a suffix aren't this app's.
pub fn newest(json: &str, current: &str) -> Result<Option<Release>, String> {
    let list: Vec<Tag> = serde_json::from_str(json).map_err(|_| UNREACHABLE.to_string())?;
    let mut best = parts(current).unwrap_or_default();
    let mut found = None;
    for t in &list {
        let Some(v) = t.name.strip_prefix('v').filter(|v| !v.contains('-')) else { continue };
        let Some(n) = parts(v) else { continue };
        if n > best {
            best = n;
            found = Some(Release { version: v.to_owned(), url: format!("{SOURCE_URL}/releases/tag/v{v}") });
        }
    }
    Ok(found)
}

pub async fn check(base: &str, current: &str) -> Result<Option<Release>, String> {
    let http = reqwest::Client::builder()
        .user_agent("gnotes-gtk")
        .timeout(std::time::Duration::from_secs(15))
        .https_only(base.starts_with("https://"))
        .build()
        .map_err(|_| UNREACHABLE.to_string())?;
    let r = http.get(format!("{base}/tags?per_page=100")).header("Accept", "application/vnd.github+json").send().await.map_err(|_| UNREACHABLE.to_string())?;
    match r.status().as_u16() {
        200..=299 => newest(&r.text().await.map_err(|_| UNREACHABLE.to_string())?, current),
        403 | 429 => Err("Too many checks. Try again later".into()),
        code => Err(format!("The update server answered {code}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TAGS: &str = r#"[{"name":"v2.9.0"},{"name":"android-v9.0.0"},{"name":"v2.19.0"},{"name":"v2.18.1"},{"name":"v3.0.0-rc1"},{"name":"latest"}]"#;

    #[test]
    fn the_highest_release_tag_wins_whatever_the_order() {
        let r = newest(TAGS, "2.18.0").unwrap().unwrap();
        assert_eq!((r.version.as_str(), r.url.as_str()), ("2.19.0", "https://github.com/justinmdickey/gnotes/releases/tag/v2.19.0"));
        assert_eq!(newest(TAGS, "2.19.0").unwrap(), None);
        // Built a few commits past the tag.
        assert_eq!(newest(TAGS, "2.19.0-4-gabc1234").unwrap(), None);
        assert_eq!(newest("[]", "2.18.0").unwrap(), None);
        assert_eq!(newest("<html>", "2.18.0").unwrap_err(), "Can't reach the update server");
    }

    #[test]
    fn a_build_without_a_version_has_none_to_compare() {
        assert_eq!(parts("dev"), None);
        assert_eq!(parts("2.18"), None);
        assert_eq!(parts("2.18.0-3-gabc"), Some([2, 18, 0]));
    }

    #[test]
    fn automatic_checks_are_six_hours_apart() {
        assert!(due(0, 1_000_000));
        assert!(!due(1_000_000, 1_000_000 + EVERY - 1));
        assert!(due(1_000_000, 1_000_000 + EVERY));
        assert!(due(2_000_000, 1_000_000)); // the clock went back
    }

    #[test]
    fn a_dead_server_says_so() {
        let e = crate::runtime().block_on(check("http://127.0.0.1:9", "0.1.0"));
        assert_eq!(e.unwrap_err(), "Can't reach the update server");
    }
}
