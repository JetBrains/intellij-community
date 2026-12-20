// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Archive readers for `archive-tree`: `.zip` and `.jar`, `.zip.zst`, and `.tar.gz`.

use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::{self, BufRead, BufReader, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, anyhow, bail};
use zip::read::HasZipMetadata;
use zip::{CompressionMethod, System, ZipArchive};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum EntryKind {
    File,
    Directory,
    Symlink,
}

pub(crate) struct DeflateStream {
    pub(crate) data: Vec<u8>,
    pub(crate) crc: u32,
    pub(crate) size: u32,
}

trait EntryContent {
    fn read(&mut self) -> Result<Vec<u8>>;

    fn deflate(&mut self) -> Result<DeflateStream> {
        bail!("the entry is not a zip entry")
    }
}

pub(crate) struct ArchiveEntry<'a> {
    pub(crate) name: String,
    pub(crate) kind: EntryKind,
    pub(crate) mode: u32,
    pub(crate) target: String,
    content: &'a mut dyn EntryContent,
}

impl ArchiveEntry<'_> {
    pub(crate) fn content(&mut self) -> Result<Vec<u8>> {
        self.content.read()
    }

    pub(crate) fn deflate(&mut self) -> Result<DeflateStream> {
        self.content.deflate()
    }
}

pub(crate) type Visitor<'v> = dyn for<'e> FnMut(&mut ArchiveEntry<'e>) -> Result<()> + 'v;

pub(crate) enum LayoutArchive {
    Zip {
        archive: ZipArchive<BufReader<File>>,
        streamed: bool,
    },
    Tar {
        file: PathBuf,
        hard_link_targets: Option<HashSet<String>>,
    },
}

impl LayoutArchive {
    pub(crate) fn open(file: &Path) -> Result<Self> {
        let name = file.file_name().map_or_default(|name| name.to_string_lossy().to_lowercase());
        if name.ends_with(".zip") || name.ends_with(".jar") {
            let input = File::open(file).with_context(|| file.display().to_string())?;
            return Ok(Self::Zip {
                archive: open_zip(input, file)?,
                streamed: false,
            });
        }
        if name.ends_with(".zip.zst") {
            return Ok(Self::Zip {
                archive: open_zip(decode_zstd_archive(file)?, file)?,
                streamed: true,
            });
        }
        if name.ends_with(".tar.gz") {
            return Ok(Self::Tar {
                file: file.to_path_buf(),
                hard_link_targets: None,
            });
        }
        bail!("unsupported layout archive {:?}", file.display().to_string())
    }

    pub(crate) const fn rejects_duplicates(&self) -> bool {
        matches!(self, Self::Zip { streamed: true, .. })
    }

    pub(crate) fn visit(&mut self, visit: &mut Visitor<'_>) -> Result<()> {
        match self {
            Self::Zip { archive, streamed } => visit_zip(archive, *streamed, visit),
            Self::Tar { file, hard_link_targets } => visit_tar(file, hard_link_targets, visit),
        }
    }
}

fn open_zip(input: File, file: &Path) -> Result<ZipArchive<BufReader<File>>> {
    let names = input.try_clone().with_context(|| file.display().to_string())?;
    let archive = ZipArchive::new(BufReader::new(input)).map_err(|error| anyhow!("{}: {error}", file.display()))?;
    refuse_repeated_names(names, file, archive.central_directory_start())?;
    Ok(archive)
}

fn refuse_repeated_names(input: File, file: &Path, directory_start: u64) -> Result<()> {
    let mut input = BufReader::new(input);
    input
        .seek(SeekFrom::Start(directory_start))
        .with_context(|| file.display().to_string())?;
    let mut names = HashSet::new();
    let mut header = [0; 46];
    while input.read_exact(&mut header).is_ok() && header[..4] == *b"PK\x01\x02" {
        let field = |at: usize| u16::from_le_bytes([header[at], header[at + 1]]);
        let mut name = vec![0; usize::from(field(28))];
        input.read_exact(&mut name).with_context(|| file.display().to_string())?;
        input
            .seek_relative(i64::from(field(30)) + i64::from(field(32)))
            .with_context(|| file.display().to_string())?;
        if names.contains(&name) {
            bail!(
                "{}: the zip repeats the entry name {:?}",
                file.display(),
                String::from_utf8_lossy(&name)
            );
        }
        names.insert(name);
    }
    Ok(())
}

fn decode_zstd_archive(file: &Path) -> Result<File> {
    let input = File::open(file).with_context(|| file.display().to_string())?;
    let mut input = BufReader::new(input);
    let mut decoder = ruzstd::decoding::StreamingDecoder::new(&mut input).map_err(|error| anyhow!("{}: {error}", file.display()))?;
    let mut output = tempfile::tempfile().context("cannot create the temporary file of a decoded archive")?;
    io::copy(&mut decoder, &mut output).map_err(|error| anyhow!("{}: {error}", file.display()))?;
    let frame = decoder.into_frame_decoder();
    if let Some(expected) = frame.get_checksum_from_data()
        && frame.get_calculated_checksum() != Some(expected)
    {
        bail!("{}: the zstd content checksum does not match", file.display());
    }
    if !input.fill_buf().with_context(|| file.display().to_string())?.is_empty() {
        bail!("{}: the archive holds data after its zstd frame", file.display());
    }
    Ok(output)
}

struct ZipContent<'z> {
    archive: &'z mut ZipArchive<BufReader<File>>,
    index: usize,
}

