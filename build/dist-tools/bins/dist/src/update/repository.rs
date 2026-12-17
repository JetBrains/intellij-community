// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The repository of the updater in its place: the rename that replaces the old repository, the refusal of a directory
//! that is not a repository, and the names of the temporary siblings. [`crate::plugin_repository`] writes the files.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};

use pluginrepo::plugin_repository::{PLUGINS_XML, PoolFiles, fill_repository};

/// The file that Finder writes into a directory that a user opens. A repository can hold it.
const FINDER_METADATA: &str = ".DS_Store";

/// Writes the repository: the zip of each pool and `plugins.xml`, and returns the path of `plugins.xml`.
///
/// The files go into `<repository>.update-ide-tmp-<pid>` first. Then the old repository goes away, and a rename puts the new one
/// in its place. So the IDE never reads a repository that is half written. A rename over a directory fails on Windows,
/// so the old one goes first. A temporary directory of an earlier run goes away first too. The function refuses an
/// old directory that [`check_old_repository`] refuses.
pub(crate) fn write_repository(repository: &Path, pools: &[PoolFiles], build_number: &str) -> Result<PathBuf> {
    check_old_repository(repository)?;
    let temporary = suffixed(repository, &format!(".update-ide-tmp-{}", std::process::id()));
    remove_leftovers(repository, ".update-ide-tmp-")?;
    fs::create_dir_all(&temporary).with_context(|| format!("cannot create {}", temporary.display()))?;
    let result = fill_repository(&temporary, pools, build_number);
    if let Err(error) = result {
        let _ = fs::remove_dir_all(&temporary);
        return Err(error);
    }
    if fs::symlink_metadata(repository).is_ok() {
        fs::remove_dir_all(repository).with_context(|| format!("cannot remove the old repository {}", repository.display()))?;
    }
    fs::rename(&temporary, repository).with_context(|| format!("cannot rename {} to {}", temporary.display(), repository.display()))?;
    Ok(repository.join(PLUGINS_XML))
}

/// Refuses an existing `repository` that is not a directory, or that holds an entry other than `plugins.xml`, a `.zip`
/// file and `.DS_Store` of Finder. The updater removes the old repository, so a wrong `--repository` must not remove other files.
pub(crate) fn check_old_repository(repository: &Path) -> Result<()> {
    let entries = match fs::read_dir(repository) {
        Ok(entries) => entries,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(error).with_context(|| format!("{} is not a plugin repository", repository.display())),
    };
    for entry in entries {
        let entry = entry.with_context(|| format!("cannot list {}", repository.display()))?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let is_file = entry.file_type().is_ok_and(|kind| kind.is_file());
        if !is_file || (name != PLUGINS_XML && name != FINDER_METADATA && !name.ends_with(".zip")) {
            bail!(
                "{} holds {name}, which is not a file of a plugin repository. Remove it, or name another --repository",
                repository.display()
            );
        }
    }
    Ok(())
}

/// Returns `<path><suffix>`, a sibling of `path`.
pub(crate) fn suffixed(path: &Path, suffix: &str) -> PathBuf {
    let mut name = path.file_name().map_or_default(std::ffi::OsStr::to_os_string);
    name.push(suffix);
    path.with_file_name(name)
}

/// Removes each sibling of `path` whose name is the name of `path`, then `marker`, then a process id.
pub(crate) fn remove_leftovers(path: &Path, marker: &str) -> Result<()> {
    let (Some(parent), Some(name)) = (path.parent(), path.file_name()) else {
        return Ok(());
    };
    let prefix = format!("{}{marker}", name.to_string_lossy());
    let entries = match fs::read_dir(parent) {
        Ok(entries) => entries,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
        Err(error) => return Err(error).with_context(|| format!("cannot list {}", parent.display())),
    };
    for entry in entries {
        let entry = entry.with_context(|| format!("cannot list {}", parent.display()))?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let is_leftover = name
            .strip_prefix(&prefix)
            .is_some_and(|pid| !pid.is_empty() && pid.bytes().all(|byte| byte.is_ascii_digit()));
        if is_leftover {
            let leftover = entry.path();
            let removed = if entry.file_type().is_ok_and(|kind| kind.is_dir()) {
                fs::remove_dir_all(&leftover)
            } else {
                fs::remove_file(&leftover)
            };
            removed.with_context(|| format!("cannot remove {}, a leftover of an earlier run", leftover.display()))?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests;
