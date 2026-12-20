// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::Path;

use component::layout::{CORE_CLASSPATH_FILE, FINGERPRINT_FILE, LOCAL_LAYOUT_VERSION, LocalLayout, LocalLayoutFile};
use testkit::{TempDir, write_file};

use super::{
    DirectoryZipOptions, SpecZipOptions, ZipArchiveOptions, check_zip_archive, is_already_compressed_extension, mac_zip_root,
    unix_to_dos_datetime, write_directory_zip, write_spec_zip, write_zip_archive,
};

const PINNED_MTIME: u64 = 1_704_067_200; // 2024-01-01T00:00:00Z

fn file_entry(path: &str, executable: bool, mode: Option<u32>) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        runfile: Some(format!("_main/{path}")),
        symlink_target: None,
        executable,
        mode,
        hash: None,
        kind: None,
    }
}

#[cfg(unix)]
fn link_entry(path: &str, target: &str) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        runfile: None,
        symlink_target: Some(target.to_owned()),
        executable: false,
        mode: None,
        hash: None,
        kind: None,
    }
}

fn write_layout(path: &Path, files: Vec<LocalLayoutFile>, metadata: Vec<String>) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let layout = LocalLayout {
        version: LOCAL_LAYOUT_VERSION,
        files,
        metadata,
    };
    fs::write(path, serde_json::to_string_pretty(&layout).unwrap()).unwrap();
}

#[test]
fn windows_zip_with_and_without_runtime_is_deterministic_and_validated() {
    let temp = TempDir::new();
    let export = temp.path().join("win.dist");
    write_file(export.join("bin/goland64.exe"), "MZ-launcher-bytes-repeated-repeated-repeated");
    write_file(export.join("bin/goland64.exe.vmoptions"), "-Xmx2g\r\n");
    write_file(export.join("jbr/bin/java.exe"), "MZ-java-bytes");
    write_file(export.join("jbr/lib/extra.txt"), "exclude-me");
    write_file(export.join("lib/app.jar"), "PK-jar-content");
    write_file(
        export.join("product-info.json"),
        r#"{"launch":[{"launcherPath":"bin/goland64.exe","javaExecutablePath":"jbr/bin/java.exe","vmOptionsFilePath":"bin/goland64.exe.vmoptions"}]}"#,
    );
    write_file(export.join(CORE_CLASSPATH_FILE), "dev-only");
    write_file(export.join(FINGERPRINT_FILE), "dev-only");

    let layout = temp.path().join("launch/local-layout.json");
    write_layout(
        &layout,
        vec![
            file_entry("bin/goland64.exe", false, None),
            file_entry("bin/goland64.exe.vmoptions", false, None),
            file_entry("jbr/bin/java.exe", false, None),
            file_entry("jbr/lib/extra.txt", false, None),
            file_entry("lib/app.jar", false, None),
            file_entry("product-info.json", false, None),
        ],
        vec![CORE_CLASSPATH_FILE.to_owned(), FINGERPRINT_FILE.to_owned()],
    );

    let out_with_jbr = temp.path().join("goland.win.zip");
    let opts_with_jbr = ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &["lib/extra.txt".to_owned()],
        compression_level: 6,
        out: &out_with_jbr,
    };
    write_zip_archive(&opts_with_jbr).unwrap();
    check_zip_archive(&opts_with_jbr).unwrap();

    // Deterministic output on a second run.
    let out_second = temp.path().join("goland.win.second.zip");
    write_zip_archive(&ZipArchiveOptions {
        out: &out_second,
        ..opts_with_jbr
    })
    .unwrap();
    assert_eq!(fs::read(&out_with_jbr).unwrap(), fs::read(&out_second).unwrap());

    // Without runtime: omits jbr/** and swaps product-info.json.
    let pi_no_jbr = temp.path().join("product-info-no-jbr.json");
    write_file(
        &pi_no_jbr,
        r#"{"launch":[{"launcherPath":"bin/goland64.exe","vmOptionsFilePath":"bin/goland64.exe.vmoptions"}]}"#,
    );
    let out_no_jbr = temp.path().join("goland-no-jbr.win.zip");
    let opts_no_jbr = ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: Some(&pi_no_jbr),
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out_no_jbr,
    };
    write_zip_archive(&opts_no_jbr).unwrap();
    check_zip_archive(&opts_no_jbr).unwrap();
    let cd = super::read_central_directory(&out_no_jbr).unwrap();
    let names: Vec<&str> = cd.iter().map(|(name, _)| name.as_str()).collect();
    assert!(!names.iter().any(|name| name.starts_with("jbr/")));
    assert!(!names.contains(&CORE_CLASSPATH_FILE));
    assert!(names.contains(&"product-info.json"));
}

