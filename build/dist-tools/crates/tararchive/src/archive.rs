// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Deterministic `.tar.gz` archive writer and reader with parallel gzip compression.
//!
//! Each entry gets one timestamp, owner `0`, and no owner name. A path or link target that does not fit its ustar
//! field gets a PAX record, as `tar --format=posix` writes it. [`crate::gzip`] compresses the tar stream on
//! [`COMPRESSION_THREADS`] threads so the same inputs give the same bytes on every host.

use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use flate2::read::{GzDecoder, MultiGzDecoder};
use tar::{Archive, Builder, EntryType, Header};
use walkdir::WalkDir;

use crate::gzip::ParallelGzWriter;

/// The thread count of the compression. The Bazel rule books as many CPUs for the action.
const COMPRESSION_THREADS: usize = 8;

/// The mode of the root directory of the archive.
pub const ROOT_MODE: u32 = 0o755;
/// The mode of a link entry, as `tar` writes it. Linux ignores the mode of a link.
const LINK_MODE: u32 = 0o777;
/// The mode of a pax record entry.
const PAX_MODE: u32 = 0o644;
/// The length of the name field and of the link name field of a ustar header.
const USTAR_NAME_LENGTH: usize = 100;

/// One entry to pack under the archive root with [`write_tar_gz`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TarEntry {
    Directory { mode: u32 },
    File { source: PathBuf, mode: u32 },
    Link { target: String },
}

/// Kind and metadata of one entry read from a `.tar.gz` archive.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TarEntryKind {
    Directory(u32),
    File(u32),
    Link(String),
}

/// One entry read from a `.tar.gz` archive by [`visit_tar_gz_entries`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReadTarEntry {
    /// Archive entry path with any trailing `/` stripped.
    pub path: String,
    /// Entry kind, mode, or link target.
    pub kind: TarEntryKind,
    /// Byte size reported by the tar header (`0` for directories and symlinks).
    pub size: u64,
}

/// Writes a deterministic `.tar.gz` archive to `out` with `root` as the single top-level directory and `entries`
/// packed below `root/` in the given order.
///
/// Fails if `root` is not a single path element.
pub fn write_tar_gz(out: &Path, root: &str, mtime: u64, entries: &[(String, TarEntry)]) -> Result<()> {
    if root.is_empty() || root == "." || root == ".." || root.contains(['/', '\\']) {
        bail!("the root directory '{root}' of the archive is not one path element");
    }

    let output = File::create(out).with_context(|| format!("cannot create {}", out.display()))?;
    let encoder = ParallelGzWriter::new(BufWriter::new(output), COMPRESSION_THREADS).context("cannot start the compression")?;
    let mut builder = Builder::new(encoder);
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
            TarEntry::Directory { mode } => append(&mut builder, &format!("{name}/"), EntryType::Directory, *mode, mtime, None, None)?,
            TarEntry::Link { target } => append(&mut builder, &name, EntryType::Symlink, LINK_MODE, mtime, Some(target), None)?,
            TarEntry::File { source, mode } => {
                let file = File::open(source).with_context(|| format!("cannot read {}", source.display()))?;
                append(&mut builder, &name, EntryType::Regular, *mode, mtime, None, Some(file))
                    .with_context(|| format!("cannot pack {}", source.display()))?;
            }
        }
    }
    let encoder = builder.into_inner().context("cannot finish the archive")?;
    let mut writer = encoder.finish().context("cannot finish the gzip stream")?;
    writer.flush().with_context(|| format!("cannot write {}", out.display()))
}

