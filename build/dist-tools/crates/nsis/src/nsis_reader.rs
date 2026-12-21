// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Streaming reader for non-solid NSIS 3 and NSISBI Windows installer executables.
//!
//! Reads the installer header and bytecode table (`EW_CREATEDIR`, `EW_EXTRACTFILE`) directly from the `.exe` and opens
//! independent streaming readers for individual file entries inside the datablock without invoking `7z` or unpacking to
//! disk.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{self, BufReader, Read, Seek, SeekFrom};
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use flate2::read::DeflateDecoder;
use lzma_rust2::LzmaReader;

const FIRST_HEADER_ALIGN: usize = 512;
pub(crate) const FIRST_HEADER_MAGIC: &[u8; 16] = b"\xef\xbe\xad\xdeNullsoftInst";
pub(crate) const FIRST_HEADER_SIZE_NSIS: u64 = 28;
pub(crate) const FIRST_HEADER_SIZE_NSISBI: u64 = 36;
const MAX_VALID_FLAGS: u32 = 0x7f;
pub(crate) const NSISBI_FLAGS_MASK: u32 = 0x70;
pub(crate) const FH_FLAGS_NSISBI_SINGLE_EXE: u32 = 0x10;
pub(crate) const FH_FLAGS_NSISBI_EXTERNAL_BIN: u32 = 0x20;
pub(crate) const COMPRESSED_CHUNK_FLAG: u32 = 0x8000_0000;
pub(crate) const CHUNK_LEN_MASK: u32 = 0x7fff_ffff;
pub(crate) const COMPRESSED_CHUNK_FLAG_U64: u64 = 0x8000_0000_0000_0000;
pub(crate) const CHUNK_LEN_MASK_U64: u64 = 0x7fff_ffff_ffff_ffff;
const CHUNK_HEADER_SIZE_NSIS: u64 = 4;
const CHUNK_HEADER_SIZE_NSISBI: u64 = 8;
const COMMON_HEADER_MIN_LEN: usize = 68;
const COMMON_HEADER_MIN_LEN_U32: u32 = 68;
pub(crate) const ENTRY_SIZE_NSIS: usize = 28;
const ENTRY_SIZE_NSISBI_MIN: usize = 32;
pub(crate) const ENTRY_SIZE_NSISBI: usize = 36;

const EW_CREATEDIR: i32 = 11;
pub(crate) const EW_EXTRACTFILE: i32 = 20;
pub(crate) const EW_EXTRACTFILE_LONG: i32 = 21;

const NS_LANG_CODE: u16 = 1;
const NS_SHELL_CODE: u16 = 2;
const NS_VAR_CODE: u16 = 3;
const NS_SKIP_CODE: u16 = 4;

const VAR_INSTDIR: u16 = 21;
const VAR_OUTDIR: u16 = 22;
const VAR_PLUGINSDIR: u16 = 26;

const MAX_LZMA_PROPS_BYTE: u8 = 224;
const LZMA_MT_MAX_BLOCK_COMPRESSED: usize = 0x46_6a66;
const LZMA_MT_MAX_DICT_CAP: u32 = 4 * 1024 * 1024;
const MAX_HEADER_BYTES: usize = 64 * 1024 * 1024;
const SCAN_CHUNK_SIZE: usize = 64 * 1024;

/// Compression method of the non-solid NSIS blocks.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum NsisCompression {
    Uncompressed,
    Lzma,
    LzmaMt,
    Zlib,
}

/// One installable file entry recorded in the NSIS bytecode table.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct NsisFileEntry {
    /// Relative slash-separated path below `$INSTDIR`.
    pub(crate) path: String,
    /// Byte offset of the file chunk inside the NSIS datablock.
    pub(crate) datablock_offset: u64,
}

/// Parsed metadata of a non-solid NSIS 3 or NSISBI installer executable.
#[derive(Debug)]
pub(crate) struct NsisArchive {
    datablock_offset: u64,
    archive_end: u64,
    chunk_header_size: u64,
    compression: NsisCompression,
    files: Vec<NsisFileEntry>,
}

/// Streaming decoder for NSISBI `CLZMAMT` chunks (`[u24_le len][props][dict_size][raw LZMA]*[00 00 00]`).
pub(crate) struct LzmaMtReader<R> {
    inner: R,
    current_block: Option<Box<LzmaReader<io::Cursor<Vec<u8>>>>>,
    dict_cap: u32,
    finished: bool,
}

