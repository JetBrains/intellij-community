// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Parallel `.zip` archive writer, central-directory reader, and entry comparison helpers.
//!
//! Entries are compressed in a bounded-memory sliding window via `rayon` and `flate2`, written in deterministic path
//! order with a pinned MS-DOS timestamp, UTF-8 filenames, Unix mode/symlink external attributes, and ZIP64 support
//! when limits are exceeded.

use std::collections::{BTreeMap, VecDeque};
use std::fs::{self, File};
use std::io::{BufWriter, Read as _, Seek as _, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::mpsc::{self, Receiver};

use anyhow::{Context as _, Result, bail};
use flate2::Compression;
use flate2::read::DeflateDecoder;
use flate2::write::DeflateEncoder;
use serde::Deserialize;
use walkdir::WalkDir;

const LOCAL_FILE_HEADER_SIG: u32 = 0x0403_4b50;
const CENTRAL_DIR_HEADER_SIG: u32 = 0x0201_4b50;
const ZIP64_EOCD_SIG: u32 = 0x0606_4b50;
const ZIP64_EOCD_LOCATOR_SIG: u32 = 0x0706_4b50;
const EOCD_SIG: u32 = 0x0605_4b50;
const ZIP64_EXTRA_ID: u16 = 0x0001;

const METHOD_STORED: u16 = 0;
const METHOD_DEFLATED: u16 = 8;
const FLAG_UTF8: u16 = 1 << 11;
const VERSION_UNIX_20: u16 = 0x0314;
const VERSION_UNIX_45: u16 = 0x032d;
const VERSION_NEEDED_20: u16 = 20;
const VERSION_NEEDED_45: u16 = 45;

pub const S_IFREG: u32 = 0o100_000;
pub const S_IFLNK: u32 = 0o120_000;
pub const LINK_MODE: u32 = 0o777;

const MAX_INFLIGHT_BYTES: u64 = 128 * 1024 * 1024;
const MAX_INFLIGHT_ENTRIES: usize = 256;

/// Payload source of a planned ZIP entry.
#[derive(Debug, Clone)]
pub enum ZipEntryContent {
    File(PathBuf),
    Symlink(String),
}

/// One entry to pack with [`write_planned_zip`].
#[derive(Debug, Clone)]
pub struct PlannedZipEntry {
    /// Path inside the zip archive (including any root prefix).
    pub archive_name: String,
    /// Payload source (file on disk or symlink target string).
    pub content: ZipEntryContent,
    /// Unix file type + permission bits (`S_IFREG | mode` or `S_IFLNK | 0o777`).
    pub unix_mode: u32,
    /// Uncompressed byte-size estimate used to bound in-flight memory during parallel compression.
    pub size_hint: u64,
}

struct CompressedEntry {
    archive_name: String,
    unix_mode: u32,
    method: u16,
    crc32: u32,
    uncompressed_size: u64,
    compressed_data: Vec<u8>,
}

struct CentralDirRecord {
    archive_name: String,
    unix_mode: u32,
    method: u16,
    crc32: u32,
    compressed_size: u64,
    uncompressed_size: u64,
    local_header_offset: u64,
}

/// Options for packing one or more directories into a deterministic `.zip` archive without `local-layout.json`.
pub struct DirectoryZipOptions<'a> {
    /// Source directories to pack, in order.
    pub dirs: &'a [PathBuf],
    /// Optional root prefix inside the archive (empty for no prefix).
    pub root: &'a str,
    /// Modification time of every entry, in seconds since the Unix epoch.
    pub mtime: u64,
    /// Deflate compression level (`0..=9`; `0` stores uncompressed entries, `6` is default).
    pub compression_level: u32,
    /// Output `.zip` archive path.
    pub out: &'a Path,
}

/// Packs one or more directories into a deterministic `.zip` archive in parallel batches.
///
/// Follows symbolic links and writes linked files and directories as regular files. Fails on broken or cyclic symbolic
/// links. Returns the number of entries written.
pub fn write_directory_zip(options: &DirectoryZipOptions<'_>) -> Result<usize> {
    validate_root(options.root)?;
    if options.compression_level > 9 {
        bail!("--compression-level={} must be between 0 and 9", options.compression_level);
    }
    if options.dirs.is_empty() {
        bail!("at least one --dir is required");
    }

    let mut by_name: BTreeMap<String, PlannedZipEntry> = BTreeMap::new();
    for dir in options.dirs {
        if !dir.is_dir() {
            bail!("{} is not a directory", dir.display());
        }
        for item in WalkDir::new(dir).min_depth(1).follow_links(true) {
            let item = item.with_context(|| format!("cannot walk {}", dir.display()))?;
            let file_type = item.file_type();
            if file_type.is_dir() {
                continue;
            }
            let path = item.path();
            let relative = path
                .strip_prefix(dir)
                .with_context(|| format!("cannot relativize {}", path.display()))?;
            let rel_slash = relative_slash(relative)?;
            if rel_slash.rsplit('/').next() == Some(".DS_Store") {
                continue;
            }
            let archive_name = qualify_name(options.root, &rel_slash);
            let entry = if file_type.is_file() {
                let meta = item.metadata().with_context(|| format!("cannot stat {}", path.display()))?;
                let mode = directory_file_mode(&meta);
                PlannedZipEntry {
                    archive_name: archive_name.clone(),
                    content: ZipEntryContent::File(path.to_path_buf()),
                    unix_mode: S_IFREG | mode,
                    size_hint: meta.len(),
                }
            } else {
                bail!("unsupported file type at {}", path.display());
            };
            by_name.insert(archive_name, entry);
        }
    }

    let planned: Vec<PlannedZipEntry> = by_name.into_values().collect();
    let count = planned.len();
    write_planned_zip(&planned, options.mtime, options.compression_level, options.out)?;
    Ok(count)
}

