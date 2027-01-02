// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The commands of the tool over a small home. Bazel gives the `mksquashfs` and the `unsquashfs` of the build. Only this
//! `mksquashfs` has a block store, so `cargo test` needs its path in `SNAP_ARCHIVE_MKSQUASHFS`.

use std::env;
use std::ffi::OsString;
use std::fs;
use std::os::unix::fs::symlink;
use std::path::{Path, PathBuf};
use std::process::Command;

use component::layout::{RESOLVED_LAYOUT_VERSION, ResolvedLayout, ResolvedLayoutEntry};
use testkit::{Run, TempDir, permission_bits, read_bytes, read_text, require_absent, run_tool, set_mode, write_file};

use crate::run;

const TIME: u32 = 1_767_225_600;

/// The path of a tool or of a file that Bazel names in `variable`, or `default` under `cargo test`.
fn tool(variable: &str, default: &str) -> PathBuf {
    let path = PathBuf::from(env::var_os(variable).unwrap_or_else(|| default.into()));
    if path.components().count() > 1 {
        env::current_dir().unwrap().join(path)
    } else {
        path
    }
}

fn mksquashfs() -> PathBuf {
    tool("SNAP_ARCHIVE_MKSQUASHFS", "mksquashfs")
}

fn unsquashfs() -> PathBuf {
    tool("SNAP_ARCHIVE_UNSQUASHFS", "unsquashfs")
}

struct Fixture {
    temporary: TempDir,
    layout: ResolvedLayout,
}

impl Fixture {
    /// A home with a launcher, its icon, a compressible file, a name with a space, a link, an empty directory and dev metadata.
    fn new() -> Self {
        let mut fixture = Self {
            temporary: TempDir::new(),
            layout: ResolvedLayout {
                version: RESOLVED_LAYOUT_VERSION,
                home_prefix: String::new(),
                entries: Vec::new(),
            },
        };
        fixture.file("bin/rider", 0o755, b"launcher");
        fixture.file("bin/rider.png", 0o644, b"icon");
        fixture.file("lib/app.jar", 0o644, &b"0123456789abcdef".repeat(40_000));
        fixture.file("lib/packed.jar", 0o644, &incompressible(300_000));
        fixture.file("plugins/x/read me.txt", 0o644, b"text");
        fixture.file("core-classpath.txt", 0o644, b"dev");
        if let Some(ResolvedLayoutEntry::File { metadata, .. }) = fixture.layout.entries.last_mut() {
            *metadata = true;
        }
        fixture.layout.entries.push(ResolvedLayoutEntry::Symlink {
            path: "bin/app.jar".to_owned(),
            symlink_target: "../lib/app.jar".to_owned(),
        });
        fixture.layout.entries.push(ResolvedLayoutEntry::Directory {
            path: "plugins/x/empty".to_owned(),
            mode: 0o700,
        });
        write_file(
            fixture.path("info.xml"),
            r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2026" minor="3"/>
  <company name="JetBrains s.r.o."/>
  <build number="RD-__BUILD__"/>
  <names product="Rider" fullname="JetBrains Rider" motto="An IDE"/>
</component>"#,
        );
        fixture
    }

    fn path(&self, name: &str) -> PathBuf {
        self.temporary.path().join(name)
    }

    fn file(&mut self, path: &str, mode: u32, content: &[u8]) {
        let source = self.path("sources").join(path);
        write_file(&source, content);
        // Bazel makes each output read-only and executable.
        set_mode(&source, 0o555);
        self.layout.entries.push(ResolvedLayoutEntry::File {
            path: path.to_owned(),
            source: source.to_str().unwrap().to_owned(),
            mode,
            executable: false,
            hash: None,
            metadata: false,
        });
    }

    fn write_layout(&self, name: &str) -> PathBuf {
        let layout = self.path(name);
        write_file(&layout, serde_json::to_string(&self.layout).unwrap());
        layout
    }

    fn common_options(&self) -> Vec<OsString> {
        let entry = tool(
            "SNAP_ARCHIVE_DESKTOP_ENTRY",
            "../../../../platform/platform-resources/src/entry.desktop",
        );
        vec![
            option("--application-info", &self.path("info.xml")),
            option("--desktop-entry", &entry),
            "--base-file-name=rider".into(),
            format!("--mtime={TIME}").into(),
        ]
    }