impl<R> LzmaMtReader<R> {
    pub(crate) const fn new(inner: R, dict_cap: u32) -> Self {
        Self {
            inner,
            current_block: None,
            dict_cap,
            finished: false,
        }
    }
}

impl<R: Read> LzmaMtReader<R> {
    fn open_next_block(&mut self) -> io::Result<bool> {
        let mut len_bytes = [0u8; 3];
        self.inner.read_exact(&mut len_bytes).map_err(|error| {
            io::Error::new(
                error.kind(),
                format!("truncated CLZMAMT block header (missing terminator): {error}"),
            )
        })?;
        let block_len = usize::from(len_bytes[0]) | (usize::from(len_bytes[1]) << 8) | (usize::from(len_bytes[2]) << 16);
        if block_len == 0 {
            let mut trailing = [0u8; 1];
            if self.inner.read(&mut trailing)? != 0 {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    "trailing bytes after CLZMAMT terminator",
                ));
            }
            self.finished = true;
            return Ok(false);
        }
        if block_len < 5 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("CLZMAMT block length {block_len} is shorter than 5-byte LZMA header"),
            ));
        }
        if block_len > LZMA_MT_MAX_BLOCK_COMPRESSED {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("CLZMAMT block length {block_len} exceeds stub limit {LZMA_MT_MAX_BLOCK_COMPRESSED}"),
            ));
        }

        let mut props_buf = [0u8; 5];
        self.inner.read_exact(&mut props_buf)?;
        let props = props_buf[0];
        if props > MAX_LZMA_PROPS_BYTE {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("invalid CLZMAMT LZMA properties byte {props}"),
            ));
        }
        let dict_size = u32::from_le_bytes([props_buf[1], props_buf[2], props_buf[3], props_buf[4]]);
        if dict_size == 0 {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid CLZMAMT LZMA dictionary size 0"));
        }

        let mut payload = vec![0u8; block_len - 5];
        self.inner.read_exact(&mut payload)?;
        let bounded_dict = dict_size.min(self.dict_cap);
        let reader = LzmaReader::new_with_props(io::Cursor::new(payload), u64::MAX, props, bounded_dict, None)?;
        self.current_block = Some(Box::new(reader));
        Ok(true)
    }
}

impl<R: Read> Read for LzmaMtReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            if let Some(block_reader) = self.current_block.as_mut() {
                let read = block_reader.read(buf)?;
                if read > 0 {
                    return Ok(read);
                }
                self.current_block = None;
            }
            if self.finished {
                return Ok(0);
            }
            if !self.open_next_block()? {
                return Ok(0);
            }
        }
    }
}