/// Options for packing entries described by a JSON manifest into a deterministic `.zip` archive.
pub struct SpecZipOptions<'a> {
    /// Path to a JSON array of `{ archiveName, sourceFile | symlinkTarget, unixMode? }` entries.
    pub spec: &'a Path,
    /// Modification time of every entry, in seconds since the Unix epoch.
    pub mtime: u64,
    /// Deflate compression level (`0..=9`; `0` stores uncompressed entries, `6` is default).
    pub compression_level: u32,
    /// Output `.zip` archive path.
    pub out: &'a Path,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ZipSpecEntry {
    archive_name: String,
    source_file: Option<PathBuf>,
    symlink_target: Option<String>,
    unix_mode: Option<u32>,
}

/// Packs entries listed in a JSON manifest (`options.spec`) into a deterministic `.zip` archive.
///
/// Supports regular files (`sourceFile`) and symbolic links (`symlinkTarget`, stored with `S_IFLNK | 0o777` by default)
/// with explicit or inferred Unix permissions. Rejects duplicate or malformed archive names and missing or non-regular
/// source files. Returns the number of entries written.
pub fn write_spec_zip(options: &SpecZipOptions<'_>) -> Result<usize> {
    if options.compression_level > 9 {
        bail!("--compression-level={} must be between 0 and 9", options.compression_level);
    }
    let raw = fs::read(options.spec).with_context(|| format!("cannot read {}", options.spec.display()))?;
    let spec_entries: Vec<ZipSpecEntry> =
        serde_json::from_slice(&raw).with_context(|| format!("cannot parse {}", options.spec.display()))?;

    let mut by_name: BTreeMap<String, PlannedZipEntry> = BTreeMap::new();
    for item in spec_entries {
        validate_archive_name(&item.archive_name)?;
        if by_name.contains_key(&item.archive_name) {
            bail!("duplicate archiveName '{}' in {}", item.archive_name, options.spec.display());
        }
        let entry = match (item.source_file, item.symlink_target) {
            (Some(source_file), None) => {
                let meta = fs::metadata(&source_file)
                    .with_context(|| format!("cannot stat {} for '{}'", source_file.display(), item.archive_name))?;
                if !meta.is_file() {
                    bail!("{} for '{}' is not a regular file", source_file.display(), item.archive_name);
                }
                let unix_mode = resolve_spec_file_mode(item.unix_mode, &meta, &item.archive_name)?;
                PlannedZipEntry {
                    archive_name: item.archive_name.clone(),
                    content: ZipEntryContent::File(source_file),
                    unix_mode,
                    size_hint: meta.len(),
                }
            }
            (None, Some(symlink_target)) => {
                if symlink_target.is_empty() {
                    bail!("symlinkTarget for '{}' must not be empty", item.archive_name);
                }
                let unix_mode = resolve_spec_symlink_mode(item.unix_mode, &item.archive_name)?;
                let size_hint = symlink_target.len() as u64;
                PlannedZipEntry {
                    archive_name: item.archive_name.clone(),
                    content: ZipEntryContent::Symlink(symlink_target),
                    unix_mode,
                    size_hint,
                }
            }
            (Some(_), Some(_)) => {
                bail!("entry '{}' sets both sourceFile and symlinkTarget", item.archive_name);
            }
            (None, None) => {
                bail!("entry '{}' must set sourceFile or symlinkTarget", item.archive_name);
            }
        };
        by_name.insert(item.archive_name, entry);
    }

    let planned: Vec<PlannedZipEntry> = by_name.into_values().collect();
    let count = planned.len();
    write_planned_zip(&planned, options.mtime, options.compression_level, options.out)?;
    Ok(count)
}

