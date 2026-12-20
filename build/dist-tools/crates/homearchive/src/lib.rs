// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Export staging (`stage-home`), Linux `.tar.gz` archives, and installer artifact directories.

pub mod home;
pub mod installer;
pub mod launch_model;
pub mod linux_archive;
pub mod nsis;
pub mod nsis_reader;
pub mod nsis_repack;
pub mod zip_archive;

#[cfg(test)]
mod test_support;

use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result};

/// Joins a path with `/` separators onto a directory, one element at a time, so the result has native separators.
pub(crate) fn join_slash(base: &Path, relative: &str) -> PathBuf {
    let mut path = base.to_path_buf();
    path.extend(relative.split('/').filter(|element| !element.is_empty()));
    path
}

/// Converts a relative host path into a slash-separated UTF-8 path.
pub(crate) fn relative_slash(relative: &Path) -> Result<String> {
    let mut parts = Vec::new();
    for component in relative.components() {
        let part = component
            .as_os_str()
            .to_str()
            .with_context(|| format!("non-UTF-8 path {}", relative.display()))?;
        parts.push(part);
    }
    Ok(parts.join("/"))
}
