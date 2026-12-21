// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Parallel LZMA post-compression of non-solid NSIS 3 and NSISBI installer executables.
//!
//! `makensis` compresses each datablock entry sequentially on a single thread and cannot hold more than 2 GiB of
//! uncompressed data in its 32-bit datablock buffer. When `nsis.rs` stages tiny 24-byte placeholder files under
//! `SetCompress off` / `SetCompress auto` (preserving exact file names, timestamps, and `AddSize` section sizes),
//! `makensis` builds the real LZMA PE stub, UI resources, plugins, and signed `Uninstall.exe` in under a second.
//! [`repack_nsis_lzma_with_replacements`] then reads the real product files, compresses them in parallel with `rayon`
//! and `lzma-rust2` (raw LZMA1 for NSIS 3, 4 MiB block `CLZMAMT` for NSISBI), rewrites every bytecode datablock offset
//! (and per-chunk CRC32 for NSISBI), recompresses the common header, updates `firstheader`, and writes the CRC trailer.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{self, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::mpsc;

use anyhow::{Context as _, Result, bail};
use crc32fast::Hasher as Crc32Hasher;
use lzma_rust2::{LzmaOptions, LzmaWriter};

use crate::nsis_reader::{
    CHUNK_LEN_MASK, CHUNK_LEN_MASK_U64, COMPRESSED_CHUNK_FLAG, COMPRESSED_CHUNK_FLAG_U64, ENTRY_SIZE_NSIS, ENTRY_SIZE_NSISBI,
    EW_EXTRACTFILE, EW_EXTRACTFILE_LONG, FH_FLAGS_NSISBI_EXTERNAL_BIN, FH_FLAGS_NSISBI_SINGLE_EXE, FIRST_HEADER_MAGIC,
    FIRST_HEADER_SIZE_NSIS, FIRST_HEADER_SIZE_NSISBI, NSISBI_FLAGS_MASK, NsisCompression, decompress_common_header, find_first_header,
    read_block_header, read_i32, read_u32, read_u64,
};

const FH_FLAGS_NO_CRC: u32 = 0x4;
const CRC_START_OFFSET: u64 = 512;

const EW_WRITEREG_NSIS3: i32 = 51;
const EW_WRITEUNINSTALLER_NSIS3: i32 = 62;
const EW_WRITEREG_NSISBI: i32 = 53;
const EW_WRITEUNINSTALLER_NSISBI: i32 = 64;
const REG_BINARY: i32 = 3;
/// Highest opcode defined in NSIS 3.11 and NSISBI 3.12.2 (`EW_LOADANDSETIMAGE`).
const MAX_KNOWN_OPCODE: i32 = 71;

const MIN_LZMA_DICT_SIZE: u32 = 4096;
const MAX_LZMA_DICT_SIZE: u32 = 4 * 1024 * 1024;
const LZMA_PRESET: u32 = 4;

/// Output buffer size per block in NSISBI `Stubs/lzma-x86-unicode` (`4 MiB`).
const CLZMAMT_BLOCK_SIZE: usize = 4 * 1024 * 1024;
/// Input compressed buffer size per block in NSISBI `Stubs/lzma-x86-unicode` (`0x466a66`).
const CLZMAMT_MAX_COMPRESSED_BLOCK: usize = 0x46_6a66;
/// Minimum file size routed to per-file parallel block compression (`32 MiB`).
/// Smaller multi-block files run concurrently across files in the global rayon pool.
const CLZMAMT_LARGE_FILE_THRESHOLD: u64 = (CLZMAMT_BLOCK_SIZE as u64) * 8;
/// Upper cap on 4 MiB blocks kept in flight for one large file; actual count is bounded by `rayon::current_num_threads()`.
const CLZMAMT_MAX_INFLIGHT_BLOCKS: usize = 64;

/// Fixed 24-byte marker written into placeholder files (`PLACEHOLDER_MAGIC` + little-endian `u64` index).
pub(crate) const PLACEHOLDER_MAGIC: &[u8; 16] = b"JB_NSIS_PLACEHLD";
pub(crate) const PLACEHOLDER_LEN: usize = 24;

/// Number of completed compressed chunks buffered between rayon workers and the scratch writer thread.
const CHANNEL_BOUND: usize = 8;
const COPY_BUF_SIZE: usize = 256 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum InstallerFormat {
    Nsis3,
    Nsisbi,
}

impl InstallerFormat {
    const fn first_header_size(self) -> u64 {
        match self {
            Self::Nsis3 => FIRST_HEADER_SIZE_NSIS,
            Self::Nsisbi => FIRST_HEADER_SIZE_NSISBI,
        }
    }

    const fn chunk_header_size(self) -> u64 {
        match self {
            Self::Nsis3 => 4,
            Self::Nsisbi => 8,
        }
    }

    const fn entry_size(self) -> usize {
        match self {
            Self::Nsis3 => ENTRY_SIZE_NSIS,
            Self::Nsisbi => ENTRY_SIZE_NSISBI,
        }
    }

    const fn crc_trailer_len(self, has_crc: bool) -> u64 {
        if has_crc {
            match self {
                Self::Nsis3 => 4,
                Self::Nsisbi => 8,
            }
        } else {
            0
        }
    }
}

/// Summary returned by [`repack_nsis_lzma`] and [`repack_nsis_lzma_with_replacements`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RepackStats {
    pub total_chunks: usize,
    pub compressed_chunks: usize,
    pub input_bytes: u64,
    pub output_bytes: u64,
}

#[derive(Debug, Clone, Copy)]
enum ChunkSource {
    /// Read uncompressed payload from the input `.exe` datablock at `old_offset + chunk_header_size`.
    InputDatablock,
    /// Read uncompressed payload from `replacements[replacement_index]`.
    ExternalFile { replacement_index: usize, file_len: u64 },
}

#[derive(Debug, Clone, Copy)]
struct ChunkMeta {
    old_offset: u64,
    raw_len: u64,
    payload_len: u64,
    keep_verbatim: bool,
    source: ChunkSource,
}

#[derive(Debug, Clone, Copy)]
enum BytecodePatch {
    Offset32 { header_byte_offset: usize, chunk_index: usize },
    Offset64 { header_byte_offset: usize, chunk_index: usize },
    ChunkCrc32 { header_byte_offset: usize, chunk_index: usize },
}

#[derive(Debug, Clone, Copy)]
enum ChunkPlacement {
    /// Copy the original length header + payload verbatim from the input `.exe` datablock.
    KeepInputChunk,
    /// Write compressed length header + copy compressed payload from the scratch file at `scratch_offset`.
    CompressedInScratch { scratch_offset: u64, compressed_len: u64 },
    /// Write uncompressed length header + raw bytes streamed from `replacements[replacement_index]`.
    UncompressedExternal { replacement_index: usize, file_len: u64 },
}

#[derive(Debug, Clone, Copy)]
enum ChunkWork {
    Compress(usize),
    HashOnly(usize),
}

enum WorkerMessage {
    Compressed {
        chunk_index: usize,
        payload: Vec<u8>,
        crc32: u32,
    },
    UncompressedExternal {
        chunk_index: usize,
        replacement_index: usize,
        file_len: u64,
        crc32: u32,
    },
    KeepInputChunk {
        chunk_index: usize,
        crc32: u32,
    },
    HashOnly {
        chunk_index: usize,
        crc32: u32,
    },
}

/// Encodes the 24-byte placeholder payload for `replacement_index`.
#[must_use]
pub(crate) fn encode_placeholder(replacement_index: usize) -> [u8; PLACEHOLDER_LEN] {
    let mut bytes = [0u8; PLACEHOLDER_LEN];
    bytes[..16].copy_from_slice(PLACEHOLDER_MAGIC);
    bytes[16..24].copy_from_slice(&(replacement_index as u64).to_le_bytes());
    bytes
}

