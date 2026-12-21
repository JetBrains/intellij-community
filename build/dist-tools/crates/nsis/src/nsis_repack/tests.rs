// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{Read as _, Seek as _, SeekFrom};
use std::path::Path;

use crc32fast::Hasher as Crc32Hasher;
use lzma_rust2::LzmaReader;
use ziparchive::{DirectoryZipOptions, write_directory_zip};

use super::{
    BytecodePatch, CLZMAMT_BLOCK_SIZE, CRC_START_OFFSET, EW_WRITEREG_NSIS3, EW_WRITEREG_NSISBI, EW_WRITEUNINSTALLER_NSIS3,
    EW_WRITEUNINSTALLER_NSISBI, FH_FLAGS_NO_CRC, InstallerFormat, REG_BINARY, check_nsis3_archive_len, check_nsis3_datablock_offset,
    check_nsisbi_archive_len, collect_bytecode_patches, compress_clzmamt_chunk, compress_lzma_chunk, compute_nsisbi_chunk_crc32,
    encode_placeholder, is_already_compressed_extension, is_already_compressed_file, repack_nsis_lzma, repack_nsis_lzma_with_replacements,
};
use crate::nsis::check_nsis_zip;
use crate::nsis_reader::tests::write_synthetic_nsis_exe;
use crate::nsis_reader::{
    CHUNK_LEN_MASK, CHUNK_LEN_MASK_U64, COMPRESSED_CHUNK_FLAG, COMPRESSED_CHUNK_FLAG_U64, ENTRY_SIZE_NSIS, ENTRY_SIZE_NSISBI,
    EW_EXTRACTFILE, EW_EXTRACTFILE_LONG, FH_FLAGS_NSISBI_EXTERNAL_BIN, FH_FLAGS_NSISBI_SINGLE_EXE, FIRST_HEADER_MAGIC,
    FIRST_HEADER_SIZE_NSIS, FIRST_HEADER_SIZE_NSISBI, NsisArchive, NsisCompression, decompress_common_header, find_first_header,
    read_block_header, read_i32, read_u32, read_u64,
};

const PINNED_MTIME: u64 = 1_700_000_000;

const fn encode_short(value: u16) -> u16 {
    0x8000 | ((value & 0x3f80) << 1) | (value & 0x007f)
}

struct StringTable {
    bytes: Vec<u8>,
}

impl StringTable {
    fn new() -> Self {
        Self { bytes: vec![0, 0] }
    }

    fn push_utf16(&mut self, units: &[u16]) -> i32 {
        let index = i32::try_from(self.bytes.len() / 2).unwrap();
        for &unit in units {
            self.bytes.extend_from_slice(&unit.to_le_bytes());
        }
        self.bytes.extend_from_slice(&0u16.to_le_bytes());
        index
    }

    fn push_text(&mut self, text: &str) -> i32 {
        let units: Vec<u16> = text.encode_utf16().collect();
        self.push_utf16(&units)
    }

    fn push_var_path(&mut self, var: u16, suffix: &str) -> i32 {
        let mut units = vec![3u16, encode_short(var)];
        units.extend(suffix.encode_utf16());
        self.push_utf16(&units)
    }
}

fn encode_entry(which: i32, parms: [i32; 6]) -> [u8; 28] {
    let mut buf = [0u8; 28];
    buf[0..4].copy_from_slice(&which.to_le_bytes());
    for (index, parm) in parms.iter().enumerate() {
        let start = 4 + index * 4;
        buf[start..start + 4].copy_from_slice(&parm.to_le_bytes());
    }
    buf
}

fn append_uncompressed_chunk(datablock: &mut Vec<u8>, payload: &[u8]) -> i32 {
    let offset = i32::try_from(datablock.len()).unwrap();
    datablock.extend_from_slice(&u32::try_from(payload.len()).unwrap().to_le_bytes());
    datablock.extend_from_slice(payload);
    offset
}

fn append_lzma_chunk(datablock: &mut Vec<u8>, payload: &[u8]) -> i32 {
    let offset = i32::try_from(datablock.len()).unwrap();
    if let Some(compressed) = compress_lzma_chunk(payload).unwrap() {
        let raw_len = COMPRESSED_CHUNK_FLAG | u32::try_from(compressed.len()).unwrap();
        datablock.extend_from_slice(&raw_len.to_le_bytes());
        datablock.extend_from_slice(&compressed);
    } else {
        datablock.extend_from_slice(&u32::try_from(payload.len()).unwrap().to_le_bytes());
        datablock.extend_from_slice(payload);
    }
    offset
}

