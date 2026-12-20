// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::Path;

use component::layout::{LocalFileKind, LocalLayout, LocalLayoutFile};
use testkit::{set_mode, write_file};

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

pub(crate) fn directory(path: &str, mode: u32) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        mode: Some(mode),
        kind: Some(LocalFileKind::Directory),
        ..LocalLayoutFile::default()
    }
}

pub(crate) fn link(path: &str, target: &str) -> LocalLayoutFile {
    LocalLayoutFile {
        path: path.to_owned(),
        symlink_target: Some(target.to_owned()),
        ..LocalLayoutFile::default()
    }
}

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
