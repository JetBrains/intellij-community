// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing candidates of a published plugin pool: each native file of the pool that carries no signature.
//!
//! A pool of `context_plugin_dir` is no single tree. Its manifest names each file and each directory tree of the pool,
//! and the action declares each of them as an input. So the tool reads the pool through the manifest, and never walks a
//! directory that the manifest does not name.

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use jarpack::{Jar, Writer};
use nativesig::State;
use sha2::{Digest as _, Sha256};

/// The separator of a jar and its entry in a pool path: `<destination of the jar>!/<entry>`.
pub(crate) const JAR_ENTRY_SEPARATOR: &str = "!/";

/// Selects the signing candidates of the pool of the manifest `manifest`, writes them into the zip `candidates`, and
/// writes the index `index`.
///
/// A candidate is a loose file of the pool or an entry of a jar of the pool that a signing client signs and that carries
/// no signature, as [`nativesig::kind`] and [`nativesig::state`] decide it: a Mach-O binary by its content, and a `.exe`
/// or a `.dll` file by its name. The tool does not open a jar inside a jar, and it skips each `.class` file, because a
/// class file starts with the magic of a universal binary.
///
/// The zip holds each candidate once, as `<SHA-256 of the bytes>/<file name>`. So a stamp, a code change or a scramble
/// of the pool keeps the zip, and the signing action of the zip stays in the cache. The file name keeps the extension,
/// which decides a Windows file. The index has one `<pool path>\t<candidate>` line for each candidate, in pool path
/// order. The pool path is the destination of the manifest, or `<destination of the jar>!/<entry>`.
pub(crate) fn select(manifest: &Path, candidates: &Path, index: &Path) -> anyhow::Result<()> {
    let mut by_name: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    let mut lines = String::new();
    for (destination, file) in pool_files(manifest)? {
        for (path, data) in unsigned_files(&destination, &file)? {
            let name = path.rsplit('/').next().unwrap_or(&path);
            let candidate = format!("{}/{name}", hex(&Sha256::digest(&data)));
            let _ = writeln!(lines, "{path}\t{candidate}");
            by_name.entry(candidate).or_insert(data);
        }
    }
    let at_candidates = || candidates.display().to_string();
    let mut writer = Writer::new(File::create(candidates).with_context(at_candidates)?);
    for (name, data) in &by_name {
        writer.add(name, data, crc32fast::hash(data), false).with_context(at_candidates)?;
    }
    writer.close().with_context(at_candidates)?;
    fs::write(index, lines).with_context(|| index.display().to_string())
}

/// Each file of the pool with its destination, in destination order. A tree line of the manifest gives each file below
/// the tree. The paths of the manifest are relative to its directory, and the walk follows links, because each output
/// of a pool is a link to the packed file or tree.
fn pool_files(manifest: &Path) -> anyhow::Result<Vec<(String, PathBuf)>> {
    let base = manifest.parent().unwrap_or_else(|| Path::new(""));
    let text = fs::read_to_string(manifest).with_context(|| format!("cannot read the pool manifest {}", manifest.display()))?;
    let mut files = Vec::new();
    for (number, line) in text.lines().enumerate().filter(|(_, line)| !line.is_empty()) {
        let Some((destination, path)) = line.split_once('\t') else {
            bail!(
                "{} line {}: expected <destination>\\t<path>, got {line:?}",
                manifest.display(),
                number + 1
            );
        };
        match (destination.strip_suffix('/'), path.strip_suffix('/')) {
            (Some(tree), Some(path)) => collect_tree(&base.join(path), tree, &mut files)?,
            (None, None) => files.push((destination.to_owned(), base.join(path))),
            _ => bail!(
                "{} line {}: a tree line ends both the destination and the path with /, got {line:?}",
                manifest.display(),
                number + 1
            ),
        }
    }
    files.sort_by(|first, second| first.0.cmp(&second.0));
    Ok(files)
}

fn collect_tree(directory: &Path, prefix: &str, files: &mut Vec<(String, PathBuf)>) -> anyhow::Result<()> {
    let at_directory = || directory.display().to_string();
    for entry in fs::read_dir(directory).with_context(at_directory)? {
        let entry = entry.with_context(at_directory)?;
        let path = entry.path();
        let destination = format!("{prefix}/{}", entry.file_name().to_string_lossy());
        if fs::metadata(&path).with_context(|| path.display().to_string())?.is_dir() {
            collect_tree(&path, &destination, files)?;
        } else {
            files.push((destination, path));
        }
    }
    Ok(())
}

/// The unsigned native files of the pool file `file` at `destination`, each with its pool path and its bytes: the file
/// itself, or the entries of a jar in the order of the jar.
fn unsigned_files(destination: &str, file: &Path) -> anyhow::Result<Vec<(String, Vec<u8>)>> {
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
    if !nativesig::may_have_kind(name, &head) {
        return Ok(Vec::new());
    }
    let data = fs::read(file).with_context(at_file)?;
    Ok(if is_unsigned(name, &data).with_context(|| destination.to_owned())? {
        vec![(destination.to_owned(), data)]
    } else {
        Vec::new()
    })
}

fn unsigned_jar_entries(destination: &str, file: &Path) -> anyhow::Result<Vec<(String, Vec<u8>)>> {
    let jar = Jar::open(file).with_context(|| destination.to_owned())?;
    let mut unsigned = Vec::new();
    for entry in jar.entries() {
        if entry.name.ends_with(".class") {
            continue;
        }
        let path = format!("{destination}{JAR_ENTRY_SEPARATOR}{}", entry.name);
        let name = entry.name.rsplit('/').next().unwrap_or(entry.name);
        let head = jar.head(&entry, nativesig::HEAD_LENGTH).with_context(|| path.clone())?;
        if !nativesig::may_have_kind(name, &head) {
            continue;
        }
        let data = jar.data(&entry).with_context(|| path.clone())?;
        if is_unsigned(name, &data).with_context(|| path.clone())? {
            unsigned.push((path, data.into_owned()));
        }
    }
    Ok(unsigned)
}

/// Whether a signing client signs the file `name` with the bytes `data`, and the file carries no signature.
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

#[cfg(test)]
mod tests;