/// Repacks an unsigned non-solid NSIS 3 or NSISBI single-exe LZMA installer by compressing uncompressed datablock
/// chunks in parallel.
///
/// The input must not have trailing data (such as an Authenticode signature); sign `output` after repacking.
pub fn repack_nsis_lzma(input: &Path, output: &Path) -> Result<RepackStats> {
    repack_nsis_lzma_with_replacements(input, output, &[])
}

/// Repacks an unsigned non-solid NSIS 3 or NSISBI single-exe LZMA installer, replacing any 24-byte placeholder chunks
/// with the real files from `replacements` and compressing all uncompressed chunks in parallel.
pub fn repack_nsis_lzma_with_replacements(input: &Path, output: &Path, replacements: &[PathBuf]) -> Result<RepackStats> {
    let mut file = File::open(input).with_context(|| format!("cannot open {}", input.display()))?;
    let file_len = file.metadata().with_context(|| format!("cannot stat {}", input.display()))?.len();

    let first = find_first_header(&mut file, file_len).with_context(|| format!("cannot locate NSIS header in {}", input.display()))?;
    if (first.flags & FH_FLAGS_NSISBI_EXTERNAL_BIN) != 0 {
        bail!(
            "NSISBI external .bin archive {} (flags={:#x}) is not supported for parallel LZMA repacking",
            input.display(),
            first.flags
        );
    }
    let format = if (first.flags & FH_FLAGS_NSISBI_SINGLE_EXE) != 0 {
        InstallerFormat::Nsisbi
    } else if (first.flags & NSISBI_FLAGS_MASK) != 0 {
        bail!(
            "unsupported NSISBI installer {} (flags={:#x}) for parallel LZMA repacking",
            input.display(),
            first.flags
        );
    } else {
        InstallerFormat::Nsis3
    };
    if first.offset < CRC_START_OFFSET {
        bail!(
            "NSIS firstheader offset {} in {} is before CRC start offset {CRC_START_OFFSET}",
            first.offset,
            input.display()
        );
    }

    let mut parsed = decompress_common_header(&mut file, &first, file_len)
        .with_context(|| format!("cannot decompress NSIS header in {}", input.display()))?;
    if parsed.first_header_size != format.first_header_size() || parsed.chunk_header_size != format.chunk_header_size() {
        bail!(
            "unexpected NSIS header layout (firstheader={}, chunk_header={}) in {}",
            parsed.first_header_size,
            parsed.chunk_header_size,
            input.display()
        );
    }
    if parsed.compression == NsisCompression::Zlib {
        bail!("cannot repack zlib-compressed NSIS installer {} with LZMA", input.display());
    }
    if parsed.archive_end != file_len {
        bail!(
            "NSIS archive end {} does not match file size {file_len} in {} (unexpected trailing data or signature)",
            parsed.archive_end,
            input.display()
        );
    }

    let has_crc = (first.flags & FH_FLAGS_NO_CRC) == 0;
    let crc_len = format.crc_trailer_len(has_crc);
    let datablock_end = parsed
        .archive_end
        .checked_sub(crc_len)
        .context("NSIS archive too short for CRC trailer")?;
    if parsed.datablock_offset > datablock_end {
        bail!(
            "NSIS datablock offset {} exceeds datablock end {datablock_end} in {}",
            parsed.datablock_offset,
            input.display()
        );
    }
    let datablock_len = datablock_end - parsed.datablock_offset;

    let (mut chunks, offset_to_chunk) = scan_datablock_chunks(&mut file, format, parsed.datablock_offset, datablock_len, replacements)
        .with_context(|| format!("cannot scan NSIS datablock in {}", input.display()))?;

    let patches = collect_bytecode_patches(format, &parsed.header_raw, &mut chunks, &offset_to_chunk)
        .with_context(|| format!("cannot parse NSIS bytecode offsets in {}", input.display()))?;

    if let Some(parent) = output.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }

    let scratch = TempFileGuard::next_to(output, "compressed.tmp");
    let (placements, chunk_crcs, compressed_chunks) =
        compress_chunks_to_scratch(input, format, parsed.datablock_offset, &chunks, replacements, &scratch.path)?;

    // Compute exact deterministic new offsets in original chunk order `0..chunks.len()`.
    let chunk_header_size = format.chunk_header_size();
    let mut new_offsets = Vec::with_capacity(chunks.len());
    let mut new_datablock_len = 0u64;
    for (&chunk, &placement) in chunks.iter().zip(&placements) {
        new_offsets.push(new_datablock_len);
        let chunk_bytes = match placement {
            ChunkPlacement::KeepInputChunk => chunk_header_size + chunk.payload_len,
            ChunkPlacement::CompressedInScratch { compressed_len, .. } => chunk_header_size + compressed_len,
            ChunkPlacement::UncompressedExternal { file_len, .. } => chunk_header_size + file_len,
        };
        new_datablock_len = new_datablock_len
            .checked_add(chunk_bytes)
            .context("repacked NSIS datablock size overflow")?;
    }

    for patch in &patches {
        match *patch {
            BytecodePatch::Offset32 {
                header_byte_offset,
                chunk_index,
            } => {
                let new_offset = check_nsis3_datablock_offset(new_offsets[chunk_index])?;
                parsed.header_raw[header_byte_offset..header_byte_offset + 4].copy_from_slice(&new_offset.to_le_bytes());
            }
            BytecodePatch::Offset64 {
                header_byte_offset,
                chunk_index,
            } => {
                let new_offset = new_offsets[chunk_index];
                parsed.header_raw[header_byte_offset..header_byte_offset + 8].copy_from_slice(&new_offset.to_le_bytes());
            }
            BytecodePatch::ChunkCrc32 {
                header_byte_offset,
                chunk_index,
            } => {
                let crc = chunk_crcs[chunk_index];
                parsed.header_raw[header_byte_offset..header_byte_offset + 4].copy_from_slice(&crc.to_le_bytes());
            }
        }
    }

    let (header_chunk_compressed, header_chunk_payload) = match format {
        InstallerFormat::Nsis3 => match compress_lzma_chunk(&parsed.header_raw)? {
            Some(compressed) => (true, compressed),
            None => (false, parsed.header_raw),
        },
        InstallerFormat::Nsisbi => match compress_clzmamt_chunk(&parsed.header_raw)? {
            Some(compressed) => (true, compressed),
            None => (false, parsed.header_raw),
        },
    };
    let header_chunk_raw_len = encode_chunk_raw_len(format, header_chunk_compressed, header_chunk_payload.len() as u64)?;

    let new_archive_len_u64 = format
        .first_header_size()
        .checked_add(chunk_header_size)
        .and_then(|value| value.checked_add(header_chunk_payload.len() as u64))
        .and_then(|value| value.checked_add(new_datablock_len))
        .and_then(|value| value.checked_add(crc_len))
        .context("repacked NSIS archive size overflow")?;
    let new_archive_len = match format {
        InstallerFormat::Nsis3 => check_nsis3_archive_len(first.offset, new_archive_len_u64)?,
        InstallerFormat::Nsisbi => check_nsisbi_archive_len(new_archive_len_u64)?,
    };

    let output_bytes = write_final_exe(&mut FinalExeParams {
        input_file: &mut file,
        format,
        first_header_offset: first.offset,
        flags: first.flags,
        header_len: first.header_len,
        archive_len: new_archive_len,
        header_chunk_raw_len,
        header_chunk_payload: &header_chunk_payload,
        datablock_offset: parsed.datablock_offset,
        chunks: &chunks,
        placements: &placements,
        replacements,
        scratch_path: &scratch.path,
        has_crc,
        output,
    })?;

    Ok(RepackStats {
        total_chunks: chunks.len(),
        compressed_chunks,
        input_bytes: file_len,
        output_bytes,
    })
}