fn assemble_nsis3_exe(entries: &[[u8; 28]], strings: &StringTable, datablock: &[u8], flags: u32, compress_header: bool) -> Vec<u8> {
    let ent_off = 68usize;
    let str_off = ent_off + entries.len() * ENTRY_SIZE_NSIS;
    let header_len = str_off + strings.bytes.len();

    let mut common_header = vec![0u8; header_len];
    common_header[4 + 2 * 8..8 + 2 * 8].copy_from_slice(&u32::try_from(ent_off).unwrap().to_le_bytes());
    common_header[8 + 2 * 8..12 + 2 * 8].copy_from_slice(&u32::try_from(entries.len()).unwrap().to_le_bytes());
    common_header[4 + 3 * 8..8 + 3 * 8].copy_from_slice(&u32::try_from(str_off).unwrap().to_le_bytes());
    for (index, entry) in entries.iter().enumerate() {
        let start = ent_off + index * ENTRY_SIZE_NSIS;
        common_header[start..start + ENTRY_SIZE_NSIS].copy_from_slice(entry);
    }
    common_header[str_off..].copy_from_slice(&strings.bytes);

    let mut header_chunk = Vec::new();
    if compress_header && let Some(compressed) = compress_lzma_chunk(&common_header).unwrap() {
        let raw_len = COMPRESSED_CHUNK_FLAG | u32::try_from(compressed.len()).unwrap();
        header_chunk.extend_from_slice(&raw_len.to_le_bytes());
        header_chunk.extend_from_slice(&compressed);
    } else {
        header_chunk.extend_from_slice(&u32::try_from(common_header.len()).unwrap().to_le_bytes());
        header_chunk.extend_from_slice(&common_header);
    }

    let has_crc = (flags & FH_FLAGS_NO_CRC) == 0;
    let crc_len = if has_crc { 4 } else { 0 };
    let archive_len = usize::try_from(FIRST_HEADER_SIZE_NSIS).unwrap() + header_chunk.len() + datablock.len() + crc_len;

    // 1024-byte stub with non-zero bytes after offset 512 to exercise CRC coverage over stub tail.
    let mut exe = vec![0u8; 1024];
    exe[0..2].copy_from_slice(b"MZ");
    for (index, byte) in exe[512..].iter_mut().enumerate() {
        *byte = u8::try_from(index & 0xff).unwrap();
    }

    exe.extend_from_slice(&flags.to_le_bytes());
    exe.extend_from_slice(FIRST_HEADER_MAGIC);
    exe.extend_from_slice(&u32::try_from(header_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&u32::try_from(archive_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&header_chunk);
    exe.extend_from_slice(datablock);

    if has_crc {
        let mut hasher = Crc32Hasher::new();
        hasher.update(&exe[usize::try_from(CRC_START_OFFSET).unwrap()..]);
        exe.extend_from_slice(&hasher.finalize().to_le_bytes());
    }
    exe
}

fn verify_nsis_crc(exe_path: &Path) {
    let bytes = fs::read(exe_path).unwrap();
    let mut file = File::open(exe_path).unwrap();
    let first = find_first_header(&mut file, bytes.len() as u64).unwrap();
    let archive_end = usize::try_from(first.offset + u64::from(first.archive_len)).unwrap();
    let stored_crc = u32::from_le_bytes(bytes[archive_end - 4..archive_end].try_into().unwrap());
    let mut hasher = Crc32Hasher::new();
    hasher.update(&bytes[usize::try_from(CRC_START_OFFSET).unwrap()..archive_end - 4]);
    assert_eq!(hasher.finalize(), stored_crc, "NSIS CRC32 mismatch in {}", exe_path.display());
}

fn read_datablock_chunk(exe_path: &Path, datablock_offset: u64, rel_offset: u64) -> (bool, Vec<u8>) {
    let mut file = File::open(exe_path).unwrap();
    file.seek(SeekFrom::Start(datablock_offset + rel_offset)).unwrap();
    let mut len_buf = [0u8; 4];
    file.read_exact(&mut len_buf).unwrap();
    let raw_len = u32::from_le_bytes(len_buf);
    let is_compressed = (raw_len & COMPRESSED_CHUNK_FLAG) != 0;
    let chunk_len = u64::from(raw_len & CHUNK_LEN_MASK);
    if !is_compressed {
        let mut data = vec![0u8; usize::try_from(chunk_len).unwrap()];
        file.read_exact(&mut data).unwrap();
        return (false, data);
    }
    let mut props_buf = [0u8; 5];
    file.read_exact(&mut props_buf).unwrap();
    let props = props_buf[0];
    let dict_size = u32::from_le_bytes([props_buf[1], props_buf[2], props_buf[3], props_buf[4]]);
    let mut reader = LzmaReader::new_with_props(file.take(chunk_len - 5), u64::MAX, props, dict_size, None).unwrap();
    let mut data = Vec::new();
    reader.read_to_end(&mut data).unwrap();
    (true, data)
}

fn pseudo_random_bytes(len: usize) -> Vec<u8> {
    let mut state = 0x1234_5678_9abc_def0u64;
    let mut out = Vec::with_capacity(len);
    for _ in 0..len {
        state = state
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        out.push((state >> 56) as u8);
    }
    out
}

#[test]
fn repacks_uncompressed_nsis_exe_preserving_all_chunks_opcodes_and_crc() {
    let temp = testkit::TempDir::new();
    let mut strings = StringTable::new();
    let mut entries: Vec<[u8; 28]> = Vec::new();
    let mut datablock = Vec::new();

    // 1. Orphan ReserveFile chunk (unreferenced by any entry, already compressed as stock makensis writes it).
    let reserve_payload = b"[Settings]\r\nNumFields=12\r\n".repeat(10);
    let _reserve_off = append_lzma_chunk(&mut datablock, &reserve_payload);

    // 2. `$PLUGINSDIR` DLL (already compressed).
    let plugin_payload = b"MZ-plugin-dll-content".repeat(80);
    let plugin_off = append_lzma_chunk(&mut datablock, &plugin_payload);
    let plugin_name = strings.push_var_path(26, "\\UAC.dll");
    entries.push(encode_entry(EW_EXTRACTFILE, [0, plugin_name, plugin_off, 0, 0, 0]));

    // 3. Product files wrapped in SetCompress off: compressible, duplicate, empty, large (>64 KiB), incompressible.
    let dir_root = strings.push_var_path(21, "");
    entries.push(encode_entry(11, [dir_root, 1, 0, 0, 0, 0]));

    let text_payload = b"IntelliJ platform distribution content line.\n".repeat(500);
    let text_off = append_uncompressed_chunk(&mut datablock, &text_payload);
    let hello_name = strings.push_text("hello.txt");
    let dup_name = strings.push_text("dup.txt");
    entries.push(encode_entry(EW_EXTRACTFILE, [0, hello_name, text_off, 0, 0, 0]));
    // Deduplicated second file referencing the exact same datablock offset.
    entries.push(encode_entry(EW_EXTRACTFILE, [0, dup_name, text_off, 0, 0, 0]));

    let empty_off = append_uncompressed_chunk(&mut datablock, b"");
    let empty_name = strings.push_text("empty.bin");
    entries.push(encode_entry(EW_EXTRACTFILE, [0, empty_name, empty_off, 0, 0, 0]));

    let large_payload: Vec<u8> = (0..180_000usize)
        .map(|i| u8::try_from((i / 7 + (i % 13)) & 0xff).unwrap())
        .collect();
    let large_off = append_uncompressed_chunk(&mut datablock, &large_payload);
    let large_name = strings.push_text("large.dat");
    entries.push(encode_entry(EW_EXTRACTFILE, [0, large_name, large_off, 0, 0, 0]));

    let random_payload = pseudo_random_bytes(4096);
    let random_off = append_uncompressed_chunk(&mut datablock, &random_payload);
    let random_name = strings.push_text("random.bin");
    entries.push(encode_entry(EW_EXTRACTFILE, [0, random_name, random_off, 0, 0, 0]));

    // 4. EW_WRITEREG: REG_SZ (not a datablock ref) + REG_BINARY (datablock ref!).
    let reg_str_val = strings.push_text("not-an-offset");
    entries.push(encode_entry(EW_WRITEREG_NSIS3, [0, 0, 0, reg_str_val, 1, 1]));

    let reg_bin_payload = b"\xde\xad\xbe\xef\xca\xfe\xba\xbe".repeat(40);
    let reg_bin_off = append_uncompressed_chunk(&mut datablock, &reg_bin_payload);
    entries.push(encode_entry(EW_WRITEREG_NSIS3, [0, 0, 0, reg_bin_off, REG_BINARY, REG_BINARY]));

    // 5. EW_WRITEUNINSTALLER with `!uninstfinalize` (`icon_size == 0`, single signed chunk).
    let signed_uninst = b"MZ-SIGNED-UNINSTALLER-AUTHENTICODE-BLOB".repeat(120);
    let uninst_off = append_lzma_chunk(&mut datablock, &signed_uninst);
    let uninst_name = strings.push_text("Uninstall.exe");
    entries.push(encode_entry(EW_WRITEUNINSTALLER_NSIS3, [uninst_name, uninst_off, 0, 0, 0, 0]));

    // 6. EW_WRITEUNINSTALLER without `!uninstfinalize` (`icon_size != 0`, followed by adjacent raw uninstaller data chunk).
    let icon_diff = b"ICON-DIFF-DATA".repeat(50);
    let icon_off = append_uncompressed_chunk(&mut datablock, &icon_diff);
    let uninst_tail = b"\x01\x00\x00\x00\xef\xbe\xad\xdeNullsoftInst-tail-payload".repeat(20);
    let _tail_off = append_uncompressed_chunk(&mut datablock, &uninst_tail);
    entries.push(encode_entry(EW_WRITEUNINSTALLER_NSIS3, [uninst_name, icon_off, 512, 0, 0, 0]));

    let input_exe = temp.path().join("input.exe");
    let output_exe = temp.path().join("output.exe");
    fs::write(&input_exe, assemble_nsis3_exe(&entries, &strings, &datablock, 0, true)).unwrap();

    let stats = repack_nsis_lzma(&input_exe, &output_exe).unwrap();
    assert_eq!(stats.total_chunks, 10);
    // Compressed newly: text, large, reg_bin, icon_diff (4 chunks; reserve/plugin/signed_uninst were already compressed;
    // empty is 0 bytes; random is incompressible; uninst_tail is kept verbatim).
    assert_eq!(stats.compressed_chunks, 4);
    assert!(
        stats.output_bytes < stats.input_bytes / 2,
        "expected strong compression: {} -> {}",
        stats.input_bytes,
        stats.output_bytes
    );

    verify_nsis_crc(&output_exe);

    // Build matching `.win.zip` and verify full equivalence through `check_nsis_zip`.
    let export_dir = temp.path().join("export");
    let zip_files: &[(&str, &[u8])] = &[
        ("hello.txt", &text_payload),
        ("dup.txt", &text_payload),
        ("empty.bin", b""),
        ("large.dat", &large_payload),
        ("random.bin", &random_payload),
    ];
    for &(rel, content) in zip_files {
        let dest = export_dir.join(rel);
        fs::create_dir_all(dest.parent().unwrap()).unwrap();
        fs::write(&dest, content).unwrap();
    }
    let zip_path = temp.path().join("app.win.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: &[export_dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &zip_path,
    })
    .unwrap();
    assert_eq!(check_nsis_zip(&output_exe, &zip_path).unwrap(), 5);

    // Verify EW_WRITEREG(REG_BINARY), EW_WRITEUNINSTALLER(icon_size=0), and EW_WRITEUNINSTALLER(icon_size!=0) + adjacent tail.
    let mut out_file = File::open(&output_exe).unwrap();
    let out_len = out_file.metadata().unwrap().len();
    let first = find_first_header(&mut out_file, out_len).unwrap();
    let parsed = decompress_common_header(&mut out_file, &first, out_len).unwrap();
    assert_eq!(parsed.compression, NsisCompression::Lzma);
    let (ent_off, ent_num) = read_block_header(&parsed.header_raw, 2);
    assert_eq!(ent_num, entries.len());

    let mut checked_reg = false;
    let mut checked_signed_uninst = false;
    let mut checked_legacy_uninst = false;
    for index in 0..ent_num {
        let base = ent_off + index * ENTRY_SIZE_NSIS;
        let which = read_i32(&parsed.header_raw, base);
        if which == EW_WRITEREG_NSIS3 && read_i32(&parsed.header_raw, base + 20) == REG_BINARY {
            let new_off = u64::from(read_u32(&parsed.header_raw, base + 16));
            let (comp, data) = read_datablock_chunk(&output_exe, parsed.datablock_offset, new_off);
            assert!(comp);
            assert_eq!(data, reg_bin_payload);
            checked_reg = true;
        } else if which == EW_WRITEUNINSTALLER_NSIS3 {
            let new_off = u64::from(read_u32(&parsed.header_raw, base + 8));
            let icon_size = read_i32(&parsed.header_raw, base + 12);
            let (comp, data) = read_datablock_chunk(&output_exe, parsed.datablock_offset, new_off);
            assert!(comp);
            if icon_size == 0 {
                assert_eq!(data, signed_uninst);
                checked_signed_uninst = true;
            } else {
                assert_eq!(data, icon_diff);
                // Read raw chunk header length to advance to the immediately following adjacent chunk.
                out_file.seek(SeekFrom::Start(parsed.datablock_offset + new_off)).unwrap();
                let mut len_buf = [0u8; 4];
                out_file.read_exact(&mut len_buf).unwrap();
                let first_chunk_len = u64::from(u32::from_le_bytes(len_buf) & CHUNK_LEN_MASK);
                let tail_off = new_off + 4 + first_chunk_len;
                let (tail_comp, tail_data) = read_datablock_chunk(&output_exe, parsed.datablock_offset, tail_off);
                assert!(!tail_comp, "adjacent uninstaller data chunk must remain verbatim");
                assert_eq!(tail_data, uninst_tail);
                checked_legacy_uninst = true;
            }
        }
    }
    assert!(checked_reg && checked_signed_uninst && checked_legacy_uninst);

    // Verify simulated Authenticode tail appended AFTER repacking still parses cleanly.
    let signed_copy = temp.path().join("signed.exe");
    let mut signed_bytes = fs::read(&output_exe).unwrap();
    signed_bytes.resize(signed_bytes.len() + 8192, 0xaa);
    fs::write(&signed_copy, signed_bytes).unwrap();
    assert_eq!(check_nsis_zip(&signed_copy, &zip_path).unwrap(), 5);
}

#[test]
fn repacks_no_crc_installer_without_crc_trailer() {
    let temp = testkit::TempDir::new();
    let mut strings = StringTable::new();
    let mut datablock = Vec::new();
    let dir_root = strings.push_var_path(21, "");
    let payload = b"No-CRC installer payload\n".repeat(100);
    let offset = append_uncompressed_chunk(&mut datablock, &payload);
    let name = strings.push_text("data.txt");
    let entries = vec![
        encode_entry(11, [dir_root, 1, 0, 0, 0, 0]),
        encode_entry(EW_EXTRACTFILE, [0, name, offset, 0, 0, 0]),
    ];

    let input_exe = temp.path().join("nocrc.exe");
    let output_exe = temp.path().join("nocrc.repacked.exe");
    fs::write(
        &input_exe,
        assemble_nsis3_exe(&entries, &strings, &datablock, FH_FLAGS_NO_CRC, false),
    )
    .unwrap();

    let stats = repack_nsis_lzma(&input_exe, &output_exe).unwrap();
    assert_eq!(stats.compressed_chunks, 1);

    let archive = NsisArchive::open(&output_exe).unwrap();
    assert_eq!(archive.files().len(), 1);
    let mut handle = File::open(&output_exe).unwrap();
    let mut reader = archive
        .open_entry_reader(&mut handle, &archive.files()[0], payload.len() as u64)
        .unwrap();
    let mut actual = Vec::new();
    reader.read_to_end(&mut actual).unwrap();
    assert_eq!(actual, payload);
}

#[test]
fn repacks_real_makensis_lzma_fixture_and_preserves_valid_crc() {
    let temp = testkit::TempDir::new();
    let fixture = testkit::testdata_dir().join("sample_nsis_lzma.exe");
    let repacked = temp.path().join("sample_repacked.exe");

    let stats = repack_nsis_lzma(&fixture, &repacked).unwrap();
    assert_eq!(stats.compressed_chunks, 0, "fixture chunks are already compressed or empty");
    verify_nsis_crc(&repacked);

    let original = NsisArchive::open(&fixture).unwrap();
    let after = NsisArchive::open(&repacked).unwrap();
    assert_eq!(original.files().len(), after.files().len());

    let mut orig_file = File::open(&fixture).unwrap();
    let mut after_file = File::open(&repacked).unwrap();
    for (orig_entry, after_entry) in original.files().iter().zip(after.files()) {
        assert_eq!(orig_entry.path, after_entry.path);
        let mut orig_bytes = Vec::new();
        original
            .open_entry_reader(&mut orig_file, orig_entry, 4096)
            .unwrap()
            .read_to_end(&mut orig_bytes)
            .unwrap();
        let mut after_bytes = Vec::new();
        after
            .open_entry_reader(&mut after_file, after_entry, 4096)
            .unwrap()
            .read_to_end(&mut after_bytes)
            .unwrap();
        assert_eq!(orig_bytes, after_bytes, "mismatch for {}", orig_entry.path);
    }
}

#[test]
fn rejects_nsisbi_zlib_trailing_data_unknown_opcode_and_invalid_offset() {
    let temp = testkit::TempDir::new();
    let output = temp.path().join("out.exe");

    // 1. NSISBI external .bin archive (`flags & 0x20`) rejected.
    let ext_bin_exe = temp.path().join("nsisbi_ext.exe");
    fs::write(
        &ext_bin_exe,
        assemble_nsisbi_exe(&[], &StringTable::new(), &[], FH_FLAGS_NSISBI_EXTERNAL_BIN, false),
    )
    .unwrap();
    let err = repack_nsis_lzma(&ext_bin_exe, &output).unwrap_err();
    assert!(
        format!("{err:#}").contains("external .bin"),
        "unexpected error for external .bin NSISBI: {err:#}"
    );

    // 2. Zlib rejected.
    let zlib_exe = temp.path().join("zlib.exe");
    write_synthetic_nsis_exe(&zlib_exe, &[("a.txt", b"hello")], NsisCompression::Zlib, false, 0);
    let err = repack_nsis_lzma(&zlib_exe, &output).unwrap_err();
    assert!(err.to_string().contains("zlib"), "unexpected error: {err:#}");

    // 3. Trailing Authenticode signature rejected.
    let signed_exe = temp.path().join("signed.exe");
    write_synthetic_nsis_exe(&signed_exe, &[("a.txt", b"hello")], NsisCompression::Uncompressed, false, 1024);
    let err = repack_nsis_lzma(&signed_exe, &output).unwrap_err();
    assert!(err.to_string().contains("trailing"), "unexpected error: {err:#}");

    // 4. Unknown opcode rejected.
    let strings = StringTable::new();
    let bad_op_exe = temp.path().join("bad-op.exe");
    fs::write(
        &bad_op_exe,
        assemble_nsis3_exe(&[encode_entry(999, [0; 6])], &strings, &[], 0, false),
    )
    .unwrap();
    let err = repack_nsis_lzma(&bad_op_exe, &output).unwrap_err();
    assert!(
        format!("{err:#}").contains("unsupported NSIS bytecode opcode 999"),
        "unexpected error: {err:#}"
    );

    // 5. Invalid datablock offset rejected.
    let mut strings_bad_off = StringTable::new();
    let fname = strings_bad_off.push_text("broken.txt");
    let bad_off_exe = temp.path().join("bad-off.exe");
    fs::write(
        &bad_off_exe,
        assemble_nsis3_exe(
            &[encode_entry(EW_EXTRACTFILE, [0, fname, 12345, 0, 0, 0])],
            &strings_bad_off,
            &[],
            0,
            false,
        ),
    )
    .unwrap();
    let err = repack_nsis_lzma(&bad_off_exe, &output).unwrap_err();
    assert!(
        format!("{err:#}").contains("unknown datablock offset 12345"),
        "unexpected error: {err:#}"
    );
}

#[test]
fn repacks_placeholders_with_compressible_and_incompressible_external_files() {
    let temp = testkit::TempDir::new();
    let compressible = b"Repeated IDE plugin bytecode.\n".repeat(400);
    let incompressible = pseudo_random_bytes(4096);

    let comp_path = temp.path().join("comp.jar");
    let rand_path = temp.path().join("rand.bin");
    fs::write(&comp_path, &compressible).unwrap();
    fs::write(&rand_path, &incompressible).unwrap();

    let ph0 = encode_placeholder(0);
    let ph1 = encode_placeholder(1);
    let input_exe = temp.path().join("placeholders.exe");
    write_synthetic_nsis_exe(
        &input_exe,
        &[("lib/comp.jar", &ph0), ("lib/rand.bin", &ph1), ("empty.txt", b"")],
        NsisCompression::Uncompressed,
        false,
        0,
    );

    let output_exe = temp.path().join("repacked.exe");
    let stats = repack_nsis_lzma_with_replacements(&input_exe, &output_exe, &[comp_path.clone(), rand_path.clone()]).unwrap();
    assert!(stats.compressed_chunks >= 1);
    verify_nsis_crc(&output_exe);

    let archive = NsisArchive::open(&output_exe).unwrap();
    let mut handle = File::open(&output_exe).unwrap();
    for (rel, expected) in [
        ("empty.txt", [].as_slice()),
        ("lib/comp.jar", compressible.as_slice()),
        ("lib/rand.bin", incompressible.as_slice()),
    ] {
        let entry = archive.files().iter().find(|item| item.path == rel).unwrap();
        let mut actual = Vec::new();
        archive
            .open_entry_reader(&mut handle, entry, expected.len() as u64)
            .unwrap()
            .read_to_end(&mut actual)
            .unwrap();
        assert_eq!(actual, expected, "mismatch for {rel}");
    }

    let extra_path = temp.path().join("extra.bin");
    fs::write(&extra_path, b"unused").unwrap();
    let err = repack_nsis_lzma_with_replacements(&input_exe, &output_exe, &[comp_path, rand_path, extra_path]).unwrap_err();
    assert!(format!("{err:#}").contains("NSIS placeholder 2"), "unexpected error: {err:#}");
}

#[test]
fn checks_nsis3_signed_2gib_bounds_for_offsets_and_total_exe_size() {
    let max_i32 = u64::try_from(i32::MAX).unwrap();

    assert_eq!(check_nsis3_datablock_offset(0).unwrap(), 0);
    assert_eq!(check_nsis3_datablock_offset(max_i32).unwrap(), u32::try_from(i32::MAX).unwrap());
    let err = check_nsis3_datablock_offset(max_i32 + 1).unwrap_err();
    let msg = format!("{err:#}");
    assert!(msg.contains("2 GiB") && msg.contains("NSISBI"), "unexpected error: {msg}");

    assert_eq!(
        check_nsis3_archive_len(512, max_i32 - 512).unwrap(),
        u32::try_from(max_i32 - 512).unwrap()
    );
    // Archive length itself fits in i32, but PE stub + archive exceeds signed 32-bit 2 GiB limit.
    let err = check_nsis3_archive_len(512, max_i32 - 511).unwrap_err();
    let msg = format!("{err:#}");
    assert!(msg.contains("2 GiB") && msg.contains("NSISBI"), "unexpected error: {msg}");

    let err = check_nsis3_archive_len(u64::MAX, 1).unwrap_err();
    assert!(format!("{err:#}").contains("overflow"), "unexpected error: {err:#}");
}

#[test]
fn stores_already_compressed_extension_replacements_without_lzma_flag() {
    assert!(is_already_compressed_extension(Path::new("logo.png")));
    assert!(is_already_compressed_extension(Path::new("ARCHIVE.GZ")));
    assert!(!is_already_compressed_extension(Path::new("lib.jar")));
    assert!(!is_already_compressed_extension(Path::new("README")));

    let temp = testkit::TempDir::new();
    // Use highly compressible bytes so LZMA would certainly compress them if not skipped by extension.
    let png_bytes = b"PNG-REPEATED-PAYLOAD-".repeat(256);
    let gz_bytes = b"GZ-REPEATED-PAYLOAD-".repeat(256);
    let png_path = temp.path().join("splash.png");
    let gz_path = temp.path().join("bundle.tar.gz");
    fs::write(&png_path, &png_bytes).unwrap();
    fs::write(&gz_path, &gz_bytes).unwrap();

    let ph0 = encode_placeholder(0);
    let ph1 = encode_placeholder(1);
    let input_exe = temp.path().join("input.exe");
    write_synthetic_nsis_exe(
        &input_exe,
        &[("images/splash.png", &ph0), ("data/bundle.tar.gz", &ph1)],
        NsisCompression::Uncompressed,
        false,
        0,
    );

    let output_exe = temp.path().join("repacked.exe");
    let stats = repack_nsis_lzma_with_replacements(&input_exe, &output_exe, &[png_path, gz_path]).unwrap();
    assert_eq!(stats.compressed_chunks, 0);
    verify_nsis_crc(&output_exe);

    let archive = NsisArchive::open(&output_exe).unwrap();
    let mut file = File::open(&output_exe).unwrap();
    let file_len = file.metadata().unwrap().len();
    let first = find_first_header(&mut file, file_len).unwrap();
    let parsed = decompress_common_header(&mut file, &first, file_len).unwrap();

    for (rel, expected) in [
        ("images/splash.png", png_bytes.as_slice()),
        ("data/bundle.tar.gz", gz_bytes.as_slice()),
    ] {
        let entry = archive.files().iter().find(|item| item.path == rel).unwrap();
        file.seek(SeekFrom::Start(parsed.datablock_offset + entry.datablock_offset))
            .unwrap();
        let mut raw_len_bytes = [0u8; 4];
        file.read_exact(&mut raw_len_bytes).unwrap();
        let raw_len = u32::from_le_bytes(raw_len_bytes);
        assert_eq!(
            raw_len & COMPRESSED_CHUNK_FLAG,
            0,
            "{rel} should be stored without COMPRESSED_CHUNK_FLAG"
        );
        assert_eq!(raw_len & CHUNK_LEN_MASK, u32::try_from(expected.len()).unwrap());

        let mut actual = Vec::new();
        archive
            .open_entry_reader(&mut file, entry, expected.len() as u64)
            .unwrap()
            .read_to_end(&mut actual)
            .unwrap();
        assert_eq!(actual, expected, "mismatch for {rel}");
    }
}

#[test]
fn rejects_duplicate_and_out_of_bounds_placeholder_indices() {
    let temp = testkit::TempDir::new();
    let output_exe = temp.path().join("repacked.exe");
    let file_path = temp.path().join("data.bin");
    fs::write(&file_path, b"payload").unwrap();

    // 1. Duplicate placeholder index 0.
    let ph0 = encode_placeholder(0);
    let dup_exe = temp.path().join("dup.exe");
    write_synthetic_nsis_exe(
        &dup_exe,
        &[("a.bin", &ph0), ("b.bin", &ph0)],
        NsisCompression::Uncompressed,
        false,
        0,
    );
    let err = repack_nsis_lzma_with_replacements(&dup_exe, &output_exe, std::slice::from_ref(&file_path)).unwrap_err();
    assert!(format!("{err:#}").contains("appeared more than once"), "unexpected error: {err:#}");

    // 2. Out-of-bounds placeholder index 5 when only 1 replacement exists.
    let ph5 = encode_placeholder(5);
    let oob_exe = temp.path().join("oob.exe");
    write_synthetic_nsis_exe(&oob_exe, &[("a.bin", &ph5)], NsisCompression::Uncompressed, false, 0);
    let err = repack_nsis_lzma_with_replacements(&oob_exe, &output_exe, std::slice::from_ref(&file_path)).unwrap_err();
    assert!(format!("{err:#}").contains("out of bounds"), "unexpected error: {err:#}");
}

#[test]
fn skips_deflated_zip_but_compresses_stored_zip_and_jar() {
    use ziparchive::{DirectoryZipOptions, write_directory_zip};

    let temp = testkit::TempDir::new();
    let src_dir = temp.path().join("src");
    fs::create_dir_all(&src_dir).unwrap();
    let payload = "repeated-text-content-for-zip-test\n".repeat(300);
    fs::write(src_dir.join("data.txt"), &payload).unwrap();

    let deflated_zip = temp.path().join("deflated.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: std::slice::from_ref(&src_dir),
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &deflated_zip,
    })
    .unwrap();

    let stored_zip = temp.path().join("stored.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: std::slice::from_ref(&src_dir),
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 0,
        out: &stored_zip,
    })
    .unwrap();

    let stored_jar = temp.path().join("app.jar");
    write_directory_zip(&DirectoryZipOptions {
        dirs: std::slice::from_ref(&src_dir),
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 0,
        out: &stored_jar,
    })
    .unwrap();

    assert!(is_already_compressed_file(&deflated_zip));
    assert!(!is_already_compressed_file(&stored_zip));
    assert!(!is_already_compressed_file(&stored_jar));

    let ph0 = encode_placeholder(0);
    let ph1 = encode_placeholder(1);
    let ph2 = encode_placeholder(2);
    let input_exe = temp.path().join("input.exe");
    write_synthetic_nsis_exe(
        &input_exe,
        &[("lib/deflated.zip", &ph0), ("lib/stored.zip", &ph1), ("lib/app.jar", &ph2)],
        NsisCompression::Uncompressed,
        false,
        0,
    );

    let output_exe = temp.path().join("repacked.exe");
    let stats = repack_nsis_lzma_with_replacements(&input_exe, &output_exe, &[deflated_zip, stored_zip, stored_jar]).unwrap();
    // stored.zip and app.jar are compressed; deflated.zip is stored verbatim.
    assert_eq!(stats.compressed_chunks, 2);
    verify_nsis_crc(&output_exe);
}

