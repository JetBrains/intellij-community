// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Cross-platform portable `.zip` archive assembled directly from the six platform `resolved-layout.json` files
//! without copying any `.dist` tree.

use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use component::layout::read_resolved_layout;
use homestage::home::{Metadata, plan_resolved_home};
use serde_json::{Map, Value};
use ziparchive::{LINK_MODE, PlannedZipEntry, S_IFLNK, S_IFREG, ZipEntryContent, list_zip_entries, read_zip_entry, write_planned_zip};

use crate::launch_model::read_launch_model;

const NON_NATIVE_EXTENSIONS: &[&str] = &[
    "bat",
    "c",
    "cfg",
    "class",
    "cmd",
    "cpp",
    "css",
    "csv",
    "dtd",
    "eot",
    "gif",
    "gz",
    "h",
    "hpp",
    "html",
    "ico",
    "ini",
    "jar",
    "java",
    "js",
    "json",
    "kt",
    "map",
    "md",
    "png",
    "properties",
    "pxd",
    "py",
    "pyi",
    "pyx",
    "rst",
    "sh",
    "sql",
    "svg",
    "tar",
    "toml",
    "ts",
    "ttf",
    "txt",
    "typed",
    "woff",
    "woff2",
    "xml",
    "xsd",
    "xsl",
    "xslt",
    "yaml",
    "yml",
    "zip",
];

const CLION_NON_CONFLICTING_BIN_DIRS: &[&str] = &["clang/", "cmake/", "gdb/", "lldb/", "mingw/", "ninja/", "profiler/"];

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(crate) enum TargetOs {
    Windows,
    Linux,
    Macos,
}

