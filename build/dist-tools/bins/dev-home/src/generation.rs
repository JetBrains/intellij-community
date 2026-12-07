//! The generation: `<root>/g/<key>-<index>/`, a home of hard links into the store.
//!
//! The key is the hash of the checkout and the target, so the home of a target keeps its path from build to build. A
//! tool that keys a rule on the path of a program, such as the Windows firewall, then asks once. `.complete` holds the
//! fingerprint of the content. A start with a new fingerprint builds the new content in a temporary directory and
//! renames it into the lowest index that no process holds. Each start touches `.used`, which the garbage collection
//! reads.

use std::collections::{BTreeSet, HashSet};
use std::fs;
use std::io::{self, Write as _};
use std::path::{Path, PathBuf};
use std::process;
use std::sync::atomic::{AtomicU64, Ordering};
use std::thread;
use std::time::{Duration, SystemTime};

use anyhow::{Context as _, Result, bail};
use component::layout::{LocalLayout, read_layout};
use rayon::prelude::*;

use crate::holders;
use crate::lock::{KeyLock, StoreLock};
use crate::spec::HomeSpec;
use crate::store::{BlobSource, Store, create_temporary};

/// The name of the generation directory in the root.
pub(crate) const GENERATIONS_DIR: &str = "g";
/// The marker of a complete generation. Its text is the fingerprint of the content.
pub(crate) const COMPLETE_FILE: &str = ".complete";
/// The file that each start touches.
pub(crate) const USED_FILE: &str = ".used";
/// The file that names the checkout of the generation.
pub(crate) const WORKSPACE_FILE: &str = ".workspace";
/// The prefix of a generation that a start or the garbage collection moved away.
pub(crate) const TRASH_PREFIX: &str = ".trash-";

/// A start does not replace a generation that a start used within this time, because its launcher can still be on the
/// way to open the files.
pub(crate) const REPLACE_GRACE: Duration = Duration::from_secs(15);

/// The runtime module repository of a home, and the property that names it.
const RUNTIME_MODULE_REPOSITORY_FILE: &str = "modules/module-descriptors.dat";
const RUNTIME_MODULE_REPOSITORY_PROPERTY: &str = "-Dintellij.platform.runtime.repository.path=";

/// The longest path that the native launcher and the IDE can open on Windows without the long-path prefix.
const WINDOWS_PATH_LIMIT: usize = 259;

static TRASH_COUNTER: AtomicU64 = AtomicU64::new(0);

/// A materialized home of a launch target.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Materialized {
    pub(crate) home: PathBuf,
    pub(crate) launcher: PathBuf,
    pub(crate) vm_options_file: PathBuf,
    pub(crate) vm_options_variable: String,
    /// Whether this call built the generation. Then the store can hold garbage.
    pub(crate) built: bool,
}

/// Materializes the home of `spec` below `root`.
pub(crate) fn materialize(spec: &HomeSpec, root: &Path, store: &Store) -> Result<Materialized> {
    materialize_with_grace(spec, root, store, REPLACE_GRACE)
}

/// Materializes the home of `spec` below `root`, and replaces no generation that a start used within `grace`.
pub(crate) fn materialize_with_grace(spec: &HomeSpec, root: &Path, store: &Store, grace: Duration) -> Result<Materialized> {
    let fingerprint = read_fingerprint(spec)?;
    let key = generation_key(spec);
    let generations = root.join(GENERATIONS_DIR);
    fs::create_dir_all(&generations).with_context(|| format!("cannot create {}", generations.display()))?;
    let store_lock = StoreLock::shared(root)?;
    let key_lock = KeyLock::exclusive(&generations, &key)?;
    let (generation, built) = match find(&generations, &key, &fingerprint) {
        Some(generation) => (generation, false),
        None => (build(spec, store, &generations, &key, &fingerprint, grace)?, true),
    };
    mark_used(&generation)?;
    let home = home_of(&generation, &spec.home_prefix);
    let vm_options_file = write_vm_options(spec, &generation, &home)?;
    drop(key_lock);
    drop(store_lock);
    Ok(Materialized {
        launcher: home.join(&spec.launcher),
        home,
        vm_options_file,
        vm_options_variable: spec.vm_options_variable.clone(),
        built,
    })
}