/// Reads every entry of a `.tar.gz` archive in archive order and passes its metadata and payload reader to `on_entry`.
///
/// Fails if an entry has an unsupported tar entry type.
pub fn visit_tar_gz_entries(archive: &Path, mut on_entry: impl FnMut(ReadTarEntry, &mut dyn Read) -> Result<()>) -> Result<()> {
    let input = File::open(archive).with_context(|| format!("cannot read {}", archive.display()))?;
    let mut reader = Archive::new(GzDecoder::new(BufReader::new(input)));
    for item in reader.entries().with_context(|| format!("cannot read {}", archive.display()))? {
        let mut item = item.with_context(|| format!("cannot read an entry of {}", archive.display()))?;
        let name = item.path()?.to_string_lossy().trim_end_matches('/').to_owned();
        let header = item.header();
        let mode = header.mode()? & 0o7777;
        let size = header.size()?;
        let kind = match header.entry_type() {
            EntryType::Directory => TarEntryKind::Directory(mode),
            EntryType::Regular => TarEntryKind::File(mode),
            EntryType::Symlink => TarEntryKind::Link(item.link_name()?.map_or_default(|target| target.to_string_lossy().into_owned())),
            other => bail!("the entry {name} of {} has the type {other:?}", archive.display()),
        };
        on_entry(ReadTarEntry { path: name, kind, size }, &mut item)?;
    }
    Ok(())
}

/// Passes the path and the payload reader of each regular file of the `.tar.gz` stream `input` to `on_file`, in archive
/// order. It skips each entry of another type.
///
/// A gzip stream that does not start with a tar header has no files. An error after the first header fails the visit.
pub fn visit_tar_gz_files(input: impl Read, mut on_file: impl FnMut(&str, &mut dyn Read) -> Result<()>) -> Result<()> {
    let mut reader = Archive::new(MultiGzDecoder::new(input));
    let mut is_tar = false;
    for item in reader.entries().context("cannot read the archive")? {
        let mut item = match item {
            Ok(item) => item,
            Err(_) if !is_tar => return Ok(()),
            Err(error) => return Err(error).context("cannot read an entry of the archive"),
        };
        is_tar = true;
        if item.header().entry_type().is_file() {
            let path = item.path()?.to_string_lossy().into_owned();
            on_file(&path, &mut item)?;
        }
    }
    Ok(())
}

/// How to strip leading path components when extracting a `.tar.gz` archive.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub enum StripPath {
    /// Keep archive entry paths unchanged.
    #[default]
    None,
    /// Strip a leading slash-separated directory prefix; entries outside the prefix are skipped.
    Prefix(String),
    /// Strip the given number of leading path components; entries at or above that depth are skipped.
    Components(usize),
}

/// Options for streaming `.tar.gz` extraction with [`extract_tar_gz`].
pub struct ExtractTarGzOptions<'a> {
    /// Source `.tar.gz` archive path.
    pub archive: &'a Path,
    /// Target directory to extract into (created if missing).
    pub out: &'a Path,
    /// Optional leading path stripping mode.
    pub strip: StripPath,
}

