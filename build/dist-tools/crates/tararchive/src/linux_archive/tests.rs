// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
#[cfg(unix)]
use std::fs;
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::{Path, PathBuf};

use component::layout::LocalLayout;
use flate2::read::GzDecoder;
use homearchive::installer::{BUILD_NUMBER_PLACEHOLDER, read_build_number};
use tar::{Archive, EntryType};
use testkit::{TempDir, read_bytes, require_error, write_file};

use crate::linux_archive::{DirectoryTarGz, LinuxArchive, check_linux_archive, pax_record, write_directory_tar_gz, write_linux_archive};
use crate::test_support::{runfile, write_export};

/// One entry of an archive as a reader sees it.
#[derive(Debug, PartialEq, Eq)]
struct ArchiveEntry {
    path: String,
    kind: &'static str,
    mode: u32,
    link: Option<String>,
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
        export,
        layout,
        root: ROOT,
        mtime: 1_767_225_600,
        out,
    })
}

/// Each entry of the `.tar.gz` file `file`, in archive order. Each entry must have the time of [`archive`] and the owner 0.
fn read_entries(file: &Path) -> Vec<ArchiveEntry> {
    let mut reader = Archive::new(GzDecoder::new(File::open(file).unwrap()));
    let mut result = Vec::new();
    for entry in reader.entries().unwrap() {
        let mut entry = entry.unwrap();
        let header = entry.header();
        assert_eq!(header.mtime().unwrap(), 1_767_225_600);
        assert_eq!((header.uid().unwrap(), header.gid().unwrap()), (0, 0));
        assert_eq!(header.username().unwrap(), Some(""));
        let kind = match header.entry_type() {
            EntryType::Directory => "directory",
            EntryType::Symlink => "link",
            EntryType::Regular => "file",
            other => panic!("unexpected entry type {other:?}"),
        };
        let mode = header.mode().unwrap();
        let path = entry.path().unwrap().to_string_lossy().into_owned();
        let link = entry.link_name().unwrap().map(|link| link.to_string_lossy().into_owned());
        let mut content = Vec::new();
        entry.read_to_end(&mut content).unwrap();
        result.push(ArchiveEntry {
            path,
            kind,
            mode,
            link,
            content,
        });
    }
    result
}

fn entry(path: &str, kind: &'static str, mode: u32, link: Option<&str>, content: &str) -> ArchiveEntry {
    ArchiveEntry {
        path: path.to_owned(),
        kind,
        mode,
        link: link.map(str::to_owned),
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
            entry("light-1.2/", "directory", 0o755, None, ""),
            entry("light-1.2/bin/", "directory", 0o755, None, ""),
            entry("light-1.2/bin/app.jar", "link", 0o777, Some("../lib/app.jar"), ""),
            entry("light-1.2/bin/idea", "file", 0o755, None, "launcher"),
            entry("light-1.2/bin/idea.vmoptions", "file", 0o644, None, "-Xmx1g\n"),
            entry("light-1.2/lib/", "directory", 0o755, None, ""),
            entry("light-1.2/lib/app.jar", "file", 0o644, None, "jar"),
            entry("light-1.2/plugins/", "directory", 0o755, None, ""),
            entry("light-1.2/plugins/x/", "directory", 0o755, None, ""),
            entry("light-1.2/plugins/x/bin/", "directory", 0o755, None, ""),
            entry("light-1.2/plugins/x/bin/tool", "file", 0o750, None, "tool"),
            entry("light-1.2/plugins/x/empty/", "directory", 0o700, None, ""),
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
    assert_eq!(link.link.as_deref(), Some(target.as_str()));
}

/// The length of a pax record counts the record with its own digits, also where the digits grow.
#[test]
fn a_pax_record_states_its_own_length() {
    for size in [1, 80, 89, 90, 91, 94, 95, 96, 990, 994, 995, 996] {
        let mut records = Vec::new();
        pax_record(&mut records, "path", &"p".repeat(size));
        let text = String::from_utf8(records).unwrap();
        let (length, _) = text.split_once(' ').unwrap();
        assert_eq!(length.parse::<usize>().unwrap(), text.len(), "{text}");
    }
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
            export: &dist,
            layout: &layout_file,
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
        export: &dist,
        layout: &layout_file,
        root: &root,
        mtime: 1_767_225_600,
        out: &out,
    })
    .unwrap();
    assert_eq!(read_entries(&out)[0].path, "unified-ide-271.1/");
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
    check_linux_archive(&out, &dist, &layout_file, ROOT).unwrap();
}