/// The key of the generations of a checkout and a target: the base-36 xxh3 of the checkout root, a zero byte and the
/// label. It has at most 13 characters of `0-9a-z`, so NTFS, which ignores the case, tells two keys apart.
pub(crate) fn generation_key(spec: &HomeSpec) -> String {
    let mut bytes = spec.workspace.as_os_str().as_encoded_bytes().to_vec();
    bytes.push(0);
    bytes.extend_from_slice(spec.target.as_bytes());
    xxh3::base36(xxh3::hash_bytes(&bytes).cast_unsigned())
}

/// The key and the index of the generation name `<key>-<index>`, or `None` for another name.
pub(crate) fn parse_name(name: &str) -> Option<(&str, u32)> {
    let (key, index) = name.rsplit_once('-')?;
    let is_key = !key.is_empty() && key.bytes().all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit());
    let is_index = !index.is_empty() && index.bytes().all(|byte| byte.is_ascii_digit());
    if is_key && is_index {
        Some((key, index.parse().ok()?))
    } else {
        None
    }
}

/// The fingerprint of the local launch, the text of the fingerprint file.
fn read_fingerprint(spec: &HomeSpec) -> Result<String> {
    let text = fs::read_to_string(&spec.fingerprint).with_context(|| format!("cannot read {}", spec.fingerprint.display()))?;
    let fingerprint = text.trim();
    if fingerprint.is_empty()
        || !fingerprint
            .bytes()
            .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b':')
    {
        bail!("{} holds no fingerprint: {fingerprint:?}", spec.fingerprint.display());
    }
    Ok(fingerprint.to_owned())
}

/// The generations of `key`, by index.
fn generations_of(generations: &Path, key: &str) -> Vec<PathBuf> {
    let Ok(entries) = fs::read_dir(generations) else {
        return Vec::new();
    };
    let mut found: Vec<(u32, PathBuf)> = entries
        .flatten()
        .filter_map(|entry| {
            let name = entry.file_name();
            let (entry_key, index) = parse_name(name.to_str()?)?;
            (entry_key == key).then(|| (index, entry.path()))
        })
        .collect();
    found.sort_unstable();
    found.into_iter().map(|(_, path)| path).collect()
}

/// The generation of `key` whose content has `fingerprint`.
fn find(generations: &Path, key: &str, fingerprint: &str) -> Option<PathBuf> {
    generations_of(generations, key)
        .into_iter()
        .find(|generation| fs::read_to_string(generation.join(COMPLETE_FILE)).is_ok_and(|text| text.trim() == fingerprint))
}

fn home_of(generation: &Path, prefix: &str) -> PathBuf {
    if prefix.is_empty() {
        generation.to_path_buf()
    } else {
        generation.join(prefix)
    }
}

/// The lowest index of `key` that is free, or that this function frees. It moves away a generation that no process
/// holds and that no start used within `grace`. With `probe_only` it moves nothing, and names the index that a later
/// call most likely frees.
fn free_place(generations: &Path, key: &str, grace: Duration, probe_only: bool) -> PathBuf {
    let mut index = 0u32;
    loop {
        let place = generations.join(format!("{key}-{index}"));
        if fs::symlink_metadata(&place).is_err() {
            return place;
        }
        if !is_busy(&place, grace) && (probe_only || move_to_trash(&place, generations)) {
            return place;
        }
        index += 1;
    }
}

/// Whether a start used `generation` within `grace`, or a process holds a file of it.
fn is_busy(generation: &Path, grace: Duration) -> bool {
    let recent = fs::metadata(generation.join(USED_FILE))
        .and_then(|metadata| metadata.modified())
        .is_ok_and(|used| used.elapsed().map_or(true, |age| age < grace));
    recent || holders::is_held(generation)
}

/// Renames `generation` to `.trash-<process id>-<n>`, which the garbage collection deletes. On Windows the rename fails
/// while a process holds a file of the generation.
fn move_to_trash(generation: &Path, generations: &Path) -> bool {
    let trash = loop {
        let trash = generations.join(format!(
            "{TRASH_PREFIX}{}-{}",
            process::id(),
            TRASH_COUNTER.fetch_add(1, Ordering::Relaxed)
        ));
        if fs::symlink_metadata(&trash).is_err() {
            break trash;
        }
    };
    rename_with_retry(generation, &trash).is_ok()
}

