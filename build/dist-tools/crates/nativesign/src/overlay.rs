// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The overlay of a library jar: the signed native entries of the jar, which `PackContentModuleJar` writes in place of
//! the entries of the jar, see `jarpack::LibraryOverlay`. The overlay of the signing candidates of a pool holds each
//! signed candidate, which `dist plugin-repository` writes in place of its pool file or jar entry.

use std::borrow::Cow;
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use anyhow::{Context as _, bail};
use jarpack::{Jar, NativeFile, Writer};

use crate::PlannedFile;
use crate::signing::{self, SignPolicy, Signing};

/// The mode of an overlay entry. A jar entry has no mode, so the value only fills [`NativeFile::mode`].
const ENTRY_MODE: u32 = 0o644;

/// The archive whose entries an overlay signs.
#[derive(Debug)]
pub enum Input {
    /// A library jar: the selection is the one of a native tree, each native entry of [`jarpack::native_entries`].
    Library(PathBuf),
    /// The signing candidates of a pool, see [`crate::pool::select`]: each entry.
    Candidates(PathBuf),
}

impl Input {
    pub fn path(&self) -> &Path {
        match self {
            Self::Library(path) | Self::Candidates(path) => path,
        }
    }
}

/// Signs the selected entries of the archive `input` that carry no signature, and writes them into the overlay `overlay`.
///
/// Of the selection, the client signs a macOS file by its content and a Windows file by its name, see [`signing::sign`].
/// A file of a library with a signature of any signer stays out of the overlay, and so does a Linux file. The selection of
/// the candidates already left out each file that keeps its signature, so the client signs every candidate. The overlay holds the
/// signed entries in name order, under their names in the archive. An archive without an entry to sign gives an empty
/// overlay. The list of the signed files names each entry.
pub fn write(input: &Input, overlay: &Path, signing: &Signing) -> anyhow::Result<()> {
    let policy = SignPolicy {
        resign: matches!(input, Input::Candidates(_)),
        ..SignPolicy::default()
    };
    write_overlay_with_policy(input, overlay, signing, policy, true).map(|_| ())
}

/// Signs the selected entries of `input`, writes them into `overlay`, and returns the sorted names of signed entries.
/// Writes `signing.signed_files` when `write_signed_files` is true.
pub fn write_overlay(input: &Input, overlay: &Path, signing: &Signing, write_signed_files: bool) -> anyhow::Result<Vec<String>> {
    write_overlay_with_policy(input, overlay, signing, SignPolicy::default(), write_signed_files)
}

/// Signs the selected entries of `input` according to `policy`, writes them into `overlay`, and returns the sorted names
/// of signed entries. Refuses an `overlay` that resolves to the same file as `input`.
pub fn write_overlay_with_policy(
    input: &Input,
    overlay: &Path,
    signing: &Signing,
    policy: SignPolicy,
    write_signed_files: bool,
) -> anyhow::Result<Vec<String>> {
    ensure_distinct_paths(input.path(), overlay, "overlay")?;
    let signed_bytes = sign_entries(input, signing, policy)?;
    if let Some(parent) = overlay.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| parent.display().to_string())?;
    }
    let temp = temp_sibling(overlay);
    let at_temp = || temp.display().to_string();
    let write_result = (|| -> anyhow::Result<()> {
        let mut writer = Writer::new(File::create(&temp).with_context(at_temp)?);
        for (name, data) in &signed_bytes {
            writer.add(name, data, crc32fast::hash(data), false).with_context(at_temp)?;
        }
        writer.close().with_context(at_temp)?;
        replace_file(&temp, overlay)?;
        Ok(())
    })();
    if write_result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    write_result?;
    let signed: Vec<String> = signed_bytes.into_keys().collect();
    if write_signed_files {
        write_signed_files_list(&signing.signed_files, signed.iter().map(String::as_str))?;
    }
    Ok(signed)
}

