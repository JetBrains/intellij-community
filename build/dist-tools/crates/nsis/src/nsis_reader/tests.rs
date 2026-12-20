// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{Read as _, Write as _};
use std::path::Path;

use flate2::Compression;
use flate2::write::DeflateEncoder;

use super::{NsisArchive, NsisCompression, NsisFileEntry};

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
        NsisCompression::Lzma => {
            panic!("synthetic helper encodes Zlib and Uncompressed; LZMA is covered by real makensis fixture");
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
