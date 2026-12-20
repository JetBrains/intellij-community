// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `.tar.gz` of a Linux installer: the export home below one root directory, with the modes and the links of its local
//! layout.
//!
//! The archive holds the paths that [`stage_home`](homestage::home::stage_home) copies, with the same plan.
//! [`check_linux_archive`] reads an archive back and compares it with the plan, and it checks the paths that its
//! `product-info.json` names.

use std::collections::BTreeMap;
use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use component::layout::{read_layout, read_resolved_layout};
use homestage::home::{ExportLinks, Metadata, export_home, layout_home_prefix, plan_home, plan_resolved_home};
use homestage::join_slash;
use tararchive::{ROOT_MODE, TarEntry, TarEntryKind, visit_tar_gz_entries, write_tar_gz};

/// Where an archive reads its layout and file bytes from: either a `.dist` export + `local-layout.json` or a zero-copy
/// `resolved-layout.json`.
#[derive(Clone, Copy)]
pub(crate) enum ArchiveSource<'a> {
    Export { export: &'a Path, layout: &'a Path },
    ResolvedLayout(&'a Path),
}

/// The number of differences that a failed check names.
const SHOWN_DIFFERENCES: usize = 20;

/// The inputs of one Linux archive.
pub(crate) struct LinuxArchive<'a> {
    /// The export + local layout, or a zero-copy `resolved-layout.json`.
    pub(crate) source: ArchiveSource<'a>,
    /// The name of the root directory of the archive.
    pub(crate) root: &'a str,
    /// The modification time of each entry, in seconds since the epoch.
    pub(crate) mtime: u64,
    /// The `.tar.gz` file to write.
    pub(crate) out: &'a Path,
}

/// Writes the archive of `archive.source` into `archive.out`. The function refuses a macOS layout and a root name that is
/// not one path element.
///
/// A sandbox stages each file of an export as a link to the file, so the plan reads a link at a file path of the layout as
/// that file, see [`ExportLinks::Staged`].
pub(crate) fn write_linux_archive(archive: &LinuxArchive<'_>) -> Result<()> {
    let root = archive.root;
    if root.is_empty() || root == "." || root == ".." || root.contains(['/', '\\']) {
        bail!("the root directory '{root}' of the archive is not one path element");
    }
    let entries = planned_entries(archive.source)?;
    write_tar_gz(archive.out, root, archive.mtime, &entries)
}

/// The entries of the archive below the root, in archive order. The function refuses a macOS layout.
fn planned_entries(source: ArchiveSource<'_>) -> Result<Vec<(String, TarEntry)>> {
    let mut entries: Vec<(String, TarEntry)> = match source {
        ArchiveSource::Export {
            export,
            layout: layout_file,
        } => {
            if !layout_home_prefix(layout_file).is_empty() {
                bail!(
                    "the layout {} is a macOS layout, and a Linux archive needs the layout of a Linux export",
                    layout_file.display()
                );
            }
            let layout = read_layout(layout_file)?;
            let export_home = export_home(export, "")?;
            let plan = plan_home(&export_home, &layout, Metadata::LeaveOutDev, ExportLinks::Staged)?;
            let mut entries = Vec::with_capacity(plan.directories.len() + plan.files.len() + plan.links.len());
            entries.extend(
                plan.directories
                    .into_iter()
                    .map(|(path, mode)| (path, TarEntry::Directory { mode })),
            );
            entries.extend(plan.files.into_iter().map(|job| {
                let source = join_slash(&export_home, &job.path);
                (job.path, TarEntry::File { source, mode: job.mode })
            }));
            entries.extend(plan.links.into_iter().map(|(path, target)| (path, TarEntry::Link { target })));
            entries
        }
        ArchiveSource::ResolvedLayout(layout_file) => {
            let layout = read_resolved_layout(layout_file)?;
            if !layout.home_prefix.is_empty() {
                bail!(
                    "the resolved layout {} has home prefix {:?}, and a Linux archive needs a root home",
                    layout_file.display(),
                    layout.home_prefix
                );
            }
            let plan = plan_resolved_home(&layout, Metadata::LeaveOutDev)?;
            let mut entries = Vec::with_capacity(plan.directories.len() + plan.files.len() + plan.links.len());
            entries.extend(
                plan.directories
                    .into_iter()
                    .map(|(path, mode)| (path, TarEntry::Directory { mode })),
            );
            entries.extend(plan.files.into_iter().map(|job| {
                (
                    job.path,
                    TarEntry::File {
                        source: job.source,
                        mode: job.mode,
                    },
                )
            }));
            entries.extend(plan.links.into_iter().map(|(path, target)| (path, TarEntry::Link { target })));
            entries
        }
    };
    // A parent is a prefix of its children, so the path order puts each directory before its content.
    entries.sort_by(|left, right| left.0.cmp(&right.0));
    Ok(entries)
}

