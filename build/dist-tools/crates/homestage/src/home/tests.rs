// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;

use component::layout::{ResolvedLayout, ResolvedLayoutEntry};
use testkit::{TempDir, require_error, write_file};

use crate::home::{CopyJob, ExportLinks, Metadata, export_home, plan_home, plan_resolved_home};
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

/// A macOS export holds only `Contents`, and the export of another platform does not.
#[test]
fn export_home_refuses_an_export_of_another_platform() {
    let temporary = TempDir::new();
    let macos = temporary.path().join("macos");
    write_file(macos.join("Contents/bin/idea"), "");
    let linux = temporary.path().join("linux");
    write_file(linux.join("bin/idea"), "");
    assert_eq!(export_home(&macos, "Contents").unwrap(), macos.join("Contents"));
    assert_eq!(export_home(&linux, "").unwrap(), linux);
    require_error(export_home(&linux, "Contents"), "not only Contents");
    require_error(
        export_home(&macos, ""),
        "holds only Contents, so it is a macOS export, and the layout is not a macOS layout",
    );
}

/// Bazel gives each source read-only and a sandbox stages it as a link, so only the plan states a mode.
/// Windows has neither the modes nor the links of a plan.
#[cfg(unix)]
mod on_unix {
    use std::fs;
    use std::path::Path;

    use testkit::{TempDir, permission_bits, read_text, set_mode, write_file};

    use crate::home::{ResolvedFileJob, ResolvedHomePlan, copy_resolved_plan};

    #[test]
    fn copy_resolved_plan_writes_the_modes_and_the_links_of_the_plan() {
        let temporary = TempDir::new();
        let source = temporary.path().join("bazel-out/tool");
        write_file(&source, "tool");
        set_mode(&source, 0o555);
        let staged = temporary.path().join("staged");
        std::os::unix::fs::symlink(&source, &staged).unwrap();
        let file = |path: &str, mode| ResolvedFileJob {
            path: path.to_owned(),
            source: staged.clone(),
            mode,
        };
        let plan = ResolvedHomePlan {
            directories: vec![
                ("bin".to_owned(), 0o755),
                ("bin/locked".to_owned(), 0o555),
                ("empty".to_owned(), 0o700),
            ],
            files: vec![file("bin/locked/tool", 0o755), file("bin/readme file.txt", 0o644)],
            links: vec![("bin/tool".to_owned(), "locked/tool".to_owned())],
        };
        let home = temporary.path().join("home");
        fs::create_dir(&home).unwrap();
        copy_resolved_plan(&plan, &home).unwrap();

        let mode = |path: &str| permission_bits(&fs::symlink_metadata(home.join(path)).unwrap());
        assert_eq!(mode("bin/locked/tool"), 0o755);
        assert_eq!(mode("bin/readme file.txt"), 0o644);
        assert_eq!(mode("bin/locked"), 0o555);
        assert_eq!(mode("empty"), 0o700);
        assert!(fs::symlink_metadata(home.join("bin/readme file.txt")).unwrap().is_file());
        assert_eq!(fs::read_link(home.join("bin/tool")).unwrap(), Path::new("locked/tool"));
        assert_eq!(read_text(home.join("bin/tool")), "tool");
        // The temporary directory needs the write bit for its removal.
        set_mode(home.join("bin/locked"), 0o755);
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
