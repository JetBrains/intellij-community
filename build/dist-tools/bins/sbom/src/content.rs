// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The libraries that each jar of a distribution merges, from the layout of the runtime module repository.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

use anyhow::{Context as _, bail};
use serde::Deserialize;

use crate::read_text;

#[derive(Deserialize)]
struct Layout {
    plugins: Vec<Plugin>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Plugin {
    /// The distribution holds no file of such a plugin.
    #[serde(default)]
    additional_frontend_only_plugin: bool,
    entries: Vec<Entry>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Entry {
    kind: Kind,
    name: String,
    /// An entry of a frontend-only plugin has none.
    path: Option<String>,
    label: Option<String>,
    library_file: Option<String>,
}

/// One library, or one jar of it, that a jar of the distribution merges.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub(crate) struct LibraryFile {
    /// The normalized label of the library.
    pub(crate) label: String,
    /// The file name of the jar. A library without a jar has none.
    pub(crate) file: Option<String>,
}

#[derive(Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
enum Kind {
    Module,
    ProjectLibrary,
    ModuleLibrary,
}

/// Reads the libraries of each jar, by the path of the jar relative to the home. A jar without a
/// library is left out.
pub(crate) fn read_library_jars(file: &Path) -> anyhow::Result<BTreeMap<String, BTreeSet<LibraryFile>>> {
    let layout: Layout =
        serde_json::from_str(&read_text(file)?).with_context(|| format!("{} is not a runtime module repository layout", file.display()))?;
    let mut jars: BTreeMap<String, BTreeSet<LibraryFile>> = BTreeMap::new();
    for entry in layout
        .plugins
        .into_iter()
        .filter(|plugin| !plugin.additional_frontend_only_plugin)
        .flat_map(|plugin| plugin.entries)
        .filter(|entry| entry.kind != Kind::Module)
    {
        let (Some(path), Some(label)) = (entry.path, entry.label) else {
            bail!("{}: a library of {} has no path or no label", file.display(), entry.name);
        };
        jars.entry(path).or_default().insert(LibraryFile {
            label: normalize_label(&label),
            file: entry.library_file,
        });
    }
    if jars.is_empty() {
        bail!("{} names no library", file.display());
    }
    Ok(jars)
}

/// One form for a label that the layout spells as `@lib//:asm` and the library metadata as `@@lib+//:asm`.
pub(crate) fn normalize_label(label: &str) -> String {
    match label.split_once("//") {
        Some((repository, target)) => {
            let repository = repository.trim_start_matches('@').trim_end_matches('+');
            let at = if repository.is_empty() { "" } else { "@" };
            format!("{at}{repository}//{target}")
        }
        None => label.to_owned(),
    }
}