/// One entry of an archive below its root: what it is and the size of its data.
#[derive(Debug, PartialEq, Eq)]
struct Found {
    entry: TarEntryKind,
    size: u64,
}

/// Checks the archive `archive` against `source`.
///
/// Each entry must be below the root directory `root_directory`, in the order, with the kind, the mode, the link target and the size of the
/// plan of [`write_linux_archive`]. The check refuses an archive with another entry. Then it checks the paths that
/// `product-info.json` of the archive names, see [`check_launch_files`].
pub(crate) fn check_linux_archive(archive: &Path, source: ArchiveSource<'_>, root_directory: &str) -> Result<()> {
    let planned = planned_entries(source)?;
    let mut expected = vec![(
        String::new(),
        Found {
            entry: TarEntryKind::Directory(ROOT_MODE),
            size: 0,
        },
    )];
    for (path, entry) in planned {
        let (kind, size) = match entry {
            TarEntry::File { source, mode } => {
                let size = fs::metadata(&source)
                    .with_context(|| format!("cannot read {}", source.display()))?
                    .len();
                (TarEntryKind::File(mode), size)
            }
            TarEntry::Directory { mode } => (TarEntryKind::Directory(mode), 0),
            TarEntry::Link { target } => (TarEntryKind::Link(target), 0),
        };
        expected.push((path, Found { entry: kind, size }));
    }

    let mut root: Option<String> = None;
    let mut found = Vec::new();
    let mut product_info = None;
    visit_tar_gz_entries(archive, |item, reader| {
        let name = item.path;
        let (first, path) = name.split_once('/').unwrap_or((name.as_str(), ""));
        match &root {
            None => root = Some(first.to_owned()),
            Some(root) if root != first => bail!("the entry {name} of {} is not below the root {root}", archive.display()),
            Some(_) => {}
        }
        let path = path.to_owned();
        if path == "product-info.json" {
            let mut text = String::new();
            reader
                .read_to_string(&mut text)
                .with_context(|| format!("cannot read {name} of {}", archive.display()))?;
            product_info = Some(text);
        }
        found.push((
            path,
            Found {
                entry: item.kind,
                size: item.size,
            },
        ));
        Ok(())
    })?;
    match root {
        Some(root) if root == root_directory => {}
        Some(root) => bail!(
            "the root directory of {} is {root}, and the build expects {root_directory}",
            archive.display()
        ),
        None => bail!("the archive {} has no entry", archive.display()),
    }

    let differences = differences(&expected, &found);
    if !differences.is_empty() {
        bail!(
            "the archive {} differs from the plan of its export in {} entries:\n{}",
            archive.display(),
            differences.len(),
            differences.iter().take(SHOWN_DIFFERENCES).cloned().collect::<Vec<_>>().join("\n")
        );
    }
    let Some(product_info) = product_info else {
        bail!("the archive {} has no product-info.json", archive.display());
    };
    let entries: BTreeMap<&str, &TarEntryKind> = found.iter().map(|(path, item)| (path.as_str(), &item.entry)).collect();
    check_launch_files(&product_info, &entries).with_context(|| format!("product-info.json of {}", archive.display()))
}

