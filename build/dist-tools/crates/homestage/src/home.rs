// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The copy of an export home with the modes and the links of its local layout.
//!
//! Bazel makes every file of an export read-only. The local layout of the local launch states the real mode of each file
//! and directory, and the target of each link. [`plan_home`] checks the export against the layout, and [`copy_plan`]
//! writes the copy. The updater stages an IDE home with them, and [`stage_home`] writes the home of an installer.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::thread;

use anyhow::{Context as _, Result, anyhow, bail};
use component::layout::{
    CORE_CLASSPATH_FILE, FINGERPRINT_FILE, LocalLayout, LocalLayoutFile, ResolvedLayout, ResolvedLayoutEntry, read_layout,
};
use walkdir::WalkDir;

use crate::join_slash;

/// The mode of a file that the composer writes beside the layout, such as `fingerprint.txt`.
const METADATA_MODE: u32 = 0o644;
/// The mode of a directory that the layout states no mode for.
const DIRECTORY_MODE: u32 = 0o755;

/// The path of the home in a macOS export and in the local launch of a macOS distribution.
const MACOS_HOME_PREFIX: &str = "Contents";

/// What the copy does with the metadata files of the layout, the files that the composer writes beside it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Metadata {
    /// Copies each metadata file with the mode `0644`.
    Copy,
    /// Leaves out `core-classpath.txt` and `fingerprint.txt` at the root of the home, and copies each other metadata file
    /// with the mode `0644`. Only a dev launch and the updater read the two files, so an installer holds neither.
    LeaveOutDev,
}

impl Metadata {
    fn copies(self, path: &str) -> bool {
        match self {
            Self::Copy => true,
            Self::LeaveOutDev => path != CORE_CLASSPATH_FILE && path != FINGERPRINT_FILE,
        }
    }
}

/// How the export shows its files to the plan.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExportLinks {
    /// The export as the composer writes it: each link is a link of the layout.
    Written,
    /// The export as a sandbox stages it: each file is a link to the file, a link to a directory can appear as a
    /// directory of staged entries, and an empty directory of a tree artifact can be omitted by the sandbox. A link at a
    /// file path or at a metadata path of the layout is that file, a directory at a link path of the layout is that link
    /// without its staged subtree, an omitted layout directory is kept in the plan with its missing parent directories,
    /// and each other link is a link of the layout.
    Staged,
}

/// One file of the export to copy.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CopyJob {
    pub path: String,
    pub mode: u32,
}

/// One file of a resolved layout with its source path on disk and its Unix mode.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolvedFileJob {
    pub path: String,
    pub source: PathBuf,
    pub mode: u32,
}

/// What a home built from a resolved layout holds: explicit and implicit directories, source-backed files, and links.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct ResolvedHomePlan {
    /// Each directory with its mode, in path order (parents first).
    pub directories: Vec<(String, u32)>,
    pub files: Vec<ResolvedFileJob>,
    /// Each link with its target, in path order.
    pub links: Vec<(String, String)>,
}

/// What the copy of the home holds, from the walk of the export and the layout.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct HomePlan {
    /// Each directory with its mode, parents first.
    pub directories: Vec<(String, u32)>,
    pub files: Vec<CopyJob>,
    /// Each link with its target, from the layout.
    pub links: Vec<(String, String)>,
}

/// Returns the home in the export `dist`. `prefix` is the path of the home in the export: `Contents` for macOS, and empty
/// elsewhere. The function refuses an export that holds another entry beside a non-empty prefix, and an export that
/// holds only `Contents` for an empty prefix.
pub fn export_home(dist: &Path, prefix: &str) -> Result<PathBuf> {
    let mut names: Vec<String> = fs::read_dir(dist)
        .with_context(|| format!("cannot list {}", dist.display()))?
        .map(|entry| entry.map(|entry| entry.file_name().to_string_lossy().into_owned()))
        .collect::<Result<_, _>>()
        .with_context(|| format!("cannot list {}", dist.display()))?;
    names.sort();
    if !prefix.is_empty() && names != [prefix] {
        bail!("the export {} holds {names:?}, not only {prefix}", dist.display());
    }
    if prefix.is_empty() && names == [MACOS_HOME_PREFIX] {
        bail!(
            "the export {} holds only {MACOS_HOME_PREFIX}, so it is a macOS export, and the layout is not a macOS layout",
            dist.display()
        );
    }
    Ok(join_slash(dist, prefix))
}

