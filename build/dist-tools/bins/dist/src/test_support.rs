// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The crafted jars, the pool and the export of the tests. The helpers that other crates need too are in `testkit`.

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};

use component::layout::{LocalFileKind, LocalLayout, LocalLayoutFile};
use testkit::{set_mode, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use pluginrepo::plugin_repository::PoolFiles;

/// Writes a jar that holds the entries in the given order, deflated. The reader must report that order, because the
/// comparison is about it.
pub(crate) fn write_jar(file: &Path, entries: &[(&str, &str)]) -> PathBuf {
    if let Some(parent) = file.parent() {
        fs::create_dir_all(parent).unwrap();
    }
    let mut writer = ZipWriter::new(File::create(file).unwrap());
    for (name, content) in entries {
        writer.start_file(*name, SimpleFileOptions::default()).unwrap();
        writer.write_all(content.as_bytes()).unwrap();
    }
    writer.finish().unwrap();
    file.to_path_buf()
}

/// The descriptor of the main jar of [`write_pool`].
pub(crate) const POOL_DESCRIPTOR: &str = r"<idea-plugin>
  <id>Plugin9</id>
  <name>Second</name>
  <version>1</version>
  <vendor>JetBrains</vendor>
</idea-plugin>";

/// Writes a pool of one plugin directory `tool` into `directory`, as `context_plugin_dir` writes the pool `pool`. It has
/// placed files, a link to a directory tree with an executable inside, the main jar with [`POOL_DESCRIPTOR`], and a stamps
/// file that states no fact of `intellij.tool`.
pub(crate) fn write_pool(directory: &Path) -> PoolFiles {
    let pool = directory.join("pool");
    write_jar(
        &pool.join("tool/lib/tool.jar"),
        &[("META-INF/plugin.xml", POOL_DESCRIPTOR), ("a/A.class", "a")],
    );
    write_jar(&pool.join("tool/lib/other.jar"), &[("b/B.class", "b")]);
    write_file(pool.join("tool/lib/modules/sub.jar"), "not a jar of the main directory");
    write_file(directory.join("packed/bin/tool"), "#!/bin/sh\n");
    write_file(directory.join("packed/bin/data.txt"), "data");
    write_file(directory.join("packed/share/a.txt"), "a");
    testkit::directory_symlink(directory.join("packed"), pool.join("tool/native"));
    let manifest = directory.join("pool.context-plugins.txt");
    write_file(
        &manifest,
        "tool/lib/modules/sub.jar\tpool/tool/lib/modules/sub.jar\ntool/lib/other.jar\tpool/tool/lib/other.jar\ntool/lib/tool.jar\tpool/tool/lib/tool.jar\ntool/native/\tpool/tool/native/\n",
    );
    let executables = directory.join("pool.context-plugin-executables.txt");
    write_file(&executables, "tool/native/bin/tool\n");
    let stamps = directory.join("pool.context-plugin-stamps.txt");
    write_file(&stamps, "intellij.tool\t\t\n");
    PoolFiles {
        module: "intellij.tool".to_owned(),
        directory: "tool".to_owned(),
        manifest,
        executables,
        stamps,
    }
}

/// A runfile of the layout.
pub(crate) fn runfile(path: &str, executable: bool, mode: Option<u32>) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        runfile: Some(format!("_main/{path}")),
        executable,
        mode,
        hash: Some(1),
        ..LocalLayoutFile::default()
    }
}

/// A directory of the layout with its mode.
pub(crate) fn directory(path: &str, mode: u32) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        mode: Some(mode),
        kind: Some(LocalFileKind::Directory),
        ..LocalLayoutFile::default()
    }
}

/// A link of the layout with its target.
pub(crate) fn link(path: &str, target: &str) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        symlink_target: Some(target.to_owned()),
        ..LocalLayoutFile::default()
    }
}

/// The export as Bazel leaves it: every file read-only. The layout states the real modes.
pub(crate) fn write_export(root: &Path) -> LocalLayout {
    write_file(root.join("bin/idea"), "launcher");
    write_file(root.join("bin/idea.vmoptions"), "-Xmx1g\n");
    write_file(root.join("lib/app.jar"), "jar");
    write_file(root.join("plugins/x/bin/tool"), "tool");
    write_file(root.join("fingerprint.txt"), "v5:abc\n");
    fs::create_dir_all(root.join("plugins/x/empty")).unwrap();
    testkit::file_symlink("../lib/app.jar", root.join("bin/app.jar"));
    for file in [
        "bin/idea",
        "bin/idea.vmoptions",
        "lib/app.jar",
        "plugins/x/bin/tool",
        "fingerprint.txt",
    ] {
        set_mode(root.join(file), 0o555);
    }
    LocalLayout {
        version: 1,
        files: vec![
            runfile("bin/idea", true, None),
            runfile("bin/idea.vmoptions", false, None),
            runfile("lib/app.jar", false, None),
            runfile("plugins/x/bin/tool", false, Some(0o750)),
            directory("plugins/x/empty", 0o700),
            link("bin/app.jar", "../lib/app.jar"),
        ],
        metadata: vec!["fingerprint.txt".to_owned()],
    }
}