fn encode_nsisbi_entry(which: i32, parms: [i32; 8]) -> [u8; ENTRY_SIZE_NSISBI] {
    let mut buf = [0u8; ENTRY_SIZE_NSISBI];
    buf[0..4].copy_from_slice(&which.to_le_bytes());
    for (index, parm) in parms.iter().enumerate() {
        let start = 4 + index * 4;
        buf[start..start + 4].copy_from_slice(&parm.to_le_bytes());
    }
    buf
}

fn append_nsisbi_uncompressed_chunk(datablock: &mut Vec<u8>, payload: &[u8]) -> (u64, u32) {
    let offset = datablock.len() as u64;
    let raw_len = payload.len() as u64;
    datablock.extend_from_slice(&raw_len.to_le_bytes());
    datablock.extend_from_slice(payload);
    let crc = compute_nsisbi_chunk_crc32(payload, raw_len);
    (offset, crc)
}

fn append_nsisbi_clzmamt_chunk(datablock: &mut Vec<u8>, payload: &[u8]) -> (u64, u32) {
    let offset = datablock.len() as u64;
    if let Some(compressed) = compress_clzmamt_chunk(payload).unwrap() {
        let raw_len = COMPRESSED_CHUNK_FLAG_U64 | (compressed.len() as u64);
        datablock.extend_from_slice(&raw_len.to_le_bytes());
        datablock.extend_from_slice(&compressed);
        let crc = compute_nsisbi_chunk_crc32(&compressed, raw_len);
        (offset, crc)
    } else {
        append_nsisbi_uncompressed_chunk(datablock, payload)
    }
}