    /// Writes one snap with the name `rider` for `amd64`.
    fn write(&self, name: &str, processors: u32) -> Run {
        let layout = self.write_layout("resolved-layout.json");
        self.write_snaps(&[("amd64", &layout)], &[("amd64", "rider", name)], processors)
    }

    /// Writes each snap of `snaps`: its architecture, its name and its file.
    fn write_snaps(&self, layouts: &[(&str, &Path)], snaps: &[(&str, &str, &str)], processors: u32) -> Run {
        let mut arguments = vec!["write".into()];
        arguments.extend(self.common_options());
        for (architecture, layout) in layouts {
            arguments.push(option(&format!("--resolved-layout={architecture}"), layout));
        }
        for (architecture, name, out) in snaps {
            arguments.push(format!("--description={name}=The IDE").into());
            arguments.push(option(&format!("--snap={architecture}={name}"), &self.path(out)));
        }
        arguments.push(option("--mksquashfs", &mksquashfs()));
        arguments.push(format!("--processors={processors}").into());
        arguments.push(option("--work", &self.path("work")));
        run_tool(run, &arguments)
    }

    fn check(&self, name: &str) -> Run {
        let mut arguments = vec!["check".into()];
        arguments.extend(self.common_options());
        arguments.push(option("--resolved-layout", &self.write_layout("resolved-layout.json")));
        arguments.extend(["--name=rider", "--description=The IDE", "--arch=amd64"].map(OsString::from));
        arguments.push(option("--unsquashfs", &unsquashfs()));
        arguments.push(option("--snap", &self.path(name)));
        arguments.push(option("--stamp", &self.path("stamp")));
        run_tool(run, &arguments)
    }

    fn unpack(&self, name: &str) -> PathBuf {
        let out = self.path("unpacked");
        let output = Command::new(unsquashfs())
            .args(["-no-progress", "-dest"])
            .arg(&out)
            .arg(self.path(name))
            .output()
            .unwrap();
        assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
        out
    }

    fn set_mode_of_layout(&mut self, name: &str, value: u32) {
        for entry in &mut self.layout.entries {
            if let ResolvedLayoutEntry::File { path, mode, .. } = entry
                && path == name
            {
                *mode = value;
            }
        }
    }
}

/// Bytes that no compression makes smaller.
fn incompressible(size: usize) -> Vec<u8> {
    let mut state = 1_u64;
    std::iter::repeat_with(|| {
        // The generator `xorshift64`.
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        state.to_le_bytes()
    })
    .flatten()
    .take(size)
    .collect()
}

fn option(key: &str, path: &Path) -> OsString {
    let mut result = OsString::from(key);
    result.push("=");
    result.push(path);
    result
}

#[test]
fn a_snap_holds_the_home_and_the_metadata() {
    let fixture = Fixture::new();
    fixture.write("a.snap", 2).assert_success();
    require_absent(fixture.path("work"));
    fixture.check("a.snap").assert_success();
    assert!(fixture.path("stamp").is_file());

    let unpacked = fixture.unpack("a.snap");
    let mode = |path: &str| permission_bits(&fs::symlink_metadata(unpacked.join(path)).unwrap());
    assert_eq!(permission_bits(&fs::metadata(&unpacked).unwrap()), 0o755);
    assert_eq!(mode("bin"), 0o755);
    assert_eq!(mode("bin/rider"), 0o755);
    assert_eq!(mode("lib/app.jar"), 0o644);
    assert_eq!(mode("plugins/x/read me.txt"), 0o644);
    assert_eq!(mode("plugins/x/empty"), 0o700);
    assert_eq!(mode("meta/gui"), 0o755);
    assert_eq!(mode("meta/snap.yaml"), 0o644);
    assert_eq!(mode("meta/gui/icon.png"), 0o644);
    assert_eq!(fs::read_link(unpacked.join("bin/app.jar")).unwrap(), Path::new("../lib/app.jar"));
    assert_eq!(read_text(unpacked.join("meta/gui/icon.png")), "icon");
    assert_eq!(read_text(unpacked.join("plugins/x/read me.txt")), "text");
    assert!(read_text(unpacked.join("meta/snap.yaml")).starts_with("name: rider\nversion: \"2026.3\"\n"));
    let entry = read_text(unpacked.join("meta/gui/rider.desktop"));
    assert!(entry.contains("\nExec=rider %f\n"), "{entry}");
    assert!(!entry.contains("$NAME$"), "{entry}");
    require_absent(unpacked.join("core-classpath.txt"));
}

