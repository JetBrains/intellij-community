// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing candidates of an installer home's loose native files, and materialization of their signed overlays into
//! a replacement tree for the composer.
//!
//! Candidates are split into two buckets so build-number-stamped launchers under `bin/` and `MacOS/` do not invalidate
//! the remote signing cache of stable plugin and runtime binaries (`plugins/`, `lib/`, `jbr/`).

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use jarpack::{Jar, Writer};
use nativesig::State;
use sha2::{Digest as _, Sha256};

/// Selects the unsigned loose native files below `home` and writes them into two content-addressed candidate zips with
/// their corresponding indexes:
///
/// - `bin_candidates` / `bin_index`: files under `bin/` and `MacOS/` (including `bin/**/*.ps1` and build-stamped
///   Windows launchers);
/// - `stable_candidates` / `stable_index`: all other loose native files below `home` (`plugins/`, `lib/`, `jbr/`, etc.).
///
/// Symbolic links are not followed, and `.jar` and `.class` files are skipped. Each zip stores each unique candidate
/// once as `<SHA-256 of the bytes>/<file name>`. Each index has one `<relative path>\t<candidate>` line per file, in
/// path order.
pub fn select(home: &Path, stable_candidates: &Path, stable_index: &Path, bin_candidates: &Path, bin_index: &Path) -> anyhow::Result<()> {
    if !home.is_dir() {
        bail!("{} is not a directory", home.display());
    }
    let mut files = Vec::new();
    collect_regular_files(home, "", &mut files)?;
    files.sort_by(|first, second| first.0.cmp(&second.0));
    select_files(&files, stable_candidates, stable_index, bin_candidates, bin_index)
}

/// Selects the unsigned loose native files from an explicit list of `(home-relative path, source file)` pairs, split
/// into the `stable` and `bin` buckets in path order.
pub fn select_files(
    files: &[(String, PathBuf)],
    stable_candidates: &Path,
    stable_index: &Path,
    bin_candidates: &Path,
    bin_index: &Path,
) -> anyhow::Result<()> {
    let mut sorted: Vec<(&str, &Path)> = files.iter().map(|(relative, path)| (relative.as_str(), path.as_path())).collect();
    sorted.sort_by(|first, second| first.0.cmp(second.0));

    let mut stable = Bucket::default();
    let mut bin = Bucket::default();
    for (relative, file) in sorted {
        if relative.ends_with(".class") || relative.ends_with(".jar") {
            continue;
        }
        let at_file = || file.display().to_string();
        let mut head = Vec::with_capacity(nativesig::HEAD_LENGTH);
        File::open(file)
            .with_context(at_file)?
            .take(nativesig::HEAD_LENGTH as u64)
            .read_to_end(&mut head)
            .with_context(at_file)?;
        if !nativesig::may_have_home_kind(relative, &head) {
            continue;
        }
        let data = fs::read(file).with_context(at_file)?;
        let Some(kind) = nativesig::home_kind(relative, &data).with_context(|| relative.to_owned())? else {
            continue;
        };
        if nativesig::state(kind, &data).with_context(|| relative.to_owned())? != State::Unsigned {
            continue;
        }
        let bucket = if is_bin_path(relative) { &mut bin } else { &mut stable };
        bucket.add(relative, data);
    }

    stable.write(stable_candidates, stable_index)?;
    bin.write(bin_candidates, bin_index)?;
    Ok(())
}

/// Materializes signed overlay pairs `(candidate_index, signed_overlay_zip)` into `out_dir` as a replacement tree for
/// `intellij_components_dist`.
///
/// Each line `<relative path>\t<candidate>` of each index writes the candidate's bytes from its paired overlay zip to
/// `<out_dir>/<relative path>`. Every destination must be a clean relative slash path and appear at most once. An empty
/// list of overlays or empty indexes writes an empty `out_dir`.
pub fn materialize_overlay(overlays: &[(PathBuf, PathBuf)], out_dir: &Path) -> anyhow::Result<()> {
    if out_dir.exists() {
        let mut entries = fs::read_dir(out_dir).with_context(|| out_dir.display().to_string())?;
        if let Some(first) = entries.next() {
            let first = first.with_context(|| out_dir.display().to_string())?;
            bail!("{} is not empty: {}", out_dir.display(), first.file_name().to_string_lossy());
        }
    } else {
        fs::create_dir_all(out_dir).with_context(|| out_dir.display().to_string())?;
    }

    let mut seen = HashSet::new();
    for (index_path, overlay_path) in overlays {
        let text = fs::read_to_string(index_path).with_context(|| format!("cannot read the candidate index {}", index_path.display()))?;
        let jar = Jar::open(overlay_path).with_context(|| format!("cannot read the signed overlay {}", overlay_path.display()))?;
        let mut signed: HashMap<String, Vec<u8>> = HashMap::new();
        for entry in jar.entries() {
            let data = jar.data(&entry).with_context(|| overlay_path.display().to_string())?;
            signed.insert(entry.name.to_owned(), data.into_owned());
        }
        for (number, line) in text.lines().enumerate().filter(|(_, line)| !line.is_empty()) {
            let Some((relative, candidate)) = line.split_once('\t') else {
                bail!(
                    "{} line {}: expected <path>\\t<candidate>, got {line:?}",
                    index_path.display(),
                    number + 1
                );
            };
            validate_relative_path(relative).with_context(|| format!("{} line {}", index_path.display(), number + 1))?;
            if !seen.insert(relative.to_owned()) {
                bail!("duplicate overlay destination '{relative}'");
            }
            let Some(bytes) = signed.get(candidate) else {
                bail!(
                    "the signed overlay {} holds no candidate {candidate} of {relative}",
                    overlay_path.display()
                );
            };
            let target = relative.split('/').fold(out_dir.to_path_buf(), |path, segment| path.join(segment));
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent).with_context(|| parent.display().to_string())?;
            }
            fs::write(&target, bytes).with_context(|| target.display().to_string())?;
        }
    }
    Ok(())
}

fn is_bin_path(relative: &str) -> bool {
    relative.starts_with("bin/") || relative.starts_with("MacOS/")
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

fn validate_relative_path(path: &str) -> anyhow::Result<()> {
    if path.is_empty() || path.starts_with('/') || path.ends_with('/') || path.contains('\\') || path.contains('\0') {
        bail!("overlay path {path:?} is not a clean relative slash path");
    }
    for segment in path.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." {
            bail!("overlay path {path:?} must not traverse directories");
        }
    }
    Ok(())
}

#[derive(Default)]
struct Bucket {
    by_name: BTreeMap<String, Vec<u8>>,
    lines: String,
}

impl Bucket {
    fn add(&mut self, relative: &str, data: Vec<u8>) {
        let name = relative.rsplit('/').next().unwrap_or(relative);
        let candidate = format!("{}/{name}", hex(&Sha256::digest(&data)));
        let _ = writeln!(self.lines, "{relative}\t{candidate}");
        self.by_name.entry(candidate).or_insert(data);
    }

    fn write(&self, candidates: &Path, index: &Path) -> anyhow::Result<()> {
        let at_candidates = || candidates.display().to_string();
        let mut writer = Writer::new(File::create(candidates).with_context(at_candidates)?);
        for (name, data) in &self.by_name {
            writer.add(name, data, crc32fast::hash(data), false).with_context(at_candidates)?;
        }
        writer.close().with_context(at_candidates)?;
        fs::write(index, &self.lines).with_context(|| index.display().to_string())
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    })
}
