// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

#[cfg(unix)]
use std::fs;
use std::path::{Path, PathBuf};

use component::layout::LocalLayout;
use tararchive::{TarEntryKind, visit_tar_gz_entries};
use testkit::{TempDir, read_bytes, require_error, write_file};

use crate::tar_export::{ArchiveSource, LinuxArchive, check_linux_archive, write_linux_archive};
use crate::test_support::{runfile, write_export};
use crate::{BUILD_NUMBER_PLACEHOLDER, read_build_number};

/// One entry of an archive as a reader sees it.
#[derive(Debug, PartialEq, Eq)]
struct ArchiveEntry {
    path: String,
    kind: TarEntryKind,
    content: Vec<u8>,
}

/// An export root of a Linux distribution target and its layout file. The layout states `fingerprint.txt` as a
/// metadata file of the composer.
fn write_dist(directory: &Path) -> (PathBuf, PathBuf) {
    let dist = directory.join("light.dist");
    let layout: LocalLayout = write_export(&dist);
    let layout_file = directory.join("light_launch.metadata/local-layout.json");
    write_file(&layout_file, serde_json::to_string(&layout).unwrap());
    (dist, layout_file)
}

/// The root directory of the archives of [`archive`].
const ROOT: &str = "light-1.2";

fn archive(export: &Path, layout: &Path, out: &Path) -> anyhow::Result<()> {
    write_linux_archive(&LinuxArchive {
        source: ArchiveSource::Export { export, layout },
        root: ROOT,
        mtime: 1_767_225_600,
        out,
    })
}

/// Each entry of the `.tar.gz` file `file`, in archive order.
fn read_entries(file: &Path) -> Vec<ArchiveEntry> {
    let mut result = Vec::new();
    visit_tar_gz_entries(file, |item, reader| {
        let mut content = Vec::new();
        reader.read_to_end(&mut content)?;
        result.push(ArchiveEntry {
            path: item.path,
            kind: item.kind,
            content,
        });
        Ok(())
    })
    .unwrap();
    result
}

fn entry(path: &str, kind: TarEntryKind, content: &str) -> ArchiveEntry {
    ArchiveEntry {
        path: path.to_owned(),
        kind,
        content: content.as_bytes().to_vec(),
    }
}

/// The archive holds the home of `stage-home` below its root, in path order: the modes and the links of the layout, no
/// dev metadata, one time and the owner 0.
#[test]
fn the_archive_holds_the_installer_home_below_its_root() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_dist(temporary.path());
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();
    assert_eq!(
        read_entries(&out),
        [
            entry("light-1.2", TarEntryKind::Directory(0o755), ""),
            entry("light-1.2/bin", TarEntryKind::Directory(0o755), ""),
            entry("light-1.2/bin/app.jar", TarEntryKind::Link("../lib/app.jar".to_owned()), ""),
            entry("light-1.2/bin/idea", TarEntryKind::File(0o755), "launcher"),
            entry("light-1.2/bin/idea.vmoptions", TarEntryKind::File(0o644), "-Xmx1g\n"),
            entry("light-1.2/lib", TarEntryKind::Directory(0o755), ""),
            entry("light-1.2/lib/app.jar", TarEntryKind::File(0o644), "jar"),
            entry("light-1.2/plugins", TarEntryKind::Directory(0o755), ""),
            entry("light-1.2/plugins/x", TarEntryKind::Directory(0o755), ""),
            entry("light-1.2/plugins/x/bin", TarEntryKind::Directory(0o755), ""),
            entry("light-1.2/plugins/x/bin/tool", TarEntryKind::File(0o750), "tool"),
            entry("light-1.2/plugins/x/empty", TarEntryKind::Directory(0o700), ""),
        ]
    );
}

