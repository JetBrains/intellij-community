// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::path::{Path, PathBuf};

use serde_json::json;
use testkit::{TempDir, write_file};
use ziparchive::{PlannedZipEntry, S_IFREG, ZipEntryContent, list_zip_entries, read_zip_entry, write_planned_zip};

use super::run_json;

const ALL_SIX_PLATFORMS: &[(&str, &str)] = &[
    ("windows", "x64"),
    ("windows", "aarch64"),
    ("linux", "x64"),
    ("linux", "aarch64"),
    ("macos", "x64"),
    ("macos", "aarch64"),
];

fn create_platform_dirs(root: &Path, executable_name: &str) -> Vec<(&'static str, &'static str, PathBuf)> {
    let mut result = Vec::new();
    for &(os, arch) in ALL_SIX_PLATFORMS {
        let dir = root.join(format!("{os}_{arch}"));
        fs::create_dir_all(&dir).unwrap();
        write_file(dir.join("bin/idea.properties"), format!("# {os}-{arch}\n"));
        write_file(dir.join("lib/shared.txt"), "shared-content");
        write_file(dir.join("jbr/bin/java"), "runtime");
        write_file(dir.join("help/ref.pdf"), "help");
        match os {
            "windows" => {
                write_file(dir.join(format!("bin/{executable_name}.bat")), "@echo off\n");
                write_file(dir.join(format!("bin/{executable_name}64.exe")), "mz");
                write_file(dir.join(format!("bin/{executable_name}64.exe.vmoptions")), "-Xmx1g\n");
                write_file(dir.join("bin/fsnotifier.exe"), format!("win-fsnotifier-{arch}"));
                write_file(dir.join("bin/repair.exe"), "repair");
            }
            "linux" => {
                write_file(dir.join(format!("bin/{executable_name}.sh")), "#!/bin/sh\n");
                write_file(dir.join(format!("bin/{executable_name}64.vmoptions")), "-Xmx1g\n");
                write_file(dir.join(format!("bin/{executable_name}.svg")), "<svg>linux</svg>");
                write_file(dir.join("bin/fsnotifier"), format!("linux-fsnotifier-{arch}"));
            }
            "macos" => {
                write_file(dir.join(format!("bin/{executable_name}.vmoptions")), "-Xmx1g\n");
                write_file(dir.join("bin/fsnotifier"), format!("mac-fsnotifier-{arch}"));
                write_file(dir.join("MacOS/launcher"), "mac-launcher");
            }
            _ => unreachable!(),
        }
        result.push((os, arch, dir));
    }
    result
}

fn read_zip_contents_and_modes(zip_path: &Path) -> BTreeMap<String, (Vec<u8>, u32)> {
    let entries = list_zip_entries(zip_path).unwrap();
    let mut file = File::open(zip_path).unwrap();
    let mut map = BTreeMap::new();
    for entry in entries {
        let bytes = read_zip_entry(&mut file, zip_path, &entry).unwrap();
        map.insert(entry.name, (bytes, entry.unix_mode));
    }
    map
}

fn write_test_jar(dir: &Path, name: &str, entries: &[(&str, &[u8])]) -> PathBuf {
    let jar_path = dir.join(name);
    let entry_dir = dir.join(format!("{name}-entries"));
    fs::create_dir_all(&entry_dir).unwrap();
    let mut planned = Vec::with_capacity(entries.len());
    for (idx, &(entry_name, bytes)) in entries.iter().enumerate() {
        let file = entry_dir.join(format!("e-{idx}.bin"));
        fs::write(&file, bytes).unwrap();
        planned.push(PlannedZipEntry {
            archive_name: entry_name.to_owned(),
            content: ZipEntryContent::File(file),
            unix_mode: S_IFREG | 0o644,
            size_hint: bytes.len() as u64,
        });
    }
    write_planned_zip(&planned, 1_700_000_000, 0, &jar_path).unwrap();
    jar_path
}

