//! The garbage collection of a root, off the launch path.
//!
//! A materialize that built a generation, or that finds the last collection older than a day, starts `dev-home gc` as
//! a detached child from a copy of the tool in `<root>/bin`. So a long collection never holds a Bazel output.
//!
//! The collection keeps each generation that a process holds. It deletes index 0 of a checkout that no start used in 7
//! days. It deletes a higher index, a generation of the old form `<fingerprint>-<home prefix>` and a generation of a
//! checkout that is gone, when no start used it in a day. It renames each to `.trash-<n>` under the exclusive
//! lock, and deletes it after. A collection that stops part way leaves the trash, and the next one deletes it. Last, it
//! deletes each blob that no generation links, and the key lock of a key without a generation.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{self, Command, Stdio};
use std::time::{Duration, SystemTime};

use anyhow::{Context as _, Result};

use crate::generation::{COMPLETE_FILE, GENERATIONS_DIR, TRASH_PREFIX, USED_FILE, WORKSPACE_FILE, parse_name};
use crate::holders;
use crate::lock::{KEY_LOCK_SUFFIX, StoreLock};
use crate::store::{STORE_DIR, TEMPORARY_PREFIX, create_temporary, link_count};

/// The stamp of the last collection in the root.
pub(crate) const STAMP_FILE: &str = "gc.stamp";
/// The directory of the tool copies in the root.
pub(crate) const BIN_DIR: &str = "bin";

/// The policy of one collection.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Policy {
    /// Index 0 of a checkout that exists stays for this age after its last use.
    pub(crate) keep_age: Duration,
    /// Each other generation stays for this age after its last use.
    pub(crate) spare_age: Duration,
    /// A temporary file or directory older than this age is garbage.
    pub(crate) temporary_age: Duration,
    /// The longest wait for the exclusive lock.
    pub(crate) lock_wait: Duration,
}

impl Policy {
    pub(crate) const DEFAULT: Self = Self {
        keep_age: Duration::from_hours(7 * 24),
        spare_age: Duration::from_hours(24),
        temporary_age: Duration::from_hours(1),
        lock_wait: Duration::from_secs(30),
    };
}

/// What one collection did.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub(crate) struct Report {
    pub(crate) deleted_generations: Vec<String>,
    pub(crate) held_generations: Vec<String>,
    pub(crate) deleted_blobs: usize,
    /// Whether a materialize held the lock for the whole wait.
    pub(crate) busy: bool,
}

/// Whether a materialize starts a collection: after it built a generation, or a day after the last collection.
pub(crate) fn is_due(root: &Path, built: bool) -> bool {
    built
        || fs::metadata(root.join(STAMP_FILE))
            .and_then(|metadata| metadata.modified())
            .map_or(true, |modified| modified.elapsed().is_ok_and(|age| age > Duration::from_hours(24)))
}

/// Starts `dev-home gc` as a detached child from a copy of this tool, and does not wait. A failure only skips the
/// collection, because the launch does not need it.
pub(crate) fn start_detached(root: &Path) {
    let Ok(tool) = tool_copy(root) else {
        return;
    };
    let mut command = Command::new(tool);
    command
        .arg("gc")
        .arg(format!("--root={}", root.display()))
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    detach(&mut command);
    let _ = command.spawn();
}

#[cfg(unix)]
fn detach(command: &mut Command) {
    use std::os::unix::process::CommandExt as _;
    // A group of its own: a Ctrl-C in the terminal of the launch does not reach the collection.
    command.process_group(0);
}

#[cfg(windows)]
fn detach(command: &mut Command) {
    use std::os::windows::process::CommandExt as _;
    const DETACHED_PROCESS: u32 = 0x0000_0008;
    const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;
    command.creation_flags(DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP);
}

/// The copy of this tool in `<root>/bin`, named by its hash. The function writes it once.
fn tool_copy(root: &Path) -> Result<PathBuf> {
    let current = std::env::current_exe().context("cannot find the tool")?;
    let hash = xxh3::hash_file(&current).with_context(|| format!("cannot read {}", current.display()))?;
    let directory = root.join(BIN_DIR);
    fs::create_dir_all(&directory).with_context(|| format!("cannot create {}", directory.display()))?;
    let copy = directory.join(format!("dev-home-{hash:016x}{}", std::env::consts::EXE_SUFFIX));
    if !copy.exists() {
        let temporary = create_temporary(&directory, "dev-home", |temporary| fscopy::clone_or_copy(&current, temporary))
            .with_context(|| format!("cannot copy {}", current.display()))?;
        if fs::rename(&temporary, &copy).is_err() {
            let _ = fs::remove_file(&temporary);
        }
    }
    Ok(copy)
}

/// One complete generation and its use.
struct Candidate {
    path: PathBuf,
    name: String,
    used: SystemTime,
}

