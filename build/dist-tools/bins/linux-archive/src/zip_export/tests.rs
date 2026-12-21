// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::Path;

use component::layout::{CORE_CLASSPATH_FILE, FINGERPRINT_FILE, LOCAL_LAYOUT_VERSION, LocalLayout, LocalLayoutFile};
use testkit::{TempDir, write_file};
use ziparchive::read_central_directory;

use super::{ZipArchiveOptions, check_zip_archive, mac_zip_root, write_zip_archive};
use crate::tar_export::ArchiveSource;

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
        source: ArchiveSource::Export {
            export: &export,
            layout: &layout,
        },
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
        source: ArchiveSource::Export {
            export: &export,
            layout: &layout,
        },
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: Some(&pi_no_jbr),
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out_no_jbr,
    };
    write_zip_archive(&opts_no_jbr).unwrap();
    check_zip_archive(&opts_no_jbr).unwrap();
    let cd = read_central_directory(&out_no_jbr).unwrap();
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
        source: ArchiveSource::Export {
            export: &export,
            layout: &layout,
        },
        root: &root,
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out,
    };
    write_zip_archive(&opts).unwrap();
    check_zip_archive(&opts).unwrap();

    let cd: std::collections::BTreeMap<String, u32> = read_central_directory(&out).unwrap().into_iter().collect();
    assert_eq!(cd.get("GoLand 2027.1 EAP.app/Contents/MacOS/goland"), Some(&(0o100_755)));
    assert_eq!(cd.get("GoLand 2027.1 EAP.app/Contents/Info.plist"), Some(&(0o100_644)));
    #[cfg(unix)]
    assert_eq!(cd.get("GoLand 2027.1 EAP.app/Contents/MacOS/goland-link"), Some(&(0o120_777)));
}

#[test]
fn resolved_layout_zip_matches_windows_and_macos_archives() {
    let temp = TempDir::new();
    let src = temp.path().join("src");
    write_file(src.join("goland64.exe"), "MZ-launcher");
    write_file(src.join("goland64.exe.vmoptions"), "-Xmx2g\r\n");
    write_file(src.join("java.exe"), "MZ-java");
    write_file(
        src.join("product-info.json"),
        r#"{"launch":[{"launcherPath":"bin/goland64.exe","javaExecutablePath":"jbr/bin/java.exe","vmOptionsFilePath":"bin/goland64.exe.vmoptions"}]}"#,
    );
    write_file(src.join("fingerprint.txt"), "v5:dev-only");

    let resolved = component::layout::ResolvedLayout {
        version: component::layout::RESOLVED_LAYOUT_VERSION,
        home_prefix: String::new(),
        entries: vec![
            component::layout::ResolvedLayoutEntry::File {
                path: "bin/goland64.exe".to_owned(),
                source: src.join("goland64.exe").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            component::layout::ResolvedLayoutEntry::File {
                path: "bin/goland64.exe.vmoptions".to_owned(),
                source: src.join("goland64.exe.vmoptions").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            component::layout::ResolvedLayoutEntry::File {
                path: "jbr/bin/java.exe".to_owned(),
                source: src.join("java.exe").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            component::layout::ResolvedLayoutEntry::File {
                path: "product-info.json".to_owned(),
                source: src.join("product-info.json").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            component::layout::ResolvedLayoutEntry::File {
                path: FINGERPRINT_FILE.to_owned(),
                source: src.join("fingerprint.txt").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: true,
            },
        ],
    };
    let resolved_path = temp.path().join("win.resolved-layout.json");
    write_file(&resolved_path, serde_json::to_string(&resolved).unwrap());

    let out = temp.path().join("goland.win.zip");
    let opts = ZipArchiveOptions {
        source: ArchiveSource::ResolvedLayout(&resolved_path),
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out,
    };
    write_zip_archive(&opts).unwrap();
    check_zip_archive(&opts).unwrap();
    let cd = read_central_directory(&out).unwrap();
    let names: Vec<&str> = cd.iter().map(|(name, _)| name.as_str()).collect();
    assert_eq!(
        names,
        vec![
            "bin/goland64.exe",
            "bin/goland64.exe.vmoptions",
            "jbr/bin/java.exe",
            "product-info.json"
        ]
    );
}

#[test]
fn macos_zip_rejects_unexpected_root_entries_in_contents() {
    let temp = TempDir::new();
    let export = temp.path().join("mac.dist");
    let contents = export.join("Contents");
    write_file(contents.join("Info.plist"), "<plist/>");
    write_file(contents.join("NOTICE.txt"), "notice");
    write_file(contents.join("Resources/LICENSE.txt"), "license");
    write_file(contents.join("Resources/product-info.json"), r#"{"launch":[]}"#);

    let layout = temp.path().join("launch/Contents/local-layout.json");
    write_layout(
        &layout,
        vec![
            file_entry("Info.plist", false, Some(0o644)),
            file_entry("NOTICE.txt", false, Some(0o644)),
            file_entry("Resources/LICENSE.txt", false, Some(0o644)),
            file_entry("Resources/product-info.json", false, Some(0o644)),
        ],
        vec![],
    );

    let out = temp.path().join("idea.mac.zip");
    let opts = ZipArchiveOptions {
        source: ArchiveSource::Export {
            export: &export,
            layout: &layout,
        },
        root: "IntelliJ IDEA.app/Contents",
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &out,
    };
    let error = write_zip_archive(&opts).unwrap_err();
    let message = format!("{error:#}");
    assert!(
        message.contains("Only Info.plist is allowed in Contents/"),
        "unexpected error: {message}"
    );
    assert!(message.contains("NOTICE.txt"), "unexpected error: {message}");

    let resolved = component::layout::ResolvedLayout {
        version: component::layout::RESOLVED_LAYOUT_VERSION,
        home_prefix: "Contents".to_owned(),
        entries: vec![
            component::layout::ResolvedLayoutEntry::File {
                path: "Info.plist".to_owned(),
                source: contents.join("Info.plist").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            component::layout::ResolvedLayoutEntry::File {
                path: "NOTICE.txt".to_owned(),
                source: contents.join("NOTICE.txt").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            component::layout::ResolvedLayoutEntry::File {
                path: "Resources/product-info.json".to_owned(),
                source: contents.join("Resources/product-info.json").to_string_lossy().into_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
        ],
    };
    let resolved_path = temp.path().join("mac.resolved-layout.json");
    write_file(&resolved_path, serde_json::to_string(&resolved).unwrap());
    let resolved_opts = ZipArchiveOptions {
        source: ArchiveSource::ResolvedLayout(&resolved_path),
        ..opts
    };
    let resolved_error = write_zip_archive(&resolved_opts).unwrap_err();
    let resolved_message = format!("{resolved_error:#}");
    assert!(
        resolved_message.contains("Only Info.plist is allowed in Contents/"),
        "unexpected error: {resolved_message}"
    );
    assert!(resolved_message.contains("NOTICE.txt"), "unexpected error: {resolved_message}");
}