#[test]
fn macos_zip_preserves_app_root_modes_symlinks_and_without_runtime() {
    let temp = TempDir::new();
    let app_info = temp.path().join("GoLandApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="GO-__BUILD__" date="__BUILD_DATE__"/>
  <names product="GoLand" script="goland"/>
</component>"#,
    );
    let root = mac_zip_root(&app_info, PINNED_MTIME.cast_signed()).unwrap();
    assert_eq!(root, "GoLand 2027.1 EAP.app/Contents");

    let export = temp.path().join("mac.dist");
    let contents = export.join("Contents");
    write_file(contents.join("Info.plist"), "<plist/>");
    write_file(contents.join("MacOS/goland"), "macho-launcher");
    write_file(contents.join("bin/goland.vmoptions"), "-Xmx2g\n");
    write_file(contents.join("jbr/Contents/Home/bin/java"), "macho-java");
    write_file(
        contents.join("Resources/product-info.json"),
        r#"{"launch":[{"launcherPath":"../MacOS/goland","javaExecutablePath":"../jbr/Contents/Home/bin/java","vmOptionsFilePath":"../bin/goland.vmoptions"}]}"#,
    );
    #[cfg(unix)]
    std::os::unix::fs::symlink("goland", contents.join("MacOS/goland-link")).unwrap();

    let layout_files = vec![
        file_entry("Info.plist", false, Some(0o644)),
        file_entry("MacOS/goland", true, Some(0o755)),
        file_entry("bin/goland.vmoptions", false, Some(0o644)),
        file_entry("jbr/Contents/Home/bin/java", true, Some(0o755)),
        file_entry("Resources/product-info.json", false, Some(0o644)),
        #[cfg(unix)]
        link_entry("MacOS/goland-link", "goland"),
    ];

    let layout = temp.path().join("launch/Contents/local-layout.json");
    write_layout(&layout, layout_files, vec![]);

    let out = temp.path().join("goland.mac.zip");
    let opts = ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: &root,
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out,
    };
    write_zip_archive(&opts).unwrap();
    check_zip_archive(&opts).unwrap();

    let cd: std::collections::BTreeMap<String, u32> = super::read_central_directory(&out).unwrap().into_iter().collect();
    assert_eq!(cd.get("GoLand 2027.1 EAP.app/Contents/MacOS/goland"), Some(&(0o100_755)));
    assert_eq!(cd.get("GoLand 2027.1 EAP.app/Contents/Info.plist"), Some(&(0o100_644)));
    #[cfg(unix)]
    assert_eq!(cd.get("GoLand 2027.1 EAP.app/Contents/MacOS/goland-link"), Some(&(0o120_777)));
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
        ("bin/Bridge.framework/Bridge", super::S_IFREG | 0o755, b"macho-bridge-binary"),
        (
            "bin/Bridge.framework/Resources/Info.plist",
            super::S_IFREG | 0o644,
            b"<plist><key>CFBundleName</key><string>Bridge</string></plist>",
        ),
        (
            "bin/Bridge.framework/Versions/A/Bridge",
            super::S_IFREG | 0o755,
            b"macho-bridge-binary",
        ),
        (
            "bin/Bridge.framework/Versions/A/Resources/Info.plist",
            super::S_IFREG | 0o644,
            b"<plist><key>CFBundleName</key><string>Bridge</string></plist>",
        ),
        (
            "bin/Bridge.framework/Versions/Current/Bridge",
            super::S_IFREG | 0o755,
            b"macho-bridge-binary",
        ),
        (
            "bin/Bridge.framework/Versions/Current/Resources/Info.plist",
            super::S_IFREG | 0o644,
            b"<plist><key>CFBundleName</key><string>Bridge</string></plist>",
        ),
    ];

    assert_eq!(entries.len(), expected.len());
    assert!(
        entries.iter().all(|entry| entry.unix_mode & 0o170_000 == super::S_IFREG),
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

#[cfg(unix)]
#[test]
fn windows_zip_archive_rejects_unfiltered_symlinks_and_allows_excluded_runtime_symlinks() {
    use std::os::unix::fs::symlink;

    let temp = TempDir::new();
    let export = temp.path().join("win.dist");
    write_file(export.join("bin/app64.exe"), "MZ-launcher");
    write_file(export.join("product-info.json"), r#"{"launch":[{"launcherPath":"bin/app64.exe"}]}"#);
    symlink("app64.exe", export.join("bin/app-link.exe")).unwrap();
    write_file(export.join("jbr/bin/java.exe"), "MZ-java");
    symlink("java.exe", export.join("jbr/bin/java-link.exe")).unwrap();

    let layout = temp.path().join("launch/local-layout.json");
    write_layout(
        &layout,
        vec![
            file_entry("bin/app64.exe", false, None),
            link_entry("bin/app-link.exe", "app64.exe"),
            file_entry("jbr/bin/java.exe", false, None),
            link_entry("jbr/bin/java-link.exe", "java.exe"),
            file_entry("product-info.json", false, None),
        ],
        vec![],
    );

    let out = temp.path().join("app.win.zip");
    let opts = ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out,
    };

    let write_err = format!("{:#}", write_zip_archive(&opts).unwrap_err());
    assert!(write_err.contains("symbolic link"), "unexpected write error: {write_err}");
    assert!(write_err.contains("bin/app-link.exe"), "write error should name link: {write_err}");
    assert!(!out.exists());

    let check_err = format!("{:#}", check_zip_archive(&opts).unwrap_err());
    assert!(check_err.contains("symbolic link"), "unexpected check error: {check_err}");
    assert!(check_err.contains("bin/app-link.exe"), "check error should name link: {check_err}");

    // When the only symlink is under jbr/ and excluded by without_runtime, Windows zip succeeds.
    let export_jbr_only = temp.path().join("win-jbr-link.dist");
    write_file(export_jbr_only.join("bin/app64.exe"), "MZ-launcher");
    write_file(export_jbr_only.join("jbr/bin/java.exe"), "MZ-java");
    symlink("java.exe", export_jbr_only.join("jbr/bin/java-link.exe")).unwrap();
    write_file(
        export_jbr_only.join("product-info.json"),
        r#"{"launch":[{"launcherPath":"bin/app64.exe"}]}"#,
    );
    let layout_jbr_only = temp.path().join("launch-jbr-only/local-layout.json");
    write_layout(
        &layout_jbr_only,
        vec![
            file_entry("bin/app64.exe", false, None),
            file_entry("jbr/bin/java.exe", false, None),
            link_entry("jbr/bin/java-link.exe", "java.exe"),
            file_entry("product-info.json", false, None),
        ],
        vec![],
    );
    let pi_no_jbr = temp.path().join("product-info-no-jbr.json");
    write_file(&pi_no_jbr, r#"{"launch":[{"launcherPath":"bin/app64.exe"}]}"#);
    let out_no_jbr = temp.path().join("app-no-jbr.win.zip");
    let opts_no_jbr = ZipArchiveOptions {
        export: &export_jbr_only,
        layout: &layout_jbr_only,
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: Some(&pi_no_jbr),
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out_no_jbr,
    };
    write_zip_archive(&opts_no_jbr).unwrap();
    check_zip_archive(&opts_no_jbr).unwrap();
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
    assert_eq!(entries[0].unix_mode, super::S_IFREG | 0o644);
    assert_eq!(entries[1].unix_mode, super::S_IFREG | 0o755);
    assert_eq!(entries[2].unix_mode, super::S_IFLNK | 0o777);
    assert_eq!(entries[2].method, super::METHOD_STORED);
    assert_eq!(entries[3].unix_mode, super::S_IFREG | 0o644);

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