/// Returns the path of the home in the export of a layout file: `Contents` when the layout is
/// `<name>_launch.metadata/Contents/local-layout.json` of a macOS distribution, and empty elsewhere.
pub fn layout_home_prefix(layout_file: &Path) -> &'static str {
    let directory = layout_file.parent().and_then(Path::file_name);
    if directory.is_some_and(|name| name == MACOS_HOME_PREFIX) {
        MACOS_HOME_PREFIX
    } else {
        ""
    }
}

/// Plans the copy of the export home with the modes of the layout.
///
/// A file of the layout gets its mode, or the conventional mode of its executable flag. A metadata file of the layout
/// gets `0644`, or stays out by `metadata`. A directory gets its mode in the layout, or `0755`. A link gets its target in
/// the layout, and `links` tells which links of the export are links. The plan refuses a layout path that the export does
/// not have, and an export entry that the layout does not state.
pub fn plan_home(export_home: &Path, layout: &LocalLayout, metadata: Metadata, links: ExportLinks) -> Result<HomePlan> {
    let listed: BTreeMap<&str, &LocalLayoutFile> = layout.files.iter().map(|file| (file.path.as_str(), file)).collect();
    let missing: Vec<&str> = layout
        .files
        .iter()
        .filter(|file| !(links == ExportLinks::Staged && file.is_directory()))
        .map(|file| file.path.as_str())
        .chain(layout.metadata.iter().map(String::as_str))
        .filter(|path| fs::symlink_metadata(join_slash(export_home, path)).is_err())
        .collect();
    if !missing.is_empty() {
        bail!(
            "the export {} does not have {} path(s) of the layout: {}",
            export_home.display(),
            missing.len(),
            missing.iter().take(10).copied().collect::<Vec<_>>().join(", ")
        );
    }
    let mut plan = HomePlan::default();
    let mut entries = WalkDir::new(export_home).min_depth(1).sort_by_file_name().into_iter();
    while let Some(entry) = entries.next() {
        let entry = entry.with_context(|| format!("cannot walk {}", export_home.display()))?;
        let Some(path) = entry.path().strip_prefix(export_home).ok().and_then(distpath::slash_path) else {
            bail!("{} is not a UTF-8 path below {}", entry.path().display(), export_home.display());
        };
        let file_type = entry.file_type();
        let layout_file = listed.get(path.as_str()).copied();
        let staged_file = links == ExportLinks::Staged
            && (layout_file.is_some_and(|file| file.symlink_target.is_none() && !file.is_directory()) || layout.metadata.contains(&path));
        if file_type.is_dir() {
            if links == ExportLinks::Staged
                && let Some(target) = layout_file.and_then(|file| file.symlink_target.as_ref())
            {
                plan.links.push((path, target.clone()));
                entries.skip_current_dir();
                continue;
            }
            if layout_file.is_some_and(|file| !file.is_directory()) {
                bail!("the layout states {path} as no directory, and the export has a directory");
            }
            let mode = layout_file.and_then(|file| file.mode).unwrap_or(DIRECTORY_MODE);
            plan.directories.push((path, mode & 0o777));
        } else if file_type.is_symlink() && !staged_file {
            let Some(target) = layout_file.and_then(|file| file.symlink_target.clone()) else {
                bail!("the export has the link {path}, and the layout states no link there");
            };
            plan.links.push((path, target));
        } else if let Some(file) = layout_file {
            if file.runfile.is_none() || file.is_directory() {
                bail!("the layout states {path} as no file, and the export has a file");
            }
            let mode = file.mode.unwrap_or_else(|| fscopy::conventional_mode(file.executable));
            plan.files.push(CopyJob { path, mode: mode & 0o777 });
        } else if layout.metadata.contains(&path) {
            if metadata.copies(&path) {
                plan.files.push(CopyJob { path, mode: METADATA_MODE });
            }
        } else {
            bail!("the export has {path}, and the layout does not state it");
        }
    }
    if links == ExportLinks::Staged {
        let omitted_dirs: Vec<&LocalLayoutFile> = layout
            .files
            .iter()
            .filter(|file| file.is_directory() && fs::symlink_metadata(join_slash(export_home, &file.path)).is_err())
            .collect();
        if !omitted_dirs.is_empty() {
            let mut seen_dirs: BTreeSet<String> = plan.directories.iter().map(|(path, _)| path.clone()).collect();
            for file in omitted_dirs {
                for (index, _) in file.path.match_indices('/') {
                    let parent = &file.path[..index];
                    if seen_dirs.insert(parent.to_owned()) {
                        let mode = listed.get(parent).and_then(|entry| entry.mode).unwrap_or(DIRECTORY_MODE);
                        plan.directories.push((parent.to_owned(), mode & 0o777));
                    }
                }
                if seen_dirs.insert(file.path.clone()) {
                    let mode = file.mode.unwrap_or(DIRECTORY_MODE);
                    plan.directories.push((file.path.clone(), mode & 0o777));
                }
            }
            plan.directories.sort_by(|left, right| left.0.cmp(&right.0));
        }
    }
    Ok(plan)
}

