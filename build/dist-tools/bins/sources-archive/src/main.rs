// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes the archive of the open sources of an installer build: the source files of the modules of its layouts, each
//! below the package of its source root, and the source files of libraries.

mod iml;
mod layout;
mod modules;
mod repositories;

use std::collections::HashSet;
use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use modules::Module;
use repositories::Repositories;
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
    let mut archive = Archive::default();
    let mut repositories = Repositories::default();
    let mut libraries = Vec::new();
    for name in layout::module_names(&layouts)? {
        // The rule gives only the modules with open sources.
        if let Some(module) = modules.remove(&name) {
            add_module(&mut archive, &mut repositories, &name, &module)?;
            libraries.extend(module.libraries);
        }
    }
    let mut seen = HashSet::new();
    libraries.retain(|library| seen.insert(library.clone()));
    for (index, library) in libraries.iter().enumerate() {
        add_library(&mut archive, library, &libraries_dir.path().join(index.to_string()))?;
    }
    ziparchive::write_planned_zip(&archive.entries, mtime, COMPRESSION_LEVEL, &out)
}

/// The entries of the archive. The first file of a name stays, as a reader of the archive finds only one.
#[derive(Default)]
struct Archive {
    entries: Vec<PlannedZipEntry>,
    names: HashSet<String>,
}

impl Archive {
    fn add(&mut self, name: String, file: PathBuf, size: u64) {
        if self.names.insert(name.clone()) {
            self.entries.push(PlannedZipEntry {
                archive_name: name,
                content: ZipEntryContent::File(file),
                unix_mode: S_IFREG | 0o644,
                size_hint: size,
            });
        }
    }
}

fn add_module(archive: &mut Archive, repositories: &mut Repositories, name: &str, module: &Module) -> Result<()> {
    let text = fs::read_to_string(&module.iml).with_context(|| format!("cannot read {}", module.iml))?;
    let iml = repositories.resolve(&module.iml)?;
    let directory = iml.rsplit_once('/').map_or("", |(directory, _)| directory);
    let roots = iml::source_roots(&text, directory).with_context(|| format!("cannot read the source roots of {}", module.iml))?;
    for source in module.sources.iter().filter(|source| is_source_file(source)) {
        let path = repositories.resolve(source)?;
        // The innermost root holds the file, as a root can lie in another one.
        let Some((root, relative)) = roots
            .iter()
            .filter_map(|root| Some((root, path.strip_prefix(&root.path)?.strip_prefix('/')?)))
            .min_by_key(|(_, relative)| relative.len())
        else {
            bail!("{source} of the module {name} is below no source root of {}", module.iml);
        };
        let size = fs::metadata(source).with_context(|| format!("cannot read {source}"))?.len();
        archive.add(ziparchive::qualify_name(&root.prefix, relative), PathBuf::from(source), size);
    }
    Ok(())
}

fn add_library(archive: &mut Archive, library: &str, directory: &Path) -> Result<()> {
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
        archive.add(name, target, size);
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