#[test]
fn cross_platform_zip_assembles_six_platforms_with_globs_extra_files_and_product_info() {
    let temp = TempDir::new();
    let platforms = create_platform_dirs(temp.path(), "demo");

    let dist_all = temp.path().join("dist.all");
    write_file(dist_all.join("bin/idea.properties"), "ignored-dist-all-props");
    write_file(dist_all.join("bin/demo.svg"), "<svg>dist-all</svg>");
    write_file(dist_all.join("license/LICENSE.txt"), "Apache-2.0");

    let plugins_dir = temp.path().join("cross-plugins");
    write_file(plugins_dir.join("my-plugin/lib/plugin.jar"), "cross-plugin-jar");
    write_file(plugins_dir.join("my-plugin/bin/helper"), "#!/bin/sh\n");

    // Per-OS copy of my-plugin should be skipped because crossPlatformPluginsDir provides it.
    for (_, _, dir) in &platforms {
        write_file(dir.join("plugins/my-plugin/lib/plugin.jar"), "per-os-should-be-skipped");
    }

    let deps_file = temp.path().join("dependencies.txt");
    write_file(&deps_file, "jdkBuild=21\n");

    let spec_path = temp.path().join("spec.json");
    let platform_specs: Vec<_> = platforms
        .iter()
        .map(|(os, arch, dir)| json!({ "os": os, "arch": arch, "dir": dir }))
        .collect();
    let product_info = json!({ "name": "Demo", "version": "2026.1" }).to_string();
    fs::write(
        &spec_path,
        json!({
            "distAllDir": dist_all,
            "platforms": platform_specs,
            "crossPlatformPluginsDir": plugins_dir,
            "extraFiles": [
                { "archiveName": "dependencies.txt", "sourceFile": deps_file },
                { "archiveName": "lib/inline.txt", "content": "inline-data" },
                { "archiveName": "lib/shared.txt", "content": "should-be-skipped", "skipIfPresent": true }
            ],
            "productInfoJson": product_info,
            "executableName": "demo",
            "productCode": "DM",
            "fullProductName": "Demo IDE",
            "distExecutableGlobs": ["bin/fsnotifier"],
            "pluginExecutableGlobs": ["plugins/my-plugin/bin/*"],
            "compressionLevel": 6,
            "mtime": 1_700_000_000
        })
        .to_string(),
    )
    .unwrap();

    let out = temp.path().join("demo-cross.zip");
    let (code, report, stderr) = run_json(&[
        "cross-platform-zip".to_owned(),
        format!("--spec={}", spec_path.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr} report={report}");
    assert_eq!(report["ok"], true);
    assert_eq!(report["command"], "cross-platform-zip");

    let zip_entries = read_zip_contents_and_modes(&out);
    assert_eq!(zip_entries["bin/demo.bat"].0, b"@echo off\n");
    assert_eq!(zip_entries["bin/demo.sh"].0, b"#!/bin/sh\n");
    assert_eq!(zip_entries["bin/demo.sh"].1 & 0o777, 0o755);
    assert_eq!(zip_entries["bin/demo.svg"].0, b"<svg>dist-all</svg>");
    assert_eq!(zip_entries["bin/win/idea.properties"].0, b"# windows-x64\n");
    assert_eq!(zip_entries["bin/mac/idea.properties"].0, b"# macos-aarch64\n");
    assert_eq!(zip_entries["bin/linux/idea.properties"].0, b"# linux-x64\n");
    assert_eq!(zip_entries["bin/linux/amd64/fsnotifier"].1 & 0o777, 0o755);
    assert_eq!(zip_entries["bin/mac/aarch64/fsnotifier"].1 & 0o777, 0o755);
    assert_eq!(zip_entries["bin/win/amd64/fsnotifier.exe"].1 & 0o777, 0o644);
    assert_eq!(zip_entries["plugins/my-plugin/lib/plugin.jar"].0, b"cross-plugin-jar");
    assert_eq!(zip_entries["plugins/my-plugin/bin/helper"].1 & 0o777, 0o755);
    assert_eq!(zip_entries["license/LICENSE.txt"].0, b"Apache-2.0");
    assert_eq!(zip_entries["lib/shared.txt"].0, b"shared-content");
    assert_eq!(zip_entries["lib/inline.txt"].0, b"inline-data");
    assert_eq!(zip_entries["dependencies.txt"].0, b"jdkBuild=21\n");
    assert_eq!(zip_entries["product-info.json"].0, product_info.as_bytes());

    assert!(!zip_entries.contains_key("jbr/bin/java"));
    assert!(!zip_entries.contains_key("help/ref.pdf"));
    assert!(!zip_entries.contains_key("MacOS/launcher"));
    assert!(!zip_entries.contains_key("bin/idea.properties"));
    assert!(!zip_entries.contains_key("bin/win/amd64/demo64.exe"));
    assert!(!zip_entries.contains_key("bin/win/amd64/repair.exe"));
}

#[test]
fn cross_platform_zip_handles_clion_non_conflicting_bin_dirs_and_rider_tools() {
    let temp = TempDir::new();
    let clion_platforms = create_platform_dirs(&temp.path().join("clion"), "clion");
    for (_, _, dir) in &clion_platforms {
        write_file(dir.join("bin/cmake/share/common.cmake"), "same-cmake-file");
    }
    let clion_spec = temp.path().join("clion-spec.json");
    let clion_out = temp.path().join("clion.zip");
    fs::write(
        &clion_spec,
        json!({
            "platforms": clion_platforms.iter().map(|(os, arch, dir)| json!({ "os": os, "arch": arch, "dir": dir })).collect::<Vec<_>>(),
            "executableName": "clion",
            "productCode": "CL",
            "mtime": 1_700_000_000
        })
        .to_string(),
    )
    .unwrap();
    let (code, report, stderr) = run_json(&[
        "cross-platform-zip".to_owned(),
        format!("--spec={}", clion_spec.display()),
        format!("--out={}", clion_out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr} report={report}");
    let clion_entries = read_zip_contents_and_modes(&clion_out);
    assert_eq!(clion_entries["bin/cmake/share/common.cmake"].0, b"same-cmake-file");
    assert!(!clion_entries.contains_key("bin/linux/amd64/cmake/share/common.cmake"));

    let rider_platforms = create_platform_dirs(&temp.path().join("rider"), "rider");
    for (os, arch, dir) in &rider_platforms {
        write_file(dir.join("tools/rider-tool.bin"), format!("tool-{os}-{arch}"));
    }
    let rider_spec = temp.path().join("rider-spec.json");
    let rider_out = temp.path().join("rider.zip");
    fs::write(
        &rider_spec,
        json!({
            "platforms": rider_platforms.iter().map(|(os, arch, dir)| json!({ "os": os, "arch": arch, "dir": dir })).collect::<Vec<_>>(),
            "executableName": "rider",
            "productCode": "RD",
            "fullProductName": "JetBrains Rider",
            "mtime": 1_700_000_000
        })
        .to_string(),
    )
    .unwrap();
    let (code, report, stderr) = run_json(&[
        "cross-platform-zip".to_owned(),
        format!("--spec={}", rider_spec.display()),
        format!("--out={}", rider_out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr} report={report}");
    let rider_entries = read_zip_contents_and_modes(&rider_out);
    assert_eq!(rider_entries["tools/rider-tool.bin"].0, b"tool-windows-x64");
}

#[test]
fn cross_platform_zip_canonicalizes_shared_natives_and_dedups_signed_jars() {
    let temp = TempDir::new();
    let platforms = create_platform_dirs(temp.path(), "demo");
    let macho_header = [0xCF_u8, 0xFA, 0xED, 0xFE, 0, 0, 0, 0];

    for (os, arch, dir) in &platforms {
        write_file(dir.join("lib/native/foo.dll"), format!("dll-{os}-{arch}"));
        let mut mac_bytes = macho_header.to_vec();
        mac_bytes.extend_from_slice(format!("-{os}-{arch}").as_bytes());
        write_file(dir.join("lib/native/libbar.dylib"), &mac_bytes);
        write_file(dir.join("lib/native/libbaz.so"), format!("so-{os}-{arch}"));

        let jar_src = write_test_jar(
            &temp.path().join(format!("jar-{os}-{arch}")),
            "signed.jar",
            &[
                ("org/example/Main.class", b"same-class"),
                ("META-INF/native/libjansi.jnilib", format!("signed-{os}-{arch}").as_bytes()),
                ("__index__", format!("idx-{os}-{arch}").as_bytes()),
            ],
        );
        let dest = dir.join("lib/signed.jar");
        fs::create_dir_all(dest.parent().unwrap()).unwrap();
        fs::copy(&jar_src, &dest).unwrap();
    }

    let spec_path = temp.path().join("spec.json");
    let out = temp.path().join("canonical.zip");
    fs::write(
        &spec_path,
        json!({
            "platforms": platforms.iter().map(|(os, arch, dir)| json!({ "os": os, "arch": arch, "dir": dir })).collect::<Vec<_>>(),
            "executableName": "demo",
            "canonicalizeSharedNativeFiles": true,
            "mtime": 1_700_000_000
        })
        .to_string(),
    )
    .unwrap();

    let (code, report, stderr) = run_json(&[
        "cross-platform-zip".to_owned(),
        format!("--spec={}", spec_path.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr} report={report}");

    let zip_entries = read_zip_contents_and_modes(&out);
    assert_eq!(zip_entries["lib/native/foo.dll"].0, b"dll-windows-x64");
    assert_eq!(zip_entries["lib/native/libbaz.so"].0, b"so-linux-x64");
    assert!(zip_entries["lib/native/libbar.dylib"].0.ends_with(b"-macos-aarch64"));
    assert!(zip_entries.contains_key("lib/signed.jar"));
}

#[test]
fn cross_platform_zip_rejects_conflicting_files_and_invalid_cli_options() {
    let temp = TempDir::new();
    let platforms = create_platform_dirs(temp.path(), "demo");
    write_file(platforms[0].2.join("lib/conflict.txt"), "windows-version");
    write_file(platforms[2].2.join("lib/conflict.txt"), "linux-version");

    let spec_path = temp.path().join("conflict-spec.json");
    let out = temp.path().join("conflict.zip");
    fs::write(
        &spec_path,
        json!({
            "platforms": platforms.iter().map(|(os, arch, dir)| json!({ "os": os, "arch": arch, "dir": dir })).collect::<Vec<_>>(),
            "executableName": "demo",
            "mtime": 1_700_000_000
        })
        .to_string(),
    )
    .unwrap();

    let (code, report, _) = run_json(&[
        "cross-platform-zip".to_owned(),
        format!("--spec={}", spec_path.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(report["ok"], false);
    assert!(report["error"].as_str().unwrap().contains("lib/conflict.txt"));

    let (code, report, _) = run_json(&["cross-platform-zip".to_owned(), "--format=json".to_owned()]);
    assert_eq!(code, 1);
    assert_eq!(report["ok"], false);
    assert!(report["error"].as_str().unwrap().contains("--spec"));
}
