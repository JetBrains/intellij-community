// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Parallel LZMA post-compression of non-solid NSIS 3 installer executables.
//!
//! `makensis` compresses each datablock entry sequentially on a single thread and cannot hold more than 2 GiB of
//! uncompressed data in its 32-bit datablock buffer. When `nsis.rs` stages tiny 24-byte placeholder files under
//! `SetCompress off` / `SetCompress auto` (preserving exact file names, timestamps, and `AddSize` section sizes),
//! `makensis` builds the real LZMA PE stub, UI resources, plugins, and signed `Uninstall.exe` in under a second.
//! [`repack_nsis_lzma_with_replacements`] then reads the real product files, compresses them in parallel with `rayon`
//! and `lzma-rust2`, rewrites every bytecode datablock offset, recompresses the common header, updates `firstheader`,
//! and recomputes the NSIS CRC32.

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
    CHUNK_LEN_MASK, COMPRESSED_CHUNK_FLAG, ENTRY_SIZE_NSIS, EW_EXTRACTFILE, FIRST_HEADER_MAGIC, FIRST_HEADER_SIZE_NSIS, NSISBI_FLAGS_MASK,
    NsisCompression, decompress_common_header, find_first_header, read_block_header, read_i32, read_u32,
};

const FH_FLAGS_NO_CRC: u32 = 0x4;
const CRC_START_OFFSET: u64 = 512;

const EW_WRITEREG: i32 = 51;
const EW_WRITEUNINSTALLER: i32 = 62;
const REG_BINARY: i32 = 3;
/// Highest opcode defined in NSIS 3.11 (`EW_LOADANDSETIMAGE`).
const MAX_KNOWN_NSIS3_OPCODE: i32 = 71;

const MIN_LZMA_DICT_SIZE: u32 = 4096;
const MAX_LZMA_DICT_SIZE: u32 = 4 * 1024 * 1024;
const LZMA_PRESET: u32 = 4;

/// Fixed 24-byte marker written into placeholder files (`PLACEHOLDER_MAGIC` + little-endian `u64` index).
pub(crate) const PLACEHOLDER_MAGIC: &[u8; 16] = b"JB_NSIS_PLACEHLD";
pub(crate) const PLACEHOLDER_LEN: usize = 24;

/// Number of completed compressed chunks buffered between rayon workers and the scratch writer thread.
const CHANNEL_BOUND: usize = 8;
const COPY_BUF_SIZE: usize = 256 * 1024;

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
    /// Read uncompressed payload from the input `.exe` datablock at `old_offset + 4`.
    InputDatablock,
    /// Read uncompressed payload from `replacements[replacement_index]`.
    ExternalFile { replacement_index: usize, file_len: u64 },
}

#[derive(Debug, Clone, Copy)]
struct ChunkMeta {
    old_offset: u64,
    payload_len: u64,
    keep_verbatim: bool,
    source: ChunkSource,
}

#[derive(Debug, Clone, Copy)]
struct OffsetPatch {
    header_byte_offset: usize,
    chunk_index: usize,
}

#[derive(Debug, Clone, Copy)]
enum ChunkPlacement {
    /// Copy the original 4-byte length + payload verbatim from the input `.exe` datablock.
    KeepInputChunk,
    /// Copy 4-byte compressed header + compressed payload from the scratch file at `scratch_offset`.
    CompressedInScratch { scratch_offset: u64, compressed_len: u32 },
    /// Write 4-byte uncompressed length + raw bytes streamed from `replacements[replacement_index]`.
    UncompressedExternal { replacement_index: usize, file_len: u32 },
}