fn encode_chunk_raw_len(format: InstallerFormat, compressed: bool, payload_len: u64) -> Result<u64> {
    match format {
        InstallerFormat::Nsis3 => {
            let len_u32 = u32::try_from(payload_len).context("NSIS chunk exceeds 32-bit limit")?;
            if len_u32 > CHUNK_LEN_MASK {
                bail!("NSIS chunk size {len_u32} exceeds 31-bit NSIS chunk limit");
            }
            let raw = if compressed { COMPRESSED_CHUNK_FLAG | len_u32 } else { len_u32 };
            Ok(u64::from(raw))
        }
        InstallerFormat::Nsisbi => {
            if payload_len > CHUNK_LEN_MASK_U64 {
                bail!("NSISBI chunk size {payload_len} exceeds 63-bit NSISBI chunk limit");
            }
            Ok(if compressed {
                COMPRESSED_CHUNK_FLAG_U64 | payload_len
            } else {
                payload_len
            })
        }
    }
}

fn check_nsis3_datablock_offset(offset: u64) -> Result<u32> {
    let offset_i32 = i32::try_from(offset)
        .with_context(|| format!("repacked NSIS datablock offset {offset} exceeds 2 GiB NSIS 3 limit (use NSISBI)"))?;
    u32::try_from(offset_i32).context("repacked NSIS datablock offset is negative")
}

fn check_nsis3_archive_len(first_header_offset: u64, archive_len: u64) -> Result<u32> {
    let total_exe_len = first_header_offset
        .checked_add(archive_len)
        .context("repacked NSIS executable size overflow")?;
    i32::try_from(total_exe_len).with_context(|| {
        format!(
            "repacked NSIS executable size {total_exe_len} (stub {first_header_offset} + archive {archive_len}) exceeds 2 GiB NSIS 3 limit (use NSISBI)"
        )
    })?;
    u32::try_from(archive_len).context("repacked NSIS archive size exceeds 32-bit limit")
}

fn check_nsisbi_archive_len(archive_len: u64) -> Result<u32> {
    u32::try_from(archive_len).with_context(|| {
        format!("repacked NSISBI single-exe archive size {archive_len} exceeds 4 GiB u32::MAX limit (external .bin is not supported)")
    })
}

fn scan_datablock_chunks(
    file: &mut File,
    format: InstallerFormat,
    datablock_offset: u64,
    datablock_len: u64,
    replacements: &[PathBuf],
) -> Result<(Vec<ChunkMeta>, BTreeMap<u64, usize>)> {
    let chunk_header_size = format.chunk_header_size();
    let mut chunks = Vec::new();
    let mut offset_to_chunk = BTreeMap::new();
    let mut seen_replacements = vec![false; replacements.len()];
    let mut cursor = 0u64;
    let mut len_buf_4 = [0u8; 4];
    let mut len_buf_8 = [0u8; 8];
    let mut marker_buf = [0u8; PLACEHOLDER_LEN];

    while cursor < datablock_len {
        let header_end = cursor
            .checked_add(chunk_header_size)
            .context("NSIS datablock chunk header overflow")?;
        if header_end > datablock_len {
            bail!("truncated NSIS datablock chunk header at offset {cursor} (datablock length {datablock_len})");
        }
        file.seek(SeekFrom::Start(datablock_offset + cursor))?;
        let (raw_len, is_compressed, payload_len) = match format {
            InstallerFormat::Nsis3 => {
                file.read_exact(&mut len_buf_4)?;
                let raw = u32::from_le_bytes(len_buf_4);
                (u64::from(raw), (raw & COMPRESSED_CHUNK_FLAG) != 0, u64::from(raw & CHUNK_LEN_MASK))
            }
            InstallerFormat::Nsisbi => {
                file.read_exact(&mut len_buf_8)?;
                let raw = u64::from_le_bytes(len_buf_8);
                (raw, (raw & COMPRESSED_CHUNK_FLAG_U64) != 0, raw & CHUNK_LEN_MASK_U64)
            }
        };

        let next_cursor = header_end
            .checked_add(payload_len)
            .context("NSIS datablock chunk length overflow")?;
        if next_cursor > datablock_len {
            bail!("NSIS datablock chunk at offset {cursor} ({payload_len} bytes) extends past datablock end {datablock_len}");
        }

        let mut source = ChunkSource::InputDatablock;
        let mut keep_verbatim = is_compressed || payload_len == 0;

        if !is_compressed && !replacements.is_empty() && payload_len == PLACEHOLDER_LEN as u64 {
            file.read_exact(&mut marker_buf)?;
            if &marker_buf[..16] == PLACEHOLDER_MAGIC {
                let raw_index = u64::from_le_bytes(marker_buf[16..24].try_into().unwrap());
                let replacement_index = usize::try_from(raw_index).context("NSIS placeholder index overflows usize")?;
                let Some(real_path) = replacements.get(replacement_index) else {
                    bail!(
                        "NSIS placeholder index {replacement_index} out of bounds (have {} replacements)",
                        replacements.len()
                    );
                };
                if seen_replacements[replacement_index] {
                    bail!("NSIS placeholder index {replacement_index} appeared more than once in datablock");
                }
                seen_replacements[replacement_index] = true;
                let file_len = fs::metadata(real_path)
                    .with_context(|| format!("cannot stat replacement file {}", real_path.display()))?
                    .len();
                source = ChunkSource::ExternalFile {
                    replacement_index,
                    file_len,
                };
                keep_verbatim = false;
            }
        }

        let chunk_index = chunks.len();
        offset_to_chunk.insert(cursor, chunk_index);
        chunks.push(ChunkMeta {
            old_offset: cursor,
            raw_len,
            payload_len,
            keep_verbatim,
            source,
        });
        cursor = next_cursor;
    }

    if cursor != datablock_len {
        bail!("NSIS datablock scan stopped at {cursor}, expected {datablock_len}");
    }
    if let Some(missing) = seen_replacements.iter().position(|&seen| !seen) {
        bail!(
            "NSIS placeholder {missing} ({}) was not found in datablock",
            replacements[missing].display()
        );
    }
    Ok((chunks, offset_to_chunk))
}

