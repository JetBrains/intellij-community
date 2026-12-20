// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `.tar.gz` of a Linux installer: the export home below one root directory, with the modes and the links of its local
//! layout.
//!
//! The archive holds the paths that [`stage_home`](homearchive::home::stage_home) copies, with the same plan. The entries come in
//! path order, and each entry has one time, the owner 0 and no owner name. A path or a link target that does not fit its
//! ustar field gets a pax record, as `tar --format=posix` writes it. [`crate::gzip`] compresses the tar stream on
//! [`COMPRESSION_THREADS`] threads. So the same export gives the same bytes on each host.
//!
//! [`check_linux_archive`] reads an archive back and compares it with the plan, and it checks the paths that its
//! `product-info.json` names.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use component::layout::read_layout;
use flate2::read::GzDecoder;
use homearchive::home::{ExportLinks, Metadata, export_home, layout_home_prefix, plan_home};
use homearchive::{join_slash, relative_slash};
use tar::{Archive, Builder, EntryType, Header};
use walkdir::WalkDir;

use crate::gzip::ParallelGzWriter;

/// The thread count of the compression. The Bazel rule books as many CPUs for the action.
const COMPRESSION_THREADS: usize = 8;

/// The mode of the root directory of the archive.
const ROOT_MODE: u32 = 0o755;
/// The mode of a link entry, as `tar` writes it. Linux ignores the mode of a link.
const LINK_MODE: u32 = 0o777;
/// The mode of a pax record entry.
const PAX_MODE: u32 = 0o644;
/// The length of the name field and of the link name field of a ustar header.
const USTAR_NAME_LENGTH: usize = 100;

/// The number of differences that a failed check names.
const SHOWN_DIFFERENCES: usize = 20;

/// What an archive entry below the root is.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Entry {
    Directory(u32),
    File(u32),
    Link(String),
}

/// The inputs of one Linux archive.
pub struct LinuxArchive<'a> {
    /// The export root `<name>.dist` of a Linux distribution target.
    pub export: &'a Path,
    /// `local-layout.json` of the local launch of the same distribution.
    pub layout: &'a Path,
    /// The name of the root directory of the archive.
    pub root: &'a str,
    /// The modification time of each entry, in seconds since the epoch.
    pub mtime: u64,
    /// The `.tar.gz` file to write.
    pub out: &'a Path,
}

/// Writes the archive of `archive.export` into `archive.out`. The function refuses a macOS layout and a root name that is
/// not one path element.
///
/// A sandbox stages each file of an export as a link to the file, so the plan reads a link at a file path of the layout as
/// that file, see [`ExportLinks::Staged`].
pub fn write_linux_archive(archive: &LinuxArchive<'_>) -> Result<()> {
    let root = archive.root;
    if root.is_empty() || root == "." || root == ".." || root.contains(['/', '\\']) {
        bail!("the root directory '{root}' of the archive is not one path element");
    }
    let (export_home, entries) = planned_entries(archive.export, archive.layout)?;

    let output = File::create(archive.out).with_context(|| format!("cannot create {}", archive.out.display()))?;
    let encoder = ParallelGzWriter::new(BufWriter::new(output), COMPRESSION_THREADS).context("cannot start the compression")?;
    let mut builder = Builder::new(encoder);
    let mtime = archive.mtime;
    append(
        &mut builder,
        &format!("{root}/"),
        EntryType::Directory,
        ROOT_MODE,
        mtime,
        None,
        None,
    )?;
    for (path, entry) in entries {
        let name = format!("{root}/{path}");
        match entry {
            Entry::Directory(mode) => append(&mut builder, &format!("{name}/"), EntryType::Directory, mode, mtime, None, None)?,
            Entry::Link(target) => append(&mut builder, &name, EntryType::Symlink, LINK_MODE, mtime, Some(&target), None)?,
            Entry::File(mode) => {
                let source = join_slash(&export_home, &path);
                let file = File::open(&source).with_context(|| format!("cannot read {}", source.display()))?;
                append(&mut builder, &name, EntryType::Regular, mode, mtime, None, Some(file))
                    .with_context(|| format!("cannot pack {}", source.display()))?;
            }
        }
    }
    let encoder = builder.into_inner().context("cannot finish the archive")?;
    let mut writer = encoder.finish().context("cannot finish the gzip stream")?;
    writer.flush().with_context(|| format!("cannot write {}", archive.out.display()))
}

