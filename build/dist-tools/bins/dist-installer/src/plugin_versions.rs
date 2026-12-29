// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The check that each bundled plugin of an installer states the version and the range of its published zip.
//!
//! The composer derives each record of `plugins/plugin-classpath.txt` from the main jar of the plugin. So the check reads
//! this one file and opens no jar.

use std::collections::BTreeMap;
use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml;
use appinfo::plugin_stamps::{CompatibleBuildRange, VersionStamp};
use component::plugin_classpath::{self, PLUGIN_CLASSPATH};
use pluginrepo::plugin_repository::read_stamps_table;

use crate::resolved_layout;
use crate::runtime_layout::RuntimeLayout;

pub(crate) struct Request {
    /// The `resolved-layout.json` of the installer.
    pub(crate) layout: PathBuf,
    /// The runtime module repository layout, which names the plugin directory of each main module.
    pub(crate) content: PathBuf,
    pub(crate) plugin_stamps: PathBuf,
    pub(crate) build_number: String,
    /// The range of a plugin that states none.
    pub(crate) compatible_build_range: CompatibleBuildRange,
}

/// The plugins with another version or range. The error of [`check`] is this type when the check found one.
#[derive(Debug)]
pub(crate) struct Problems(Vec<String>);

impl Problems {
    pub(crate) fn lines(&self) -> &[String] {
        &self.0
    }
}

impl fmt::Display for Problems {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            formatter,
            "{} bundled plugin(s) do not state the version and the range of the published zip:\n{}",
            self.0.len(),
            self.0.join("\n")
        )
    }
}

impl std::error::Error for Problems {}

/// Refuses an installer with a bundled plugin whose record states another version or range than its facts and the build
/// number give. The error names each such plugin.
pub(crate) fn check(request: &Request) -> Result<()> {
    let runtime_layout = RuntimeLayout::read(&request.content)?;
    let stamps = read_stamps_table(&request.plugin_stamps)?;
    let classpath = plugin_classpath_file(&request.layout)?;
    let data = fs::read(&classpath).with_context(|| format!("cannot read {}", classpath.display()))?;
    let records: BTreeMap<&str, &str> = plugin_classpath::read_file(&data)
        .with_context(|| format!("cannot read {}", classpath.display()))?
        .into_iter()
        .map(|record| (record.plugin_directory, record.descriptor))
        .collect();

    let mut problems = Vec::new();
    for plugin in runtime_layout.bundled_plugins()? {
        let module = plugin.main_module;
        let Some(facts) = stamps.get(module) else {
            problems.push(format!("{module}: the stamps table has no line"));
            continue;
        };
        let expected = facts.stamp(&request.build_number, request.compatible_build_range)?;
        let Some(descriptor) = records.get(plugin.directory()?) else {
            problems.push(format!("{module}: {PLUGIN_CLASSPATH} has no record"));
            continue;
        };
        let root = descriptorxml::read(descriptor).with_context(|| format!("cannot read the record of {module}"))?;
        match VersionStamp::read(&root) {
            Some(actual) if actual == expected => {}
            Some(actual) => problems.push(format!("{module}: {actual}, expected {expected}")),
            None => problems.push(format!("{module}: no version and range, expected {expected}")),
        }
    }
    if problems.is_empty() {
        Ok(())
    } else {
        Err(Problems(problems).into())
    }
}

fn plugin_classpath_file(layout: &Path) -> Result<PathBuf> {
    // The composer writes the file, so its entry is a metadata file.
    for entry in resolved_layout::read(layout)?.entries {
        if let resolved_layout::ResolvedLayoutEntry::File { path, source, .. } = entry
            && path == PLUGIN_CLASSPATH
        {
            return Ok(source);
        }
    }
    bail!("{} has no {PLUGIN_CLASSPATH}", layout.display())
}

#[cfg(test)]
mod tests;
