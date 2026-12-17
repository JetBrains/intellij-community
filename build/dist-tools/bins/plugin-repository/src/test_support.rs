// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};

use testkit::write_file;
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use pluginrepo::plugin_repository::PoolFiles;
use pluginrepo::published_plugins::keymaps::KEYMAP_GROUPS;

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

pub(crate) const POOL_DESCRIPTOR: &str = r"<idea-plugin>
  <id>Plugin9</id>
  <name>Second</name>
  <version>1</version>
  <vendor>JetBrains</vendor>
</idea-plugin>";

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

pub(crate) fn write_keymaps(directory: &Path) {
    for group in KEYMAP_GROUPS {
        for keymap in group {
            write_file(directory.join(format!("{keymap}.xml")), format!("<keymap name=\"{keymap}\"/>"));
        }
    }
}
