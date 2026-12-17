// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Published plugin repositories, `plugins.xml`, keymap plugins, and FastCDC block maps.

pub mod blockmap;
pub mod java_properties;
pub mod plugin_repository;
pub mod published_plugins;

#[cfg(test)]
mod test_support;

use std::path::{Path, PathBuf};

/// Joins a path with `/` separators onto a directory, one element at a time, so the result has native separators.
pub(crate) fn join_slash(base: &Path, relative: &str) -> PathBuf {
    let mut path = base.to_path_buf();
    path.extend(relative.split('/').filter(|element| !element.is_empty()));
    path
}
