// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The overlay of a library jar: the signed native entries of the jar, which `PackContentModuleJar` writes in place of
//! the entries of the jar, see `jarpack::LibraryOverlay`.

use std::borrow::Cow;
use std::fs::{self, File};
use std::path::Path;

use anyhow::Context as _;
use jarpack::{Jar, NativeFile, Writer};

use crate::PlannedFile;
use crate::signing::{self, Signing};

/// The mode of an overlay entry. A jar entry has no mode, so the value only fills [`NativeFile::mode`].
const ENTRY_MODE: u32 = 0o644;

/// Signs the native entries of the jar `library` that carry no signature, and writes them into the overlay `overlay`.
///
/// The selection is the one of a native tree: each native entry of [`jarpack::native_entries`], a macOS file by its
/// content and a Windows file by its name, see [`signing::sign`]. A file with a signature of any signer stays out of the
/// overlay, and so does a Linux file. The overlay holds the signed entries in name order, under their names in the jar.
/// A jar without an entry to sign gives an empty overlay. The list of the signed files names each entry.
pub(crate) fn write(library: &Path, overlay: &Path, signing: &Signing) -> anyhow::Result<()> {
    let jar = Jar::open(library)?;
    let mut planned = Vec::new();
    for entry in jarpack::native_entries(&jar) {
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
    let mut signed = signing::sign(&mut planned, signing).with_context(|| library.display().to_string())?;
    signed.sort_unstable();
    let at_overlay = || overlay.display().to_string();
    let mut writer = Writer::new(File::create(overlay).with_context(at_overlay)?);
    for name in &signed {
        let data: &Cow<'_, [u8]> = &planned
            .iter()
            .find(|file| &file.file.relative_path == name)
            .context("the signing step names a file outside the plan")?
            .data;
        writer.add(name, data, crc32fast::hash(data), false).with_context(at_overlay)?;
    }
    writer.close().with_context(at_overlay)?;
    let list: String = signed.iter().map(|name| format!("{name}\n")).collect();
    fs::write(&signing.signed_files, list).with_context(|| signing.signed_files.display().to_string())
}
