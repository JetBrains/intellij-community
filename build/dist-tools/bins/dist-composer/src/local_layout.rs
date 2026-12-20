//! The writer of `local-layout.json` for local launch metadata. [`component::layout`] holds the types and the reader.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use component::layout::{
    CORE_CLASSPATH_FILE, FINGERPRINT_FILE, LOCAL_LAYOUT_FILE, LOCAL_LAYOUT_VERSION, LocalFileKind, LocalLayout, LocalLayoutFile,
    RESOLVED_LAYOUT_VERSION, ResolvedLayout, ResolvedLayoutEntry,
};
use component::manifest::{self, ComponentEntry, ComponentManifest};
use component::paths;
use component::plugin_classpath::PLUGIN_CLASSPATH;

use crate::compose::ReplacedFiles;

/// The bytes of the local layout. The caller checked the destinations with `compose::validate_destinations`.
///
/// Every entry lists `path`, `runfile`, `symlinkTarget`, `executable` and `mode`, `null` included, `hash` only for a
/// runfile, and `kind` only for a directory. The metadata list names the files that the composer writes beside the layout.
pub(crate) fn encode_local_layout(
    components: &[&ComponentManifest],
    source_runfiles: &BTreeMap<PathBuf, String>,
    has_plugin_classpath: bool,
    source_directory_runfiles: Option<&BTreeMap<PathBuf, String>>,
) -> Result<Vec<u8>> {
    let mut files = Vec::new();
    for entry in components.iter().flat_map(|component| &component.entries) {
        let path = entry.relative_path().to_owned();
        files.push(match entry {
            ComponentEntry::Directory { mode, .. } => LocalLayoutFile {
                path,
                mode: Some(*mode),
                kind: Some(LocalFileKind::Directory),
                ..LocalLayoutFile::default()
            },
            ComponentEntry::Symlink { symlink_target, .. } => LocalLayoutFile {
                path,
                symlink_target: Some(symlink_target.clone()),
                ..LocalLayoutFile::default()
            },
            ComponentEntry::ComponentFile {
                source,
                executable,
                mode,
                hash,
                ..
            } => LocalLayoutFile {
                runfile: Some(resolve_source_runfile(source, source_runfiles, source_directory_runfiles, &path)?),
                path,
                executable: *executable,
                mode: mode.filter(|&mode| mode != manifest::conventional_mode(*executable)),
                hash: Some(*hash),
                ..LocalLayoutFile::default()
            },
        });
    }
    let mut metadata = vec![CORE_CLASSPATH_FILE.to_owned(), FINGERPRINT_FILE.to_owned()];
    if has_plugin_classpath {
        metadata.push(PLUGIN_CLASSPATH.to_owned());
    }
    let layout = LocalLayout {
        version: LOCAL_LAYOUT_VERSION,
        files,
        metadata,
    };
    Ok(serde_json::to_vec(&layout).expect("a layout always encodes"))
}

/// Writes `local-layout.json` into `target`, which must exist.
pub(crate) fn write_local_layout(
    components: &[&ComponentManifest],
    target: &Path,
    source_runfiles: &BTreeMap<PathBuf, String>,
    has_plugin_classpath: bool,
    source_directory_runfiles: Option<&BTreeMap<PathBuf, String>>,
) -> Result<()> {
    let content = encode_local_layout(components, source_runfiles, has_plugin_classpath, source_directory_runfiles)?;
    let file = target.join(LOCAL_LAYOUT_FILE);
    std::fs::write(&file, content).with_context(|| file.display().to_string())
}

