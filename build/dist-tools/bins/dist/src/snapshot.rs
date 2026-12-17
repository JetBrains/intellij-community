// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The composed-tree snapshot, so that "did this change what we ship?" is a diff and not an opinion.

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result, bail};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use walkdir::WalkDir;

use crate::bazel::{DEFAULT_OUTPUT_GROUP, Workspace};

/// The snapshot format that `snapshot take` writes and `snapshot diff` compares.
pub(crate) const SNAPSHOT_VERSION: i64 = 2;

/// The sidecars of a distribution, by name, with the suffix of the file.
const SIDECARS: [(&str, &str); 3] = [
    ("ide_config", ".ide.config"),
    ("fingerprint", ".fingerprint"),
    ("mac_binaries", ".mac-binaries.json"),
];

/// A composed distribution.
///
/// The question comes up at each ownership move: a jar changes producer, and the distribution must not notice. The
/// snapshot records the types, links and file hashes, plus the launch configuration and the fingerprint. It records no
/// mode, because Bazel writes every file and directory of an output tree as `0555`.
///
/// The declaration order is the field order of the file. An entry omits a zero `size`, an empty `sha256` and an empty
/// `linkTarget`. The reader ignores an unknown field, so it reads the `files` map and the `mode` of each entry that an
/// earlier writer added.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct Snapshot {
    pub(crate) target: String,
    pub(crate) sidecars: BTreeMap<String, String>,
    pub(crate) version: i64,
    pub(crate) entries: BTreeMap<String, SnapshotEntry>,
}

/// The type of one inventory entry.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub(crate) enum EntryType {
    #[default]
    File,
    Directory,
    Symlink,
}

/// One entry of the inventory.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct SnapshotEntry {
    #[serde(rename = "type")]
    pub(crate) entry_type: EntryType,
    #[serde(default, skip_serializing_if = "is_zero")]
    pub(crate) size: i64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub(crate) sha256: String,
    #[serde(default, rename = "linkTarget", skip_serializing_if = "String::is_empty")]
    pub(crate) link_target: String,
}

const fn is_zero(value: &i64) -> bool {
    *value == 0
}

/// Writes the snapshot of one distribution target. The command builds the target first.
pub(crate) fn snapshot_take(workspace: &Workspace, target: &str, out: &Path) -> Result<()> {
    let outputs = workspace.output_files(&[target], &[])?;
    let files: Vec<PathBuf> = outputs
        .files(target, DEFAULT_OUTPUT_GROUP)?
        .iter()
        .map(|file| workspace.exec_path(file))
        .collect();
    let (dist, sidecar_files) = distribution_outputs(target, &files)?;
    for (name, _) in SIDECARS {
        if !sidecar_files.contains_key(name) {
            bail!("{target} is missing the {name} artifact");
        }
    }

    let mut snapshot = Snapshot {
        target: target.to_owned(),
        version: SNAPSHOT_VERSION,
        entries: inventory_tree(&dist)?,
        ..Snapshot::default()
    };
    if snapshot.entries.is_empty() {
        bail!("{target} has no distribution entries; coverage would be empty");
    }
    for (name, file) in sidecar_files {
        let content = fs::read(&file).with_context(|| file.display().to_string())?;
        snapshot.sidecars.insert(name.to_owned(), lossy_text(&content));
    }

    write_snapshot(out, &snapshot)?;
    let regular_files = snapshot
        .entries
        .values()
        .filter(|entry| entry.entry_type == EntryType::File)
        .count();
    println!(
        "{target}: {} entries, {regular_files} regular files -> {}",
        snapshot.entries.len(),
        out.display()
    );
    Ok(())
}