/// A sandbox stages each file of the export as a link to the file. The archive of such an export has the same bytes as
/// the archive of the export that the composer wrote.
#[cfg(unix)]
#[test]
fn a_staged_export_gives_the_same_bytes() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_dist(temporary.path());
    let written = temporary.path().join("written.tar.gz");
    archive(&dist, &layout_file, &written).unwrap();

    let staged = temporary.path().join("staged.dist");
    fs::create_dir(&staged).unwrap();
    let files = temporary.path().join("files");
    for item in walkdir::WalkDir::new(&dist).min_depth(1) {
        let item = item.unwrap();
        let relative = item.path().strip_prefix(&dist).unwrap();
        let target = staged.join(relative);
        if item.file_type().is_dir() {
            fs::create_dir_all(&target).unwrap();
        } else if item.file_type().is_symlink() {
            testkit::file_symlink(fs::read_link(item.path()).unwrap(), &target);
        } else {
            let copy = files.join(relative);
            fs::create_dir_all(copy.parent().unwrap()).unwrap();
            fs::copy(item.path(), &copy).unwrap();
            testkit::file_symlink(&copy, &target);
        }
    }
    let from_staged = temporary.path().join("from-staged.tar.gz");
    archive(&staged, &layout_file, &from_staged).unwrap();
    assert_eq!(read_bytes(&from_staged), read_bytes(&written));
}

/// A path or a link target longer than its ustar field gets a pax record, and a reader sees the whole value.
#[test]
fn a_long_path_and_a_long_link_target_get_a_pax_record() {
    let temporary = TempDir::new();
    let dist = temporary.path().join("light.dist");
    let mut layout = write_export(&dist);
    let long = format!("lib/{}.jar", "a".repeat(120));
    write_file(dist.join(&long), "long");
    layout.files.push(runfile(&long, false, None));
    let target = format!("../{long}");
    testkit::file_symlink(&target, dist.join("bin/long.jar"));
    layout.files.push(crate::test_support::link("bin/long.jar", &target));
    let layout_file = temporary.path().join("light_launch.metadata/local-layout.json");
    write_file(&layout_file, serde_json::to_string(&layout).unwrap());
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();
    let entries = read_entries(&out);
    let file = entries.iter().find(|item| item.path == format!("light-1.2/{long}")).unwrap();
    assert_eq!(file.content, b"long");
    let link = entries.iter().find(|item| item.path == "light-1.2/bin/long.jar").unwrap();
    assert_eq!(link.kind, TarEntryKind::Link(target));
}

/// A macOS layout and a root that is not one path element fail.
#[test]
fn the_archive_refuses_a_macos_layout_and_a_bad_root() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_dist(temporary.path());
    let macos_layout = temporary.path().join("mac_launch.metadata/Contents/local-layout.json");
    write_file(&macos_layout, read_bytes(&layout_file));
    let out = temporary.path().join("light.tar.gz");
    require_error(archive(&dist, &macos_layout, &out), "is a macOS layout");
    for root in ["", ".", "..", "a/b"] {
        let result = write_linux_archive(&LinuxArchive {
            source: ArchiveSource::Export {
                export: &dist,
                layout: &layout_file,
            },
            root,
            mtime: 0,
            out: &out,
        });
        require_error(result, "is not one path element");
    }
}

/// The command names the root by the root directory name, with the text of the build number file, without its line end,
/// in place of the placeholder.
#[test]
fn the_root_takes_the_build_number() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_dist(temporary.path());
    let build_number = temporary.path().join("build.txt");
    write_file(&build_number, "271.1\n");
    let out = temporary.path().join("light.tar.gz");
    let root = "unified-ide-@BUILD_NUMBER@".replace(BUILD_NUMBER_PLACEHOLDER, &read_build_number(&build_number).unwrap());
    write_linux_archive(&LinuxArchive {
        source: ArchiveSource::Export {
            export: &dist,
            layout: &layout_file,
        },
        root: &root,
        mtime: 1_767_225_600,
        out: &out,
    })
    .unwrap();
    assert_eq!(read_entries(&out)[0].path, "unified-ide-271.1");
}