impl TargetOs {
    const fn dir_name(self) -> &'static str {
        match self {
            Self::Windows => "win",
            Self::Linux => "linux",
            Self::Macos => "mac",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(crate) enum TargetArch {
    X64,
    Aarch64,
}

impl TargetArch {
    const fn dir_name(self) -> &'static str {
        match self {
            Self::X64 => "amd64",
            Self::Aarch64 => "aarch64",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(crate) struct PlatformKey {
    pub(crate) os: TargetOs,
    pub(crate) arch: TargetArch,
}

impl PlatformKey {
    pub(crate) fn parse(token: &str) -> Result<Self> {
        match token {
            "windows_x64" => Ok(Self {
                os: TargetOs::Windows,
                arch: TargetArch::X64,
            }),
            "windows_aarch64" => Ok(Self {
                os: TargetOs::Windows,
                arch: TargetArch::Aarch64,
            }),
            "linux_x64" => Ok(Self {
                os: TargetOs::Linux,
                arch: TargetArch::X64,
            }),
            "linux_aarch64" => Ok(Self {
                os: TargetOs::Linux,
                arch: TargetArch::Aarch64,
            }),
            "darwin_x64" => Ok(Self {
                os: TargetOs::Macos,
                arch: TargetArch::X64,
            }),
            "darwin_aarch64" => Ok(Self {
                os: TargetOs::Macos,
                arch: TargetArch::Aarch64,
            }),
            other => bail!("unsupported cross-platform zip platform '{other}'"),
        }
    }

    const fn token(self) -> &'static str {
        match (self.os, self.arch) {
            (TargetOs::Windows, TargetArch::X64) => "windows_x64",
            (TargetOs::Windows, TargetArch::Aarch64) => "windows_aarch64",
            (TargetOs::Linux, TargetArch::X64) => "linux_x64",
            (TargetOs::Linux, TargetArch::Aarch64) => "linux_aarch64",
            (TargetOs::Macos, TargetArch::X64) => "darwin_x64",
            (TargetOs::Macos, TargetArch::Aarch64) => "darwin_aarch64",
        }
    }
}

const ALL_PLATFORMS: [PlatformKey; 6] = [
    PlatformKey {
        os: TargetOs::Windows,
        arch: TargetArch::X64,
    },
    PlatformKey {
        os: TargetOs::Linux,
        arch: TargetArch::X64,
    },
    PlatformKey {
        os: TargetOs::Macos,
        arch: TargetArch::X64,
    },
    PlatformKey {
        os: TargetOs::Windows,
        arch: TargetArch::Aarch64,
    },
    PlatformKey {
        os: TargetOs::Linux,
        arch: TargetArch::Aarch64,
    },
    PlatformKey {
        os: TargetOs::Macos,
        arch: TargetArch::Aarch64,
    },
];

pub(crate) struct PlatformInput {
    pub(crate) platform: PlatformKey,
    pub(crate) resolved_layout: PathBuf,
    pub(crate) product_info_without_runtime: PathBuf,
}

pub(crate) struct CrossPlatformZipOptions<'a> {
    pub(crate) platforms: &'a [PlatformInput],
    pub(crate) launch_model: &'a Path,
    pub(crate) dependencies: &'a [PathBuf],
    pub(crate) mtime: u64,
    pub(crate) compression_level: u32,
    pub(crate) out: &'a Path,
}

struct LoadedPlatform {
    platform: PlatformKey,
    files: BTreeMap<String, (PathBuf, u32)>,
    links: BTreeMap<String, String>,
    product_info: Value,
}

struct TempDirGuard(PathBuf);

impl Drop for TempDirGuard {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

/// Builds a cross-platform portable `.zip` archive from the six platform `resolved-layout.json` files.
pub(crate) fn write_cross_platform_zip(options: &CrossPlatformZipOptions<'_>) -> Result<()> {
    if options.compression_level > 9 {
        bail!("--compression-level={} must be between 0 and 9", options.compression_level);
    }
    let launch_model = read_launch_model(options.launch_model)?;
    let executable_name = launch_model
        .base_file_name
        .as_deref()
        .filter(|s| !s.is_empty())
        .with_context(|| format!("{} has no baseFileName", options.launch_model.display()))?;
    let executable_name_64 = if launch_model.language_server {
        executable_name.to_owned()
    } else {
        format!("{executable_name}64")
    };
    let product_code = launch_model.product_code.as_deref().unwrap_or("");

    let mut by_platform: BTreeMap<PlatformKey, LoadedPlatform> = BTreeMap::new();
    for input in options.platforms {
        let layout = read_resolved_layout(&input.resolved_layout)?;
        let plan = plan_resolved_home(&layout, Metadata::LeaveOutDev)?;
        let mut files = BTreeMap::new();
        for job in plan.files {
            files.insert(job.path, (job.source, job.mode));
        }
        let mut links = BTreeMap::new();
        for (path, target) in plan.links {
            links.insert(path, target);
        }
        let pi_text = fs::read_to_string(&input.product_info_without_runtime)
            .with_context(|| format!("cannot read {}", input.product_info_without_runtime.display()))?;
        let product_info: Value =
            serde_json::from_str(&pi_text).with_context(|| format!("cannot parse {}", input.product_info_without_runtime.display()))?;
        if by_platform
            .insert(
                input.platform,
                LoadedPlatform {
                    platform: input.platform,
                    files,
                    links,
                    product_info,
                },
            )
            .is_some()
        {
            bail!("duplicate --platform={}", input.platform.token());
        }
    }

    for required in ALL_PLATFORMS {
        if !by_platform.contains_key(&required) {
            bail!("cross-platform zip requires all 6 platforms; missing {}", required.token());
        }
    }

    let win_x64 = &by_platform[&PlatformKey {
        os: TargetOs::Windows,
        arch: TargetArch::X64,
    }];
    let mac_arm64 = &by_platform[&PlatformKey {
        os: TargetOs::Macos,
        arch: TargetArch::Aarch64,
    }];
    let linux_x64 = &by_platform[&PlatformKey {
        os: TargetOs::Linux,
        arch: TargetArch::X64,
    }];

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
    let svg_path = format!("bin/{executable_name}.svg");
    if let Some((source, _)) = linux_x64.files.get(&svg_path) {
        insert_file_entry(&mut entries, svg_path, source.clone(), 0o644);
    }

    let non_conflicting_bin_dirs: &[&str] = if product_code == "CL" {
        CLION_NON_CONFLICTING_BIN_DIRS
    } else {
        &[]
    };
    let mut clion_bin_candidates: BTreeMap<String, Vec<(PlatformKey, PathBuf, u32)>> = BTreeMap::new();

    for platform_key in ALL_PLATFORMS {
        let loaded = &by_platform[&platform_key];
        let bin_prefix = format!("bin/{}/{}/", platform_key.os.dir_name(), platform_key.arch.dir_name());
        for (path, (source, mode)) in &loaded.files {
            let Some(rel_path) = path.strip_prefix("bin/") else {
                continue;
            };
            if non_conflicting_bin_dirs.iter().any(|dir| rel_path.starts_with(dir)) {
                clion_bin_candidates
                    .entry(format!("bin/{rel_path}"))
                    .or_default()
                    .push((platform_key, source.clone(), *mode));
                continue;
            }
            if is_skipped_bin_entry(rel_path, executable_name) {
                continue;
            }
            insert_file_entry(&mut entries, format!("{bin_prefix}{rel_path}"), source.clone(), *mode & 0o777);
        }
        for (path, target) in &loaded.links {
            let Some(rel_path) = path.strip_prefix("bin/") else {
                continue;
            };
            if non_conflicting_bin_dirs.iter().any(|dir| rel_path.starts_with(dir)) {
                continue;
            }
            if is_skipped_bin_entry(rel_path, executable_name) {
                continue;
            }
            insert_symlink_entry(&mut entries, format!("{bin_prefix}{rel_path}"), target.clone());
        }
    }

    let temp_dir = scratch_dir_for(options.out);
    fs::create_dir_all(&temp_dir).with_context(|| format!("cannot create {}", temp_dir.display()))?;
    let _guard = TempDirGuard(temp_dir.clone());

    for (archive_path, candidates) in clion_bin_candidates {
        let (source, mode) = resolve_dedup_file(&archive_path, &candidates, false, &temp_dir, options.mtime)?;
        insert_file_entry(&mut entries, archive_path, source, mode & 0o777);
    }

    // Non-bin root files deduplicated across all six platforms.
    let mut root_candidates: BTreeMap<String, Vec<(PlatformKey, PathBuf, u32)>> = BTreeMap::new();
    let mut root_links: BTreeMap<String, Vec<(PlatformKey, String)>> = BTreeMap::new();
    for platform_key in ALL_PLATFORMS {
        let loaded = &by_platform[&platform_key];
        for (path, (source, mode)) in &loaded.files {
            if is_skipped_root_entry(path, product_code, platform_key) {
                continue;
            }
            root_candidates
                .entry(path.clone())
                .or_default()
                .push((platform_key, source.clone(), *mode));
        }
        for (path, target) in &loaded.links {
            if is_skipped_root_entry(path, product_code, platform_key) {
                continue;
            }
            root_links.entry(path.clone()).or_default().push((platform_key, target.clone()));
        }
    }

    for (rel_path, candidates) in root_candidates {
        let (source, mode) = resolve_dedup_file(&rel_path, &candidates, true, &temp_dir, options.mtime)?;
        insert_file_entry(&mut entries, rel_path, source, mode & 0o777);
    }
    for (rel_path, candidates) in root_links {
        let (_, first_target) = &candidates[0];
        for (platform, target) in &candidates[1..] {
            if target != first_target {
                bail!(
                    "conflicting symlink target for {rel_path}: {} points to '{target}', expected '{first_target}'",
                    platform.token()
                );
            }
        }
        insert_symlink_entry(&mut entries, rel_path, first_target.clone());
    }

    // Build merged cross-platform runtime module repository (`modules/module-descriptors.{dat,jar}`) without OS/arch deps.
    let mut repo_dat_paths: Vec<&Path> = Vec::new();
    if let Some((source, _)) = linux_x64.files.get("modules/module-descriptors.dat") {
        repo_dat_paths.push(source.as_path());
    }
    for (&platform_key, loaded) in &by_platform {
        if platform_key == linux_x64.platform {
            continue;
        }
        if let Some((source, _)) = loaded.files.get("modules/module-descriptors.dat") {
            repo_dat_paths.push(source.as_path());
        }
    }
    if !repo_dat_paths.is_empty() {
        let repo_dir = temp_dir.join("module-repository");
        let (dat_path, jar_path) =
            crate::module_repository::merge_and_write_cross_platform_repository(&repo_dat_paths, &repo_dir, options.mtime)?;
        insert_file_entry(&mut entries, "modules/module-descriptors.dat".to_owned(), dat_path, 0o644);
        insert_file_entry(&mut entries, "modules/module-descriptors.jar".to_owned(), jar_path, 0o644);
    }

    // Synthesize `product-info.json` and `dependencies.txt` into the scratch directory beside `--out`.

    if !options.dependencies.is_empty() {
        let dependencies_text = merge_dependencies_properties(options.dependencies)?;
        let dep_file = temp_dir.join("dependencies.txt");
        fs::write(&dep_file, dependencies_text).with_context(|| format!("cannot write {}", dep_file.display()))?;
        insert_file_entry(&mut entries, "dependencies.txt".to_owned(), dep_file, 0o644);
    }

    let product_info_json = build_cross_platform_product_info(&by_platform, executable_name, &executable_name_64)?;
    let product_info_file = temp_dir.join("product-info.json");
    fs::write(&product_info_file, product_info_json).with_context(|| format!("cannot write {}", product_info_file.display()))?;
    insert_file_entry(&mut entries, "product-info.json".to_owned(), product_info_file, 0o644);

    let planned: Vec<PlannedZipEntry> = entries.into_values().collect();
    write_planned_zip(&planned, options.mtime, options.compression_level, options.out)
}

fn scratch_dir_for(out: &Path) -> PathBuf {
    let mut name = out
        .file_name()
        .map_or_else(|| std::ffi::OsString::from("cross-platform"), ToOwned::to_owned);
    name.push(".cross-platform-tmp");
    match out.parent() {
        Some(parent) if !parent.as_os_str().is_empty() => parent.join(name),
        _ => PathBuf::from(name),
    }
}

fn insert_required_file(
    entries: &mut BTreeMap<String, PlannedZipEntry>,
    loaded: &LoadedPlatform,
    source_rel: &str,
    archive_name: &str,
    mode: u32,
) -> Result<()> {
    let (source, _) = loaded
        .files
        .get(source_rel)
        .with_context(|| format!("{} is missing required file {source_rel}", loaded.platform.token()))?;
    insert_file_entry(entries, archive_name.to_owned(), source.clone(), mode);
    Ok(())
}

fn insert_file_entry(entries: &mut BTreeMap<String, PlannedZipEntry>, archive_name: String, source: PathBuf, mode: u32) {
    let size_hint = fs::metadata(&source).map_or(0, |meta| meta.len());
    entries.insert(
        archive_name.clone(),
        PlannedZipEntry {
            archive_name,
            content: ZipEntryContent::File(source),
            unix_mode: S_IFREG | mode,
            size_hint,
        },
    );
}

fn insert_symlink_entry(entries: &mut BTreeMap<String, PlannedZipEntry>, archive_name: String, target: String) {
    let size_hint = target.len() as u64;
    entries.insert(
        archive_name.clone(),
        PlannedZipEntry {
            archive_name,
            content: ZipEntryContent::Symlink(target),
            unix_mode: S_IFLNK | LINK_MODE,
            size_hint,
        },
    );
}

fn is_skipped_bin_entry(rel_path: &str, executable_name: &str) -> bool {
    rel_path == "brokenPlugins.db"
        || (rel_path.starts_with(executable_name) && rel_path.ends_with(".exe"))
        || rel_path == format!("{executable_name}.bat")
        || rel_path == executable_name
        || rel_path == format!("{executable_name}.sh")
        || rel_path == format!("{executable_name}.svg")
        || rel_path == "idea.properties"
        || rel_path.ends_with(".vmoptions")
        || rel_path.starts_with("repair")
        || rel_path.starts_with("restart")
}

fn is_skipped_root_entry(rel_path: &str, product_code: &str, platform: PlatformKey) -> bool {
    if rel_path.starts_with("bin/")
        || rel_path.starts_with("help/")
        || rel_path.starts_with("jbr/")
        || rel_path.starts_with("jre/")
        || rel_path == "jbr"
        || rel_path == "jre"
        || rel_path == "core-classpath.txt"
        || rel_path == "fingerprint.txt"
        || rel_path == "product-info.json"
        || rel_path == "modules/module-descriptors.jar"
        || rel_path == "modules/module-descriptors.dat"
        || rel_path == "plugins/plugin-classpath.txt"
        || rel_path.starts_with("license/remote-dev-server")
        || rel_path.starts_with("plugins/remote-dev-server")
        || rel_path.starts_with("plugins/jcef/jcef/")
        || rel_path.starts_with("MacOS/")
        || rel_path.starts_with("Resources/")
        || rel_path.starts_with("Info.plist")
        || rel_path.starts_with("Helpers/")
        || rel_path.starts_with("lib/build-marker")
    {
        return true;
    }
    if product_code == "RD" && rel_path.starts_with("tools/") {
        return !(platform.os == TargetOs::Windows && platform.arch == TargetArch::X64);
    }
    false
}

fn resolve_dedup_file(
    rel_path: &str,
    candidates: &[(PlatformKey, PathBuf, u32)],
    canonicalize_shared_native: bool,
    temp_dir: &Path,
    mtime: u64,
) -> Result<(PathBuf, u32)> {
    if candidates.len() == 1 {
        return Ok((candidates[0].1.clone(), candidates[0].2));
    }
    if canonicalize_shared_native && let Some(preferred_os) = preferred_os_for_shared_native_file(rel_path, &candidates[0].1) {
        let chosen = canonical_candidate(preferred_os, candidates);
        return Ok((chosen.1.clone(), chosen.2));
    }

    let (first_platform, first_source, first_mode) = &candidates[0];
    let mut mode = *first_mode;
    let mut conflicting: Option<(PlatformKey, &Path)> = None;
    for (platform, source, candidate_mode) in &candidates[1..] {
        if (*candidate_mode & 0o111) != 0 {
            mode |= 0o111;
        }
        if source == first_source {
            continue;
        }
        if !files_equal(first_source, source)? {
            conflicting = Some((*platform, source.as_path()));
            break;
        }
    }
    let Some((conflict_platform, conflict_source)) = conflicting else {
        return Ok((first_source.clone(), mode));
    };

    if canonicalize_shared_native && rel_path.ends_with(".jar") {
        if jar_differs_only_in_native_entries(candidates)? {
            return Ok((first_source.clone(), mode));
        }
        if rel_path.starts_with("plugins/")
            && let Some(repacked) = try_merge_os_stamped_plugin_jar(rel_path, candidates, temp_dir, mtime)?
        {
            return Ok((repacked, mode));
        }
    }

    if canonicalize_shared_native
        && rel_path.ends_with("/digests.txt")
        && let Some(superset) = try_pick_superset_manifest(candidates)
    {
        return Ok((superset, mode));
    }

    bail!(
        "conflicting content for {rel_path} between {} ({}) and {} ({})",
        first_platform.token(),
        first_source.display(),
        conflict_platform.token(),
        conflict_source.display()
    );
}

/// Returns the candidate whose non-empty lines form a superset of every other candidate's lines.
/// Used for per-platform `digests.txt` manifests where non-native platforms ship a remote-only subset
/// (for example `plugins/air/linux-aarch64/remote-digests.txt`) while the native platform ships the full manifest.
fn try_pick_superset_manifest(candidates: &[(PlatformKey, PathBuf, u32)]) -> Option<PathBuf> {
    let mut sets: Vec<(&Path, BTreeSet<String>)> = Vec::with_capacity(candidates.len());
    for (_, source, _) in candidates {
        let text = fs::read_to_string(source).ok()?;
        let lines: BTreeSet<String> = text.lines().filter(|line| !line.is_empty()).map(str::to_owned).collect();
        sets.push((source.as_path(), lines));
    }
    let (best_source, best_lines) = sets.iter().max_by_key(|(_, lines)| lines.len())?;
    if sets.iter().all(|(_, lines)| lines.is_subset(best_lines)) {
        Some((*best_source).to_path_buf())
    } else {
        None
    }
}

/// Returns `true` when every candidate `.jar` has the same non-`__index__` entry set and differs only in native binary
/// entries (e.g. `.dll`/`.jnilib` re-signed separately per platform by `sign_home`). Compares central directory
/// `(uncompressed_size, crc32)` metadata without decompressing matching entries.
fn jar_differs_only_in_native_entries(candidates: &[(PlatformKey, PathBuf, u32)]) -> Result<bool> {
    let first_entries = list_zip_entries(&candidates[0].1)?;
    let first_map: BTreeMap<String, (u64, u32)> = first_entries
        .into_iter()
        .filter(|entry| entry.name != "__index__")
        .map(|entry| (entry.name, (entry.uncompressed_size, entry.crc32)))
        .collect();

    for (_, source, _) in &candidates[1..] {
        let other_entries = list_zip_entries(source)?;
        let mut other_count = 0usize;
        let mut other_file: Option<File> = None;
        for entry in other_entries {
            if entry.name == "__index__" {
                continue;
            }
            other_count += 1;
            let Some(&(first_size, first_crc)) = first_map.get(&entry.name) else {
                return Ok(false);
            };
            if first_size == entry.uncompressed_size && first_crc == entry.crc32 {
                continue;
            }
            if !is_native_jar_entry(&entry.name, source, &entry, &mut other_file) {
                return Ok(false);
            }
        }
        if other_count != first_map.len() {
            return Ok(false);
        }
    }
    Ok(true)
}

fn is_native_jar_entry(entry_name: &str, jar_path: &Path, entry: &ziparchive::ZipEntryLocation, jar_file: &mut Option<File>) -> bool {
    let file_name = entry_name.rsplit('/').next().unwrap_or(entry_name);
    let ext = file_name.rsplit_once('.').map_or("", |(_, ext)| ext).to_ascii_lowercase();
    match ext.as_str() {
        "dll" | "exe" | "dylib" | "jnilib" | "so" | "ps1" => true,
        other if NON_NATIVE_EXTENSIONS.contains(&other) => false,
        _ => {
            let file = match jar_file {
                Some(file) => file,
                None => match File::open(jar_path) {
                    Ok(file) => jar_file.insert(file),
                    Err(_) => return false,
                },
            };
            let Ok(bytes) = read_zip_entry(file, jar_path, entry) else {
                return false;
            };
            is_macho_bytes(&bytes) || bytes.starts_with(b"MZ")
        }
    }
}

fn is_macho_bytes(header: &[u8]) -> bool {
    if header.len() < 4 {
        return false;
    }
    let magic = u32::from_be_bytes([header[0], header[1], header[2], header[3]]);
    match magic {
        0xFEED_FACE | 0xFEED_FACF | 0xCEFA_EDFE | 0xCFFA_EDFE => true,
        0xCAFE_BABE | 0xCAFE_BABF => {
            if header.len() < 8 {
                return false;
            }
            let nfat_arch = u32::from_be_bytes([header[4], header[5], header[6], header[7]]);
            (1..=20).contains(&nfat_arch)
        }
        _ => false,
    }
}

/// Handles per-OS plugin descriptor jars (e.g. `jna`, `pty4j`, `platform-vcs`, `webp`, `jcef`, `compose`) whose only
/// cross-platform difference is the `<plugin id="com.intellij.modules.os.*"/>` and `<plugin id="com.intellij.modules.arch.*"/>`
/// lines stamped into `META-INF/plugin.xml` (and the jar `__index__`). Returns a cross-platform jar with those lines
/// removed if all other entries are byte-identical across platforms, or `None` if a genuine conflict exists.
fn try_merge_os_stamped_plugin_jar(
    rel_path: &str,
    candidates: &[(PlatformKey, PathBuf, u32)],
    temp_dir: &Path,
    mtime: u64,
) -> Result<Option<PathBuf>> {
    let first_entries = read_jar_entries(&candidates[0].1)?;
    let Some(first_plugin_xml) = first_entries.get("META-INF/plugin.xml") else {
        return Ok(None);
    };
    let normalized_xml = strip_os_arch_plugin_deps(first_plugin_xml)?;
    if normalized_xml == *first_plugin_xml {
        return Ok(None);
    }

    for (_, source, _) in &candidates[1..] {
        let other = read_jar_entries(source)?;
        let Some(other_xml) = other.get("META-INF/plugin.xml") else {
            return Ok(None);
        };
        if strip_os_arch_plugin_deps(other_xml)? != normalized_xml {
            return Ok(None);
        }
        let first_keys: Vec<&String> = first_entries
            .keys()
            .filter(|k| k.as_str() != "META-INF/plugin.xml" && k.as_str() != "__index__")
            .collect();
        let other_keys: Vec<&String> = other
            .keys()
            .filter(|k| k.as_str() != "META-INF/plugin.xml" && k.as_str() != "__index__")
            .collect();
        if first_keys != other_keys {
            return Ok(None);
        }
        for key in first_keys {
            if first_entries[key] != other[key] {
                return Ok(None);
            }
        }
    }

    let jar_work_dir = temp_dir.join(format!("jar-{}", rel_path.replace('/', "_")));
    fs::create_dir_all(&jar_work_dir).with_context(|| format!("cannot create {}", jar_work_dir.display()))?;
    let mut planned = Vec::with_capacity(first_entries.len());
    for (name, bytes) in &first_entries {
        if name == "__index__" {
            continue;
        }
        let payload: &[u8] = if name == "META-INF/plugin.xml" {
            normalized_xml.as_slice()
        } else {
            bytes.as_slice()
        };
        let entry_file = jar_work_dir.join(format!("entry-{}.bin", planned.len()));
        fs::write(&entry_file, payload).with_context(|| format!("cannot write {}", entry_file.display()))?;
        planned.push(PlannedZipEntry {
            archive_name: name.clone(),
            content: ZipEntryContent::File(entry_file),
            unix_mode: S_IFREG | 0o644,
            size_hint: payload.len() as u64,
        });
    }
    let out_jar = temp_dir.join(rel_path.replace('/', "_"));
    write_planned_zip(&planned, mtime, 0, &out_jar)?;
    Ok(Some(out_jar))
}

fn read_jar_entries(jar_path: &Path) -> Result<BTreeMap<String, Vec<u8>>> {
    let locations = list_zip_entries(jar_path)?;
    let mut file = File::open(jar_path).with_context(|| format!("cannot open {}", jar_path.display()))?;
    let mut map = BTreeMap::new();
    for loc in locations {
        let bytes = read_zip_entry(&mut file, jar_path, &loc)?;
        map.insert(loc.name, bytes);
    }
    Ok(map)
}

fn strip_os_arch_plugin_deps(xml_bytes: &[u8]) -> Result<Vec<u8>> {
    let text = std::str::from_utf8(xml_bytes).context("META-INF/plugin.xml is not UTF-8")?;
    let mut out = String::with_capacity(text.len());
    for line in text.split_inclusive('\n') {
        if line.contains("com.intellij.modules.os.") || line.contains("com.intellij.modules.arch.") {
            continue;
        }
        out.push_str(line);
    }
    Ok(out.into_bytes())
}

fn canonical_candidate(preferred_os: TargetOs, candidates: &[(PlatformKey, PathBuf, u32)]) -> &(PlatformKey, PathBuf, u32) {
    let preferred_key = match preferred_os {
        TargetOs::Windows => PlatformKey {
            os: TargetOs::Windows,
            arch: TargetArch::X64,
        },
        TargetOs::Macos => PlatformKey {
            os: TargetOs::Macos,
            arch: TargetArch::Aarch64,
        },
        TargetOs::Linux => PlatformKey {
            os: TargetOs::Linux,
            arch: TargetArch::X64,
        },
    };
    candidates
        .iter()
        .find(|(key, _, _)| *key == preferred_key)
        .or_else(|| candidates.iter().find(|(key, _, _)| key.os == preferred_os))
        .unwrap_or(&candidates[0])
}

fn preferred_os_for_shared_native_file(rel_path: &str, file: &Path) -> Option<TargetOs> {
    let file_name = rel_path.rsplit('/').next().unwrap_or(rel_path);
    let ext = file_name.rsplit_once('.').map_or("", |(_, ext)| ext).to_ascii_lowercase();
    match ext.as_str() {
        "dll" | "exe" => Some(TargetOs::Windows),
        "dylib" | "jnilib" => Some(TargetOs::Macos),
        "so" => Some(if is_macho_binary(file) { TargetOs::Macos } else { TargetOs::Linux }),
        other if NON_NATIVE_EXTENSIONS.contains(&other) => None,
        _ => is_macho_binary(file).then_some(TargetOs::Macos),
    }
}

fn is_macho_binary(file: &Path) -> bool {
    let Ok(mut handle) = File::open(file) else {
        return false;
    };
    let mut header = [0_u8; 8];
    let mut total = 0;
    while total < header.len() {
        match handle.read(&mut header[total..]) {
            Ok(0) => break,
            Ok(n) => total += n,
            Err(_) => return false,
        }
    }
    is_macho_bytes(&header[..total])
}

fn files_equal(a: &Path, b: &Path) -> Result<bool> {
    let meta_a = fs::metadata(a).with_context(|| format!("cannot stat {}", a.display()))?;
    let meta_b = fs::metadata(b).with_context(|| format!("cannot stat {}", b.display()))?;
    if meta_a.len() != meta_b.len() {
        return Ok(false);
    }
    let mut file_a = File::open(a).with_context(|| format!("cannot open {}", a.display()))?;
    let mut file_b = File::open(b).with_context(|| format!("cannot open {}", b.display()))?;
    let mut buf_a = vec![0_u8; 64 * 1024];
    let mut buf_b = vec![0_u8; 64 * 1024];
    loop {
        let n_a = file_a.read(&mut buf_a).with_context(|| format!("cannot read {}", a.display()))?;
        if n_a == 0 {
            return Ok(true);
        }
        let mut read_b = 0;
        while read_b < n_a {
            let n_b = file_b
                .read(&mut buf_b[read_b..n_a])
                .with_context(|| format!("cannot read {}", b.display()))?;
            if n_b == 0 {
                return Ok(false);
            }
            read_b += n_b;
        }
        if buf_a[..n_a] != buf_b[..n_a] {
            return Ok(false);
        }
    }
}

fn merge_dependencies_properties(paths: &[PathBuf]) -> Result<String> {
    let mut merged: BTreeMap<String, String> = BTreeMap::new();
    for path in paths {
        let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
        for raw_line in text.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') || line.starts_with('!') {
                continue;
            }
            let Some((raw_key, raw_value)) = line.split_once('=').or_else(|| line.split_once(':')) else {
                continue;
            };
            let key = raw_key.trim().to_owned();
            let value = raw_value.trim().to_owned();
            if merged.insert(key.clone(), value).is_some() {
                bail!("duplicate key '{key}' in {}", path.display());
            }
        }
    }
    if merged.is_empty() {
        bail!("no dependencies were found in --dependencies files");
    }
    if !merged.contains_key("jdkBuild") {
        bail!("'jdkBuild' key is required in dependencies.txt");
    }
    let lines: Vec<String> = merged.into_iter().map(|(k, v)| format!("{k}={v}")).collect();
    Ok(lines.join("\n"))
}

fn build_cross_platform_product_info(
    by_platform: &BTreeMap<PlatformKey, LoadedPlatform>,
    executable_name: &str,
    executable_name_64: &str,
) -> Result<String> {
    let linux_x64 = &by_platform[&PlatformKey {
        os: TargetOs::Linux,
        arch: TargetArch::X64,
    }];
    let mut root = linux_x64
        .product_info
        .as_object()
        .cloned()
        .context("linux_x64 product-info.json root must be an object")?;

    let mut launches = Vec::with_capacity(ALL_PLATFORMS.len());
    for platform in ALL_PLATFORMS {
        let loaded = &by_platform[&platform];
        let launch_entry = loaded
            .product_info
            .get("launch")
            .and_then(Value::as_array)
            .and_then(|arr| arr.first())
            .and_then(Value::as_object)
            .with_context(|| format!("{} product-info.json has no launch[0] object", platform.token()))?;

        let mut portable = Map::new();
        for (k, v) in launch_entry {
            if k == "javaExecutablePath" || k == "customCommands" {
                continue;
            }
            if k == "launcherPath" {
                let launcher = match platform.os {
                    TargetOs::Windows => format!("bin/{executable_name}.bat"),
                    TargetOs::Linux | TargetOs::Macos => format!("bin/{executable_name}.sh"),
                };
                portable.insert(k.clone(), Value::String(launcher));
                continue;
            }
            if k == "vmOptionsFilePath" {
                let vm_options = match platform.os {
                    TargetOs::Windows => format!("bin/win/{executable_name_64}.exe.vmoptions"),
                    TargetOs::Linux => format!("bin/linux/{executable_name_64}.vmoptions"),
                    TargetOs::Macos => format!("bin/mac/{executable_name}.vmoptions"),
                };
                portable.insert(k.clone(), Value::String(vm_options));
                continue;
            }
            if k == "additionalJvmArguments"
                && platform.os == TargetOs::Macos
                && let Some(args) = v.as_array()
            {
                let mapped: Vec<Value> = args
                    .iter()
                    .map(|item| match item {
                        Value::String(s) => Value::String(s.replace("$APP_PACKAGE/Contents", "$APP_PACKAGE")),
                        other => other.clone(),
                    })
                    .collect();
                portable.insert(k.clone(), Value::Array(mapped));
                continue;
            }
            portable.insert(k.clone(), v.clone());
        }
        launches.push(Value::Object(portable));
    }

    root.insert("launch".to_owned(), Value::Array(launches));
    let rendered = serde_json::to_string_pretty(&Value::Object(root)).context("cannot serialize cross-platform product-info.json")?;
    Ok(format!("{rendered}\n"))
}

#[cfg(test)]
mod tests {
    use std::fs;
    use std::path::{Path, PathBuf};