/// The inputs of a directory-based `.tar.gz` archive without `local-layout.json`.
pub struct DirectoryTarGz<'a> {
    /// Source directories to pack, in order.
    pub dirs: &'a [PathBuf],
    /// The name of the root directory of the archive (one path element).
    pub root: &'a str,
    /// Predicate returning `true` for slash-separated relative paths that must be executable (`0o755`).
    pub is_executable: &'a dyn Fn(&str) -> bool,
    /// The modification time of each entry, in seconds since the epoch.
    pub mtime: u64,
    /// The `.tar.gz` file to write.
    pub out: &'a Path,
}

#[derive(Debug, Clone)]
enum DirectoryEntry {
    Directory,
    File { source: PathBuf, mode: u32 },
    Link(String),
}

/// Writes a deterministic `.tar.gz` archive from one or more source directories under `archive.root`.
///
/// Preserves POSIX owner-execute bits on Unix hosts and additionally marks every file accepted by `archive.is_executable`
/// as `0o755`. Returns the number of entries written below the root directory.
pub fn write_directory_tar_gz(archive: &DirectoryTarGz<'_>) -> Result<usize> {
    let root = archive.root.trim_end_matches('/');
    if root.is_empty() || root == "." || root == ".." || root.contains(['/', '\\']) {
        bail!("the root directory '{}' of the archive is not one path element", archive.root);
    }
    if archive.dirs.is_empty() {
        bail!("at least one --dir is required");
    }

    let mut entries: BTreeMap<String, DirectoryEntry> = BTreeMap::new();
    for dir in archive.dirs {
        if !dir.is_dir() {
            bail!("{} is not a directory", dir.display());
        }
        for item in WalkDir::new(dir).min_depth(1).follow_links(false) {
            let item = item.with_context(|| format!("cannot walk {}", dir.display()))?;
            let path = item.path();
            let relative = path
                .strip_prefix(dir)
                .with_context(|| format!("cannot relativize {}", path.display()))?;
            let rel_slash = relative_slash(relative)?;
            let file_type = item.file_type();
            let entry = if file_type.is_symlink() {
                let target = fs::read_link(path).with_context(|| format!("cannot read link {}", path.display()))?;
                let target_str = target
                    .to_str()
                    .with_context(|| format!("link target of {} is not UTF-8", path.display()))?
                    .replace('\\', "/");
                DirectoryEntry::Link(target_str)
            } else if file_type.is_dir() {
                DirectoryEntry::Directory
            } else if file_type.is_file() {
                let meta = item.metadata().with_context(|| format!("cannot stat {}", path.display()))?;
                let executable = is_owner_executable(&meta) || (archive.is_executable)(&rel_slash);
                let mode = if executable { 0o755 } else { 0o644 };
                DirectoryEntry::File {
                    source: path.to_path_buf(),
                    mode,
                }
            } else {
                bail!("unsupported file type at {}", path.display());
            };
            entries.insert(rel_slash, entry);
        }
    }

    if let Some(parent) = archive.out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let output = File::create(archive.out).with_context(|| format!("cannot create {}", archive.out.display()))?;
    let encoder = ParallelGzWriter::new(BufWriter::new(output), COMPRESSION_THREADS).context("cannot start the compression")?;
    let mut builder = Builder::new(encoder);
    let mtime = archive.mtime;
    append(
        &mut builder,
        &format!("{root}/"),
        EntryType::Directory,
        ROOT_MODE,
        mtime,
        None,
        None,
    )?;
    let count = entries.len();
    for (rel_path, entry) in entries {
        let name = format!("{root}/{rel_path}");
        match entry {
            DirectoryEntry::Directory => append(
                &mut builder,
                &format!("{name}/"),
                EntryType::Directory,
                ROOT_MODE,
                mtime,
                None,
                None,
            )?,
            DirectoryEntry::Link(target) => append(&mut builder, &name, EntryType::Symlink, LINK_MODE, mtime, Some(&target), None)?,
            DirectoryEntry::File { source, mode } => {
                let file = File::open(&source).with_context(|| format!("cannot read {}", source.display()))?;
                append(&mut builder, &name, EntryType::Regular, mode, mtime, None, Some(file))
                    .with_context(|| format!("cannot pack {}", source.display()))?;
            }
        }
    }
    let encoder = builder.into_inner().context("cannot finish the archive")?;
    let mut writer = encoder.finish().context("cannot finish the gzip stream")?;
    writer.flush().with_context(|| format!("cannot write {}", archive.out.display()))?;
    Ok(count)
}

