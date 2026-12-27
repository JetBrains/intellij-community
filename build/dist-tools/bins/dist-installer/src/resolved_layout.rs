// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Reader for `resolved-layout.json` written by `dist-composer --resolved-layout`.

use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use serde::Deserialize;

const RESOLVED_LAYOUT_VERSION: u32 = 1;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ResolvedLayout {
    pub(crate) version: u32,
    #[serde(default)]
    pub(crate) home_prefix: String,
    pub(crate) entries: Vec<ResolvedLayoutEntry>,
}

#[derive(Debug, Deserialize)]
#[serde(tag = "kind", rename_all = "lowercase", rename_all_fields = "camelCase")]
pub(crate) enum ResolvedLayoutEntry {
    File {
        path: String,
        source: PathBuf,
        #[serde(default)]
        metadata: bool,
    },
    Directory {
        path: String,
    },
    Symlink {
        path: String,
    },
}

impl ResolvedLayout {
    /// The path and the source of each file entry, without the metadata files.
    pub(crate) fn into_content_files(self) -> Vec<(String, PathBuf)> {
        self.entries
            .into_iter()
            .filter_map(|entry| match entry {
                ResolvedLayoutEntry::File {
                    path,
                    source,
                    metadata: false,
                } => Some((path, source)),
                _ => None,
            })
            .collect()
    }
}

impl ResolvedLayoutEntry {
    pub(crate) fn path(&self) -> &str {
        match self {
            Self::File { path, .. } | Self::Directory { path } | Self::Symlink { path } => path,
        }
    }
}

pub(crate) fn read(path: &Path) -> Result<ResolvedLayout> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
    let layout: ResolvedLayout = serde_json::from_str(&text).with_context(|| format!("{} is not a resolved layout", path.display()))?;
    if layout.version != RESOLVED_LAYOUT_VERSION {
        bail!(
            "{} has the version {}, not {RESOLVED_LAYOUT_VERSION}",
            path.display(),
            layout.version
        );
    }
    Ok(layout)
}