/// Streaming decompressor over one file chunk inside an NSIS datablock.
pub(crate) enum NsisEntryReader<'a> {
    Stored(io::Take<&'a mut File>),
    Lzma(Box<LzmaReader<BufReader<io::Take<&'a mut File>>>>),
    LzmaMt(LzmaMtReader<io::Take<&'a mut File>>),
    Deflate(DeflateDecoder<io::Take<&'a mut File>>),
}

impl Read for NsisEntryReader<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        match self {
            Self::Stored(reader) => reader.read(buf),
            Self::Lzma(reader) => reader.read(buf),
            Self::LzmaMt(reader) => reader.read(buf),
            Self::Deflate(reader) => reader.read(buf),
        }
    }
}

impl NsisArchive {
    /// Parses the NSIS header and file list from `exe`.
    pub(crate) fn open(exe: &Path) -> Result<Self> {
        let mut file = File::open(exe).with_context(|| format!("cannot open {}", exe.display()))?;
        let file_len = file.metadata().with_context(|| format!("cannot stat {}", exe.display()))?.len();

        let first = find_first_header(&mut file, file_len).with_context(|| format!("cannot locate NSIS header in {}", exe.display()))?;
        let parsed = decompress_common_header(&mut file, &first, file_len)
            .with_context(|| format!("cannot decompress NSIS header in {}", exe.display()))?;
        let files = parse_file_entries(&parsed.header_raw).with_context(|| format!("cannot parse NSIS bytecode in {}", exe.display()))?;

        Ok(Self {
            datablock_offset: parsed.datablock_offset,
            archive_end: parsed.archive_end,
            chunk_header_size: parsed.chunk_header_size,
            compression: parsed.compression,
            files,
        })
    }

    /// Installable files below `$INSTDIR` (excluding `$PLUGINSDIR` and `bin/Uninstall.exe*`).
    pub(crate) fn files(&self) -> &[NsisFileEntry] {
        &self.files
    }

    /// Opens a streaming reader for `entry` using an already-open handle to the same `.exe`.
    ///
    /// Passing `expected_uncompressed_size` bounds the LZMA dictionary allocation for small files while still allowing
    /// at least one extra byte to be decoded if the NSIS payload is longer than expected.
    pub(crate) fn open_entry_reader<'a>(
        &self,
        file: &'a mut File,
        entry: &NsisFileEntry,
        expected_uncompressed_size: u64,
    ) -> Result<NsisEntryReader<'a>> {
        let chunk_start = self
            .datablock_offset
            .checked_add(entry.datablock_offset)
            .context("NSIS file offset overflow")?;
        let header_end = chunk_start
            .checked_add(self.chunk_header_size)
            .context("NSIS file chunk header overflow")?;
        if header_end > self.archive_end {
            bail!(
                "NSIS file '{}' at offset {} extends past archive end {}",
                entry.path,
                chunk_start,
                self.archive_end
            );
        }

        file.seek(SeekFrom::Start(chunk_start))?;
        let (is_compressed, chunk_len) = read_chunk_header(file, self.chunk_header_size)?;

        let chunk_end = header_end.checked_add(chunk_len).context("NSIS file chunk end overflow")?;
        if chunk_end > self.archive_end {
            bail!(
                "NSIS file '{}' chunk ({chunk_len} bytes at {chunk_start}) extends past archive end {}",
                entry.path,
                self.archive_end
            );
        }

        if !is_compressed {
            return Ok(NsisEntryReader::Stored(file.take(chunk_len)));
        }

        match self.compression {
            NsisCompression::Lzma => {
                if chunk_len < 5 {
                    bail!("NSIS LZMA chunk for '{}' is shorter than 5-byte properties header", entry.path);
                }
                let mut props_buf = [0u8; 5];
                file.read_exact(&mut props_buf)?;
                let props = props_buf[0];
                let dict_size = u32::from_le_bytes([props_buf[1], props_buf[2], props_buf[3], props_buf[4]]);
                // NSIS LZMA chunks terminate with an EOS marker (which lzma-rust2 requires `u64::MAX` to accept).
                // Bounding the dictionary to `expected + 64 KiB` avoids allocating 8 MiB per small file without
                // affecting any valid match up to and past the point where a size mismatch is detected.
                let bounded_dict = dict_size.min(u32::try_from(expected_uncompressed_size.saturating_add(64 * 1024)).unwrap_or(u32::MAX));
                let reader = LzmaReader::new_with_props(BufReader::new(file.take(chunk_len - 5)), u64::MAX, props, bounded_dict, None)
                    .with_context(|| format!("cannot initialize LZMA decoder for '{}'", entry.path))?;
                Ok(NsisEntryReader::Lzma(Box::new(reader)))
            }
            NsisCompression::LzmaMt => {
                let dict_cap = u32::try_from(expected_uncompressed_size.saturating_add(64 * 1024))
                    .unwrap_or(u32::MAX)
                    .min(LZMA_MT_MAX_DICT_CAP);
                Ok(NsisEntryReader::LzmaMt(LzmaMtReader::new(file.take(chunk_len), dict_cap)))
            }
            NsisCompression::Zlib => Ok(NsisEntryReader::Deflate(DeflateDecoder::new(file.take(chunk_len)))),
            NsisCompression::Uncompressed => {
                bail!("NSIS file '{}' is marked compressed in an uncompressed archive", entry.path);
            }
        }
    }
}

pub(crate) struct ParsedHeader {
    pub(crate) header_raw: Vec<u8>,
    pub(crate) first_header_size: u64,
    pub(crate) chunk_header_size: u64,
    pub(crate) datablock_offset: u64,
    pub(crate) archive_end: u64,
    pub(crate) compression: NsisCompression,
}

#[derive(Debug, Clone, Copy)]
pub(crate) struct FirstHeader {
    pub(crate) offset: u64,
    pub(crate) flags: u32,
    pub(crate) header_len: u32,
    pub(crate) archive_len: u32,
}

