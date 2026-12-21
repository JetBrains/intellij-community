// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Single-pass archive validation for `product-info.json` paths and executable permissions.

use std::collections::{BTreeSet, HashSet};
use std::fmt;
use std::fs::File;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use javaglob::JavaGlob;
use serde::{Deserialize, Serialize};
use tararchive::{TarEntryKind, visit_tar_gz_entries};
use ziparchive::{S_IFDIR, S_IFMT, list_zip_entries, read_zip_entry};

const NATIVE_DIRECTORY_ARGUMENTS: &[&str] = &[
    "-Djna.boot.library.path=",
    "-Dpty4j.preferred.native.folder=",
    "-Dskiko.library.path=",
];

const VALID_OS_NAMES: &[&str] = &["Windows", "macOS", "Linux", "OHOS"];

pub(crate) struct CheckArchiveRequest {
    pub(crate) archive: PathBuf,
    pub(crate) root: String,
    pub(crate) product_info_path: Option<String>,
    pub(crate) is_language_server: bool,
    pub(crate) exec_globs: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CheckArchiveSummary {
    pub(crate) entries: usize,
    pub(crate) matched_exec_files: Vec<String>,
    pub(crate) unmatched_patterns: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) product_info_json: Option<String>,
}

#[derive(Debug)]
pub(crate) struct Problems {
    lines: Vec<String>,
}

impl Problems {
    pub(crate) fn lines(&self) -> &[String] {
        &self.lines
    }
}

impl fmt::Display for Problems {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(formatter, "{}", self.lines.join("\n"))
    }
}