/// The product information of a Linux launch with the icon, the launcher, the Java executable and the vmoptions file of
/// [`write_launch_dist`]. Three JVM arguments name a directory, a file and a link of the export with the home macro.
const PRODUCT_INFO: &str = r#"{
  "svgIconPath": "bin/idea.svg",
  "launch": [{
    "os": "Linux",
    "launcherPath": "bin/idea",
    "javaExecutablePath": "jbr/bin/java",
    "vmOptionsFilePath": "bin/idea.vmoptions",
    "additionalJvmArguments": ["-Xbootclasspath/a:$IDE_HOME/bin/app.jar", "-Dnative.path=$IDE_HOME/plugins/x/empty", "-Dplain=1"],
    "customCommands": [{"commands": ["tool"], "additionalJvmArguments": ["-Dtool=$IDE_HOME/plugins/x/bin/tool"]}, {"commands": []}]
  }]
}"#;

/// The export of [`write_dist`] with `product_info` as `product-info.json`, the icon and the Java executable, and the layout
/// that `change` edits.
fn write_launch_dist(directory: &Path, product_info: &str, change: impl FnOnce(&mut LocalLayout)) -> (PathBuf, PathBuf) {
    let dist = directory.join("light.dist");
    let mut layout: LocalLayout = write_export(&dist);
    write_file(dist.join("product-info.json"), product_info);
    write_file(dist.join("bin/idea.svg"), "<svg/>");
    write_file(dist.join("jbr/bin/java"), "java");
    layout.files.push(runfile("product-info.json", false, None));
    layout.files.push(runfile("bin/idea.svg", false, None));
    layout.files.push(runfile("jbr/bin/java", true, None));
    change(&mut layout);
    let layout_file = directory.join("light_launch.metadata/local-layout.json");
    write_file(&layout_file, serde_json::to_string(&layout).unwrap());
    (dist, layout_file)
}

/// The check passes the archive that `linux-archive` writes from the same export and layout.
#[test]
fn the_check_passes_the_archive_of_the_export() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_launch_dist(temporary.path(), PRODUCT_INFO, |_| {});
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();
    check_linux_archive(
        &out,
        ArchiveSource::Export {
            export: &dist,
            layout: &layout_file,
        },
        ROOT,
    )
    .unwrap();
}

/// An archive below another root directory than the build expects fails, and the error names both roots.
#[test]
fn the_check_refuses_another_root_directory() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_launch_dist(temporary.path(), PRODUCT_INFO, |_| {});
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();
    require_error(
        check_linux_archive(
            &out,
            ArchiveSource::Export {
                export: &dist,
                layout: &layout_file,
            },
            "light-1.3",
        ),
        "the root directory of",
    );
}

/// An archive with another mode or another set of paths than the plan fails, and the error names the path.
#[test]
fn the_check_names_an_entry_that_differs_from_the_plan() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_launch_dist(temporary.path(), PRODUCT_INFO, |_| {});
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();

    let (_, executable_jar) = write_launch_dist(&temporary.path().join("mode"), PRODUCT_INFO, |layout| {
        layout
            .files
            .iter_mut()
            .filter(|file| file.path == "lib/app.jar")
            .for_each(|file| file.executable = true);
    });
    require_error(
        check_linux_archive(
            &out,
            ArchiveSource::Export {
                export: &dist,
                layout: &executable_jar,
            },
            ROOT,
        ),
        "/lib/app.jar: Found { entry: File(420)",
    );

    write_file(dist.join("lib/new.jar"), "new");
    let (_, more) = write_launch_dist(&temporary.path().join("more"), PRODUCT_INFO, |layout| {
        layout.files.push(runfile("lib/new.jar", false, None));
    });
    require_error(
        check_linux_archive(
            &out,
            ArchiveSource::Export {
                export: &dist,
                layout: &more,
            },
            ROOT,
        ),
        "/lib/new.jar: missing",
    );
}

/// A launcher without the executable bit fails, also when the archive follows the layout.
#[test]
fn the_check_refuses_a_launcher_that_is_not_executable() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_launch_dist(temporary.path(), PRODUCT_INFO, |layout| {
        layout
            .files
            .iter_mut()
            .filter(|file| file.path == "bin/idea")
            .for_each(|file| file.executable = false);
    });
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();
    require_error(
        check_linux_archive(
            &out,
            ArchiveSource::Export {
                export: &dist,
                layout: &layout_file,
            },
            ROOT,
        ),
        "launcherPath bin/idea has the mode 644, and it must be executable",
    );
}

