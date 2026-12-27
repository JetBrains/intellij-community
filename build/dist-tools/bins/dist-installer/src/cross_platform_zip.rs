// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Cross-platform portable `.zip` assembly from JPS distribution directories.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use javaglob::JavaGlob;
use serde::Deserialize;
use walkdir::WalkDir;
use ziparchive::cross_platform::{
    CLION_NON_CONFLICTING_BIN_DIRS, PlatformKey, TargetArch, TargetOs, TempDirGuard, insert_file_entry, insert_symlink_entry,
    is_skipped_bin_entry, is_skipped_root_entry, resolve_dedup_file, resolve_dedup_symlink, scratch_dir_for,
};
use ziparchive::{PlannedZipEntry, write_planned_zip};

use crate::primitives::ArchiveSummary;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CrossPlatformZipSpec {
    dist_all_dir: Option<PathBuf>,
    platforms: Vec<PlatformDirSpec>,
    cross_platform_plugins_dir: Option<PathBuf>,
    #[serde(default)]
    cross_platform_plugin_dir_names: Vec<String>,
    #[serde(default)]
    extra_files: Vec<ExtraFileSpec>,
    product_info_json: Option<String>,
    executable_name: String,
    executable_name_64: Option<String>,
    #[serde(default)]
    product_code: String,
    #[serde(default)]
    full_product_name: String,
    #[serde(default)]
    canonicalize_shared_native_files: bool,
    #[serde(default)]
    dist_executable_globs: Vec<String>,
    #[serde(default)]
    plugin_executable_globs: Vec<String>,
    compression_level: Option<u32>,
    mtime: Option<u64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PlatformDirSpec {
    os: String,
    arch: String,
    dir: PathBuf,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ExtraFileSpec {
    archive_name: String,
    source_file: Option<PathBuf>,
    content: Option<String>,
    unix_mode: Option<u32>,
    #[serde(default)]
    skip_if_present: bool,
}

enum WalkedItem {
    File(PathBuf),
    Symlink(String),
}

struct ExecMatchers {
    dist: Vec<JavaGlob>,
    plugin: Vec<JavaGlob>,
}

impl ExecMatchers {
    fn compile(dist_globs: &[String], plugin_globs: &[String]) -> Result<Self> {
        let mut dist = Vec::with_capacity(dist_globs.len());
        for pattern in dist_globs {
            dist.push(JavaGlob::compile(pattern).with_context(|| format!("invalid distExecutableGlobs pattern {pattern:?}"))?);
        }
        let mut plugin = Vec::with_capacity(plugin_globs.len());
        for pattern in plugin_globs {
            plugin.push(JavaGlob::compile(pattern).with_context(|| format!("invalid pluginExecutableGlobs pattern {pattern:?}"))?);
        }
        Ok(Self { dist, plugin })
    }

    fn mode_for(&self, dist_relative: &str, archive_name: &str) -> u32 {
        if self.dist.iter().any(|glob| glob.matches(dist_relative)) || self.plugin.iter().any(|glob| glob.matches(archive_name)) {
            0o755
        } else {
            0o644
        }
    }
}

pub(crate) fn write_cross_platform_zip_from_spec(spec_path: &Path, out: &Path) -> Result<ArchiveSummary> {
    let spec_text = fs::read_to_string(spec_path).with_context(|| format!("cannot read {}", spec_path.display()))?;
    let spec: CrossPlatformZipSpec = serde_json::from_str(&spec_text).with_context(|| format!("cannot parse {}", spec_path.display()))?;

    let compression_level = spec.compression_level.unwrap_or(6);
    if compression_level > 9 {
        bail!("compressionLevel={compression_level} must be between 0 and 9");
    }
    let mtime = spec.mtime.unwrap_or(0);
    if spec.executable_name.is_empty() {
        bail!("executableName must not be empty");
    }
    let executable_name = spec.executable_name.as_str();
    let executable_name_64 = spec
        .executable_name_64
        .as_deref()
        .filter(|value| !value.is_empty())
        .map_or_else(|| format!("{executable_name}64"), ToOwned::to_owned);

    let mut platform_dirs: BTreeMap<PlatformKey, PathBuf> = BTreeMap::new();
    for entry in &spec.platforms {
        let key = PlatformKey {
            os: TargetOs::parse(&entry.os)?,
            arch: TargetArch::parse(&entry.arch)?,
        };
        if !entry.dir.is_dir() {
            bail!("platform directory {} does not exist or is not a directory", entry.dir.display());
        }
        if platform_dirs.insert(key, entry.dir.clone()).is_some() {
            bail!("duplicate platform {} in {}", key.token(), spec_path.display());
        }
    }

    let win_x64 = require_platform(&platform_dirs, TargetOs::Windows, TargetArch::X64)?;
    let mac_arm64 = require_platform(&platform_dirs, TargetOs::Macos, TargetArch::Aarch64)?;
    let linux_x64 = require_platform(&platform_dirs, TargetOs::Linux, TargetArch::X64)?;

    if let Some(dist_all) = &spec.dist_all_dir
        && !dist_all.is_dir()
    {
        bail!("distAllDir {} does not exist or is not a directory", dist_all.display());
    }
    if let Some(plugins_dir) = &spec.cross_platform_plugins_dir
        && !plugins_dir.is_dir()
    {
        bail!(
            "crossPlatformPluginsDir {} does not exist or is not a directory",
            plugins_dir.display()
        );
    }

    let matchers = ExecMatchers::compile(&spec.dist_executable_globs, &spec.plugin_executable_globs)?;
    let cross_platform_plugin_dir_names = collect_cross_platform_plugin_dirs(&spec)?;

    let temp_dir = scratch_dir_for(out);
    fs::create_dir_all(&temp_dir).with_context(|| format!("cannot create {}", temp_dir.display()))?;
    let _guard = TempDirGuard(temp_dir.clone());

    let mut entries: BTreeMap<String, PlannedZipEntry> = BTreeMap::new();

    // Fixed `bin/` files matching `crossPlatformZip` in `BuildTasksImpl.kt`.
    insert_required_file(
        &mut entries,
        win_x64,
        &format!("bin/{executable_name}.bat"),
        &format!("bin/{executable_name}.bat"),
        0o644,
    )?;
    insert_required_file(
        &mut entries,
        linux_x64,
        &format!("bin/{executable_name}.sh"),
        &format!("bin/{executable_name}.sh"),
        0o755,
    )?;
    insert_required_file(&mut entries, win_x64, "bin/idea.properties", "bin/win/idea.properties", 0o644)?;
    insert_required_file(&mut entries, mac_arm64, "bin/idea.properties", "bin/mac/idea.properties", 0o644)?;
    insert_required_file(&mut entries, linux_x64, "bin/idea.properties", "bin/linux/idea.properties", 0o644)?;
    insert_required_file(
        &mut entries,
        win_x64,
        &format!("bin/{executable_name_64}.exe.vmoptions"),
        &format!("bin/win/{executable_name_64}.exe.vmoptions"),
        0o644,
    )?;
    insert_required_file(
        &mut entries,
        mac_arm64,
        &format!("bin/{executable_name}.vmoptions"),
        &format!("bin/mac/{executable_name}.vmoptions"),
        0o644,
    )?;
    insert_required_file(
        &mut entries,
        linux_x64,
        &format!("bin/{executable_name_64}.vmoptions"),
        &format!("bin/linux/{executable_name_64}.vmoptions"),
        0o644,
    )?;

    let svg_rel = format!("bin/{executable_name}.svg");
    let svg_in_dist_all = spec.dist_all_dir.as_ref().is_some_and(|dir| dir.join(&svg_rel).exists());
    if !svg_in_dist_all {
        let linux_svg = linux_x64.join(&svg_rel);
        if linux_svg.is_file() {
            insert_unique_file(&mut entries, svg_rel, linux_svg, 0o644)?;
        }
    }

    let non_conflicting_bin_dirs: &[&str] = if spec.product_code == "CL" {
        CLION_NON_CONFLICTING_BIN_DIRS
    } else {
        &[]
    };
    let mut clion_bin_candidates: BTreeMap<String, Vec<(PlatformKey, PathBuf, u32)>> = BTreeMap::new();
    let mut clion_bin_links: BTreeMap<String, Vec<(PlatformKey, String)>> = BTreeMap::new();

    for (&platform_key, dir) in &platform_dirs {
        let bin_dir = dir.join("bin");
        if !bin_dir.is_dir() {
            continue;
        }
        let bin_prefix = format!("bin/{}/{}/", platform_key.os.dir_name(), platform_key.arch.dir_name());
        for (rel_path, item) in walk_tree(&bin_dir, &bin_prefix)? {
            let dist_rel = format!("bin/{rel_path}");
            if non_conflicting_bin_dirs.iter().any(|prefix| rel_path.starts_with(prefix)) {
                match item {
                    WalkedItem::File(source) => {
                        let mode = matchers.mode_for(&dist_rel, &dist_rel);
                        clion_bin_candidates.entry(dist_rel).or_default().push((platform_key, source, mode));
                    }
                    WalkedItem::Symlink(target) => {
                        clion_bin_links.entry(dist_rel).or_default().push((platform_key, target));
                    }
                }
                continue;
            }
            if is_skipped_bin_entry(&rel_path, executable_name) {
                continue;
            }
            let archive_name = format!("{bin_prefix}{rel_path}");
            match item {
                WalkedItem::File(source) => {
                    let mode = matchers.mode_for(&dist_rel, &archive_name);
                    insert_unique_file(&mut entries, archive_name, source, mode)?;
                }
                WalkedItem::Symlink(target) => {
                    insert_unique_symlink(&mut entries, archive_name, target)?;
                }
            }
        }
    }

    for (archive_path, candidates) in clion_bin_candidates {
        let (source, mode) = resolve_dedup_file(&archive_path, &candidates, spec.canonicalize_shared_native_files, &temp_dir, mtime)?;
        insert_unique_file(&mut entries, archive_path, source, mode & 0o777)?;
    }
    for (archive_path, candidates) in clion_bin_links {
        let target = resolve_dedup_symlink(&archive_path, &candidates)?;
        insert_unique_symlink(&mut entries, archive_path, target)?;
    }

    if let Some(dist_all) = &spec.dist_all_dir {
        for (rel_path, item) in walk_tree(dist_all, "")? {
            if rel_path == "bin/idea.properties" {
                continue;
            }
            match item {
                WalkedItem::File(source) => {
                    let mode = matchers.mode_for(&rel_path, &rel_path);
                    insert_unique_file(&mut entries, rel_path, source, mode)?;
                }
                WalkedItem::Symlink(target) => {
                    insert_unique_symlink(&mut entries, rel_path, target)?;
                }
            }
        }
    }

    if let Some(plugins_dir) = &spec.cross_platform_plugins_dir {
        for (rel_path, item) in walk_tree(plugins_dir, "plugins/")? {
            let archive_name = format!("plugins/{rel_path}");
            match item {
                WalkedItem::File(source) => {
                    let mode = matchers.mode_for(&rel_path, &archive_name);
                    insert_unique_file(&mut entries, archive_name, source, mode)?;
                }
                WalkedItem::Symlink(target) => {
                    insert_unique_symlink(&mut entries, archive_name, target)?;
                }
            }
        }
    }

    let mut root_candidates: BTreeMap<String, Vec<(PlatformKey, PathBuf, u32)>> = BTreeMap::new();
    let mut root_links: BTreeMap<String, Vec<(PlatformKey, String)>> = BTreeMap::new();
    for (&platform_key, dir) in &platform_dirs {
        for (rel_path, item) in walk_tree(dir, "")? {
            if is_skipped_root_entry(
                &rel_path,
                &spec.product_code,
                &spec.full_product_name,
                platform_key,
                &cross_platform_plugin_dir_names,
            ) {
                continue;
            }
            match item {
                WalkedItem::File(source) => {
                    let mode = matchers.mode_for(&rel_path, &rel_path);
                    root_candidates.entry(rel_path).or_default().push((platform_key, source, mode));
                }
                WalkedItem::Symlink(target) => {
                    root_links.entry(rel_path).or_default().push((platform_key, target));
                }
            }
        }
    }

    for (rel_path, candidates) in root_candidates {
        let (source, mode) = resolve_dedup_file(&rel_path, &candidates, spec.canonicalize_shared_native_files, &temp_dir, mtime)?;
        insert_unique_file(&mut entries, rel_path, source, mode & 0o777)?;
    }
    for (rel_path, candidates) in root_links {
        let target = resolve_dedup_symlink(&rel_path, &candidates)?;
        insert_unique_symlink(&mut entries, rel_path, target)?;
    }

    for (idx, extra) in spec.extra_files.iter().enumerate() {
        validate_archive_name(&extra.archive_name)?;
        if extra.skip_if_present && entries.contains_key(&extra.archive_name) {
            continue;
        }
        let source = match (&extra.source_file, &extra.content) {
            (Some(file), None) => {
                if !file.is_file() {
                    bail!(
                        "extraFiles entry '{}' sourceFile {} does not exist",
                        extra.archive_name,
                        file.display()
                    );
                }
                file.clone()
            }
            (None, Some(text)) => {
                let inline_file = temp_dir.join(format!("extra-{idx}.bin"));
                fs::write(&inline_file, text.as_bytes()).with_context(|| format!("cannot write {}", inline_file.display()))?;
                inline_file
            }
            (Some(_), Some(_)) => {
                bail!("extraFiles entry '{}' cannot set both sourceFile and content", extra.archive_name);
            }
            (None, None) => {
                bail!("extraFiles entry '{}' must set either sourceFile or content", extra.archive_name);
            }
        };
        let mode = extra.unix_mode.map_or(0o644, |value| value & 0o777);
        insert_unique_file(&mut entries, extra.archive_name.clone(), source, mode)?;
    }

    if let Some(product_info_json) = &spec.product_info_json {
        let product_info_file = temp_dir.join("product-info.json");
        fs::write(&product_info_file, product_info_json.as_bytes())
            .with_context(|| format!("cannot write {}", product_info_file.display()))?;
        insert_unique_file(&mut entries, "product-info.json".to_owned(), product_info_file, 0o644)?;
    }

    let planned: Vec<PlannedZipEntry> = entries.into_values().collect();
    let count = planned.len();
    write_planned_zip(&planned, mtime, compression_level, out)?;
    Ok(ArchiveSummary {
        entries: count,
        out: out.display().to_string(),
    })
}

fn require_platform(platforms: &BTreeMap<PlatformKey, PathBuf>, os: TargetOs, arch: TargetArch) -> Result<&Path> {
    let key = PlatformKey { os, arch };
    platforms
        .get(&key)
        .map(PathBuf::as_path)
        .with_context(|| format!("cross-platform zip requires platform {}", key.token()))
}

fn collect_cross_platform_plugin_dirs(spec: &CrossPlatformZipSpec) -> Result<BTreeSet<String>> {
    let mut names: BTreeSet<String> = spec.cross_platform_plugin_dir_names.iter().cloned().collect();
    if names.is_empty()
        && let Some(dir) = &spec.cross_platform_plugins_dir
    {
        for entry in fs::read_dir(dir).with_context(|| format!("cannot read {}", dir.display()))? {
            let entry = entry.with_context(|| format!("cannot read entry in {}", dir.display()))?;
            if entry
                .file_type()
                .with_context(|| format!("cannot stat {}", entry.path().display()))?
                .is_dir()
                && let Some(name) = entry.file_name().to_str()
            {
                names.insert(name.to_owned());
            }
        }
    }
    Ok(names)
}

fn walk_tree(root: &Path, symlink_prefix: &str) -> Result<Vec<(String, WalkedItem)>> {
    let mut items = Vec::new();
    for entry in WalkDir::new(root).follow_links(false).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", root.display()))?;
        let file_type = entry.file_type();
        if file_type.is_dir() {
            continue;
        }
        let rel = entry
            .path()
            .strip_prefix(root)
            .with_context(|| format!("{} is not under {}", entry.path().display(), root.display()))?;
        let rel_str = path_to_slash(rel)?;
        if file_type.is_symlink() {
            let target = fs::read_link(entry.path()).with_context(|| format!("cannot read symlink {}", entry.path().display()))?;
            let target_str = if target.is_absolute() {
                let rel_target = target.strip_prefix(root).with_context(|| {
                    format!(
                        "absolute symlink {} -> {} points outside {}",
                        entry.path().display(),
                        target.display(),
                        root.display()
                    )
                })?;
                format!("{symlink_prefix}{}", path_to_slash(rel_target)?)
            } else {
                path_to_slash(&target)?
            };
            items.push((rel_str, WalkedItem::Symlink(target_str)));
        } else {
            items.push((rel_str, WalkedItem::File(entry.into_path())));
        }
    }
    Ok(items)
}

fn path_to_slash(path: &Path) -> Result<String> {
    let text = path
        .to_str()
        .with_context(|| format!("path {} is not valid UTF-8", path.display()))?;
    Ok(text.replace('\\', "/"))
}

fn validate_archive_name(name: &str) -> Result<()> {
    if name.is_empty() || name.starts_with('/') || name.contains('\\') || name.split('/').any(|part| part.is_empty() || part == "..") {
        bail!("invalid archiveName {name:?}");
    }
    Ok(())
}

fn insert_required_file(
    entries: &mut BTreeMap<String, PlannedZipEntry>,
    dir: &Path,
    source_rel: &str,
    archive_name: &str,
    mode: u32,
) -> Result<()> {
    let source = dir.join(source_rel);
    if !source.is_file() {
        bail!("missing required file {}", source.display());
    }
    insert_unique_file(entries, archive_name.to_owned(), source, mode)
}

fn insert_unique_file(entries: &mut BTreeMap<String, PlannedZipEntry>, archive_name: String, source: PathBuf, mode: u32) -> Result<()> {
    if entries.contains_key(&archive_name) {
        bail!("duplicate archive entry {archive_name}");
    }
    insert_file_entry(entries, archive_name, source, mode);
    Ok(())
}

fn insert_unique_symlink(entries: &mut BTreeMap<String, PlannedZipEntry>, archive_name: String, target: String) -> Result<()> {
    if entries.contains_key(&archive_name) {
        bail!("duplicate archive entry {archive_name}");
    }
    insert_symlink_entry(entries, archive_name, target);
    Ok(())
}
