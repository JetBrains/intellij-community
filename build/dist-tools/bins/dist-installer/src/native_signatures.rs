// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of unsigned native files in an installer home: both loose files and entries inside jars.

use std::fmt;
use std::fs::{self, File};
use std::io::{BufReader, Read as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use nativesig::State;
use rayon::prelude::*;
use walkdir::WalkDir;
use zip::ZipArchive;

use crate::resolved_layout::{self, ResolvedLayoutEntry};

/// The unsigned native entries of a check, sorted. The error of [`check`] is this type when the check found a problem.
#[derive(Debug)]
pub(crate) struct Problems {
    home: PathBuf,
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
            "{} has {} unsigned native file(s):\n{}",
            self.home.display(),
            self.entries.len(),
            self.entries.join("\n")
        )
    }
}

impl std::error::Error for Problems {}

/// Refuses `home` when a loose file or an entry of a `.jar` file below it is a macOS, Windows or `bin/**/*.ps1` file
/// without a signature, as [`nativesig::home_kind`], [`nativesig::kind`] and [`nativesig::state`] decide it.
///
/// The error names each unsigned loose file relative to `home`, and each unsigned jar entry as `<jar>!/<entry>`, sorted.
/// A file or entry that the signature reader refuses is named with the reason.
///
/// The walk does not follow links and does not open a jar inside a jar. It skips `.class` files and entries: a class
/// file starts with the magic of a universal binary, and no signing client signs one.
pub(crate) fn check(home: &Path) -> Result<()> {
    if !home.is_dir() {
        bail!("{} is not a directory", home.display());
    }
    let mut jars = Vec::new();
    let mut loose = Vec::new();
    for entry in WalkDir::new(home).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", home.display()))?;
        if !entry.file_type().is_file() {
            continue;
        }
        let path = entry.into_path();
        let relative = path
            .strip_prefix(home)
            .expect("the walk stays below the home")
            .to_string_lossy()
            .replace('\\', "/");
        if relative.ends_with(".jar") {
            jars.push((relative, path));
        } else if !relative.ends_with(".class") {
            loose.push((relative, path));
        }
    }
    check_entries(home, &jars, &loose)
}

/// Checks loose files and jar entries named in `layout_file` for missing native signatures.
pub(crate) fn check_layout(layout_file: &Path) -> Result<()> {
    let layout = resolved_layout::read(layout_file)?;
    let mut jars = Vec::new();
    let mut loose = Vec::new();
    for entry in layout.entries {
        let ResolvedLayoutEntry::File {
            path,
            source,
            metadata: false,
        } = entry
        else {
            continue;
        };
        if path.ends_with(".jar") {
            jars.push((path, source));
        } else if !path.ends_with(".class") {
            loose.push((path, source));
        }
    }
    check_entries(layout_file, &jars, &loose)
}

fn check_entries(root: &Path, jars: &[(String, PathBuf)], loose: &[(String, PathBuf)]) -> Result<()> {
    let jar_problems = jars
        .par_iter()
        .map(|(relative, jar)| unsigned_entries(relative, jar))
        .collect::<Result<Vec<_>>>()?;
    let loose_problems = loose
        .par_iter()
        .map(|(relative, file)| unsigned_loose_file(relative, file))
        .collect::<Result<Vec<_>>>()?;
    let mut problems: Vec<String> = jar_problems
        .into_iter()
        .flatten()
        .chain(loose_problems.into_iter().flatten())
        .collect();
    if !problems.is_empty() {
        problems.sort();
        return Err(Problems {
            home: root.to_path_buf(),
            entries: problems,
        }
        .into());
    }
    Ok(())
}

/// The problem line of the loose file `file`, if unsigned or unreadable by `nativesig`.
fn unsigned_loose_file(relative: &str, file: &Path) -> Result<Option<String>> {
    let mut head = Vec::with_capacity(nativesig::HEAD_LENGTH);
    File::open(file)
        .with_context(|| format!("cannot open {}", file.display()))?
        .take(nativesig::HEAD_LENGTH as u64)
        .read_to_end(&mut head)
        .with_context(|| format!("cannot read {relative}"))?;
    if !nativesig::may_have_home_kind(relative, &head) {
        return Ok(None);
    }
    let data = fs::read(file).with_context(|| format!("cannot read {relative}"))?;
    let state = nativesig::home_kind(relative, &data).and_then(|kind| kind.map(|kind| nativesig::state(kind, &data)).transpose());
    Ok(match state {
        Ok(Some(State::Unsigned)) => Some(relative.to_owned()),
        Ok(Some(State::Signed(_)) | None) => None,
        Err(error) => Some(format!("{relative}: {error:#}")),
    })
}

/// The problem lines of the jar `jar`.
fn unsigned_entries(relative: &str, jar: &Path) -> Result<Vec<String>> {
    let file = File::open(jar).with_context(|| format!("cannot open {}", jar.display()))?;
    let mut archive = ZipArchive::new(BufReader::new(file)).with_context(|| format!("cannot read {}", jar.display()))?;
    let mut problems = Vec::new();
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
        let shown = format!("{relative}!/{path}");
        let name = path.rsplit('/').next().unwrap_or(&path);
        let mut data = Vec::new();
        (&mut entry)
            .take(nativesig::HEAD_LENGTH as u64)
            .read_to_end(&mut data)
            .with_context(|| format!("cannot read {shown}"))?;
        if !nativesig::may_have_kind(name, &data) {
            continue;
        }
        entry.read_to_end(&mut data).with_context(|| format!("cannot read {shown}"))?;
        let state = nativesig::kind(name, &data).and_then(|kind| kind.map(|kind| nativesig::state(kind, &data)).transpose());
        match state {
            Ok(Some(State::Unsigned)) => problems.push(shown),
            Ok(Some(State::Signed(_)) | None) => {}
            Err(error) => problems.push(format!("{shown}: {error:#}")),
        }
    }
    Ok(problems)
}

#[cfg(test)]
mod tests;
