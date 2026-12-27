// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of unsigned macOS binaries in the archives that the installer build does not sign.
//!
//! The installer build signs the entries of the archives that [`is_signable_archive`] accepts, and no other archive. The
//! Apple notarization opens each archive, also a nested one, and refuses each unsigned Mach-O binary in it. The build of
//! such an archive must sign the binaries, so this check applies also when the installer build signs nothing.

use std::fmt;
use std::fs::File;
use std::io::{BufReader, Cursor, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result};
use nativeoverlay::{JAR_ENTRY_SEPARATOR, is_signable_archive};
use nativesig::State;
use rayon::prelude::*;
use tararchive::visit_tar_gz_files;
use zip::ZipArchive;

use crate::{native_signatures, resolved_layout};

/// The length of the head that decides the format of a file. Each magic number fits into it.
const HEAD_LENGTH: usize = 4;
const ZIP_MAGIC: &[u8] = b"PK\x03\x04";
const GZIP_MAGIC: &[u8] = &[0x1f, 0x8b];

/// The unsigned macOS binaries of a check, sorted. The error of [`check`] is this type when the check found a problem.
#[derive(Debug)]
pub(crate) struct Problems {
    root: PathBuf,
    entries: Vec<String>,
}

impl Problems {
    pub(crate) fn entries(&self) -> &[String] {
        &self.entries
    }
}

impl fmt::Display for Problems {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            formatter,
            "{} has {} unsigned macOS file(s) in archives that the installer build does not sign. \
             Sign them in the build that makes the archive:\n{}",
            self.root.display(),
            self.entries.len(),
            self.entries.join("\n")
        )
    }
}

impl std::error::Error for Problems {}

/// Refuses `home` when an archive below it has a macOS binary without a signature, as [`nativesig::state`] decides it.
///
/// The content decides the format of an archive: a zip, or a gzip file with a tar inside. The check opens nested
/// archives. It leaves out the direct entries of an archive that [`is_signable_archive`] accepts, because
/// [`native_signatures::check`] owns them.
///
/// The error names each binary as `<archive>!/<nested archive>!/<entry>`, sorted. A binary that the signature reader
/// refuses is named with the reason. A file that only looks like an archive passes. An archive that opens but has an
/// unreadable entry fails the check.
pub(crate) fn check(home: &Path) -> Result<()> {
    check_files(home, &native_signatures::home_files(home)?)
}

/// Checks the archives named in `layout_file`, see [`check`].
pub(crate) fn check_layout(layout_file: &Path) -> Result<()> {
    check_files(layout_file, &resolved_layout::read(layout_file)?.into_content_files())
}

fn check_files(root: &Path, files: &[(String, PathBuf)]) -> Result<()> {
    let mut entries = files
        .par_iter()
        .map(|(relative, file)| {
            let mut problems = Vec::new();
            visit_file(relative, file, &mut problems)?;
            Ok(problems)
        })
        .collect::<Result<Vec<_>>>()?
        .concat();
    if entries.is_empty() {
        return Ok(());
    }
    entries.sort();
    Err(Problems {
        root: root.to_path_buf(),
        entries,
    }
    .into())
}

fn visit_file(relative: &str, file: &Path, problems: &mut Vec<String>) -> Result<()> {
    let mut input = File::open(file).with_context(|| format!("cannot open {}", file.display()))?;
    let head = read_head(&mut input).with_context(|| format!("cannot read {relative}"))?;
    if !head.starts_with(ZIP_MAGIC) && !head.starts_with(GZIP_MAGIC) {
        return Ok(());
    }
    input.seek(SeekFrom::Start(0)).with_context(|| format!("cannot read {relative}"))?;
    let mut input = BufReader::new(input);
    if head.starts_with(ZIP_MAGIC) {
        visit_zip(relative, input, !is_signable_archive(relative), problems)
    } else {
        visit_tar_gz(relative, &mut input, problems)
    }
}

/// Visits the entries of the zip `input`. With `report_binaries` false, it only opens the nested archives.
fn visit_zip(shown: &str, input: impl Read + Seek, report_binaries: bool, problems: &mut Vec<String>) -> Result<()> {
    let Ok(mut archive) = ZipArchive::new(input) else {
        return Ok(());
    };
    for index in 0..archive.len() {
        let mut entry = archive
            .by_index(index)
            .with_context(|| format!("cannot read the entry {index} of {shown}"))?;
        if entry.is_dir() {
            continue;
        }
        let name = entry
            .name()
            .with_context(|| format!("cannot read the entry {index} name of {shown}"))?
            .into_owned();
        visit_entry(shown, &name, &mut entry, report_binaries, problems)?;
    }
    Ok(())
}

fn visit_tar_gz(shown: &str, input: &mut dyn Read, problems: &mut Vec<String>) -> Result<()> {
    visit_tar_gz_files(input, |name, reader| visit_entry(shown, name, reader, true, problems))
        .with_context(|| format!("cannot read {shown}"))
}

fn visit_entry(archive: &str, name: &str, reader: &mut dyn Read, report_binaries: bool, problems: &mut Vec<String>) -> Result<()> {
    // A class file has the magic number of a universal binary.
    if name.ends_with(".class") {
        return Ok(());
    }
    let shown = format!("{archive}{JAR_ENTRY_SEPARATOR}{name}");
    let head = read_head(reader).with_context(|| format!("cannot read {shown}"))?;
    if head.starts_with(GZIP_MAGIC) {
        return visit_tar_gz(&shown, &mut Cursor::new(head).chain(reader), problems);
    }
    let is_zip = head.starts_with(ZIP_MAGIC);
    let may_be_binary = report_binaries && nativesig::may_have_kind("", &head);
    if !is_zip && !may_be_binary {
        return Ok(());
    }
    let mut data = head;
    reader.read_to_end(&mut data).with_context(|| format!("cannot read {shown}"))?;
    if is_zip {
        return visit_zip(&shown, Cursor::new(data), true, problems);
    }
    // The empty name leaves out the Windows files. An archive such as a Python wheel records their hashes.
    match nativesig::kind("", &data).and_then(|kind| kind.map(|kind| nativesig::state(kind, &data)).transpose()) {
        Ok(Some(State::Unsigned)) => problems.push(shown),
        Ok(Some(State::Signed(_)) | None) => {}
        Err(error) => problems.push(format!("{shown}: {error:#}")),
    }
    Ok(())
}

fn read_head(reader: &mut dyn Read) -> std::io::Result<Vec<u8>> {
    let mut head = Vec::with_capacity(HEAD_LENGTH);
    reader.take(HEAD_LENGTH as u64).read_to_end(&mut head)?;
    Ok(head)
}

#[cfg(test)]
mod tests;
