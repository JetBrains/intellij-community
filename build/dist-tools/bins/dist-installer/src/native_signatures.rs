// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check of unsigned native files inside the jars of an installer home.

use std::fmt;
use std::fs::File;
use std::io::{BufReader, Read as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use nativesig::State;
use rayon::prelude::*;
use walkdir::WalkDir;
use zip::ZipArchive;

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
            "{} has {} unsigned native file(s) in jars:\n{}",
            self.home.display(),
            self.entries.len(),
            self.entries.join("\n")
        )
    }
}

impl std::error::Error for Problems {}

/// Refuses `home` when an entry of a `.jar` file below it is a macOS or a Windows file without a signature, as
/// [`nativesig::kind`] and [`nativesig::state`] decide it. The error names each such entry as `<jar>!/<entry>`, with the
/// jar relative to `home`, sorted. An entry that the signature reader refuses is named with the reason.
///
/// The walk does not follow links and does not open a jar inside a jar. It skips `.class` entries: a class file starts
/// with the magic of a universal binary, and no signing client signs one.
pub(crate) fn check(home: &Path) -> Result<()> {
    if !home.is_dir() {
        bail!("{} is not a directory", home.display());
    }
    let mut jars = Vec::new();
    for entry in WalkDir::new(home).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", home.display()))?;
        if entry.file_type().is_file() && entry.file_name().to_string_lossy().ends_with(".jar") {
            jars.push(entry.into_path());
        }
    }
    let problems = jars.par_iter().map(|jar| unsigned_entries(home, jar)).collect::<Result<Vec<_>>>()?;
    let mut problems: Vec<String> = problems.into_iter().flatten().collect();
    if !problems.is_empty() {
        problems.sort();
        return Err(Problems {
            home: home.to_path_buf(),
            entries: problems,
        }
        .into());
    }
    Ok(())
}

/// The problem lines of the jar `jar`.
fn unsigned_entries(home: &Path, jar: &Path) -> Result<Vec<String>> {
    let relative = jar.strip_prefix(home).expect("the walk stays below the home");
    let relative = relative.to_string_lossy().replace('\\', "/");
    let file = File::open(jar).with_context(|| format!("cannot open {}", jar.display()))?;
    let mut archive = ZipArchive::new(BufReader::new(file)).with_context(|| format!("cannot read {}", jar.display()))?;
    let mut problems = Vec::new();
    for index in 0..archive.len() {
        let mut entry = archive
            .by_index(index)
            .with_context(|| format!("cannot read the entry {index} of {}", jar.display()))?;
        if entry.is_dir() || entry.name().ends_with(".class") {
            continue;
        }
        let path = entry.name().to_owned();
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
