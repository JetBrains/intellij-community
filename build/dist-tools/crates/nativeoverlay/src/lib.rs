// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Shared signed native overlay reading, jar entry visiting, and jar rewriting.
//!
//! A candidate index has one `<path>\t<candidate>` line per signed native file. `<path>` is either a relative slash
//! path of a loose file, or `<jar>!/<entry>` for an entry inside a jar, see [`is_signable_archive`]. The paired signed overlay zip stores each
//! signed candidate under `<candidate>`.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs::{self, File};
use std::io::{BufReader, Cursor, Read, Write as _};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use anyhow::{Context as _, Result, bail};
use distpath::INDEX_FILE_NAME;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

/// The separator between a jar path and its entry path in a candidate index: `<jar>!/<entry>`.
pub const JAR_ENTRY_SEPARATOR: &str = "!/";

/// Whether the file at the slash path `path` is an archive whose native entries get a signature: a `.jar` file, or a
/// Python `.egg` file, which is a zip too.
///
/// The Apple notarization opens both, and it refuses each unsigned Mach-O entry.
pub fn is_signable_archive(path: &str) -> bool {
    path.ends_with(".jar") || path.ends_with(".egg")
}

/// Signed native entries loaded from one or more `(candidate index, signed overlay zip)` pairs, split into loose
/// files and jar entry replacements.
#[derive(Debug, Default)]
pub struct OverlayEntries {
    pub loose: BTreeMap<String, Arc<[u8]>>,
    pub by_jar: BTreeMap<String, BTreeMap<String, Arc<[u8]>>>,
}

impl OverlayEntries {
    /// Reads a single `(candidate index, signed overlay zip)` pair.
    pub fn read(index: &Path, overlay: &Path) -> Result<Self> {
        Self::read_all(&[(index.to_path_buf(), overlay.to_path_buf())])
    }

    /// Reads multiple `(candidate index, signed overlay zip)` pairs into one merged set of replacements.
    ///
    /// Every destination path must be a clean relative slash path and appear at most once across all pairs. Every
    /// candidate named in an index must exist in its paired signed overlay zip.
    pub fn read_all(overlays: &[(PathBuf, PathBuf)]) -> Result<Self> {
        let mut entries = Self::default();
        let mut seen = HashSet::new();
        for (index_path, overlay_path) in overlays {
            let text =
                fs::read_to_string(index_path).with_context(|| format!("cannot read the candidate index {}", index_path.display()))?;
            let signed = read_signed_overlay(overlay_path)?;
            for (number, line) in text.lines().enumerate().filter(|(_, line)| !line.is_empty()) {
                let Some((path, candidate)) = line.split_once('\t') else {
                    bail!(
                        "{} line {}: expected <path>\\t<candidate>, got {line:?}",
                        index_path.display(),
                        number + 1
                    );
                };
                if !seen.insert(path.to_owned()) {
                    bail!("duplicate overlay destination '{path}'");
                }
                let Some(data) = signed.get(candidate) else {
                    bail!(
                        "the signed overlay {} holds no candidate {candidate} of {path}",
                        overlay_path.display()
                    );
                };
                if let Some((jar, entry)) = path.split_once(JAR_ENTRY_SEPARATOR) {
                    distpath::validate_entry_name(jar).with_context(|| format!("{} line {}", index_path.display(), number + 1))?;
                    if entry.is_empty() {
                        bail!("{} line {}: empty jar entry in {path:?}", index_path.display(), number + 1);
                    }
                    if entries.loose.contains_key(jar) {
                        bail!("duplicate overlay destination '{jar}'");
                    }
                    entries
                        .by_jar
                        .entry(jar.to_owned())
                        .or_default()
                        .insert(entry.to_owned(), Arc::clone(data));
                } else {
                    distpath::validate_entry_name(path).with_context(|| format!("{} line {}", index_path.display(), number + 1))?;
                    if entries.by_jar.contains_key(path) {
                        bail!("duplicate overlay destination '{path}'");
                    }
                    entries.loose.insert(path.to_owned(), Arc::clone(data));
                }
            }
        }
        Ok(entries)
    }

    /// Returns `true` when there are no loose files and no jar entry replacements.
    pub fn is_empty(&self) -> bool {
        self.loose.is_empty() && self.by_jar.is_empty()
    }
}

/// One non-directory, non-`.class` entry of a jar visited by [`visit_jar_entries`].
pub struct JarEntry<'a> {
    path: String,
    head: Vec<u8>,
    reader: &'a mut dyn Read,
}

impl JarEntry<'_> {
    /// The entry's slash path inside the jar.
    pub fn path(&self) -> &str {
        &self.path
    }

    /// The file name (last slash-separated segment) of the entry.
    pub fn file_name(&self) -> &str {
        self.path.rsplit('/').next().unwrap_or(&self.path)
    }

    /// Up to `head_len` leading bytes of the entry.
    pub fn head(&self) -> &[u8] {
        &self.head
    }

    /// Reads the remaining bytes of the entry and returns the complete entry content.
    pub fn read_all(mut self) -> Result<Vec<u8>> {
        self.reader.read_to_end(&mut self.head)?;
        Ok(self.head)
    }
}