    use testkit::TempDir;
    use ziparchive::{PlannedZipEntry, ZipEntryContent, list_zip_entries, write_planned_zip};

    use super::{
        ALL_PLATFORMS, CrossPlatformZipOptions, PlatformInput, PlatformKey, S_IFREG, TargetArch, TargetOs, write_cross_platform_zip,
    };

    fn write_fixture_platform(root: &Path, platform: PlatformKey, extra_files: &[(&str, &[u8], u32)]) -> PlatformInput {
        let dir = root.join(platform.token());
        fs::create_dir_all(&dir).unwrap();
        let mut entries = Vec::new();
        let mut add = |rel: &str, bytes: &[u8], mode: u32| {
            let file = dir.join(rel.replace('/', "_"));
            fs::write(&file, bytes).unwrap();
            entries.push(serde_json::json!({
                "kind": "file",
                "path": rel,
                "source": file.display().to_string(),
                "mode": mode,
            }));
        };

        add("bin/idea.properties", format!("# {}\n", platform.token()).as_bytes(), 0o644);
        let os_dep = match platform.os {
            TargetOs::Windows => "com.intellij.modules.os.windows",
            TargetOs::Linux => "com.intellij.modules.os.linux",
            TargetOs::Macos => "com.intellij.modules.os.mac",
        };
        let arch_dep = match platform.arch {
            TargetArch::X64 => "com.intellij.modules.arch.x86_64",
            TargetArch::Aarch64 => "com.intellij.modules.arch.arm64",
        };
        let repo_dat = crate::module_repository::write_compact_bytes(&crate::module_repository::CompactRepository {
            generator_version: 2,
            bootstrap_module_name: Some("intellij.platform.boot".to_owned()),
            bootstrap_classpath: vec!["../lib/app.jar".to_owned()],
            descriptors: vec![
                crate::module_repository::ModuleDescriptor {
                    id: crate::module_repository::ModuleId {
                        namespace: "$legacy_jps_module".to_owned(),
                        name: "intellij.platform.boot".to_owned(),
                    },
                    visibility: 2,
                    dependencies: vec![],
                    resource_paths: vec!["../lib/app.jar".to_owned()],
                },
                crate::module_repository::ModuleDescriptor {
                    id: crate::module_repository::ModuleId {
                        namespace: "$legacy_jps_module".to_owned(),
                        name: "intellij.jna.plugin".to_owned(),
                    },
                    visibility: 2,
                    dependencies: vec![
                        crate::module_repository::ModuleId {
                            namespace: "$plugin_descriptor_module".to_owned(),
                            name: os_dep.to_owned(),
                        },
                        crate::module_repository::ModuleId {
                            namespace: "$plugin_descriptor_module".to_owned(),
                            name: arch_dep.to_owned(),
                        },
                        crate::module_repository::ModuleId {
                            namespace: "$plugin_descriptor_module".to_owned(),
                            name: "com.intellij.modules.platform".to_owned(),
                        },
                    ],
                    resource_paths: vec!["../plugins/jna/lib/jna-plugin.jar".to_owned()],
                },
            ],
            plugin_headers: vec![crate::module_repository::PluginHeader {
                plugin_id: "com.intellij.jna".to_owned(),
                descriptor_module_id: crate::module_repository::ModuleId {
                    namespace: "$legacy_jps_module".to_owned(),
                    name: "intellij.jna.plugin".to_owned(),
                },
                included_modules: vec![crate::module_repository::IncludedModule {
                    module_id: crate::module_repository::ModuleId {
                        namespace: "$legacy_jps_module".to_owned(),
                        name: "intellij.jna.plugin".to_owned(),
                    },
                    loading_rule: 0,
                    required_if_available: None,
                }],
            }],
        })
        .unwrap();
        add("modules/module-descriptors.dat", &repo_dat, 0o644);
        match platform.os {
            TargetOs::Windows => {
                add("bin/demo.bat", b"@echo off\n", 0o644);
                add("bin/demo64.exe", b"mz", 0o644);
                add("bin/demo64.exe.vmoptions", b"-Xmx1g\n", 0o644);
                add("bin/fsnotifier.exe", b"win-fsnotifier", 0o644);
            }
            TargetOs::Linux => {
                add("bin/demo.sh", b"#!/bin/sh\n", 0o755);
                add("bin/demo64.vmoptions", b"-Xmx1g\n", 0o644);
                add("bin/demo.svg", b"<svg/>", 0o644);
                add("bin/fsnotifier", b"linux-fsnotifier", 0o755);
            }
            TargetOs::Macos => {
                add("bin/demo.vmoptions", b"-Xmx1g\n", 0o644);
                add("bin/fsnotifier", b"mac-fsnotifier", 0o755);
            }
        }
        add("lib/app.jar", b"same-jar-bytes", 0o644);
        add("jbr/bin/java", b"runtime", 0o755);
        for &(rel, bytes, mode) in extra_files {
            add(rel, bytes, mode);
        }

        let layout = dir.join("resolved-layout.json");
        fs::write(
            &layout,
            serde_json::json!({
                "version": 1,
                "homePrefix": if platform.os == TargetOs::Macos { "Contents" } else { "" },
                "entries": entries,
            })
            .to_string(),
        )
        .unwrap();

        let (os_name, jvm_arg) = match platform.os {
            TargetOs::Windows => ("Windows", "-Dhome=$IDE_HOME"),
            TargetOs::Linux => ("Linux", "-Dhome=$IDE_HOME"),
            TargetOs::Macos => ("macOS", "-Dhome=$APP_PACKAGE/Contents/bin"),
        };
        let pi = dir.join("product-info-no-runtime.json");
        fs::write(
            &pi,
            serde_json::json!({
                "name": "Demo",
                "version": "2026.1",
                "buildNumber": "261.1",
                "productCode": "DM",
                "launch": [{
                    "os": os_name,
                    "arch": platform.arch.dir_name(),
                    "launcherPath": "old",
                    "vmOptionsFilePath": "old.vmoptions",
                    "bootClassPathJarNames": ["app.jar"],
                    "additionalJvmArguments": [jvm_arg],
                    "mainClass": "com.intellij.idea.Main",
                    "customCommands": [{"commands": ["foo"]}]
                }]
            })
            .to_string(),
        )
        .unwrap();

        PlatformInput {
            platform,
            resolved_layout: layout,
            product_info_without_runtime: pi,
        }
    }