fn assemble_nsisbi_exe(
    entries: &[[u8; ENTRY_SIZE_NSISBI]],
    strings: &StringTable,
    datablock: &[u8],
    flags: u32,
    compress_header: bool,
) -> Vec<u8> {
    let ent_off = 68usize;
    let str_off = ent_off + entries.len() * ENTRY_SIZE_NSISBI;
    let header_len = str_off + strings.bytes.len();

    let mut common_header = vec![0u8; header_len];
    common_header[4 + 2 * 8..8 + 2 * 8].copy_from_slice(&u32::try_from(ent_off).unwrap().to_le_bytes());
    common_header[8 + 2 * 8..12 + 2 * 8].copy_from_slice(&u32::try_from(entries.len()).unwrap().to_le_bytes());
    common_header[4 + 3 * 8..8 + 3 * 8].copy_from_slice(&u32::try_from(str_off).unwrap().to_le_bytes());
    for (index, entry) in entries.iter().enumerate() {
        let start = ent_off + index * ENTRY_SIZE_NSISBI;
        common_header[start..start + ENTRY_SIZE_NSISBI].copy_from_slice(entry);
    }
    common_header[str_off..].copy_from_slice(&strings.bytes);

    let (header_raw_len, header_payload) = if compress_header && let Some(compressed) = compress_clzmamt_chunk(&common_header).unwrap() {
        (COMPRESSED_CHUNK_FLAG_U64 | (compressed.len() as u64), compressed)
    } else {
        (common_header.len() as u64, common_header)
    };

    let has_crc = (flags & FH_FLAGS_NO_CRC) == 0;
    let crc_len = if has_crc { 8usize } else { 0usize };
    let archive_len = usize::try_from(FIRST_HEADER_SIZE_NSISBI).unwrap() + 8 + header_payload.len() + datablock.len() + crc_len;

    let mut exe = vec![0u8; 1024];
    exe[0..2].copy_from_slice(b"MZ");
    exe[600..608].copy_from_slice(b"NSISBIPE");

    exe.extend_from_slice(&flags.to_le_bytes());
    exe.extend_from_slice(FIRST_HEADER_MAGIC);
    exe.extend_from_slice(&u32::try_from(header_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&u32::try_from(archive_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&0u64.to_le_bytes());

    let t1 = compute_nsisbi_chunk_crc32(&header_payload, header_raw_len);
    let mut t2_hasher = Crc32Hasher::new();
    t2_hasher.update(&exe[usize::try_from(CRC_START_OFFSET).unwrap()..]);
    t2_hasher.update(&t1.to_le_bytes());
    let t2 = t2_hasher.finalize();

    exe.extend_from_slice(&header_raw_len.to_le_bytes());
    exe.extend_from_slice(&header_payload);
    exe.extend_from_slice(datablock);

    if has_crc {
        exe.extend_from_slice(&t1.to_le_bytes());
        exe.extend_from_slice(&t2.to_le_bytes());
    }
    exe
}

/// Verifies NSISBI 8-byte trailer (`t1`/`t2`) and every per-chunk CRC32 recorded in 36-byte bytecode entries.
fn verify_nsisbi_trailer_and_chunk_crcs(exe_path: &Path) {
    let bytes = fs::read(exe_path).unwrap();
    let mut file = File::open(exe_path).unwrap();
    let file_len = bytes.len() as u64;
    let first = find_first_header(&mut file, file_len).unwrap();
    assert_ne!(first.flags & FH_FLAGS_NSISBI_SINGLE_EXE, 0);
    let parsed = decompress_common_header(&mut file, &first, file_len).unwrap();
    assert_eq!(parsed.first_header_size, FIRST_HEADER_SIZE_NSISBI);
    assert_eq!(parsed.chunk_header_size, 8);
    assert_eq!(parsed.archive_end, file_len);

    let first_off = usize::try_from(first.offset).unwrap();
    let hdr_chunk_off = first_off + usize::try_from(FIRST_HEADER_SIZE_NSISBI).unwrap();
    let hdr_raw_len = u64::from_le_bytes(bytes[hdr_chunk_off..hdr_chunk_off + 8].try_into().unwrap());
    let hdr_plen = usize::try_from(hdr_raw_len & CHUNK_LEN_MASK_U64).unwrap();
    let hdr_payload = &bytes[hdr_chunk_off + 8..hdr_chunk_off + 8 + hdr_plen];

    let has_crc = (first.flags & FH_FLAGS_NO_CRC) == 0;
    if has_crc {
        let expected_t1 = compute_nsisbi_chunk_crc32(hdr_payload, hdr_raw_len);
        let mut t2_hasher = Crc32Hasher::new();
        t2_hasher.update(&bytes[usize::try_from(CRC_START_OFFSET).unwrap()..hdr_chunk_off]);
        t2_hasher.update(&expected_t1.to_le_bytes());
        let expected_t2 = t2_hasher.finalize();

        let stored_t1 = u32::from_le_bytes(bytes[bytes.len() - 8..bytes.len() - 4].try_into().unwrap());
        let stored_t2 = u32::from_le_bytes(bytes[bytes.len() - 4..].try_into().unwrap());
        assert_eq!(stored_t1, expected_t1, "NSISBI trailer t1 mismatch");
        assert_eq!(stored_t2, expected_t2, "NSISBI trailer t2 mismatch");
    }

    let db_off = usize::try_from(parsed.datablock_offset).unwrap();
    let db_end = bytes.len() - if has_crc { 8 } else { 0 };

    let chunk_crc_at = |offset: u64| -> (u64, u32, u64) {
        let pos = db_off + usize::try_from(offset).unwrap();
        let raw_len = u64::from_le_bytes(bytes[pos..pos + 8].try_into().unwrap());
        let plen = usize::try_from(raw_len & CHUNK_LEN_MASK_U64).unwrap();
        let payload = &bytes[pos + 8..pos + 8 + plen];
        assert!(pos + 8 + plen <= db_end, "chunk at offset {offset} overflows datablock");
        let crc = compute_nsisbi_chunk_crc32(payload, raw_len);
        let next_off = offset + 8 + plen as u64;
        (raw_len, crc, next_off)
    };

    let (ent_off, ent_num) = read_block_header(&parsed.header_raw, 2);
    for index in 0..ent_num {
        let base = ent_off + index * ENTRY_SIZE_NSISBI;
        let which = read_i32(&parsed.header_raw, base);
        match which {
            EW_EXTRACTFILE | EW_EXTRACTFILE_LONG => {
                let off = read_u64(&parsed.header_raw, base + 12);
                let stored_crc = read_u32(&parsed.header_raw, base + 32);
                let (_, expected_crc, _) = chunk_crc_at(off);
                assert_eq!(stored_crc, expected_crc, "EW_EXTRACTFILE entry {index} CRC32 mismatch");
            }
            EW_WRITEREG_NSISBI if read_i32(&parsed.header_raw, base + 24) == REG_BINARY => {
                let off = read_u64(&parsed.header_raw, base + 16);
                let stored_crc = read_u32(&parsed.header_raw, base + 32);
                let (_, expected_crc, _) = chunk_crc_at(off);
                assert_eq!(stored_crc, expected_crc, "EW_WRITEREG entry {index} CRC32 mismatch");
            }
            EW_WRITEUNINSTALLER_NSISBI => {
                let off = read_u64(&parsed.header_raw, base + 8);
                let icon_size = read_i32(&parsed.header_raw, base + 16);
                let (_, chunk_crc, next_off) = chunk_crc_at(off);
                if icon_size == 0 {
                    let stored_crc = read_u32(&parsed.header_raw, base + 28);
                    assert_eq!(
                        stored_crc, chunk_crc,
                        "EW_WRITEUNINSTALLER (icon_size=0) entry {index} CRC32 mismatch"
                    );
                } else {
                    let stored_icon_crc = read_u32(&parsed.header_raw, base + 24);
                    let stored_tail_crc = read_u32(&parsed.header_raw, base + 28);
                    let (_, tail_crc, _) = chunk_crc_at(next_off);
                    assert_eq!(stored_icon_crc, chunk_crc, "EW_WRITEUNINSTALLER icon CRC32 mismatch");
                    assert_eq!(stored_tail_crc, tail_crc, "EW_WRITEUNINSTALLER tail CRC32 mismatch");
                }
            }
            _ => {}
        }
    }
}

#[test]
fn repacks_real_nsisbi_fixture_and_verifies_all_crcs_and_check_nsis_zip() {
    let fixture = testkit::testdata_dir().join("sample_nsisbi_lzma.exe");
    let temp = testkit::TempDir::new();
    let output = temp.path().join("repacked_nsisbi.exe");

    let stats = repack_nsis_lzma(&fixture, &output).unwrap();
    // Fixture has `raw.bin` (SetCompress off) and `WriteRegBin` (16 bytes uncompressed); `raw.bin` compresses with CLZMAMT.
    assert!(stats.compressed_chunks >= 1, "expected at least raw.bin to compress");
    verify_nsisbi_trailer_and_chunk_crcs(&output);

    let expected_hello = b"Hello NSISBI world!\n".repeat(20);
    let expected_raw = b"Uncompressed NSISBI payload 0123456789\n".repeat(8);
    let expected_nested: Vec<u8> = (0u8..=255).cycle().take(1024).collect();

    let dist_dir = temp.path().join("dist");
    fs::create_dir_all(dist_dir.join("sub/$dir")).unwrap();
    fs::write(dist_dir.join("empty.bin"), b"").unwrap();
    fs::write(dist_dir.join("hello.txt"), &expected_hello).unwrap();
    fs::write(dist_dir.join("raw.bin"), &expected_raw).unwrap();
    fs::write(dist_dir.join("sub/$dir/nested.dat"), &expected_nested).unwrap();

    let zip_path = temp.path().join("dist.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: &[dist_dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &zip_path,
    })
    .unwrap();
    assert_eq!(check_nsis_zip(&output, &zip_path).unwrap(), 4);

    // Verify `raw.bin` is now compressed with CLZMAMT.
    let archive = NsisArchive::open(&output).unwrap();
    let raw_entry = archive.files().iter().find(|e| e.path == "raw.bin").unwrap();
    let mut out_file = File::open(&output).unwrap();
    let out_len = out_file.metadata().unwrap().len();
    let first = find_first_header(&mut out_file, out_len).unwrap();
    let parsed = decompress_common_header(&mut out_file, &first, out_len).unwrap();
    out_file
        .seek(SeekFrom::Start(parsed.datablock_offset + raw_entry.datablock_offset))
        .unwrap();
    let mut raw_len_bytes = [0u8; 8];
    out_file.read_exact(&mut raw_len_bytes).unwrap();
    assert_ne!(
        u64::from_le_bytes(raw_len_bytes) & COMPRESSED_CHUNK_FLAG_U64,
        0,
        "raw.bin should be compressed with CLZMAMT"
    );
}

#[test]
fn repacks_nsisbi_with_multi_block_over_4mib_and_all_opcodes_and_crcs() {
    let temp = testkit::TempDir::new();

    // 4 MiB + 512 KiB compressible file (exercises multi-block parallel CLZMAMT sliding window).
    let large_comp_bytes: Vec<u8> = (0usize..CLZMAMT_BLOCK_SIZE + 512 * 1024)
        .map(|i| u8::try_from((i / 17 + (i % 31)) & 0xff).unwrap())
        .collect();
    // 4 MiB + 64 KiB pseudo-random incompressible file (exercises multi-block fallback to stored + parallel CRC32).
    let large_rand_bytes = pseudo_random_bytes(CLZMAMT_BLOCK_SIZE + 64 * 1024);
    // Pre-compressed `.png` file (skipped by extension check, stored uncompressed + parallel CRC32).
    let png_bytes = b"\x89PNG\r\n\x1a\n".repeat(200);

    let large_comp_path = temp.path().join("libcef.dll");
    let large_rand_path = temp.path().join("random.bin");
    let png_path = temp.path().join("splash.png");
    fs::write(&large_comp_path, &large_comp_bytes).unwrap();
    fs::write(&large_rand_path, &large_rand_bytes).unwrap();
    fs::write(&png_path, &png_bytes).unwrap();

    let mut strings = StringTable::new();
    let mut datablock = Vec::new();
    let mut entries = Vec::new();

    let instdir = strings.push_var_path(21, "");
    entries.push(encode_nsisbi_entry(11, [instdir, 1, 0, 0, 0, 0, 0, 0]));

    let encode_u64_pair = |value: u64| -> (i32, i32) {
        let bytes = value.to_le_bytes();
        (
            i32::from_le_bytes(bytes[0..4].try_into().unwrap()),
            i32::from_le_bytes(bytes[4..8].try_into().unwrap()),
        )
    };

    // 1. Placeholder 0 -> large compressible file (> 4 MiB) via EW_EXTRACTFILE (20).
    let ph0 = encode_placeholder(0);
    let (ph0_off, ph0_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &ph0);
    let (ph0_lo, ph0_hi) = encode_u64_pair(ph0_off);
    let large_comp_name = strings.push_text("libcef.dll");
    entries.push(encode_nsisbi_entry(
        EW_EXTRACTFILE,
        [
            0,
            large_comp_name,
            ph0_lo,
            ph0_hi,
            0,
            0,
            0,
            i32::from_ne_bytes(ph0_crc.to_ne_bytes()),
        ],
    ));

    // 2. Placeholder 1 -> large incompressible file (> 4 MiB) via EW_EXTRACTFILE_LONG (21).
    let ph1 = encode_placeholder(1);
    let (ph1_off, ph1_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &ph1);
    let (ph1_lo, ph1_hi) = encode_u64_pair(ph1_off);
    let large_rand_name = strings.push_text("random.bin");
    entries.push(encode_nsisbi_entry(
        EW_EXTRACTFILE_LONG,
        [
            0,
            large_rand_name,
            ph1_lo,
            ph1_hi,
            0,
            0,
            0,
            i32::from_ne_bytes(ph1_crc.to_ne_bytes()),
        ],
    ));

    // 3. Placeholder 2 -> pre-compressed `.png` via EW_EXTRACTFILE (20).
    let ph2 = encode_placeholder(2);
    let (ph2_off, ph2_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &ph2);
    let (ph2_lo, ph2_hi) = encode_u64_pair(ph2_off);
    let png_name = strings.push_text("splash.png");
    entries.push(encode_nsisbi_entry(
        EW_EXTRACTFILE,
        [0, png_name, ph2_lo, ph2_hi, 0, 0, 0, i32::from_ne_bytes(ph2_crc.to_ne_bytes())],
    ));

    // 4. Empty file (0 bytes).
    let (empty_off, empty_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, b"");
    let (empty_lo, empty_hi) = encode_u64_pair(empty_off);
    let empty_name = strings.push_text("empty.txt");
    entries.push(encode_nsisbi_entry(
        EW_EXTRACTFILE,
        [
            0,
            empty_name,
            empty_lo,
            empty_hi,
            0,
            0,
            0,
            i32::from_ne_bytes(empty_crc.to_ne_bytes()),
        ],
    ));

    // 5. Small uncompressed input datablock chunk.
    let small_text = b"Small NSISBI text payload.\n".repeat(40);
    let (small_off, small_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &small_text);
    let (small_lo, small_hi) = encode_u64_pair(small_off);
    let small_name = strings.push_text("small.txt");
    entries.push(encode_nsisbi_entry(
        EW_EXTRACTFILE,
        [
            0,
            small_name,
            small_lo,
            small_hi,
            0,
            0,
            0,
            i32::from_ne_bytes(small_crc.to_ne_bytes()),
        ],
    ));

    // 6. EW_WRITEREG_NSISBI (53): REG_SZ (ignored), REG_BINARY (WriteRegBin), and REG_NONE (parm5=REG_BINARY, parm6=0).
    let reg_sz_str = strings.push_text("JetBrains");
    entries.push(encode_nsisbi_entry(EW_WRITEREG_NSISBI, [0, 0, 0, reg_sz_str, 0, 1, 1, 0]));

    let reg_bin_payload = b"\xaa\xbb\xcc\xdd\x11\x22\x33\x44".repeat(40);
    let (reg_bin_off, reg_bin_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &reg_bin_payload);
    let (reg_bin_lo, reg_bin_hi) = encode_u64_pair(reg_bin_off);
    entries.push(encode_nsisbi_entry(
        EW_WRITEREG_NSISBI,
        [
            0,
            0,
            0,
            reg_bin_lo,
            reg_bin_hi,
            REG_BINARY,
            REG_BINARY,
            i32::from_ne_bytes(reg_bin_crc.to_ne_bytes()),
        ],
    ));

    let reg_none_payload = b"WriteRegNone-binary-data-repeated".repeat(20);
    let (reg_none_off, reg_none_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &reg_none_payload);
    let (reg_none_lo, reg_none_hi) = encode_u64_pair(reg_none_off);
    entries.push(encode_nsisbi_entry(
        EW_WRITEREG_NSISBI,
        [
            0,
            0,
            0,
            reg_none_lo,
            reg_none_hi,
            REG_BINARY,
            0,
            i32::from_ne_bytes(reg_none_crc.to_ne_bytes()),
        ],
    ));

    // 7. EW_WRITEUNINSTALLER_NSISBI (64) with `!uninstfinalize` (`icon_size == 0`, kept verbatim).
    let signed_uninst = b"MZ-SIGNED-NSISBI-UNINSTALLER".repeat(100);
    let (uninst_off, uninst_crc) = append_nsisbi_clzmamt_chunk(&mut datablock, &signed_uninst);
    let (uninst_lo, uninst_hi) = encode_u64_pair(uninst_off);
    let uninst_name = strings.push_text("Uninstall.exe");
    entries.push(encode_nsisbi_entry(
        EW_WRITEUNINSTALLER_NSISBI,
        [
            uninst_name,
            uninst_lo,
            uninst_hi,
            0,
            0,
            0,
            i32::from_ne_bytes(uninst_crc.to_ne_bytes()),
            0,
        ],
    ));

    // 8. EW_WRITEUNINSTALLER_NSISBI (64) without `!uninstfinalize` (`icon_size != 0`, icon + adjacent tail kept verbatim).
    let icon_data = b"NSISBI-ICON-CHUNK".repeat(30);
    let tail_data = b"NSISBI-UNINST-TAIL-CHUNK".repeat(30);
    let (icon_off, icon_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &icon_data);
    let (_tail_off, tail_crc) = append_nsisbi_uncompressed_chunk(&mut datablock, &tail_data);
    let (icon_lo, icon_hi) = encode_u64_pair(icon_off);
    entries.push(encode_nsisbi_entry(
        EW_WRITEUNINSTALLER_NSISBI,
        [
            uninst_name,
            icon_lo,
            icon_hi,
            512,
            0,
            i32::from_ne_bytes(icon_crc.to_ne_bytes()),
            i32::from_ne_bytes(tail_crc.to_ne_bytes()),
            0,
        ],
    ));

    let input_exe = temp.path().join("nsisbi_input.exe");
    let output_exe = temp.path().join("nsisbi_output.exe");
    fs::write(
        &input_exe,
        assemble_nsisbi_exe(&entries, &strings, &datablock, FH_FLAGS_NSISBI_SINGLE_EXE, true),
    )
    .unwrap();

    let stats = repack_nsis_lzma_with_replacements(&input_exe, &output_exe, &[large_comp_path, large_rand_path, png_path]).unwrap();
    // Newly compressed: large_comp (>4 MiB), small_text, reg_bin, reg_none = 4 chunks.
    assert_eq!(stats.compressed_chunks, 4);
    verify_nsisbi_trailer_and_chunk_crcs(&output_exe);

    // Verify check_nsis_zip end-to-end.
    let dist_dir = temp.path().join("dist");
    fs::create_dir_all(&dist_dir).unwrap();
    fs::write(dist_dir.join("libcef.dll"), &large_comp_bytes).unwrap();
    fs::write(dist_dir.join("random.bin"), &large_rand_bytes).unwrap();
    fs::write(dist_dir.join("splash.png"), &png_bytes).unwrap();
    fs::write(dist_dir.join("empty.txt"), b"").unwrap();
    fs::write(dist_dir.join("small.txt"), &small_text).unwrap();

    let zip_path = temp.path().join("dist.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: &[dist_dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 0,
        out: &zip_path,
    })
    .unwrap();
    assert_eq!(check_nsis_zip(&output_exe, &zip_path).unwrap(), 5);

    // Verify compression flags for large_comp (compressed), large_rand (stored), and splash.png (stored).
    let archive = NsisArchive::open(&output_exe).unwrap();
    let mut out_file = File::open(&output_exe).unwrap();
    let out_len = out_file.metadata().unwrap().len();
    let first = find_first_header(&mut out_file, out_len).unwrap();
    let parsed = decompress_common_header(&mut out_file, &first, out_len).unwrap();

    for (name, expect_compressed) in [("libcef.dll", true), ("random.bin", false), ("splash.png", false)] {
        let entry = archive.files().iter().find(|e| e.path == name).unwrap();
        out_file
            .seek(SeekFrom::Start(parsed.datablock_offset + entry.datablock_offset))
            .unwrap();
        let mut raw_len_bytes = [0u8; 8];
        out_file.read_exact(&mut raw_len_bytes).unwrap();
        let is_comp = (u64::from_le_bytes(raw_len_bytes) & COMPRESSED_CHUNK_FLAG_U64) != 0;
        assert_eq!(is_comp, expect_compressed, "compression flag mismatch for {name}");
    }
}