fn read_chunk_header(file: &mut File, chunk_header_size: u64) -> io::Result<(bool, u64)> {
    if chunk_header_size == CHUNK_HEADER_SIZE_NSISBI {
        let mut raw_len_bytes = [0u8; 8];
        file.read_exact(&mut raw_len_bytes)?;
        let raw_len = u64::from_le_bytes(raw_len_bytes);
        Ok(((raw_len & COMPRESSED_CHUNK_FLAG_U64) != 0, raw_len & CHUNK_LEN_MASK_U64))
    } else {
        let mut raw_len_bytes = [0u8; 4];
        file.read_exact(&mut raw_len_bytes)?;
        let raw_len = u32::from_le_bytes(raw_len_bytes);
        Ok(((raw_len & COMPRESSED_CHUNK_FLAG) != 0, u64::from(raw_len & CHUNK_LEN_MASK)))
    }
}

pub(crate) fn find_first_header(file: &mut File, file_len: u64) -> Result<FirstHeader> {
    let mut offset = 0u64;
    let mut buf = vec![0u8; SCAN_CHUNK_SIZE];
    while offset < file_len {
        file.seek(SeekFrom::Start(offset))?;
        let to_read = usize::try_from((file_len - offset).min(SCAN_CHUNK_SIZE as u64)).unwrap_or(SCAN_CHUNK_SIZE);
        file.read_exact(&mut buf[..to_read])?;

        let mut pos = 0usize;
        while pos + 28 <= to_read {
            if &buf[pos + 4..pos + 20] == FIRST_HEADER_MAGIC {
                let flags = read_u32(&buf, pos);
                let header_len = read_u32(&buf, pos + 20);
                let archive_len = read_u32(&buf, pos + 24);
                let candidate_offset = offset + pos as u64;
                let fits_file = if (flags & FH_FLAGS_NSISBI_EXTERNAL_BIN) != 0 {
                    candidate_offset
                        .checked_add(FIRST_HEADER_SIZE_NSISBI)
                        .is_some_and(|end| end <= file_len)
                } else {
                    let min_header_size = if (flags & NSISBI_FLAGS_MASK) != 0 {
                        FIRST_HEADER_SIZE_NSISBI
                    } else {
                        FIRST_HEADER_SIZE_NSIS
                    };
                    candidate_offset.checked_add(min_header_size).is_some_and(|end| end <= file_len)
                        && candidate_offset
                            .checked_add(u64::from(archive_len))
                            .is_some_and(|end| end <= file_len)
                };
                if flags <= MAX_VALID_FLAGS && header_len >= COMMON_HEADER_MIN_LEN_U32 && archive_len >= 28 && fits_file {
                    return Ok(FirstHeader {
                        offset: candidate_offset,
                        flags,
                        header_len,
                        archive_len,
                    });
                }
            }
            pos += FIRST_HEADER_ALIGN;
        }
        offset += to_read as u64;
    }
    bail!("no 512-byte-aligned NSIS firstheader found");
}

pub(crate) fn decompress_common_header(file: &mut File, first: &FirstHeader, file_len: u64) -> Result<ParsedHeader> {
    if (first.flags & FH_FLAGS_NSISBI_EXTERNAL_BIN) != 0 {
        bail!("NSISBI external .bin archives (flags=0x{:x}) are not supported", first.flags);
    }

    let header_len = usize::try_from(first.header_len).context("NSIS header length overflows usize")?;
    if header_len > MAX_HEADER_BYTES {
        bail!("NSIS header length {header_len} exceeds limit {MAX_HEADER_BYTES}");
    }

    let layouts: &[(u64, u64)] = if (first.flags & FH_FLAGS_NSISBI_SINGLE_EXE) != 0 {
        &[(FIRST_HEADER_SIZE_NSISBI, CHUNK_HEADER_SIZE_NSISBI)]
    } else if (first.flags & NSISBI_FLAGS_MASK) != 0 {
        &[
            (FIRST_HEADER_SIZE_NSISBI, CHUNK_HEADER_SIZE_NSISBI),
            (FIRST_HEADER_SIZE_NSISBI, CHUNK_HEADER_SIZE_NSIS),
        ]
    } else {
        &[
            (FIRST_HEADER_SIZE_NSIS, CHUNK_HEADER_SIZE_NSIS),
            (FIRST_HEADER_SIZE_NSISBI, CHUNK_HEADER_SIZE_NSISBI),
            (FIRST_HEADER_SIZE_NSISBI, CHUNK_HEADER_SIZE_NSIS),
        ]
    };

    let mut last_error = None;
    for &(first_header_size, chunk_header_size) in layouts {
        match try_decompress_header_at(file, first, first_header_size, chunk_header_size, header_len, file_len) {
            Ok(parsed) => return Ok(parsed),
            Err(error) => last_error = Some(error),
        }
    }
    Err(last_error.unwrap_or_else(|| anyhow::anyhow!("cannot decode NSIS header")))
}