/// Streams a `.tar.gz` archive directly to `options.out`, restoring symbolic links and POSIX permissions.
///
/// Rejects absolute paths, `..` path traversal, and symbolic link targets that escape `options.out`.
/// Returns the number of entries extracted.
pub fn extract_tar_gz(options: &ExtractTarGzOptions<'_>) -> Result<usize> {
    let prefix_segments = match &options.strip {
        StripPath::Prefix(prefix) => Some(parse_strip_prefix(prefix)?),
        StripPath::None | StripPath::Components(_) => None,
    };

    fs::create_dir_all(options.out).with_context(|| format!("cannot create {}", options.out.display()))?;

    let input = File::open(options.archive).with_context(|| format!("cannot read {}", options.archive.display()))?;
    let mut reader = Archive::new(GzDecoder::new(BufReader::new(input)));
    let mut verified_dirs: HashSet<PathBuf> = HashSet::new();
    let mut deferred_symlinks: Vec<(PathBuf, String, PathBuf)> = Vec::new();
    #[cfg(unix)]
    let mut deferred_dir_modes: Vec<(PathBuf, u32)> = Vec::new();
    let mut extracted = 0usize;

    for item in reader
        .entries()
        .with_context(|| format!("cannot read {}", options.archive.display()))?
    {
        let mut item = item.with_context(|| format!("cannot read an entry of {}", options.archive.display()))?;
        let entry_type = item.header().entry_type();
        if matches!(
            entry_type,
            EntryType::XGlobalHeader | EntryType::XHeader | EntryType::GNULongName | EntryType::GNULongLink
        ) {
            continue;
        }

        let raw_path = item
            .path()
            .with_context(|| format!("cannot read entry path in {}", options.archive.display()))?
            .to_string_lossy()
            .into_owned();
        let segments = parse_safe_relative_path(&raw_path, options.archive)?;
        let Some(rel_segments) = apply_strip(&segments, &options.strip, prefix_segments.as_deref()) else {
            continue;
        };
        if rel_segments.is_empty() {
            continue;
        }

        let mode = item.header().mode()? & 0o777;
        let dest = join_segments(options.out, &rel_segments);

        match entry_type {
            EntryType::Directory => {
                ensure_safe_dir_tree(options.out, &rel_segments, &mut verified_dirs)?;
                #[cfg(unix)]
                if mode != 0 {
                    deferred_dir_modes.push((dest, mode));
                }
                extracted += 1;
            }
            EntryType::Regular | EntryType::Continuous => {
                if rel_segments.len() > 1 {
                    ensure_safe_dir_tree(options.out, &rel_segments[..rel_segments.len() - 1], &mut verified_dirs)?;
                }
                remove_existing_entry(&dest)?;
                let out_file = File::create(&dest).with_context(|| format!("cannot create {}", dest.display()))?;
                let mut writer = BufWriter::new(out_file);
                io::copy(&mut item, &mut writer).with_context(|| format!("cannot extract {} to {}", raw_path, dest.display()))?;
                writer.flush().with_context(|| format!("cannot flush {}", dest.display()))?;
                set_file_mode(&dest, mode)?;
                extracted += 1;
            }
            EntryType::Symlink => {
                let target = item
                    .link_name()
                    .with_context(|| format!("cannot read link target of {raw_path} in {}", options.archive.display()))?
                    .with_context(|| format!("symlink entry {raw_path} in {} has no target", options.archive.display()))?
                    .to_string_lossy()
                    .into_owned();
                let resolved_segments = validate_symlink_target(&rel_segments, &target, &raw_path, options.archive)?;
                if rel_segments.len() > 1 {
                    ensure_safe_dir_tree(options.out, &rel_segments[..rel_segments.len() - 1], &mut verified_dirs)?;
                }
                let resolved_target = join_segments(options.out, &resolved_segments);
                deferred_symlinks.push((dest, target, resolved_target));
                extracted += 1;
            }
            EntryType::Link => {
                let raw_target = item
                    .link_name()
                    .with_context(|| format!("cannot read hard link target of {raw_path} in {}", options.archive.display()))?
                    .with_context(|| format!("hard link entry {raw_path} in {} has no target", options.archive.display()))?
                    .to_string_lossy()
                    .into_owned();
                let target_segments = parse_safe_relative_path(&raw_target, options.archive)?;
                let Some(stripped_target) = apply_strip(&target_segments, &options.strip, prefix_segments.as_deref()) else {
                    bail!(
                        "hard link target {raw_target:?} for {raw_path} in {} is outside the stripped prefix",
                        options.archive.display()
                    );
                };
                if stripped_target.is_empty() {
                    bail!(
                        "hard link target {raw_target:?} for {raw_path} in {} resolves to the output root",
                        options.archive.display()
                    );
                }
                if rel_segments.len() > 1 {
                    ensure_safe_dir_tree(options.out, &rel_segments[..rel_segments.len() - 1], &mut verified_dirs)?;
                }
                if stripped_target.len() > 1 {
                    ensure_safe_dir_tree(options.out, &stripped_target[..stripped_target.len() - 1], &mut verified_dirs)?;
                }
                let target_path = join_segments(options.out, &stripped_target);
                if let Ok(meta) = fs::symlink_metadata(&target_path)
                    && meta.file_type().is_symlink()
                {
                    bail!(
                        "refusing to hard link {} to symbolic link {}",
                        dest.display(),
                        target_path.display()
                    );
                }
                remove_existing_entry(&dest)?;
                fs::hard_link(&target_path, &dest)
                    .with_context(|| format!("cannot hard link {} -> {}", dest.display(), target_path.display()))?;
                extracted += 1;
            }
            other => bail!(
                "the entry {raw_path} of {} has unsupported type {other:?}",
                options.archive.display()
            ),
        }
    }

    for (dest, target, resolved_target) in deferred_symlinks {
        remove_existing_entry(&dest)?;
        create_symlink(&target, &dest, resolved_target.is_dir())
            .with_context(|| format!("cannot create symlink {} -> {target}", dest.display()))?;
    }

    #[cfg(unix)]
    {
        deferred_dir_modes.sort_by_key(|item| std::cmp::Reverse(item.0.components().count()));
        for (dir, mode) in deferred_dir_modes {
            set_file_mode(&dir, mode)?;
        }
    }

    Ok(extracted)
}

