// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;

use testkit::{TempDir, write_file};

use super::{
    DirectoryZipOptions, LINK_MODE, PlannedZipEntry, S_IFLNK, S_IFREG, SpecZipOptions, ZipEntryContent, is_already_compressed_extension,
    read_central_directory, unix_to_dos_datetime, write_directory_zip, write_planned_zip, write_spec_zip,
};

const PINNED_MTIME: u64 = 1_704_067_200; // 2024-01-01T00:00:00Z

#[test]
fn write_planned_zip_is_deterministic_and_roundtrips_modes_and_symlinks() {
    let temp = TempDir::new();
    let launcher = temp.path().join("goland");
    let plist = temp.path().join("Info.plist");
    write_file(&launcher, "macho-launcher-bytes-repeated-repeated");
    write_file(&plist, "<plist/>");

    let planned = vec![
        PlannedZipEntry {
            archive_name: "App.app/Contents/Info.plist".to_owned(),
            content: ZipEntryContent::File(plist),
            unix_mode: S_IFREG | 0o644,
            size_hint: 8,
        },
        PlannedZipEntry {
            archive_name: "App.app/Contents/MacOS/goland".to_owned(),
            content: ZipEntryContent::File(launcher),
            unix_mode: S_IFREG | 0o755,
            size_hint: 38,
        },
        PlannedZipEntry {
            archive_name: "App.app/Contents/MacOS/goland-link".to_owned(),
            content: ZipEntryContent::Symlink("goland".to_owned()),
            unix_mode: S_IFLNK | LINK_MODE,
            size_hint: 6,
        },
    ];

    let first = temp.path().join("first.zip");
    let second = temp.path().join("second.zip");
    write_planned_zip(&planned, PINNED_MTIME, 6, &first).unwrap();
    write_planned_zip(&planned, PINNED_MTIME, 6, &second).unwrap();
    assert_eq!(fs::read(&first).unwrap(), fs::read(&second).unwrap());

    assert_eq!(
        read_central_directory(&first).unwrap(),
        vec![
            ("App.app/Contents/Info.plist".to_owned(), S_IFREG | 0o644),
            ("App.app/Contents/MacOS/goland".to_owned(), S_IFREG | 0o755),
            ("App.app/Contents/MacOS/goland-link".to_owned(), S_IFLNK | LINK_MODE),
        ]
    );
}

#[test]
fn unix_to_dos_datetime_encodes_known_utc_timestamp() {
    // 2024-01-01 00:00:00 UTC -> year = 2024 - 1980 = 44, month = 1, day = 1.
    let (time, date) = unix_to_dos_datetime(PINNED_MTIME);
    assert_eq!(time, 0);
    assert_eq!(date, (44 << 9) | (1 << 5) | 1);
}

#[test]
fn zip64_local_header_sets_both_32bit_sizes_to_sentinel_when_only_uncompressed_overflows() {
    let uncompressed_size = u64::from(u32::MAX) + 128;
    let entry = super::CompressedEntry {
        archive_name: "large.bin".to_owned(),
        unix_mode: 0o100_644,
        method: super::METHOD_DEFLATED,
        crc32: 0xdead_beef,
        uncompressed_size,
        compressed_data: vec![1, 2, 3, 4],
    };

    let mut header = Vec::new();
    let written = super::write_local_header(&mut header, &entry, 0, 0).unwrap();
    assert_eq!(written, header.len() as u64);

    let name_len = entry.archive_name.len();
    assert_eq!(header.len(), 30 + name_len + 20);
    assert_eq!(u16::from_le_bytes(header[4..6].try_into().unwrap()), super::VERSION_NEEDED_45);
    assert_eq!(u32::from_le_bytes(header[18..22].try_into().unwrap()), u32::MAX);
    assert_eq!(u32::from_le_bytes(header[22..26].try_into().unwrap()), u32::MAX);
    assert_eq!(u16::from_le_bytes(header[28..30].try_into().unwrap()), 20);

    let extra = &header[30 + name_len..];
    assert_eq!(u16::from_le_bytes(extra[0..2].try_into().unwrap()), super::ZIP64_EXTRA_ID);
    assert_eq!(u16::from_le_bytes(extra[2..4].try_into().unwrap()), 16);
    assert_eq!(u64::from_le_bytes(extra[4..12].try_into().unwrap()), uncompressed_size);
    assert_eq!(u64::from_le_bytes(extra[12..20].try_into().unwrap()), 4);
}

