//! The link that installs a build with Toolbox, and the page with this link.

use std::fs;
use std::path::Path;

use anyhow::Context as _;

const PAGE: &str = include_str!("install-page.html");
const LINK_MARKER: &str = "@@link@@";

/// Writes `feed_link.txt` and `toolbox.feedjet.html` to the artifact directory. `feed` is the name of the feed file.
pub(crate) fn write(artifacts: &Path, artifacts_url: &str, feed: &str) -> anyhow::Result<()> {
    let link = feed_link(artifacts_url, feed);
    write_file(&artifacts.join("toolbox.feedjet.html"), &PAGE.replace(LINK_MARKER, &link))?;
    write_file(&artifacts.join("feed_link.txt"), &link)
}

fn feed_link(artifacts_url: &str, feed: &str) -> String {
    let url = percent_encode(&format!("{artifacts_url}/feed/feeds/{feed}"));
    format!("jetbrains://toolbox/feedjet?url={url}")
}

/// Encodes each byte that has a meaning in a URL.
fn percent_encode(text: &str) -> String {
    let mut result = String::with_capacity(text.len());
    for byte in text.bytes() {
        if byte.is_ascii_alphanumeric() || b"-._".contains(&byte) {
            result.push(char::from(byte));
        } else {
            result.push_str(&format!("%{byte:02X}"));
        }
    }
    result
}

fn write_file(path: &Path, content: &str) -> anyhow::Result<()> {
    fs::write(path, content).with_context(|| format!("cannot write {}", path.display()))
}

#[cfg(test)]
mod tests;