/// The number of the threads depends on the build agent.
#[test]
fn the_bytes_do_not_depend_on_the_number_of_the_threads() {
    let fixture = Fixture::new();
    fixture.write("one.snap", 1).assert_success();
    fixture.write("eight.snap", 8).assert_success();
    assert!(read_bytes(fixture.path("one.snap")) == read_bytes(fixture.path("eight.snap")));
}

/// The snaps of a product take the compressed blocks of each other, and each one stays equal to a snap that is packed alone.
#[test]
fn the_bytes_do_not_depend_on_the_other_snaps_of_the_command() {
    let mut fixture = Fixture::new();
    let x64 = fixture.write_layout("x64.json");
    fixture.file("lib/arm64.jar", 0o644, &b"fedcba9876543210".repeat(40_000));
    let arm64 = fixture.write_layout("arm64.json");

    let layouts = [("amd64", x64.as_path()), ("arm64", arm64.as_path())];
    let snaps = [
        ("amd64", "rider", "1.snap"),
        ("amd64", "a-rider", "2.snap"),
        ("arm64", "rider", "3.snap"),
        ("arm64", "a-rider", "4.snap"),
    ];
    fixture.write_snaps(&layouts, &snaps, 4).assert_success();
    require_absent(fixture.path("work"));
    for (architecture, name, together) in snaps {
        let layout = layouts.iter().find(|(key, _)| *key == architecture).unwrap();
        let alone = format!("alone-{together}");
        fixture.write_snaps(&[*layout], &[(architecture, name, &alone)], 4).assert_success();
        assert!(
            read_bytes(fixture.path(together)) == read_bytes(fixture.path(&alone)),
            "{architecture} {name}"
        );
    }
}

/// `mksquashfs` keeps the start of a large file only in the snap, and it compares two equal files before it writes the second one.
/// The second snap takes each block from the block store, so the write is slower than the compression.
#[test]
fn a_snap_can_hold_two_equal_large_files_with_zero_blocks() {
    let mut fixture = Fixture::new();
    let mut content = incompressible(48 << 20);
    content.resize(content.len() + (96 << 20), 0);
    fixture.file("lib/first.bin", 0o644, &content);
    fixture.file("lib/second.bin", 0o644, &content);
    let layout = fixture.write_layout("resolved-layout.json");

    let snaps = [("amd64", "rider", "a.snap"), ("amd64", "a-rider", "b.snap")];
    fixture.write_snaps(&[("amd64", &layout)], &snaps, 8).assert_success();
    fixture.check("a.snap").assert_success();
    let size = fs::metadata(fixture.path("b.snap")).unwrap().len();
    assert!(size < 2 * (48 << 20), "the snap holds the equal files twice: {size}");
}

#[test]
fn a_snap_without_a_layout_or_a_description_is_an_error() {
    let fixture = Fixture::new();
    let layout = fixture.write_layout("resolved-layout.json");
    fixture
        .write_snaps(&[("amd64", &layout)], &[("arm64", "rider", "a.snap")], 1)
        .assert_error("the snap rider has no --resolved-layout for arm64");

    let mut arguments = vec!["write".into()];
    arguments.extend(fixture.common_options());
    arguments.push(option("--resolved-layout=amd64", &layout));
    arguments.push("--description=other=The IDE".into());
    arguments.push(option("--snap=amd64=rider", &fixture.path("a.snap")));
    arguments.push(option("--mksquashfs", &mksquashfs()));
    arguments.push("--processors=1".into());
    arguments.push(option("--work", &fixture.path("work")));
    run_tool(run, &arguments).assert_error("the snap rider has no --description");
}