fn try_decompress_header_at(
    file: &mut File,
    first: &FirstHeader,
    first_header_size: u64,
    chunk_header_size: u64,
    header_len: usize,
    file_len: u64,
) -> Result<ParsedHeader> {
    let body_offset = first.offset.checked_add(first_header_size).context("NSIS body offset overflow")?;
    let archive_end = first
        .offset
        .checked_add(u64::from(first.archive_len))
        .context("NSIS archive end overflow")?;
    if archive_end > file_len {
        bail!("NSIS archive end {archive_end} exceeds file length {file_len}");
    }
    if body_offset.checked_add(chunk_header_size).is_none_or(|end| end > archive_end) {
        bail!("NSIS header chunk truncated at offset {body_offset}");
    }

    file.seek(SeekFrom::Start(body_offset))?;
    let (is_compressed, chunk_len) = read_chunk_header(file, chunk_header_size)?;

    let datablock_offset = body_offset
        .checked_add(chunk_header_size)
        .and_then(|end| end.checked_add(chunk_len))
        .context("NSIS datablock offset overflow")?;
    if datablock_offset > archive_end {
        bail!(
            "NSIS header chunk length {chunk_len} at {body_offset} exceeds archive end {archive_end} (solid NSIS archives are not supported)"
        );
    }

    let chunk_len_usize = usize::try_from(chunk_len).context("NSIS header chunk length overflows usize")?;
    let mut chunk = vec![0u8; chunk_len_usize];
    file.read_exact(&mut chunk)?;

    if !is_compressed {
        if chunk.len() != header_len {
            bail!("uncompressed NSIS header size {} does not match expected {header_len}", chunk.len());
        }
        validate_common_header(&chunk)?;
        return Ok(ParsedHeader {
            header_raw: chunk,
            first_header_size,
            chunk_header_size,
            datablock_offset,
            archive_end,
            compression: NsisCompression::Uncompressed,
        });
    }

    if chunk_header_size == CHUNK_HEADER_SIZE_NSISBI
        && let Ok(header_raw) = try_decompress_lzma_mt_header(&chunk, header_len)
    {
        return Ok(ParsedHeader {
            header_raw,
            first_header_size,
            chunk_header_size,
            datablock_offset,
            archive_end,
            compression: NsisCompression::LzmaMt,
        });
    }

    if let Ok(header_raw) = try_decompress_lzma_header(&chunk, header_len) {
        return Ok(ParsedHeader {
            header_raw,
            first_header_size,
            chunk_header_size,
            datablock_offset,
            archive_end,
            compression: NsisCompression::Lzma,
        });
    }

    if let Ok(header_raw) = try_decompress_zlib_header(&chunk, header_len) {
        return Ok(ParsedHeader {
            header_raw,
            first_header_size,
            chunk_header_size,
            datablock_offset,
            archive_end,
            compression: NsisCompression::Zlib,
        });
    }

    bail!(
        "cannot decompress NSIS header with CLZMAMT, LZMA, or raw deflate (first_header_size={first_header_size}, chunk_header_size={chunk_header_size})"
    )
}

fn try_decompress_lzma_mt_header(chunk: &[u8], expected_len: usize) -> Result<Vec<u8>> {
    let dict_cap = u32::try_from(expected_len.saturating_add(64 * 1024))
        .unwrap_or(u32::MAX)
        .min(LZMA_MT_MAX_DICT_CAP);
    let mut reader = LzmaMtReader::new(chunk, dict_cap);
    let mut out = Vec::with_capacity(expected_len);
    (&mut reader).take((expected_len as u64).saturating_add(1)).read_to_end(&mut out)?;
    if out.len() != expected_len {
        bail!("CLZMAMT header length {} != {expected_len}", out.len());
    }
    let mut eof_check = [0u8; 1];
    if reader.read(&mut eof_check)? != 0 {
        bail!("CLZMAMT header produced extra bytes past {expected_len}");
    }
    validate_common_header(&out)?;
    Ok(out)
}

