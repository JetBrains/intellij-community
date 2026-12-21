// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Parallel `.win.zip` and `.mac.zip` installer archives (with and without bundled runtime) built from a Bazel export
//! and `local-layout.json`.

use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use appinfo::ApplicationInfo;
use component::layout::{read_layout, read_resolved_layout};
use homestage::home::{ExportLinks, Metadata, export_home, layout_home_prefix, plan_home, plan_resolved_home};
use homestage::join_slash;
use ziparchive::{
    LINK_MODE, PlannedZipEntry, S_IFLNK, S_IFREG, ZipEntryContent, qualify_name, read_central_directory, validate_root, write_planned_zip,
};

use crate::tar_export::ArchiveSource;

const SHOWN_DIFFERENCES: usize = 20;

/// Options for [`write_zip_archive`] and [`check_zip_archive`].
pub(crate) struct ZipArchiveOptions<'a> {
    /// Export + local layout, or a zero-copy `resolved-layout.json`.
    pub(crate) source: ArchiveSource<'a>,
    /// Optional root prefix inside the archive (empty for Windows, `<App>.app/Contents` for macOS).
    pub(crate) root: &'a str,
    /// Modification time of every entry, in seconds since the Unix epoch.
    pub(crate) mtime: u64,
    /// When set, excludes `jbr/**` and replaces `product-info.json` (`Resources/product-info.json` on macOS) with this file.
    pub(crate) without_runtime: Option<&'a Path>,
    /// Optional runtime paths to exclude (relative to `jbr/` on Windows or `jbr/Contents/Home/` on macOS).
    pub(crate) excluded_runtime_paths: &'a [String],
    /// Deflate compression level (`0..=9`; `6` is default).
    pub(crate) compression_level: u32,
    /// Output `.zip` archive path.
    pub(crate) out: &'a Path,
}

struct PlannedExportEntry {
    entry: PlannedZipEntry,
    /// Path relative to the IDE home (`Contents` on macOS, root on Windows).
    home_relative: String,
}

/// Computes the macOS zip root directory `<FullProductName>[ <Major>.<MinorMain> EAP].app/Contents` from
/// `ApplicationInfo.xml`, matching `MacDistributionCustomizer.getRootDirectoryName` and `MacDistributionBuilder.getMacZipRoot`.
pub(crate) fn mac_zip_root(application_info: &Path, mtime: i64) -> Result<String> {
    let app = ApplicationInfo::load(application_info, &[], None, mtime)?;
    let suffix = if app.is_eap {
        format!(" {}.{} EAP", app.major_version, app.minor_version_main_part)
    } else {
        String::new()
    };
    Ok(format!("{}{suffix}.app/Contents", app.full_product_name))
}

/// Writes a `.win.zip` or `.mac.zip` archive in parallel batches with deterministic entries.
pub(crate) fn write_zip_archive(options: &ZipArchiveOptions<'_>) -> Result<()> {
    validate_root(options.root)?;
    if options.compression_level > 9 {
        bail!("--compression-level={} must be between 0 and 9", options.compression_level);
    }
    let (_, planned) = plan_zip_entries(options)?;
    let planned: Vec<PlannedZipEntry> = planned.into_iter().map(|item| item.entry).collect();
    write_planned_zip(&planned, options.mtime, options.compression_level, options.out)
}

