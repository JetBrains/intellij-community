// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The squashfs file of a snap: the home of the IDE from a resolved layout, with the metadata in `meta`.
//!
//! The Snap store unpacks an upload, packs it again and compares the two files. So the writer passes the options of
//! `snapcraft pack`, and it sets one time for every file. The bytes do not depend on the number of the threads.

use std::collections::BTreeMap;
use std::ffi::OsStr;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Output};

use anyhow::{Context as _, Result, anyhow, bail};
use component::layout::read_resolved_layout;
use homestage::home::{Metadata, ResolvedHomePlan, copy_resolved_plan, plan_resolved_home};
use homestage::join_slash;

const DIRECTORY_MODE: u32 = 0o755;
const METADATA_FILE_MODE: u32 = 0o644;
/// The directories that `snapd` and `snapcraft` reserve in a snap.
const RESERVED_DIRECTORIES: [&str; 2] = ["meta", "snap"];
const ICON: &str = "meta/gui/icon.png";
/// The data that `mksquashfs` holds in memory. The default is a quarter of the memory of the host.
const MEMORY: &str = "1G";
/// The directory that `unsquashfs` puts before each path of a listing.
const LISTING_ROOT: &str = "squashfs-root";
/// The number of the differences that an error of the check shows.
const SHOWN_DIFFERENCES: usize = 20;

/// The planned content of a snap.
pub(crate) struct SnapContent {
    /// The home of the IDE and the icon of the snap.
    home: ResolvedHomePlan,
    /// The text of each generated file by its path.
    metadata: Vec<(String, String)>,
    /// The seconds since 1970 of every file and of the file system.
    time: u32,
}

impl SnapContent {
    /// Plans the snap of the layout file `resolved_layout`. The launcher and the PNG icon of the home are
    /// `bin/<base_file_name>` and `bin/<base_file_name>.png`.
    pub(crate) fn new(resolved_layout: &Path, base_file_name: &str, metadata: Vec<(String, String)>, time: u32) -> Result<Self> {
        let layout = read_resolved_layout(resolved_layout)?;
        if !layout.home_prefix.is_empty() {
            bail!(
                "{} has the home in {}, and a snap has it at its root",
                resolved_layout.display(),
                layout.home_prefix
            );
        }
        let mut home = plan_resolved_home(&layout, Metadata::LeaveOutDev)?;
        let paths = home
            .directories
            .iter()
            .map(|(path, _)| path)
            .chain(home.files.iter().map(|job| &job.path))
            .chain(home.links.iter().map(|(path, _)| path));
        for path in paths {
            let first = path.split('/').next().unwrap_or_default();
            if RESERVED_DIRECTORIES.contains(&first) {
                bail!("the home has {path}, and a snap reserves the directory {first}");
            }
        }

        let file = |path: &str| {
            home.files
                .iter()
                .find(|job| job.path == path)
                .ok_or_else(|| anyhow!("the home has no file {path}, which the snap needs"))
        };
        let launcher = file(&format!("bin/{base_file_name}"))?;
        if launcher.mode & 0o111 != 0o111 {
            bail!(
                "the launcher {} has the mode {:o}, and each user must run it",
                launcher.path,
                launcher.mode
            );
        }
        let mut icon = file(&format!("bin/{base_file_name}.png"))?.clone();
        ICON.clone_into(&mut icon.path);
        icon.mode = METADATA_FILE_MODE;

        home.files.push(icon);
        for directory in ["meta", "meta/gui"] {
            home.directories.push((directory.to_owned(), DIRECTORY_MODE));
        }
        // The copy creates the directories in this order and sets their modes in the reverse order.
        home.directories.sort();
        Ok(Self { home, metadata, time })
    }

    /// Each path of the snap with its entry in the form of [`read_listing`].
    fn listing(&self) -> Result<BTreeMap<String, String>> {
        let mut result = BTreeMap::new();
        result.insert(String::new(), format!("d{}", permissions(DIRECTORY_MODE)));
        for (path, mode) in &self.home.directories {
            result.insert(path.clone(), format!("d{}", permissions(*mode)));
        }
        for job in &self.home.files {
            let size = fs::metadata(&job.source)
                .with_context(|| format!("cannot read {}", job.source.display()))?
                .len();
            result.insert(job.path.clone(), format!("-{} {size}", permissions(job.mode)));
        }
        for (path, target) in &self.home.links {
            result.insert(format!("{path} -> {target}"), "l".to_owned());
        }
        for (path, text) in &self.metadata {
            result.insert(path.clone(), format!("-{} {}", permissions(METADATA_FILE_MODE), text.len()));
        }
        Ok(result)
    }

    /// Writes the directory that `mksquashfs` packs.
    fn write_directory(&self, directory: &Path) -> Result<()> {
        copy_resolved_plan(&self.home, directory)?;
        for (path, text) in &self.metadata {
            let file = join_slash(directory, path);
            fs::write(&file, text).with_context(|| format!("cannot write {}", file.display()))?;
            fscopy::set_mode(&file, METADATA_FILE_MODE)?;
        }
        fscopy::set_mode(directory, DIRECTORY_MODE)?;
        Ok(())
    }
}