fn collect_bytecode_patches(
    format: InstallerFormat,
    header: &[u8],
    chunks: &mut [ChunkMeta],
    offset_to_chunk: &BTreeMap<u64, usize>,
) -> Result<Vec<BytecodePatch>> {
    let (ent_off, ent_num) = read_block_header(header, 2);
    let (str_off, _) = read_block_header(header, 3);

    if ent_num == 0 {
        return Ok(Vec::new());
    }

    let entry_size = format.entry_size();
    let entries_bytes = str_off.checked_sub(ent_off).context("NSIS entries offset exceeds strings offset")?;
    if entries_bytes != ent_num.saturating_mul(entry_size) {
        bail!("unsupported NSIS entry size ({entries_bytes} bytes for {ent_num} entries); expected {entry_size}-byte entries");
    }

    let mut patches = Vec::new();
    for index in 0..ent_num {
        let base = ent_off + index * entry_size;
        let which = read_i32(header, base);
        if !(0..=MAX_KNOWN_OPCODE).contains(&which) {
            bail!("unsupported NSIS bytecode opcode {which} at entry {index}");
        }

        match (format, which) {
            (InstallerFormat::Nsis3, EW_EXTRACTFILE) => {
                let old_offset = u64::from(read_u32(header, base + 12));
                let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                    bail!("EW_EXTRACTFILE entry {index} references unknown datablock offset {old_offset}");
                };
                patches.push(BytecodePatch::Offset32 {
                    header_byte_offset: base + 12,
                    chunk_index,
                });
            }
            (InstallerFormat::Nsis3, EW_WRITEREG_NSIS3) => {
                let reg_type = read_i32(header, base + 20);
                if reg_type == REG_BINARY {
                    let old_offset = u64::from(read_u32(header, base + 16));
                    let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                        bail!("EW_WRITEREG (REG_BINARY) entry {index} references unknown datablock offset {old_offset}");
                    };
                    patches.push(BytecodePatch::Offset32 {
                        header_byte_offset: base + 16,
                        chunk_index,
                    });
                }
            }
            (InstallerFormat::Nsis3, EW_WRITEUNINSTALLER_NSIS3) => {
                let old_offset = u64::from(read_u32(header, base + 8));
                let icon_size = read_i32(header, base + 12);
                let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                    bail!("EW_WRITEUNINSTALLER entry {index} references unknown datablock offset {old_offset}");
                };
                patches.push(BytecodePatch::Offset32 {
                    header_byte_offset: base + 8,
                    chunk_index,
                });
                if icon_size != 0 {
                    // Without `!uninstfinalize`, NSIS stores uninstaller header/data in the immediately adjacent chunk
                    // (read with `offset = -1` by exehead). Keep it verbatim and in place right after chunk_index.
                    let tail_index = chunk_index + 1;
                    if tail_index >= chunks.len() {
                        bail!("EW_WRITEUNINSTALLER entry {index} (icon_size={icon_size}) has no following uninstaller data chunk");
                    }
                    chunks[tail_index].keep_verbatim = true;
                }
            }
            (InstallerFormat::Nsisbi, EW_EXTRACTFILE | EW_EXTRACTFILE_LONG) => {
                let old_offset = read_u64(header, base + 12);
                let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                    bail!("EW_EXTRACTFILE entry {index} references unknown datablock offset {old_offset}");
                };
                patches.push(BytecodePatch::Offset64 {
                    header_byte_offset: base + 12,
                    chunk_index,
                });
                patches.push(BytecodePatch::ChunkCrc32 {
                    header_byte_offset: base + 32,
                    chunk_index,
                });
            }
            (InstallerFormat::Nsisbi, EW_WRITEREG_NSISBI) => {
                // In NSISBI 3.12.2, `parm5` (`base + 24`) is `REG_BINARY (3)` for both WriteRegBin and WriteRegNone.
                let reg_type = read_i32(header, base + 24);
                if reg_type == REG_BINARY {
                    let old_offset = read_u64(header, base + 16);
                    let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                        bail!("EW_WRITEREG (REG_BINARY) entry {index} references unknown datablock offset {old_offset}");
                    };
                    patches.push(BytecodePatch::Offset64 {
                        header_byte_offset: base + 16,
                        chunk_index,
                    });
                    patches.push(BytecodePatch::ChunkCrc32 {
                        header_byte_offset: base + 32,
                        chunk_index,
                    });
                }
            }
            (InstallerFormat::Nsisbi, EW_WRITEUNINSTALLER_NSISBI) => {
                let old_offset = read_u64(header, base + 8);
                let icon_size = read_i32(header, base + 16);
                let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                    bail!("EW_WRITEUNINSTALLER entry {index} references unknown datablock offset {old_offset}");
                };
                chunks[chunk_index].keep_verbatim = true;
                patches.push(BytecodePatch::Offset64 {
                    header_byte_offset: base + 8,
                    chunk_index,
                });
                if icon_size == 0 {
                    patches.push(BytecodePatch::ChunkCrc32 {
                        header_byte_offset: base + 28,
                        chunk_index,
                    });
                } else {
                    let tail_index = chunk_index + 1;
                    if tail_index >= chunks.len() {
                        bail!("EW_WRITEUNINSTALLER entry {index} (icon_size={icon_size}) has no following uninstaller data chunk");
                    }
                    chunks[tail_index].keep_verbatim = true;
                    patches.push(BytecodePatch::ChunkCrc32 {
                        header_byte_offset: base + 24,
                        chunk_index,
                    });
                    patches.push(BytecodePatch::ChunkCrc32 {
                        header_byte_offset: base + 28,
                        chunk_index: tail_index,
                    });
                }
            }
            _ => {}
        }
    }

    Ok(patches)
}

const fn chunk_raw_size(chunk: ChunkMeta) -> u64 {
    match chunk.source {
        ChunkSource::InputDatablock => chunk.payload_len,
        ChunkSource::ExternalFile { file_len, .. } => file_len,
    }
}

fn is_already_compressed_extension(path: &Path) -> bool {
    let Some(ext) = path.extension().and_then(|value| value.to_str()) else {
        return false;
    };
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "gz" | "tgz" | "xz" | "bz2" | "zst" | "lz4" | "7z" | "png" | "jpg" | "jpeg" | "webp" | "gif" | "woff2" | "mp4" | "ogg" | "br"
    )
}

/// Checks whether `path` is already compressed: either by known compressed extension, or for `.zip` files
/// (not `.jar`) by inspecting the first non-empty Local File Header for a non-STORED compression method.
pub(crate) fn is_already_compressed_file(path: &Path) -> bool {
    if is_already_compressed_extension(path) {
        return true;
    }
    let Some(ext) = path.extension().and_then(|value| value.to_str()) else {
        return false;
    };
    if !ext.eq_ignore_ascii_case("zip") {
        return false;
    }
    is_deflated_zip(path)
}

fn is_deflated_zip(path: &Path) -> bool {
    const ZIP_LFH_SIG: u32 = 0x0403_4b50;
    const FLAG_DATA_DESCRIPTOR: u16 = 1 << 3;
    const MAX_HEADERS_TO_SCAN: usize = 16;

    let Ok(mut file) = File::open(path) else {
        return false;
    };
    let mut offset: u64 = 0;
    let mut lfh = [0u8; 30];
    for _ in 0..MAX_HEADERS_TO_SCAN {
        if file.seek(SeekFrom::Start(offset)).is_err() || file.read_exact(&mut lfh).is_err() {
            return false;
        }
        if u32::from_le_bytes([lfh[0], lfh[1], lfh[2], lfh[3]]) != ZIP_LFH_SIG {
            return false;
        }
        let flags = u16::from_le_bytes([lfh[6], lfh[7]]);
        let method = u16::from_le_bytes([lfh[8], lfh[9]]);
        if method != 0 {
            return true;
        }
        let comp_size = u64::from(u32::from_le_bytes([lfh[18], lfh[19], lfh[20], lfh[21]]));
        let uncomp_size = u64::from(u32::from_le_bytes([lfh[22], lfh[23], lfh[24], lfh[25]]));
        if uncomp_size > 0 || (flags & FLAG_DATA_DESCRIPTOR) != 0 {
            return false;
        }
        let name_len = u64::from(u16::from_le_bytes([lfh[26], lfh[27]]));
        let extra_len = u64::from(u16::from_le_bytes([lfh[28], lfh[29]]));
        let Some(next) = offset
            .checked_add(30)
            .and_then(|v| v.checked_add(name_len))
            .and_then(|v| v.checked_add(extra_len))
            .and_then(|v| v.checked_add(comp_size))
        else {
            return false;
        };
        offset = next;
    }
    false
}

