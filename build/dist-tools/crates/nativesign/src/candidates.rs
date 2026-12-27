// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Shared unsigned native candidate selection and content-addressed bucket writing for pool and home signing.

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::Path;

use anyhow::Context as _;
use jarpack::Writer;
use nativeoverlay::{JAR_ENTRY_SEPARATOR, is_signable_archive};
use nativesig::{Kind, State};
use sha2::{Digest as _, Sha256};

use crate::signing::KindFilter;

/// A content-addressed bucket of unsigned native candidates and its `<path>\t<candidate>` TSV index.
#[derive(Default)]
pub(crate) struct CandidateBucket {
    by_name: BTreeMap<String, Vec<u8>>,
    lines: String,
}

impl CandidateBucket {
    pub(crate) fn add(&mut self, path: &str, data: Vec<u8>) {
        let name = path.rsplit('/').next().unwrap_or(path);
        let candidate = format!("{}/{name}", hex(&Sha256::digest(&data)));
        let _ = writeln!(self.lines, "{path}\t{candidate}");
        self.by_name.entry(candidate).or_insert(data);
    }

    pub(crate) fn write(&self, candidates: &Path, index: &Path) -> anyhow::Result<()> {
        let at_candidates = || candidates.display().to_string();
        let mut writer = Writer::new(File::create(candidates).with_context(at_candidates)?);
        for (name, data) in &self.by_name {
            writer.add(name, data, crc32fast::hash(data), false).with_context(at_candidates)?;
        }
        writer.close().with_context(at_candidates)?;
        fs::write(index, &self.lines).with_context(|| index.display().to_string())
    }
}

/// How loose files are classified for signing. Jar entries always use [`nativesig::kind`].
///
/// In both modes, only a Mach-O binary of a framework is a candidate, see [`nativesig::is_in_framework`].
#[derive(Clone, Copy)]
pub(crate) enum LooseKindMode {
    /// Pool rules: Mach-O and `.exe`/`.dll` only ([`nativesig::kind`]).
    Pool,
    /// Installer home rules: pool rules plus `bin/**/*.ps1` ([`nativesig::home_kind`]).
    Home,
}

/// Returns the unsigned native files of `file` at `destination`: either the loose file itself, or the unsigned entries
/// of a jar ([`is_signable_archive`]) in archive order as `<destination>!/<entry>`.
pub(crate) fn unsigned_files(destination: &str, file: &Path, mode: LooseKindMode) -> anyhow::Result<Vec<(String, Vec<u8>)>> {
    let name = destination.rsplit('/').next().unwrap_or(destination);
    if name.ends_with(".class") {
        return Ok(Vec::new());
    }
    if is_signable_archive(name) {
        return unsigned_jar_entries(destination, file);
    }
    let at_file = || file.display().to_string();
    let mut head = Vec::with_capacity(nativesig::HEAD_LENGTH);
    File::open(file)
        .with_context(at_file)?
        .take(nativesig::HEAD_LENGTH as u64)
        .read_to_end(&mut head)
        .with_context(at_file)?;
    // Without a name, only the content decides the kind, so a Windows file of a framework has none.
    let pool_name = if nativesig::is_in_framework(destination) { "" } else { name };
    let may_have_kind = match mode {
        LooseKindMode::Pool => nativesig::may_have_kind(pool_name, &head),
        LooseKindMode::Home => nativesig::may_have_home_kind(destination, &head),
    };
    if !may_have_kind {
        return Ok(Vec::new());
    }
    let data = fs::read(file).with_context(at_file)?;
    let kind = match mode {
        LooseKindMode::Pool => nativesig::kind(pool_name, &data),
        LooseKindMode::Home => nativesig::home_kind(destination, &data),
    }
    .with_context(|| destination.to_owned())?;
    let Some(kind) = kind else {
        return Ok(Vec::new());
    };
    if nativesig::state(kind, &data).with_context(|| destination.to_owned())? != State::Unsigned {
        return Ok(Vec::new());
    }
    Ok(vec![(destination.to_owned(), data)])
}

/// Returns `file` when it is a macOS library with a signature. The caller signs it again, although it has a signature of
/// another signer. A library without a signature is a file of [`unsigned_files`] already.
pub(crate) fn signed_mac_library(file: &Path) -> anyhow::Result<Option<Vec<u8>>> {
    let is_library = file
        .extension()
        .is_some_and(|extension| ["dylib", "jnilib", "so"].iter().any(|library| extension == *library));
    if !is_library {
        return Ok(None);
    }
    let at_file = || file.display().to_string();
    let data = fs::read(file).with_context(at_file)?;
    // Without a name, only the content decides the kind.
    let kind = nativesig::kind("", &data).with_context(at_file)?;
    if kind != Some(Kind::Mac) || nativesig::state(Kind::Mac, &data).with_context(at_file)? == State::Unsigned {
        return Ok(None);
    }
    Ok(Some(data))
}

fn unsigned_jar_entries(destination: &str, file: &Path) -> anyhow::Result<Vec<(String, Vec<u8>)>> {
    let mut unsigned = Vec::new();
    nativeoverlay::visit_jar_entries(file, nativesig::HEAD_LENGTH, |entry| {
        let name = entry.file_name();
        if !nativesig::may_have_kind(name, entry.head()) {
            return Ok(());
        }
        let path = format!("{destination}{JAR_ENTRY_SEPARATOR}{}", entry.path());
        let name = name.to_owned();
        let data = entry.read_all().with_context(|| path.clone())?;
        if is_unsigned(&name, &data).with_context(|| path.clone())? {
            unsigned.push((path, data));
        }
        Ok(())
    })
    .with_context(|| destination.to_owned())?;
    Ok(unsigned)
}

