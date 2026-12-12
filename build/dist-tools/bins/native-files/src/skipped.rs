// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of the skip rules of an `ij_plugin` library jar.

use std::fs;
use std::path::Path;

use anyhow::{Context as _, bail};
use jarpack::Jar;
use jarpack::nativelib;

/// Refuses a native entry of `jar` that no rule of the file `rules` covers.
///
/// The `ij_plugin` rule skips the native entries of a library jar by hand, so that the plugin jar holds none of them.
/// The file has one rule per line: an entry path inside the jar, or a directory that ends with `/` and covers every
/// entry below it. An empty line states no rule. An entry is native when [`nativelib::is_native_entry`] accepts it. The
/// error names every uncovered entry, in the order of the jar.
pub(crate) fn check(jar: &Jar, library: &Path, rules: &Path) -> anyhow::Result<()> {
    let text = fs::read_to_string(rules).with_context(|| rules.display().to_string())?;
    let rules: Vec<&str> = text.lines().filter(|line| !line.is_empty()).collect();
    let covered = |name: &str| {
        rules.iter().any(|rule| {
            if rule.ends_with('/') {
                name.starts_with(rule)
            } else {
                name == *rule
            }
        })
    };
    let uncovered: Vec<&str> = jar
        .entries()
        .map(|entry| entry.name)
        .filter(|name| nativelib::is_native_entry(name) && !covered(name))
        .collect();
    if !uncovered.is_empty() {
        bail!(
            "{}: no skip rule covers the native entries {}",
            library.display(),
            uncovered.join(", ")
        );
    }
    Ok(())
}