/// Compresses all non-verbatim chunks in parallel, spilling compressed payloads immediately to `scratch_path` so peak
/// RAM stays small while all CPU cores remain busy.
///
/// For NSISBI, files larger than [`CLZMAMT_BLOCK_SIZE`] (4 MiB) are split into independent 4 MiB `CLZMAMT` blocks and
/// compressed in parallel across cores using a bounded sliding window; smaller files and per-chunk CRC32 hashing run
/// in a single global longest-processing-time-first `rayon` pass.
fn compress_chunks_to_scratch(
    input_path: &Path,
    format: InstallerFormat,
    datablock_offset: u64,
    chunks: &[ChunkMeta],
    replacements: &[PathBuf],
    scratch_path: &Path,
) -> Result<(Vec<ChunkPlacement>, Vec<u32>, usize)> {
    let mut placements = vec![ChunkPlacement::KeepInputChunk; chunks.len()];
    let mut chunk_crcs = if format == InstallerFormat::Nsisbi {
        vec![0u32; chunks.len()]
    } else {
        Vec::new()
    };
    let mut large_clzmamt_indices: Vec<usize> = Vec::new();
    let mut work_items: Vec<ChunkWork> = Vec::new();

    for (index, &chunk) in chunks.iter().enumerate() {
        if chunk.keep_verbatim {
            if format == InstallerFormat::Nsisbi {
                work_items.push(ChunkWork::HashOnly(index));
            }
            continue;
        }
        if let ChunkSource::ExternalFile {
            replacement_index,
            file_len,
        } = chunk.source
            && is_already_compressed_file(&replacements[replacement_index])
        {
            encode_chunk_raw_len(format, false, file_len)?;
            placements[index] = ChunkPlacement::UncompressedExternal {
                replacement_index,
                file_len,
            };
            if format == InstallerFormat::Nsisbi {
                work_items.push(ChunkWork::HashOnly(index));
            }
            continue;
        }
        if format == InstallerFormat::Nsisbi && chunk_raw_size(chunk) > CLZMAMT_LARGE_FILE_THRESHOLD {
            large_clzmamt_indices.push(index);
        } else {
            work_items.push(ChunkWork::Compress(index));
        }
    }

    let scratch_file = File::create(scratch_path).with_context(|| format!("cannot create {}", scratch_path.display()))?;
    let mut scratch_writer = BufWriter::with_capacity(COPY_BUF_SIZE, scratch_file);
    let mut scratch_offset = 0u64;
    let mut compressed_count = 0usize;

    // Phase A (NSISBI only): compress very large (> 32 MiB) files across cores with a bounded sliding window.
    if !large_clzmamt_indices.is_empty() {
        large_clzmamt_indices.sort_by(|&first, &second| {
            chunk_raw_size(chunks[second])
                .cmp(&chunk_raw_size(chunks[first]))
                .then_with(|| first.cmp(&second))
        });
        let mut input_file = File::open(input_path).with_context(|| format!("cannot open {}", input_path.display()))?;

        for chunk_index in large_clzmamt_indices {
            let chunk = chunks[chunk_index];
            let chunk_start = scratch_offset;
            let compressed = compress_large_clzmamt_chunk(
                &mut input_file,
                datablock_offset,
                chunk,
                replacements,
                &mut scratch_writer,
                chunk_start,
            )?;

            if let Some((compressed_len, crc32)) = compressed {
                encode_chunk_raw_len(format, true, compressed_len)?;
                placements[chunk_index] = ChunkPlacement::CompressedInScratch {
                    scratch_offset: chunk_start,
                    compressed_len,
                };
                chunk_crcs[chunk_index] = crc32;
                scratch_offset = chunk_start
                    .checked_add(compressed_len)
                    .context("NSIS scratch file offset overflow")?;
                compressed_count += 1;
            } else {
                match chunk.source {
                    ChunkSource::ExternalFile {
                        replacement_index,
                        file_len,
                    } => {
                        encode_chunk_raw_len(format, false, file_len)?;
                        placements[chunk_index] = ChunkPlacement::UncompressedExternal {
                            replacement_index,
                            file_len,
                        };
                    }
                    ChunkSource::InputDatablock => {
                        placements[chunk_index] = ChunkPlacement::KeepInputChunk;
                    }
                }
                work_items.push(ChunkWork::HashOnly(chunk_index));
            }
        }
    }

    // Phase B: longest-processing-time-first scheduling keeps multi-hundred-MiB binaries (NSIS 3) and medium files
    // running from t=0 alongside thousands of smaller files, preventing single-core tail stalls.
    work_items.sort_by(|&first, &second| {
        let first_idx = match first {
            ChunkWork::Compress(idx) | ChunkWork::HashOnly(idx) => idx,
        };
        let second_idx = match second {
            ChunkWork::Compress(idx) | ChunkWork::HashOnly(idx) => idx,
        };
        chunk_raw_size(chunks[second_idx])
            .cmp(&chunk_raw_size(chunks[first_idx]))
            .then_with(|| first_idx.cmp(&second_idx))
    });

    type ChunkUpdate = (usize, Option<ChunkPlacement>, u32);
    let (sender, receiver) = mpsc::sync_channel::<WorkerMessage>(CHANNEL_BOUND);
    let writer_handle = std::thread::spawn(move || -> Result<(Vec<ChunkUpdate>, usize)> {
        let mut updates = Vec::new();

        for msg in receiver {
            match msg {
                WorkerMessage::Compressed {
                    chunk_index,
                    payload,
                    crc32,
                } => {
                    let comp_len = payload.len() as u64;
                    encode_chunk_raw_len(format, true, comp_len)?;
                    scratch_writer.write_all(&payload)?;
                    updates.push((
                        chunk_index,
                        Some(ChunkPlacement::CompressedInScratch {
                            scratch_offset,
                            compressed_len: comp_len,
                        }),
                        crc32,
                    ));
                    scratch_offset = scratch_offset.checked_add(comp_len).context("NSIS scratch file offset overflow")?;
                    compressed_count += 1;
                }
                WorkerMessage::UncompressedExternal {
                    chunk_index,
                    replacement_index,
                    file_len,
                    crc32,
                } => {
                    updates.push((
                        chunk_index,
                        Some(ChunkPlacement::UncompressedExternal {
                            replacement_index,
                            file_len,
                        }),
                        crc32,
                    ));
                }
                WorkerMessage::KeepInputChunk { chunk_index, crc32 } => {
                    updates.push((chunk_index, Some(ChunkPlacement::KeepInputChunk), crc32));
                }
                WorkerMessage::HashOnly { chunk_index, crc32 } => {
                    updates.push((chunk_index, None, crc32));
                }
            }
        }

        scratch_writer.flush()?;
        Ok((updates, compressed_count))
    });

    let chunk_header_size = format.chunk_header_size();
    let next_work = AtomicUsize::new(0);
    let aborted = AtomicBool::new(false);
    let worker_results: Vec<Result<()>> = rayon::broadcast(|_| -> Result<()> {
        let mut reader = File::open(input_path)
            .with_context(|| format!("cannot open {}", input_path.display()))
            .inspect_err(|_| aborted.store(true, Ordering::Relaxed))?;
        let mut hash_buf = vec![0u8; COPY_BUF_SIZE];
        let tx = sender.clone();

        loop {
            if aborted.load(Ordering::Relaxed) {
                return Ok(());
            }
            let pos = next_work.fetch_add(1, Ordering::Relaxed);
            let Some(&work) = work_items.get(pos) else {
                return Ok(());
            };

            let msg = (|| -> Result<WorkerMessage> {
                match work {
                    ChunkWork::HashOnly(chunk_index) => {
                        let chunk = chunks[chunk_index];
                        let crc32 = match placements[chunk_index] {
                            ChunkPlacement::KeepInputChunk => {
                                reader.seek(SeekFrom::Start(datablock_offset + chunk.old_offset + chunk_header_size))?;
                                hash_nsisbi_chunk_reader(&mut reader, chunk.payload_len, chunk.raw_len, &mut hash_buf)?
                            }
                            ChunkPlacement::UncompressedExternal {
                                replacement_index,
                                file_len,
                            } => {
                                let real_path = &replacements[replacement_index];
                                let mut src = File::open(real_path).with_context(|| format!("cannot open {}", real_path.display()))?;
                                hash_nsisbi_chunk_reader(&mut src, file_len, file_len, &mut hash_buf)?
                            }
                            ChunkPlacement::CompressedInScratch { .. } => {
                                bail!("unexpected HashOnly work item for compressed chunk {chunk_index}");
                            }
                        };
                        Ok(WorkerMessage::HashOnly { chunk_index, crc32 })
                    }
                    ChunkWork::Compress(chunk_index) => {
                        let chunk = chunks[chunk_index];
                        match chunk.source {
                            ChunkSource::InputDatablock => {
                                let payload_len = usize::try_from(chunk.payload_len).context("NSIS chunk payload overflows usize")?;
                                let mut raw = vec![0u8; payload_len];
                                reader.seek(SeekFrom::Start(datablock_offset + chunk.old_offset + chunk_header_size))?;
                                reader.read_exact(&mut raw)?;
                                let compressed = match format {
                                    InstallerFormat::Nsis3 => compress_lzma_chunk(&raw)?,
                                    InstallerFormat::Nsisbi => compress_clzmamt_chunk(&raw)?,
                                };
                                if let Some(payload) = compressed {
                                    let crc32 = if format == InstallerFormat::Nsisbi {
                                        compute_nsisbi_chunk_crc32(&payload, COMPRESSED_CHUNK_FLAG_U64 | (payload.len() as u64))
                                    } else {
                                        0
                                    };
                                    Ok(WorkerMessage::Compressed {
                                        chunk_index,
                                        payload,
                                        crc32,
                                    })
                                } else {
                                    let crc32 = if format == InstallerFormat::Nsisbi {
                                        compute_nsisbi_chunk_crc32(&raw, chunk.raw_len)
                                    } else {
                                        0
                                    };
                                    Ok(WorkerMessage::KeepInputChunk { chunk_index, crc32 })
                                }
                            }
                            ChunkSource::ExternalFile {
                                replacement_index,
                                file_len,
                            } => {
                                let real_path = &replacements[replacement_index];
                                let raw = fs::read(real_path).with_context(|| format!("cannot read {}", real_path.display()))?;
                                if raw.len() as u64 != file_len {
                                    bail!(
                                        "replacement file {} size changed during packaging ({} != {file_len})",
                                        real_path.display(),
                                        raw.len()
                                    );
                                }
                                let compressed = match format {
                                    InstallerFormat::Nsis3 => compress_lzma_chunk(&raw)?,
                                    InstallerFormat::Nsisbi => compress_clzmamt_chunk(&raw)?,
                                };
                                if let Some(payload) = compressed {
                                    let crc32 = if format == InstallerFormat::Nsisbi {
                                        compute_nsisbi_chunk_crc32(&payload, COMPRESSED_CHUNK_FLAG_U64 | (payload.len() as u64))
                                    } else {
                                        0
                                    };
                                    Ok(WorkerMessage::Compressed {
                                        chunk_index,
                                        payload,
                                        crc32,
                                    })
                                } else {
                                    encode_chunk_raw_len(format, false, file_len)?;
                                    let crc32 = if format == InstallerFormat::Nsisbi {
                                        compute_nsisbi_chunk_crc32(&raw, file_len)
                                    } else {
                                        0
                                    };
                                    Ok(WorkerMessage::UncompressedExternal {
                                        chunk_index,
                                        replacement_index,
                                        file_len,
                                        crc32,
                                    })
                                }
                            }
                        }
                    }
                }
            })()
            .inspect_err(|_| aborted.store(true, Ordering::Relaxed))?;

            if tx.send(msg).is_err() {
                aborted.store(true, Ordering::Relaxed);
                bail!("NSIS scratch writer thread terminated early");
            }
        }
    });

    drop(sender);
    let writer_outcome = writer_handle
        .join()
        .map_err(|_panic| anyhow::anyhow!("NSIS scratch writer thread panicked"))?;

    for result in worker_results {
        result?;
    }
    let (updates, total_compressed) = writer_outcome?;
    for (chunk_index, placement, crc32) in updates {
        if let Some(p) = placement {
            placements[chunk_index] = p;
        }
        if format == InstallerFormat::Nsisbi {
            chunk_crcs[chunk_index] = crc32;
        }
    }

    Ok((placements, chunk_crcs, total_compressed))
}