fn validate_archive_name(name: &str) -> Result<()> {
    if name.is_empty() {
        bail!("archiveName must not be empty");
    }
    if name.starts_with('/') || name.ends_with('/') || name.contains('\\') || name.contains('\0') {
        bail!("archiveName '{name}' is not a clean relative slash path");
    }
    for segment in name.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." {
            bail!("archiveName '{name}' must not contain empty or dot segments");
        }
    }
    Ok(())
}

fn resolve_spec_file_mode(explicit: Option<u32>, meta: &fs::Metadata, archive_name: &str) -> Result<u32> {
    match explicit {
        Some(mode) => {
            let file_type = mode & 0o170_000;
            if file_type != 0 && file_type != S_IFREG {
                bail!("entry '{archive_name}' sets non-regular unixMode {mode:#o} for a sourceFile");
            }
            Ok(S_IFREG | (mode & 0o7777))
        }
        None => Ok(S_IFREG | fs_file_mode(meta)),
    }
}

fn resolve_spec_symlink_mode(explicit: Option<u32>, archive_name: &str) -> Result<u32> {
    match explicit {
        Some(mode) => {
            let file_type = mode & 0o170_000;
            if file_type != 0 && file_type != S_IFLNK {
                bail!("entry '{archive_name}' sets non-symlink unixMode {mode:#o} for a symlinkTarget");
            }
            Ok(S_IFLNK | (mode & 0o7777))
        }
        None => Ok(S_IFLNK | LINK_MODE),
    }
}

#[cfg(unix)]
fn directory_file_mode(meta: &walkdir::Metadata) -> u32 {
    use walkdir::os::unix::PermissionsExt as _;
    if meta.permissions().mode() & 0o111 != 0 { 0o755 } else { 0o644 }
}

#[cfg(not(unix))]
const fn directory_file_mode(_meta: &walkdir::Metadata) -> u32 {
    0o644
}

#[cfg(unix)]
fn fs_file_mode(meta: &fs::Metadata) -> u32 {
    use std::os::unix::fs::PermissionsExt as _;
    if meta.permissions().mode() & 0o111 != 0 { 0o755 } else { 0o644 }
}

#[cfg(not(unix))]
const fn fs_file_mode(_meta: &fs::Metadata) -> u32 {
    0o644
}

/// Writes `planned` entries to `out` in parallel batches with deterministic headers and a pinned MS-DOS timestamp.
pub fn write_planned_zip(planned: &[PlannedZipEntry], mtime: u64, level: u32, out: &Path) -> Result<()> {
    if level > 9 {
        bail!("--compression-level={level} must be between 0 and 9");
    }
    let (dos_time, dos_date) = unix_to_dos_datetime(mtime);

    if let Some(parent) = out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let output = File::create(out).with_context(|| format!("cannot create {}", out.display()))?;
    let mut writer = BufWriter::with_capacity(1 << 20, output);
    let mut offset: u64 = 0;
    let mut records = Vec::with_capacity(planned.len());

    rayon::scope(|scope| -> Result<()> {
        let mut pending: VecDeque<(u64, Receiver<Result<CompressedEntry>>)> = VecDeque::new();
        let mut inflight_bytes: u64 = 0;

        let mut drain_one = |pending: &mut VecDeque<(u64, Receiver<Result<CompressedEntry>>)>, inflight_bytes: &mut u64| -> Result<()> {
            let Some((size_hint, receiver)) = pending.pop_front() else {
                return Ok(());
            };
            *inflight_bytes = inflight_bytes.saturating_sub(size_hint);
            let entry = receiver
                .recv()
                .map_err(|error| anyhow::anyhow!("zip compression worker stopped: {error}"))??;
            let compressed_size = entry.compressed_data.len() as u64;
            let local_offset = offset;
            offset += write_local_header(&mut writer, &entry, dos_time, dos_date)?;
            writer
                .write_all(&entry.compressed_data)
                .with_context(|| format!("cannot write {} to {}", entry.archive_name, out.display()))?;
            offset += compressed_size;
            records.push(CentralDirRecord {
                archive_name: entry.archive_name,
                unix_mode: entry.unix_mode,
                method: entry.method,
                crc32: entry.crc32,
                compressed_size,
                uncompressed_size: entry.uncompressed_size,
                local_header_offset: local_offset,
            });
            Ok(())
        };

        for entry in planned {
            while !pending.is_empty() {
                // Exclude the head entry from the byte budget so one huge file (e.g. libcef.dll)
                // does not block the remaining cores from compressing subsequent files.
                let front_bytes = pending.front().map_or(0, |&(bytes, _)| bytes);
                let tail_bytes = inflight_bytes.saturating_sub(front_bytes);
                if pending.len() < MAX_INFLIGHT_ENTRIES && tail_bytes.saturating_add(entry.size_hint) <= MAX_INFLIGHT_BYTES {
                    break;
                }
                drain_one(&mut pending, &mut inflight_bytes)?;
            }
            let (sender, receiver) = mpsc::sync_channel(1);
            scope.spawn(move |_| {
                let _ = sender.send(compress_entry(entry, level));
            });
            inflight_bytes = inflight_bytes.saturating_add(entry.size_hint);
            pending.push_back((entry.size_hint, receiver));
        }

        while !pending.is_empty() {
            drain_one(&mut pending, &mut inflight_bytes)?;
        }
        Ok(())
    })?;

    write_central_directory(&mut writer, &records, offset, dos_time, dos_date)?;
    writer.flush().with_context(|| format!("cannot finish {}", out.display()))
}

