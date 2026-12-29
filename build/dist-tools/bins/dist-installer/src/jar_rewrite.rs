// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes a distribution jar again with late content, and gives it a new `__index__`.

use std::collections::HashSet;
use std::ffi::{OsStr, OsString};
use std::fs::{self, File};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use jarpack::{Jar, Writer};

pub(crate) const PLUGIN_XML_ENTRY: &str = "META-INF/plugin.xml";

/// The late content of one jar.
#[derive(Default)]
pub(crate) struct JarChanges {
    /// The new text of `META-INF/plugin.xml`. The jar must have the entry.
    pub(crate) descriptor: Option<String>,
    /// The new entries with their source files. The jar must have none of them.
    pub(crate) additions: Vec<(String, PathBuf)>,
}

impl JarChanges {
    pub(crate) const fn is_empty(&self) -> bool {
        self.descriptor.is_none() && self.additions.is_empty()
    }
}

/// Writes `source` with `changes` to `target`, which can be `source` itself. Every other entry keeps its bytes and its
/// order.
pub(crate) fn rewrite(source: &Path, target: &Path, changes: &JarChanges) -> Result<()> {
    if let Some(parent) = target.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let added: HashSet<&str> = changes.additions.iter().map(|(name, _)| name.as_str()).collect();
    let jar = Jar::open(source).with_context(|| format!("cannot open {}", source.display()))?;

    let temp_target = (source == target).then(|| {
        let mut name = target.file_name().map_or_else(OsString::new, OsStr::to_os_string);
        name.push(".tmp");
        target.with_file_name(name)
    });
    let write_path = temp_target.as_deref().unwrap_or(target);

    let output = File::create(write_path).with_context(|| format!("cannot create {}", write_path.display()))?;
    let mut writer = Writer::new(output);
    let mut descriptor = changes.descriptor.as_deref();
    for entry in jar.entries() {
        if added.contains(entry.name) {
            bail!("'{}' is already present in '{}'", entry.name, target.display());
        }
        if entry.name == PLUGIN_XML_ENTRY
            && let Some(text) = descriptor.take()
        {
            writer
                .add(entry.name, text.as_bytes(), crc32fast::hash(text.as_bytes()), true)
                .with_context(|| format!("cannot write '{}' into {}", entry.name, target.display()))?;
            continue;
        }
        let data = jar
            .data(&entry)
            .with_context(|| format!("cannot read '{}' of {}", entry.name, source.display()))?;
        writer
            .add(entry.name, &data, entry.crc, true)
            .with_context(|| format!("cannot copy '{}' into {}", entry.name, target.display()))?;
    }
    if descriptor.is_some() {
        bail!("{} has no {PLUGIN_XML_ENTRY}", source.display());
    }
    for (entry_name, file) in &changes.additions {
        let bytes = fs::read(file).with_context(|| format!("cannot read {}", file.display()))?;
        writer
            .add(entry_name, &bytes, crc32fast::hash(&bytes), true)
            .with_context(|| format!("cannot add '{entry_name}' into {}", target.display()))?;
    }
    writer.close().with_context(|| format!("cannot finish {}", write_path.display()))?;
    drop(jar);

    if let Some(temp) = temp_target {
        fs::rename(&temp, target).with_context(|| format!("cannot replace {} with {}", target.display(), temp.display()))?;
    }
    Ok(())
}
