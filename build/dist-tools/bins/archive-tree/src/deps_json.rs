// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Points the libraries of a .NET tool to the backend that the same distribution holds.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use serde::Deserialize;

use crate::archive::{EntryKind, LayoutArchive};

/// The directory of the shared libraries in the backend and in a tool.
const LIBRARY_DIRECTORY: &str = "NetCore/";
const FILE_SUFFIX: &str = ".deps.json";

/// The backend that gives its libraries to the `.deps.json` files at the root of the tree.
///
/// `HackDepsJson` of `RiderInstallTasks.cs` and `PatchDepsUtil.kt` do the same for the other packagers, so change them together.
#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct DepsJson {
    /// The archives of the backend.
    pub(crate) backend_archives: Vec<String>,
    /// The path from the tree to the backend, such as `../../DotFiles`.
    pub(crate) backend_path: String,
}

/// Changes the `.deps.json` files at the root of `tree`. A library that only the tree holds keeps its path.
pub(crate) fn patch(spec: &DepsJson, tree: &Path) -> Result<()> {
    let backend = backend_libraries(&spec.backend_archives)?;
    for entry in fs::read_dir(tree).with_context(|| tree.display().to_string())? {
        let entry = entry.with_context(|| tree.display().to_string())?;
        if !entry.file_name().to_string_lossy().ends_with(FILE_SUFFIX) {
            continue;
        }
        let file = entry.path();
        let text = fs::read_to_string(&file).with_context(|| file.display().to_string())?;
        let patched = patch_text(&text, &spec.backend_path, &backend, |library| tree.join(library).exists())
            .with_context(|| file.display().to_string())?;
        fs::write(&file, patched).with_context(|| file.display().to_string())?;
    }
    Ok(())
}

fn backend_libraries(archives: &[String]) -> Result<HashSet<String>> {
    let mut libraries = HashSet::new();
    for archive in archives {
        LayoutArchive::open(&PathBuf::from(archive))?.visit(&mut |entry| {
            if entry.kind == EntryKind::File && entry.name.starts_with(LIBRARY_DIRECTORY) {
                libraries.insert(entry.name.clone());
            }
            Ok(())
        })?;
    }
    Ok(libraries)
}

fn patch_text(text: &str, backend_path: &str, backend: &HashSet<String>, is_in_tree: impl Fn(&str) -> bool) -> Result<String> {
    // Each second part is a string of the JSON file. No path in these files has an escaped quote.
    let mut parts: Vec<String> = text.split('"').map(str::to_owned).collect();
    for library in parts.iter_mut().skip(1).step_by(2) {
        if !library.starts_with(LIBRARY_DIRECTORY) {
            continue;
        }
        if backend.contains(library.as_str()) {
            *library = format!("{backend_path}/{library}");
        } else if !is_in_tree(library) {
            bail!("neither the backend nor the tree holds {library:?}");
        }
    }
    Ok(parts.join("\""))
}