/// An archive below another root directory than the build expects fails, and the error names both roots.
#[test]
fn the_check_refuses_another_root_directory() {
    let temporary = TempDir::new();
    let (dist, layout_file) = write_launch_dist(temporary.path(), PRODUCT_INFO, |_| {});
    let out = temporary.path().join("light.tar.gz");
    archive(&dist, &layout_file, &out).unwrap();
    require_error(check_linux_archive(&out, &dist, &layout_file, "light-1.3"), "the root directory of");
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
        check_linux_archive(&out, &dist, &executable_jar, ROOT),
        "/lib/app.jar: Found { entry: File(420)",
    );

    write_file(dist.join("lib/new.jar"), "new");
    let (_, more) = write_launch_dist(&temporary.path().join("more"), PRODUCT_INFO, |layout| {
        layout.files.push(runfile("lib/new.jar", false, None));
    });
    require_error(check_linux_archive(&out, &dist, &more, ROOT), "/lib/new.jar: missing");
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
        check_linux_archive(&out, &dist, &layout_file, ROOT),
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
        require_error(check_linux_archive(&out, &dist, &layout_file, ROOT), error);
    }
}

#[test]
fn write_directory_tar_gz_packs_multiple_dirs_exec_globs_and_symlinks() {
    let temporary = TempDir::new();
    let dir_a = temporary.path().join("a");
    let dir_b = temporary.path().join("b");
    write_file(dir_a.join("bin/idea.sh"), "#!/bin/sh\n");
    write_file(dir_a.join("lib/data.txt"), "data");
    write_file(dir_b.join("product-info.json"), "{}");
    #[cfg(unix)]
    std::os::unix::fs::symlink("idea.sh", dir_a.join("bin/idea-link")).unwrap();

    let out = temporary.path().join("nested/demo.tar.gz");
    let count = write_directory_tar_gz(&DirectoryTarGz {
        dirs: &[dir_a, dir_b],
        root: "demo-271/",
        is_executable: &|path| path.starts_with("bin/") && path.ends_with(".sh"),
        mtime: 1_700_000_000,
        out: &out,
    })
    .unwrap();
    #[cfg(unix)]
    assert_eq!(count, 6);
    #[cfg(not(unix))]
    assert_eq!(count, 5);

    let file = File::open(&out).unwrap();
    let mut reader = Archive::new(GzDecoder::new(BufReader::new(file)));
    let mut found: BTreeMap<String, (EntryType, u32)> = BTreeMap::new();
    for entry in reader.entries().unwrap() {
        let entry = entry.unwrap();
        let path = entry.path().unwrap().to_string_lossy().into_owned();
        let header = entry.header();
        found.insert(path, (header.entry_type(), header.mode().unwrap() & 0o777));
    }
    assert_eq!(found.get("demo-271/bin/idea.sh"), Some(&(EntryType::Regular, 0o755)));
    assert_eq!(found.get("demo-271/lib/data.txt"), Some(&(EntryType::Regular, 0o644)));
    assert_eq!(found.get("demo-271/product-info.json"), Some(&(EntryType::Regular, 0o644)));
    #[cfg(unix)]
    assert_eq!(found.get("demo-271/bin/idea-link"), Some(&(EntryType::Symlink, 0o777)));
}
