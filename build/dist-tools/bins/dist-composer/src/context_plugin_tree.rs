// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! One subtree of the plugin directory of a component in a context plugin pool, as one directory artifact.
//!
//! A pool places each plugin at `<pool>/<directory>`, and IDE Starter takes that path as the plugin directory. The
//! analysis does not know where an `ij_plugin` component places its content module jars, so the rule cannot link each
//! file at its destination. The rule links the tree at the tree prefix, such as `plugins/<directory>/lib`, and the
//! composer copies every file of the component manifest below that prefix into the artifact. The rule links the other
//! files of the plugin directory itself, so the composer skips them.
//!
//! A copy is a clone where the file system can make one. A file gets the mode 0755 when its entry is executable or
//! states an executable exact mode, and 0644 otherwise. A directory gets the mode 0755. The copy follows a staging link
//! of a source, because a Bazel sandbox stages each input as a link.

use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use component::manifest::{self, ComponentEntry, ComponentManifest};
use component::paths;

/// The mode bits that make a file executable.
const EXECUTABLE_BITS: u32 = 0o111;

/// Reads the manifest and writes the files below `tree_prefix` into the empty directory `output`.
pub(crate) fn write_tree(output: &Path, tree_prefix: &str, manifest_file: &Path) -> Result<()> {
    let manifest = manifest::read_component_manifest(manifest_file)?;
    copy_tree(output, tree_prefix, &manifest)
}

/// Copies each file of `manifest` below `tree_prefix` into `output`, at its path below the prefix. An entry of the plugin
/// directory outside the prefix is skipped.
///
/// It refuses a prefix that is not `plugins/<directory>/<path>`, an entry outside the plugin directory, a link below the
/// prefix, no file below the prefix, and an output that holds an entry.
pub(crate) fn copy_tree(output: &Path, tree_prefix: &str, manifest: &ComponentManifest) -> Result<()> {
    let plugin_directory = distpath::validate_path(tree_prefix)
        .ok()
        .and_then(|()| tree_prefix.strip_prefix("plugins/"))
        .and_then(|rest| rest.split_once('/'))
        .map(|(directory, _)| format!("plugins/{directory}"));
    let Some(plugin_directory) = plugin_directory else {
        bail!("--tree-prefix must be `plugins/<directory>/<path>`, not {tree_prefix:?}");
    };
    let plugin_prefix = format!("{plugin_directory}/");
    let prefix = format!("{tree_prefix}/");
    let mut files = 0usize;
    let mut directories = Vec::new();
    let mut copies = Vec::new();
    for entry in &manifest.entries {
        let path = entry.relative_path();
        if path != plugin_directory && !path.starts_with(&plugin_prefix) {
            bail!(
                "The component '{}' places '{path}', which is not below {plugin_directory}",
                manifest.kind
            );
        }
        let Some(relative) = path.strip_prefix(&prefix) else {
            continue;
        };
        match entry {
            ComponentEntry::ComponentFile {
                source, executable, mode, ..
            } => {
                files += 1;
                let executable = *executable || mode.is_some_and(|mode| mode & EXECUTABLE_BITS != 0);
                copies.push((relative, source.as_str(), executable));
            }
            ComponentEntry::Directory { .. } => directories.push(relative),
            ComponentEntry::Symlink { .. } => {
                bail!(
                    "The component '{}' places the link '{path}', and a plugin tree holds no link",
                    manifest.kind
                );
            }
        }
    }
    if files == 0 {
        bail!("The component '{}' places no file below {tree_prefix}", manifest.kind);
    }
    check_empty(output)?;
    for relative in directories {
        create_directories(output, relative)?;
    }
    for (relative, source, executable) in copies {
        let destination = output.join(paths::host_path(relative)?);
        if let Some((parent, _)) = relative.rsplit_once('/') {
            create_directories(output, parent)?;
        }
        let source = paths::absolute_path(source)?;
        fscopy::copy_with_mode(&source, &destination, executable, None)
            .with_context(|| format!("copy {} to {relative}", source.display()))?;
    }
    Ok(())
}

/// Refuses an output that is no directory or that holds an entry. Bazel creates the directory of a declared tree
/// artifact empty, so an entry is a defect of the caller.
fn check_empty(output: &Path) -> Result<()> {
    let mut entries = fs::read_dir(output).with_context(|| format!("read {}", output.display()))?;
    if entries.next().is_some() {
        bail!("The plugin tree {} is not empty", output.display());
    }
    Ok(())
}

/// Creates each missing directory of `relative` below `root` with the mode 0755.
fn create_directories(root: &Path, relative: &str) -> Result<()> {
    let mut current = root.to_path_buf();
    for name in relative.split('/') {
        current.push(name);
        match fs::symlink_metadata(&current) {
            Ok(metadata) if metadata.is_dir() => {}
            Ok(_) => bail!("{} is not a directory", current.display()),
            Err(_) => {
                fs::create_dir(&current).with_context(|| format!("create {}", current.display()))?;
                fscopy::set_mode(&current, 0o755)?;
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests;
