// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The gzip resources of a module: each `.xml` entry of the given archives as one gzip member file.

use std::collections::HashSet;
use std::fs;
use std::io::Write as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};

use crate::archive::{EntryKind, LayoutArchive, gzip_member};

/// Writes `<output>/<name>.gzip` for each `.xml` entry of every archive, in archive order and then in central-directory
/// order.
pub(crate) fn write_gzip_resources(archives: &[PathBuf], output: &Path) -> Result<()> {
    filemeta::create_dir_all_0755(output)?;
    let mut written = HashSet::new();
    for file in archives {
        let name = file.file_name().map_or_default(|name| name.to_string_lossy().to_lowercase());
        if !name.ends_with(".zip") && !name.ends_with(".jar") {
            bail!("a gzip resource source is a zip or jar archive: {}", file.display());
        }
        let mut archive = LayoutArchive::open(file)?;
        archive.visit(&mut |entry| {
            if entry.kind == EntryKind::Directory {
                return Ok(());
            }
            if entry.kind != EntryKind::File || !entry.name.ends_with(".xml") {
                bail!("unexpected file {:?} in {}", entry.name, file.display());
            }
            let name = format!("{}.gzip", entry.name);
            if !written.insert(name.clone()) {
                return Ok(());
            }
            let stream = entry.deflate().with_context(|| format!("{}: {}", file.display(), entry.name))?;
            let target = name.split('/').fold(output.to_path_buf(), |path, part| path.join(part));
            filemeta::create_dir_all_0755(target.parent().unwrap_or(output))?;
            let mut member = fs::File::create_new(&target).with_context(|| target.display().to_string())?;
            member
                .write_all(&gzip_member(&stream))
                .with_context(|| target.display().to_string())?;
            fscopy::set_mode(&target, filemeta::file_mode(false))?;
            Ok(())
        })?;
    }
    Ok(())
}