/// Validates that the archive at `options.out` matches the planned entries (names, symlink types, executable bits, and
/// `product-info.json` paths).
pub(crate) fn check_zip_archive(options: &ZipArchiveOptions<'_>) -> Result<()> {
    validate_root(options.root)?;
    let (prefix, planned) = plan_zip_entries(options)?;
    let expected: BTreeMap<&str, &PlannedZipEntry> = planned.iter().map(|item| (item.entry.archive_name.as_str(), &item.entry)).collect();

    let actual = read_central_directory(options.out)?;
    let mut differences = Vec::new();
    let mut actual_map: BTreeMap<&str, u32> = BTreeMap::new();
    for (name, unix_mode) in &actual {
        if actual_map.insert(name.as_str(), *unix_mode).is_some() {
            differences.push(format!("duplicate entry {name}"));
        }
    }

    for (name, entry) in &expected {
        match actual_map.get(name) {
            None => differences.push(format!("missing entry {name}")),
            Some(&actual_mode) => {
                if actual_mode != entry.unix_mode {
                    differences.push(format!(
                        "mode mismatch for {name}: expected {:#o}, got {:#o}",
                        entry.unix_mode, actual_mode
                    ));
                }
            }
        }
    }
    for name in actual_map.keys() {
        if !expected.contains_key(name) {
            differences.push(format!("unexpected entry {name}"));
        }
    }

    if !differences.is_empty() {
        let shown: Vec<&str> = differences.iter().take(SHOWN_DIFFERENCES).map(String::as_str).collect();
        bail!(
            "{} differs from the export in {} way(s):\n  {}",
            options.out.display(),
            differences.len(),
            shown.join("\n  ")
        );
    }

    // Verify `product-info.json` exists in the archive and is valid JSON with matching launch paths.
    let product_info_rel = if prefix == "Contents" {
        "Resources/product-info.json"
    } else {
        "product-info.json"
    };
    let product_info_archive_name = qualify_name(options.root, product_info_rel);
    let Some(product_info_entry) = expected.get(product_info_archive_name.as_str()) else {
        bail!("{} does not contain {product_info_archive_name}", options.out.display());
    };
    let ZipEntryContent::File(product_info_source) = &product_info_entry.content else {
        bail!("{product_info_archive_name} must be a regular file");
    };
    let text = fs::read_to_string(product_info_source).with_context(|| format!("cannot read {}", product_info_source.display()))?;
    let json: serde_json::Value =
        serde_json::from_str(&text).with_context(|| format!("{} is not valid JSON", product_info_source.display()))?;
    if let Some(launches) = json.get("launch").and_then(serde_json::Value::as_array) {
        let home_entries: HashSet<&str> = planned.iter().map(|item| item.home_relative.as_str()).collect();
        for launch in launches {
            for field in ["launcherPath", "javaExecutablePath", "vmOptionsFilePath"] {
                if let Some(raw_path) = launch.get(field).and_then(serde_json::Value::as_str) {
                    let normalized = normalize_launch_path(&prefix, raw_path);
                    if !home_entries.contains(normalized.as_str()) {
                        bail!(
                            "product-info.json references {field}={raw_path:?} ({normalized}), which is absent from {}",
                            options.out.display()
                        );
                    }
                }
            }
        }
    }
    Ok(())
}

fn normalize_launch_path(prefix: &str, raw_path: &str) -> String {
    if prefix == "Contents" {
        // On macOS, `product-info.json` sits in `Contents/Resources/` and launch paths start with `../`.
        raw_path.strip_prefix("../").unwrap_or(raw_path).to_owned()
    } else {
        raw_path.to_owned()
    }
}