/// An icon that is not in the archive, a launch for another OS and a JVM argument that names a missing path fail.
#[test]
fn the_check_refuses_a_path_of_product_info_that_is_not_in_the_archive() {
    for (from, to, error) in [
        (
            "bin/idea.svg",
            "bin/missing.svg",
            "svgIconPath bin/missing.svg is not in the archive",
        ),
        (r#""os": "Linux""#, r#""os": "macOS""#, "the file names a launch for the OS 'macOS'"),
        (
            "$IDE_HOME/plugins/x/empty",
            "$IDE_HOME/plugins/x/missing",
            "the JVM argument -Dnative.path=$IDE_HOME/plugins/x/missing names plugins/x/missing, which is not in the archive",
        ),
        (
            "$IDE_HOME/plugins/x/bin/tool",
            "$IDE_HOME/lib/missing.jar",
            "the JVM argument -Dtool=$IDE_HOME/lib/missing.jar names lib/missing.jar, which is not in the archive",
        ),
    ] {
        let temporary = TempDir::new();
        let (dist, layout_file) = write_launch_dist(temporary.path(), &PRODUCT_INFO.replace(from, to), |_| {});
        let out = temporary.path().join("light.tar.gz");
        archive(&dist, &layout_file, &out).unwrap();
        require_error(
            check_linux_archive(
                &out,
                ArchiveSource::Export {
                    export: &dist,
                    layout: &layout_file,
                },
                ROOT,
            ),
            error,
        );
    }
}

#[test]
fn resolved_layout_produces_byte_identical_tar_gz() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_launch_dist(temporary.path(), PRODUCT_INFO, |_| {});
    let export_out = temporary.path().join("export.tar.gz");
    archive(&dist, &layout_file, &export_out).unwrap();

    let local = component::layout::read_layout(&layout_file).unwrap();
    let mut entries = Vec::new();
    for file in &local.files {
        if file.is_directory() {
            entries.push(component::layout::ResolvedLayoutEntry::Directory {
                path: file.path.clone(),
                mode: file.mode.unwrap_or(0o755),
            });
        } else if let Some(target) = &file.symlink_target {
            entries.push(component::layout::ResolvedLayoutEntry::Symlink {
                path: file.path.clone(),
                symlink_target: target.clone(),
            });
        } else {
            entries.push(component::layout::ResolvedLayoutEntry::File {
                path: file.path.clone(),
                source: dist.join(&file.path).to_string_lossy().into_owned(),
                mode: file.mode.unwrap_or(if file.executable { 0o755 } else { 0o644 }),
                executable: file.executable,
                hash: file.hash,
                metadata: false,
            });
        }
    }
    for meta in &local.metadata {
        entries.push(component::layout::ResolvedLayoutEntry::File {
            path: meta.clone(),
            source: dist.join(meta).to_string_lossy().into_owned(),
            mode: 0o644,
            executable: false,
            hash: None,
            metadata: true,
        });
    }
    let resolved_file = temporary.path().join("light.resolved-layout.json");
    write_file(
        &resolved_file,
        serde_json::to_string(&component::layout::ResolvedLayout {
            version: component::layout::RESOLVED_LAYOUT_VERSION,
            home_prefix: String::new(),
            entries,
        })
        .unwrap(),
    );

    let resolved_out = temporary.path().join("resolved.tar.gz");
    write_linux_archive(&LinuxArchive {
        source: ArchiveSource::ResolvedLayout(&resolved_file),
        root: ROOT,
        mtime: 1_767_225_600,
        out: &resolved_out,
    })
    .unwrap();
    check_linux_archive(&resolved_out, ArchiveSource::ResolvedLayout(&resolved_file), ROOT).unwrap();
    assert_eq!(read_bytes(&export_out), read_bytes(&resolved_out));
}