/// Validates that `root` is either empty or a clean relative slash path without empty or dot segments.
pub fn validate_root(root: &str) -> Result<()> {
    if root.is_empty() {
        return Ok(());
    }
    if root.starts_with('/') || root.ends_with('/') || root.contains('\\') || root.contains('\0') {
        bail!("the root directory '{root}' of the archive is not a clean relative slash path");
    }
    for segment in root.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." {
            bail!("the root directory '{root}' of the archive must not contain empty or dot segments");
        }
    }
    Ok(())
}

/// Joins an optional `root` prefix onto `relative` with `/`.
#[must_use]
pub fn qualify_name(root: &str, relative: &str) -> String {
    if root.is_empty() {
        relative.to_owned()
    } else {
        format!("{root}/{relative}")
    }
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

fn is_already_compressed_extension(name: &str) -> bool {
    let Some(ext) = Path::new(name).extension().and_then(|value| value.to_str()) else {
        return false;
    };
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "gz" | "tgz" | "xz" | "bz2" | "zst" | "lz4" | "7z" | "png" | "jpg" | "jpeg" | "webp" | "gif" | "woff2" | "mp4" | "ogg" | "br"
    )
}

fn compress_entry(entry: &PlannedZipEntry, level: u32) -> Result<CompressedEntry> {
    match &entry.content {
        ZipEntryContent::Symlink(target) => {
            let bytes = target.as_bytes().to_vec();
            let crc = crc32(&bytes);
            let uncompressed_size = bytes.len() as u64;
            Ok(CompressedEntry {
                archive_name: entry.archive_name.clone(),
                unix_mode: entry.unix_mode,
                method: METHOD_STORED,
                crc32: crc,
                uncompressed_size,
                compressed_data: bytes,
            })
        }
        ZipEntryContent::File(path) => {
            let data = fs::read(path).with_context(|| format!("cannot read {}", path.display()))?;
            let crc = crc32(&data);
            let uncompressed_size = data.len() as u64;
            if level == 0 || data.is_empty() || is_already_compressed_extension(&entry.archive_name) {
                return Ok(CompressedEntry {
                    archive_name: entry.archive_name.clone(),
                    unix_mode: entry.unix_mode,
                    method: METHOD_STORED,
                    crc32: crc,
                    uncompressed_size,
                    compressed_data: data,
                });
            }
            let mut encoder = DeflateEncoder::new(Vec::with_capacity(data.len() / 2), Compression::new(level));
            encoder
                .write_all(&data)
                .with_context(|| format!("cannot deflate {}", path.display()))?;
            let deflated = encoder
                .finish()
                .with_context(|| format!("cannot finish deflate of {}", path.display()))?;
            if deflated.len() < data.len() {
                Ok(CompressedEntry {
                    archive_name: entry.archive_name.clone(),
                    unix_mode: entry.unix_mode,
                    method: METHOD_DEFLATED,
                    crc32: crc,
                    uncompressed_size,
                    compressed_data: deflated,
                })
            } else {
                Ok(CompressedEntry {
                    archive_name: entry.archive_name.clone(),
                    unix_mode: entry.unix_mode,
                    method: METHOD_STORED,
                    crc32: crc,
                    uncompressed_size,
                    compressed_data: data,
                })
            }
        }
    }
}

