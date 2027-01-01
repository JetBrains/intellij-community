// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The places of the source files of a module in an archive of sources.
//!
//! The Bazel graph knows the files of a module but not the package prefix of a source root. So a source file states its
//! place itself: a Java, Kotlin or Groovy file with its `package` statement, and a form with the class that it binds to.

mod package;

#[cfg(test)]
mod tests;

use std::collections::HashSet;
use std::fs;
use std::path::PathBuf;

use anyhow::{Context as _, Result, anyhow};
use rayon::prelude::*;
use ziparchive::{PlannedZipEntry, S_IFREG, ZipEntryContent, qualify_name};

/// The source files of one module, as `module_sources.bzl` states them.
#[derive(Debug, Default)]
pub struct ModuleSources {
    sources: Vec<String>,
    resources: Vec<ResourceGroup>,
}

#[derive(Debug)]
struct ResourceGroup {
    /// The directory that the archive leaves out, or an empty text.
    root: String,
    /// The directory in the archive, or an empty text.
    prefix: String,
    files: Vec<String>,
}

impl ModuleSources {
    /// Takes the line `<key>=<value>` of `add_module_sources`. It returns `false` for the key of another line.
    pub fn take_line(&mut self, key: &str, value: &str) -> Result<bool> {
        match key {
            "source" => self.sources.push(value.to_owned()),
            "resources" => {
                let (root, prefix) = value
                    .rsplit_once(':')
                    .ok_or_else(|| anyhow!("the resource group '{value}' has no ':'"))?;
                self.resources.push(ResourceGroup {
                    root: root.to_owned(),
                    prefix: prefix.to_owned(),
                    files: Vec::new(),
                });
            }
            "resource" => self
                .resources
                .last_mut()
                .ok_or_else(|| anyhow!("the resource '{value}' is above the first resource group"))?
                .files
                .push(value.to_owned()),
            _ => return Ok(false),
        }
        Ok(true)
    }

    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.sources.is_empty() && self.resources.iter().all(|group| group.files.is_empty())
    }

    /// Whether the module has a file to compile.
    #[must_use]
    pub const fn has_classes(&self) -> bool {
        !self.sources.is_empty()
    }

    /// The archive entry of each file that `filter` takes by its path, in the order of the lines.
    fn entries(&self, filter: impl Fn(&str) -> bool + Sync) -> Result<Vec<PlannedZipEntry>> {
        let mut entries: Vec<PlannedZipEntry> = self
            .sources
            .par_iter()
            .filter(|file| filter(file))
            .map(|file| entry(source_name(file)?, file))
            .collect::<Result<_>>()?;
        for group in &self.resources {
            for file in group.files.iter().filter(|file| filter(file)) {
                // The module jar also skips a file outside the root.
                if let Some(relative) = below(&group.root, file) {
                    entries.push(entry(qualify_name(&group.prefix, relative), file)?);
                }
            }
        }
        Ok(entries)
    }
}

/// The entries of an archive of sources.
#[derive(Default)]
pub struct SourceEntries {
    entries: Vec<PlannedZipEntry>,
    names: HashSet<String>,
}

impl SourceEntries {
    /// Adds each file of a module that `filter` takes by its path.
    ///
    /// Two Kotlin files of one package can have one name, as `adapters.kt` in `expressions` and in `declarations`. The
    /// second one then lies in a directory with the name of its own directory.
    pub fn add_module(&mut self, sources: &ModuleSources, filter: impl Fn(&str) -> bool + Sync) -> Result<()> {
        for mut entry in sources.entries(filter)? {
            if entry.archive_name.ends_with(".kt")
                && self.names.contains(&entry.archive_name)
                && let Some(name) = name_in_own_directory(&entry)
            {
                entry.archive_name = name;
            }
            self.add(entry);
        }
        Ok(())
    }

    /// Adds an entry. Of two entries with one name, the first stays.
    pub fn add(&mut self, entry: PlannedZipEntry) {
        if self.names.insert(entry.archive_name.clone()) {
            self.entries.push(entry);
        }
    }

    #[must_use]
    pub fn into_entries(self) -> Vec<PlannedZipEntry> {
        self.entries
    }
}

fn name_in_own_directory(entry: &PlannedZipEntry) -> Option<String> {
    let ZipEntryContent::File(file) = &entry.content else {
        return None;
    };
    let directory = file.parent()?.file_name()?.to_str()?;
    let (package, name) = entry.archive_name.rsplit_once('/').unwrap_or(("", &entry.archive_name));
    Some(qualify_name(&qualify_name(package, directory), name))
}

fn below<'a>(root: &str, file: &'a str) -> Option<&'a str> {
    if root.is_empty() {
        Some(file)
    } else {
        file.strip_prefix(root)?.strip_prefix('/')
    }
}

fn entry(name: String, file: &str) -> Result<PlannedZipEntry> {
    let size = fs::metadata(file).with_context(|| format!("cannot read {file}"))?.len();
    Ok(PlannedZipEntry {
        archive_name: name,
        content: ZipEntryContent::File(PathBuf::from(file)),
        unix_mode: S_IFREG | 0o644,
        size_hint: size,
    })
}

/// The name of a source file in an archive: the directory of its package and its file name.
fn source_name(file: &str) -> Result<String> {
    let bytes = fs::read(file).with_context(|| format!("cannot read {file}"))?;
    let text = String::from_utf8_lossy(&bytes);
    let package = if file.ends_with(".form") {
        package::of_form(&text).ok_or_else(|| anyhow!("the form {file} binds to no class, so its package is unknown"))?
    } else {
        package::of_source(&text).with_context(|| format!("the package of {file} is unknown"))?
    };
    let name = file.rsplit_once('/').map_or(file, |(_, name)| name);
    Ok(qualify_name(&package.replace('.', "/"), name))
}