fn parse_strip_prefix(prefix: &str) -> Result<Vec<String>> {
    if prefix.contains(['\\', '\0']) {
        bail!("invalid --strip-prefix {prefix:?}");
    }
    let mut parts = Vec::new();
    for segment in prefix.split('/') {
        match segment {
            "" | "." => {}
            ".." => bail!("invalid --strip-prefix {prefix:?}: must not contain '..'"),
            other => parts.push(other.to_owned()),
        }
    }
    Ok(parts)
}

fn parse_safe_relative_path(raw: &str, archive: &Path) -> Result<Vec<String>> {
    if raw.starts_with(['/', '\\']) || raw.contains(['\\', '\0']) {
        bail!("unsafe entry path {raw:?} in {}", archive.display());
    }
    let mut segments = Vec::new();
    for segment in raw.split('/') {
        match segment {
            "" | "." => {}
            ".." => bail!("path traversal entry {raw:?} in {}", archive.display()),
            other => {
                if segments.is_empty() && has_windows_drive_prefix(other) {
                    bail!("unsafe entry path {raw:?} in {}", archive.display());
                }
                segments.push(other.to_owned());
            }
        }
    }
    Ok(segments)
}

fn apply_strip(segments: &[String], strip: &StripPath, prefix_segments: Option<&[String]>) -> Option<Vec<String>> {
    match strip {
        StripPath::None => Some(segments.to_vec()),
        StripPath::Prefix(_) => {
            let prefix = prefix_segments.unwrap_or(&[]);
            if prefix.is_empty() {
                return Some(segments.to_vec());
            }
            if segments.len() <= prefix.len() || segments[..prefix.len()] != *prefix {
                return None;
            }
            Some(segments[prefix.len()..].to_vec())
        }
        StripPath::Components(count) => {
            if segments.len() <= *count {
                return None;
            }
            Some(segments[*count..].to_vec())
        }
    }
}

fn validate_symlink_target(link_segments: &[String], target: &str, raw_path: &str, archive: &Path) -> Result<Vec<String>> {
    if target.is_empty() || target.starts_with(['/', '\\']) || target.contains(['\\', '\0']) {
        bail!("unsafe symlink target {target:?} for {raw_path} in {}", archive.display());
    }
    let mut resolved = link_segments[..link_segments.len().saturating_sub(1)].to_vec();
    for segment in target.split('/') {
        match segment {
            "" | "." => {}
            ".." => {
                if resolved.pop().is_none() {
                    bail!(
                        "symlink target {target:?} for {raw_path} in {} escapes the output directory",
                        archive.display()
                    );
                }
            }
            other => {
                if has_windows_drive_prefix(other) {
                    bail!("unsafe symlink target {target:?} for {raw_path} in {}", archive.display());
                }
                resolved.push(other.to_owned());
            }
        }
    }
    Ok(resolved)
}