/// Renames `from` to `to`. A virus scanner on Windows can hold a new file for a moment, so a failed rename tries twice
/// more.
fn rename_with_retry(from: &Path, to: &Path) -> io::Result<()> {
    let mut result = fs::rename(from, to);
    for _ in 0..2 {
        if result.is_ok() {
            break;
        }
        thread::sleep(Duration::from_millis(100));
        result = fs::rename(from, to);
    }
    result
}

/// One file of the new generation.
struct FileJob<'a> {
    destination: PathBuf,
    source: PathBuf,
    hash: Option<i64>,
    mode: u32,
    path: &'a str,
}

/// Builds the content of `fingerprint` in a temporary directory and renames it into the free place of `key`. The old
/// content leaves its place only after the build, so a failed build keeps it.
fn build(spec: &HomeSpec, store: &Store, generations: &Path, key: &str, fingerprint: &str, grace: Duration) -> Result<PathBuf> {
    let layout = read_layout(&spec.layout)?;
    let expected = free_place(generations, key, grace, true);
    check_paths(spec, &layout, &home_of(&expected, &spec.home_prefix))?;
    let staging = create_temporary(generations, key, |staging| fs::create_dir(staging))
        .with_context(|| format!("cannot create the staging directory of {}", expected.display()))?;
    let result = fill(spec, store, &layout, &staging, fingerprint).and_then(|()| {
        let generation = free_place(generations, key, grace, false);
        if generation != expected {
            check_paths(spec, &layout, &home_of(&generation, &spec.home_prefix))?;
        }
        rename_with_retry(&staging, &generation)
            .with_context(|| format!("cannot rename {} to {}", staging.display(), generation.display()))?;
        Ok(generation)
    });
    if result.is_err() {
        let _ = fs::remove_dir_all(&staging);
    }
    result
}

/// Refuses a home at `home` with a path that Windows cannot open.
fn check_paths(spec: &HomeSpec, layout: &LocalLayout, home: &Path) -> Result<()> {
    let limit = cfg!(windows).then_some(WINDOWS_PATH_LIMIT);
    for path in layout
        .files
        .iter()
        .map(|file| file.path.as_str())
        .chain(spec.files.keys().map(String::as_str))
    {
        check_path_length(&home.join(path), limit)?;
    }
    Ok(())
}

fn fill(spec: &HomeSpec, store: &Store, layout: &LocalLayout, staging: &Path, fingerprint: &str) -> Result<()> {
    let home = home_of(staging, &spec.home_prefix);
    let mut directories = BTreeSet::new();
    directories.insert(home.clone());
    let mut listed = HashSet::new();
    let mut jobs = Vec::new();
    let mut symlinks = Vec::new();
    let mut modes = Vec::new();
    for file in &layout.files {
        distpath::validate_path(&file.path).with_context(|| format!("the layout {} names {:?}", spec.layout.display(), file.path))?;
        listed.insert(file.path.as_str());
        let destination = home.join(&file.path);
        if file.is_directory() {
            directories.insert(destination.clone());
            if let Some(mode) = file.mode {
                modes.push((destination, mode));
            }
            continue;
        }
        add_parents(&mut directories, &home, &destination);
        if let Some(target) = &file.symlink_target {
            symlinks.push((destination, target.as_str()));
            continue;
        }
        if file.runfile.is_none() {
            bail!(
                "the layout {} names neither a runfile nor a link for {}",
                spec.layout.display(),
                file.path
            );
        }
        let Some(hash) = file.hash else {
            bail!(
                "the layout {} has no hash for {}. Build the target again",
                spec.layout.display(),
                file.path
            );
        };
        jobs.push(FileJob {
            source: spec.source(&file.path, file.runfile.as_deref())?,
            destination,
            hash: Some(hash),
            mode: file.mode.unwrap_or_else(|| fscopy::conventional_mode(file.executable)),
            path: &file.path,
        });
    }
    // A file of the spec that the layout does not list is a metadata file, such as `fingerprint.txt`.
    for (path, source) in &spec.files {
        if listed.contains(path.as_str()) {
            continue;
        }
        let destination = home.join(path);
        add_parents(&mut directories, &home, &destination);
        jobs.push(FileJob {
            destination,
            source: source.clone(),
            hash: None,
            mode: fscopy::conventional_mode(false),
            path,
        });
    }
    for directory in &directories {
        fs::create_dir_all(directory).with_context(|| format!("cannot create {}", directory.display()))?;
    }
    jobs.par_iter().try_for_each(|job| {
        store
            .link(
                &BlobSource {
                    source: &job.source,
                    hash: job.hash,
                    mode: job.mode,
                },
                &job.destination,
            )
            .with_context(|| format!("cannot place {}", job.path))
    })?;
    for (link, target) in symlinks {
        let target_is_directory = link.parent().is_some_and(|parent| parent.join(target).is_dir());
        fscopy::symlink(Path::new(target), &link, target_is_directory).with_context(|| {
            if cfg!(windows) {
                format!(
                    "cannot create the link {}. Windows creates a link only with Developer Mode on",
                    link.display()
                )
            } else {
                format!("cannot create the link {}", link.display())
            }
        })?;
    }
    // The modes of the directories come last, so a mode without the write bit does not stop the links.
    for (directory, mode) in modes.iter().rev() {
        fscopy::set_mode(directory, *mode).with_context(|| format!("cannot set the mode of {}", directory.display()))?;
    }
    let workspace = staging.join(WORKSPACE_FILE);
    fs::write(&workspace, spec.workspace.as_os_str().as_encoded_bytes())
        .with_context(|| format!("cannot write {}", workspace.display()))?;
    let complete = staging.join(COMPLETE_FILE);
    fs::write(&complete, fingerprint).with_context(|| format!("cannot write {}", complete.display()))
}