fn is_unsigned(name: &str, data: &[u8]) -> anyhow::Result<bool> {
    Ok(match nativesig::kind(name, data)? {
        Some(kind) => nativesig::state(kind, data)? == State::Unsigned,
        None => false,
    })
}

/// One native entry selected from a `.jar`, `.egg` or `.zip` archive during home signing.
pub(crate) struct ScannedArchiveEntry {
    pub(crate) path: String,
    pub(crate) kind: Kind,
    pub(crate) data: Vec<u8>,
}

/// Inspects a loose file at `relative` for in-place home signing under `kinds`.
///
/// When `force` is true, already-signed files, `.ps1` scripts outside `bin/` and the Windows files of a framework are
/// still selected. Without it, only a Mach-O binary of a framework is selected, see [`nativesig::is_in_framework`].
pub(crate) fn scan_loose_file(relative: &str, file: &Path, kinds: KindFilter, force: bool) -> anyhow::Result<Option<(Kind, Vec<u8>)>> {
    let name = relative.rsplit('/').next().unwrap_or(relative);
    if name.ends_with(".class") {
        return Ok(None);
    }
    let at_file = || file.display().to_string();
    let kind = match kinds {
        KindFilter::Mac => {
            let mut head = Vec::with_capacity(nativesig::HEAD_LENGTH);
            File::open(file)
                .with_context(at_file)?
                .take(nativesig::HEAD_LENGTH as u64)
                .read_to_end(&mut head)
                .with_context(at_file)?;
            if !nativesig::may_have_kind("", &head) {
                return Ok(None);
            }
            let data = fs::read(file).with_context(at_file)?;
            let Some(kind) = nativesig::kind(name, &data).with_context(|| relative.to_owned())? else {
                return Ok(None);
            };
            if kind != Kind::Mac {
                return Ok(None);
            }
            if !force && nativesig::state(kind, &data).with_context(|| relative.to_owned())? != State::Unsigned {
                return Ok(None);
            }
            return Ok(Some((kind, data)));
        }
        KindFilter::Windows => {
            if !force && nativesig::is_in_framework(relative) {
                return Ok(None);
            }
            if name.ends_with(".exe") || name.ends_with(".dll") {
                Kind::Windows
            } else if name.ends_with(".ps1") && (force || relative.starts_with("bin/")) {
                Kind::PowerShell
            } else {
                return Ok(None);
            }
        }
        KindFilter::All => {
            let mut head = Vec::with_capacity(nativesig::HEAD_LENGTH);
            File::open(file)
                .with_context(at_file)?
                .take(nativesig::HEAD_LENGTH as u64)
                .read_to_end(&mut head)
                .with_context(at_file)?;
            let may_have_kind = if force {
                name.ends_with(".ps1") || nativesig::may_have_kind(name, &head)
            } else {
                nativesig::may_have_home_kind(relative, &head)
            };
            if !may_have_kind {
                return Ok(None);
            }
            let data = fs::read(file).with_context(at_file)?;
            let kind = if force {
                nativesig::candidate_kind(name, &data)
            } else {
                nativesig::home_kind(relative, &data)
            }
            .with_context(|| relative.to_owned())?;
            let Some(kind) = kind else {
                return Ok(None);
            };
            if !force && nativesig::state(kind, &data).with_context(|| relative.to_owned())? != State::Unsigned {
                return Ok(None);
            }
            return Ok(Some((kind, data)));
        }
    };
    let data = fs::read(file).with_context(at_file)?;
    if !force && nativesig::state(kind, &data).with_context(|| relative.to_owned())? != State::Unsigned {
        return Ok(None);
    }
    Ok(Some((kind, data)))
}

/// Inspects a `.jar`, `.egg` or `.zip` archive at `destination` for entries matching `kinds`.
///
/// When `force` is true, already-signed matching entries are also selected.
pub(crate) fn scan_archive_entries(
    destination: &str,
    file: &Path,
    kinds: KindFilter,
    force: bool,
) -> anyhow::Result<Vec<ScannedArchiveEntry>> {
    let mut selected = Vec::new();
    nativeoverlay::visit_jar_entries(file, nativesig::HEAD_LENGTH, |entry| {
        let name = entry.file_name();
        let may_match = match kinds {
            KindFilter::Mac => nativesig::may_have_kind("", entry.head()),
            KindFilter::Windows => name.ends_with(".exe") || name.ends_with(".dll"),
            KindFilter::All => nativesig::may_have_kind(name, entry.head()),
        };
        if !may_match {
            return Ok(());
        }
        let entry_path = entry.path().to_owned();
        let display = format!("{destination}{JAR_ENTRY_SEPARATOR}{entry_path}");
        let name = name.to_owned();
        let data = entry.read_all().with_context(|| display.clone())?;
        let Some(kind) = nativesig::kind(&name, &data).with_context(|| display.clone())? else {
            return Ok(());
        };
        if !kinds.matches(kind) {
            return Ok(());
        }
        if force || nativesig::state(kind, &data).with_context(|| display.clone())? == State::Unsigned {
            selected.push(ScannedArchiveEntry {
                path: entry_path,
                kind,
                data,
            });
        }
        Ok(())
    })
    .with_context(|| destination.to_owned())?;
    Ok(selected)
}

pub(crate) fn hex(bytes: &[u8]) -> String {
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    })
}

#[cfg(test)]
mod tests;
