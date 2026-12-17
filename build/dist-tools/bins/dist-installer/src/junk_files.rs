// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of junk paths in an installer home.

use std::fmt;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result};
use walkdir::WalkDir;

/// The names of the files and directories that an installer must not hold, in any case.
const JUNK_NAMES: [&str; 2] = ["__MACOSX", ".DS_Store"];

/// The junk paths of a check, in walk order. The error of [`check`] is this type when the check found a junk path.
#[derive(Debug)]
pub(crate) struct Problems {
    root: PathBuf,
    paths: Vec<String>,
}

impl Problems {
    pub(crate) fn paths(&self) -> &[String] {
        &self.paths
    }
}

impl fmt::Display for Problems {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            formatter,
            "{} has {} junk file(s):\n{}",
            self.root.display(),
            self.paths.len(),
            self.paths.join("\n")
        )
    }
}

impl std::error::Error for Problems {}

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
        return Err(Problems {
            root: dir.to_path_buf(),
            paths: junk,
        }
        .into());
    }
    Ok(())
}

#[cfg(test)]
mod tests;
