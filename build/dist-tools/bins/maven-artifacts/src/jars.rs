// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The jar with the classes of an artifact, and the jar with its sources.

use std::collections::HashSet;
use std::fs::File;
use std::io::{BufReader, BufWriter, Write as _};
use std::path::Path;

use anyhow::{Context as _, Result};
use modulesources::SourceEntries;
use zip::{ZipArchive, ZipWriter};

use crate::manifest::Module;

const COMPRESSION_LEVEL: u32 = 6;

/// Writes the entries of the jars of `modules`. Of two entries with one name, the first stays.
pub(crate) fn write_classes(modules: &[&Module], out: &Path) -> Result<()> {
    let file = File::create(out).with_context(|| format!("cannot create {}", out.display()))?;
    let mut writer = ZipWriter::new(BufWriter::new(file));
    let mut names = HashSet::new();
    for module in modules.iter().filter(|module| !module.sources.is_empty()) {
        copy_entries(&module.jar, &mut names, &mut writer).with_context(|| format!("cannot copy {} to {}", module.jar, out.display()))?;
    }
    let finish = || -> Result<()> { Ok(writer.finish()?.flush()?) };
    finish().with_context(|| format!("cannot finish {}", out.display()))
}

fn copy_entries(jar: &str, names: &mut HashSet<String>, writer: &mut ZipWriter<BufWriter<File>>) -> Result<()> {
    let mut archive = ZipArchive::new(BufReader::new(File::open(jar)?))?;
    for index in 0..archive.len() {
        let entry = archive.by_index_raw(index)?;
        let name = entry.name()?.into_owned();
        if !entry.is_dir() && is_published(&name) && names.insert(name) {
            writer.raw_copy_file(entry)?;
        }
    }
    Ok(())
}

/// Writes the source files of `modules`.
pub(crate) fn write_sources(modules: &[&Module], mtime: u64, out: &Path) -> Result<()> {
    let mut entries = SourceEntries::default();
    for module in modules {
        entries.add_module(&module.sources, is_published)?;
    }
    ziparchive::write_planned_zip(&entries.into_entries(), mtime, COMPRESSION_LEVEL, out)
}

/// A robots file is an input of the icon check only. The artifact can hold a part of a Java module, so it is not that module.
fn is_published(path: &str) -> bool {
    path != "module-info.class" && path.rsplit('/').next() != Some("icon-robots.txt")
}