#[test]
fn nsisbi_offsets_above_i32_max_and_archive_len_u32_limit() {
    // 1. Archive length accepts > 2 GiB (up to u32::MAX) and rejects > u32::MAX.
    let over_2gib = u64::from(u32::try_from(i32::MAX).unwrap()) + 1024;
    assert_eq!(check_nsisbi_archive_len(over_2gib).unwrap(), u32::try_from(over_2gib).unwrap());
    assert_eq!(check_nsisbi_archive_len(u64::from(u32::MAX)).unwrap(), u32::MAX);
    let err = check_nsisbi_archive_len(u64::from(u32::MAX) + 1).unwrap_err();
    assert!(format!("{err:#}").contains("u32::MAX"), "unexpected error: {err:#}");

    // 2. 64-bit bytecode offsets > i32::MAX round-trip cleanly without 32-bit truncation.
    let high_offset: u64 = 3 * 1024 * 1024 * 1024 + 0x1234; // 3 GiB + 0x1234
    let lo = i32::from_le_bytes(high_offset.to_le_bytes()[0..4].try_into().unwrap());
    let hi = i32::from_le_bytes(high_offset.to_le_bytes()[4..8].try_into().unwrap());
    let entry = encode_nsisbi_entry(EW_EXTRACTFILE, [0, 1, lo, hi, 0, 0, 0, 0]);

    let ent_off = 68usize;
    let str_off = ent_off + ENTRY_SIZE_NSISBI;
    let mut header = vec![0u8; str_off + 4];
    header[4 + 2 * 8..8 + 2 * 8].copy_from_slice(&u32::try_from(ent_off).unwrap().to_le_bytes());
    header[8 + 2 * 8..12 + 2 * 8].copy_from_slice(&1u32.to_le_bytes());
    header[4 + 3 * 8..8 + 3 * 8].copy_from_slice(&u32::try_from(str_off).unwrap().to_le_bytes());
    header[ent_off..ent_off + ENTRY_SIZE_NSISBI].copy_from_slice(&entry);

    let mut chunks = vec![super::ChunkMeta {
        old_offset: high_offset,
        raw_len: 16,
        payload_len: 16,
        keep_verbatim: true,
        source: super::ChunkSource::InputDatablock,
    }];
    let offset_to_chunk = std::collections::BTreeMap::from([(high_offset, 0usize)]);
    let patches = collect_bytecode_patches(InstallerFormat::Nsisbi, &header, &mut chunks, &offset_to_chunk).unwrap();
    assert_eq!(patches.len(), 2);
    assert!(matches!(
        patches[0],
        BytecodePatch::Offset64 {
            header_byte_offset,
            chunk_index: 0,
        } if header_byte_offset == ent_off + 12
    ));
    assert!(matches!(
        patches[1],
        BytecodePatch::ChunkCrc32 {
            header_byte_offset,
            chunk_index: 0,
        } if header_byte_offset == ent_off + 32
    ));
}