impl EntryContent for ZipContent<'_> {
    fn read(&mut self) -> Result<Vec<u8>> {
        let mut entry = self.archive.by_index(self.index).map_err(|error| anyhow!("{error}"))?;
        let mut data = Vec::with_capacity(usize::try_from(entry.size()).unwrap_or(0));
        entry.read_to_end(&mut data)?;
        Ok(data)
    }

    fn deflate(&mut self) -> Result<DeflateStream> {
        let mut entry = self.archive.by_index_raw(self.index).map_err(|error| anyhow!("{error}"))?;
        let Ok(size) = u32::try_from(entry.size()) else {
            bail!("{} is larger than 4 GiB", entry.name().map_err(|error| anyhow!("{error}"))?);
        };
        let crc = entry.crc32();
        let method = entry.compression();
        let mut data = Vec::with_capacity(usize::try_from(entry.compressed_size()).unwrap_or(0));
        entry.read_to_end(&mut data)?;
        let data = match method {
            CompressionMethod::Deflated => data,
            CompressionMethod::Stored => stored_deflate_blocks(&data),
            method => bail!(
                "{} uses compression method {method:?}, not deflate",
                entry.name().map_err(|error| anyhow!("{error}"))?
            ),
        };
        Ok(DeflateStream { data, crc, size })
    }
}

fn stored_deflate_blocks(data: &[u8]) -> Vec<u8> {
    const MAX_BLOCK: usize = u16::MAX as usize;
    let mut blocks = Vec::with_capacity(data.len() + 5 * (data.len() / MAX_BLOCK + 1));
    let mut chunks = data.chunks(MAX_BLOCK).peekable();
    if chunks.peek().is_none() {
        blocks.extend_from_slice(&[1, 0, 0, 0xff, 0xff]);
        return blocks;
    }
    while let Some(chunk) = chunks.next() {
        let length = u16::try_from(chunk.len()).expect("a chunk is at most MAX_BLOCK bytes");
        blocks.push(u8::from(chunks.peek().is_none()));
        blocks.extend_from_slice(&length.to_le_bytes());
        blocks.extend_from_slice(&(!length).to_le_bytes());
        blocks.extend_from_slice(chunk);
    }
    blocks
}

pub(crate) const GZIP_MEMBER_HEADER: [u8; 10] = [0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 255];

pub(crate) fn gzip_member(stream: &DeflateStream) -> Vec<u8> {
    let mut member = Vec::with_capacity(GZIP_MEMBER_HEADER.len() + stream.data.len() + 8);
    member.extend_from_slice(&GZIP_MEMBER_HEADER);
    member.extend_from_slice(&stream.data);
    member.extend_from_slice(&stream.crc.to_le_bytes());
    member.extend_from_slice(&stream.size.to_le_bytes());
    member
}

