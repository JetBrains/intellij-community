//! The image pins of `provision/versions.env` of this workspace, read at compile time. So the controller, the guest
//! agent and the image pipeline cannot hold two copies that drift: a Tart golden default had already drifted once.

use std::collections::BTreeMap;
use std::sync::LazyLock;

#[cfg(test)]
mod tests;

/// The file, embedded. Three levels up from this source file (`src`, `avl-wire`, `crates`) is the workspace
/// directory; Bazel names the file in `compile_data`.
pub const VERSIONS_ENV: &str = include_str!("../../../provision/versions.env");

static PINS: LazyLock<BTreeMap<String, String>> =
    LazyLock::new(|| parse(VERSIONS_ENV).unwrap_or_else(|error| panic!("versions.env: {error}")));

/// `NAME=value` assignments, with a `${NAME}` reference expanded from the assignments above it, which is
/// what the shell that sources the file does. An unexpanded reference is an error rather than a literal.
pub fn parse(text: &str) -> Result<BTreeMap<String, String>, String> {
    let mut pins: BTreeMap<String, String> = BTreeMap::new();
    for line in text.lines().map(str::trim) {
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some((name, value)) = line.split_once('=') else {
            continue;
        };
        let mut value = value.to_owned();
        for (known, resolved) in &pins {
            value = value.replace(&format!("${{{known}}}"), resolved);
        }
        if value.contains("${") {
            return Err(format!("{name}={value} names something not declared above it"));
        }
        pins.insert(name.to_owned(), value);
    }
    Ok(pins)
}

/// # Panics
/// When the embedded file lacks the name: the crate's own unit test reads every name this module uses.
fn pin(name: &str) -> &'static str {
    PINS.get(name)
        .map(String::as_str)
        .filter(|value| !value.is_empty())
        .unwrap_or_else(|| panic!("versions.env declares no {name}"))
}

/// The sealed golden a Tart macOS worker is cloned from when `AIR_VM_GOLDEN_VM` names none (`GOLDEN_VM`, the
/// name `build-golden.sh` gives the built VM).
pub fn tart_golden_vm() -> &'static str {
    pin("GOLDEN_VM")
}

/// The Node major of a worker's guest, one number for both guests (`NODE_MAJOR`). The macOS golden installs
/// this major from Homebrew. The Docker image installs a Node of this major, and a unit test checks the
/// Dockerfile against it. A current `@openai/codex` refuses an older major.
///
/// # Panics
/// When `NODE_MAJOR` is not a number; the unit test reads it.
pub fn guest_node_major() -> u32 {
    let major = pin("NODE_MAJOR");
    major
        .parse()
        .unwrap_or_else(|_| panic!("versions.env NODE_MAJOR={major} is not a number"))
}

/// The Ubuntu image a Docker worker's image is built on, addressed by digest (`DOCKER_BASE_IMAGE`). The pin
/// names Ubuntu 26.04. It is an input of the image tag, so a digest bump builds the image again.
pub fn docker_base_image() -> &'static str {
    pin("DOCKER_BASE_IMAGE")
}