/// Each difference of `found` from `expected`: a missing, an extra or another entry, and then another order.
fn differences(expected: &[(String, Found)], found: &[(String, Found)]) -> Vec<String> {
    let expected_by_path: BTreeMap<&str, &Found> = expected.iter().map(|(path, item)| (path.as_str(), item)).collect();
    let found_by_path: BTreeMap<&str, &Found> = found.iter().map(|(path, item)| (path.as_str(), item)).collect();
    let mut result = Vec::new();
    for (path, item) in &expected_by_path {
        match found_by_path.get(path) {
            None => result.push(format!("  /{path}: missing, the plan states {item:?}")),
            Some(other) if other != item => result.push(format!("  /{path}: {other:?}, the plan states {item:?}")),
            Some(_) => {}
        }
    }
    for path in found_by_path.keys().filter(|path| !expected_by_path.contains_key(*path)) {
        result.push(format!("  /{path}: not in the plan"));
    }
    if found_by_path.len() != found.len() {
        result.push("  the archive holds a path twice".to_owned());
    }
    if result.is_empty() && expected.iter().map(|(path, _)| path).ne(found.iter().map(|(path, _)| path)) {
        result.push("  the entries are not in the order of the plan".to_owned());
    }
    result
}

/// The home macro of a JVM argument of a Linux launch. The launcher replaces it with the IDE home.
const HOME_MACRO: &str = "$IDE_HOME/";

/// Checks the paths that `product_info` names against the archive entries `entries`.
///
/// The icon must be a file. Each launch must be a Linux launch, and there must be one. The launcher and the Java executable
/// of each launch must be executable files, and its vmoptions file must be a file. Each JVM argument of a launch and of its
/// custom commands that holds [`HOME_MACRO`] must name an entry with the rest of the argument, such as a native directory.
fn check_launch_files(product_info: &str, entries: &BTreeMap<&str, &TarEntryKind>) -> Result<()> {
    let info: serde_json::Value = serde_json::from_str(product_info).context("cannot parse the file")?;
    if let Some(icon) = info.get("svgIconPath") {
        let Some(path) = icon.as_str() else {
            bail!("svgIconPath {icon} is not a path");
        };
        check_file("svgIconPath", path, false, entries)?;
    }
    let launches = info
        .get("launch")
        .and_then(serde_json::Value::as_array)
        .map_or_default(Vec::as_slice);
    if launches.is_empty() {
        bail!("the file names no Linux launch");
    }
    for launch in launches {
        let os = launch.get("os").and_then(serde_json::Value::as_str).unwrap_or_default();
        if os != "Linux" {
            bail!("the file names a launch for the OS '{os}', and a Linux archive must name only Linux launches");
        }
        for (key, executable) in [("launcherPath", true), ("javaExecutablePath", true), ("vmOptionsFilePath", false)] {
            let Some(path) = launch.get(key).and_then(serde_json::Value::as_str) else {
                bail!("a Linux launch has no {key}");
            };
            check_file(key, path, executable, entries)?;
        }
        let commands = launch
            .get("customCommands")
            .and_then(serde_json::Value::as_array)
            .map_or_default(Vec::as_slice);
        for arguments in std::iter::once(launch)
            .chain(commands)
            .filter_map(|item| item.get("additionalJvmArguments"))
        {
            for argument in arguments.as_array().map_or_default(Vec::as_slice) {
                let Some((argument, path)) = argument
                    .as_str()
                    .and_then(|argument| argument.split_once(HOME_MACRO).map(|(_, path)| (argument, path)))
                else {
                    continue;
                };
                if !entries.contains_key(path.trim_end_matches('/')) {
                    bail!("the JVM argument {argument} names {path}, which is not in the archive");
                }
            }
        }
    }
    Ok(())
}

/// Checks that `path`, the value of `key`, is a file of `entries`, with the executable bit when `executable` is true.
fn check_file(key: &str, path: &str, executable: bool, entries: &BTreeMap<&str, &TarEntryKind>) -> Result<()> {
    match entries.get(path) {
        Some(TarEntryKind::File(mode)) if !executable || mode & 0o111 != 0 => Ok(()),
        Some(TarEntryKind::File(mode)) => bail!("{key} {path} has the mode {mode:o}, and it must be executable"),
        Some(other) => bail!("{key} {path} is {other:?}, and it must be a file"),
        None => bail!("{key} {path} is not in the archive"),
    }
}

#[cfg(test)]
mod tests;
