// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The inventory of the packed jar.

use std::fs;
use std::path::Path;

use anyhow::{Context as _, bail};
use filemeta::{Entry, EntryType};
use jarpack::{MergeReport, MergeSpec};

/// The counters of one inventory, the tags of the `inventory packing output` span.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) struct InventoryReport {
    /// `fileCount`: all entries of the inventory.
    pub(crate) file_count: u64,
    /// `hashedFileCount`: the jar.
    pub(crate) hashed_file_count: u64,
    /// `byteCount`: the size of the jar.
    pub(crate) byte_count: u64,
}

/// Writes the metadata of the jar that the spec packed to [`MergeSpec::metadata_file`].
///
/// `merged` is the report of the merge that wrote the jar. It holds the size and the content hash of the jar, so the
/// jar is not read again.
pub(crate) fn write_inventory(spec: &MergeSpec, merged: &MergeReport) -> anyhow::Result<InventoryReport> {
    let Some(metadata_file) = &spec.metadata_file else {
        bail!("{}: the spec names no metadata file", spec.output.display());
    };
    let jar = jar_entry(&spec.output, merged)?;
    filemeta::write(metadata_file, std::slice::from_ref(&jar))?;
    Ok(InventoryReport {
        file_count: 1,
        hashed_file_count: 1,
        byte_count: merged.bytes_written,
    })
}

/// Returns the entry of the jar at `output` from the report of its merge. One stat that does not follow a link checks
/// that the jar is a regular file. A jar is never executable, so its mode is [`filemeta::file_mode`] of `false`, not
/// the mode that the umask gave the file. The result equals `filemeta::inspect` of the jar.
fn jar_entry(output: &Path, merged: &MergeReport) -> anyhow::Result<Entry> {
    let metadata = fs::symlink_metadata(output).with_context(|| output.display().to_string())?;
    if !metadata.is_file() {
        bail!("the packed jar is not a regular file: {}", output.display());
    }
    Ok(Entry {
        relative_path: file_name(output),
        entry_type: EntryType::File,
        hash: merged.content_hash,
        size: merged.bytes_written,
        mode: filemeta::file_mode(false),
        executable: false,
        symlink_target: String::new(),
        mac_binary: None,
    })
}

fn file_name(path: &Path) -> String {
    path.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
}

#[cfg(test)]
mod tests;
