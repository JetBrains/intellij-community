// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing candidates of an installer home's native files (loose files and entries inside `.jar` files), and
//! materialization of their signed overlays into a replacement tree for the composer.
//!
//! Candidates are split into two buckets so build-number-stamped launchers under `bin/` and `MacOS/` do not invalidate
//! the remote signing cache of stable plugin and runtime binaries (`plugins/`, `lib/`, `jbr/`).

use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use nativeoverlay::OverlayEntries;

use crate::candidates::{CandidateBucket, LooseKindMode, unsigned_files};

/// Source of original `.jar` files when materializing a signed home overlay that contains `<jar>!/<entry>` entries.
#[derive(Debug)]
pub enum MaterializeSource<'a> {
    /// An installer home directory on disk.
    Directory(&'a Path),
    /// Explicit `(home-relative path, source file)` mappings (such as from `--home-spec`).
    Files(&'a [(String, PathBuf)]),
}

/// Selects the unsigned native files (loose files and entries inside `.jar` files) below `home` and writes them into
/// two content-addressed candidate zips with their corresponding indexes:
///
/// - `bin_candidates` / `bin_index`: files under `bin/` and `MacOS/` (including `bin/**/*.ps1` and build-stamped
///   Windows launchers);
/// - `stable_candidates` / `stable_index`: all other loose native files and `.jar` native entries below `home`
///   (`plugins/`, `lib/`, `jbr/`, etc.).
///
/// Symbolic links are not followed, nested `.jar` files inside `.jar` files are not opened, and `.class` files are
/// skipped. Each zip stores each unique candidate once as `<SHA-256 of the bytes>/<file name>`. Each index has one
/// `<relative path>\t<candidate>` line per file (or `<jar>!/<entry>\t<candidate>` per jar entry), in path order.
pub fn select(home: &Path, stable_candidates: &Path, stable_index: &Path, bin_candidates: &Path, bin_index: &Path) -> anyhow::Result<()> {
    if !home.is_dir() {
        bail!("{} is not a directory", home.display());
    }
    let mut files = Vec::new();
    collect_regular_files(home, "", &mut files)?;
    files.sort_by(|first, second| first.0.cmp(&second.0));
    select_files(&files, stable_candidates, stable_index, bin_candidates, bin_index)
}

/// Selects the unsigned native files (loose files and entries inside `.jar` files) from an explicit list of
/// `(home-relative path, source file)` pairs, split into the `stable` and `bin` buckets in path order.
pub fn select_files(
    files: &[(String, PathBuf)],
    stable_candidates: &Path,
    stable_index: &Path,
    bin_candidates: &Path,
    bin_index: &Path,
) -> anyhow::Result<()> {
    let mut sorted: Vec<(&str, &Path)> = files.iter().map(|(relative, path)| (relative.as_str(), path.as_path())).collect();
    sorted.sort_by(|first, second| first.0.cmp(second.0));

    let mut stable = CandidateBucket::default();
    let mut bin = CandidateBucket::default();
    for (relative, file) in sorted {
        let bucket = if is_bin_path(relative) { &mut bin } else { &mut stable };
        for (path, data) in unsigned_files(relative, file, LooseKindMode::Home)? {
            bucket.add(&path, data);
        }
    }

    stable.write(stable_candidates, stable_index)?;
    bin.write(bin_candidates, bin_index)?;
    Ok(())
}

/// Materializes signed overlay pairs `(candidate_index, signed_overlay_zip)` into `out_dir` as a replacement tree for
/// `intellij_components_dist`.
///
/// Each loose line `<relative path>\t<candidate>` writes the candidate's bytes from its paired overlay zip to
/// `<out_dir>/<relative path>`. Each jar entry line `<jar>!/<entry>\t<candidate>` rewrites the original `<jar>` from
/// `source` via [`nativeoverlay::rewrite_jar`] and writes the signed jar to `<out_dir>/<jar>`.
///
/// `source` is required only when at least one `<jar>!/<entry>` replacement is present. An empty list of overlays or
/// empty indexes writes an empty `out_dir`.
pub fn materialize_overlay(overlays: &[(PathBuf, PathBuf)], source: Option<MaterializeSource<'_>>, out_dir: &Path) -> anyhow::Result<()> {
    if out_dir.exists() {
        let mut entries = fs::read_dir(out_dir).with_context(|| out_dir.display().to_string())?;
        if let Some(first) = entries.next() {
            let first = first.with_context(|| out_dir.display().to_string())?;
            bail!("{} is not empty: {}", out_dir.display(), first.file_name().to_string_lossy());
        }
    } else {
        fs::create_dir_all(out_dir).with_context(|| out_dir.display().to_string())?;
    }

    let entries = OverlayEntries::read_all(overlays)?;
    if !entries.by_jar.is_empty() && source.is_none() {
        let first = entries.by_jar.keys().next().expect("by_jar is non-empty");
        bail!("overlay replaces jar entries (such as '{first}'), which requires --home or --home-spec");
    }

    for (relative, bytes) in &entries.loose {
        write_relative(out_dir, relative, bytes)?;
    }

    if let Some(source) = source
        && !entries.by_jar.is_empty()
    {
        let file_map: Option<HashMap<&str, &Path>> = match source {
            MaterializeSource::Directory(_) => None,
            MaterializeSource::Files(files) => Some(files.iter().map(|(rel, path)| (rel.as_str(), path.as_path())).collect()),
        };
        for (jar, replacements) in &entries.by_jar {
            let source_path = match source {
                MaterializeSource::Directory(home_dir) => join_relative(home_dir, jar),
                MaterializeSource::Files(_) => {
                    let Some(path) = file_map.as_ref().and_then(|map| map.get(jar.as_str())) else {
                        bail!("home source has no jar '{jar}' for overlay replacement");
                    };
                    (*path).to_path_buf()
                }
            };
            let bytes = fs::read(&source_path).with_context(|| format!("cannot read {jar} ({})", source_path.display()))?;
            let rewritten = nativeoverlay::rewrite_jar(jar, bytes, replacements)
                .with_context(|| format!("cannot write the signed entries into {jar}"))?;
            write_relative(out_dir, jar, &rewritten)?;
        }
    }

    Ok(())
}

fn is_bin_path(relative: &str) -> bool {
    relative.starts_with("bin/") || relative.starts_with("MacOS/")
}

fn join_relative(root: &Path, relative: &str) -> PathBuf {
    relative.split('/').fold(root.to_path_buf(), |path, segment| path.join(segment))
}

fn write_relative(out_dir: &Path, relative: &str, bytes: &[u8]) -> anyhow::Result<()> {
    let target = join_relative(out_dir, relative);
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent).with_context(|| parent.display().to_string())?;
    }
    fs::write(&target, bytes).with_context(|| target.display().to_string())
}

fn collect_regular_files(directory: &Path, prefix: &str, files: &mut Vec<(String, PathBuf)>) -> anyhow::Result<()> {
    let at_directory = || directory.display().to_string();
    for entry in fs::read_dir(directory).with_context(at_directory)? {
        let entry = entry.with_context(at_directory)?;
        let path = entry.path();
        let file_type = entry.file_type().with_context(|| path.display().to_string())?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let relative = if prefix.is_empty() { name } else { format!("{prefix}/{name}") };
        if file_type.is_dir() {
            collect_regular_files(&path, &relative, files)?;
        } else if file_type.is_file() {
            files.push((relative, path));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests;
