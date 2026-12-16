// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of junk paths in an installer home.

use std::path::Path;

use anyhow::{Context as _, Result, bail};
use walkdir::WalkDir;

/// The names of the files and directories that an installer must not hold, in any case.
const JUNK_NAMES: [&str; 2] = ["__MACOSX", ".DS_Store"];

/// Refuses `dir` when a file, a directory or a link below it has a junk name, such as `.DS_Store`, in any case. The error
/// names every such path.
pub(crate) fn check(dir: &Path) -> Result<()> {
    let mut junk = Vec::new();
    for entry in WalkDir::new(dir).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", dir.display()))?;
        let name = entry.file_name().to_string_lossy();
        if JUNK_NAMES.iter().any(|junk_name| name.eq_ignore_ascii_case(junk_name)) {
            junk.push(entry.path().display().to_string());
        }
    }
    if !junk.is_empty() {
        bail!("{} has {} junk file(s):\n{}", dir.display(), junk.len(), junk.join("\n"));
    }
    Ok(())
}

#[cfg(test)]
mod tests;
