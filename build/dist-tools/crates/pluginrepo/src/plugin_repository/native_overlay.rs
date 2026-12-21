// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signed native files of a pool: the native files tool selects the signing candidates of the pool, a signing action
//! signs them, and the zip of the pool takes each signed candidate in place of its pool file or jar entry.
//!
//! The overlay list of `--native-overlays` has one `<pool label>\t<candidate index>\t<signed overlay>` line for each
//! pool, with both paths relative to the root of the pools. The candidate index has one `<pool path>\t<candidate>` line
//! for each candidate. A pool path is a destination of the pool, or `<destination of a jar>!/<entry>`. The signed
//! overlay is a zip that holds each signed candidate under its name.

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use nativeoverlay::OverlayEntries;

use super::ZipItem;
use crate::join_slash;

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
/// pool. A signed loose file keeps the mode of the pool. A jar with a signed entry is written again via
/// [`nativeoverlay::rewrite_jar`].
///
/// Each candidate of the index must be in the signed overlay, and each pool path of the index must name a file of the
/// pool or an entry of a jar of the pool, so a stale overlay fails.
pub(crate) fn apply(entries: &mut BTreeMap<String, ZipItem>, overlay: &NativeOverlay) -> Result<()> {
    let parsed = OverlayEntries::read(&overlay.index, &overlay.overlay)?;
    for (path, data) in &parsed.loose {
        let Some(ZipItem::File { mode, .. } | ZipItem::Bytes { mode, .. }) = entries.get(path.as_str()) else {
            bail!(
                "the candidate index {} names {path}, and the pool places no such file",
                overlay.index.display()
            );
        };
        let mode = *mode;
        entries.insert(path.clone(), ZipItem::Bytes { data: data.to_vec(), mode });
    }
    for (jar, replacements) in &parsed.by_jar {
        let (bytes, mode) = match entries.get(jar.as_str()) {
            Some(ZipItem::File { source, mode }) => (fs::read(source).with_context(|| source.display().to_string())?, *mode),
            // The repository wrote this jar already, such as the stamped main jar.
            Some(ZipItem::Bytes { data, mode }) => (data.clone(), *mode),
            _ => bail!(
                "the candidate index {} names a jar {jar}, and the pool places no such file",
                overlay.index.display()
            ),
        };
        let data =
            nativeoverlay::rewrite_jar(jar, bytes, replacements).with_context(|| format!("cannot write the signed entries into {jar}"))?;
        entries.insert(jar.clone(), ZipItem::Bytes { data, mode });
    }
    Ok(())
}

#[cfg(test)]
mod tests;
