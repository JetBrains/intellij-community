// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::{Path, PathBuf};

use component::layout::{LocalLayout, ResolvedLayout, ResolvedLayoutEntry};
use testkit::{TempDir, permission_bits, read_text, require_absent, require_error, set_mode, write_file};

use crate::home::{CopyJob, ExportLinks, Metadata, plan_home, plan_resolved_home};
use crate::test_support::{directory, link, runfile, write_export};

#[test]
fn the_plan_takes_the_modes_of_the_layout() {
    let temporary = TempDir::new();
    let export = temporary.path().join("export");
    let layout = write_export(&export);
    let plan = plan_home(&export, &layout, Metadata::Copy, ExportLinks::Written).unwrap();
    assert_eq!(
        plan.files,
        [
            CopyJob {
                path: "bin/idea".to_owned(),
                mode: 0o755
            },
            CopyJob {
                path: "bin/idea.vmoptions".to_owned(),
                mode: 0o644
            },
            CopyJob {
                path: "fingerprint.txt".to_owned(),
                mode: 0o644
            },
            CopyJob {
                path: "lib/app.jar".to_owned(),
                mode: 0o644
            },
            CopyJob {
                path: "plugins/x/bin/tool".to_owned(),
                mode: 0o750
            },
        ]
    );
    assert_eq!(plan.links, [("bin/app.jar".to_owned(), "../lib/app.jar".to_owned())]);
    let directories: Vec<(&str, u32)> = plan.directories.iter().map(|(path, mode)| (path.as_str(), *mode)).collect();
    assert_eq!(
        directories,
        [
            ("bin", 0o755),
            ("lib", 0o755),
            ("plugins", 0o755),
            ("plugins/x", 0o755),
            ("plugins/x/bin", 0o755),
            ("plugins/x/empty", 0o700)
        ]
    );
}

#[test]
fn the_plan_refuses_an_export_that_differs_from_the_layout() {
    let temporary = TempDir::new();
    let export = temporary.path().join("export");
    let mut layout = write_export(&export);

    layout.files.push(runfile("lib/missing.jar", false, None));
    require_error(
        plan_home(&export, &layout, Metadata::Copy, ExportLinks::Written),
        "does not have 1 path(s) of the layout: lib/missing.jar",
    );
    layout.files.pop();

    write_file(export.join("lib/extra.jar"), "extra");
    require_error(
        plan_home(&export, &layout, Metadata::Copy, ExportLinks::Written),
        "the export has lib/extra.jar, and the layout does not state it",
    );
    fs::remove_file(export.join("lib/extra.jar")).unwrap();

    layout.files.retain(|file| file.path != "bin/app.jar");
    layout.files.push(runfile("bin/app.jar", false, None));
    require_error(
        plan_home(&export, &layout, Metadata::Copy, ExportLinks::Written),
        "the export has the link bin/app.jar, and the layout states no link there",
    );
}

#[test]
fn staged_plan_keeps_a_directory_symlink_staged_as_a_directory() {
    let temporary = TempDir::new();
    let export = temporary.path().join("export");
    let mut layout = write_export(&export);
    write_file(export.join("plugins/x/framework/nested/lib.dylib"), "dylib");
    layout.files.push(link("plugins/x/framework", "./real.app/Contents/framework"));

    let plan = plan_home(&export, &layout, Metadata::LeaveOutDev, ExportLinks::Staged).unwrap();
    assert_eq!(
        plan.links,
        [
            ("bin/app.jar".to_owned(), "../lib/app.jar".to_owned()),
            ("plugins/x/framework".to_owned(), "./real.app/Contents/framework".to_owned()),
        ]
    );
    assert!(plan.directories.iter().all(|(path, _)| !path.starts_with("plugins/x/framework")));
    assert!(plan.files.iter().all(|job| !job.path.starts_with("plugins/x/framework")));

    require_error(
        plan_home(&export, &layout, Metadata::LeaveOutDev, ExportLinks::Written),
        "the layout states plugins/x/framework as no directory, and the export has a directory",
    );

    layout.files.retain(|file| file.path != "plugins/x/framework");
    layout.files.push(runfile("plugins/x/framework", false, None));
    require_error(
        plan_home(&export, &layout, Metadata::LeaveOutDev, ExportLinks::Staged),
        "the layout states plugins/x/framework as no directory, and the export has a directory",
    );
}

#[test]
fn staged_plan_keeps_empty_directories_omitted_by_sandbox_staging() {
    let temporary = TempDir::new();
    let export = temporary.path().join("export");
    let mut layout = write_export(&export);
    layout
        .files
        .push(directory("plugins/remdev-plugin/quiche-native/win32-aarch64", 0o755));

    let plan = plan_home(&export, &layout, Metadata::LeaveOutDev, ExportLinks::Staged).unwrap();
    let directories: Vec<(&str, u32)> = plan.directories.iter().map(|(path, mode)| (path.as_str(), *mode)).collect();
    assert!(directories.contains(&("plugins", 0o755)));
    assert!(directories.contains(&("plugins/remdev-plugin", 0o755)));
    assert!(directories.contains(&("plugins/remdev-plugin/quiche-native", 0o755)));
    assert!(directories.contains(&("plugins/remdev-plugin/quiche-native/win32-aarch64", 0o755)));

    require_error(
        plan_home(&export, &layout, Metadata::LeaveOutDev, ExportLinks::Written),
        "does not have 1 path(s) of the layout: plugins/remdev-plugin/quiche-native/win32-aarch64",
    );
}

