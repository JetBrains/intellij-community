// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `rpm-tree` writes a tree of files from RPM packages, as the spec of the tree states: the files that each package
//! gives, the replacements in text files, and the load order of the libraries.
//!
//! The self-contained files of the remote development server are such a tree. `prepareSelfContainedRemoteDevelopmentFiles`
//! of the build scripts writes the same tree from the same spec, byte for byte. The tool reads the packages that the
//! caller passes, so an action downloads nothing.

mod elf;
mod rpm;
mod spec;

use std::collections::{BTreeMap, HashMap, HashSet};
use std::ffi::OsString;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context, bail};

fn main() -> ExitCode {
    cli::main(run)
}

struct Options {
    spec: PathBuf,
    /// The RPM architecture of the target, such as `x86_64`.
    arch: String,
    /// Each package by its file name.
    packages: HashMap<String, PathBuf>,
    out: PathBuf,
}

/// Runs the tool and returns the exit code: 2 for a usage error, 1 for an error of the tree.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let Some(options) = cli::ok_or_report(errors, parse_options(args)) else {
        return 2;
    };
    match cli::ok_or_report(errors, write_tree(&options)) {
        Some(()) => 0,
        None => 1,
    }
}

/// Reads `--spec`, `--arch`, `--out` and each `--rpm`. A package is named by the file name of its path.
fn parse_options(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Options> {
    let mut options = cli::parse(args)?;
    let spec = options.require("--spec")?.into();
    let arch = options.require("--arch")?;
    let out = options.require("--out")?.into();
    let mut packages = HashMap::new();
    for value in options.take_all("--rpm")? {
        let path = PathBuf::from(value);
        let name = path.file_name().context("--rpm names no file")?.to_string_lossy().into_owned();
        if packages.insert(name.clone(), path).is_some() {
            bail!("two --rpm options name {name}");
        }
    }
    options.finish()?;
    Ok(Options { spec, arch, packages, out })
}

fn write_tree(options: &Options) -> anyhow::Result<()> {
    let text = std::fs::read(&options.spec).with_context(|| format!("cannot read {}", options.spec.display()))?;
    let spec = spec::parse(&text)?;
    let files = tree_files(&spec, &options.arch, |name| {
        let path = options.packages.get(name).with_context(|| format!("no --rpm names {name}"))?;
        std::fs::read(path).with_context(|| format!("cannot read {}", path.display()))
    })?;
    let executables: HashSet<&str> = spec.executables.iter().map(String::as_str).collect();
    for (path, bytes) in &files {
        let target = options.out.join(path);
        if let Some(parent) = target.parent() {
            std::fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
        }
        std::fs::write(&target, bytes).with_context(|| format!("cannot write {}", target.display()))?;
        set_mode(&target, executables.contains(path.as_str()))?;
    }
    Ok(())
}

#[cfg(unix)]
fn set_mode(path: &Path, executable: bool) -> anyhow::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    let mode = if executable { 0o755 } else { 0o644 };
    std::fs::set_permissions(path, std::fs::Permissions::from_mode(mode))
        .with_context(|| format!("cannot set the mode of {}", path.display()))
}

#[cfg(not(unix))]
fn set_mode(_path: &Path, _executable: bool) -> anyhow::Result<()> {
    Ok(())
}

/// The files of the tree for the target architecture `arch`, keyed by their path in the tree. `read` gives the bytes
/// of a package by its file name.
pub(crate) fn tree_files(
    spec: &spec::Spec,
    arch: &str,
    mut read: impl FnMut(&str) -> anyhow::Result<Vec<u8>>,
) -> anyhow::Result<BTreeMap<String, Vec<u8>>> {
    let mut files = BTreeMap::new();
    for package in &spec.packages {
        let file_name = package.file_name(arch);
        let entries = rpm::payload_entries(&read(&file_name)?).with_context(|| file_name.clone())?;
        extract(package, &entries, &mut files).with_context(|| file_name.clone())?;
    }
    for patch in &spec.patches {
        let bytes = files
            .get_mut(&patch.file)
            .with_context(|| format!("no file of the tree is {}", patch.file))?;
        let mut text = String::from_utf8(std::mem::take(bytes)).with_context(|| format!("{} is not UTF-8", patch.file))?;
        for replacement in &patch.replacements {
            let Some(start) = text.find(&replacement.from) else {
                bail!("Unable to find search string in {}: {}", patch.file, replacement.from);
            };
            text.replace_range(start..start + replacement.from.len(), &replacement.to);
        }
        *bytes = text.into_bytes();
    }
    let load_order = &spec.load_order;
    let prefix = format!("{}/", load_order.directory);
    let mut libraries = BTreeMap::new();
    for (path, bytes) in &files {
        let Some(name) = path.strip_prefix(&prefix).filter(|name| !name.contains('/')) else {
            continue;
        };
        let extension = name.rsplit_once('.').map_or("", |(_, extension)| extension);
        if load_order.exclude_extensions.iter().any(|excluded| excluded == extension) {
            continue;
        }
        libraries.insert(name.to_owned(), elf::needed_libraries(name, bytes)?);
    }
    let order = elf::load_order(&libraries)?;
    let limited: Vec<&str> = order
        .iter()
        .map(String::as_str)
        .filter(|name| load_order.limited.iter().any(|limited| limited == name))
        .collect();
    files.insert(load_order.file.clone(), order.join("\n").into_bytes());
    files.insert(load_order.limited_file.clone(), limited.join("\n").into_bytes());
    Ok(files)
}

/// Copies the files that `package` gives from its payload `entries`, as `getXzArchiveDataFromRpmStream` does.
fn extract(package: &spec::Package, entries: &[rpm::PayloadEntry], files: &mut BTreeMap<String, Vec<u8>>) -> anyhow::Result<()> {
    let mut unused: Vec<&spec::FileCopy> = package.files.iter().collect();
    for entry in entries {
        let matches: Vec<&spec::FileCopy> = package
            .files
            .iter()
            .filter(|copy| {
                (entry.path == copy.source || (copy.source.ends_with('/') && entry.path.starts_with(&copy.source)))
                    && !copy.excludes.contains(&entry.path)
            })
            .collect();
        let copy = match matches.as_slice() {
            [] => continue,
            [copy] => *copy,
            _ => bail!("Multiple source paths found for: '{}'", entry.path),
        };
        if entry.symlink {
            bail!(
                "the package gives the link {} for {}; a link is not supported",
                entry.path,
                copy.source
            );
        }
        for target in &copy.targets {
            let path = if copy.source.ends_with('/') {
                format!("{target}/{}", &entry.path[copy.source.len()..])
            } else {
                target.clone()
            };
            if files.insert(path.clone(), entry.data.clone()).is_some() {
                bail!("two entries go to {path}");
            }
        }
        unused.retain(|unused| !std::ptr::eq(*unused, copy));
    }
    if !unused.is_empty() {
        let missing: Vec<&str> = unused.iter().map(|copy| copy.source.as_str()).collect();
        bail!("Archive miss entry(ies): {}", missing.join("; "));
    }
    Ok(())
}

#[cfg(test)]
mod tests;