    #[test]
    fn builds_cross_platform_zip_with_canonical_shared_natives() {
        let temp = TempDir::new();
        let launch_model = temp.path().join("launch.json");
        fs::write(&launch_model, r#"{"baseFileName": "demo", "productCode": "DM"}"#).unwrap();
        let deps = temp.path().join("dependencies.properties");
        fs::write(&deps, "jdkBuild=21.0.1\nfoo=bar\n").unwrap();

        let platforms: Vec<PlatformInput> = ALL_PLATFORMS
            .into_iter()
            .map(|p| {
                let extra: Vec<(&str, &[u8], u32)> = match p.os {
                    TargetOs::Macos => vec![
                        ("plugins/native/lib/libfoo.dylib", b"mac-signed-dylib", 0o644),
                        ("plugins/native/lib/foo.dll", b"mac-copy-dll", 0o644),
                    ],
                    TargetOs::Windows => vec![
                        ("plugins/native/lib/libfoo.dylib", b"win-copy-dylib", 0o644),
                        ("plugins/native/lib/foo.dll", b"win-signed-dll", 0o644),
                    ],
                    TargetOs::Linux => vec![
                        ("plugins/native/lib/libfoo.dylib", b"linux-copy-dylib", 0o644),
                        ("plugins/native/lib/foo.dll", b"linux-copy-dll", 0o644),
                    ],
                };
                write_fixture_platform(temp.path(), p, &extra)
            })
            .collect();

        let out = temp.path().join("demo.zip");
        write_cross_platform_zip(&CrossPlatformZipOptions {
            platforms: &platforms,
            launch_model: &launch_model,
            dependencies: &[deps],
            mtime: 1_700_000_000,
            compression_level: 6,
            out: &out,
        })
        .unwrap();

        let entries: std::collections::BTreeMap<String, ziparchive::ZipEntryLocation> = list_zip_entries(&out)
            .unwrap()
            .into_iter()
            .map(|entry| (entry.name.clone(), entry))
            .collect();
        assert!(entries.contains_key("bin/demo.bat"));
        assert!(entries.contains_key("bin/demo.sh"));
        assert!(entries.contains_key("bin/demo.svg"));
        assert!(entries.contains_key("bin/win/idea.properties"));
        assert!(entries.contains_key("bin/mac/idea.properties"));
        assert!(entries.contains_key("bin/linux/idea.properties"));
        assert!(entries.contains_key("bin/win/demo64.exe.vmoptions"));
        assert!(entries.contains_key("bin/mac/demo.vmoptions"));
        assert!(entries.contains_key("bin/linux/demo64.vmoptions"));
        assert!(entries.contains_key("bin/win/amd64/fsnotifier.exe"));
        assert!(entries.contains_key("bin/linux/amd64/fsnotifier"));
        assert!(entries.contains_key("bin/mac/aarch64/fsnotifier"));
        assert!(entries.contains_key("lib/app.jar"));
        assert!(entries.contains_key("modules/module-descriptors.dat"));
        assert!(entries.contains_key("modules/module-descriptors.jar"));
        assert!(entries.contains_key("dependencies.txt"));
        assert!(entries.contains_key("product-info.json"));
        assert!(!entries.contains_key("jbr/bin/java"));
        assert!(!entries.contains_key("bin/win/amd64/demo64.exe"));

        // Verify merged runtime module repository has no OS/arch dependencies.
        let mut archive_file = fs::File::open(&out).unwrap();
        let merged_dat = ziparchive::read_zip_entry(&mut archive_file, &out, &entries["modules/module-descriptors.dat"]).unwrap();
        let merged_dat_text = String::from_utf8_lossy(&merged_dat);
        assert!(!merged_dat_text.contains("com.intellij.modules.os."));
        assert!(!merged_dat_text.contains("com.intellij.modules.arch."));

        // Verify canonical native selection and portable product-info.json.
        assert!(
            ziparchive::zip_entry_matches_reader(
                &mut archive_file,
                &out,
                &entries["plugins/native/lib/libfoo.dylib"],
                std::io::Cursor::new(b"mac-signed-dylib"),
            )
            .unwrap()
        );
        assert!(
            ziparchive::zip_entry_matches_reader(
                &mut archive_file,
                &out,
                &entries["plugins/native/lib/foo.dll"],
                std::io::Cursor::new(b"win-signed-dll"),
            )
            .unwrap()
        );
        assert!(
            ziparchive::zip_entry_matches_reader(
                &mut archive_file,
                &out,
                &entries["dependencies.txt"],
                std::io::Cursor::new(b"foo=bar\njdkBuild=21.0.1"),
            )
            .unwrap()
        );

        let expected_pi = super::build_cross_platform_product_info(
            &{
                let mut map = std::collections::BTreeMap::new();
                for input in &platforms {
                    let pi: serde_json::Value =
                        serde_json::from_str(&fs::read_to_string(&input.product_info_without_runtime).unwrap()).unwrap();
                    map.insert(
                        input.platform,
                        super::LoadedPlatform {
                            platform: input.platform,
                            files: std::collections::BTreeMap::new(),
                            links: std::collections::BTreeMap::new(),
                            product_info: pi,
                        },
                    );
                }
                map
            },
            "demo",
            "demo64",
        )
        .unwrap();
        assert!(
            ziparchive::zip_entry_matches_reader(
                &mut archive_file,
                &out,
                &entries["product-info.json"],
                std::io::Cursor::new(expected_pi.as_bytes()),
            )
            .unwrap()
        );
        let pi: serde_json::Value = serde_json::from_str(&expected_pi).unwrap();
        let launch = pi["launch"].as_array().unwrap();
        assert_eq!(launch.len(), 6);
        assert_eq!(launch[0]["launcherPath"], "bin/demo.bat");
        assert_eq!(launch[1]["launcherPath"], "bin/demo.sh");
        assert_eq!(launch[2]["vmOptionsFilePath"], "bin/mac/demo.vmoptions");
        assert_eq!(launch[2]["additionalJvmArguments"][0], "-Dhome=$APP_PACKAGE/bin");
        assert!(launch[2].get("customCommands").is_none());
    }

    #[test]
    fn rejects_non_native_content_conflict_across_platforms() {
        let temp = TempDir::new();
        let launch_model = temp.path().join("launch.json");
        fs::write(&launch_model, r#"{"baseFileName": "demo", "productCode": "DM"}"#).unwrap();

        let platforms: Vec<PlatformInput> = ALL_PLATFORMS
            .into_iter()
            .map(|p| {
                let extra: Vec<(&str, &[u8], u32)> = if p.os == TargetOs::Windows {
                    vec![("lib/conflict.txt", b"windows-text", 0o644)]
                } else {
                    vec![("lib/conflict.txt", b"unix-text", 0o644)]
                };
                write_fixture_platform(temp.path(), p, &extra)
            })
            .collect();

        let out = temp.path().join("demo.zip");
        let error = write_cross_platform_zip(&CrossPlatformZipOptions {
            platforms: &platforms,
            launch_model: &launch_model,
            dependencies: &[],
            mtime: 1_700_000_000,
            compression_level: 6,
            out: &out,
        })
        .unwrap_err();
        assert!(format!("{error:#}").contains("lib/conflict.txt"));
    }

    fn write_test_jar(dir: &Path, name: &str, entries: &[(&str, &[u8])]) -> PathBuf {
        let jar_path = dir.join(name);
        let entry_dir = dir.join(format!("{name}-entries"));
        fs::create_dir_all(&entry_dir).unwrap();
        let mut planned = Vec::with_capacity(entries.len());
        for (idx, &(entry_name, bytes)) in entries.iter().enumerate() {
            let file = entry_dir.join(format!("e-{idx}.bin"));
            fs::write(&file, bytes).unwrap();
            planned.push(PlannedZipEntry {
                archive_name: entry_name.to_owned(),
                content: ZipEntryContent::File(file),
                unix_mode: S_IFREG | 0o644,
                size_hint: bytes.len() as u64,
            });
        }
        write_planned_zip(&planned, 1_700_000_000, 0, &jar_path).unwrap();
        jar_path
    }

    #[test]
    fn merges_os_stamped_plugin_jar_and_drops_index() {
        let temp = TempDir::new();
        let linux_xml = concat!(
            "<idea-plugin>\n",
            "  <id>com.intellij.jna</id>\n",
            "  <dependencies>\n",
            "    <plugin id=\"com.intellij.modules.os.linux\"/>\n",
            "    <plugin id=\"com.intellij.modules.arch.x86_64\"/>\n",
            "    <plugin id=\"com.intellij.modules.platform\"/>\n",
            "  </dependencies>\n",
            "</idea-plugin>\n",
        );
        let win_xml = concat!(
            "<idea-plugin>\n",
            "  <id>com.intellij.jna</id>\n",
            "  <dependencies>\n",
            "    <plugin id=\"com.intellij.modules.os.windows\"/>\n",
            "    <plugin id=\"com.intellij.modules.arch.arm64\"/>\n",
            "    <plugin id=\"com.intellij.modules.platform\"/>\n",
            "  </dependencies>\n",
            "</idea-plugin>\n",
        );
        let linux_jar = write_test_jar(
            temp.path(),
            "linux.jar",
            &[
                ("META-INF/plugin.xml", linux_xml.as_bytes()),
                ("META-INF/pluginIcon.svg", b"<svg/>"),
                ("__index__", b"linux-idx"),
            ],
        );
        let win_jar = write_test_jar(
            temp.path(),
            "win.jar",
            &[
                ("META-INF/plugin.xml", win_xml.as_bytes()),
                ("META-INF/pluginIcon.svg", b"<svg/>"),
                ("__index__", b"win-idx"),
            ],
        );

        let candidates = vec![
            (
                PlatformKey {
                    os: TargetOs::Linux,
                    arch: TargetArch::X64,
                },
                linux_jar,
                0o644,
            ),
            (
                PlatformKey {
                    os: TargetOs::Windows,
                    arch: TargetArch::Aarch64,
                },
                win_jar,
                0o644,
            ),
        ];
        let work_dir = temp.path().join("work");
        fs::create_dir_all(&work_dir).unwrap();
        let merged = super::try_merge_os_stamped_plugin_jar("plugins/jna/lib/jna-plugin.jar", &candidates, &work_dir, 1_700_000_000)
            .unwrap()
            .expect("expected merged jar");

        let merged_entries = super::read_jar_entries(&merged).unwrap();
        assert!(!merged_entries.contains_key("__index__"));
        assert_eq!(merged_entries["META-INF/pluginIcon.svg"], b"<svg/>");
        let xml = String::from_utf8(merged_entries["META-INF/plugin.xml"].clone()).unwrap();
        assert!(!xml.contains("com.intellij.modules.os."));
        assert!(!xml.contains("com.intellij.modules.arch."));
        assert!(xml.contains("com.intellij.modules.platform"));
    }

    #[test]
    fn rejects_plugin_jar_merge_when_non_descriptor_entries_differ() {
        let temp = TempDir::new();
        let linux_xml = "<idea-plugin>\n  <plugin id=\"com.intellij.modules.os.linux\"/>\n</idea-plugin>\n";
        let win_xml = "<idea-plugin>\n  <plugin id=\"com.intellij.modules.os.windows\"/>\n</idea-plugin>\n";
        let linux_jar = write_test_jar(
            temp.path(),
            "linux-diff.jar",
            &[
                ("META-INF/plugin.xml", linux_xml.as_bytes()),
                ("com/example/Foo.class", b"linux-bytecode"),
            ],
        );
        let win_jar = write_test_jar(
            temp.path(),
            "win-diff.jar",
            &[
                ("META-INF/plugin.xml", win_xml.as_bytes()),
                ("com/example/Foo.class", b"win-bytecode"),
            ],
        );
        let candidates = vec![
            (
                PlatformKey {
                    os: TargetOs::Linux,
                    arch: TargetArch::X64,
                },
                linux_jar,
                0o644,
            ),
            (
                PlatformKey {
                    os: TargetOs::Windows,
                    arch: TargetArch::X64,
                },
                win_jar,
                0o644,
            ),
        ];
        let work_dir = temp.path().join("work");
        fs::create_dir_all(&work_dir).unwrap();
        let merged = super::try_merge_os_stamped_plugin_jar("plugins/foo/lib/foo.jar", &candidates, &work_dir, 1_700_000_000).unwrap();
        assert!(merged.is_none());
    }

    #[test]
    fn dedups_shared_jar_differing_only_in_signed_native_entries() {
        let temp = TempDir::new();
        let linux_jar = write_test_jar(
            temp.path(),
            "linux-compiler.jar",
            &[
                ("org/jetbrains/kotlin/Main.class", b"same-bytecode"),
                ("META-INF/native/libjansi.jnilib", b"signed-on-linux-run"),
                ("META-INF/native/jansi.dll", b"signed-dll-on-linux-run"),
                ("__index__", b"linux-idx"),
            ],
        );
        let win_jar = write_test_jar(
            temp.path(),
            "win-compiler.jar",
            &[
                ("org/jetbrains/kotlin/Main.class", b"same-bytecode"),
                ("META-INF/native/libjansi.jnilib", b"signed-on-windows-run"),
                ("META-INF/native/jansi.dll", b"signed-dll-on-windows-run"),
                ("__index__", b"win-idx"),
            ],
        );
        let candidates = vec![
            (
                PlatformKey {
                    os: TargetOs::Linux,
                    arch: TargetArch::X64,
                },
                linux_jar.clone(),
                0o644,
            ),
            (
                PlatformKey {
                    os: TargetOs::Windows,
                    arch: TargetArch::X64,
                },
                win_jar,
                0o644,
            ),
        ];
        let work_dir = temp.path().join("work");
        fs::create_dir_all(&work_dir).unwrap();
        let (chosen, mode) = super::resolve_dedup_file(
            "plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar",
            &candidates,
            true,
            &work_dir,
            1_700_000_000,
        )
        .unwrap();
        assert_eq!(chosen, linux_jar);
        assert_eq!(mode, 0o644);
    }

    #[test]
    fn rejects_shared_jar_when_non_native_entry_differs() {
        let temp = TempDir::new();
        let linux_jar = write_test_jar(
            temp.path(),
            "linux-conflict.jar",
            &[
                ("org/jetbrains/kotlin/Main.class", b"linux-bytecode"),
                ("META-INF/native/libjansi.jnilib", b"signed-on-linux"),
            ],
        );
        let win_jar = write_test_jar(
            temp.path(),
            "win-conflict.jar",
            &[
                ("org/jetbrains/kotlin/Main.class", b"win-bytecode"),
                ("META-INF/native/libjansi.jnilib", b"signed-on-windows"),
            ],
        );
        let candidates = vec![
            (
                PlatformKey {
                    os: TargetOs::Linux,
                    arch: TargetArch::X64,
                },
                linux_jar,
                0o644,
            ),
            (
                PlatformKey {
                    os: TargetOs::Windows,
                    arch: TargetArch::X64,
                },
                win_jar,
                0o644,
            ),
        ];
        let work_dir = temp.path().join("work");
        fs::create_dir_all(&work_dir).unwrap();
        let err = super::resolve_dedup_file(
            "plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar",
            &candidates,
            true,
            &work_dir,
            1_700_000_000,
        )
        .unwrap_err();
        assert!(err.to_string().contains("conflicting content"), "unexpected error: {err}");
    }

    #[test]
    fn picks_superset_digests_manifest_across_platforms() {
        let temp = TempDir::new();
        let remote = temp.path().join("remote-digests.txt");
        let full = temp.path().join("digests.txt");
        fs::write(&remote, "air-agent-host 1111111111111111\nair-worktree 2222222222222222\n").unwrap();
        fs::write(
            &full,
            "air-agent-host 1111111111111111\nair-ide 3333333333333333\nair-mux 4444444444444444\nair-worktree 2222222222222222\n",
        )
        .unwrap();
        let candidates = vec![
            (
                PlatformKey {
                    os: TargetOs::Windows,
                    arch: TargetArch::X64,
                },
                remote,
                0o644,
            ),
            (
                PlatformKey {
                    os: TargetOs::Linux,
                    arch: TargetArch::Aarch64,
                },
                full.clone(),
                0o644,
            ),
        ];
        let work_dir = temp.path().join("work");
        fs::create_dir_all(&work_dir).unwrap();
        let (chosen, mode) =
            super::resolve_dedup_file("plugins/air/linux-aarch64/digests.txt", &candidates, true, &work_dir, 1_700_000_000).unwrap();
        assert_eq!(chosen, full);
        assert_eq!(mode, 0o644);
    }

    #[test]
    fn rejects_conflicting_digests_manifest_entries() {
        let temp = TempDir::new();
        let remote = temp.path().join("remote-digests.txt");
        let full = temp.path().join("digests.txt");
        fs::write(&remote, "air-agent-host aaaaaaaaaaaaaaaa\n").unwrap();
        fs::write(&full, "air-agent-host bbbbbbbbbbbbbbbb\nair-ide 3333333333333333\n").unwrap();
        let candidates = vec![
            (
                PlatformKey {
                    os: TargetOs::Windows,
                    arch: TargetArch::X64,
                },
                remote,
                0o644,
            ),
            (
                PlatformKey {
                    os: TargetOs::Linux,
                    arch: TargetArch::Aarch64,
                },
                full,
                0o644,
            ),
        ];
        let work_dir = temp.path().join("work");
        fs::create_dir_all(&work_dir).unwrap();
        let err =
            super::resolve_dedup_file("plugins/air/linux-aarch64/digests.txt", &candidates, true, &work_dir, 1_700_000_000).unwrap_err();
        assert!(err.to_string().contains("conflicting content"), "unexpected error: {err}");
    }
}