/// Compresses a single large (`> 4 MiB`) NSISBI file into `CLZMAMT` blocks across rayon workers using a bounded
/// sliding window, writing completed blocks in deterministic order directly to `scratch_writer`.
///
/// Returns `Ok(Some((compressed_len, chunk_crc32)))` when compressed data fits within the stub's per-block buffer limit
/// and is strictly smaller than `uncompressed_len`, or `Ok(None)` (rewinding `scratch_writer` to `chunk_start`) when
/// the chunk should be stored uncompressed.
fn compress_large_clzmamt_chunk(
    input_file: &mut File,
    datablock_offset: u64,
    chunk: ChunkMeta,
    replacements: &[PathBuf],
    scratch_writer: &mut BufWriter<File>,
    chunk_start: u64,
) -> Result<Option<(u64, u32)>> {
    let uncompressed_len = chunk_raw_size(chunk);
    let mut external_file;
    let mut source: Box<dyn Read + Send> = match chunk.source {
        ChunkSource::InputDatablock => {
            input_file.seek(SeekFrom::Start(datablock_offset + chunk.old_offset + 8))?;
            Box::new(Read::by_ref(input_file).take(chunk.payload_len))
        }
        ChunkSource::ExternalFile { replacement_index, .. } => {
            let real_path = &replacements[replacement_index];
            external_file = File::open(real_path).with_context(|| format!("cannot open {}", real_path.display()))?;
            Box::new(&mut external_file)
        }
    };

    let window_size = rayon::current_num_threads().clamp(2, CLZMAMT_MAX_INFLIGHT_BLOCKS);

    let mut next_block_idx = 0usize;
    let mut next_to_write = 0usize;
    let mut in_flight = 0usize;
    let mut eof = false;
    let mut bytes_read_total = 0u64;
    let mut ready: BTreeMap<usize, Vec<u8>> = BTreeMap::new();
    let mut total_compressed_len = 0u64;
    let mut crc_hasher = Crc32Hasher::new();
    let mut fallback_uncompressed = false;
    let mut first_error: Option<anyhow::Error> = None;

    rayon::scope(|scope| {
        let (tx, rx) = mpsc::channel::<Result<(usize, Option<Vec<u8>>)>>();
        while (!eof || in_flight > 0) && first_error.is_none() {
            while !eof && !fallback_uncompressed && in_flight < window_size {
                match read_up_to(&mut source, CLZMAMT_BLOCK_SIZE) {
                    Ok(buf) => {
                        if buf.is_empty() {
                            eof = true;
                            break;
                        }
                        bytes_read_total += buf.len() as u64;
                        let block_idx = next_block_idx;
                        next_block_idx += 1;
                        in_flight += 1;
                        let block_tx = tx.clone();
                        scope.spawn(move |_| {
                            let res = compress_clzmamt_block(&buf).map(|opt| (block_idx, opt));
                            let _ = block_tx.send(res);
                        });
                    }
                    Err(error) => {
                        first_error = Some(error.into());
                        break;
                    }
                }
            }

            if in_flight == 0 {
                break;
            }

            match rx.recv() {
                Ok(Ok((block_idx, Some(compressed_block)))) => {
                    in_flight -= 1;
                    if fallback_uncompressed || first_error.is_some() {
                        continue;
                    }
                    ready.insert(block_idx, compressed_block);
                    while let Some(block) = ready.remove(&next_to_write) {
                        let block_len = block.len();
                        let projected = total_compressed_len
                            .saturating_add(3)
                            .saturating_add(block_len as u64)
                            .saturating_add(3);
                        if projected >= uncompressed_len {
                            fallback_uncompressed = true;
                            ready.clear();
                            break;
                        }
                        let len_header = [
                            u8::try_from(block_len & 0xff).unwrap(),
                            u8::try_from((block_len >> 8) & 0xff).unwrap(),
                            u8::try_from((block_len >> 16) & 0xff).unwrap(),
                        ];
                        if let Err(error) = scratch_writer
                            .write_all(&len_header)
                            .and_then(|()| scratch_writer.write_all(&block))
                        {
                            first_error = Some(error.into());
                            break;
                        }
                        crc_hasher.update(&len_header);
                        crc_hasher.update(&block);
                        total_compressed_len += 3 + block_len as u64;
                        next_to_write += 1;
                    }
                }
                Ok(Ok((_, None))) => {
                    in_flight -= 1;
                    fallback_uncompressed = true;
                    ready.clear();
                }
                Ok(Err(error)) => {
                    in_flight -= 1;
                    if first_error.is_none() {
                        first_error = Some(error);
                    }
                }
                Err(_) => {
                    if first_error.is_none() {
                        first_error = Some(anyhow::anyhow!("CLZMAMT block worker channel closed unexpectedly"));
                    }
                    break;
                }
            }
        }
    });

    if let Some(error) = first_error {
        return Err(error);
    }

    if !fallback_uncompressed && bytes_read_total != uncompressed_len {
        bail!("file size changed during CLZMAMT compression ({bytes_read_total} != {uncompressed_len})");
    }

    if fallback_uncompressed {
        scratch_writer.flush()?;
        scratch_writer.seek(SeekFrom::Start(chunk_start))?;
        return Ok(None);
    }

    // Write the 3-byte CLZMAMT terminator (`00 00 00`) and finalize per-chunk CRC32.
    let terminator = [0u8; 3];
    scratch_writer.write_all(&terminator)?;
    crc_hasher.update(&terminator);
    total_compressed_len += 3;

    let raw_len = COMPRESSED_CHUNK_FLAG_U64 | total_compressed_len;
    crc_hasher.update(&raw_len.to_le_bytes());
    Ok(Some((total_compressed_len, crc_hasher.finalize())))
}