/// The review of the Snap store: it unpacks the upload, packs it again and compares the two files.
#[test]
fn the_snap_stays_equal_after_the_store_packs_it_again() {
    let fixture = Fixture::new();
    fixture.write("a.snap", 4).assert_success();
    let unpacked = fixture.unpack("a.snap");
    let again = fixture.path("again.snap");
    let output = Command::new(mksquashfs())
        .args([&unpacked, &again])
        .args([
            "-noappend",
            "-comp",
            "lzo",
            "-no-fragments",
            "-no-progress",
            "-all-root",
            "-no-xattrs",
        ])
        .args(["-mkfs-time", &TIME.to_string()])
        .env_remove("SOURCE_DATE_EPOCH")
        .output()
        .unwrap();
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
    assert!(read_bytes(fixture.path("a.snap")) == read_bytes(again));
}

#[test]
fn the_check_names_each_entry_that_differs_from_the_plan() {
    let mut fixture = Fixture::new();
    fixture.write("a.snap", 2).assert_success();

    fixture.set_mode_of_layout("lib/app.jar", 0o600);
    fixture
        .check("a.snap")
        .assert_error("/lib/app.jar: -rw-r--r-- 640000, the plan states -rw------- 640000");
    fixture.set_mode_of_layout("lib/app.jar", 0o644);

    let extra = fixture.layout.entries.remove(4);
    fixture
        .check("a.snap")
        .assert_error("/plugins/x/read me.txt: -rw-r--r-- 4, not in the plan");
    fixture.layout.entries.push(extra);

    fixture.file("lib/new.jar", 0o644, b"new");
    fixture
        .check("a.snap")
        .assert_error("/lib/new.jar: missing, the plan states -rw-r--r-- 3");
    fixture.layout.entries.pop();
    require_absent(fixture.path("stamp"));
    fixture.check("a.snap").assert_success();
}

#[test]
fn a_home_that_a_snap_cannot_hold_is_an_error() {
    let mut fixture = Fixture::new();
    fixture.set_mode_of_layout("bin/rider", 0o644);
    fixture.write("a.snap", 1).assert_error("the launcher bin/rider has the mode 644");
    fixture.set_mode_of_layout("bin/rider", 0o755);

    fixture.file("meta/file", 0o644, b"");
    fixture.write("a.snap", 1).assert_error("a snap reserves the directory meta");
    fixture.layout.entries.pop();

    let icon = fixture.layout.entries.remove(1);
    fixture.write("a.snap", 1).assert_error("the home has no file bin/rider.png");
    fixture.layout.entries.push(icon);

    fixture.layout.home_prefix = "Contents".to_owned();
    fixture.write("a.snap", 1).assert_error("a snap has it at its root");
}

/// A sandbox gives each input as a link, and the snap holds the file.
#[test]
fn a_source_can_be_a_link() {
    let mut fixture = Fixture::new();
    let link = fixture.path("link");
    symlink(fixture.path("sources/lib/app.jar"), &link).unwrap();
    fixture.write("file.snap", 2).assert_success();
    for entry in &mut fixture.layout.entries {
        if let ResolvedLayoutEntry::File { path, source, .. } = entry
            && path == "lib/app.jar"
        {
            link.to_str().unwrap().clone_into(source);
        }
    }
    fixture.write("link.snap", 2).assert_success();
    assert!(read_bytes(fixture.path("file.snap")) == read_bytes(fixture.path("link.snap")));
}

#[test]
fn a_failure_of_mksquashfs_leaves_no_directory() {
    let fixture = Fixture::new();
    let layout = fixture.write_layout("resolved-layout.json");
    let mut arguments = vec!["write".into()];
    arguments.extend(fixture.common_options());
    arguments.push(option("--resolved-layout=amd64", &layout));
    arguments.push("--description=rider=The IDE".into());
    arguments.push(option("--snap=amd64=rider", &fixture.path("a.snap")));
    arguments.push("--mksquashfs=/usr/bin/false".into());
    arguments.push("--processors=1".into());
    arguments.push(option("--work", &fixture.path("work")));
    run_tool(run, &arguments).assert_error("/usr/bin/false failed with");
    require_absent(fixture.path("work"));
}