/// Signs the unsigned native entries of `library` according to `policy` and returns a map of entry name to signed bytes.
/// Closes the input jar before returning, so callers can safely replace `library`.
pub fn sign_library_entries(
    library: &Path,
    signing: &Signing,
    policy: SignPolicy,
    write_signed_files: bool,
) -> anyhow::Result<BTreeMap<String, Vec<u8>>> {
    let signed_map = sign_entries(&Input::Library(library.to_path_buf()), signing, policy)?;
    if write_signed_files {
        write_signed_files_list(&signing.signed_files, signed_map.keys().map(String::as_str))?;
    }
    Ok(signed_map)
}

fn sign_entries(input: &Input, signing: &Signing, policy: SignPolicy) -> anyhow::Result<BTreeMap<String, Vec<u8>>> {
    let library = input.path();
    let jar = Jar::open(library)?;
    let entries: Vec<_> = match input {
        Input::Library(_) => jarpack::native_entries(&jar),
        Input::Candidates(_) => jar.entries().collect(),
    };
    let mut planned = Vec::with_capacity(entries.len());
    for entry in entries {
        let data = jar.data(&entry).with_context(|| library.display().to_string())?;
        planned.push(PlannedFile {
            file: NativeFile {
                entry_name: entry.name.to_owned(),
                relative_path: entry.name.to_owned(),
                mode: ENTRY_MODE,
            },
            data,
        });
    }
    let signed = signing::sign_with_policy(&mut planned, signing, policy).with_context(|| library.display().to_string())?;
    let mut signed_bytes = BTreeMap::new();
    for name in signed {
        let data: &Cow<'_, [u8]> = &planned
            .iter()
            .find(|file| file.file.relative_path == name)
            .context("the signing step names a file outside the plan")?
            .data;
        signed_bytes.insert(name, data.as_ref().to_vec());
    }
    Ok(signed_bytes)
}

fn write_signed_files_list<'a>(path: &Path, names: impl IntoIterator<Item = &'a str>) -> anyhow::Result<()> {
    let list: String = names.into_iter().map(|name| format!("{name}\n")).collect();
    fs::write(path, list).with_context(|| path.display().to_string())
}

/// Refuses an output path that resolves to the same file as `input`.
pub fn ensure_distinct_paths(input: &Path, output: &Path, label: &str) -> anyhow::Result<()> {
    let Ok(input_canon) = fscopy::resolve_links(input) else {
        return Ok(());
    };
    let output_canon = if let Ok(canon) = fscopy::resolve_links(output) {
        Some(canon)
    } else if let (Some(parent), Some(name)) = (output.parent(), output.file_name()) {
        let parent = if parent.as_os_str().is_empty() { Path::new(".") } else { parent };
        fscopy::resolve_links(parent).ok().map(|dir| dir.join(name))
    } else {
        None
    };
    if output_canon.as_deref() == Some(input_canon.as_path()) {
        bail!(
            "{label} path {} must not be the same file as input {}",
            output.display(),
            input.display()
        );
    }
    Ok(())
}

/// Returns a unique temporary file path in the same directory as `target`.
pub fn temp_sibling(target: &Path) -> PathBuf {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
    let name = target
        .file_name()
        .map_or_else(|| "out".to_owned(), |value| value.to_string_lossy().into_owned());
    let temp_name = format!(".{name}.{}.{seq}.tmp", std::process::id());
    match target.parent() {
        Some(parent) if !parent.as_os_str().is_empty() => parent.join(temp_name),
        _ => PathBuf::from(temp_name),
    }
}

/// Replaces `target` with `temp`, handling existing destinations on Windows.
pub fn replace_file(temp: &Path, target: &Path) -> anyhow::Result<()> {
    #[cfg(windows)]
    if target.exists() {
        fs::remove_file(target).with_context(|| format!("cannot replace {}", target.display()))?;
    }
    fs::rename(temp, target).with_context(|| format!("cannot move {} to {}", temp.display(), target.display()))
}
