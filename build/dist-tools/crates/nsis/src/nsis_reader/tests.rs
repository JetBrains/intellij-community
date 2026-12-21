// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{Cursor, Read as _, Write as _};
use std::path::Path;

use flate2::Compression;
use flate2::write::DeflateEncoder;
use lzma_rust2::{LzmaOptions, LzmaWriter};
use ziparchive::{DirectoryZipOptions, write_directory_zip};

use super::{
    COMPRESSED_CHUNK_FLAG_U64, ENTRY_SIZE_NSISBI, EW_EXTRACTFILE_LONG, FH_FLAGS_NSISBI_EXTERNAL_BIN, FH_FLAGS_NSISBI_SINGLE_EXE,
    FIRST_HEADER_MAGIC, FIRST_HEADER_SIZE_NSISBI, LZMA_MT_MAX_DICT_CAP, LzmaMtReader, NsisArchive, NsisCompression, NsisFileEntry,
    find_first_header,
};
use crate::nsis::check_nsis_zip;

/// Encodes a variable index using NSIS's 15-bit non-NUL `ENCODE_SHORT` encoding.
const fn encode_short(value: u16) -> u16 {
    0x8000 | ((value & 0x3f80) << 1) | (value & 0x007f)
}

struct StringTable {
    bytes: Vec<u8>,
}