enum WorkerMessage {
    Compressed {
        chunk_index: usize,
        payload: Vec<u8>,
    },
    UncompressedExternal {
        chunk_index: usize,
        replacement_index: usize,
        file_len: u32,
    },
    KeepInputChunk {
        chunk_index: usize,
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

/// Repacks an unsigned non-solid NSIS 3 LZMA installer by compressing uncompressed datablock chunks in parallel.
///
/// The input must not have trailing data (such as an Authenticode signature); sign `output` after repacking.
pub fn repack_nsis_lzma(input: &Path, output: &Path) -> Result<RepackStats> {
    repack_nsis_lzma_with_replacements(input, output, &[])
}

/// Repacks an unsigned non-solid NSIS 3 LZMA installer, replacing any 24-byte placeholder chunks with the real files
/// from `replacements` and compressing all uncompressed chunks in parallel.
pub fn repack_nsis_lzma_with_replacements(input: &Path, output: &Path, replacements: &[PathBuf]) -> Result<RepackStats> {
    let mut file = File::open(input).with_context(|| format!("cannot open {}", input.display()))?;
    let file_len = file.metadata().with_context(|| format!("cannot stat {}", input.display()))?.len();

    let first = find_first_header(&mut file, file_len).with_context(|| format!("cannot locate NSIS header in {}", input.display()))?;
    if (first.flags & NSISBI_FLAGS_MASK) != 0 {
        bail!(
            "NSISBI installer {} (flags={:#x}) is not supported for parallel LZMA repacking",
            input.display(),
            first.flags
        );
    }
    if first.offset < CRC_START_OFFSET {
        bail!(
            "NSIS firstheader offset {} in {} is before CRC start offset {CRC_START_OFFSET}",
            first.offset,
            input.display()
        );
    }

    let mut parsed = decompress_common_header(&mut file, &first, file_len)
        .with_context(|| format!("cannot decompress NSIS header in {}", input.display()))?;
    if parsed.first_header_size != FIRST_HEADER_SIZE_NSIS {
        bail!(
            "NSISBI installer {} (firstheader size {}) is not supported for parallel LZMA repacking",
            input.display(),
            parsed.first_header_size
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
    let crc_len: u64 = if has_crc { 4 } else { 0 };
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

    let (mut chunks, offset_to_chunk) = scan_datablock_chunks(&mut file, parsed.datablock_offset, datablock_len, replacements)
        .with_context(|| format!("cannot scan NSIS datablock in {}", input.display()))?;

    let patches = collect_offset_patches(&parsed.header_raw, &mut chunks, &offset_to_chunk)
        .with_context(|| format!("cannot parse NSIS bytecode offsets in {}", input.display()))?;

    if let Some(parent) = output.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }

    let scratch = TempFileGuard::next_to(output, "compressed.tmp");
    let (placements, compressed_chunks) = compress_chunks_to_scratch(input, parsed.datablock_offset, &chunks, replacements, &scratch.path)?;

    // Compute exact deterministic new offsets in original chunk order `0..chunks.len()`.
    let mut new_offsets = Vec::with_capacity(chunks.len());
    let mut new_datablock_len = 0u64;
    for (&chunk, &placement) in chunks.iter().zip(&placements) {
        new_offsets.push(new_datablock_len);
        let chunk_bytes = match placement {
            ChunkPlacement::KeepInputChunk => 4 + chunk.payload_len,
            ChunkPlacement::CompressedInScratch { compressed_len, .. } => 4 + u64::from(compressed_len),
            ChunkPlacement::UncompressedExternal { file_len, .. } => 4 + u64::from(file_len),
        };
        new_datablock_len = new_datablock_len
            .checked_add(chunk_bytes)
            .context("repacked NSIS datablock size overflow")?;
    }

    for patch in &patches {
        let new_offset = check_nsis3_datablock_offset(new_offsets[patch.chunk_index])?;
        parsed.header_raw[patch.header_byte_offset..patch.header_byte_offset + 4].copy_from_slice(&new_offset.to_le_bytes());
    }

    let (header_chunk_compressed, header_chunk_payload) = match compress_lzma_chunk(&parsed.header_raw)? {
        Some(compressed) => (true, compressed),
        None => (false, parsed.header_raw),
    };
    let header_chunk_len_u32 = u32::try_from(header_chunk_payload.len()).context("repacked NSIS header chunk exceeds 32-bit limit")?;
    if header_chunk_len_u32 > CHUNK_LEN_MASK {
        bail!("repacked NSIS header chunk size {header_chunk_len_u32} exceeds 31-bit NSIS chunk limit");
    }
    let header_chunk_raw_len = if header_chunk_compressed {
        COMPRESSED_CHUNK_FLAG | header_chunk_len_u32
    } else {
        header_chunk_len_u32
    };

    let new_archive_len_u64 = FIRST_HEADER_SIZE_NSIS
        .checked_add(4)
        .and_then(|value| value.checked_add(header_chunk_payload.len() as u64))
        .and_then(|value| value.checked_add(new_datablock_len))
        .and_then(|value| value.checked_add(crc_len))
        .context("repacked NSIS archive size overflow")?;
    let new_archive_len = check_nsis3_archive_len(first.offset, new_archive_len_u64)?;

    let output_bytes = write_final_exe(
        &mut file,
        first.offset,
        first.flags,
        first.header_len,
        new_archive_len,
        header_chunk_raw_len,
        &header_chunk_payload,
        parsed.datablock_offset,
        &chunks,
        &placements,
        replacements,
        &scratch.path,
        has_crc,
        output,
    )?;

    Ok(RepackStats {
        total_chunks: chunks.len(),
        compressed_chunks,
        input_bytes: file_len,
        output_bytes,
    })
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

fn scan_datablock_chunks(
    file: &mut File,
    datablock_offset: u64,
    datablock_len: u64,
    replacements: &[PathBuf],
) -> Result<(Vec<ChunkMeta>, BTreeMap<u64, usize>)> {
    let mut chunks = Vec::new();
    let mut offset_to_chunk = BTreeMap::new();
    let mut seen_replacements = vec![false; replacements.len()];
    let mut cursor = 0u64;
    let mut len_buf = [0u8; 4];
    let mut marker_buf = [0u8; PLACEHOLDER_LEN];

    while cursor < datablock_len {
        let header_end = cursor.checked_add(4).context("NSIS datablock chunk header overflow")?;
        if header_end > datablock_len {
            bail!("truncated NSIS datablock chunk header at offset {cursor} (datablock length {datablock_len})");
        }
        file.seek(SeekFrom::Start(datablock_offset + cursor))?;
        file.read_exact(&mut len_buf)?;
        let raw_len = u32::from_le_bytes(len_buf);
        let is_compressed = (raw_len & COMPRESSED_CHUNK_FLAG) != 0;
        let payload_len = u64::from(raw_len & CHUNK_LEN_MASK);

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

fn collect_offset_patches(header: &[u8], chunks: &mut [ChunkMeta], offset_to_chunk: &BTreeMap<u64, usize>) -> Result<Vec<OffsetPatch>> {
    let (ent_off, ent_num) = read_block_header(header, 2);
    let (str_off, _) = read_block_header(header, 3);

    if ent_num == 0 {
        return Ok(Vec::new());
    }

    let entries_bytes = str_off.checked_sub(ent_off).context("NSIS entries offset exceeds strings offset")?;
    if entries_bytes != ent_num.saturating_mul(ENTRY_SIZE_NSIS) {
        bail!("unsupported NSIS entry size ({entries_bytes} bytes for {ent_num} entries); expected {ENTRY_SIZE_NSIS}-byte NSIS 3 entries");
    }

    let mut patches = Vec::new();
    for index in 0..ent_num {
        let base = ent_off + index * ENTRY_SIZE_NSIS;
        let which = read_i32(header, base);
        if !(0..=MAX_KNOWN_NSIS3_OPCODE).contains(&which) {
            bail!("unsupported NSIS bytecode opcode {which} at entry {index}");
        }

        match which {
            EW_EXTRACTFILE => {
                let old_offset = u64::from(read_u32(header, base + 12));
                let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                    bail!("EW_EXTRACTFILE entry {index} references unknown datablock offset {old_offset}");
                };
                patches.push(OffsetPatch {
                    header_byte_offset: base + 12,
                    chunk_index,
                });
            }
            EW_WRITEREG => {
                let reg_type = read_i32(header, base + 20);
                if reg_type == REG_BINARY {
                    let old_offset = u64::from(read_u32(header, base + 16));
                    let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                        bail!("EW_WRITEREG (REG_BINARY) entry {index} references unknown datablock offset {old_offset}");
                    };
                    patches.push(OffsetPatch {
                        header_byte_offset: base + 16,
                        chunk_index,
                    });
                }
            }
            EW_WRITEUNINSTALLER => {
                let old_offset = u64::from(read_u32(header, base + 8));
                let icon_size = read_i32(header, base + 12);
                let Some(&chunk_index) = offset_to_chunk.get(&old_offset) else {
                    bail!("EW_WRITEUNINSTALLER entry {index} references unknown datablock offset {old_offset}");
                };
                patches.push(OffsetPatch {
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

/// Compresses all non-verbatim chunks in a single global longest-processing-time-first `rayon` pass, spilling
/// compressed payloads immediately to `scratch_path` through a bounded channel so peak RAM stays small while all CPU
/// cores remain busy from t=0.
fn compress_chunks_to_scratch(
    input_path: &Path,
    datablock_offset: u64,
    chunks: &[ChunkMeta],
    replacements: &[PathBuf],
    scratch_path: &Path,
) -> Result<(Vec<ChunkPlacement>, usize)> {
    let mut placements = vec![ChunkPlacement::KeepInputChunk; chunks.len()];
    let mut work_indices: Vec<usize> = Vec::new();

    for (index, &chunk) in chunks.iter().enumerate() {
        if chunk.keep_verbatim {
            continue;
        }
        if let ChunkSource::ExternalFile {
            replacement_index,
            file_len,
        } = chunk.source
            && is_already_compressed_file(&replacements[replacement_index])
        {
            let file_len_u32 = u32::try_from(file_len).context("uncompressed NSIS file chunk exceeds 32-bit limit")?;
            if file_len_u32 > CHUNK_LEN_MASK {
                bail!("uncompressed NSIS file chunk size {file_len_u32} exceeds 31-bit NSIS chunk limit");
            }
            placements[index] = ChunkPlacement::UncompressedExternal {
                replacement_index,
                file_len: file_len_u32,
            };
            continue;
        }
        work_indices.push(index);
    }

    // Longest-processing-time-first scheduling keeps multi-hundred-MiB binaries running from t=0 alongside thousands
    // of smaller files, preventing single-core tail stalls without any batch barriers.
    work_indices.sort_by(|&first, &second| {
        chunk_raw_size(chunks[second])
            .cmp(&chunk_raw_size(chunks[first]))
            .then_with(|| first.cmp(&second))
    });

    let scratch_file = File::create(scratch_path).with_context(|| format!("cannot create {}", scratch_path.display()))?;
    let (sender, receiver) = mpsc::sync_channel::<WorkerMessage>(CHANNEL_BOUND);

    let writer_handle = std::thread::spawn(move || -> Result<(Vec<(usize, ChunkPlacement)>, usize)> {
        let mut writer = BufWriter::with_capacity(COPY_BUF_SIZE, scratch_file);
        let mut scratch_offset = 0u64;
        let mut updates = Vec::new();
        let mut compressed_count = 0usize;

        for msg in receiver {
            match msg {
                WorkerMessage::Compressed { chunk_index, payload } => {
                    let comp_len_u32 = u32::try_from(payload.len()).context("compressed NSIS chunk exceeds 32-bit limit")?;
                    if comp_len_u32 > CHUNK_LEN_MASK {
                        bail!("compressed NSIS chunk size {comp_len_u32} exceeds 31-bit NSIS chunk limit");
                    }
                    let header = COMPRESSED_CHUNK_FLAG | comp_len_u32;
                    writer.write_all(&header.to_le_bytes())?;
                    writer.write_all(&payload)?;
                    updates.push((
                        chunk_index,
                        ChunkPlacement::CompressedInScratch {
                            scratch_offset,
                            compressed_len: comp_len_u32,
                        },
                    ));
                    scratch_offset = scratch_offset
                        .checked_add(4 + u64::from(comp_len_u32))
                        .context("NSIS scratch file offset overflow")?;
                    compressed_count += 1;
                }
                WorkerMessage::UncompressedExternal {
                    chunk_index,
                    replacement_index,
                    file_len,
                } => {
                    updates.push((
                        chunk_index,
                        ChunkPlacement::UncompressedExternal {
                            replacement_index,
                            file_len,
                        },
                    ));
                }
                WorkerMessage::KeepInputChunk { chunk_index } => {
                    updates.push((chunk_index, ChunkPlacement::KeepInputChunk));
                }
            }
        }

        writer.flush()?;
        Ok((updates, compressed_count))
    });

    let next_work = AtomicUsize::new(0);
    let aborted = AtomicBool::new(false);
    let worker_results: Vec<Result<()>> = rayon::broadcast(|_| -> Result<()> {
        let mut reader = File::open(input_path)
            .with_context(|| format!("cannot open {}", input_path.display()))
            .inspect_err(|_| aborted.store(true, Ordering::Relaxed))?;
        let tx = sender.clone();

        loop {
            if aborted.load(Ordering::Relaxed) {
                return Ok(());
            }
            let pos = next_work.fetch_add(1, Ordering::Relaxed);
            let Some(&chunk_index) = work_indices.get(pos) else {
                return Ok(());
            };

            let chunk = chunks[chunk_index];
            let msg = (|| -> Result<WorkerMessage> {
                match chunk.source {
                    ChunkSource::InputDatablock => {
                        let payload_len = usize::try_from(chunk.payload_len).context("NSIS chunk payload overflows usize")?;
                        let mut raw = vec![0u8; payload_len];
                        reader.seek(SeekFrom::Start(datablock_offset + chunk.old_offset + 4))?;
                        reader.read_exact(&mut raw)?;
                        match compress_lzma_chunk(&raw)? {
                            Some(payload) => Ok(WorkerMessage::Compressed { chunk_index, payload }),
                            None => Ok(WorkerMessage::KeepInputChunk { chunk_index }),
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
                        if let Some(payload) = compress_lzma_chunk(&raw)? {
                            Ok(WorkerMessage::Compressed { chunk_index, payload })
                        } else {
                            let file_len_u32 = u32::try_from(file_len).context("uncompressed NSIS file chunk exceeds 32-bit limit")?;
                            if file_len_u32 > CHUNK_LEN_MASK {
                                bail!("uncompressed NSIS file chunk size {file_len_u32} exceeds 31-bit NSIS chunk limit");
                            }
                            Ok(WorkerMessage::UncompressedExternal {
                                chunk_index,
                                replacement_index,
                                file_len: file_len_u32,
                            })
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
    let (updates, compressed_count) = writer_outcome?;
    for (chunk_index, placement) in updates {
        placements[chunk_index] = placement;
    }

    Ok((placements, compressed_count))
}

fn write_final_exe(
    input_file: &mut File,
    first_header_offset: u64,
    flags: u32,
    header_len: u32,
    archive_len: u32,
    header_chunk_raw_len: u32,
    header_chunk_payload: &[u8],
    datablock_offset: u64,
    chunks: &[ChunkMeta],
    placements: &[ChunkPlacement],
    replacements: &[PathBuf],
    scratch_path: &Path,
    has_crc: bool,
    output: &Path,
) -> Result<u64> {
    let out_file = File::create(output).with_context(|| format!("cannot create {}", output.display()))?;
    let mut writer = BufWriter::with_capacity(COPY_BUF_SIZE, out_file);
    let mut copy_buf = vec![0u8; COPY_BUF_SIZE];

    // NSIS skips the first 512 bytes (DOS + PE headers) when computing the installer CRC32 so Authenticode
    // signing can patch the PE checksum and certificate table without invalidating the NSIS CRC check.
    input_file.seek(SeekFrom::Start(0))?;
    copy_exact(input_file, &mut writer, CRC_START_OFFSET, &mut copy_buf)?;

    let mut crc_writer = CrcWriter::new(&mut writer);
    copy_exact(input_file, &mut crc_writer, first_header_offset - CRC_START_OFFSET, &mut copy_buf)?;

    crc_writer.write_all(&flags.to_le_bytes())?;
    crc_writer.write_all(FIRST_HEADER_MAGIC)?;
    crc_writer.write_all(&header_len.to_le_bytes())?;
    crc_writer.write_all(&archive_len.to_le_bytes())?;

    crc_writer.write_all(&header_chunk_raw_len.to_le_bytes())?;
    crc_writer.write_all(header_chunk_payload)?;

    let mut scratch_file = File::open(scratch_path).with_context(|| format!("cannot open {}", scratch_path.display()))?;

    for (&chunk, &placement) in chunks.iter().zip(placements) {
        match placement {
            ChunkPlacement::KeepInputChunk => {
                input_file.seek(SeekFrom::Start(datablock_offset + chunk.old_offset))?;
                copy_exact(input_file, &mut crc_writer, 4 + chunk.payload_len, &mut copy_buf)?;
            }
            ChunkPlacement::CompressedInScratch {
                scratch_offset,
                compressed_len,
            } => {
                scratch_file.seek(SeekFrom::Start(scratch_offset))?;
                copy_exact(&mut scratch_file, &mut crc_writer, 4 + u64::from(compressed_len), &mut copy_buf)?;
            }
            ChunkPlacement::UncompressedExternal {
                replacement_index,
                file_len,
            } => {
                let real_path = &replacements[replacement_index];
                let mut src = File::open(real_path).with_context(|| format!("cannot open {}", real_path.display()))?;
                crc_writer.write_all(&file_len.to_le_bytes())?;
                copy_exact(&mut src, &mut crc_writer, u64::from(file_len), &mut copy_buf)?;
            }
        }
    }

    let (crc, crc_bytes_written) = crc_writer.finish();
    let mut total_written = CRC_START_OFFSET + crc_bytes_written;

    if has_crc {
        writer.write_all(&crc.to_le_bytes())?;
        total_written += 4;
    }
    writer.flush()?;
    Ok(total_written)
}

/// Compresses `raw` into the NSIS LZMA chunk wire format (`[props: u8][dict_size: u32 LE][raw LZMA1 stream + EOS]`).
///
/// Returns `Ok(None)` when the compressed chunk is not smaller than `raw` (matching `SetCompress auto`).
pub(crate) fn compress_lzma_chunk(raw: &[u8]) -> Result<Option<Vec<u8>>> {
    if raw.is_empty() {
        return Ok(None);
    }

    let mut options = LzmaOptions::with_preset(LZMA_PRESET);
    options.dict_size = adaptive_dict_size(raw.len());
    let props = options.get_props();

    let mut out = Vec::with_capacity(5 + (raw.len() / 2).min(64 * 1024));
    out.push(props);
    out.extend_from_slice(&options.dict_size.to_le_bytes());

    let mut writer = LzmaWriter::new_no_header(out, &options, true).context("cannot initialize LZMA encoder")?;
    writer.write_all(raw).context("LZMA compression failed")?;
    let compressed = writer.finish().context("cannot finish LZMA stream")?;

    if compressed.len() < raw.len() {
        Ok(Some(compressed))
    } else {
        Ok(None)
    }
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