impl std::error::Error for Problems {}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProductInfo {
    svg_icon_path: Option<String>,
    #[serde(default)]
    launch: Vec<LaunchEntry>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LaunchEntry {
    os: String,
    launcher_path: Option<String>,
    java_executable_path: Option<String>,
    vm_options_file_path: Option<String>,
    #[serde(default)]
    additional_jvm_arguments: Vec<String>,
    #[serde(default)]
    custom_commands: Vec<CustomCommand>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CustomCommand {
    #[serde(default)]
    additional_jvm_arguments: Vec<String>,
}

enum ArchiveFormat {
    TarGz,
    Zip,
}

fn detect_archive_format(archive: &Path) -> Result<ArchiveFormat> {
    let name = archive
        .file_name()
        .and_then(|value| value.to_str())
        .map_or_default(str::to_ascii_lowercase);
    if name.ends_with(".tar.gz") || name.ends_with(".tgz") {
        Ok(ArchiveFormat::TarGz)
    } else if name.ends_with(".zip") || name.ends_with(".sit") || name.ends_with(".jar") {
        Ok(ArchiveFormat::Zip)
    } else {
        bail!(
            "unsupported archive format for {}: expected .tar.gz, .tgz, .zip, .sit, or .jar",
            archive.display()
        )
    }
}

struct ScannedArchive {
    entry_count: usize,
    file_entries: BTreeSet<String>,
    dir_entries: BTreeSet<String>,
    product_info_bytes: Option<Vec<u8>>,
    matched_exec_files: Vec<String>,
    missing_exec_files: Vec<String>,
    unmatched_patterns: Vec<String>,
}

pub(crate) fn check(request: &CheckArchiveRequest) -> Result<CheckArchiveSummary> {
    let format = detect_archive_format(&request.archive)?;
    let root = normalize_archive_path(&request.root);
    let product_info_entry = request.product_info_path.as_deref().map(|rel| join_canonical_path(&root, rel));

    let compiled_globs: Vec<JavaGlob> = request
        .exec_globs
        .iter()
        .map(|pattern| JavaGlob::compile(pattern))
        .collect::<Result<_>>()?;

    let scanned = match format {
        ArchiveFormat::TarGz => scan_tar_gz(
            &request.archive,
            &root,
            product_info_entry.as_deref(),
            &request.exec_globs,
            &compiled_globs,
        )?,
        ArchiveFormat::Zip => scan_zip(
            &request.archive,
            &root,
            product_info_entry.as_deref(),
            &request.exec_globs,
            &compiled_globs,
        )?,
    };

    let mut problems: Vec<String> = Vec::new();

    if !scanned.missing_exec_files.is_empty() {
        for missing in &scanned.missing_exec_files {
            problems.push(format!(
                "Missing executable permissions in {} for: {missing}",
                request.archive.display()
            ));
        }
    }

    let product_info_json = if let Some(expected_entry) = &product_info_entry {
        let Some(bytes) = scanned.product_info_bytes else {
            bail!(
                "Failed to validate product-info.json: cannot find '{expected_entry}' in {}",
                request.archive.display()
            );
        };
        let text = String::from_utf8(bytes).with_context(|| {
            format!(
                "product-info.json at '{expected_entry}' in {} is not valid UTF-8",
                request.archive.display()
            )
        })?;
        let product_info_dir = expected_entry.rsplit_once('/').map_or("", |(dir, _)| dir);
        validate_product_info(
            &text,
            product_info_dir,
            &request.archive,
            &scanned.file_entries,
            &scanned.dir_entries,
            request.is_language_server,
            &mut problems,
        )?;
        Some(text)
    } else {
        None
    };

    if !problems.is_empty() {
        return Err(Problems { lines: problems }.into());
    }

    Ok(CheckArchiveSummary {
        entries: scanned.entry_count,
        matched_exec_files: scanned.matched_exec_files,
        unmatched_patterns: scanned.unmatched_patterns,
        product_info_json,
    })
}

fn scan_tar_gz(
    archive: &Path,
    root: &str,
    product_info_entry: Option<&str>,
    raw_globs: &[String],
    compiled_globs: &[JavaGlob],
) -> Result<ScannedArchive> {
    let mut file_entries = BTreeSet::new();
    let mut dir_entries = BTreeSet::new();
    let mut entry_count = 0usize;
    let mut product_info_bytes = None;
    let mut matched_pattern = vec![false; compiled_globs.len()];
    let mut matched_exec_files = Vec::new();
    let mut missing_exec_files = Vec::new();

    visit_tar_gz_entries(archive, |entry, reader| {
        let normalized = normalize_archive_path(&entry.path);
        let is_dir = matches!(entry.kind, TarEntryKind::Directory(_));
        if !normalized.is_empty() {
            entry_count += 1;
            if is_dir {
                dir_entries.insert(normalized.clone());
            } else {
                file_entries.insert(normalized.clone());
            }
        }
        if !is_dir && product_info_entry == Some(normalized.as_str()) {
            let mut bytes = Vec::new();
            reader
                .read_to_end(&mut bytes)
                .with_context(|| format!("cannot read '{normalized}' from {}", archive.display()))?;
            product_info_bytes = Some(bytes);
        }
        let is_executable = match entry.kind {
            TarEntryKind::Directory(_) => return Ok(()),
            TarEntryKind::File(mode) => (mode & 0o100) != 0,
            TarEntryKind::Link(_) => true,
        };
        check_exec_match(
            &normalized,
            root,
            is_executable,
            compiled_globs,
            &mut matched_pattern,
            &mut matched_exec_files,
            &mut missing_exec_files,
        );
        Ok(())
    })?;

    let unmatched_patterns = collect_unmatched(raw_globs, &matched_pattern);
    Ok(ScannedArchive {
        entry_count,
        file_entries,
        dir_entries,
        product_info_bytes,
        matched_exec_files,
        missing_exec_files,
        unmatched_patterns,
    })
}

fn scan_zip(
    archive: &Path,
    root: &str,
    product_info_entry: Option<&str>,
    raw_globs: &[String],
    compiled_globs: &[JavaGlob],
) -> Result<ScannedArchive> {
    let entries = list_zip_entries(archive)?;
    let mut file_entries = BTreeSet::new();
    let mut dir_entries = BTreeSet::new();
    let mut entry_count = 0usize;
    let mut product_info_location = None;
    let mut matched_pattern = vec![false; compiled_globs.len()];
    let mut matched_exec_files = Vec::new();
    let mut missing_exec_files = Vec::new();

    for entry in &entries {
        let is_dir = entry.name.ends_with('/') || (entry.unix_mode & S_IFMT) == S_IFDIR;
        let normalized = normalize_archive_path(&entry.name);
        if !normalized.is_empty() {
            entry_count += 1;
            if is_dir {
                dir_entries.insert(normalized.clone());
            } else {
                file_entries.insert(normalized.clone());
            }
        }
        if !is_dir && product_info_entry == Some(normalized.as_str()) && product_info_location.is_none() {
            product_info_location = Some(entry);
        }
        if is_dir {
            continue;
        }
        let is_executable = (entry.unix_mode & 0o100) != 0;
        check_exec_match(
            &normalized,
            root,
            is_executable,
            compiled_globs,
            &mut matched_pattern,
            &mut matched_exec_files,
            &mut missing_exec_files,
        );
    }

    let product_info_bytes = if let Some(location) = product_info_location {
        let mut zip_file = File::open(archive).with_context(|| format!("cannot open {}", archive.display()))?;
        Some(read_zip_entry(&mut zip_file, archive, location)?)
    } else {
        None
    };

    let unmatched_patterns = collect_unmatched(raw_globs, &matched_pattern);
    Ok(ScannedArchive {
        entry_count,
        file_entries,
        dir_entries,
        product_info_bytes,
        matched_exec_files,
        missing_exec_files,
        unmatched_patterns,
    })
}

fn check_exec_match(
    normalized: &str,
    root: &str,
    is_executable: bool,
    compiled_globs: &[JavaGlob],
    matched_pattern: &mut [bool],
    matched_exec_files: &mut Vec<String>,
    missing_exec_files: &mut Vec<String>,
) {
    if compiled_globs.is_empty() {
        return;
    }
    let Some(relative) = strip_root_prefix(normalized, root) else {
        return;
    };
    let mut matched_any = false;
    for (index, glob) in compiled_globs.iter().enumerate() {
        if glob.matches(relative) {
            matched_pattern[index] = true;
            matched_any = true;
        }
    }
    if matched_any {
        matched_exec_files.push(normalized.to_owned());
        if !is_executable {
            missing_exec_files.push(normalized.to_owned());
        }
    }
}

fn collect_unmatched(raw_globs: &[String], matched_pattern: &[bool]) -> Vec<String> {
    raw_globs
        .iter()
        .zip(matched_pattern.iter())
        .filter(|&(_, &matched)| !matched)
        .map(|(pattern, _)| pattern.clone())
        .collect()
}

fn validate_product_info(
    json_text: &str,
    product_info_dir: &str,
    archive: &Path,
    file_entries: &BTreeSet<String>,
    dir_entries: &BTreeSet<String>,
    is_language_server: bool,
    problems: &mut Vec<String>,
) -> Result<()> {
    let info: ProductInfo =
        serde_json::from_str(json_text).with_context(|| format!("cannot parse product-info.json in {}", archive.display()))?;

    if !is_language_server && let Some(svg_path) = &info.svg_icon_path {
        check_file_exists(file_entries, product_info_dir, svg_path, "svg icon", archive, problems);
    }

    for item in &info.launch {
        if !VALID_OS_NAMES.contains(&item.os.as_str()) {
            problems.push(format!("Incorrect OS name '{}' in product-info.json", item.os));
        }
        if let Some(path) = &item.launcher_path {
            check_file_exists(
                file_entries,
                product_info_dir,
                path,
                &format!("{} launcher", item.os),
                archive,
                problems,
            );
        }
        if let Some(path) = &item.java_executable_path {
            check_file_exists(
                file_entries,
                product_info_dir,
                path,
                &format!("{} java executable", item.os),
                archive,
                problems,
            );
        }
        if let Some(path) = &item.vm_options_file_path {
            check_file_exists(
                file_entries,
                product_info_dir,
                path,
                &format!("{} VM options file", item.os),
                archive,
                problems,
            );
        }

        let mut seen_dirs = HashSet::new();
        let all_args = item
            .additional_jvm_arguments
            .iter()
            .chain(item.custom_commands.iter().flat_map(|cmd| cmd.additional_jvm_arguments.iter()));
        for argument in all_args {
            match native_directory_of_argument(argument, is_language_server) {
                Ok(Some(dir)) => {
                    if seen_dirs.insert(dir.clone()) {
                        check_directory_exists(
                            file_entries,
                            dir_entries,
                            product_info_dir,
                            &dir,
                            &format!("{} native library directory", item.os),
                            archive,
                            problems,
                        );
                    }
                }
                Ok(None) => {}
                Err(message) => problems.push(message),
            }
        }
    }

    Ok(())
}

fn check_file_exists(
    file_entries: &BTreeSet<String>,
    base_dir: &str,
    rel_path: &str,
    description: &str,
    archive: &Path,
    problems: &mut Vec<String>,
) {
    let target = join_canonical_path(base_dir, rel_path);
    if !file_entries.contains(&target) {
        problems.push(format!(
            "Incorrect path to {description} '{rel_path}' in product-info.json: '{target}' does not exist in {}",
            archive.display()
        ));
    }
}

fn check_directory_exists(
    file_entries: &BTreeSet<String>,
    dir_entries: &BTreeSet<String>,
    base_dir: &str,
    rel_path: &str,
    description: &str,
    archive: &Path,
    problems: &mut Vec<String>,
) {
    let target = join_canonical_path(base_dir, rel_path);
    let prefix = format!("{target}/");
    let has_child = has_entry_with_prefix(file_entries, &prefix) || has_entry_with_prefix(dir_entries, &prefix);
    if !has_child && !dir_entries.contains(&target) {
        problems.push(format!(
            "Incorrect path to {description} '{rel_path}' in product-info.json: directory '{target}' does not exist in {}",
            archive.display()
        ));
    }
}

fn has_entry_with_prefix(entries: &BTreeSet<String>, prefix: &str) -> bool {
    entries
        .range::<str, _>((std::ops::Bound::Included(prefix), std::ops::Bound::Unbounded))
        .next()
        .is_some_and(|entry| entry.starts_with(prefix))
}

fn native_directory_of_argument(argument: &str, is_language_server: bool) -> std::result::Result<Option<String>, String> {
    let Some(value) = NATIVE_DIRECTORY_ARGUMENTS.iter().find_map(|prefix| argument.strip_prefix(prefix)) else {
        return Ok(None);
    };
    let macros: &[(&str, &str)] = &[
        ("$APP_PACKAGE/Contents/", if is_language_server { "" } else { "../" }),
        ("$APP_PACKAGE/", ""),
        ("$IDE_HOME/", ""),
        ("%IDE_HOME%/", ""),
    ];
    for &(macro_prefix, home) in macros {
        if let Some(rest) = value.strip_prefix(macro_prefix) {
            return Ok(Some(format!("{home}{rest}")));
        }
    }
    Err(format!(
        "The JVM argument '{argument}' in product-info.json has no home macro, so the directory cannot be checked"
    ))
}

fn normalize_archive_path(raw: &str) -> String {
    let mut path = raw.trim_matches('/');
    while let Some(stripped) = path.strip_prefix("./") {
        path = stripped.trim_start_matches('/');
    }
    if path == "." {
        return String::new();
    }
    path.to_owned()
}

fn strip_root_prefix<'a>(path: &'a str, root: &str) -> Option<&'a str> {
    if root.is_empty() {
        Some(path)
    } else {
        path.strip_prefix(root)?.strip_prefix('/')
    }
}

fn join_canonical_path(parent: &str, child: &str) -> String {
    let mut parts: Vec<&str> = Vec::new();
    for segment in parent.split('/').chain(child.split('/')) {
        match segment {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            other => parts.push(other),
        }
    }
    parts.join("/")
}

#[cfg(test)]
mod tests;
