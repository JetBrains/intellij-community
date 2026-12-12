// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The tree of `content_module_jar` and its inventory.

use std::collections::HashMap;
use std::fs;
use std::io;
use std::path::Path;

use anyhow::{Context as _, bail};
use filemeta::EntryType;
use jarpack::Jar;

use crate::PlannedFile;

/// Writes the planned files below `dir` and the inventory of the tree to `metadata_file`.
///
/// `dir` is the directory that Bazel declared. The tool creates it when it is absent, and it refuses a directory that
/// holds an entry, because the collector trusts the inventory: every file of the tree must be one that this run wrote.
/// Each directory that the tool creates gets the mode 0755 under any umask, and each file the mode of the plan.
///
/// The inventory has the root by the name of `dir`, and every directory and file below it. A file states the mode of
/// the plan and each directory [`filemeta::DIRECTORY_MODE`]. No mode comes from a stat, so the umask and the file system
/// change no byte. The collector reads the inventory under the root `native`.
pub(crate) fn write(jar: &Jar, library: &Path, files: &[PlannedFile<'_>], dir: &Path, metadata_file: &Path) -> anyhow::Result<()> {
    filemeta::create_dir_all_0755(dir)?;
    refuse_entries(dir)?;
    for planned in files {
        let data = crate::data(jar, library, planned)?;
        let target = dir.join(&planned.file.relative_path);
        if let Some(parent) = target.parent() {
            filemeta::create_dir_all_0755(parent)?;
        }
        fs::write(&target, &data).with_context(|| target.display().to_string())?;
        // The mode of a new file is subject to the umask, and the inventory records the mode of the plan.
        fscopy::set_mode(&target, planned.file.mode)?;
    }
    write_inventory(files, dir, metadata_file)
}

/// Refuses a tree that holds an entry. The error names the first entry in name order, so the text does not depend on the
/// order of `read_dir`.
fn refuse_entries(dir: &Path) -> anyhow::Result<()> {
    let in_tree = |error: io::Error| anyhow::Error::from(error).context(dir.display().to_string());
    let mut names = Vec::new();
    for entry in fs::read_dir(dir).map_err(in_tree)? {
        names.push(entry.map_err(in_tree)?.file_name().to_string_lossy().into_owned());
    }
    if let Some(first) = names.iter().min() {
        bail!("the native tree {} is not empty: {first}", dir.display());
    }
    Ok(())
}

fn write_inventory(files: &[PlannedFile<'_>], dir: &Path, metadata_file: &Path) -> anyhow::Result<()> {
    let base = dir
        .file_name()
        .map(|name| name.to_string_lossy().into_owned())
        .with_context(|| format!("the native tree {} has no name", dir.display()))?;
    let modes: HashMap<&str, u32> = files
        .iter()
        .map(|planned| (planned.file.relative_path.as_str(), planned.file.mode))
        .collect();
    let mut entries = vec![filemeta::inspect(dir, &base)?];
    for mut item in filemeta::inventory(dir)? {
        if item.entry_type == EntryType::File {
            let Some(&mode) = modes.get(item.relative_path.as_str()) else {
                bail!(
                    "the native tree {} holds a file that the plan does not name: {}",
                    dir.display(),
                    item.relative_path
                );
            };
            item.mode = mode;
            item.executable = mode & 0o111 != 0;
        }
        item.relative_path = format!("{base}/{}", item.relative_path);
        entries.push(item);
    }
    filemeta::write(metadata_file, &entries)
}
