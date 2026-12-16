// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The overlay of a library jar: the signed native entries of the jar, which `PackContentModuleJar` writes in place of
//! the entries of the jar, see `jarpack::LibraryOverlay`. The overlay of the signing candidates of a pool holds each
//! signed candidate, which `dist plugin-repository` writes in place of its pool file or jar entry.

use std::borrow::Cow;
use std::fs::{self, File};
use std::path::{Path, PathBuf};

use anyhow::Context as _;
use jarpack::{Jar, NativeFile, Writer};

use crate::PlannedFile;
use crate::signing::{self, Signing};

/// The mode of an overlay entry. A jar entry has no mode, so the value only fills [`NativeFile::mode`].
const ENTRY_MODE: u32 = 0o644;

/// The archive whose entries an overlay signs.
#[derive(Debug)]
pub(crate) enum Input {
    /// A library jar: the selection is the one of a native tree, each native entry of [`jarpack::native_entries`].
    Library(PathBuf),
    /// The signing candidates of a pool, see [`crate::pool::select`]: each entry.
    Candidates(PathBuf),
}

impl Input {
    pub(crate) fn path(&self) -> &Path {
        match self {
            Self::Library(path) | Self::Candidates(path) => path,
        }
    }
}

/// Signs the selected entries of the archive `input` that carry no signature, and writes them into the overlay `overlay`.
///
/// Of the selection, the client signs a macOS file by its content and a Windows file by its name, see [`signing::sign`].
/// A file with a signature of any signer stays out of the overlay, and so does a Linux file. The overlay holds the
/// signed entries in name order, under their names in the archive. An archive without an entry to sign gives an empty
/// overlay. The list of the signed files names each entry.
pub(crate) fn write(input: &Input, overlay: &Path, signing: &Signing) -> anyhow::Result<()> {
    let library = input.path();
    let jar = Jar::open(library)?;
    let entries: Vec<_> = match input {
        Input::Library(_) => jarpack::native_entries(&jar),
        Input::Candidates(_) => jar.entries().collect(),
    };
    let mut planned = Vec::new();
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