#[test]
fn rejects_nsisbi_external_bin_and_unknown_nsisbi_opcode() {
    let temp = testkit::TempDir::new();
    let output = temp.path().join("out.exe");

    for bad_flags in [
        FH_FLAGS_NSISBI_EXTERNAL_BIN,
        FH_FLAGS_NSISBI_SINGLE_EXE | FH_FLAGS_NSISBI_EXTERNAL_BIN,
    ] {
        let exe = temp.path().join(format!("ext_{bad_flags:x}.exe"));
        fs::write(&exe, assemble_nsisbi_exe(&[], &StringTable::new(), &[], bad_flags, false)).unwrap();
        let err = repack_nsis_lzma(&exe, &output).unwrap_err();
        assert!(format!("{err:#}").contains("external .bin"), "unexpected error: {err:#}");
    }

    let bad_op_exe = temp.path().join("nsisbi_bad_op.exe");
    fs::write(
        &bad_op_exe,
        assemble_nsisbi_exe(
            &[encode_nsisbi_entry(72, [0; 8])],
            &StringTable::new(),
            &[],
            FH_FLAGS_NSISBI_SINGLE_EXE,
            false,
        ),
    )
    .unwrap();
    let err = repack_nsis_lzma(&bad_op_exe, &output).unwrap_err();
    assert!(
        format!("{err:#}").contains("unsupported NSIS bytecode opcode 72"),
        "unexpected error: {err:#}"
    );
}