fn write_local_header<W: Write>(writer: &mut W, entry: &CompressedEntry, dos_time: u16, dos_date: u16) -> Result<u64> {
    let name_bytes = entry.archive_name.as_bytes();
    let name_len = u16::try_from(name_bytes.len()).with_context(|| format!("entry name too long: {}", entry.archive_name))?;
    let compressed_size = entry.compressed_data.len() as u64;
    let needs_zip64 = compressed_size >= u64::from(u32::MAX) || entry.uncompressed_size >= u64::from(u32::MAX);
    let extra_len: u16 = if needs_zip64 { 20 } else { 0 };
    let version_needed = if needs_zip64 { VERSION_NEEDED_45 } else { VERSION_NEEDED_20 };
    // ZIP APPNOTE 4.5.3 requires both LFH size fields to be 0xFFFFFFFF whenever the LFH ZIP64 extra field is present.
    let (comp32, uncomp32) = if needs_zip64 {
        (u32::MAX, u32::MAX)
    } else {
        (
            u32::try_from(compressed_size).unwrap_or(u32::MAX),
            u32::try_from(entry.uncompressed_size).unwrap_or(u32::MAX),
        )
    };

    let mut header = Vec::with_capacity(30 + name_bytes.len() + usize::from(extra_len));
    header.extend_from_slice(&LOCAL_FILE_HEADER_SIG.to_le_bytes());
    header.extend_from_slice(&version_needed.to_le_bytes());
    header.extend_from_slice(&FLAG_UTF8.to_le_bytes());
    header.extend_from_slice(&entry.method.to_le_bytes());
    header.extend_from_slice(&dos_time.to_le_bytes());
    header.extend_from_slice(&dos_date.to_le_bytes());
    header.extend_from_slice(&entry.crc32.to_le_bytes());
    header.extend_from_slice(&comp32.to_le_bytes());
    header.extend_from_slice(&uncomp32.to_le_bytes());
    header.extend_from_slice(&name_len.to_le_bytes());
    header.extend_from_slice(&extra_len.to_le_bytes());
    header.extend_from_slice(name_bytes);
    if needs_zip64 {
        header.extend_from_slice(&ZIP64_EXTRA_ID.to_le_bytes());
        header.extend_from_slice(&16u16.to_le_bytes());
        header.extend_from_slice(&entry.uncompressed_size.to_le_bytes());
        header.extend_from_slice(&compressed_size.to_le_bytes());
    }
    writer.write_all(&header)?;
    Ok(header.len() as u64)
}

fn write_central_directory<W: Write>(
    writer: &mut W,
    records: &[CentralDirRecord],
    cd_offset: u64,
    dos_time: u16,
    dos_date: u16,
) -> Result<()> {
    let mut cd_size: u64 = 0;
    for record in records {
        let name_bytes = record.archive_name.as_bytes();
        let name_len = u16::try_from(name_bytes.len()).with_context(|| format!("entry name too long: {}", record.archive_name))?;
        let need_uncomp = record.uncompressed_size >= u64::from(u32::MAX);
        let need_comp = record.compressed_size >= u64::from(u32::MAX);
        let need_offset = record.local_header_offset >= u64::from(u32::MAX);
        let needs_zip64 = need_uncomp || need_comp || need_offset;

        let mut extra = Vec::new();
        if needs_zip64 {
            let mut body = Vec::new();
            if need_uncomp {
                body.extend_from_slice(&record.uncompressed_size.to_le_bytes());
            }
            if need_comp {
                body.extend_from_slice(&record.compressed_size.to_le_bytes());
            }
            if need_offset {
                body.extend_from_slice(&record.local_header_offset.to_le_bytes());
            }
            extra.extend_from_slice(&ZIP64_EXTRA_ID.to_le_bytes());
            extra.extend_from_slice(&u16::try_from(body.len()).unwrap_or(u16::MAX).to_le_bytes());
            extra.extend_from_slice(&body);
        }

        let version_made_by = if needs_zip64 { VERSION_UNIX_45 } else { VERSION_UNIX_20 };
        let version_needed = if needs_zip64 { VERSION_NEEDED_45 } else { VERSION_NEEDED_20 };
        let comp32 = u32::try_from(record.compressed_size).unwrap_or(u32::MAX);
        let uncomp32 = u32::try_from(record.uncompressed_size).unwrap_or(u32::MAX);
        let offset32 = u32::try_from(record.local_header_offset).unwrap_or(u32::MAX);
        let external_attrs = record.unix_mode << 16;

        let mut header = Vec::with_capacity(46 + name_bytes.len() + extra.len());
        header.extend_from_slice(&CENTRAL_DIR_HEADER_SIG.to_le_bytes());
        header.extend_from_slice(&version_made_by.to_le_bytes());
        header.extend_from_slice(&version_needed.to_le_bytes());
        header.extend_from_slice(&FLAG_UTF8.to_le_bytes());
        header.extend_from_slice(&record.method.to_le_bytes());
        header.extend_from_slice(&dos_time.to_le_bytes());
        header.extend_from_slice(&dos_date.to_le_bytes());
        header.extend_from_slice(&record.crc32.to_le_bytes());
        header.extend_from_slice(&comp32.to_le_bytes());
        header.extend_from_slice(&uncomp32.to_le_bytes());
        header.extend_from_slice(&name_len.to_le_bytes());
        header.extend_from_slice(&u16::try_from(extra.len()).unwrap_or(u16::MAX).to_le_bytes());
        header.extend_from_slice(&0u16.to_le_bytes()); // comment len
        header.extend_from_slice(&0u16.to_le_bytes()); // disk number
        header.extend_from_slice(&0u16.to_le_bytes()); // internal attrs
        header.extend_from_slice(&external_attrs.to_le_bytes());
        header.extend_from_slice(&offset32.to_le_bytes());
        header.extend_from_slice(name_bytes);
        header.extend_from_slice(&extra);
        writer.write_all(&header)?;
        cd_size += header.len() as u64;
    }

    let entry_count = records.len() as u64;
    let needs_zip64_eocd = entry_count >= u64::from(u16::MAX) || cd_size >= u64::from(u32::MAX) || cd_offset >= u64::from(u32::MAX);
    if needs_zip64_eocd {
        let zip64_eocd_offset = cd_offset + cd_size;
        let mut z64 = Vec::with_capacity(56);
        z64.extend_from_slice(&ZIP64_EOCD_SIG.to_le_bytes());
        z64.extend_from_slice(&44u64.to_le_bytes());
        z64.extend_from_slice(&VERSION_UNIX_45.to_le_bytes());
        z64.extend_from_slice(&VERSION_NEEDED_45.to_le_bytes());
        z64.extend_from_slice(&0u32.to_le_bytes());
        z64.extend_from_slice(&0u32.to_le_bytes());
        z64.extend_from_slice(&entry_count.to_le_bytes());
        z64.extend_from_slice(&entry_count.to_le_bytes());
        z64.extend_from_slice(&cd_size.to_le_bytes());
        z64.extend_from_slice(&cd_offset.to_le_bytes());
        writer.write_all(&z64)?;

        let mut locator = Vec::with_capacity(20);
        locator.extend_from_slice(&ZIP64_EOCD_LOCATOR_SIG.to_le_bytes());
        locator.extend_from_slice(&0u32.to_le_bytes());
        locator.extend_from_slice(&zip64_eocd_offset.to_le_bytes());
        locator.extend_from_slice(&1u32.to_le_bytes());
        writer.write_all(&locator)?;
    }

    let entries16 = u16::try_from(entry_count).unwrap_or(u16::MAX);
    let cd_size32 = u32::try_from(cd_size).unwrap_or(u32::MAX);
    let cd_offset32 = u32::try_from(cd_offset).unwrap_or(u32::MAX);

    let mut eocd = Vec::with_capacity(22);
    eocd.extend_from_slice(&EOCD_SIG.to_le_bytes());
    eocd.extend_from_slice(&0u16.to_le_bytes());
    eocd.extend_from_slice(&0u16.to_le_bytes());
    eocd.extend_from_slice(&entries16.to_le_bytes());
    eocd.extend_from_slice(&entries16.to_le_bytes());
    eocd.extend_from_slice(&cd_size32.to_le_bytes());
    eocd.extend_from_slice(&cd_offset32.to_le_bytes());
    eocd.extend_from_slice(&0u16.to_le_bytes());
    writer.write_all(&eocd)?;
    Ok(())
}