/// An export of a distribution target and the layout file of its local launch, as Bazel writes them. The layout states
/// the three metadata files that the composer writes.
fn write_dist(directory: &Path, macos: bool) -> (PathBuf, PathBuf) {
    let prefix = if macos { "Contents" } else { "" };
    let dist = directory.join("light.dist");
    let export_home = if macos { dist.join(prefix) } else { dist.clone() };
    let mut layout: LocalLayout = write_export(&export_home);
    for (path, text) in [
        ("core-classpath.txt", "lib/app.jar\n"),
        ("plugins/plugin-classpath.txt", "classpath"),
    ] {
        write_file(export_home.join(path), text);
        set_mode(export_home.join(path), 0o555);
        layout.metadata.push(path.to_owned());
    }
    let metadata = directory.join("light_launch.metadata");
    let layout_file = if macos { metadata.join(prefix) } else { metadata }.join("local-layout.json");
    write_file(&layout_file, serde_json::to_string(&layout).unwrap());
    (dist, layout_file)
}

fn stage_home(dist: &Path, layout_file: &Path, out: &Path) -> anyhow::Result<()> {
    crate::home::stage_home(dist, layout_file, out)
}

/// The home of an installer has the modes and the links of the layout, and no dev metadata. A macOS export keeps its
/// `Contents` on each host.
#[test]
fn stage_home_copies_the_export_without_the_dev_metadata() {
    for macos in [true, false] {
        let temporary = TempDir::new();
        let (dist, layout_file) = write_dist(temporary.path(), macos);
        let out = temporary.path().join("out");
        stage_home(&dist, &layout_file, &out).unwrap();
        let home = if macos { out.join("Contents") } else { out.clone() };
        let mut names: Vec<String> = fs::read_dir(&out)
            .unwrap()
            .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
            .collect();
        names.sort();
        let expected: &[&str] = if macos { &["Contents"] } else { &["bin", "lib", "plugins"] };
        assert_eq!(names, expected, "macos={macos}");
        require_absent(home.join("core-classpath.txt"));
        require_absent(home.join("fingerprint.txt"));
        assert_eq!(read_text(home.join("plugins/plugin-classpath.txt")), "classpath");
        assert_eq!(read_text(home.join("bin/app.jar")), "jar");
        assert_eq!(fs::read_link(home.join("bin/app.jar")).unwrap(), Path::new("../lib/app.jar"));
        if cfg!(unix) {
            let mode = |path: &str| permission_bits(&fs::symlink_metadata(home.join(path)).unwrap());
            assert_eq!(mode("bin/idea"), 0o755);
            assert_eq!(mode("lib/app.jar"), 0o644);
            assert_eq!(mode("plugins/plugin-classpath.txt"), 0o644);
            assert_eq!(mode("plugins/x/bin/tool"), 0o750);
            assert_eq!(mode("plugins/x/empty"), 0o700);
            assert_eq!(permission_bits(&fs::metadata(&home).unwrap()), 0o755);
        }
    }
}

/// A macOS layout needs the export root with only `Contents`, and the layout of another platform an export root
/// without it. A refused export leaves no output directory.
#[test]
fn stage_home_refuses_an_export_of_another_platform_than_the_layout() {
    let temporary = TempDir::new();
    let (macos_dist, macos_layout) = write_dist(&temporary.path().join("macos"), true);
    let (linux_dist, linux_layout) = write_dist(&temporary.path().join("linux"), false);
    require_error(
        stage_home(&linux_dist, &macos_layout, &temporary.path().join("out1")),
        "not only Contents",
    );
    require_error(
        stage_home(&macos_dist, &linux_layout, &temporary.path().join("out2")),
        "holds only Contents, so it is a macOS export, and the layout is not a macOS layout",
    );
    require_error(
        stage_home(&macos_dist.join("Contents"), &macos_layout, &temporary.path().join("out3")),
        "not only Contents",
    );
    for out in ["out1", "out2", "out3"] {
        require_absent(temporary.path().join(out));
    }
}

#[test]
fn plan_resolved_home_omits_dev_metadata() {
    let layout = ResolvedLayout {
        version: 1,
        home_prefix: String::new(),
        entries: vec![
            ResolvedLayoutEntry::File {
                path: "lib/app.jar".to_owned(),
                source: "bazel-out/app.jar".to_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: false,
            },
            ResolvedLayoutEntry::File {
                path: "core-classpath.txt".to_owned(),
                source: "bazel-out/core-classpath.txt".to_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: true,
            },
            ResolvedLayoutEntry::File {
                path: "fingerprint.txt".to_owned(),
                source: "bazel-out/fingerprint.txt".to_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: true,
            },
            ResolvedLayoutEntry::File {
                path: "plugins/plugin-classpath.txt".to_owned(),
                source: "bazel-out/plugin-classpath.txt".to_owned(),
                mode: 0o644,
                executable: false,
                hash: None,
                metadata: true,
            },
        ],
    };

    let plan = plan_resolved_home(&layout, Metadata::LeaveOutDev).unwrap();
    let file_paths: Vec<&str> = plan.files.iter().map(|job| job.path.as_str()).collect();
    assert_eq!(file_paths, ["lib/app.jar", "plugins/plugin-classpath.txt"]);
    let dirs: Vec<&str> = plan.directories.iter().map(|(path, _)| path.as_str()).collect();
    assert_eq!(dirs, ["lib", "plugins"]);
}