/// Returns the bytes as text, with one U+FFFD for each byte that is not valid UTF-8.
///
/// `String::from_utf8_lossy` writes one U+FFFD for a truncated sequence of two or three bytes. Then two snapshots of
/// one sidecar could differ in the text.
/// Writes `snapshot` to `out`, and creates the missing directories of `out` first.
pub(crate) fn write_snapshot(out: &Path, snapshot: &Snapshot) -> Result<()> {
    if let Some(parent) = out.parent().filter(|parent| !parent.as_os_str().is_empty()) {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    fs::write(out, to_json(snapshot)?).with_context(|| out.display().to_string())
}

pub(crate) fn lossy_text(bytes: &[u8]) -> String {
    let mut text = String::with_capacity(bytes.len());
    for chunk in bytes.utf8_chunks() {
        text.push_str(chunk.valid());
        text.extend(std::iter::repeat_n(char::REPLACEMENT_CHARACTER, chunk.invalid().len()));
    }
    text
}

/// Returns the JSON of a snapshot, with a two-space indent and a trailing newline.
///
/// A string keeps `<`, `>` and `&` as they are. The reader also reads them in the escaped form `\u003c`.
pub(crate) fn to_json(snapshot: &Snapshot) -> Result<Vec<u8>> {
    let mut encoded = serde_json::to_vec_pretty(snapshot)?;
    encoded.push(b'\n');
    Ok(encoded)
}

/// Returns the entries below a directory, keyed by the path relative to it with `/` separators. The root can be a link.
pub(crate) fn inventory_tree(root: &Path) -> Result<BTreeMap<String, SnapshotEntry>> {
    let resolved = fscopy::resolve_links(root).with_context(|| root.display().to_string())?;
    if !fs::metadata(&resolved).with_context(|| resolved.display().to_string())?.is_dir() {
        bail!("inventory root is not a directory: {}", root.display());
    }
    let mut entries = BTreeMap::new();
    for entry in WalkDir::new(&resolved).min_depth(1) {
        let entry = entry.with_context(|| resolved.display().to_string())?;
        let relative = entry
            .path()
            .strip_prefix(&resolved)
            .ok()
            .and_then(distpath::slash_path)
            .unwrap_or_default();
        entries.insert(relative, inventory_entry(entry.path())?);
    }
    Ok(entries)
}

fn inventory_entry(file: &Path) -> Result<SnapshotEntry> {
    let metadata = fs::symlink_metadata(file).with_context(|| file.display().to_string())?;
    let file_type = metadata.file_type();
    let mut entry = SnapshotEntry::default();
    if file_type.is_file() {
        entry.entry_type = EntryType::File;
        entry.size = i64::try_from(metadata.len()).with_context(|| file.display().to_string())?;
        entry.sha256 = sha256_file(file)?;
    } else if file_type.is_dir() {
        entry.entry_type = EntryType::Directory;
    } else if file_type.is_symlink() {
        entry.entry_type = EntryType::Symlink;
        entry.link_target = fs::read_link(file)
            .with_context(|| file.display().to_string())?
            .to_string_lossy()
            .into_owned();
    } else {
        bail!("unsupported inventory entry {}: {file_type:?}", file.display());
    }
    Ok(entry)
}

/// Returns the output tree of a distribution target, plus its sidecars by name, from the default outputs of the target.
fn distribution_outputs(target: &str, files: &[PathBuf]) -> Result<(PathBuf, BTreeMap<&'static str, PathBuf>)> {
    let by_suffix = |suffix: &str| files.iter().find(|file| file.to_string_lossy().ends_with(suffix)).cloned();
    let Some(dist) = by_suffix(".dist") else {
        let names: Vec<String> = files.iter().map(|file| file.display().to_string()).collect();
        bail!("{target} produced no .dist among:\n{}", names.join("\n"));
    };
    if let Err(error) = fs::metadata(&dist) {
        bail!("{} does not resolve through the out/ symlink farm: {error}", dist.display());
    }
    let sidecars = SIDECARS
        .iter()
        .filter_map(|(name, suffix)| by_suffix(suffix).map(|file| (*name, file)))
        .collect();
    Ok((dist, sidecars))
}

fn sha256_file(file: &Path) -> Result<String> {
    let mut handle = File::open(file).with_context(|| file.display().to_string())?;
    let mut digest = Sha256::new();
    let mut buffer = vec![0u8; 1 << 16];
    loop {
        let count = handle.read(&mut buffer).with_context(|| file.display().to_string())?;
        if count == 0 {
            break;
        }
        digest.update(&buffer[..count]);
    }
    let mut hex = String::with_capacity(64);
    for byte in digest.finalize() {
        let _ = write!(hex, "{byte:02x}");
    }
    Ok(hex)
}

/// Compares two snapshots. Returns the exit code 1 on any difference.
///
/// A differing file is not always a regression. The fragment merge correctly changed one: the application-info jar,
/// whose `ApplicationInfo.xml` had shipped unpatched. But a difference always needs an explanation in
/// `build/dist-measurements.md`.
pub(crate) fn snapshot_diff(before_file: &Path, after_file: &Path) -> Result<u8> {
    let before = read_snapshot(before_file)?;
    let after = read_snapshot(after_file)?;

    if before.entries.is_empty() || after.entries.is_empty() {
        bail!("both snapshots need an inventory; retake them to compare types, links and bytes");
    }
    // A snapshot of a tree without the Mach-O list has no `mac_binaries`, so the diff shows that sidecar as a change.
    for name in [SIDECARS[0].0, SIDECARS[1].0] {
        if !before.sidecars.contains_key(name) || !after.sidecars.contains_key(name) {
            bail!("both snapshots must record {name}");
        }
    }
    let difference = diff_entries(&before.entries, &after.entries);
    println!("{} -> {} entries", before.entries.len(), after.entries.len());
    for (label, names) in [
        ("added", &difference.added),
        ("removed", &difference.removed),
        ("differing", &difference.changed),
    ] {
        println!("{label}: {}", names.len());
        for name in names.iter().take(40) {
            println!("  {name}");
        }
        if names.len() > 40 {
            println!("  ... and {} more", names.len() - 40);
        }
    }

    let mut sidecars_changed = false;
    let keys: BTreeSet<&String> = before.sidecars.keys().chain(after.sidecars.keys()).collect();
    for key in keys {
        let before_value = before.sidecars.get(key);
        let after_value = after.sidecars.get(key);
        if before_value == after_value {
            println!("{key}: unchanged");
        } else {
            sidecars_changed = true;
            println!(
                "{key}: {} -> {}",
                before_value.map_or("", String::as_str),
                after_value.map_or("", String::as_str)
            );
        }
    }

    if difference.is_empty() && !sidecars_changed {
        return Ok(0);
    }
    Ok(1)
}

/// The entry paths that one snapshot has and the other does not, and the paths whose entries differ. Each list is
/// sorted.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct EntryDifference {
    pub(crate) added: Vec<String>,
    pub(crate) removed: Vec<String>,
    pub(crate) changed: Vec<String>,
}