/// Runs one collection of `root`.
pub(crate) fn collect(root: &Path, policy: &Policy) -> Result<Report> {
    let mut report = Report::default();
    let stamp = root.join(STAMP_FILE);
    fs::write(&stamp, "").with_context(|| format!("cannot write {}", stamp.display()))?;
    let generations = root.join(GENERATIONS_DIR);
    let mut candidates = Vec::new();
    let mut trash = Vec::new();
    let now = SystemTime::now();
    if let Ok(entries) = fs::read_dir(&generations) {
        for entry in entries.flatten() {
            let path = entry.path();
            let name = entry.file_name().to_string_lossy().into_owned();
            if name.starts_with(TRASH_PREFIX) {
                trash.push(path);
            } else if name.contains(TEMPORARY_PREFIX) {
                if is_older(&path, policy.temporary_age) {
                    trash.push(path);
                }
            } else if path.join(COMPLETE_FILE).exists() {
                let used = modified(&path.join(USED_FILE))
                    .or_else(|| modified(&path.join(COMPLETE_FILE)))
                    .unwrap_or(SystemTime::UNIX_EPOCH);
                if is_garbage(&path, &name, used, now, policy) {
                    candidates.push(Candidate { path, name, used });
                }
            }
        }
    }
    for path in trash {
        let _ = fs::remove_dir_all(&path);
    }

    let mut counter = 0;
    for candidate in &candidates {
        if holders::is_held(&candidate.path) {
            report.held_generations.push(candidate.name.clone());
            continue;
        }
        let Some(lock) = StoreLock::exclusive(root, policy.lock_wait)? else {
            report.busy = true;
            return Ok(report);
        };
        // A start can have used the generation since the scan.
        let used = modified(&candidate.path.join(USED_FILE)).unwrap_or(SystemTime::UNIX_EPOCH);
        if used > candidate.used {
            continue;
        }
        counter += 1;
        let target = generations.join(format!("{TRASH_PREFIX}gc-{}-{counter}", process::id()));
        // On Windows the rename fails while a process holds a file of the generation.
        let renamed = fs::rename(&candidate.path, &target).is_ok();
        drop(lock);
        if renamed {
            let _ = fs::remove_dir_all(&target);
            report.deleted_generations.push(candidate.name.clone());
        } else {
            report.held_generations.push(candidate.name.clone());
        }
    }

    let Some(lock) = StoreLock::exclusive(root, policy.lock_wait)? else {
        report.busy = true;
        return Ok(report);
    };
    if let Ok(entries) = fs::read_dir(root.join(STORE_DIR)) {
        for entry in entries.flatten() {
            let path = entry.path();
            let name = entry.file_name().to_string_lossy().into_owned();
            let garbage = if name.starts_with(TEMPORARY_PREFIX) {
                is_older(&path, policy.temporary_age)
            } else {
                link_count(&path).is_ok_and(|count| count <= 1)
            };
            if garbage && fs::remove_file(&path).is_ok() {
                report.deleted_blobs += 1;
            }
        }
    }
    delete_unused_key_locks(&generations);
    drop(lock);
    Ok(report)
}

/// Whether the collection deletes the complete generation `name` that a start used at `used`. Index 0 of a checkout
/// that exists stays for `keep_age`. Each other generation stays for `spare_age`: a higher index, the old form
/// `<fingerprint>-<home prefix>` of an older writer, and a generation of a checkout that is gone or on a volume that is
/// not mounted.
fn is_garbage(path: &Path, name: &str, used: SystemTime, now: SystemTime, policy: &Policy) -> bool {
    let stays_long = parse_name(name).is_some_and(|(_, index)| index == 0)
        && fs::read(path.join(WORKSPACE_FILE))
            .ok()
            .and_then(|bytes| String::from_utf8(bytes).ok())
            .is_some_and(|workspace| Path::new(&workspace).is_dir());
    let age = if stays_long { policy.keep_age } else { policy.spare_age };
    now.duration_since(used).is_ok_and(|elapsed| elapsed > age)
}

/// Deletes each key lock `<key>.lock` without a generation of the key. The caller holds the exclusive store lock, so
/// no start has a key lock file open.
fn delete_unused_key_locks(generations: &Path) {
    let Ok(entries) = fs::read_dir(generations) else {
        return;
    };
    let mut keys = HashSet::new();
    let mut locks = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        if let Some(key) = name.strip_suffix(KEY_LOCK_SUFFIX) {
            locks.push((key.to_owned(), entry.path()));
        } else if let Some((key, _)) = parse_name(&name) {
            keys.insert(key.to_owned());
        }
    }
    for (key, path) in locks {
        if !keys.contains(&key) {
            let _ = fs::remove_file(&path);
        }
    }
}

fn modified(path: &Path) -> Option<SystemTime> {
    fs::symlink_metadata(path).and_then(|metadata| metadata.modified()).ok()
}

fn is_older(path: &Path, age: Duration) -> bool {
    modified(path).is_some_and(|modified| modified.elapsed().is_ok_and(|elapsed| elapsed > age))
}

#[cfg(test)]
mod tests;