fn plan_zip_entries(options: &ZipArchiveOptions<'_>) -> Result<(String, Vec<PlannedExportEntry>)> {
    let (prefix, source_label, planned_files, planned_links) = match options.source {
        ArchiveSource::Export { export, layout } => {
            let prefix = layout_home_prefix(layout).to_owned();
            let parsed_layout = read_layout(layout)?;
            let export_home = export_home(export, &prefix)?;
            let plan = plan_home(&export_home, &parsed_layout, Metadata::LeaveOutDev, ExportLinks::Staged)?;
            let label = export_home.display().to_string();
            let files: Vec<(String, std::path::PathBuf, u32)> = plan
                .files
                .into_iter()
                .map(|job| {
                    let source = join_slash(&export_home, &job.path);
                    (job.path, source, job.mode)
                })
                .collect();
            (prefix, label, files, plan.links)
        }
        ArchiveSource::ResolvedLayout(layout_file) => {
            let layout = read_resolved_layout(layout_file)?;
            let prefix = layout.home_prefix.clone();
            let plan = plan_resolved_home(&layout, Metadata::LeaveOutDev)?;
            let files: Vec<(String, std::path::PathBuf, u32)> =
                plan.files.into_iter().map(|job| (job.path, job.source, job.mode)).collect();
            (prefix, layout_file.display().to_string(), files, plan.links)
        }
    };
    let is_macos = prefix == "Contents";
    let product_info_rel = if is_macos {
        "Resources/product-info.json"
    } else {
        "product-info.json"
    };

    let runtime_exclude_prefix = if is_macos { "jbr/Contents/Home/" } else { "jbr/" };
    let excluded_runtime: HashSet<String> = options
        .excluded_runtime_paths
        .iter()
        .map(|item| format!("{runtime_exclude_prefix}{}", item.trim_start_matches('/')))
        .collect();

    let mut entries = Vec::with_capacity(planned_files.len() + planned_links.len());
    for (path, file_source, file_mode) in planned_files {
        if is_skipped_path(&path, options.without_runtime.is_some(), &excluded_runtime) {
            continue;
        }
        let source = if let Some(replacement) = options.without_runtime
            && path == product_info_rel
        {
            replacement.to_path_buf()
        } else {
            file_source
        };
        let size_hint = fs::metadata(&source).map_or(0, |meta| meta.len());
        let mode = if is_macos { file_mode & 0o777 } else { 0o644 };
        entries.push(PlannedExportEntry {
            entry: PlannedZipEntry {
                archive_name: qualify_name(options.root, &path),
                content: ZipEntryContent::File(source),
                unix_mode: S_IFREG | mode,
                size_hint,
            },
            home_relative: path,
        });
    }
    let mut unsupported_links = Vec::new();
    for (path, target) in planned_links {
        if is_skipped_path(&path, options.without_runtime.is_some(), &excluded_runtime) {
            continue;
        }
        if !is_macos {
            unsupported_links.push(path);
            continue;
        }
        let size_hint = target.len() as u64;
        entries.push(PlannedExportEntry {
            entry: PlannedZipEntry {
                archive_name: qualify_name(options.root, &path),
                content: ZipEntryContent::Symlink(target),
                unix_mode: S_IFLNK | LINK_MODE,
                size_hint,
            },
            home_relative: path,
        });
    }
    if !unsupported_links.is_empty() {
        unsupported_links.sort();
        let shown: Vec<&str> = unsupported_links.iter().take(SHOWN_DIFFERENCES).map(String::as_str).collect();
        bail!(
            "Windows ZIP archive export {source_label} contains {} symbolic link(s), which Windows archives do not support: {}",
            unsupported_links.len(),
            shown.join(", ")
        );
    }

    entries.sort_by(|first, second| first.entry.archive_name.cmp(&second.entry.archive_name));
    if is_macos {
        let unexpected_root_entries: Vec<&str> = entries
            .iter()
            .filter_map(|item| {
                let path = item.home_relative.as_str();
                (!path.contains('/') && path != "Info.plist").then_some(path)
            })
            .collect();
        if !unexpected_root_entries.is_empty() {
            let shown: Vec<&str> = unexpected_root_entries.iter().take(SHOWN_DIFFERENCES).copied().collect();
            bail!(
                "Only Info.plist is allowed in Contents/ of {source_label}, but found {} unexpected entry(ies): {}",
                unexpected_root_entries.len(),
                shown.join(", ")
            );
        }
    }
    Ok((prefix, entries))
}

fn is_skipped_path(relative: &str, without_runtime: bool, excluded_runtime: &HashSet<String>) -> bool {
    if relative.rsplit('/').next() == Some(".DS_Store") {
        return true;
    }
    if without_runtime && (relative == "jbr" || relative.starts_with("jbr/")) {
        return true;
    }
    if excluded_runtime.contains(relative) {
        return true;
    }
    false
}

#[cfg(test)]
mod tests;
