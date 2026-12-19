// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signed native files of a pool: the native files tool selects the signing candidates of the pool, a signing action
//! signs them, and the zip of the pool takes each signed candidate in place of its pool file or jar entry.
//!
//! The overlay list of `--native-overlays` has one `<pool label>\t<candidate index>\t<signed overlay>` line for each
//! pool, with both paths relative to the root of the pools. The candidate index has one `<pool path>\t<candidate>` line
//! for each candidate. A pool path is a destination of the pool, or `<destination of a jar>!/<entry>`. The signed
//! overlay is a zip that holds each signed candidate under its name.

use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::io::{Cursor, Write as _};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use anyhow::{Context as _, Result, bail};
use distpath::INDEX_FILE_NAME;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

use super::ZipItem;
use crate::join_slash;

/// The separator of a jar and its entry in a pool path.
const JAR_ENTRY_SEPARATOR: &str = "!/";

/// The candidate index and the signed overlay of one pool.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct NativeOverlay {
    pub index: PathBuf,
    pub overlay: PathBuf,
}

/// Reads the overlay list `list` and returns the overlay of each pool label. The paths resolve against `root`. A label
/// named twice fails.
pub fn read_overlay_list(list: &Path, root: &Path) -> Result<BTreeMap<String, NativeOverlay>> {
    let text = fs::read_to_string(list).with_context(|| format!("cannot read the native overlay list {}", list.display()))?;
    let mut overlays = BTreeMap::new();
    for (number, line) in text.lines().enumerate().filter(|(_, line)| !line.is_empty()) {
        let fields: Vec<&str> = line.split('\t').collect();
        let [label, index, overlay] = fields[..] else {
            bail!(
                "{} line {}: expected <pool label>\\t<candidate index>\\t<signed overlay>, got {line:?}",
                list.display(),
                number + 1
            );
        };
        let value = NativeOverlay {
            index: join_slash(root, index),
            overlay: join_slash(root, overlay),
        };
        if overlays.insert(label.to_owned(), value).is_some() {
            bail!("{} names the pool {label} twice", list.display());
        }
    }
    Ok(overlays)
}

/// Writes the signed candidates of `overlay` in place of their pool files and jar entries in the zip `entries` of a
/// pool. A signed loose file keeps the mode of the pool. A jar with a signed entry is written again, see [`rewrite_jar`].
///
/// Each candidate of the index must be in the signed overlay, and each pool path of the index must name a file of the
/// pool or an entry of a jar of the pool, so a stale overlay fails.
pub(crate) fn apply(entries: &mut BTreeMap<String, ZipItem>, overlay: &NativeOverlay) -> Result<()> {
    let index = &overlay.index;
    let text = fs::read_to_string(index).with_context(|| format!("cannot read the candidate index {}", index.display()))?;
    let signed = signed_candidates(&overlay.overlay)?;
    let mut loose: Vec<(&str, &Arc<[u8]>)> = Vec::new();
    let mut by_jar: BTreeMap<&str, HashMap<&str, &Arc<[u8]>>> = BTreeMap::new();
    for (number, line) in text.lines().enumerate().filter(|(_, line)| !line.is_empty()) {
        let Some((path, candidate)) = line.split_once('\t') else {
            bail!(
                "{} line {}: expected <pool path>\\t<candidate>, got {line:?}",
                index.display(),
                number + 1
            );
        };
        let Some(data) = signed.get(candidate) else {
            bail!(
                "the signed overlay {} holds no candidate {candidate} of {path}",
                overlay.overlay.display()
            );
        };
        match path.split_once(JAR_ENTRY_SEPARATOR) {
            Some((jar, entry)) => {
                by_jar.entry(jar).or_default().insert(entry, data);
            }
            None => loose.push((path, data)),
        }
    }
    for (path, data) in loose {
        let Some(ZipItem::File { mode, .. } | ZipItem::Bytes { mode, .. }) = entries.get(path) else {
            bail!(
                "the candidate index {} names {path}, and the pool places no such file",
                index.display()
            );
        };
        let mode = *mode;
        entries.insert(path.to_owned(), ZipItem::Bytes { data: data.to_vec(), mode });
    }
    for (jar, replacements) in by_jar {
        let (bytes, mode) = match entries.get(jar) {
            Some(ZipItem::File { source, mode }) => (fs::read(source).with_context(|| source.display().to_string())?, *mode),
            // The repository wrote this jar already, such as the stamped main jar.
            Some(ZipItem::Bytes { data, mode }) => (data.clone(), *mode),
            _ => bail!(
                "the candidate index {} names a jar {jar}, and the pool places no such file",
                index.display()
            ),
        };
        let data = rewrite_jar(jar, bytes, &replacements).with_context(|| format!("cannot write the signed entries into {jar}"))?;
        entries.insert(jar.to_owned(), ZipItem::Bytes { data, mode });
    }
    Ok(())
}

/// The entries of the signed overlay `overlay` by name.
fn signed_candidates(overlay: &Path) -> Result<HashMap<String, Arc<[u8]>>> {
    let jar = jarpack::Jar::open(overlay).with_context(|| format!("cannot read the signed overlay {}", overlay.display()))?;
    jar.entries()
        .map(|entry| {
            let data = jar.data(&entry).with_context(|| overlay.display().to_string())?;
            Ok((entry.name.to_owned(), Arc::from(data.as_ref())))
        })
        .collect()
}

/// Returns the bytes of the jar `jar` of the pool, with the bytes `bytes`, with the data of each entry of `replacements` in place of the entry of that
/// name. Each entry of `replacements` must be in the jar.
///
/// A distribution jar, which holds `__index__`, is written again as the packer writes it: STORED entries in the order
/// of the jar and a new package index, because the index holds the offset of each entry. The build scripts write such a
/// jar again in the same way, see `copyZipReplacing`. Each other jar keeps the stored bytes of each other entry, and a
/// replaced entry keeps its place, its compression method, its time and its mode.
fn rewrite_jar(jar: &str, bytes: Vec<u8>, replacements: &HashMap<&str, &Arc<[u8]>>) -> Result<Vec<u8>> {
    let mut archive = ZipArchive::new(Cursor::new(bytes.as_slice()))?;
    let mut absent: Vec<&&str> = replacements.keys().filter(|name| archive.index_for_name(name).is_none()).collect();
    if !absent.is_empty() {
        absent.sort();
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
            replacements.get(name.as_ref()).map(|data| (name.into_owned(), *data))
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

/// The distribution jar `bytes` with the replaced entries, written by [`jarpack::Writer`] with a new package index.
fn rewrite_distribution_jar(jar: &str, bytes: Vec<u8>, replacements: &HashMap<&str, &Arc<[u8]>>) -> Result<Vec<u8>> {
    let source = jarpack::Jar::from_bytes(Path::new(jar), bytes)?;
    let mut writer = jarpack::Writer::new(Cursor::new(Vec::new()));
    for entry in source.entries() {
        match replacements.get(entry.name) {
            Some(data) => {
                let mut crc = flate2::Crc::new();
                crc.update(data);
                writer.add(entry.name, data, crc.sum(), true)
            }
            None => writer.add(entry.name, &source.data(&entry)?, entry.crc, true),
        }?;
    }
    Ok(writer.close()?.0.into_inner())
}

#[cfg(test)]
mod tests;
