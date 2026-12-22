// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing candidates of a published plugin pool: each native file of the pool that carries no signature.
//!
//! A pool of `context_plugin_dir` is no single tree. Its manifest names each file and each directory tree of the pool,
//! and the action declares each of them as an input. So the tool reads the pool through the manifest, and never walks a
//! directory that the manifest does not name.

use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
pub use nativeoverlay::JAR_ENTRY_SEPARATOR;

use crate::candidates::{CandidateBucket, LooseKindMode, unsigned_files};

/// Selects the signing candidates of the pool of the manifest `manifest`, writes them into the zip `candidates`, and
/// writes the index `index`.
///
/// A candidate is a loose file of the pool or an entry of a jar of the pool that a signing client signs and that carries
/// no signature, as [`nativesig::kind`] and [`nativesig::state`] decide it: a Mach-O binary by its content, and a `.exe`
/// or a `.dll` file by its name. A loose Windows file of a framework is no candidate, see
/// [`nativesig::is_in_framework`]. The tool does not open a jar inside a jar, and it skips each `.class` file, because a
/// class file starts with the magic of a universal binary.
///
/// The zip holds each candidate once, as `<SHA-256 of the bytes>/<file name>`. So a stamp, a code change or a scramble
/// of the pool keeps the zip, and the signing action of the zip stays in the cache. The file name keeps the extension,
/// which decides a Windows file. The index has one `<pool path>\t<candidate>` line for each candidate, in pool path
/// order. The pool path is the destination of the manifest, or `<destination of the jar>!/<entry>`.
pub fn select(manifest: &Path, candidates: &Path, index: &Path) -> anyhow::Result<()> {
    let mut bucket = CandidateBucket::default();
    for (destination, file) in pool_files(manifest)? {
        for (path, data) in unsigned_files(&destination, &file, LooseKindMode::Pool)? {
            bucket.add(&path, data);
        }
    }
    bucket.write(candidates, index)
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