#[cfg(unix)]
fn is_owner_executable(meta: &walkdir::Metadata) -> bool {
    use walkdir::os::unix::PermissionsExt as _;
    meta.permissions().mode() & 0o100 != 0
}

#[cfg(not(unix))]
const fn is_owner_executable(_meta: &walkdir::Metadata) -> bool {
    false
}

/// The home in the export root `export` and the entries of its archive below the root, in archive order. The function
/// refuses a macOS layout.
fn planned_entries(export: &Path, layout_file: &Path) -> Result<(PathBuf, Vec<(String, Entry)>)> {
    if !layout_home_prefix(layout_file).is_empty() {
        bail!(
            "the layout {} is a macOS layout, and a Linux archive needs the layout of a Linux export",
            layout_file.display()
        );
    }
    let layout = read_layout(layout_file)?;
    let export_home = export_home(export, "")?;
    let plan = plan_home(&export_home, &layout, Metadata::LeaveOutDev, ExportLinks::Staged)?;
    let mut entries: Vec<(String, Entry)> = Vec::with_capacity(plan.directories.len() + plan.files.len() + plan.links.len());
    entries.extend(plan.directories.into_iter().map(|(path, mode)| (path, Entry::Directory(mode))));
    entries.extend(plan.files.into_iter().map(|job| (job.path, Entry::File(job.mode))));
    entries.extend(plan.links.into_iter().map(|(path, target)| (path, Entry::Link(target))));
    // A parent is a prefix of its children, so the path order puts each directory before its content.
    entries.sort_by(|left, right| left.0.cmp(&right.0));
    Ok((export_home, entries))
}

/// One entry of an archive below its root: what it is and the size of its data.
#[derive(Debug, PartialEq, Eq)]
struct Found {
    entry: Entry,
    size: u64,
}