/// Converts a Unix timestamp (UTC seconds) to `(dos_time, dos_date)`, clamping years to `1980..=2107`.
#[expect(
    clippy::cast_possible_truncation,
    clippy::cast_sign_loss,
    clippy::cast_possible_wrap,
    reason = "year, month, day, hour, minute, and second are bounded to MS-DOS bit fields"
)]
pub(crate) fn unix_to_dos_datetime(mtime: u64) -> (u16, u16) {
    let secs_per_day = 86_400u64;
    let days = (mtime / secs_per_day) as i64;
    let secs = (mtime % secs_per_day) as u32;

    // Howard Hinnant's civil-from-days algorithm (epoch 1970-01-01).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let mut year = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = (doy - (153 * mp + 2) / 5 + 1) as u16;
    let month = if mp < 10 { mp + 3 } else { mp - 9 } as u16;
    if month <= 2 {
        year += 1;
    }

    if year < 1980 {
        return (0, (1 << 5) | 1); // 1980-01-01 00:00:00
    }
    let clamped_year = (year.min(2107) - 1980) as u16;
    let hour = (secs / 3600) as u16;
    let minute = ((secs % 3600) / 60) as u16;
    let second2 = ((secs % 60) / 2) as u16;

    let dos_time = (hour << 11) | (minute << 5) | second2;
    let dos_date = (clamped_year << 9) | (month << 5) | day;
    (dos_time, dos_date)
}

#[derive(Debug, Clone)]
pub struct ZipEntryLocation {
    pub name: String,
    pub unix_mode: u32,
    pub method: u16,
    pub crc32: u32,
    pub compressed_size: u64,
    pub uncompressed_size: u64,
    pub local_header_offset: u64,
}

/// Reads the central directory of `archive`, returning `(entry_name, unix_mode)` pairs in archive order.
pub fn read_central_directory(archive: &Path) -> Result<Vec<(String, u32)>> {
    Ok(list_zip_entries(archive)?
        .into_iter()
        .map(|entry| (entry.name, entry.unix_mode))
        .collect())
}

