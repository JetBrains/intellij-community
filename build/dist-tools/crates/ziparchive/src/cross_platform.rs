// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Shared filtering, canonicalization, and deduplication rules for cross-platform portable `.zip` archives.

use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml::{self, Element, Node};

use crate::{
    LINK_MODE, PlannedZipEntry, S_IFLNK, S_IFREG, ZipEntryContent, ZipEntryLocation, list_zip_entries, read_zip_entry, write_planned_zip,
};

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

/// Subdirectories under `bin/` that CLion shares across platforms at `bin/<rel>` instead of `bin/<os>/<arch>/<rel>`.
pub const CLION_NON_CONFLICTING_BIN_DIRS: &[&str] = &["clang/", "cmake/", "gdb/", "lldb/", "mingw/", "ninja/", "profiler/"];

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum TargetOs {
    Windows,
    Linux,
    Macos,
}

impl TargetOs {
    pub const fn dir_name(self) -> &'static str {
        match self {
            Self::Windows => "win",
            Self::Linux => "linux",
            Self::Macos => "mac",
        }
    }

    pub fn parse(token: &str) -> Result<Self> {
        match token.to_ascii_lowercase().as_str() {
            "windows" | "win" => Ok(Self::Windows),
            "linux" => Ok(Self::Linux),
            "macos" | "mac" | "darwin" => Ok(Self::Macos),
            _ => bail!("unsupported cross-platform target OS '{token}'"),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum TargetArch {
    X64,
    Aarch64,
}

impl TargetArch {
    pub const fn dir_name(self) -> &'static str {
        match self {
            Self::X64 => "amd64",
            Self::Aarch64 => "aarch64",
        }
    }

    pub fn parse(token: &str) -> Result<Self> {
        match token.to_ascii_lowercase().as_str() {
            "x64" | "amd64" | "x86_64" => Ok(Self::X64),
            "aarch64" | "arm64" => Ok(Self::Aarch64),
            _ => bail!("unsupported cross-platform target arch '{token}'"),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct PlatformKey {
    pub os: TargetOs,
    pub arch: TargetArch,
}

impl PlatformKey {
    pub fn parse(token: &str) -> Result<Self> {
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

    /// What the version of a plugin variant for this platform appends to the build number. `MARKETPLACE_NAMES` of
    /// `community/build/host_platforms.bzl` states the same names, `OsFamily.osId` and `JvmArchitecture.marketplaceName`.
    fn version_suffix(self) -> String {
        let os = match self.os {
            TargetOs::Windows => "windows",
            TargetOs::Linux => "linux",
            TargetOs::Macos => "mac",
        };
        let arch = match self.arch {
            TargetArch::X64 => "x86_64",
            TargetArch::Aarch64 => "arm64",
        };
        format!("-{os}-{arch}")
    }

    pub const fn token(self) -> &'static str {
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

pub const ALL_PLATFORMS: [PlatformKey; 6] = [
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

pub struct TempDirGuard(pub PathBuf);

impl Drop for TempDirGuard {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

pub fn scratch_dir_for(out: &Path) -> PathBuf {
    let mut name = out
        .file_name()
        .map_or_else(|| std::ffi::OsString::from("cross-platform"), ToOwned::to_owned);
    name.push(".cross-platform-tmp");
    match out.parent() {
        Some(parent) if !parent.as_os_str().is_empty() => parent.join(name),
        _ => PathBuf::from(name),
    }
}

pub fn insert_file_entry(entries: &mut BTreeMap<String, PlannedZipEntry>, archive_name: String, source: PathBuf, mode: u32) {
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

pub fn insert_symlink_entry(entries: &mut BTreeMap<String, PlannedZipEntry>, archive_name: String, target: String) {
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

pub fn is_skipped_bin_entry(rel_path: &str, executable_name: &str) -> bool {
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

pub fn is_skipped_root_entry(
    rel_path: &str,
    product_code: &str,
    full_product_name: &str,
    platform: PlatformKey,
    cross_platform_plugin_dir_names: &BTreeSet<String>,
) -> bool {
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
    if let Some(plugin_rest) = rel_path.strip_prefix("plugins/")
        && let Some((dir_name, _)) = plugin_rest.split_once('/')
        && cross_platform_plugin_dir_names.contains(dir_name)
    {
        return true;
    }
    if (product_code == "RD" || full_product_name.contains("Rider")) && rel_path.starts_with("tools/") {
        return !(platform.os == TargetOs::Windows && platform.arch == TargetArch::X64);
    }
    false
}

pub fn resolve_dedup_file(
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

    // `sign_home` signs the native entries of each platform apart, in a Python `.egg` file as in a `.jar` file.
    if canonicalize_shared_native && (rel_path.ends_with(".jar") || rel_path.ends_with(".egg")) {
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

pub fn resolve_dedup_symlink(rel_path: &str, candidates: &[(PlatformKey, String)]) -> Result<String> {
    let (_, first_target) = &candidates[0];
    for (platform, target) in &candidates[1..] {
        if target != first_target {
            bail!(
                "conflicting symlink target for {rel_path}: {} points to '{target}', expected '{first_target}'",
                platform.token()
            );
        }
    }
    Ok(first_target.clone())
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

/// Returns `true` when every candidate jar or egg has the same non-`__index__` entry set and differs only in native binary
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

fn is_native_jar_entry(entry_name: &str, jar_path: &Path, entry: &ZipEntryLocation, jar_file: &mut Option<File>) -> bool {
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

pub const fn is_macho_bytes(header: &[u8]) -> bool {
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
            nfat_arch >= 1 && nfat_arch <= 20
        }
        _ => false,
    }
}

/// Handles per-OS plugin descriptor jars (e.g. `jna`, `pty4j`, `platform-vcs`, `webp`, `jcef`, `compose`) whose only
/// cross-platform difference is the platform in `META-INF/plugin.xml` (and the jar `__index__`). Returns a cross-platform jar
/// with the descriptor of [`platform_neutral_descriptor`] if all other entries are byte-identical across platforms, or
/// `None` if a genuine conflict exists, such as two versions or two ranges.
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
    let Some(neutral_xml) = platform_neutral_descriptor(first_plugin_xml, candidates[0].0)? else {
        return Ok(None);
    };

    for (platform, source, _) in &candidates[1..] {
        let other = read_jar_entries(source)?;
        let Some(other_xml) = other.get("META-INF/plugin.xml") else {
            return Ok(None);
        };
        if platform_neutral_descriptor(other_xml, *platform)?.as_ref() != Some(&neutral_xml) {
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
            neutral_xml.as_bytes()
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

/// The plugin descriptor `xml` of the variant for `platform` without its platform: the dependencies on the OS and the
/// architecture, and the platform suffix of the version. `None` for a descriptor without such a dependency.
///
/// Only the suffix of `platform` goes away, so a suffix such as `-IJ` stays. The descriptor writer wrote the descriptor, so
/// each embedded content module keeps its bytes.
fn platform_neutral_descriptor(xml: &[u8], platform: PlatformKey) -> Result<Option<String>> {
    let text = std::str::from_utf8(xml).context("META-INF/plugin.xml is not UTF-8")?;
    let mut root = descriptorxml::read_written(text)?;
    if !remove_platform_dependencies(&mut root) {
        return Ok(None);
    }
    let version_index = root.child_index("version");
    if let Some(version) = version_index.and_then(|index| root.children[index].as_element_mut())
        && let Some(neutral) = version.text().trim().strip_suffix(&platform.version_suffix())
    {
        version.set_text(neutral);
    }
    Ok(Some(descriptorxml::write(&root)))
}

/// Removes each `<plugin id="com.intellij.modules.os.*"/>` and `<plugin id="com.intellij.modules.arch.*"/>` below
/// `element`, and reports whether it removed one.
fn remove_platform_dependencies(element: &mut Element) -> bool {
    let count = element.children.len();
    element.children.retain(|child| {
        !child.as_element().is_some_and(|child| {
            child.name == "plugin"
                && child
                    .attribute("id")
                    .is_some_and(|id| id.starts_with("com.intellij.modules.os.") || id.starts_with("com.intellij.modules.arch."))
        })
    });
    let mut removed = element.children.len() != count;
    for child in element.children.iter_mut().filter_map(Node::as_element_mut) {
        removed |= remove_platform_dependencies(child);
    }
    removed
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

pub fn preferred_os_for_shared_native_file(rel_path: &str, file: &Path) -> Option<TargetOs> {
    let file_name = rel_path.rsplit('/').next().unwrap_or(rel_path);
    let ext = file_name.rsplit_once('.').map_or("", |(_, ext)| ext).to_ascii_lowercase();
    match ext.as_str() {
        "dll" | "exe" | "ps1" => Some(TargetOs::Windows),
        "dylib" | "jnilib" => Some(TargetOs::Macos),
        "so" => Some(if is_macho_binary(file) { TargetOs::Macos } else { TargetOs::Linux }),
        other if NON_NATIVE_EXTENSIONS.contains(&other) => None,
        _ => is_macho_binary(file).then_some(TargetOs::Macos),
    }
}

pub fn is_macho_binary(file: &Path) -> bool {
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

pub fn files_equal(a: &Path, b: &Path) -> Result<bool> {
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

#[cfg(test)]
mod tests {
    use std::fs;
    use std::path::{Path, PathBuf};

    use testkit::TempDir;

    use super::{PlatformKey, TargetArch, TargetOs, read_jar_entries, resolve_dedup_file, try_merge_os_stamped_plugin_jar};
    use crate::{PlannedZipEntry, S_IFREG, ZipEntryContent, write_planned_zip};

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
        let merged = try_merge_os_stamped_plugin_jar("plugins/jna/lib/jna-plugin.jar", &candidates, &work_dir, 1_700_000_000)
            .unwrap()
            .expect("expected merged jar");

        let merged_entries = read_jar_entries(&merged).unwrap();
        assert!(!merged_entries.contains_key("__index__"));
        assert_eq!(merged_entries["META-INF/pluginIcon.svg"], b"<svg/>");
        let xml = String::from_utf8(merged_entries["META-INF/plugin.xml"].clone()).unwrap();
        assert!(!xml.contains("com.intellij.modules.os."));
        assert!(!xml.contains("com.intellij.modules.arch."));
        assert!(xml.contains("com.intellij.modules.platform"));
    }

    /// An OS variant of a plugin with an embedded content module, which states a platform dependency of its own.
    fn variant_xml(os: &str, version: &str, until_build: &str) -> String {
        format!(
            concat!(
                "<idea-plugin>\n  <id>jcef</id>\n  <version>{}</version>\n",
                "  <idea-version since-build=\"271.12\" until-build=\"{}\" />\n",
                "  <dependencies>\n    <plugin id=\"com.intellij.modules.os.{}\" />\n  </dependencies>\n",
                "  <content>\n    <module name=\"a\"><![CDATA[<idea-plugin>\n",
                "  <plugin id=\"com.intellij.modules.os.mac\" />\n</idea-plugin>]]></module>\n  </content>\n</idea-plugin>"
            ),
            version, until_build, os
        )
    }

    fn merge_variants(mac_xml: &str, linux_xml: &str) -> Option<String> {
        let temp = TempDir::new();
        let candidates = [
            (TargetOs::Macos, TargetArch::Aarch64, "mac.jar", mac_xml),
            (TargetOs::Linux, TargetArch::X64, "linux.jar", linux_xml),
        ]
        .map(|(os, arch, name, xml)| {
            let jar = write_test_jar(temp.path(), name, &[("META-INF/plugin.xml", xml.as_bytes())]);
            (PlatformKey { os, arch }, jar, 0o644)
        });
        let merged = try_merge_os_stamped_plugin_jar("plugins/jcef/lib/jcef.jar", &candidates, temp.path(), 1_700_000_000).unwrap()?;
        Some(String::from_utf8(read_jar_entries(&merged).unwrap().remove("META-INF/plugin.xml").unwrap()).unwrap())
    }

    #[test]
    fn merges_the_versions_of_an_os_stamped_plugin_jar() {
        for suffix in ["", "-IJ"] {
            let merged = merge_variants(
                &variant_xml("mac", &format!("271.12.0{suffix}-mac-arm64"), "271.12"),
                &variant_xml("linux", &format!("271.12.0{suffix}-linux-x86_64"), "271.12"),
            )
            .expect("expected merged jar");
            assert!(merged.contains(&format!("<version>271.12.0{suffix}</version>")), "{merged}");
            assert!(!merged.contains("com.intellij.modules.os.linux"), "{merged}");
            // The embedded content module keeps its dependency.
            assert_eq!(merged.matches("com.intellij.modules.os.mac").count(), 1, "{merged}");
        }
    }

    #[test]
    fn rejects_plugin_jar_merge_when_versions_or_ranges_differ() {
        let mac = variant_xml("mac", "271.12.0-mac-arm64", "271.12");
        for linux in [
            variant_xml("linux", "271.13.0-linux-x86_64", "271.12"),
            variant_xml("linux", "271.12.0-linux-x86_64", "271.*"),
            // The suffix of another platform is no suffix of this one.
            variant_xml("linux", "271.12.0-mac-arm64", "271.12"),
        ] {
            assert_eq!(merge_variants(&mac, &linux), None, "{linux}");
        }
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
        let merged = try_merge_os_stamped_plugin_jar("plugins/foo/lib/foo.jar", &candidates, &work_dir, 1_700_000_000).unwrap();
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
        let (chosen, mode) = resolve_dedup_file(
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
    fn dedups_shared_egg_only_when_native_entries_differ() {
        let temp = TempDir::new();
        let platform = |os| PlatformKey { os, arch: TargetArch::X64 };
        let egg = |name: &str, code: &[u8], library: &[u8]| {
            let entries: [(&str, &[u8]); 2] = [("pydevd.py", code), ("_pydevd_bundle/cython.cpython-39-darwin.so", library)];
            write_test_jar(temp.path(), name, &entries)
        };
        let linux = egg("linux.egg", b"same", b"unsigned");
        let mac = egg("mac.egg", b"same", b"signed on macOS");
        let other = egg("other.egg", b"other", b"signed on macOS");
        let resolve = |second: PathBuf| {
            let candidates = [
                (platform(TargetOs::Linux), linux.clone(), 0o644),
                (platform(TargetOs::Macos), second, 0o644),
            ];
            let path = "plugins/python/debugger-eggs-output/pydevd-pycharm.egg";
            resolve_dedup_file(path, &candidates, true, temp.path(), 1_700_000_000)
        };

        assert_eq!(resolve(mac).unwrap(), (linux.clone(), 0o644));
        let error = resolve(other).unwrap_err();
        assert!(error.to_string().contains("conflicting content"), "unexpected error: {error}");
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
        let err = resolve_dedup_file(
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
            resolve_dedup_file("plugins/air/linux-aarch64/digests.txt", &candidates, true, &work_dir, 1_700_000_000).unwrap();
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
        let err = resolve_dedup_file("plugins/air/linux-aarch64/digests.txt", &candidates, true, &work_dir, 1_700_000_000).unwrap_err();
        assert!(err.to_string().contains("conflicting content"), "unexpected error: {err}");
    }
}