fn try_decompress_lzma_header(chunk: &[u8], expected_len: usize) -> Result<Vec<u8>> {
    if chunk.len() < 5 || chunk[0] > MAX_LZMA_PROPS_BYTE {
        bail!("invalid LZMA properties header");
    }
    let props = chunk[0];
    let dict_size = read_u32(chunk, 1);
    let mut reader = LzmaReader::new_with_props(&chunk[5..], expected_len as u64, props, dict_size, None)?;
    let mut out = vec![0u8; expected_len];
    reader.read_exact(&mut out)?;
    validate_common_header(&out)?;
    Ok(out)
}

fn try_decompress_zlib_header(chunk: &[u8], expected_len: usize) -> Result<Vec<u8>> {
    let mut decoder = DeflateDecoder::new(chunk);
    let mut out = Vec::with_capacity(expected_len);
    decoder.read_to_end(&mut out)?;
    if out.len() != expected_len {
        bail!("deflate header length {} != {expected_len}", out.len());
    }
    validate_common_header(&out)?;
    Ok(out)
}

fn validate_common_header(header: &[u8]) -> Result<()> {
    if header.len() < COMMON_HEADER_MIN_LEN {
        bail!("NSIS common header too short ({} bytes)", header.len());
    }
    let (ent_off, ent_num) = read_block_header(header, 2);
    let (str_off, _) = read_block_header(header, 3);
    if ent_off < COMMON_HEADER_MIN_LEN || str_off < ent_off || str_off > header.len() {
        bail!(
            "NSIS block offsets out of range: entries={ent_off}, strings={str_off}, len={}",
            header.len()
        );
    }
    if ent_num > 0 {
        let entries_bytes = str_off - ent_off;
        if entries_bytes < ent_num.saturating_mul(ENTRY_SIZE_NSIS) || !entries_bytes.is_multiple_of(ent_num) {
            bail!("NSIS entries block size {entries_bytes} is incompatible with {ent_num} entries");
        }
    }
    Ok(())
}

pub(crate) const fn read_block_header(header: &[u8], index: usize) -> (usize, usize) {
    let base = 4 + index * 8;
    let offset = read_u32(header, base) as usize;
    let num = read_u32(header, base + 4) as usize;
    (offset, num)
}