pub fn list_zip_entries(archive: &Path) -> Result<Vec<ZipEntryLocation>> {
    let mut file = File::open(archive).with_context(|| format!("cannot open {}", archive.display()))?;
    let file_len = file.metadata().with_context(|| format!("cannot stat {}", archive.display()))?.len();
    if file_len < 22 {
        bail!("{} is too small to be a zip archive", archive.display());
    }
    let tail_len = file_len.min(65_535 + 22 + 20);
    let tail_start = file_len - tail_len;
    file.seek(SeekFrom::Start(tail_start))?;
    let mut tail = vec![0u8; usize::try_from(tail_len).context("zip tail too large")?];
    file.read_exact(&mut tail)?;

    let eocd_pos = (0..=tail.len() - 22)
        .rev()
        .find(|&pos| read_u32(&tail, pos) == EOCD_SIG)
        .with_context(|| format!("{} has no ZIP end-of-central-directory record", archive.display()))?;

    let mut entry_count = u64::from(read_u16(&tail, eocd_pos + 10));
    let mut cd_size = u64::from(read_u32(&tail, eocd_pos + 12));
    let mut cd_offset = u64::from(read_u32(&tail, eocd_pos + 16));

    if entry_count == u64::from(u16::MAX) || cd_size == u64::from(u32::MAX) || cd_offset == u64::from(u32::MAX) {
        if eocd_pos < 20 || read_u32(&tail, eocd_pos - 20) != ZIP64_EOCD_LOCATOR_SIG {
            bail!("{} uses ZIP64 sentinel values without a ZIP64 locator", archive.display());
        }
        let z64_offset = read_u64(&tail, eocd_pos - 12);
        file.seek(SeekFrom::Start(z64_offset))?;
        let mut z64 = [0u8; 56];
        file.read_exact(&mut z64)?;
        if read_u32(&z64, 0) != ZIP64_EOCD_SIG {
            bail!("{} has an invalid ZIP64 EOCD signature", archive.display());
        }
        entry_count = read_u64(&z64, 32);
        cd_size = read_u64(&z64, 40);
        cd_offset = read_u64(&z64, 48);
    }

    file.seek(SeekFrom::Start(cd_offset))?;
    let mut cd = vec![0u8; usize::try_from(cd_size).context("central directory too large")?];
    file.read_exact(&mut cd)?;

    let mut entries = Vec::with_capacity(usize::try_from(entry_count).unwrap_or(0));
    let mut pos = 0usize;
    for _ in 0..entry_count {
        if pos + 46 > cd.len() || read_u32(&cd, pos) != CENTRAL_DIR_HEADER_SIG {
            bail!("{} has a truncated or corrupt central directory", archive.display());
        }
        let method = read_u16(&cd, pos + 10);
        let crc32 = read_u32(&cd, pos + 16);
        let mut compressed_size = u64::from(read_u32(&cd, pos + 20));
        let mut uncompressed_size = u64::from(read_u32(&cd, pos + 24));
        let name_len = usize::from(read_u16(&cd, pos + 28));
        let extra_len = usize::from(read_u16(&cd, pos + 30));
        let comment_len = usize::from(read_u16(&cd, pos + 32));
        let external_attrs = read_u32(&cd, pos + 38);
        let mut local_header_offset = u64::from(read_u32(&cd, pos + 42));
        let name_start = pos + 46;
        let name_end = name_start + name_len;
        let extra_end = name_end + extra_len;
        if extra_end + comment_len > cd.len() {
            bail!("{} has a central directory entry past EOF", archive.display());
        }
        if uncompressed_size == u64::from(u32::MAX) || compressed_size == u64::from(u32::MAX) || local_header_offset == u64::from(u32::MAX)
        {
            parse_zip64_extra(
                &cd[name_end..extra_end],
                &mut uncompressed_size,
                &mut compressed_size,
                &mut local_header_offset,
            )?;
        }
        let name = std::str::from_utf8(&cd[name_start..name_end])
            .with_context(|| format!("non-UTF-8 entry name in {}", archive.display()))?
            .to_owned();
        entries.push(ZipEntryLocation {
            name,
            unix_mode: external_attrs >> 16,
            method,
            crc32,
            compressed_size,
            uncompressed_size,
            local_header_offset,
        });
        pos = extra_end + comment_len;
    }
    Ok(entries)
}

fn parse_zip64_extra(extra: &[u8], uncompressed_size: &mut u64, compressed_size: &mut u64, local_header_offset: &mut u64) -> Result<()> {
    let mut offset = 0usize;
    while offset + 4 <= extra.len() {
        let id = read_u16(extra, offset);
        let size = usize::from(read_u16(extra, offset + 2));
        let start = offset + 4;
        let end = start + size;
        if end > extra.len() {
            bail!("truncated ZIP extra field");
        }
        if id == ZIP64_EXTRA_ID {
            let mut cursor = start;
            if *uncompressed_size == u64::from(u32::MAX) {
                if cursor + 8 > end {
                    bail!("truncated ZIP64 uncompressed size");
                }
                *uncompressed_size = read_u64(extra, cursor);
                cursor += 8;
            }
            if *compressed_size == u64::from(u32::MAX) {
                if cursor + 8 > end {
                    bail!("truncated ZIP64 compressed size");
                }
                *compressed_size = read_u64(extra, cursor);
                cursor += 8;
            }
            if *local_header_offset == u64::from(u32::MAX) {
                if cursor + 8 > end {
                    bail!("truncated ZIP64 local header offset");
                }
                *local_header_offset = read_u64(extra, cursor);
            }
            return Ok(());
        }
        offset = end;
    }
    bail!("ZIP64 sentinel value without ZIP64 extra field");
}