/// Checks the archive `archive` of the export root `export` with the layout file `layout`.
///
/// Each entry must be below the root directory `root_directory`, in the order, with the kind, the mode, the link target and the size of the
/// plan of [`write_linux_archive`]. The check refuses an archive with another entry. Then it checks the paths that
/// `product-info.json` of the archive names, see [`check_launch_files`].
pub fn check_linux_archive(archive: &Path, export: &Path, layout: &Path, root_directory: &str) -> Result<()> {
    let (export_home, planned) = planned_entries(export, layout)?;
    let mut expected = vec![(
        String::new(),
        Found {
            entry: Entry::Directory(ROOT_MODE),
            size: 0,
        },
    )];
    for (path, entry) in planned {
        let size = match entry {
            Entry::File(_) => {
                let source = join_slash(&export_home, &path);
                fs::metadata(&source)
                    .with_context(|| format!("cannot read {}", source.display()))?
                    .len()
            }
            Entry::Directory(_) | Entry::Link(_) => 0,
        };
        expected.push((path, Found { entry, size }));
    }

    let input = File::open(archive).with_context(|| format!("cannot read {}", archive.display()))?;
    let mut reader = Archive::new(GzDecoder::new(BufReader::new(input)));
    let mut root: Option<String> = None;
    let mut found = Vec::new();
    let mut product_info = None;
    for item in reader.entries().with_context(|| format!("cannot read {}", archive.display()))? {
        let mut item = item.with_context(|| format!("cannot read an entry of {}", archive.display()))?;
        let name = item.path()?.to_string_lossy().trim_end_matches('/').to_owned();
        let (first, path) = name.split_once('/').unwrap_or((name.as_str(), ""));
        match &root {
            None => root = Some(first.to_owned()),
            Some(root) if root != first => bail!("the entry {name} of {} is not below the root {root}", archive.display()),
            Some(_) => {}
        }
        let header = item.header();
        let mode = header.mode()? & 0o7777;
        let size = header.size()?;
        let entry = match header.entry_type() {
            EntryType::Directory => Entry::Directory(mode),
            EntryType::Regular => Entry::File(mode),
            EntryType::Symlink => Entry::Link(item.link_name()?.map_or_default(|target| target.to_string_lossy().into_owned())),
            other => bail!("the entry {name} of {} has the type {other:?}", archive.display()),
        };
        let path = path.to_owned();
        if path == "product-info.json" {
            let mut text = String::new();
            item.read_to_string(&mut text)
                .with_context(|| format!("cannot read {name} of {}", archive.display()))?;
            product_info = Some(text);
        }
        found.push((path, Found { entry, size }));
    }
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
    let entries: BTreeMap<&str, &Entry> = found.iter().map(|(path, item)| (path.as_str(), &item.entry)).collect();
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
fn check_launch_files(product_info: &str, entries: &BTreeMap<&str, &Entry>) -> Result<()> {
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
fn check_file(key: &str, path: &str, executable: bool, entries: &BTreeMap<&str, &Entry>) -> Result<()> {
    match entries.get(path) {
        Some(Entry::File(mode)) if !executable || mode & 0o111 != 0 => Ok(()),
        Some(Entry::File(mode)) => bail!("{key} {path} has the mode {mode:o}, and it must be executable"),
        Some(other) => bail!("{key} {path} is {other:?}, and it must be a file"),
        None => bail!("{key} {path} is not in the archive"),
    }
}

/// Appends one entry: a pax record entry first when the name or the link target does not fit its ustar field.
fn append<W: Write>(
    builder: &mut Builder<W>,
    name: &str,
    kind: EntryType,
    mode: u32,
    mtime: u64,
    link: Option<&str>,
    file: Option<File>,
) -> Result<()> {
    let mut records = Vec::new();
    let mut header = Header::new_ustar();
    set_name(&mut header, name, &mut records);
    if let Some(target) = link {
        if target.len() > USTAR_NAME_LENGTH {
            pax_record(&mut records, "linkpath", target);
            header.set_link_name_literal(truncate(target))?;
        } else {
            header.set_link_name_literal(target)?;
        }
    }
    if !records.is_empty() {
        let mut pax = Header::new_ustar();
        set_name(
            &mut pax,
            &format!("PaxHeaders/{}", truncate(name.trim_end_matches('/'))),
            &mut Vec::new(),
        );
        fill(&mut pax, EntryType::XHeader, PAX_MODE, records.len() as u64, mtime);
        builder.append(&pax, records.as_slice())?;
    }
    if let Some(file) = file {
        let size = file.metadata()?.len();
        fill(&mut header, kind, mode, size, mtime);
        // The size of the header holds only the bytes that the copy reads.
        builder.append(&header, file.take(size))?;
    } else {
        fill(&mut header, kind, mode, 0, mtime);
        builder.append(&header, io::empty())?;
    }
    Ok(())
}

fn fill(header: &mut Header, kind: EntryType, mode: u32, size: u64, mtime: u64) {
    header.set_entry_type(kind);
    header.set_mode(mode);
    header.set_size(size);
    header.set_mtime(mtime);
    header.set_uid(0);
    header.set_gid(0);
    header.set_cksum();
}

/// Writes `name` into the name field of `header`, or its start and a pax record `path` when it does not fit.
fn set_name(header: &mut Header, name: &str, records: &mut Vec<u8>) {
    let field = &mut header.as_old_mut().name;
    let stored = if name.len() > USTAR_NAME_LENGTH {
        pax_record(records, "path", name);
        truncate(name)
    } else {
        name
    };
    field[..stored.len()].copy_from_slice(stored.as_bytes());
}

/// The longest start of `text` that fits a ustar name field and ends at a character boundary.
fn truncate(text: &str) -> &str {
    let mut end = text.len().min(USTAR_NAME_LENGTH);
    while !text.is_char_boundary(end) {
        end -= 1;
    }
    &text[..end]
}

/// Appends the pax record `<length> <key>=<value>\n`, where the length counts the whole record with its own digits.
fn pax_record(records: &mut Vec<u8>, key: &str, value: &str) {
    let rest = key.len() + value.len() + 3;
    let mut length = rest + 1;
    while length != rest + length.to_string().len() {
        length = rest + length.to_string().len();
    }
    records.extend_from_slice(format!("{length} {key}={value}\n").as_bytes());
}

#[cfg(test)]
mod tests;