fn parse_file_entries(header: &[u8]) -> Result<Vec<NsisFileEntry>> {
    let (ent_off, ent_num) = read_block_header(header, 2);
    let (str_off, _) = read_block_header(header, 3);
    let (lang_off, _) = read_block_header(header, 4);

    if ent_num == 0 {
        return Ok(Vec::new());
    }

    let entries_bytes = str_off - ent_off;
    let entry_size = entries_bytes / ent_num;
    if entry_size != ENTRY_SIZE_NSIS && (entry_size < ENTRY_SIZE_NSISBI_MIN || !entry_size.is_multiple_of(4)) {
        bail!("unsupported NSIS bytecode entry size {entry_size}");
    }

    let str_end = if lang_off >= str_off && lang_off <= header.len() {
        lang_off
    } else {
        header.len()
    };
    let strings = &header[str_off..str_end];
    let unicode = detect_unicode_strings(strings);

    let mut current_outdir = String::new();
    let mut files_by_path: BTreeMap<String, u64> = BTreeMap::new();

    for index in 0..ent_num {
        let base = ent_off + index * entry_size;
        let which = read_i32(header, base);
        if which == EW_CREATEDIR {
            let path_idx = read_i32(header, base + 4);
            let update_outdir = read_i32(header, base + 8);
            if update_outdir != 0 {
                current_outdir = if let Ok(str_idx) = usize::try_from(path_idx)
                    && str_idx > 0
                {
                    decode_nsis_string(strings, str_idx, unicode)?
                } else {
                    String::new()
                };
            }
        } else if which == EW_EXTRACTFILE || (entry_size == ENTRY_SIZE_NSISBI && which == EW_EXTRACTFILE_LONG) {
            let name_idx = read_i32(header, base + 8);
            let raw_name = if let Ok(str_idx) = usize::try_from(name_idx)
                && str_idx > 0
            {
                decode_nsis_string(strings, str_idx, unicode)?
            } else {
                bail!("EW_EXTRACTFILE entry {index} has an empty file name");
            };
            let datablock_offset = if entry_size == ENTRY_SIZE_NSIS {
                u64::from(read_u32(header, base + 12))
            } else if entry_size == ENTRY_SIZE_NSISBI {
                // NSISBI 3.12.2 stores the 64-bit datablock offset in parm2 (low) and parm3 (high): base+12..20.
                read_u64(header, base + 12)
            } else {
                // Legacy 32-byte NSISBI entries store the 64-bit datablock offset in parm2 (low) and parm6 (high).
                let low = u64::from(read_u32(header, base + 12));
                let high = u64::from(read_u32(header, base + 28));
                low | (high << 32)
            };

            let Some(relative_path) = resolve_install_path(&current_outdir, &raw_name)? else {
                continue;
            };
            if relative_path == "bin/Uninstall.exe" || relative_path == "bin/Uninstall.exe.nsis" {
                continue;
            }

            if let Some(&existing_offset) = files_by_path.get(&relative_path) {
                if existing_offset != datablock_offset {
                    bail!(
                        "NSIS installer extracts '{relative_path}' twice from different offsets ({existing_offset} and {datablock_offset})"
                    );
                }
            } else {
                files_by_path.insert(relative_path, datablock_offset);
            }
        }
    }

    Ok(files_by_path
        .into_iter()
        .map(|(path, datablock_offset)| NsisFileEntry { path, datablock_offset })
        .collect())
}

const fn detect_unicode_strings(strings: &[u8]) -> bool {
    // Unicode NSIS strings start with an empty UTF-16LE string (`0x0000`) followed by a UTF-16LE code unit.
    // ANSI NSIS starts with a single `0x00` byte followed immediately by ASCII/control bytes.
    strings.len() >= 4 && strings[0] == 0 && strings[1] == 0 && (strings[2] != 0 || strings[3] != 0)
}

fn decode_nsis_string(strings: &[u8], index: usize, unicode: bool) -> Result<String> {
    if unicode {
        decode_utf16_string(strings, index)
    } else {
        decode_ansi_string(strings, index)
    }
}

fn decode_utf16_string(strings: &[u8], index: usize) -> Result<String> {
    let mut pos = index.checked_mul(2).context("UTF-16 string offset overflow")?;
    if pos >= strings.len() {
        bail!("NSIS UTF-16 string index {index} out of bounds (strings len {})", strings.len());
    }

    let mut result = String::new();
    let mut pending_utf16: Vec<u16> = Vec::new();
    while pos + 1 < strings.len() {
        let code = read_u16(strings, pos);
        pos += 2;
        if code == 0 {
            break;
        }
        match code {
            NS_SKIP_CODE => {
                if pos + 1 < strings.len() {
                    pending_utf16.push(read_u16(strings, pos));
                    pos += 2;
                }
            }
            NS_VAR_CODE => {
                flush_utf16(&mut pending_utf16, &mut result)?;
                if pos + 1 < strings.len() {
                    let encoded = read_u16(strings, pos);
                    pos += 2;
                    let var_index = decode_short(encoded);
                    push_var_token(&mut result, var_index);
                }
            }
            NS_SHELL_CODE => {
                flush_utf16(&mut pending_utf16, &mut result)?;
                if pos + 1 < strings.len() {
                    let encoded = read_u16(strings, pos);
                    pos += 2;
                    result.push_str(&format!("<SHELL:{encoded}>"));
                }
            }
            NS_LANG_CODE => {
                flush_utf16(&mut pending_utf16, &mut result)?;
                if pos + 1 < strings.len() {
                    let encoded = read_u16(strings, pos);
                    pos += 2;
                    result.push_str(&format!("<LANG:{encoded}>"));
                }
            }
            _ => pending_utf16.push(code),
        }
    }
    flush_utf16(&mut pending_utf16, &mut result)?;
    Ok(result)
}