impl StringTable {
    fn new() -> Self {
        // Unicode NSIS string table starts with the empty UTF-16LE string at index 0.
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
    for (i, parm) in parms.iter().enumerate() {
        let start = 4 + i * 4;
        buf[start..start + 4].copy_from_slice(&parm.to_le_bytes());
    }
    buf
}

fn compress_chunk(data: &[u8], method: NsisCompression) -> Vec<u8> {
    let mut out = Vec::new();
    match method {
        NsisCompression::Uncompressed => {
            out.extend_from_slice(&u32::try_from(data.len()).unwrap().to_le_bytes());
            out.extend_from_slice(data);
        }
        NsisCompression::Zlib => {
            let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
            encoder.write_all(data).unwrap();
            let compressed = encoder.finish().unwrap();
            let header = 0x8000_0000u32 | u32::try_from(compressed.len()).unwrap();
            out.extend_from_slice(&header.to_le_bytes());
            out.extend_from_slice(&compressed);
        }
        NsisCompression::Lzma | NsisCompression::LzmaMt => {
            panic!("synthetic helper encodes Zlib and Uncompressed; LZMA and CLZMAMT are covered by dedicated tests");
        }
    }
    out
}

pub(crate) fn write_synthetic_nsis_exe(
    path: &Path,
    files: &[(&str, &[u8])],
    compression: NsisCompression,
    nsisbi: bool,
    trailing_signature_bytes: usize,
) {
    let mut strings = StringTable::new();
    let mut entries: Vec<[u8; 28]> = Vec::new();
    let mut datablock = Vec::new();

    // Add a `$PLUGINSDIR` file to verify it is skipped.
    let plugin_offset = i32::try_from(datablock.len()).unwrap();
    datablock.extend_from_slice(&compress_chunk(b"plugin-dll", compression));
    let plugin_name = strings.push_var_path(26, "\\UAC.dll");
    entries.push(encode_entry(20, [0, plugin_name, plugin_offset, 0, 0, 0]));

    // Add `bin/Uninstall.exe.nsis` to verify it is skipped.
    let uninst_dir = strings.push_var_path(21, "\\bin");
    entries.push(encode_entry(11, [uninst_dir, 1, 0, 0, 0, 0]));
    let uninst_offset = i32::try_from(datablock.len()).unwrap();
    datablock.extend_from_slice(&compress_chunk(b"uninst-bytes", compression));
    let uninst_name = strings.push_text("Uninstall.exe.nsis");
    entries.push(encode_entry(20, [0, uninst_name, uninst_offset, 0, 0, 0]));

    for &(rel_path, content) in files {
        let (dir_suffix, file_name) = match rel_path.rsplit_once('/') {
            Some((dir, name)) => (format!("\\{}", dir.replace('/', "\\")), name),
            None => (String::new(), rel_path),
        };
        let outdir_idx = strings.push_var_path(21, &dir_suffix);
        entries.push(encode_entry(11, [outdir_idx, 1, 0, 0, 0, 0]));

        let file_offset = i32::try_from(datablock.len()).unwrap();
        if content.is_empty() {
            datablock.extend_from_slice(&0u32.to_le_bytes());
        } else {
            datablock.extend_from_slice(&compress_chunk(content, compression));
        }
        let name_idx = strings.push_text(file_name);
        entries.push(encode_entry(20, [0, name_idx, file_offset, 0, 0, 0]));
    }

    let ent_off = 68usize;
    let ent_bytes_len = entries.len() * 28;
    let str_off = ent_off + ent_bytes_len;
    let header_len = str_off + strings.bytes.len();

    let mut common_header = vec![0u8; header_len];
    // block[2] = entries
    common_header[4 + 2 * 8..8 + 2 * 8].copy_from_slice(&u32::try_from(ent_off).unwrap().to_le_bytes());
    common_header[8 + 2 * 8..12 + 2 * 8].copy_from_slice(&u32::try_from(entries.len()).unwrap().to_le_bytes());
    // block[3] = strings
    common_header[4 + 3 * 8..8 + 3 * 8].copy_from_slice(&u32::try_from(str_off).unwrap().to_le_bytes());
    for (i, entry) in entries.iter().enumerate() {
        let start = ent_off + i * 28;
        common_header[start..start + 28].copy_from_slice(entry);
    }
    common_header[str_off..].copy_from_slice(&strings.bytes);

    let compressed_header = compress_chunk(&common_header, compression);
    let first_header_size: usize = if nsisbi { 36 } else { 28 };
    let archive_len = first_header_size + compressed_header.len() + datablock.len() + 4;

    // 1024-byte fake PE stub (512-byte aligned).
    let mut exe = vec![0u8; 1024];
    exe[0..2].copy_from_slice(b"MZ");

    let flags: u32 = if nsisbi { 0x40 } else { 0 };
    exe.extend_from_slice(&flags.to_le_bytes());
    exe.extend_from_slice(b"\xef\xbe\xad\xdeNullsoftInst");
    exe.extend_from_slice(&u32::try_from(header_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&u32::try_from(archive_len).unwrap().to_le_bytes());
    if nsisbi {
        exe.extend_from_slice(&0u64.to_le_bytes());
    }
    exe.extend_from_slice(&compressed_header);
    exe.extend_from_slice(&datablock);
    exe.extend_from_slice(&0x1234_5678u32.to_le_bytes()); // CRC32 trailer
    exe.resize(exe.len() + trailing_signature_bytes, 0xaa); // Simulated Authenticode tail

    fs::write(path, exe).unwrap();
}

#[test]
fn reads_real_makensis_lzma_installer_and_authenticode_tail() {
    let fixture = testkit::testdata_dir().join("sample_nsis_lzma.exe");
    let expected_hello = b"Hello NSIS world!\n".repeat(10);
    let expected_nested: Vec<u8> = (0u8..=255).cycle().take(1024).collect();

    let temp = testkit::TempDir::new();
    let signed_copy = temp.path().join("signed_sample.exe");
    let mut bytes = fs::read(&fixture).unwrap();
    bytes.resize(bytes.len() + 8192, 0xcc); // Simulated Authenticode signature appended after archive.
    fs::write(&signed_copy, bytes).unwrap();

    for exe_path in [&fixture, &signed_copy] {
        let archive = NsisArchive::open(exe_path).unwrap();
        let names: Vec<&str> = archive.files().iter().map(|entry| entry.path.as_str()).collect();
        assert_eq!(names, ["empty.bin", "hello.txt", "sub/$dir/nested.dat"]);

        let mut handle = File::open(exe_path).unwrap();
        for (expected_path, expected_bytes) in [
            ("empty.bin", [].as_slice()),
            ("hello.txt", expected_hello.as_slice()),
            ("sub/$dir/nested.dat", expected_nested.as_slice()),
        ] {
            let entry: &NsisFileEntry = archive.files().iter().find(|e| e.path == expected_path).unwrap();
            let mut reader = archive.open_entry_reader(&mut handle, entry, expected_bytes.len() as u64).unwrap();
            let mut actual = Vec::new();
            reader.read_to_end(&mut actual).unwrap();
            assert_eq!(actual, expected_bytes, "mismatch for {expected_path}");
        }
    }
}

#[test]
fn reads_entries_across_compression_methods_nsisbi_and_authenticode_tail() {
    let temp = testkit::TempDir::new();
    let sample_files: &[(&str, &[u8])] = &[
        ("product-info.json", br#"{"launch":[]}"#),
        ("bin/app64.exe", b"MZ-binary-payload-0123456789"),
        ("plugins/$weird/empty.txt", b""),
    ];

    for (name, compression, nsisbi, tail) in [
        ("zlib.exe", NsisCompression::Zlib, false, 4096usize),
        ("raw.exe", NsisCompression::Uncompressed, false, 512usize),
        ("nsisbi.exe", NsisCompression::Zlib, true, 8192usize),
    ] {
        let exe_path = temp.path().join(name);
        write_synthetic_nsis_exe(&exe_path, sample_files, compression, nsisbi, tail);

        let archive = NsisArchive::open(&exe_path).unwrap();
        let names: Vec<&str> = archive.files().iter().map(|entry| entry.path.as_str()).collect();
        assert_eq!(names, ["bin/app64.exe", "plugins/$weird/empty.txt", "product-info.json"]);

        let mut handle = File::open(&exe_path).unwrap();
        for &(expected_path, expected_bytes) in sample_files {
            let entry: &NsisFileEntry = archive.files().iter().find(|e| e.path == expected_path).unwrap();
            let mut reader = archive.open_entry_reader(&mut handle, entry, expected_bytes.len() as u64).unwrap();
            let mut actual = Vec::new();
            reader.read_to_end(&mut actual).unwrap();
            assert_eq!(actual, expected_bytes, "mismatch for {expected_path} in {name}");
        }
    }
}

#[test]
fn rejects_non_nsis_binary_and_truncated_archive() {
    let temp = testkit::TempDir::new();
    let garbage = temp.path().join("not-nsis.exe");
    fs::write(&garbage, vec![0u8; 2048]).unwrap();
    let err = NsisArchive::open(&garbage).unwrap_err();
    assert!(err.to_string().contains("cannot locate NSIS header"));

    let valid = temp.path().join("valid.exe");
    write_synthetic_nsis_exe(&valid, &[("a.txt", b"hello")], NsisCompression::Zlib, false, 0);
    let mut bytes = fs::read(&valid).unwrap();
    bytes.truncate(bytes.len() - 10);
    let truncated = temp.path().join("truncated.exe");
    fs::write(&truncated, bytes).unwrap();
    NsisArchive::open(&truncated).unwrap_err();
}

fn encode_clzmamt_blocks(blocks: &[&[u8]]) -> Vec<u8> {
    let mut out = Vec::new();
    for block in blocks {
        let mut options = LzmaOptions::with_preset(0);
        options.dict_size = 64 * 1024;
        let props = options.get_props();
        let dict_size = options.dict_size;
        let mut compressed = Vec::new();
        {
            let mut writer = LzmaWriter::new_no_header(&mut compressed, &options, true).unwrap();
            writer.write_all(block).unwrap();
            writer.finish().unwrap();
        }
        let block_len = u32::try_from(5 + compressed.len()).unwrap();
        assert!(block_len <= 0x00ff_ffff);
        out.extend_from_slice(&block_len.to_le_bytes()[..3]);
        out.push(props);
        out.extend_from_slice(&dict_size.to_le_bytes());
        out.extend_from_slice(&compressed);
    }
    out.extend_from_slice(&[0, 0, 0]);
    out
}

fn encode_nsisbi_entry(which: i32, parms: [i32; 8]) -> [u8; ENTRY_SIZE_NSISBI] {
    let mut buf = [0u8; ENTRY_SIZE_NSISBI];
    buf[0..4].copy_from_slice(&which.to_le_bytes());
    for (i, parm) in parms.iter().enumerate() {
        let start = 4 + i * 4;
        buf[start..start + 4].copy_from_slice(&parm.to_le_bytes());
    }
    buf
}

#[test]
fn reads_real_nsisbi_lzma_installer_authenticode_tail_and_check_nsis_zip() {
    let fixture = testkit::testdata_dir().join("sample_nsisbi_lzma.exe");
    let expected_hello = b"Hello NSISBI world!\n".repeat(20);
    let expected_raw = b"Uncompressed NSISBI payload 0123456789\n".repeat(8);
    let expected_nested: Vec<u8> = (0u8..=255).cycle().take(1024).collect();

    let temp = testkit::TempDir::new();
    let original_bytes = fs::read(&fixture).unwrap();
    let signed_copy = temp.path().join("signed_sample_nsisbi.exe");
    let mut signed_bytes = original_bytes.clone();
    signed_bytes.resize(signed_bytes.len() + 8192, 0xcc);
    fs::write(&signed_copy, signed_bytes).unwrap();

    for exe_path in [&fixture, &signed_copy] {
        let archive = NsisArchive::open(exe_path).unwrap();
        assert_eq!(archive.archive_end, original_bytes.len() as u64);
        assert_eq!(archive.compression, NsisCompression::LzmaMt);

        let names: Vec<&str> = archive.files().iter().map(|entry| entry.path.as_str()).collect();
        assert_eq!(names, ["empty.bin", "hello.txt", "raw.bin", "sub/$dir/nested.dat"]);

        let mut handle = File::open(exe_path).unwrap();
        for (expected_path, expected_bytes) in [
            ("empty.bin", [].as_slice()),
            ("hello.txt", expected_hello.as_slice()),
            ("raw.bin", expected_raw.as_slice()),
            ("sub/$dir/nested.dat", expected_nested.as_slice()),
        ] {
            let entry: &NsisFileEntry = archive.files().iter().find(|e| e.path == expected_path).unwrap();
            let mut reader = archive.open_entry_reader(&mut handle, entry, expected_bytes.len() as u64).unwrap();
            let mut actual = Vec::new();
            reader.read_to_end(&mut actual).unwrap();
            assert_eq!(actual, expected_bytes, "mismatch for {expected_path}");
        }
    }

    // Verify check_nsis_zip works end-to-end on the real NSISBI-3.12.2-3 installer.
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
        mtime: 1_700_000_000,
        compression_level: 6,
        out: &zip_path,
    })
    .unwrap();
    assert_eq!(check_nsis_zip(&signed_copy, &zip_path).unwrap(), 4);
}

#[test]
fn streams_multi_block_clzmamt_over_4mib_and_handles_extractfile_long() {
    // 4 MiB + 128 KiB split across two independent CLZMAMT blocks.
    let block1: Vec<u8> = (0usize..4 * 1024 * 1024).map(|i| u8::try_from((i * 31) & 0xff).unwrap()).collect();
    let block2: Vec<u8> = (0usize..128 * 1024).map(|i| u8::try_from((i * 17 + 5) & 0xff).unwrap()).collect();
    let encoded = encode_clzmamt_blocks(&[&block1, &block2]);

    let mut reader = LzmaMtReader::new(Cursor::new(&encoded), LZMA_MT_MAX_DICT_CAP);
    let mut decoded = Vec::with_capacity(block1.len() + block2.len());
    let mut buf = [0u8; 8192];
    loop {
        let n = reader.read(&mut buf).unwrap();
        if n == 0 {
            break;
        }
        decoded.extend_from_slice(&buf[..n]);
    }
    assert_eq!(decoded.len(), block1.len() + block2.len());
    assert_eq!(&decoded[..block1.len()], block1.as_slice());
    assert_eq!(&decoded[block1.len()..], block2.as_slice());

    // Also test a synthetic 36-byte-entry NSISBI single-exe using EW_EXTRACTFILE_LONG (opcode 21)
    // and a 3-block CLZMAMT file chunk.
    let temp = testkit::TempDir::new();
    let exe_path = temp.path().join("nsisbi_multi_block.exe");

    let mut strings = StringTable::new();
    let outdir_idx = strings.push_var_path(21, "");
    let file_name_idx = strings.push_text("multi.bin");

    let part_a = b"alpha-block-".repeat(100);
    let part_b = b"beta-block-".repeat(100);
    let part_c = b"gamma-block-".repeat(100);
    let file_clzmamt = encode_clzmamt_blocks(&[&part_a, &part_b, &part_c]);

    let mut datablock = Vec::new();
    let file_offset = datablock.len() as u64;
    let raw_file_len = COMPRESSED_CHUNK_FLAG_U64 | (file_clzmamt.len() as u64);
    datablock.extend_from_slice(&raw_file_len.to_le_bytes());
    datablock.extend_from_slice(&file_clzmamt);

    let file_offset_bytes = file_offset.to_le_bytes();
    let entries = [
        encode_nsisbi_entry(11, [outdir_idx, 1, 0, 0, 0, 0, 0, 0]),
        encode_nsisbi_entry(
            EW_EXTRACTFILE_LONG,
            [
                0,
                file_name_idx,
                i32::from_le_bytes([
                    file_offset_bytes[0],
                    file_offset_bytes[1],
                    file_offset_bytes[2],
                    file_offset_bytes[3],
                ]),
                i32::from_le_bytes([
                    file_offset_bytes[4],
                    file_offset_bytes[5],
                    file_offset_bytes[6],
                    file_offset_bytes[7],
                ]),
                0,
                0,
                0,
                0,
            ],
        ),
    ];

    let ent_off = 68usize;
    let str_off = ent_off + entries.len() * ENTRY_SIZE_NSISBI;
    let header_len = str_off + strings.bytes.len();
    let mut common_header = vec![0u8; header_len];
    common_header[4 + 2 * 8..8 + 2 * 8].copy_from_slice(&u32::try_from(ent_off).unwrap().to_le_bytes());
    common_header[8 + 2 * 8..12 + 2 * 8].copy_from_slice(&u32::try_from(entries.len()).unwrap().to_le_bytes());
    common_header[4 + 3 * 8..8 + 3 * 8].copy_from_slice(&u32::try_from(str_off).unwrap().to_le_bytes());
    for (i, entry) in entries.iter().enumerate() {
        let start = ent_off + i * ENTRY_SIZE_NSISBI;
        common_header[start..start + ENTRY_SIZE_NSISBI].copy_from_slice(entry);
    }
    common_header[str_off..].copy_from_slice(&strings.bytes);

    let header_clzmamt = encode_clzmamt_blocks(&[&common_header]);
    let mut header_chunk = Vec::new();
    let raw_header_len = COMPRESSED_CHUNK_FLAG_U64 | (header_clzmamt.len() as u64);
    header_chunk.extend_from_slice(&raw_header_len.to_le_bytes());
    header_chunk.extend_from_slice(&header_clzmamt);

    let archive_len = usize::try_from(FIRST_HEADER_SIZE_NSISBI).unwrap() + header_chunk.len() + datablock.len() + 8;
    let mut exe = vec![0u8; 1024];
    exe[0..2].copy_from_slice(b"MZ");
    exe.extend_from_slice(&FH_FLAGS_NSISBI_SINGLE_EXE.to_le_bytes());
    exe.extend_from_slice(FIRST_HEADER_MAGIC);
    exe.extend_from_slice(&u32::try_from(header_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&u32::try_from(archive_len).unwrap().to_le_bytes());
    exe.extend_from_slice(&0u64.to_le_bytes());
    exe.extend_from_slice(&header_chunk);
    exe.extend_from_slice(&datablock);
    exe.extend_from_slice(&[0u8; 8]);
    fs::write(&exe_path, exe).unwrap();

    let archive = NsisArchive::open(&exe_path).unwrap();
    assert_eq!(archive.files().len(), 1);
    assert_eq!(archive.files()[0].path, "multi.bin");

    let mut expected = Vec::new();
    expected.extend_from_slice(&part_a);
    expected.extend_from_slice(&part_b);
    expected.extend_from_slice(&part_c);

    let mut handle = File::open(&exe_path).unwrap();
    let mut entry_reader = archive
        .open_entry_reader(&mut handle, &archive.files()[0], expected.len() as u64)
        .unwrap();
    let mut actual = Vec::new();
    entry_reader.read_to_end(&mut actual).unwrap();
    assert_eq!(actual, expected);
}

#[test]
fn rejects_malformed_clzmamt_streams() {
    let valid = encode_clzmamt_blocks(&[b"hello CLZMAMT"]);

    // Missing 3-byte terminator.
    let missing_term = &valid[..valid.len() - 3];
    let mut out = Vec::new();
    let err = LzmaMtReader::new(Cursor::new(missing_term), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();
    assert!(err.to_string().contains("missing terminator"), "unexpected error: {err}");

    // Truncated 2-byte terminator.
    let truncated_term = &valid[..valid.len() - 1];
    let mut out = Vec::new();
    LzmaMtReader::new(Cursor::new(truncated_term), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();

    // Trailing byte after terminator.
    let mut trailing = valid.clone();
    trailing.push(0x42);
    let mut out = Vec::new();
    let err = LzmaMtReader::new(Cursor::new(&trailing), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();
    assert!(err.to_string().contains("trailing bytes"), "unexpected error: {err}");

    // Block length shorter than 5-byte LZMA properties header.
    let short_block = [4u8, 0, 0, 1, 2, 3, 4, 0, 0, 0];
    let mut out = Vec::new();
    let err = LzmaMtReader::new(Cursor::new(&short_block), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();
    assert!(err.to_string().contains("shorter than 5-byte"), "unexpected error: {err}");

    // Block length exceeding stub buffer limit (0x466a67).
    let oversized_block = [0x67u8, 0x6a, 0x46];
    let mut out = Vec::new();
    let err = LzmaMtReader::new(Cursor::new(&oversized_block), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();
    assert!(err.to_string().contains("exceeds stub limit"), "unexpected error: {err}");

    // Invalid LZMA props byte (> 224).
    let bad_props = [5u8, 0, 0, 225, 0, 0, 1, 0, 0, 0, 0];
    let mut out = Vec::new();
    let err = LzmaMtReader::new(Cursor::new(&bad_props), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();
    assert!(
        err.to_string().contains("invalid CLZMAMT LZMA properties byte"),
        "unexpected error: {err}"
    );

    // Zero dictionary size.
    let zero_dict = [5u8, 0, 0, 0x5d, 0, 0, 0, 0, 0, 0, 0];
    let mut out = Vec::new();
    let err = LzmaMtReader::new(Cursor::new(&zero_dict), LZMA_MT_MAX_DICT_CAP)
        .read_to_end(&mut out)
        .unwrap_err();
    assert!(err.to_string().contains("dictionary size 0"), "unexpected error: {err}");
}

#[test]
fn rejects_nsisbi_external_bin_flag() {
    let fixture = testkit::testdata_dir().join("sample_nsisbi_lzma.exe");
    let mut handle = File::open(&fixture).unwrap();
    let file_len = handle.metadata().unwrap().len();
    let first = find_first_header(&mut handle, file_len).unwrap();

    let temp = testkit::TempDir::new();
    for flags in [
        FH_FLAGS_NSISBI_EXTERNAL_BIN,
        FH_FLAGS_NSISBI_SINGLE_EXE | FH_FLAGS_NSISBI_EXTERNAL_BIN,
    ] {
        let mut bytes = fs::read(&fixture).unwrap();
        let off = usize::try_from(first.offset).unwrap();
        bytes[off..off + 4].copy_from_slice(&flags.to_le_bytes());

        let path = temp.path().join(format!("external_{flags:x}.exe"));
        fs::write(&path, bytes).unwrap();
        let err = NsisArchive::open(&path).unwrap_err();
        let chain = format!("{err:#}");
        assert!(
            chain.contains("external .bin"),
            "expected external .bin rejection for flags=0x{flags:x}, got: {chain}"
        );
    }
}