fn add_parents(directories: &mut BTreeSet<PathBuf>, home: &Path, destination: &Path) {
    let mut parent = destination.parent();
    while let Some(directory) = parent {
        if directory == home || !directories.insert(directory.to_path_buf()) {
            break;
        }
        parent = directory.parent();
    }
}

/// Refuses a path longer than `limit`, which is `Some` only on Windows.
pub(crate) fn check_path_length(path: &Path, limit: Option<usize>) -> Result<()> {
    if let Some(limit) = limit {
        let length = path.as_os_str().len();
        if length > limit {
            bail!(
                "the home path {} has {length} characters, more than {limit}. Set INTELLIJ_DEV_HOME_ROOT to a shorter directory",
                path.display()
            );
        }
    }
    Ok(())
}

/// Touches `.used` of the generation.
fn mark_used(generation: &Path) -> Result<()> {
    let file = generation.join(USED_FILE);
    fs::File::options()
        .write(true)
        .create(true)
        .truncate(false)
        .open(&file)
        .and_then(|used| used.set_modified(SystemTime::now()))
        .with_context(|| format!("cannot touch {}", file.display()))
}

/// Writes the vmoptions file of the generation, `vmoptions-<hash of the text>`, once, and returns its path.
///
/// The text is the vmoptions file of the target, and with `runtimeModuleRepository` the property that names the
/// runtime module repository of the home. The name is the content, because the flags of a target can change without a
/// change of the fingerprint.
fn write_vm_options(spec: &HomeSpec, generation: &Path, home: &Path) -> Result<PathBuf> {
    let mut text = fs::read_to_string(&spec.vm_options).with_context(|| format!("cannot read {}", spec.vm_options.display()))?;
    if spec.runtime_module_repository {
        let repository = home.join(RUNTIME_MODULE_REPOSITORY_FILE);
        if !repository.is_file() {
            bail!("the target asks for the runtime module repository, and the home has no {RUNTIME_MODULE_REPOSITORY_FILE}");
        }
        if !text.is_empty() && !text.ends_with('\n') {
            text.push('\n');
        }
        text.push_str(RUNTIME_MODULE_REPOSITORY_PROPERTY);
        text.push_str(&repository.display().to_string());
        text.push('\n');
    }
    let file = generation.join(format!("vmoptions-{:016x}", xxh3::hash_bytes(text.as_bytes())));
    if file.exists() {
        return Ok(file);
    }
    let temporary = create_temporary(generation, "vmoptions", |temporary| {
        fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(temporary)?
            .write_all(text.as_bytes())
    })
    .with_context(|| format!("cannot write the vmoptions file of {}", generation.display()))?;
    let result = match fs::hard_link(&temporary, &file) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == io::ErrorKind::AlreadyExists => Ok(()),
        Err(error) => Err(error).with_context(|| format!("cannot publish {}", file.display())),
    };
    let _ = fs::remove_file(&temporary);
    result.map(|()| file)
}

#[cfg(test)]
mod tests;