const fn has_windows_drive_prefix(segment: &str) -> bool {
    let bytes = segment.as_bytes();
    bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':'
}

fn join_segments(root: &Path, segments: &[String]) -> PathBuf {
    let mut path = root.to_path_buf();
    for segment in segments {
        path.push(segment);
    }
    path
}

fn ensure_safe_dir_tree(root: &Path, segments: &[String], verified_dirs: &mut HashSet<PathBuf>) -> Result<()> {
    let mut current = root.to_path_buf();
    for segment in segments {
        current.push(segment);
        if verified_dirs.contains(&current) {
            continue;
        }
        match fs::symlink_metadata(&current) {
            Ok(meta) => {
                if meta.file_type().is_symlink() {
                    bail!("refusing to extract through symbolic link {}", current.display());
                }
                if !meta.file_type().is_dir() {
                    bail!("cannot create directory {}: a non-directory exists there", current.display());
                }
            }
            Err(error) if error.kind() == io::ErrorKind::NotFound => {
                fs::create_dir(&current).with_context(|| format!("cannot create {}", current.display()))?;
            }
            Err(error) => {
                return Err(error).with_context(|| format!("cannot inspect {}", current.display()));
            }
        }
        verified_dirs.insert(current.clone());
    }
    Ok(())
}

fn remove_existing_entry(path: &Path) -> Result<()> {
    match fs::symlink_metadata(path) {
        Ok(meta) => {
            if meta.file_type().is_dir() {
                bail!("cannot overwrite directory {} with a file or symlink", path.display());
            }
            fs::remove_file(path).with_context(|| format!("cannot replace {}", path.display()))
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("cannot inspect {}", path.display())),
    }
}

#[cfg(unix)]
fn set_file_mode(path: &Path, mode: u32) -> Result<()> {
    use std::os::unix::fs::PermissionsExt as _;
    if mode != 0 {
        fs::set_permissions(path, fs::Permissions::from_mode(mode))
            .with_context(|| format!("cannot set permissions on {}", path.display()))?;
    }
    Ok(())
}

#[cfg(not(unix))]
#[expect(clippy::unnecessary_wraps, reason = "Unix implementation returns Result<()>")]
const fn set_file_mode(_path: &Path, _mode: u32) -> Result<()> {
    Ok(())
}

#[cfg(unix)]
fn create_symlink(target: &str, link: &Path, _target_is_dir: bool) -> io::Result<()> {
    std::os::unix::fs::symlink(target, link)
}

#[cfg(windows)]
fn create_symlink(target: &str, link: &Path, target_is_dir: bool) -> io::Result<()> {
    let native = PathBuf::from(target.replace('/', "\\"));
    if target_is_dir {
        std::os::windows::fs::symlink_dir(&native, link)
    } else {
        std::os::windows::fs::symlink_file(&native, link)
    }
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

    let mut entries: BTreeMap<String, TarEntry> = BTreeMap::new();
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
                TarEntry::Link { target: target_str }
            } else if file_type.is_dir() {
                TarEntry::Directory { mode: ROOT_MODE }
            } else if file_type.is_file() {
                let meta = item.metadata().with_context(|| format!("cannot stat {}", path.display()))?;
                let executable = is_owner_executable(&meta) || (archive.is_executable)(&rel_slash);
                let mode = if executable { 0o755 } else { 0o644 };
                TarEntry::File {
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
    let ordered: Vec<(String, TarEntry)> = entries.into_iter().collect();
    let count = ordered.len();
    write_tar_gz(archive.out, root, archive.mtime, &ordered)?;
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

/// Converts a relative host path into a slash-separated UTF-8 path.
fn relative_slash(relative: &Path) -> Result<String> {
    let mut parts = Vec::new();
    for component in relative.components() {
        let part = component
            .as_os_str()
            .to_str()
            .with_context(|| format!("non-UTF-8 path {}", relative.display()))?;
        parts.push(part);
    }
    Ok(parts.join("/"))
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
