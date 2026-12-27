// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of unsigned native files in an installer home: both loose files and entries inside jars.

use std::fmt;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use nativeoverlay::{JAR_ENTRY_SEPARATOR, is_signable_archive, visit_jar_entries};
use nativesig::State;
use rayon::prelude::*;
use walkdir::WalkDir;

use crate::resolved_layout;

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

/// Refuses `home` when a loose file or an entry of a `.jar` or `.egg` file below it is a macOS, Windows or `bin/**/*.ps1` file
/// without a signature, as [`nativesig::home_kind`], [`nativesig::kind`] and [`nativesig::state`] decide it.
///
/// The error names each unsigned loose file relative to `home`, and each unsigned jar entry as `<jar>!/<entry>`, sorted.
/// A file or entry that the signature reader refuses is named with the reason.
///
/// The walk does not follow links and does not open a jar inside a jar. It skips `.class` files and entries: a class
/// file starts with the magic of a universal binary, and no signing client signs one.
pub(crate) fn check(home: &Path) -> Result<()> {
    check_files(home, home_files(home)?)
}

/// Checks loose files and jar entries named in `layout_file` for missing native signatures.
pub(crate) fn check_layout(layout_file: &Path) -> Result<()> {
    check_files(layout_file, resolved_layout::read(layout_file)?.into_content_files())
}

/// The slash path relative to `home` and the path of each regular file below `home`. The walk does not follow links.
pub(crate) fn home_files(home: &Path) -> Result<Vec<(String, PathBuf)>> {
    if !home.is_dir() {
        bail!("{} is not a directory", home.display());
    }
    let mut files = Vec::new();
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
        files.push((relative, path));
    }
    Ok(files)
}

fn check_files(root: &Path, files: Vec<(String, PathBuf)>) -> Result<()> {
    let (jars, mut loose): (Vec<_>, Vec<_>) = files.into_iter().partition(|(path, _)| is_signable_archive(path));
    loose.retain(|(path, _)| !path.ends_with(".class"));
    check_entries(root, &jars, &loose)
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
    let mut problems = Vec::new();
    visit_jar_entries(jar, nativesig::HEAD_LENGTH, |entry| {
        let name = entry.file_name();
        if !nativesig::may_have_kind(name, entry.head()) {
            return Ok(());
        }
        let shown = format!("{relative}{JAR_ENTRY_SEPARATOR}{}", entry.path());
        let name = name.to_owned();
        let data = entry.read_all().with_context(|| format!("cannot read {shown}"))?;
        let state = nativesig::kind(&name, &data).and_then(|kind| kind.map(|kind| nativesig::state(kind, &data)).transpose());
        match state {
            Ok(Some(State::Unsigned)) => problems.push(shown),
            Ok(Some(State::Signed(_)) | None) => {}
            Err(error) => problems.push(format!("{shown}: {error:#}")),
        }
        Ok(())
    })?;
    Ok(problems)
}

#[cfg(test)]
mod tests;