/// Writes the snap `out`. The copy of the home is in a directory beside `out`, and the function deletes it.
pub(crate) fn write_snap(content: &SnapContent, mksquashfs: &Path, processors: u32, out: &Path) -> Result<()> {
    let directory = WorkDirectory::create(out)?;
    content.write_directory(&directory.0)?;
    let time = content.time.to_string();
    let processors = processors.to_string();
    run_tool(
        mksquashfs,
        [
            directory.0.as_os_str(),
            out.as_os_str(),
            // The options of `snapcraft pack`.
            "-noappend".as_ref(),
            "-comp".as_ref(),
            "lzo".as_ref(),
            "-no-fragments".as_ref(),
            "-no-progress".as_ref(),
            "-all-root".as_ref(),
            "-no-xattrs".as_ref(),
            // The options that make the bytes reproducible.
            "-mkfs-time".as_ref(),
            time.as_ref(),
            "-all-time".as_ref(),
            time.as_ref(),
            // Without it, `mksquashfs` writes an empty file in place of a file that it cannot read.
            "-exit-on-error".as_ref(),
            "-processors".as_ref(),
            processors.as_ref(),
            "-mem".as_ref(),
            MEMORY.as_ref(),
        ],
    )?;
    directory.delete()
}

/// Checks that the snap `snap` holds exactly the paths of `content`, each with its kind, its mode and its owner, each link
/// with its target, and each file with its size.
pub(crate) fn check_snap(content: &SnapContent, unsquashfs: &Path, snap: &Path) -> Result<()> {
    let output = run_tool(unsquashfs, ["-lln".as_ref(), snap.as_os_str()])?;
    let text = String::from_utf8(output.stdout).context("the listing of unsquashfs is not UTF-8")?;
    let found = read_listing(&text)?;
    let expected = content.listing()?;

    let mut differences = Vec::new();
    for (path, entry) in &expected {
        match found.get(path) {
            None => differences.push(format!("  /{path}: missing, the plan states {entry}")),
            Some(other) if other != entry => differences.push(format!("  /{path}: {other}, the plan states {entry}")),
            Some(_) => {}
        }
    }
    for (path, entry) in &found {
        if !expected.contains_key(path) {
            differences.push(format!("  /{path}: {entry}, not in the plan"));
        }
    }
    if differences.is_empty() {
        return Ok(());
    }
    let count = differences.len();
    differences.truncate(SHOWN_DIFFERENCES);
    bail!(
        "the snap {} differs from its plan in {count} entries:\n{}",
        snap.display(),
        differences.join("\n")
    );
}

/// Reads the output of `unsquashfs -lln`, such as `-rwxr-xr-x 0/0  7 2026-01-01 00:00 squashfs-root/bin/idea`.
///
/// The key is the path in the snap, and a link has ` -> <target>` in it. The value is the mode, and a file has its size
/// after the mode. The value of a link is `l`, because Linux has no mode of a link and macOS takes it from the umask. An
/// owner other than root is an error.
fn read_listing(text: &str) -> Result<BTreeMap<String, String>> {
    let mut result = BTreeMap::new();
    for line in text.lines().filter(|line| !line.is_empty()) {
        let entry = read_listing_line(line).ok_or_else(|| anyhow!("unsquashfs lists an unknown entry: {line}"))?;
        if entry.owner != "0/0" {
            bail!(
                "the owner of {} is {}, and the owner of a snap file is root",
                entry.path,
                entry.owner
            );
        }
        let value = match entry.mode.as_bytes().first() {
            Some(b'-') => format!("{} {}", entry.mode, entry.size),
            Some(b'l') => "l".to_owned(),
            _ => entry.mode.to_owned(),
        };
        if result.insert(entry.path.to_owned(), value).is_some() {
            bail!("the snap holds {} twice", entry.path);
        }
    }
    Ok(result)
}

struct ListingEntry<'a> {
    mode: &'a str,
    owner: &'a str,
    size: &'a str,
    path: &'a str,
}

fn read_listing_line(line: &str) -> Option<ListingEntry<'_>> {
    let (mode, rest) = line.split_once(' ')?;
    let (owner, rest) = rest.trim_start().split_once(' ')?;
    let (size, rest) = rest.trim_start().split_once(' ')?;
    let (_date, rest) = rest.split_once(' ')?;
    let (_time, path) = rest.split_once(' ')?;
    let path = path.strip_prefix(LISTING_ROOT)?;
    let path = if path.is_empty() { path } else { path.strip_prefix('/')? };
    Some(ListingEntry { mode, owner, size, path })
}

/// The permission bits as `ls -l` shows them, such as `rwxr-xr-x`.
fn permissions(mode: u32) -> String {
    (0..9)
        .map(|index| {
            if mode & (0o400 >> index) == 0 {
                '-'
            } else {
                ['r', 'w', 'x'][index % 3]
            }
        })
        .collect()
}

fn run_tool<'a>(tool: &Path, arguments: impl IntoIterator<Item = &'a OsStr>) -> Result<Output> {
    let output = Command::new(tool)
        .args(arguments)
        // `mksquashfs` refuses its time options when this variable is set.
        .env_remove("SOURCE_DATE_EPOCH")
        .output()
        .with_context(|| format!("cannot run {}", tool.display()))?;
    if !output.status.success() {
        bail!(
            "{} failed with {}:\n{}{}",
            tool.display(),
            output.status,
            String::from_utf8_lossy(&output.stdout),
            String::from_utf8_lossy(&output.stderr)
        );
    }
    Ok(output)
}

/// A directory beside the output of the tool. The drop deletes it after a failure.
struct WorkDirectory(PathBuf);

impl WorkDirectory {
    fn create(out: &Path) -> Result<Self> {
        let mut path = out.as_os_str().to_owned();
        path.push(".content");
        let path = PathBuf::from(path);
        fs::create_dir(&path).with_context(|| format!("cannot create {}", path.display()))?;
        Ok(Self(path))
    }

    fn delete(self) -> Result<()> {
        fs::remove_dir_all(&self.0).with_context(|| format!("cannot delete {}", self.0.display()))
    }
}

impl Drop for WorkDirectory {
    fn drop(&mut self) {
        // The error of the work is the one to report, and `delete` reports its own.
        let _ = fs::remove_dir_all(&self.0);
    }
}
