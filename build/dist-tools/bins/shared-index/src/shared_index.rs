// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The shared index files of a bundled plugin, from the output of one `dump-shared-index` run.
//!
//! [`write_shared_index`] is the port of the end of `PreSharedIndexesGenerator.generateResourcesImpl` of the build
//! scripts: it names the index after the command, the arguments and the weak hash of the index, and writes the
//! arguments beside it.

use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use serde::Serialize;
use sha2::{Digest, Sha256};

/// The length of the argument hash in the file name, in hexadecimal digits.
const ARGUMENT_HASH_LENGTH: usize = 12;

/// The inputs of [`write_shared_index`].
pub(crate) struct SharedIndex<'a> {
    /// The `--output` directory of the `dump-shared-index` run.
    pub(crate) index_output: &'a Path,
    /// The command of the run, such as `python-sdk`. It starts the file name.
    pub(crate) command: &'a str,
    /// The arguments of the command that the name hashes and the text file holds, in order.
    pub(crate) arguments: &'a [String],
    /// The home-relative slash path of the directory that gets the files, such as `plugins/javascript/js`.
    pub(crate) destination: &'a str,
    /// The new directory that gets the two files.
    pub(crate) out: &'a Path,
    /// The file records for the collector, which name each file of `out` at its destination.
    pub(crate) records: &'a Path,
}

/// One record of `--files-file` of the collector.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FileRecord {
    source: String,
    relative_path: String,
    executable: bool,
}

/// Writes `<command>-<argument hash>-<weak hash>.ijx` and `.txt` into `index.out`, and the collector records of both
/// files into `index.records`.
///
/// The output of the run must hold exactly one `.ijx` file and one `.metadata.json` file. The weak hash is
/// `indexes.weak_hash` of the metadata. The argument hash is the first 12 hexadecimal digits of the SHA-256 of the
/// arguments, each as UTF-8, with no separator. The text file holds the arguments, separated by one space.
pub(crate) fn write_shared_index(index: &SharedIndex<'_>) -> Result<()> {
    distpath::validate_path(index.destination).with_context(|| format!("the destination {}", index.destination))?;
    let index_file = single_file(index.index_output, ".ijx")?;
    let metadata_file = single_file(index.index_output, ".metadata.json")?;
    let weak_hash = weak_hash(&metadata_file)?;
    let name = format!("{}-{}-{weak_hash}", index.command, argument_hash(index.arguments));

    fs::create_dir_all(index.out).with_context(|| index.out.display().to_string())?;
    let mut records = Vec::with_capacity(2);
    for (extension, content) in [("ijx", None), ("txt", Some(index.arguments.join(" ")))] {
        let file_name = format!("{name}.{extension}");
        let target = index.out.join(&file_name);
        match content {
            None => {
                fs::copy(&index_file, &target).with_context(|| format!("cannot copy {} to {}", index_file.display(), target.display()))?;
            }
            Some(text) => fs::write(&target, text).with_context(|| target.display().to_string())?,
        }
        let Some(source) = distpath::slash_path(&target) else {
            bail!("{} is not a UTF-8 path", target.display());
        };
        records.push(FileRecord {
            source,
            relative_path: format!("{}/{file_name}", index.destination),
            executable: false,
        });
    }
    let json = serde_json::to_vec_pretty(&records).context("cannot encode the file records")?;
    fs::write(index.records, json).with_context(|| index.records.display().to_string())
}

/// The first [`ARGUMENT_HASH_LENGTH`] hexadecimal digits of the SHA-256 of the arguments, as `getArgHash` of the build
/// scripts computes them.
pub(crate) fn argument_hash(arguments: &[String]) -> String {
    let mut digest = Sha256::new();
    for argument in arguments {
        digest.update(argument.as_bytes());
    }
    let hex: String = digest.finalize().iter().map(|byte| format!("{byte:02x}")).collect();
    hex[..ARGUMENT_HASH_LENGTH].to_owned()
}

/// The one file of `dir` whose name ends with `suffix`. No such file or two such files fail.
fn single_file(dir: &Path, suffix: &str) -> Result<PathBuf> {
    let mut found = Vec::new();
    for entry in fs::read_dir(dir).with_context(|| format!("cannot list {}", dir.display()))? {
        let entry = entry.with_context(|| format!("cannot list {}", dir.display()))?;
        if entry.file_name().to_string_lossy().ends_with(suffix) {
            found.push(entry.path());
        }
    }
    found.sort();
    match found.as_slice() {
        [file] => Ok(file.clone()),
        _ => bail!(
            "the index output {} must hold one {suffix} file, and it holds {}: {:?}",
            dir.display(),
            found.len(),
            found
        ),
    }
}

/// `indexes.weak_hash` of the metadata file of an index.
fn weak_hash(metadata_file: &Path) -> Result<String> {
    let text = fs::read_to_string(metadata_file).with_context(|| format!("cannot read {}", metadata_file.display()))?;
    let metadata: serde_json::Value = serde_json::from_str(&text).with_context(|| format!("{} is not JSON", metadata_file.display()))?;
    match metadata.pointer("/indexes/weak_hash").and_then(serde_json::Value::as_str) {
        Some(hash) if !hash.is_empty() && distpath::validate_path(hash).is_ok() && !hash.contains('/') => Ok(hash.to_owned()),
        _ => bail!("{} has no indexes.weak_hash", metadata_file.display()),
    }
}

#[cfg(test)]
mod tests;