impl EntryDifference {
    const fn is_empty(&self) -> bool {
        self.added.is_empty() && self.removed.is_empty() && self.changed.is_empty()
    }
}

pub(crate) fn diff_entries(before: &BTreeMap<String, SnapshotEntry>, after: &BTreeMap<String, SnapshotEntry>) -> EntryDifference {
    let mut difference = EntryDifference::default();
    for (name, entry) in before {
        match after.get(name) {
            None => difference.removed.push(name.clone()),
            Some(other) if other != entry => difference.changed.push(name.clone()),
            Some(_) => {}
        }
    }
    difference.added = after.keys().filter(|name| !before.contains_key(*name)).cloned().collect();
    difference
}

/// Reads a snapshot. A file of another version fails.
pub(crate) fn read_snapshot(file: &Path) -> Result<Snapshot> {
    let source = fs::read(file).with_context(|| file.display().to_string())?;
    let snapshot: Snapshot = serde_json::from_slice(&source).with_context(|| file.display().to_string())?;
    if snapshot.version != SNAPSHOT_VERSION {
        bail!(
            "{} is a snapshot of version {}, and the tool reads version {SNAPSHOT_VERSION}",
            file.display(),
            snapshot.version
        );
    }
    Ok(snapshot)
}

#[cfg(test)]
mod tests;
