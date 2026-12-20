// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The artifact directory of an installer build.
//!
//! [`write_artifact_directory`] writes the files that the installer build publishes beside the installers, such as the
//! built-in modules and the ZKM logs.

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::plugin_stamps::{CompatibleBuildRange, compatible_platform_version_range};
use walkdir::WalkDir;

/// The text of an artifact name that the build number takes the place of in a destination of [`write_artifact_directory`].
const BUILD_NUMBER_PLACEHOLDER: &str = "@BUILD_NUMBER@";

/// Joins a path with `/` separators onto a directory, one element at a time, so the result has native separators.
fn join_slash(base: &Path, relative: &str) -> PathBuf {
    let mut path = base.to_path_buf();
    path.extend(relative.split('/').filter(|element| !element.is_empty()));
    path
}

/// Reads the build number file, such as `ide_build_number_file`, and trims surrounding whitespace. Fails when the
/// file cannot be read or is empty.
pub(crate) fn read_build_number(path: &Path) -> Result<String> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read the build number of {}", path.display()))?;
    let trimmed = text.trim();
    if trimmed.is_empty() {
        bail!("the build number file {} is empty", path.display());
    }
    Ok(trimmed.to_owned())
}

/// Writes the artifact directory `out`, which is absent or empty: each file of `files` at its destination, and each
/// regular file of each directory of `trees` at its path in that directory.
///
/// A destination of `files` is a slash path. [`BUILD_NUMBER_PLACEHOLDER`] in it takes `build_number`, and fails when
/// `build_number` is absent. The function refuses a destination that two inputs write, and an entry of a tree that is
/// no regular file or directory. A link in a tree is the file that it points to, because a sandbox stages each file of
/// a tree artifact as a link. A link to a directory and a dangling link fail.
pub(crate) fn write_artifact_directory(
    out: &Path,
    build_number: Option<&str>,
    files: &[(String, PathBuf)],
    trees: &[PathBuf],
) -> Result<()> {
    let mut sources: BTreeMap<String, PathBuf> = BTreeMap::new();
    let mut add = |destination: String, source: PathBuf| -> Result<()> {
        distpath::validate_path(&destination).with_context(|| format!("the artifact destination {destination}"))?;
        if let Some(previous) = sources.insert(destination.clone(), source.clone()) {
            bail!(
                "{} and {} both write the artifact {destination}",
                previous.display(),
                source.display()
            );
        }
        Ok(())
    };
    for (destination, source) in files {
        let resolved = if destination.contains(BUILD_NUMBER_PLACEHOLDER) {
            let Some(build_number) = build_number else {
                bail!("the artifact destination {destination} uses {BUILD_NUMBER_PLACEHOLDER}, and --build-number was not given");
            };
            destination.replace(BUILD_NUMBER_PLACEHOLDER, build_number)
        } else {
            destination.clone()
        };
        add(resolved, source.clone())?;
    }
    for tree in trees {
        for entry in WalkDir::new(tree).min_depth(1).sort_by_file_name() {
            let entry = entry.with_context(|| format!("cannot walk {}", tree.display()))?;
            let file_type = entry.file_type();
            if file_type.is_dir() {
                continue;
            }
            let Some(path) = entry.path().strip_prefix(tree).ok().and_then(distpath::slash_path) else {
                bail!("{} is not a UTF-8 path below {}", entry.path().display(), tree.display());
            };
            let is_file = if file_type.is_symlink() {
                fs::metadata(entry.path()).is_ok_and(|metadata| metadata.is_file())
            } else {
                file_type.is_file()
            };
            if !is_file {
                bail!("the artifact {path} of {} is no regular file", tree.display());
            }
            add(path, entry.into_path())?;
        }
    }

    fs::create_dir_all(out).with_context(|| format!("cannot create {}", out.display()))?;
    for (destination, source) in &sources {
        let target = join_slash(out, destination);
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
        }
        fscopy::clone_or_copy(source, &target).with_context(|| format!("cannot copy {} to {}", source.display(), target.display()))?;
    }
    Ok(())
}

/// Writes `platform-build.txt` of `intellij.marketplace` into `out`, as `marketplacePlugin()` of
/// `UltimateRepositoryModules.kt` writes it: `<since>\n<until>` without a trailing line end.
pub(crate) fn write_marketplace_platform_build(out: &Path, build_number: &str, eap: bool) -> Result<()> {
    let range = if eap {
        CompatibleBuildRange::RestrictedToSameRelease
    } else {
        CompatibleBuildRange::NewerWithSameBaseline
    };
    let (since_build, until_build) = compatible_platform_version_range(range, build_number);
    fs::create_dir_all(out).with_context(|| format!("cannot create {}", out.display()))?;
    let target = out.join("platform-build.txt");
    fs::write(&target, format!("{since_build}\n{until_build}")).with_context(|| format!("cannot write {}", target.display()))
}

#[cfg(test)]
mod tests;