fn read_up_to<R: Read>(reader: &mut R, max_len: usize) -> io::Result<Vec<u8>> {
    let mut buf = vec![0u8; max_len];
    let mut filled = 0usize;
    while filled < max_len {
        match reader.read(&mut buf[filled..]) {
            Ok(0) => break,
            Ok(n) => filled += n,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
            Err(error) => return Err(error),
        }
    }
    buf.truncate(filled);
    Ok(buf)
}

struct FinalExeParams<'a> {
    input_file: &'a mut File,
    format: InstallerFormat,
    first_header_offset: u64,
    flags: u32,
    header_len: u32,
    archive_len: u32,
    header_chunk_raw_len: u64,
    header_chunk_payload: &'a [u8],
    datablock_offset: u64,
    chunks: &'a [ChunkMeta],
    placements: &'a [ChunkPlacement],
    replacements: &'a [PathBuf],
    scratch_path: &'a Path,
    has_crc: bool,
    output: &'a Path,
}

fn write_final_exe(params: &mut FinalExeParams<'_>) -> Result<u64> {
    let out_file = File::create(params.output).with_context(|| format!("cannot create {}", params.output.display()))?;
    let mut writer = BufWriter::with_capacity(COPY_BUF_SIZE, out_file);
    let mut copy_buf = vec![0u8; COPY_BUF_SIZE];

    // NSIS skips the first 512 bytes (DOS + PE headers) when computing the installer CRC32 so Authenticode
    // signing can patch the PE checksum and certificate table without invalidating the NSIS CRC check.
    params.input_file.seek(SeekFrom::Start(0))?;
    copy_exact(params.input_file, &mut writer, CRC_START_OFFSET, &mut copy_buf)?;

    let mut scratch_file = File::open(params.scratch_path).with_context(|| format!("cannot open {}", params.scratch_path.display()))?;

    match params.format {
        InstallerFormat::Nsis3 => {
            let mut crc_writer = CrcWriter::new(&mut writer);
            copy_exact(
                params.input_file,
                &mut crc_writer,
                params.first_header_offset - CRC_START_OFFSET,
                &mut copy_buf,
            )?;

            crc_writer.write_all(&params.flags.to_le_bytes())?;
            crc_writer.write_all(FIRST_HEADER_MAGIC)?;
            crc_writer.write_all(&params.header_len.to_le_bytes())?;
            crc_writer.write_all(&params.archive_len.to_le_bytes())?;

            let header_raw_u32 = u32::try_from(params.header_chunk_raw_len).context("NSIS 3 header raw length overflows u32")?;
            crc_writer.write_all(&header_raw_u32.to_le_bytes())?;
            crc_writer.write_all(params.header_chunk_payload)?;

            for (&chunk, &placement) in params.chunks.iter().zip(params.placements) {
                match placement {
                    ChunkPlacement::KeepInputChunk => {
                        params
                            .input_file
                            .seek(SeekFrom::Start(params.datablock_offset + chunk.old_offset))?;
                        copy_exact(params.input_file, &mut crc_writer, 4 + chunk.payload_len, &mut copy_buf)?;
                    }
                    ChunkPlacement::CompressedInScratch {
                        scratch_offset,
                        compressed_len,
                    } => {
                        let raw_u32 = COMPRESSED_CHUNK_FLAG | u32::try_from(compressed_len).context("compressed chunk overflows u32")?;
                        crc_writer.write_all(&raw_u32.to_le_bytes())?;
                        scratch_file.seek(SeekFrom::Start(scratch_offset))?;
                        copy_exact(&mut scratch_file, &mut crc_writer, compressed_len, &mut copy_buf)?;
                    }
                    ChunkPlacement::UncompressedExternal {
                        replacement_index,
                        file_len,
                    } => {
                        let real_path = &params.replacements[replacement_index];
                        let mut src = File::open(real_path).with_context(|| format!("cannot open {}", real_path.display()))?;
                        let len_u32 = u32::try_from(file_len).context("uncompressed chunk overflows u32")?;
                        crc_writer.write_all(&len_u32.to_le_bytes())?;
                        copy_exact(&mut src, &mut crc_writer, file_len, &mut copy_buf)?;
                    }
                }
            }

            let (crc, crc_bytes_written) = crc_writer.finish();
            let mut total_written = CRC_START_OFFSET + crc_bytes_written;

            if params.has_crc {
                writer.write_all(&crc.to_le_bytes())?;
                total_written += 4;
            }
            writer.flush()?;
            Ok(total_written)
        }
        InstallerFormat::Nsisbi => {
            // NSISBI trailer: t1 = crc32(header_payload || header_raw_len_u64_le),
            // t2 = crc32(exe[512 .. firstheader_offset + 36] || t1_le). No datablock CRC pass needed.
            let mut crc_writer = CrcWriter::new(&mut writer);
            copy_exact(
                params.input_file,
                &mut crc_writer,
                params.first_header_offset - CRC_START_OFFSET,
                &mut copy_buf,
            )?;

            crc_writer.write_all(&params.flags.to_le_bytes())?;
            crc_writer.write_all(FIRST_HEADER_MAGIC)?;
            crc_writer.write_all(&params.header_len.to_le_bytes())?;
            crc_writer.write_all(&params.archive_len.to_le_bytes())?;
            crc_writer.write_all(&0u64.to_le_bytes())?;

            let header_crc_t1 = compute_nsisbi_chunk_crc32(params.header_chunk_payload, params.header_chunk_raw_len);
            crc_writer.hasher.update(&header_crc_t1.to_le_bytes());
            let (trailer_t2, prefix_crc_bytes) = crc_writer.finish();
            let mut total_written = CRC_START_OFFSET + prefix_crc_bytes;

            writer.write_all(&params.header_chunk_raw_len.to_le_bytes())?;
            writer.write_all(params.header_chunk_payload)?;
            total_written += 8 + params.header_chunk_payload.len() as u64;

            for (&chunk, &placement) in params.chunks.iter().zip(params.placements) {
                match placement {
                    ChunkPlacement::KeepInputChunk => {
                        params
                            .input_file
                            .seek(SeekFrom::Start(params.datablock_offset + chunk.old_offset))?;
                        let chunk_bytes = 8 + chunk.payload_len;
                        copy_exact(params.input_file, &mut writer, chunk_bytes, &mut copy_buf)?;
                        total_written += chunk_bytes;
                    }
                    ChunkPlacement::CompressedInScratch {
                        scratch_offset,
                        compressed_len,
                    } => {
                        let raw_u64 = COMPRESSED_CHUNK_FLAG_U64 | compressed_len;
                        writer.write_all(&raw_u64.to_le_bytes())?;
                        scratch_file.seek(SeekFrom::Start(scratch_offset))?;
                        copy_exact(&mut scratch_file, &mut writer, compressed_len, &mut copy_buf)?;
                        total_written += 8 + compressed_len;
                    }
                    ChunkPlacement::UncompressedExternal {
                        replacement_index,
                        file_len,
                    } => {
                        let real_path = &params.replacements[replacement_index];
                        let mut src = File::open(real_path).with_context(|| format!("cannot open {}", real_path.display()))?;
                        writer.write_all(&file_len.to_le_bytes())?;
                        copy_exact(&mut src, &mut writer, file_len, &mut copy_buf)?;
                        total_written += 8 + file_len;
                    }
                }
            }

            if params.has_crc {
                writer.write_all(&header_crc_t1.to_le_bytes())?;
                writer.write_all(&trailer_t2.to_le_bytes())?;
                total_written += 8;
            }
            writer.flush()?;
            Ok(total_written)
        }
    }
}