fn decode_ansi_string(strings: &[u8], index: usize) -> Result<String> {
    if index >= strings.len() {
        bail!("NSIS ANSI string index {index} out of bounds (strings len {})", strings.len());
    }
    let mut pos = index;
    let mut result = String::new();
    while pos < strings.len() {
        let byte = strings[pos];
        pos += 1;
        if byte == 0 {
            break;
        }
        match u16::from(byte) {
            NS_SKIP_CODE => {
                if pos < strings.len() {
                    result.push(char::from(strings[pos]));
                    pos += 1;
                }
            }
            NS_VAR_CODE => {
                if pos + 1 < strings.len() {
                    let encoded = read_u16(strings, pos);
                    pos += 2;
                    push_var_token(&mut result, decode_short(encoded));
                }
            }
            NS_SHELL_CODE => {
                if pos + 1 < strings.len() {
                    let encoded = read_u16(strings, pos);
                    pos += 2;
                    result.push_str(&format!("<SHELL:{encoded}>"));
                }
            }
            NS_LANG_CODE => {
                if pos + 1 < strings.len() {
                    let encoded = read_u16(strings, pos);
                    pos += 2;
                    result.push_str(&format!("<LANG:{encoded}>"));
                }
            }
            _ => result.push(char::from(byte)),
        }
    }
    Ok(result)
}

fn flush_utf16(pending: &mut Vec<u16>, out: &mut String) -> Result<()> {
    if pending.is_empty() {
        return Ok(());
    }
    for decoded in char::decode_utf16(pending.drain(..)) {
        let ch = decoded.context("invalid UTF-16 sequence in NSIS string table")?;
        out.push(ch);
    }
    Ok(())
}

const fn decode_short(encoded: u16) -> u16 {
    (encoded & 0x007f) | ((encoded >> 1) & 0x3f80)
}

fn push_var_token(out: &mut String, var_index: u16) {
    match var_index {
        VAR_INSTDIR => out.push_str("$INSTDIR"),
        VAR_OUTDIR => out.push_str("$OUTDIR"),
        VAR_PLUGINSDIR => out.push_str("$PLUGINSDIR"),
        other => out.push_str(&format!("<VAR:{other}>")),
    }
}

/// Resolves an `EW_EXTRACTFILE` target relative to `$INSTDIR`, returning `Ok(None)` for `$PLUGINSDIR` files.
fn resolve_install_path(current_outdir: &str, raw_name: &str) -> Result<Option<String>> {
    let normalized_name = raw_name.replace('\\', "/");
    if normalized_name == "$PLUGINSDIR" || normalized_name.starts_with("$PLUGINSDIR/") {
        return Ok(None);
    }
    if let Some(rest) = normalized_name.strip_prefix("$INSTDIR/") {
        return Ok(Some(clean_relative_path(rest)?));
    }

    let normalized_outdir = current_outdir.replace('\\', "/");
    if normalized_outdir == "$PLUGINSDIR" || normalized_outdir.starts_with("$PLUGINSDIR/") {
        return Ok(None);
    }
    if normalized_outdir == "$INSTDIR" {
        return Ok(Some(clean_relative_path(&normalized_name)?));
    }
    if let Some(sub_dir) = normalized_outdir.strip_prefix("$INSTDIR/") {
        let combined = if sub_dir.is_empty() {
            normalized_name
        } else {
            format!("{sub_dir}/{normalized_name}")
        };
        return Ok(Some(clean_relative_path(&combined)?));
    }

    bail!("NSIS EW_EXTRACTFILE '{raw_name}' has unexpected output directory '{current_outdir}'")
}

fn clean_relative_path(path: &str) -> Result<String> {
    let trimmed = path.trim_matches('/');
    if trimmed.is_empty() {
        bail!("NSIS extracted file resolved to an empty path");
    }
    Ok(trimmed.to_owned())
}

const fn read_u16(bytes: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes([bytes[offset], bytes[offset + 1]])
}

pub(crate) const fn read_u32(bytes: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes([bytes[offset], bytes[offset + 1], bytes[offset + 2], bytes[offset + 3]])
}

pub(crate) const fn read_i32(bytes: &[u8], offset: usize) -> i32 {
    i32::from_le_bytes([bytes[offset], bytes[offset + 1], bytes[offset + 2], bytes[offset + 3]])
}

pub(crate) const fn read_u64(bytes: &[u8], offset: usize) -> u64 {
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

#[cfg(test)]
pub(crate) mod tests;
