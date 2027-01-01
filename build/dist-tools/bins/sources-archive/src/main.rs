// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes the archive of the open sources of an installer build: the source files of the modules of its layouts, each
//! below the package of its source root, and the source files of libraries.

mod layout;
mod modules;

use std::collections::HashSet;
use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow};
use modulesources::SourceEntries;
use zip::ZipArchive;
use ziparchive::{PlannedZipEntry, S_IFREG, ZipEntryContent};

const USAGE: &str = "usage: sources-archive --layout=<json>... --modules=<file> --mtime=<seconds> --out=<zip>";

const COMPRESSION_LEVEL: u32 = 6;

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut options = cli::parse(args)?;
    let with_usage = |error: anyhow::Error| anyhow!("{error:#}\n{USAGE}");
    let layouts = options.take_all("--layout")?;
    let modules = options.require("--modules").map_err(with_usage)?;
    let mtime = options.require("--mtime").map_err(with_usage)?;
    let out = PathBuf::from(options.require("--out").map_err(with_usage)?);
    options.finish().map_err(with_usage)?;
    let mtime = mtime
        .parse()
        .with_context(|| format!("--mtime={mtime} is not a number of seconds"))?;

    let mut modules = modules::read(Path::new(&modules))?;
    let libraries_dir = tempfile::tempdir().context("cannot create a directory for the sources of the libraries")?;
    let mut archive = SourceEntries::default();
    let mut libraries = Vec::new();
    for name in layout::module_names(&layouts)? {
        // The rule gives only the modules with open sources.
        if let Some(module) = modules.remove(&name) {
            archive
                .add_module(&module.sources, is_source_file)
                .with_context(|| format!("cannot read the sources of the module {name}"))?;
            libraries.extend(module.libraries);
        }
    }
    let mut seen = HashSet::new();
    libraries.retain(|library| seen.insert(library.clone()));
    for (index, library) in libraries.iter().enumerate() {
        add_library(&mut archive, library, &libraries_dir.path().join(index.to_string()))?;
    }
    ziparchive::write_planned_zip(&archive.into_entries(), mtime, COMPRESSION_LEVEL, &out)
}

fn add_library(archive: &mut SourceEntries, library: &str, directory: &Path) -> Result<()> {
    let file = File::open(library).with_context(|| format!("cannot open {library}"))?;
    let mut zip = ZipArchive::new(file).with_context(|| format!("cannot read {library}"))?;
    for index in 0..zip.len() {
        let mut entry = zip.by_index(index).with_context(|| format!("cannot read an entry of {library}"))?;
        let name = entry
            .name()
            .with_context(|| format!("{library} has an entry without a UTF-8 name"))?
            .into_owned();
        if entry.is_dir() || !is_source_file(&name) {
            continue;
        }
        let relative = entry
            .enclosed_name()
            .ok_or_else(|| anyhow!("{library} has the unsafe entry {name}"))?;
        let target = directory.join(relative);
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
        }
        let mut output = File::create(&target).with_context(|| format!("cannot create {}", target.display()))?;
        let size = io::copy(&mut entry, &mut output).with_context(|| format!("cannot unpack {name} of {library}"))?;
        archive.add(PlannedZipEntry {
            archive_name: name,
            content: ZipEntryContent::File(target),
            unix_mode: S_IFREG | 0o644,
            size_hint: size,
        });
    }
    Ok(())
}

fn is_source_file(path: &str) -> bool {
    path != "module-info.java"
        && [".java", ".groovy", ".kt", ".form"]
            .iter()
            .any(|extension| path.ends_with(extension))
}

#[cfg(test)]
mod tests;
