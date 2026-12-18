// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Export staging (`stage-home`), Linux `.tar.gz` archives, and installer artifact directories.

pub mod home;
pub mod installer;
pub mod linux_archive;
pub mod nsis;
pub mod zip_archive;

#[cfg(test)]
mod test_support;

use std::path::{Path, PathBuf};

/// Joins a path with `/` separators onto a directory, one element at a time, so the result has native separators.
pub(crate) fn join_slash(base: &Path, relative: &str) -> PathBuf {
    let mut path = base.to_path_buf();
    path.extend(relative.split('/').filter(|element| !element.is_empty()));
    path
}