/// Encodes `resolved-layout.json` from the component manifests, replacements, and composer metadata paths.
pub(crate) fn encode_resolved_layout(
    components: &[&ComponentManifest],
    replaced: &ReplacedFiles<'_>,
    home_prefix: &str,
    home_exec_path: &str,
    has_plugin_classpath: bool,
) -> Vec<u8> {
    let mut entries = Vec::new();
    for entry in components.iter().flat_map(|component| &component.entries) {
        let path = entry.relative_path().to_owned();
        entries.push(match entry {
            ComponentEntry::Directory { mode, .. } => ResolvedLayoutEntry::Directory { path, mode: *mode },
            ComponentEntry::Symlink { symlink_target, .. } => ResolvedLayoutEntry::Symlink {
                path,
                symlink_target: symlink_target.clone(),
            },
            ComponentEntry::ComponentFile {
                source,
                executable,
                mode,
                hash,
                ..
            } => {
                let effective_mode = mode.unwrap_or_else(|| manifest::conventional_mode(*executable));
                let (resolved_source, resolved_hash) = match replaced.get(path.as_str()) {
                    Some(rep) => (rep.exec_path.to_owned(), rep.hash),
                    None => (source.replace('\\', "/"), *hash),
                };
                ResolvedLayoutEntry::File {
                    path,
                    source: resolved_source,
                    mode: effective_mode,
                    executable: *executable,
                    hash: Some(resolved_hash),
                    metadata: false,
                }
            }
        });
    }
    let metadata_mode = manifest::conventional_mode(false);
    let mut metadata_paths = vec![CORE_CLASSPATH_FILE, FINGERPRINT_FILE];
    if has_plugin_classpath {
        metadata_paths.push(PLUGIN_CLASSPATH);
    }
    for meta_path in metadata_paths {
        entries.push(ResolvedLayoutEntry::File {
            path: meta_path.to_owned(),
            source: format!("{home_exec_path}/{meta_path}"),
            mode: metadata_mode,
            executable: false,
            hash: None,
            metadata: true,
        });
    }
    let layout = ResolvedLayout {
        version: RESOLVED_LAYOUT_VERSION,
        home_prefix: home_prefix.to_owned(),
        entries,
    };
    serde_json::to_vec(&layout).expect("a resolved layout always encodes")
}

/// Writes `resolved-layout.json` to `output`.
pub(crate) fn write_resolved_layout(
    components: &[&ComponentManifest],
    replaced: &ReplacedFiles<'_>,
    home_prefix: &str,
    home_exec_path: &str,
    has_plugin_classpath: bool,
    output: &Path,
) -> Result<()> {
    let content = encode_resolved_layout(components, replaced, home_prefix, home_exec_path, has_plugin_classpath);
    if let Some(parent) = output.parent() {
        filemeta::create_dir_all_0755(parent)?;
    }
    std::fs::write(output, content).with_context(|| output.display().to_string())
}

/// The runfile of a source: an exact file declaration, or a file inside the deepest declared directory. The keys of
/// both maps are absolute paths. The function looks up each ancestor of the source, the deepest first.
pub(crate) fn resolve_source_runfile(
    source: &str,
    files: &BTreeMap<PathBuf, String>,
    directories: Option<&BTreeMap<PathBuf, String>>,
    name: &str,
) -> Result<String> {
    let Ok(absolute) = paths::absolute_path(source) else {
        bail!("Dev-build component entry '{name}' has an unsafe source: {source}");
    };
    if let Some(exact) = files.get(&absolute) {
        distpath::validate_path(exact)?;
        return Ok(exact.clone());
    }
    let directory = directories.and_then(|directories| {
        absolute
            .ancestors()
            .skip(1)
            .find_map(|ancestor| directories.get(ancestor).map(|runfile| (ancestor, runfile)))
    });
    let Some((directory, runfile)) = directory else {
        bail!("Dev-build component entry '{name}' names an undeclared source: {source}");
    };
    distpath::validate_path(runfile)?;
    let child = absolute
        .strip_prefix(directory)
        .ok()
        .and_then(distpath::slash_path)
        .unwrap_or_default();
    distpath::validate_path(&child)?;
    Ok(format!("{runfile}/{child}"))
}

#[cfg(test)]
mod tests;
