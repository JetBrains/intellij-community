// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Shared unsigned native candidate selection and content-addressed bucket writing for pool and home signing.

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::Path;

use anyhow::Context as _;
use jarpack::Writer;
use nativeoverlay::JAR_ENTRY_SEPARATOR;
use nativesig::State;
use sha2::{Digest as _, Sha256};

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
#[derive(Clone, Copy)]
pub(crate) enum LooseKindMode {
    /// Pool rules: Mach-O and `.exe`/`.dll` only ([`nativesig::kind`]).
    Pool,
    /// Installer home rules: pool rules plus `bin/**/*.ps1` ([`nativesig::home_kind`]).
    Home,
}

/// Returns the unsigned native files of `file` at `destination`: either the loose file itself, or the unsigned entries
/// of a `.jar` in archive order as `<destination>!/<entry>`.
pub(crate) fn unsigned_files(destination: &str, file: &Path, mode: LooseKindMode) -> anyhow::Result<Vec<(String, Vec<u8>)>> {
    let name = destination.rsplit('/').next().unwrap_or(destination);
    if name.ends_with(".class") {
        return Ok(Vec::new());
    }
    if name.ends_with(".jar") {
        return unsigned_jar_entries(destination, file);
    }
    let at_file = || file.display().to_string();
    let mut head = Vec::with_capacity(nativesig::HEAD_LENGTH);
    File::open(file)
        .with_context(at_file)?
        .take(nativesig::HEAD_LENGTH as u64)
        .read_to_end(&mut head)
        .with_context(at_file)?;
    let may_have_kind = match mode {
        LooseKindMode::Pool => nativesig::may_have_kind(name, &head),
        LooseKindMode::Home => nativesig::may_have_home_kind(destination, &head),
    };
    if !may_have_kind {
        return Ok(Vec::new());
    }
    let data = fs::read(file).with_context(at_file)?;
    let kind = match mode {
        LooseKindMode::Pool => nativesig::kind(name, &data),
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

fn hex(bytes: &[u8]) -> String {
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    })
}