fn visit_zip(archive: &mut ZipArchive<BufReader<File>>, streamed: bool, visit: &mut Visitor<'_>) -> Result<()> {
    for index in 0..archive.len() {
        let (raw_name, unix_mode) = {
            let entry = archive.by_index_raw(index).map_err(|error| anyhow!("{error}"))?;
            let metadata = entry.get_metadata();
            let unix = matches!(metadata.system, System::Unix | System::OsDarwin);
            (
                entry.name_raw().to_vec(),
                (unix && !streamed).then_some(metadata.external_attributes >> 16),
            )
        };
        let raw_name = match String::from_utf8(raw_name) {
            Ok(name) => name,
            Err(error) => bail!(
                "unsafe archive path: unsafe relative path {:?}",
                String::from_utf8_lossy(error.as_bytes())
            ),
        };
        let Some(name) = normalize_archive_name(&raw_name)? else {
            continue;
        };
        let mut kind = EntryKind::File;
        let mut mode = 0;
        if let Some(unix_mode) = unix_mode {
            mode = unix_mode & 0o777;
            if unix_mode & 0o170_000 == 0o120_000 {
                kind = EntryKind::Symlink;
            }
        }
        if kind != EntryKind::Symlink && raw_name.ends_with('/') {
            kind = EntryKind::Directory;
        }
        let mut content = ZipContent { archive, index };
        let target = if kind == EntryKind::Symlink {
            String::from_utf8(content.read()?).with_context(|| format!("the link {raw_name:?} has a target that is not UTF-8"))?
        } else {
            String::new()
        };
        let mut entry = ArchiveEntry {
            name,
            kind,
            mode,
            target,
            content: &mut content,
        };
        visit(&mut entry)?;
    }
    Ok(())
}

fn open_tar(file: &Path) -> Result<tar::Archive<flate2::read::GzDecoder<BufReader<File>>>> {
    let input = File::open(file).with_context(|| file.display().to_string())?;
    Ok(tar::Archive::new(flate2::read::GzDecoder::new(BufReader::new(input))))
}

enum TarContent<'b, 'f> {
    Stream(&'b mut dyn Read),
    Retained(&'b [u8]),
    HardLink { links: &'b mut HardLinks<'f>, target: String },
    None,
}

impl EntryContent for TarContent<'_, '_> {
    fn read(&mut self) -> Result<Vec<u8>> {
        match self {
            TarContent::Stream(entry) => {
                let mut data = Vec::new();
                entry.read_to_end(&mut data)?;
                Ok(data)
            }
            TarContent::Retained(data) => Ok(data.to_vec()),
            TarContent::HardLink { links, target } => links.read(target),
            TarContent::None => bail!("the entry has no content"),
        }
    }
}

struct HardLinks<'f> {
    file: &'f Path,
    targets: HashSet<String>,
    complete: bool,
    retained: HashMap<String, Vec<u8>>,
    position: usize,
}

impl HardLinks<'_> {
    fn read(&mut self, target: &str) -> Result<Vec<u8>> {
        if !self.complete && !self.retained.contains_key(target) {
            self.targets = scan_hard_link_targets(self.file)?;
            self.retained.extend(read_tar_files(self.file, &self.targets, self.position)?);
            self.complete = true;
        }
        match self.retained.get(target) {
            Some(data) => Ok(data.clone()),
            None => read_tar_entry(self.file, target),
        }
    }
}

fn tar_error(file: &Path, error: &io::Error) -> anyhow::Error {
    anyhow!("{}: {error}", file.display())
}

fn visit_tar(file: &Path, hard_link_targets: &mut Option<HashSet<String>>, visit: &mut Visitor<'_>) -> Result<()> {
    let mut archive = open_tar(file)?;
    let mut links = HardLinks {
        file,
        complete: hard_link_targets.is_some(),
        targets: hard_link_targets.take().unwrap_or_default(),
        retained: HashMap::new(),
        position: 0,
    };
    let mut resolved: HashMap<String, String> = HashMap::new();
    for (position, entry) in archive.entries().map_err(|error| tar_error(file, &error))?.enumerate() {
        let mut entry = entry.map_err(|error| tar_error(file, &error))?;
        links.position = position;
        let raw_name = tar_text(&entry.path_bytes(), file)?;
        let Some(name) = normalize_archive_name(&raw_name)? else {
            continue;
        };
        let header = entry.header();
        let mode = header.mode().map_err(|error| tar_error(file, &error))? & 0o777;
        let entry_type = header.entry_type();
        let link_name = match entry.link_name_bytes() {
            Some(bytes) => tar_text(&bytes, file)?,
            None => String::new(),
        };
        let (kind, target) = match entry_type {
            tar::EntryType::Symlink => (EntryKind::Symlink, link_name.clone()),
            tar::EntryType::Directory => (EntryKind::Directory, String::new()),
            tar::EntryType::Regular if raw_name.ends_with('/') => (EntryKind::Directory, String::new()),
            tar::EntryType::Regular | tar::EntryType::Link => (EntryKind::File, String::new()),
            _ => bail!("unsupported archive entry {raw_name:?} in {}", file.display()),
        };
        let mut hard_link = None;
        if entry_type == tar::EntryType::Link {
            let Ok(Some(target)) = normalize_archive_name(&link_name) else {
                bail!("hard link {raw_name:?} in {} has the unsafe target {link_name:?}", file.display())
            };
            let target = resolved.get(&target).cloned().unwrap_or(target);
            resolved.insert(name.clone(), target.clone());
            links.targets.insert(target.clone());
            hard_link = Some(target);
        } else if kind == EntryKind::File && links.targets.contains(&name) {
            let mut data = Vec::new();
            entry
                .read_to_end(&mut data)
                .map_err(|error| anyhow!("{}: {raw_name}: {error}", file.display()))?;
            links.retained.insert(name.clone(), data);
        }
        let mut content = match hard_link {
            Some(target) => TarContent::HardLink { links: &mut links, target },
            None if kind != EntryKind::File => TarContent::None,
            None => match links.retained.get(&name) {
                Some(data) => TarContent::Retained(data),
                None => TarContent::Stream(&mut entry),
            },
        };
        let mut archive_entry = ArchiveEntry {
            name,
            kind,
            mode,
            target,
            content: &mut content,
        };
        visit(&mut archive_entry)?;
    }
    *hard_link_targets = Some(links.targets);
    Ok(())
}