/// Compresses `raw` into the NSIS LZMA chunk wire format (`[props: u8][dict_size: u32 LE][raw LZMA1 stream + EOS]`).
///
/// Returns `Ok(None)` when the compressed chunk is not smaller than `raw` (matching `SetCompress auto`).
pub(crate) fn compress_lzma_chunk(raw: &[u8]) -> Result<Option<Vec<u8>>> {
    if raw.is_empty() {
        return Ok(None);
    }

    let compressed = encode_lzma_stream(raw)?;
    if compressed.len() < raw.len() {
        Ok(Some(compressed))
    } else {
        Ok(None)
    }
}

/// Compresses one `CLZMAMT` block (`<= 4 MiB`) into `[props: u8][dict_size: u32 LE][raw LZMA1 stream + EOS]`.
///
/// Returns `Ok(None)` if the compressed block exceeds the NSISBI stub input buffer limit (`0x466a66`).
fn compress_clzmamt_block(block: &[u8]) -> Result<Option<Vec<u8>>> {
    let compressed = encode_lzma_stream(block)?;
    if compressed.len() > CLZMAMT_MAX_COMPRESSED_BLOCK {
        return Ok(None);
    }
    Ok(Some(compressed))
}

/// Compresses `raw` into the NSISBI `CLZMAMT` wire format (`[u24_le len][props][dict_size][raw LZMA]*[00 00 00]`),
/// splitting payloads larger than [`CLZMAMT_BLOCK_SIZE`] into independent 4 MiB blocks.
///
/// Returns `Ok(None)` if any compressed block exceeds [`CLZMAMT_MAX_COMPRESSED_BLOCK`] or if the total `CLZMAMT`
/// payload is not strictly smaller than `raw`.
pub(crate) fn compress_clzmamt_chunk(raw: &[u8]) -> Result<Option<Vec<u8>>> {
    if raw.is_empty() {
        return Ok(None);
    }

    let mut out = Vec::with_capacity((raw.len() / 2).min(64 * 1024) + 16);
    for block in raw.chunks(CLZMAMT_BLOCK_SIZE) {
        let Some(compressed_block) = compress_clzmamt_block(block)? else {
            return Ok(None);
        };
        let block_len = compressed_block.len();
        if out.len().saturating_add(3).saturating_add(block_len).saturating_add(3) >= raw.len() {
            return Ok(None);
        }
        out.push(u8::try_from(block_len & 0xff).unwrap());
        out.push(u8::try_from((block_len >> 8) & 0xff).unwrap());
        out.push(u8::try_from((block_len >> 16) & 0xff).unwrap());
        out.extend_from_slice(&compressed_block);
    }
    out.extend_from_slice(&[0, 0, 0]);

    if out.len() < raw.len() { Ok(Some(out)) } else { Ok(None) }
}

fn encode_lzma_stream(raw: &[u8]) -> Result<Vec<u8>> {
    let mut options = LzmaOptions::with_preset(LZMA_PRESET);
    options.dict_size = adaptive_dict_size(raw.len());
    let props = options.get_props();

    let mut out = Vec::with_capacity(5 + (raw.len() / 2).min(64 * 1024));
    out.push(props);
    out.extend_from_slice(&options.dict_size.to_le_bytes());

    let mut writer = LzmaWriter::new_no_header(out, &options, true).context("cannot initialize LZMA encoder")?;
    writer.write_all(raw).context("LZMA compression failed")?;
    writer.finish().context("cannot finish LZMA stream")
}

pub(crate) fn compute_nsisbi_chunk_crc32(payload: &[u8], raw_len: u64) -> u32 {
    let mut hasher = Crc32Hasher::new();
    hasher.update(payload);
    hasher.update(&raw_len.to_le_bytes());
    hasher.finalize()
}

fn hash_nsisbi_chunk_reader<R: Read>(reader: &mut R, mut remaining: u64, raw_len: u64, buf: &mut [u8]) -> Result<u32> {
    let mut hasher = Crc32Hasher::new();
    while remaining > 0 {
        let to_read = usize::try_from(remaining.min(buf.len() as u64)).unwrap_or(buf.len());
        reader.read_exact(&mut buf[..to_read])?;
        hasher.update(&buf[..to_read]);
        remaining -= to_read as u64;
    }
    hasher.update(&raw_len.to_le_bytes());
    Ok(hasher.finalize())
}

const fn adaptive_dict_size(raw_len: usize) -> u32 {
    #[expect(clippy::cast_possible_truncation, reason = "values above MAX_LZMA_DICT_SIZE are clamped first")]
    let clamped = if raw_len > MAX_LZMA_DICT_SIZE as usize {
        MAX_LZMA_DICT_SIZE
    } else {
        raw_len as u32
    };
    let pow2 = match clamped.checked_next_power_of_two() {
        Some(value) => value,
        None => MAX_LZMA_DICT_SIZE,
    };
    if pow2 < MIN_LZMA_DICT_SIZE {
        MIN_LZMA_DICT_SIZE
    } else if pow2 > MAX_LZMA_DICT_SIZE {
        MAX_LZMA_DICT_SIZE
    } else {
        pow2
    }
}

fn copy_exact<R: Read, W: Write>(reader: &mut R, writer: &mut W, mut remaining: u64, buf: &mut [u8]) -> Result<()> {
    while remaining > 0 {
        let to_read = usize::try_from(remaining.min(buf.len() as u64)).unwrap_or(buf.len());
        reader.read_exact(&mut buf[..to_read])?;
        writer.write_all(&buf[..to_read])?;
        remaining -= to_read as u64;
    }
    Ok(())
}

struct CrcWriter<W: Write> {
    inner: W,
    hasher: Crc32Hasher,
    written: u64,
}

impl<W: Write> CrcWriter<W> {
    fn new(inner: W) -> Self {
        Self {
            inner,
            hasher: Crc32Hasher::new(),
            written: 0,
        }
    }

    fn finish(self) -> (u32, u64) {
        (self.hasher.finalize(), self.written)
    }
}

impl<W: Write> Write for CrcWriter<W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let written = self.inner.write(buf)?;
        self.hasher.update(&buf[..written]);
        self.written += written as u64;
        Ok(written)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

struct TempFileGuard {
    path: PathBuf,
}

impl TempFileGuard {
    fn next_to(target: &Path, suffix: &str) -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        let name = target.file_name().and_then(|value| value.to_str()).unwrap_or("nsis");
        let path = target.with_file_name(format!(".{name}.{}.{id}.{suffix}", std::process::id()));
        Self { path }
    }
}

impl Drop for TempFileGuard {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.path);
    }
}

#[cfg(test)]
mod tests;
