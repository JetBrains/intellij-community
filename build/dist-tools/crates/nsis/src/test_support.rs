// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use component::layout::LocalLayoutFile;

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