fn scan_hard_link_targets(file: &Path) -> Result<HashSet<String>> {
    let mut archive = open_tar(file)?;
    let mut targets = HashSet::new();
    let mut resolved: HashMap<String, String> = HashMap::new();
    let Ok(entries) = archive.entries() else {
        return Ok(targets);
    };
    for entry in entries {
        let Ok(entry) = entry else { break };
        if entry.header().entry_type() != tar::EntryType::Link {
            continue;
        }
        let name = tar_name(&entry.path_bytes());
        let target = entry.link_name_bytes().and_then(|target| tar_name(&target));
        if let (Some(name), Some(target)) = (name, target) {
            let target = resolved.get(&target).cloned().unwrap_or(target);
            resolved.insert(name, target.clone());
            targets.insert(target);
        }
    }
    Ok(targets)
}

fn read_tar_files(file: &Path, targets: &HashSet<String>, end: usize) -> Result<HashMap<String, Vec<u8>>> {
    let mut archive = open_tar(file)?;
    let mut files = HashMap::new();
    for entry in archive.entries().map_err(|error| tar_error(file, &error))?.take(end) {
        let mut entry = entry.map_err(|error| tar_error(file, &error))?;
        if entry.header().entry_type() != tar::EntryType::Regular {
            continue;
        }
        let name = {
            let path = entry.path_bytes();
            if path.ends_with(b"/") { None } else { tar_name(&path) }
        };
        if let Some(name) = name.filter(|name| targets.contains(name)) {
            let mut data = Vec::new();
            entry.read_to_end(&mut data).map_err(|error| tar_error(file, &error))?;
            files.insert(name, data);
        }
    }
    Ok(files)
}

fn tar_name(bytes: &[u8]) -> Option<String> {
    normalize_archive_name(std::str::from_utf8(bytes).ok()?).ok().flatten()
}

fn tar_text(bytes: &[u8], file: &Path) -> Result<String> {
    match std::str::from_utf8(bytes) {
        Ok(text) => Ok(text.to_owned()),
        Err(_) => bail!(
            "unsafe archive path: {:?} in {} is not UTF-8",
            String::from_utf8_lossy(bytes),
            file.display()
        ),
    }
}

fn read_tar_entry(file: &Path, name: &str) -> Result<Vec<u8>> {
    let mut archive = open_tar(file)?;
    for entry in archive.entries().map_err(|error| tar_error(file, &error))? {
        let mut entry = entry.map_err(|error| tar_error(file, &error))?;
        let raw_name = tar_text(&entry.path_bytes(), file)?;
        if normalize_archive_name(&raw_name)?.as_deref() != Some(name) {
            continue;
        }
        if entry.header().entry_type() != tar::EntryType::Regular || raw_name.ends_with('/') {
            break;
        }
        let mut data = Vec::new();
        entry.read_to_end(&mut data).map_err(|error| tar_error(file, &error))?;
        return Ok(data);
    }
    bail!("hard link target {name:?} is not a file of {}", file.display())
}

fn normalize_archive_name(name: &str) -> Result<Option<String>> {
    let mut name = name.strip_suffix('/').unwrap_or(name);
    while let Some(rest) = name.strip_prefix("./") {
        name = rest;
    }
    if name.is_empty() || name == "." {
        return Ok(None);
    }
    distpath::validate_relative_path(name).context("unsafe archive path")?;
    Ok(Some(name.to_owned()))
}