/// Plans a home directly from a [`ResolvedLayout`] without walking an export directory.
///
/// Explicit directory modes win over the default `0755` for parent directories inferred from files and links.
/// Metadata entries respect `metadata` (for example, [`Metadata::LeaveOutDev`] omits `core-classpath.txt` and
/// `fingerprint.txt` while keeping `plugins/plugin-classpath.txt`).
pub fn plan_resolved_home(layout: &ResolvedLayout, metadata: Metadata) -> Result<ResolvedHomePlan> {
    let mut explicit_dirs: BTreeMap<String, u32> = BTreeMap::new();
    let mut implicit_dirs: BTreeSet<String> = BTreeSet::new();
    let mut seen_paths: BTreeSet<&str> = BTreeSet::new();
    let mut files = Vec::new();
    let mut links = Vec::new();

    for entry in &layout.entries {
        let path = entry.path();
        if !seen_paths.insert(path) {
            bail!("the resolved layout lists {path} more than once");
        }
        for (index, _) in path.match_indices('/') {
            implicit_dirs.insert(path[..index].to_owned());
        }
        match entry {
            ResolvedLayoutEntry::Directory { path, mode } => {
                explicit_dirs.insert(path.clone(), mode & 0o777);
            }
            ResolvedLayoutEntry::File {
                path,
                source,
                mode,
                metadata: is_metadata,
                ..
            } => {
                if *is_metadata && !metadata.copies(path) {
                    continue;
                }
                files.push(ResolvedFileJob {
                    path: path.clone(),
                    source: PathBuf::from(source),
                    mode: mode & 0o777,
                });
            }
            ResolvedLayoutEntry::Symlink { path, symlink_target } => {
                links.push((path.clone(), symlink_target.clone()));
            }
        }
    }

    for dir in implicit_dirs {
        explicit_dirs.entry(dir).or_insert(DIRECTORY_MODE);
    }
    files.sort_by(|left, right| left.path.cmp(&right.path));
    links.sort_by(|left, right| left.0.cmp(&right.0));

    Ok(ResolvedHomePlan {
        directories: explicit_dirs.into_iter().collect(),
        files,
        links,
    })
}