#[test]
fn write_directory_zip_packs_multiple_dirs_and_respects_store_level() {
    let temp = TempDir::new();
    let dir_a = temp.path().join("a");
    let dir_b = temp.path().join("b");
    write_file(dir_a.join("bin/app.exe"), "payload ".repeat(64));
    write_file(dir_a.join(".DS_Store"), "junk");
    write_file(dir_b.join("product-info.json"), "{}");

    let out = temp.path().join("win.zip");
    let count = write_directory_zip(&DirectoryZipOptions {
        dirs: &[dir_a, dir_b],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 0,
        out: &out,
    })
    .unwrap();
    assert_eq!(count, 2);

    let entries = super::list_zip_entries(&out).unwrap();
    let names: Vec<&str> = entries.iter().map(|entry| entry.name.as_str()).collect();
    assert_eq!(names, vec!["bin/app.exe", "product-info.json"]);
    assert!(entries.iter().all(|entry| entry.method == super::METHOD_STORED));
}

#[cfg(unix)]
#[test]
fn write_directory_zip_materializes_framework_file_and_directory_symlinks() {
    use std::io::Cursor;
    use std::os::unix::fs::{PermissionsExt as _, symlink};

    let temp = TempDir::new();
    let dir = temp.path().join("dist");
    let framework = dir.join("bin/Bridge.framework");
    let bridge_bin = framework.join("Versions/A/Bridge");
    let info_plist = framework.join("Versions/A/Resources/Info.plist");
    write_file(&bridge_bin, "macho-bridge-binary");
    fs::set_permissions(&bridge_bin, fs::Permissions::from_mode(0o755)).unwrap();
    write_file(&info_plist, "<plist><key>CFBundleName</key><string>Bridge</string></plist>");
    fs::set_permissions(&info_plist, fs::Permissions::from_mode(0o644)).unwrap();

    symlink("A", framework.join("Versions/Current")).unwrap();
    symlink("Versions/Current/Resources", framework.join("Resources")).unwrap();
    symlink("Versions/Current/Bridge", framework.join("Bridge")).unwrap();

    let out = temp.path().join("rider.win.zip");
    let count = write_directory_zip(&DirectoryZipOptions {
        dirs: &[dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &out,
    })
    .unwrap();
    assert_eq!(count, 6);

    let entries = super::list_zip_entries(&out).unwrap();
    let expected: [(&str, u32, &[u8]); 6] = [
        ("bin/Bridge.framework/Bridge", S_IFREG | 0o755, b"macho-bridge-binary"),
        (
            "bin/Bridge.framework/Resources/Info.plist",
            S_IFREG | 0o644,
            b"<plist><key>CFBundleName</key><string>Bridge</string></plist>",
        ),
        ("bin/Bridge.framework/Versions/A/Bridge", S_IFREG | 0o755, b"macho-bridge-binary"),
        (
            "bin/Bridge.framework/Versions/A/Resources/Info.plist",
            S_IFREG | 0o644,
            b"<plist><key>CFBundleName</key><string>Bridge</string></plist>",
        ),
        (
            "bin/Bridge.framework/Versions/Current/Bridge",
            S_IFREG | 0o755,
            b"macho-bridge-binary",
        ),
        (
            "bin/Bridge.framework/Versions/Current/Resources/Info.plist",
            S_IFREG | 0o644,
            b"<plist><key>CFBundleName</key><string>Bridge</string></plist>",
        ),
    ];

    assert_eq!(entries.len(), expected.len());
    assert!(
        entries.iter().all(|entry| entry.unix_mode & 0o170_000 == S_IFREG),
        "must not write S_IFLNK entries: {entries:?}"
    );

    let mut zip_file = fs::File::open(&out).unwrap();
    for (entry, (expected_name, expected_mode, expected_bytes)) in entries.iter().zip(expected) {
        assert_eq!(entry.name, expected_name);
        assert_eq!(entry.unix_mode, expected_mode, "mode mismatch for {}", entry.name);
        assert!(
            super::zip_entry_matches_reader(&mut zip_file, &out, entry, Cursor::new(expected_bytes)).unwrap(),
            "content mismatch for {}",
            entry.name
        );
    }
}

#[cfg(unix)]
#[test]
fn write_directory_zip_rejects_broken_and_cyclic_symlinks() {
    use std::os::unix::fs::symlink;

    let temp = TempDir::new();

    let broken_dir = temp.path().join("broken");
    fs::create_dir_all(&broken_dir).unwrap();
    symlink("missing-target", broken_dir.join("dangling.txt")).unwrap();
    let broken_out = temp.path().join("broken.zip");
    let broken_err = write_directory_zip(&DirectoryZipOptions {
        dirs: &[broken_dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &broken_out,
    })
    .unwrap_err();
    let broken_msg = format!("{broken_err:#}");
    assert!(broken_msg.contains("cannot walk"), "unexpected broken error: {broken_msg}");
    assert!(!broken_out.exists());

    let cyclic_dir = temp.path().join("cyclic");
    fs::create_dir_all(cyclic_dir.join("sub")).unwrap();
    symlink("..", cyclic_dir.join("sub/loop")).unwrap();
    let cyclic_out = temp.path().join("cyclic.zip");
    let cyclic_err = write_directory_zip(&DirectoryZipOptions {
        dirs: &[cyclic_dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &cyclic_out,
    })
    .unwrap_err();
    let cyclic_msg = format!("{cyclic_err:#}");
    assert!(cyclic_msg.contains("cannot walk"), "unexpected cyclic error: {cyclic_msg}");
    assert!(cyclic_msg.contains("loop"), "expected loop detail: {cyclic_msg}");
    assert!(!cyclic_out.exists());
}

#[test]
fn stores_already_compressed_extensions_and_deflates_jar_and_text() {
    assert!(is_already_compressed_extension("icons/splash.png"));
    assert!(is_already_compressed_extension("bundle/data.TAR.GZ"));
    assert!(is_already_compressed_extension("fonts/ui.woff2"));
    assert!(is_already_compressed_extension("data/archive.zst"));
    assert!(!is_already_compressed_extension("lib/app.jar"));
    assert!(!is_already_compressed_extension("bin/idea.txt"));

    let temp = TempDir::new();
    let dir = temp.path().join("dist");
    let repeated = "compressible-repeated-content-".repeat(256);
    write_file(dir.join("img/logo.png"), &repeated);
    write_file(dir.join("data/bundle.tar.gz"), &repeated);
    write_file(dir.join("lib/app.jar"), &repeated);
    write_file(dir.join("README.txt"), &repeated);

    let out = temp.path().join("out.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: &[dir],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &out,
    })
    .unwrap();

    let entries = super::list_zip_entries(&out).unwrap();
    let by_name: std::collections::BTreeMap<&str, u16> = entries.iter().map(|entry| (entry.name.as_str(), entry.method)).collect();
    assert_eq!(by_name.get("img/logo.png"), Some(&super::METHOD_STORED));
    assert_eq!(by_name.get("data/bundle.tar.gz"), Some(&super::METHOD_STORED));
    assert_eq!(by_name.get("lib/app.jar"), Some(&super::METHOD_DEFLATED));
    assert_eq!(by_name.get("README.txt"), Some(&super::METHOD_DEFLATED));
}

#[test]
fn write_spec_zip_preserves_symlinks_unix_modes_and_determinism() {
    use std::io::Cursor;

    let temp = TempDir::new();
    let files_dir = temp.path().join("files");
    let launcher = files_dir.join("idea");
    let plist = files_dir.join("Info.plist");
    let dylib = files_dir.join("lib.jnilib");
    write_file(&launcher, "macho-launcher-".repeat(64));
    write_file(&plist, "<plist/>");
    write_file(&dylib, "jnilib-bytes-".repeat(64));

    let spec_path = temp.path().join("spec.json");
    let spec_json = serde_json::json!([
        {
            "archiveName": "App.app/Contents/Info.plist",
            "sourceFile": plist,
            "unixMode": 0o644
        },
        {
            "archiveName": "App.app/Contents/MacOS/idea",
            "sourceFile": launcher,
            "unixMode": 0o100_755
        },
        {
            "archiveName": "App.app/Contents/bin/lib.jnilib",
            "sourceFile": dylib
        },
        {
            "archiveName": "App.app/Contents/bin/lib.dylib",
            "symlinkTarget": "lib.jnilib"
        }
    ]);
    fs::write(&spec_path, serde_json::to_string(&spec_json).unwrap()).unwrap();

    let out_first = temp.path().join("mac-1.zip");
    let out_second = temp.path().join("mac-2.zip");
    let count = write_spec_zip(&SpecZipOptions {
        spec: &spec_path,
        mtime: PINNED_MTIME,
        compression_level: 1,
        out: &out_first,
    })
    .unwrap();
    assert_eq!(count, 4);

    write_spec_zip(&SpecZipOptions {
        spec: &spec_path,
        mtime: PINNED_MTIME,
        compression_level: 1,
        out: &out_second,
    })
    .unwrap();
    assert_eq!(fs::read(&out_first).unwrap(), fs::read(&out_second).unwrap());

    let entries = super::list_zip_entries(&out_first).unwrap();
    let names: Vec<&str> = entries.iter().map(|entry| entry.name.as_str()).collect();
    assert_eq!(
        names,
        vec![
            "App.app/Contents/Info.plist",
            "App.app/Contents/MacOS/idea",
            "App.app/Contents/bin/lib.dylib",
            "App.app/Contents/bin/lib.jnilib",
        ]
    );
    assert_eq!(entries[0].unix_mode, S_IFREG | 0o644);
    assert_eq!(entries[1].unix_mode, S_IFREG | 0o755);
    assert_eq!(entries[2].unix_mode, S_IFLNK | 0o777);
    assert_eq!(entries[2].method, super::METHOD_STORED);
    assert_eq!(entries[3].unix_mode, S_IFREG | 0o644);

    let mut zip_file = fs::File::open(&out_first).unwrap();
    assert!(super::zip_entry_matches_reader(&mut zip_file, &out_first, &entries[2], Cursor::new(b"lib.jnilib")).unwrap());
}

#[test]
fn write_spec_zip_rejects_malformed_entries_and_paths() {
    let temp = TempDir::new();
    let valid_file = temp.path().join("ok.txt");
    write_file(&valid_file, "ok");
    let sub_dir = temp.path().join("dir");
    fs::create_dir_all(&sub_dir).unwrap();

    let cases: Vec<(&str, serde_json::Value, &str)> = vec![
        (
            "empty-name",
            serde_json::json!([{"archiveName": "", "sourceFile": valid_file}]),
            "must not be empty",
        ),
        (
            "dotdot-name",
            serde_json::json!([{"archiveName": "a/../b.txt", "sourceFile": valid_file}]),
            "dot segments",
        ),
        (
            "backslash-name",
            serde_json::json!([{"archiveName": "a\\b.txt", "sourceFile": valid_file}]),
            "relative slash path",
        ),
        (
            "duplicate-name",
            serde_json::json!([
                {"archiveName": "a.txt", "sourceFile": valid_file},
                {"archiveName": "a.txt", "sourceFile": valid_file}
            ]),
            "duplicate archiveName",
        ),
        (
            "both-source-and-link",
            serde_json::json!([{"archiveName": "a.txt", "sourceFile": valid_file, "symlinkTarget": "b"}]),
            "sets both",
        ),
        (
            "neither-source-nor-link",
            serde_json::json!([{"archiveName": "a.txt"}]),
            "must set sourceFile or symlinkTarget",
        ),
        (
            "empty-symlink",
            serde_json::json!([{"archiveName": "a.txt", "symlinkTarget": ""}]),
            "must not be empty",
        ),
        (
            "directory-source",
            serde_json::json!([{"archiveName": "a.txt", "sourceFile": sub_dir}]),
            "not a regular file",
        ),
        (
            "wrong-mode-type",
            serde_json::json!([{"archiveName": "a.txt", "sourceFile": valid_file, "unixMode": 0o120_777}]),
            "non-regular unixMode",
        ),
    ];

    for (label, value, expected_substr) in cases {
        let spec_path = temp.path().join(format!("{label}.json"));
        let out_path = temp.path().join(format!("{label}.zip"));
        fs::write(&spec_path, serde_json::to_string(&value).unwrap()).unwrap();
        let err = write_spec_zip(&SpecZipOptions {
            spec: &spec_path,
            mtime: PINNED_MTIME,
            compression_level: 6,
            out: &out_path,
        })
        .unwrap_err();
        let msg = format!("{err:#}");
        assert!(msg.contains(expected_substr), "{label}: expected {expected_substr:?} in {msg:?}");
        assert!(!out_path.exists(), "{label}: output must not be created");
    }
}

#[test]
fn extract_zip_parallel_restores_files_modes_symlinks_and_strips_prefix() {
    let temp = TempDir::new();
    let mut planned = Vec::new();
    for index in 0..32 {
        let src = temp.path().join(format!("src-{index}.txt"));
        write_file(&src, format!("payload-{index}-{}", "x".repeat(index * 17)));
        planned.push(PlannedZipEntry {
            archive_name: format!("App.app/Contents/lib/file-{index:02}.txt"),
            content: ZipEntryContent::File(src),
            unix_mode: S_IFREG | 0o644,
            size_hint: 64,
        });
    }
    let launcher = temp.path().join("launcher");
    write_file(&launcher, "#!/bin/sh\necho ok\n");
    planned.push(PlannedZipEntry {
        archive_name: "App.app/Contents/MacOS/idea".to_owned(),
        content: ZipEntryContent::File(launcher),
        unix_mode: S_IFREG | 0o755,
        size_hint: 18,
    });
    planned.push(PlannedZipEntry {
        archive_name: "App.app/Contents/MacOS/idea-link".to_owned(),
        content: ZipEntryContent::Symlink("idea".to_owned()),
        unix_mode: S_IFLNK | LINK_MODE,
        size_hint: 4,
    });

    let archive = temp.path().join("dist.sit");
    write_planned_zip(&planned, PINNED_MTIME, 6, &archive).unwrap();

    let out = temp.path().join("extracted");
    let count = super::extract_zip(&super::ExtractZipOptions {
        archive: &archive,
        out: &out,
        strip_prefix: "App.app/Contents",
    })
    .unwrap();
    assert_eq!(count, 34);

    for index in 0..32 {
        let text = fs::read_to_string(out.join(format!("lib/file-{index:02}.txt"))).unwrap();
        assert_eq!(text, format!("payload-{index}-{}", "x".repeat(index * 17)));
    }
    assert_eq!(fs::read_to_string(out.join("MacOS/idea")).unwrap(), "#!/bin/sh\necho ok\n");
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;
        assert_eq!(fs::metadata(out.join("MacOS/idea")).unwrap().permissions().mode() & 0o777, 0o755);
        assert_eq!(
            fs::metadata(out.join("lib/file-00.txt")).unwrap().permissions().mode() & 0o777,
            0o644
        );
        assert_eq!(fs::read_link(out.join("MacOS/idea-link")).unwrap(), std::path::Path::new("idea"));
    }
}

/// Builds a minimal ZIP archive with a single stored entry and optionally writes ZIP64 EOCD/extra structures.
fn write_raw_single_entry_zip(path: &std::path::Path, name: &str, data: &[u8], unix_mode: u32, force_zip64: bool) {
    let crc = super::crc32(data);
    let mut bytes = Vec::new();

    // Local file header at offset 0
    bytes.extend_from_slice(&super::LOCAL_FILE_HEADER_SIG.to_le_bytes());
    bytes.extend_from_slice(&super::VERSION_NEEDED_45.to_le_bytes());
    bytes.extend_from_slice(&super::FLAG_UTF8.to_le_bytes());
    bytes.extend_from_slice(&super::METHOD_STORED.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&crc.to_le_bytes());
    bytes.extend_from_slice(&u32::try_from(data.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&u32::try_from(data.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&u16::try_from(name.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(name.as_bytes());
    bytes.extend_from_slice(data);

    let cd_offset = bytes.len() as u64;
    let mut extra = Vec::new();
    let cd_local_offset = if force_zip64 {
        extra.extend_from_slice(&super::ZIP64_EXTRA_ID.to_le_bytes());
        extra.extend_from_slice(&8u16.to_le_bytes());
        extra.extend_from_slice(&0u64.to_le_bytes());
        u32::MAX
    } else {
        0
    };

    bytes.extend_from_slice(&super::CENTRAL_DIR_HEADER_SIG.to_le_bytes());
    bytes.extend_from_slice(&super::VERSION_UNIX_45.to_le_bytes());
    bytes.extend_from_slice(&super::VERSION_NEEDED_45.to_le_bytes());
    bytes.extend_from_slice(&super::FLAG_UTF8.to_le_bytes());
    bytes.extend_from_slice(&super::METHOD_STORED.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&crc.to_le_bytes());
    bytes.extend_from_slice(&u32::try_from(data.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&u32::try_from(data.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&u16::try_from(name.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&u16::try_from(extra.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&(unix_mode << 16).to_le_bytes());
    bytes.extend_from_slice(&cd_local_offset.to_le_bytes());
    bytes.extend_from_slice(name.as_bytes());
    bytes.extend_from_slice(&extra);

    let cd_size = (bytes.len() as u64) - cd_offset;
    if force_zip64 {
        let z64_offset = bytes.len() as u64;
        bytes.extend_from_slice(&super::ZIP64_EOCD_SIG.to_le_bytes());
        bytes.extend_from_slice(&44u64.to_le_bytes());
        bytes.extend_from_slice(&super::VERSION_UNIX_45.to_le_bytes());
        bytes.extend_from_slice(&super::VERSION_NEEDED_45.to_le_bytes());
        bytes.extend_from_slice(&0u32.to_le_bytes());
        bytes.extend_from_slice(&0u32.to_le_bytes());
        bytes.extend_from_slice(&1u64.to_le_bytes());
        bytes.extend_from_slice(&1u64.to_le_bytes());
        bytes.extend_from_slice(&cd_size.to_le_bytes());
        bytes.extend_from_slice(&cd_offset.to_le_bytes());

        bytes.extend_from_slice(&super::ZIP64_EOCD_LOCATOR_SIG.to_le_bytes());
        bytes.extend_from_slice(&0u32.to_le_bytes());
        bytes.extend_from_slice(&z64_offset.to_le_bytes());
        bytes.extend_from_slice(&1u32.to_le_bytes());
    }

    bytes.extend_from_slice(&super::EOCD_SIG.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());
    let entries16 = if force_zip64 { u16::MAX } else { 1 };
    let cd_size32 = if force_zip64 { u32::MAX } else { u32::try_from(cd_size).unwrap() };
    let cd_offset32 = if force_zip64 { u32::MAX } else { u32::try_from(cd_offset).unwrap() };
    bytes.extend_from_slice(&entries16.to_le_bytes());
    bytes.extend_from_slice(&entries16.to_le_bytes());
    bytes.extend_from_slice(&cd_size32.to_le_bytes());
    bytes.extend_from_slice(&cd_offset32.to_le_bytes());
    bytes.extend_from_slice(&0u16.to_le_bytes());

    fs::write(path, bytes).unwrap();
}

#[test]
fn extract_zip_supports_zip64_eocd_and_extra_fields() {
    let temp = TempDir::new();
    let archive = temp.path().join("zip64.zip");
    write_raw_single_entry_zip(&archive, "bin/tool", b"zip64-payload", S_IFREG | 0o755, true);

    let out = temp.path().join("out");
    let count = super::extract_zip(&super::ExtractZipOptions {
        archive: &archive,
        out: &out,
        strip_prefix: "",
    })
    .unwrap();
    assert_eq!(count, 1);
    assert_eq!(fs::read(out.join("bin/tool")).unwrap(), b"zip64-payload");
}

#[test]
fn extract_zip_rejects_path_traversal_and_escaping_symlinks() {
    let temp = TempDir::new();

    let traversal_zip = temp.path().join("traversal.zip");
    write_raw_single_entry_zip(&traversal_zip, "../escape.txt", b"bad", S_IFREG | 0o644, false);
    let err = super::extract_zip(&super::ExtractZipOptions {
        archive: &traversal_zip,
        out: &temp.path().join("out-traversal"),
        strip_prefix: "",
    })
    .unwrap_err();
    assert!(format!("{err:#}").contains("path traversal"));

    let abs_zip = temp.path().join("abs.zip");
    write_raw_single_entry_zip(&abs_zip, "/etc/evil", b"bad", S_IFREG | 0o644, false);
    let err = super::extract_zip(&super::ExtractZipOptions {
        archive: &abs_zip,
        out: &temp.path().join("out-abs"),
        strip_prefix: "",
    })
    .unwrap_err();
    assert!(format!("{err:#}").contains("unsafe entry path"));

    let link_zip = temp.path().join("escape-link.zip");
    write_raw_single_entry_zip(&link_zip, "bin/bad", b"../../outside", S_IFLNK | LINK_MODE, false);
    let err = super::extract_zip(&super::ExtractZipOptions {
        archive: &link_zip,
        out: &temp.path().join("out-link"),
        strip_prefix: "",
    })
    .unwrap_err();
    assert!(format!("{err:#}").contains("escapes the output directory"));
}

#[test]
fn extract_zip_rejects_corrupted_crc32_and_symlink_parent() {
    let temp = TempDir::new();

    // Corrupt a byte of stored payload after writing a valid ZIP so CRC32 check fails.
    let bad_crc_zip = temp.path().join("bad-crc.zip");
    write_raw_single_entry_zip(&bad_crc_zip, "bin/data.txt", b"original-payload", S_IFREG | 0o644, false);
    let mut bytes = fs::read(&bad_crc_zip).unwrap();
    let needle = b"original-payload";
    let pos = bytes.windows(needle.len()).position(|window| window == needle).unwrap();
    bytes[pos] = b'X';
    fs::write(&bad_crc_zip, bytes).unwrap();
    let err = super::extract_zip(&super::ExtractZipOptions {
        archive: &bad_crc_zip,
        out: &temp.path().join("out-crc"),
        strip_prefix: "",
    })
    .unwrap_err();
    assert!(format!("{err:#}").contains("CRC32 mismatch"));

    #[cfg(unix)]
    {
        let outside = temp.path().join("outside");
        fs::create_dir_all(&outside).unwrap();
        let out = temp.path().join("out-symlink-parent");
        fs::create_dir_all(&out).unwrap();
        std::os::unix::fs::symlink(&outside, out.join("bin")).unwrap();

        let zip_path = temp.path().join("through-symlink.zip");
        write_raw_single_entry_zip(&zip_path, "bin/escape.txt", b"nope", S_IFREG | 0o644, false);
        let err = super::extract_zip(&super::ExtractZipOptions {
            archive: &zip_path,
            out: &out,
            strip_prefix: "",
        })
        .unwrap_err();
        assert!(format!("{err:#}").contains("refusing to extract through symbolic link"));
        assert!(!outside.join("escape.txt").exists());
    }
}