/// Visits every non-directory, non-`.class` entry of `jar` in archive order, reading at most `head_len` bytes before
/// invoking `visit`.
///
/// Uses `ZipArchive<BufReader<File>>` so both standard and ZIP64 jars (including large compiler jars) are supported.
/// Does not open nested jars.
pub fn visit_jar_entries(jar: &Path, head_len: usize, mut visit: impl FnMut(JarEntry<'_>) -> Result<()>) -> Result<()> {
    let file = File::open(jar).with_context(|| format!("cannot open {}", jar.display()))?;
    let mut archive = ZipArchive::new(BufReader::new(file)).with_context(|| format!("cannot read {}", jar.display()))?;
    for index in 0..archive.len() {
        let mut entry = archive
            .by_index(index)
            .with_context(|| format!("cannot read the entry {index} of {}", jar.display()))?;
        if entry.is_dir() {
            continue;
        }
        let path = entry
            .name()
            .with_context(|| format!("cannot read the entry {index} name of {}", jar.display()))?
            .into_owned();
        if path.ends_with(".class") {
            continue;
        }
        let mut head = Vec::with_capacity(head_len);
        (&mut entry)
            .take(head_len as u64)
            .read_to_end(&mut head)
            .with_context(|| format!("cannot read {}{JAR_ENTRY_SEPARATOR}{path}", jar.display()))?;
        visit(JarEntry {
            path,
            head,
            reader: &mut entry,
        })?;
    }
    Ok(())
}

/// Returns the bytes of the jar `jar` (whose original bytes are `bytes`) with each entry of `replacements` replaced by
/// its new bytes. Every entry of `replacements` must exist in the jar.
///
/// A distribution jar (which holds `__index__`) is rewritten through [`jarpack::Writer`] so it keeps STORED entries in
/// archive order and receives a fresh package index. Every other jar (including compressed and ZIP64 jars) preserves
/// unchanged entries verbatim via `raw_copy_file`, while each replaced entry keeps its position, compression method,
/// timestamp, and Unix mode.
pub fn rewrite_jar<V: AsRef<[u8]>>(jar: &str, bytes: Vec<u8>, replacements: &BTreeMap<String, V>) -> Result<Vec<u8>> {
    let mut archive = ZipArchive::new(Cursor::new(bytes.as_slice()))?;
    let absent: Vec<&str> = replacements
        .keys()
        .filter(|name| archive.index_for_name(name).is_none())
        .map(String::as_str)
        .collect();
    if !absent.is_empty() {
        bail!("{jar} holds no entry {absent:?}");
    }
    if archive.index_for_name(INDEX_FILE_NAME).is_some() {
        drop(archive);
        return rewrite_distribution_jar(jar, bytes, replacements);
    }
    let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
    for position in 0..archive.len() {
        let entry = archive.by_index_raw(position)?;
        let replacement = {
            let name = entry.name()?;
            replacements.get(name.as_ref()).map(|data| (name.into_owned(), data.as_ref()))
        };
        let Some((name, data)) = replacement else {
            writer.raw_copy_file(entry)?;
            continue;
        };
        let mut options = SimpleFileOptions::default()
            .compression_method(entry.compression())
            .last_modified_time(entry.last_modified().unwrap_or_default());
        if let Some(mode) = entry.unix_mode() {
            options = options.unix_permissions(mode);
        }
        drop(entry);
        writer.start_file(name.as_str(), options)?;
        writer.write_all(data)?;
    }
    Ok(writer.finish()?.into_inner())
}

/// Rewrites a distribution jar (`__index__`) through [`jarpack::Writer`] with a new package index.
fn rewrite_distribution_jar<V: AsRef<[u8]>>(jar: &str, bytes: Vec<u8>, replacements: &BTreeMap<String, V>) -> Result<Vec<u8>> {
    let source = jarpack::Jar::from_bytes(Path::new(jar), bytes)?;
    let mut writer = jarpack::Writer::new(Cursor::new(Vec::new()));
    for entry in source.entries() {
        match replacements.get(entry.name) {
            Some(data) => {
                let data = data.as_ref();
                let mut crc = flate2::Crc::new();
                crc.update(data);
                writer.add(entry.name, data, crc.sum(), true)
            }
            None => writer.add(entry.name, &source.data(&entry)?, entry.crc, true),
        }?;
    }
    Ok(writer.close()?.0.into_inner())
}

fn read_signed_overlay(overlay: &Path) -> Result<HashMap<String, Arc<[u8]>>> {
    let jar = jarpack::Jar::open(overlay).with_context(|| format!("cannot read the signed overlay {}", overlay.display()))?;
    jar.entries()
        .map(|entry| {
            let data = jar.data(&entry).with_context(|| overlay.display().to_string())?;
            Ok((entry.name.to_owned(), Arc::from(data.as_ref())))
        })
        .collect()
}

#[cfg(test)]
mod tests;