/// Copies the export home into `home`, which exists, by the plan.
pub fn copy_plan(export_home: &Path, plan: &HomePlan, home: &Path) -> Result<()> {
    for (path, _) in &plan.directories {
        let directory = join_slash(home, path);
        fs::create_dir_all(&directory).with_context(|| format!("cannot create {}", directory.display()))?;
    }
    copy_files_parallel(export_home, &plan.files, home)?;
    for (path, target) in &plan.links {
        let link = join_slash(home, path);
        let target_is_directory = fs::metadata(join_slash(export_home, path)).is_ok_and(|metadata| metadata.is_dir());
        fscopy::symlink(Path::new(target), &link, target_is_directory)
            .with_context(|| format!("cannot create the link {}", link.display()))?;
    }
    // The modes of the directories come last and deepest first, so a mode without the write bit does not stop a copy.
    for (path, mode) in plan.directories.iter().rev() {
        let directory = join_slash(home, path);
        fscopy::set_mode(&directory, *mode).with_context(|| format!("cannot set the mode of {}", directory.display()))?;
    }
    Ok(())
}

fn copy_files_parallel(export_home: &Path, files: &[CopyJob], home: &Path) -> Result<()> {
    let workers = thread::available_parallelism().map_or(4, usize::from).min(files.len());
    if workers <= 1 {
        for job in files {
            let source = join_slash(export_home, &job.path);
            let destination = join_slash(home, &job.path);
            fscopy::copy_with_mode(&source, &destination, false, Some(job.mode)).with_context(|| format!("cannot stage {}", job.path))?;
        }
        return Ok(());
    }
    let next = AtomicUsize::new(0);
    let failed = AtomicBool::new(false);
    let results: Vec<Result<()>> = thread::scope(|scope| {
        let mut handles = Vec::with_capacity(workers);
        for _ in 0..workers {
            let next = &next;
            let failed = &failed;
            handles.push(scope.spawn(move || {
                while !failed.load(Ordering::Relaxed) {
                    let index = next.fetch_add(1, Ordering::Relaxed);
                    let Some(job) = files.get(index) else {
                        break;
                    };
                    let source = join_slash(export_home, &job.path);
                    let destination = join_slash(home, &job.path);
                    if let Err(error) = fscopy::copy_with_mode(&source, &destination, false, Some(job.mode))
                        .with_context(|| format!("cannot stage {}", job.path))
                    {
                        failed.store(true, Ordering::Relaxed);
                        return Err(error);
                    }
                }
                Ok(())
            }));
        }
        handles
            .into_iter()
            .map(|handle| handle.join().unwrap_or_else(|_| Err(anyhow!("file staging worker panicked"))))
            .collect()
    });
    for result in results {
        result?;
    }
    Ok(())
}

/// Copies the home of the export root `export` into `out`, which is absent or empty, with the modes and the links of the layout
/// file `layout_file`, for an installer. `out` gets the content of the export root: `Contents` for macOS, and the home
/// elsewhere. The copy leaves out the dev metadata, see [`Metadata::LeaveOutDev`].
///
/// The layout file decides the home prefix, see [`layout_home_prefix`], and [`export_home`] refuses an export of another
/// form. No fact of the host decides a path, so the copy writes the home of each target platform on each host.
pub fn stage_home(export: &Path, layout_file: &Path, out: &Path) -> Result<()> {
    let prefix = layout_home_prefix(layout_file);
    let layout = read_layout(layout_file)?;
    let export_home = export_home(export, prefix)?;
    let plan = plan_home(&export_home, &layout, Metadata::LeaveOutDev, ExportLinks::Written)?;
    let home = join_slash(out, prefix);
    fs::create_dir_all(&home).with_context(|| format!("cannot create {}", home.display()))?;
    if !prefix.is_empty() {
        fscopy::set_mode(&home, DIRECTORY_MODE).with_context(|| format!("cannot set the mode of {}", home.display()))?;
    }
    copy_plan(&export_home, &plan, &home)
}

#[cfg(test)]
mod tests;