/// Reads and decompresses `entry` inside an already-open ZIP `zip_file`.
pub fn read_zip_entry(zip_file: &mut File, archive: &Path, entry: &ZipEntryLocation) -> Result<Vec<u8>> {
    zip_file.seek(SeekFrom::Start(entry.local_header_offset))?;
    let mut lfh = [0u8; 30];
    zip_file.read_exact(&mut lfh)?;
    if read_u32(&lfh, 0) != LOCAL_FILE_HEADER_SIG {
        bail!("invalid local file header for {} in {}", entry.name, archive.display());
    }
    let lfh_name_len = u64::from(read_u16(&lfh, 26));
    let lfh_extra_len = u64::from(read_u16(&lfh, 28));
    let data_offset = entry.local_header_offset + 30 + lfh_name_len + lfh_extra_len;
    zip_file.seek(SeekFrom::Start(data_offset))?;

    let mut out = Vec::new();
    let bounded = zip_file.take(entry.compressed_size);
    match entry.method {
        METHOD_STORED => {
            let mut reader = bounded;
            reader.read_to_end(&mut out)?;
        }
        METHOD_DEFLATED => {
            let mut decoder = DeflateDecoder::new(bounded);
            decoder.read_to_end(&mut out)?;
        }
        other => bail!("unsupported ZIP compression method {other} for {}", entry.name),
    }
    Ok(out)
}

/// Returns `true` if `reader` yields byte-identical contents to `entry` inside an already-open ZIP `zip_file`.
pub fn zip_entry_matches_reader(zip_file: &mut File, archive: &Path, entry: &ZipEntryLocation, reader: impl std::io::Read) -> Result<bool> {
    zip_file.seek(SeekFrom::Start(entry.local_header_offset))?;
    let mut lfh = [0u8; 30];
    zip_file.read_exact(&mut lfh)?;
    if read_u32(&lfh, 0) != LOCAL_FILE_HEADER_SIG {
        bail!("invalid local file header for {} in {}", entry.name, archive.display());
    }
    let lfh_name_len = u64::from(read_u16(&lfh, 26));
    let lfh_extra_len = u64::from(read_u16(&lfh, 28));
    let data_offset = entry.local_header_offset + 30 + lfh_name_len + lfh_extra_len;
    zip_file.seek(SeekFrom::Start(data_offset))?;

    let bounded = zip_file.take(entry.compressed_size);
    match entry.method {
        METHOD_STORED => compare_readers(bounded, reader),
        METHOD_DEFLATED => compare_readers(DeflateDecoder::new(bounded), reader),
        other => bail!("unsupported ZIP compression method {other} for {}", entry.name),
    }
}

fn compare_readers(mut first: impl std::io::Read, mut second: impl std::io::Read) -> Result<bool> {
    let mut buf1 = vec![0u8; 64 * 1024];
    let mut buf2 = vec![0u8; 64 * 1024];
    loop {
        let n1 = read_full(&mut first, &mut buf1)?;
        let n2 = read_full(&mut second, &mut buf2)?;
        if n1 != n2 || buf1[..n1] != buf2[..n2] {
            return Ok(false);
        }
        if n1 == 0 {
            return Ok(true);
        }
    }
}

fn read_full(reader: &mut impl std::io::Read, buf: &mut [u8]) -> Result<usize> {
    let mut total = 0usize;
    while total < buf.len() {
        let read = reader.read(&mut buf[total..])?;
        if read == 0 {
            break;
        }
        total += read;
    }
    Ok(total)
}

const fn read_u16(bytes: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes([bytes[offset], bytes[offset + 1]])
}

const fn read_u32(bytes: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes([bytes[offset], bytes[offset + 1], bytes[offset + 2], bytes[offset + 3]])
}

const fn read_u64(bytes: &[u8], offset: usize) -> u64 {
    u64::from_le_bytes([
        bytes[offset],
        bytes[offset + 1],
        bytes[offset + 2],
        bytes[offset + 3],
        bytes[offset + 4],
        bytes[offset + 5],
        bytes[offset + 6],
        bytes[offset + 7],
    ])
}

fn crc32(data: &[u8]) -> u32 {
    let mut crc = flate2::Crc::new();
    crc.update(data);
    crc.sum()
}

#[cfg(test)]
mod tests;
