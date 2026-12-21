// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Reads, merges, and writes runtime module repositories (`modules/module-descriptors.dat` and
//! `modules/module-descriptors.jar`) for cross-platform distributions.
//!
//! Mirrors `CompactFileReader`, `CompactFileWriter`, `CachedClasspathComputation`, `JarFileSerializer`,
//! `ModuleXmlSerializer`, and `PluginHeaderXmlSerializer` in `community/platform/runtime/repository`.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::Write as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use ziparchive::{PlannedZipEntry, ZipEntryContent, write_planned_zip};

const COMPACT_FORMAT_VERSION: i32 = 3;
const SPECIFICATION_VERSION: &str = "0.1";
const SPECIFICATION_TITLE: &str = "IntelliJ Runtime Module Repository";
const LEGACY_JPS_MODULE_NAMESPACE: &str = "$legacy_jps_module";
const S_IFREG: u32 = 0o100_000;

const OS_DEP_PREFIX: &str = "com.intellij.modules.os.";
const ARCH_DEP_PREFIX: &str = "com.intellij.modules.arch.";

#[derive(Debug, Clone, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub(crate) struct ModuleId {
    pub(crate) namespace: String,
    pub(crate) name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct ModuleDescriptor {
    pub(crate) id: ModuleId,
    pub(crate) visibility: u8,
    pub(crate) dependencies: Vec<ModuleId>,
    pub(crate) resource_paths: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct IncludedModule {
    pub(crate) module_id: ModuleId,
    pub(crate) loading_rule: u8,
    pub(crate) required_if_available: Option<ModuleId>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct PluginHeader {
    pub(crate) plugin_id: String,
    pub(crate) descriptor_module_id: ModuleId,
    pub(crate) included_modules: Vec<IncludedModule>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct CompactRepository {
    pub(crate) generator_version: i32,
    pub(crate) bootstrap_module_name: Option<String>,
    pub(crate) bootstrap_classpath: Vec<String>,
    pub(crate) descriptors: Vec<ModuleDescriptor>,
    pub(crate) plugin_headers: Vec<PluginHeader>,
}

/// Reads all platform `modules/module-descriptors.dat` files, merges their descriptors and plugin headers,
/// strips `com.intellij.modules.os.*` and `com.intellij.modules.arch.*` dependencies, and writes both
/// `module-descriptors.dat` and `module-descriptors.jar` into `work_dir`.
pub(crate) fn merge_and_write_cross_platform_repository(
    platform_dat_paths: &[&Path],
    work_dir: &Path,
    mtime: u64,
) -> Result<(PathBuf, PathBuf)> {
    if platform_dat_paths.is_empty() {
        bail!("cannot build cross-platform module repository: no platform module-descriptors.dat provided");
    }
    let mut repos = Vec::with_capacity(platform_dat_paths.len());
    for path in platform_dat_paths {
        let bytes = fs::read(path).with_context(|| format!("cannot read {}", path.display()))?;
        let repo = read_compact_file(&bytes).with_context(|| format!("cannot parse {}", path.display()))?;
        repos.push(repo);
    }
    let merged = merge_repositories(&repos);

    fs::create_dir_all(work_dir).with_context(|| format!("cannot create {}", work_dir.display()))?;
    let dat_path = work_dir.join("module-descriptors.dat");
    let dat_bytes = write_compact_bytes(&merged)?;
    fs::write(&dat_path, dat_bytes).with_context(|| format!("cannot write {}", dat_path.display()))?;

    let jar_path = work_dir.join("module-descriptors.jar");
    write_jar_file(&merged, work_dir, mtime, &jar_path)?;

    Ok((dat_path, jar_path))
}

pub(crate) fn merge_repositories(repos: &[CompactRepository]) -> CompactRepository {
    let first = &repos[0];
    let mut descriptors_by_id: BTreeMap<ModuleId, ModuleDescriptor> = BTreeMap::new();
    let mut headers_by_plugin_id: BTreeMap<String, PluginHeader> = BTreeMap::new();

    for repo in repos {
        for descriptor in &repo.descriptors {
            let filtered_deps = descriptor.dependencies.iter().filter(|dep| !is_os_or_arch_dep(&dep.name));
            match descriptors_by_id.get_mut(&descriptor.id) {
                Some(existing) => {
                    for dep in filtered_deps {
                        if !existing.dependencies.contains(dep) {
                            existing.dependencies.push(dep.clone());
                        }
                    }
                    for resource in &descriptor.resource_paths {
                        if !existing.resource_paths.contains(resource) {
                            existing.resource_paths.push(resource.clone());
                        }
                    }
                }
                None => {
                    descriptors_by_id.insert(
                        descriptor.id.clone(),
                        ModuleDescriptor {
                            id: descriptor.id.clone(),
                            visibility: descriptor.visibility,
                            dependencies: filtered_deps.cloned().collect(),
                            resource_paths: descriptor.resource_paths.clone(),
                        },
                    );
                }
            }
        }
        for header in &repo.plugin_headers {
            match headers_by_plugin_id.get_mut(&header.plugin_id) {
                Some(existing) => {
                    for included in &header.included_modules {
                        if !existing.included_modules.iter().any(|cur| cur.module_id == included.module_id) {
                            existing.included_modules.push(included.clone());
                        }
                    }
                }
                None => {
                    headers_by_plugin_id.insert(header.plugin_id.clone(), header.clone());
                }
            }
        }
    }

    let descriptors: Vec<ModuleDescriptor> = descriptors_by_id.into_values().collect();
    let plugin_headers: Vec<PluginHeader> = headers_by_plugin_id.into_values().collect();
    let bootstrap_classpath = match &first.bootstrap_module_name {
        Some(bootstrap_module_name) => compute_bootstrap_classpath(&descriptors, bootstrap_module_name),
        None => Vec::new(),
    };

    CompactRepository {
        generator_version: first.generator_version,
        bootstrap_module_name: first.bootstrap_module_name.clone(),
        bootstrap_classpath,
        descriptors,
        plugin_headers,
    }
}

fn is_os_or_arch_dep(name: &str) -> bool {
    name.starts_with(OS_DEP_PREFIX) || name.starts_with(ARCH_DEP_PREFIX)
}

fn compute_bootstrap_classpath(descriptors: &[ModuleDescriptor], bootstrap_module_name: &str) -> Vec<String> {
    let by_id: HashMap<&ModuleId, &ModuleDescriptor> = descriptors.iter().map(|desc| (&desc.id, desc)).collect();
    let legacy_id = ModuleId {
        namespace: LEGACY_JPS_MODULE_NAMESPACE.to_owned(),
        name: bootstrap_module_name.to_owned(),
    };
    let root_id = if by_id.contains_key(&legacy_id) {
        legacy_id
    } else {
        ModuleId {
            namespace: String::new(),
            name: bootstrap_module_name.to_owned(),
        }
    };
    let mut visited = HashSet::new();
    let mut classpath = Vec::new();
    let mut seen_paths = HashSet::new();
    collect_classpath_entries(&root_id, &by_id, &mut visited, &mut seen_paths, &mut classpath);
    classpath
}

fn collect_classpath_entries(
    module_id: &ModuleId,
    by_id: &HashMap<&ModuleId, &ModuleDescriptor>,
    visited: &mut HashSet<ModuleId>,
    seen_paths: &mut HashSet<String>,
    classpath: &mut Vec<String>,
) {
    if !visited.insert(module_id.clone()) {
        return;
    }
    let Some(descriptor) = by_id.get(module_id) else {
        return;
    };
    for path in &descriptor.resource_paths {
        if seen_paths.insert(path.clone()) {
            classpath.push(path.clone());
        }
    }
    for dep in &descriptor.dependencies {
        collect_classpath_entries(dep, by_id, visited, seen_paths, classpath);
    }
}

pub(crate) fn read_compact_file(bytes: &[u8]) -> Result<CompactRepository> {
    let mut reader = DataReader::new(bytes);
    let format_version = reader.read_i32()?;
    if format_version != COMPACT_FORMAT_VERSION {
        bail!("unsupported module-descriptors.dat format version {format_version}, expected {COMPACT_FORMAT_VERSION}");
    }
    let generator_version = reader.read_i32()?;
    let has_bootstrap = reader.read_bool()?;
    let (bootstrap_module_name, bootstrap_classpath) = if has_bootstrap {
        let module_name = reader.read_utf()?;
        let count = reader.read_usize("bootstrap classpath size")?;
        let mut entries = Vec::with_capacity(count);
        for _ in 0..count {
            entries.push(reader.read_utf()?);
        }
        (Some(module_name), entries)
    } else {
        (None, Vec::new())
    };

    let namespaces_count = reader.read_usize("namespaces count")?;
    let mut namespaces = Vec::with_capacity(namespaces_count);
    for _ in 0..namespaces_count {
        namespaces.push(reader.read_utf()?);
    }

    let descriptors_count = reader.read_usize("module descriptors count")?;
    let unresolved_count = reader.read_usize("unresolved module count")?;
    let total_ids = descriptors_count + unresolved_count;
    let mut module_ids = Vec::with_capacity(total_ids);
    for _ in 0..total_ids {
        let ns_index = reader.read_usize("namespace index")?;
        let name = reader.read_utf()?;
        let Some(namespace) = namespaces.get(ns_index) else {
            bail!("invalid namespace index {ns_index} for module '{name}'");
        };
        module_ids.push(ModuleId {
            namespace: namespace.clone(),
            name,
        });
    }

    let mut descriptors = Vec::with_capacity(descriptors_count);
    for descriptor_id in module_ids.iter().take(descriptors_count) {
        let visibility = reader.read_u8()?;
        if visibility > 2 {
            bail!("invalid visibility index {visibility} for '{}'", descriptor_id.name);
        }
        let deps_count = reader.read_usize("dependencies count")?;
        let mut dependencies = Vec::with_capacity(deps_count);
        for _ in 0..deps_count {
            let dep_index = reader.read_usize("dependency index")?;
            let Some(dep_id) = module_ids.get(dep_index) else {
                bail!("invalid dependency index {dep_index} for '{}'", descriptor_id.name);
            };
            dependencies.push(dep_id.clone());
        }
        let resources_count = reader.read_usize("resource paths count")?;
        let mut resource_paths = Vec::with_capacity(resources_count);
        for _ in 0..resources_count {
            resource_paths.push(reader.read_utf()?);
        }
        descriptors.push(ModuleDescriptor {
            id: descriptor_id.clone(),
            visibility,
            dependencies,
            resource_paths,
        });
    }

    let headers_count = reader.read_usize("plugin headers count")?;
    let mut plugin_headers = Vec::with_capacity(headers_count);
    for _ in 0..headers_count {
        let plugin_id = reader.read_utf()?;
        let desc_mod_index = reader.read_usize("plugin descriptor module index")?;
        let Some(descriptor_module_id) = module_ids.get(desc_mod_index) else {
            bail!("invalid plugin descriptor module index {desc_mod_index} for '{plugin_id}'");
        };
        let included_count = reader.read_usize("included modules count")?;
        let mut included_modules = Vec::with_capacity(included_count);
        for _ in 0..included_count {
            let mod_index = reader.read_usize("included module index")?;
            let Some(module_id) = module_ids.get(mod_index) else {
                bail!("invalid included module index {mod_index} for '{plugin_id}'");
            };
            let loading_rule = reader.read_u8()?;
            if loading_rule > 3 {
                bail!("invalid loading rule index {loading_rule} for '{}'", module_id.name);
            }
            let req_index = reader.read_i32()?;
            let required_if_available = if req_index == -1 {
                None
            } else {
                let idx = usize::try_from(req_index)
                    .with_context(|| format!("invalid required-if-available index {req_index} for '{plugin_id}'"))?;
                let Some(req_id) = module_ids.get(idx) else {
                    bail!("invalid required-if-available index {req_index} for '{plugin_id}'");
                };
                Some(req_id.clone())
            };
            included_modules.push(IncludedModule {
                module_id: module_id.clone(),
                loading_rule,
                required_if_available,
            });
        }
        plugin_headers.push(PluginHeader {
            plugin_id,
            descriptor_module_id: descriptor_module_id.clone(),
            included_modules,
        });
    }

    Ok(CompactRepository {
        generator_version,
        bootstrap_module_name,
        bootstrap_classpath,
        descriptors,
        plugin_headers,
    })
}

pub(crate) fn write_compact_bytes(repo: &CompactRepository) -> Result<Vec<u8>> {
    let mut out = DataWriter::default();
    out.write_i32(COMPACT_FORMAT_VERSION);
    out.write_i32(repo.generator_version);

    match &repo.bootstrap_module_name {
        Some(bootstrap_module_name) => {
            out.write_bool(true);
            out.write_utf(bootstrap_module_name)?;
            out.write_usize(repo.bootstrap_classpath.len())?;
            for entry in &repo.bootstrap_classpath {
                out.write_utf(entry)?;
            }
        }
        None => {
            out.write_bool(false);
        }
    }

    let mut descriptors = repo.descriptors.clone();
    descriptors.sort_by(|left, right| left.id.cmp(&right.id));
    let mut plugin_headers = repo.plugin_headers.clone();
    plugin_headers.sort_by(|left, right| left.plugin_id.cmp(&right.plugin_id));

    let mut module_id_indexes: HashMap<ModuleId, i32> = HashMap::with_capacity(descriptors.len());
    let mut all_module_ids: Vec<ModuleId> = Vec::with_capacity(descriptors.len());
    for desc in &descriptors {
        let idx = i32::try_from(all_module_ids.len()).context("too many module descriptors")?;
        module_id_indexes.insert(desc.id.clone(), idx);
        all_module_ids.push(desc.id.clone());
    }

    let mut ensure_id = |id: &ModuleId| -> Result<()> {
        if !module_id_indexes.contains_key(id) {
            let idx = i32::try_from(all_module_ids.len()).context("too many module IDs")?;
            module_id_indexes.insert(id.clone(), idx);
            all_module_ids.push(id.clone());
        }
        Ok(())
    };

    for desc in &descriptors {
        for dep in &desc.dependencies {
            ensure_id(dep)?;
        }
    }
    for header in &plugin_headers {
        ensure_id(&header.descriptor_module_id)?;
        for included in &header.included_modules {
            ensure_id(&included.module_id)?;
            if let Some(req) = &included.required_if_available {
                ensure_id(req)?;
            }
        }
    }

    let mut namespaces: Vec<String> = Vec::new();
    let mut namespace_indexes: HashMap<String, i32> = HashMap::new();
    for id in &all_module_ids {
        if !namespace_indexes.contains_key(&id.namespace) {
            let idx = i32::try_from(namespaces.len()).context("too many namespaces")?;
            namespace_indexes.insert(id.namespace.clone(), idx);
            namespaces.push(id.namespace.clone());
        }
    }

    out.write_usize(namespaces.len())?;
    for namespace in &namespaces {
        out.write_utf(namespace)?;
    }

    out.write_usize(descriptors.len())?;
    out.write_usize(all_module_ids.len() - descriptors.len())?;

    for id in &all_module_ids {
        out.write_i32(namespace_indexes[&id.namespace]);
        out.write_utf(&id.name)?;
    }

    for desc in &descriptors {
        out.write_u8(desc.visibility);
        out.write_usize(desc.dependencies.len())?;
        for dep in &desc.dependencies {
            out.write_i32(module_id_indexes[dep]);
        }
        out.write_usize(desc.resource_paths.len())?;
        for path in &desc.resource_paths {
            out.write_utf(path)?;
        }
    }

    out.write_usize(plugin_headers.len())?;
    for header in &plugin_headers {
        out.write_utf(&header.plugin_id)?;
        out.write_i32(module_id_indexes[&header.descriptor_module_id]);
        out.write_usize(header.included_modules.len())?;
        for included in &header.included_modules {
            out.write_i32(module_id_indexes[&included.module_id]);
            out.write_u8(included.loading_rule);
            match &included.required_if_available {
                Some(req) => out.write_i32(module_id_indexes[req]),
                None => out.write_i32(-1),
            }
        }
    }

    Ok(out.buf)
}

fn write_jar_file(repo: &CompactRepository, work_dir: &Path, mtime: u64, jar_path: &Path) -> Result<()> {
    let entries_dir = work_dir.join("module-descriptors-jar-entries");
    fs::create_dir_all(&entries_dir).with_context(|| format!("cannot create {}", entries_dir.display()))?;

    let mut planned = Vec::with_capacity(1 + repo.descriptors.len() + repo.plugin_headers.len());

    let manifest = render_manifest(repo);
    let manifest_file = entries_dir.join("MANIFEST.MF");
    fs::write(&manifest_file, &manifest).with_context(|| format!("cannot write {}", manifest_file.display()))?;
    planned.push(PlannedZipEntry {
        archive_name: "META-INF/MANIFEST.MF".to_owned(),
        content: ZipEntryContent::File(manifest_file),
        unix_mode: S_IFREG | 0o644,
        size_hint: manifest.len() as u64,
    });

    for (index, desc) in repo.descriptors.iter().enumerate() {
        let file_name = if desc.id.namespace.is_empty() {
            format!("{}.xml", desc.id.name)
        } else {
            format!("{}_{}.xml", desc.id.name, desc.id.namespace)
        };
        let xml = render_module_xml(desc);
        let entry_file = entries_dir.join(format!("mod-{index}.xml"));
        fs::write(&entry_file, &xml).with_context(|| format!("cannot write {}", entry_file.display()))?;
        planned.push(PlannedZipEntry {
            archive_name: file_name,
            content: ZipEntryContent::File(entry_file),
            unix_mode: S_IFREG | 0o644,
            size_hint: xml.len() as u64,
        });
    }

    for (index, header) in repo.plugin_headers.iter().enumerate() {
        let file_name = format!("plugins/{}.xml", header.descriptor_module_id.name);
        let xml = render_plugin_header_xml(header);
        let entry_file = entries_dir.join(format!("plugin-{index}.xml"));
        fs::write(&entry_file, &xml).with_context(|| format!("cannot write {}", entry_file.display()))?;
        planned.push(PlannedZipEntry {
            archive_name: file_name,
            content: ZipEntryContent::File(entry_file),
            unix_mode: S_IFREG | 0o644,
            size_hint: xml.len() as u64,
        });
    }

    write_planned_zip(&planned, mtime, 6, jar_path)
}

fn render_manifest(repo: &CompactRepository) -> Vec<u8> {
    let mut out = Vec::new();
    write_manifest_line(&mut out, "Manifest-Version", "1.0");
    write_manifest_line(&mut out, "Specification-Title", SPECIFICATION_TITLE);
    write_manifest_line(&mut out, "Specification-Version", SPECIFICATION_VERSION);
    write_manifest_line(
        &mut out,
        "Implementation-Version",
        &format!("{SPECIFICATION_VERSION}.{}", repo.generator_version),
    );
    if let Some(bootstrap_module_name) = &repo.bootstrap_module_name {
        write_manifest_line(&mut out, "Bootstrap-Module-Name", bootstrap_module_name);
        write_manifest_line(&mut out, "Bootstrap-Class-Path", &repo.bootstrap_classpath.join(" "));
    }
    out.extend_from_slice(b"\r\n");
    out
}

/// Writes a JAR manifest attribute wrapped to at most 72 bytes per line per the JAR specification.
fn write_manifest_line(out: &mut Vec<u8>, name: &str, value: &str) {
    let full = format!("{name}: {value}");
    let bytes = full.as_bytes();
    let mut pos = 0;
    let mut first = true;
    while pos < bytes.len() {
        let limit = if first { 70 } else { 69 };
        let mut end = (pos + limit).min(bytes.len());
        while end > pos && !full.is_char_boundary(end) {
            end -= 1;
        }
        if !first {
            out.push(b' ');
        }
        out.extend_from_slice(&bytes[pos..end]);
        out.extend_from_slice(b"\r\n");
        pos = end;
        first = false;
    }
}

fn render_module_xml(desc: &ModuleDescriptor) -> Vec<u8> {
    let mut out = Vec::new();
    let visibility = match desc.visibility {
        1 => "internal",
        2 => "public",
        _ => "private",
    };
    let _ = write!(
        out,
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<module name=\"{}\" namespace=\"{}\" visibility=\"{visibility}\">",
        xml_escape(&desc.id.name),
        xml_escape(&desc.id.namespace),
    );
    if !desc.dependencies.is_empty() {
        out.extend_from_slice(b"\n  <dependencies>");
        for dep in &desc.dependencies {
            if dep.namespace.is_empty() {
                let _ = write!(out, "\n    <module name=\"{}\"/>", xml_escape(&dep.name));
            } else {
                let _ = write!(
                    out,
                    "\n    <module name=\"{}\" namespace=\"{}\"/>",
                    xml_escape(&dep.name),
                    xml_escape(&dep.namespace),
                );
            }
        }
        out.extend_from_slice(b"\n  </dependencies>");
    }
    if !desc.resource_paths.is_empty() {
        out.extend_from_slice(b"\n  <resources>");
        for path in &desc.resource_paths {
            let _ = write!(out, "\n    <resource-root path=\"{}\"/>", xml_escape(path));
        }
        out.extend_from_slice(b"\n  </resources>");
    }
    out.extend_from_slice(b"\n</module>");
    out
}

fn render_plugin_header_xml(header: &PluginHeader) -> Vec<u8> {
    let mut out = Vec::new();
    let _ = write!(
        out,
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- The IDE doesn't use this file; it takes data from module-descriptors.dat instead -->\n<plugin id=\"{}\">\n  <plugin-descriptor-module name=\"{}\" namespace=\"{}\"/>",
        xml_escape(&header.plugin_id),
        xml_escape(&header.descriptor_module_id.name),
        xml_escape(&header.descriptor_module_id.namespace),
    );
    for included in &header.included_modules {
        let loading = match included.loading_rule {
            0 => "embedded",
            1 => "required",
            2 => "optional",
            _ => "on-demand",
        };
        let _ = write!(
            out,
            "\n  <module name=\"{}\" namespace=\"{}\" loading=\"{loading}\"",
            xml_escape(&included.module_id.name),
            xml_escape(&included.module_id.namespace),
        );
        if let Some(req) = &included.required_if_available {
            let _ = write!(out, " required-if-available=\"{}\"", xml_escape(&req.name));
        }
        out.extend_from_slice(b"/>");
    }
    out.extend_from_slice(b"\n</plugin>");
    out
}

fn xml_escape(value: &str) -> String {
    let mut escaped = String::with_capacity(value.len());
    for ch in value.chars() {
        match ch {
            '&' => escaped.push_str("&amp;"),
            '<' => escaped.push_str("&lt;"),
            '>' => escaped.push_str("&gt;"),
            '"' => escaped.push_str("&quot;"),
            _ => escaped.push(ch),
        }
    }
    escaped
}

struct DataReader<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl<'a> DataReader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, pos: 0 }
    }

    fn read_exact(&mut self, len: usize) -> Result<&'a [u8]> {
        let end = self
            .pos
            .checked_add(len)
            .context("integer overflow reading module-descriptors.dat")?;
        if end > self.bytes.len() {
            bail!("unexpected EOF in module-descriptors.dat at offset {} (need {len} bytes)", self.pos);
        }
        let slice = &self.bytes[self.pos..end];
        self.pos = end;
        Ok(slice)
    }

    fn read_u8(&mut self) -> Result<u8> {
        Ok(self.read_exact(1)?[0])
    }

    fn read_bool(&mut self) -> Result<bool> {
        Ok(self.read_u8()? != 0)
    }

    fn read_i32(&mut self) -> Result<i32> {
        let raw: [u8; 4] = self.read_exact(4)?.try_into().expect("4 bytes");
        Ok(i32::from_be_bytes(raw))
    }

    fn read_usize(&mut self, label: &str) -> Result<usize> {
        let value = self.read_i32()?;
        usize::try_from(value).with_context(|| format!("negative {label}: {value}"))
    }

    fn read_utf(&mut self) -> Result<String> {
        let len_bytes: [u8; 2] = self.read_exact(2)?.try_into().expect("2 bytes");
        let len = usize::from(u16::from_be_bytes(len_bytes));
        let raw = self.read_exact(len)?;
        let text = std::str::from_utf8(raw).context("non-UTF-8 string in module-descriptors.dat")?;
        Ok(text.to_owned())
    }
}

#[derive(Default)]
struct DataWriter {
    buf: Vec<u8>,
}

impl DataWriter {
    fn write_u8(&mut self, value: u8) {
        self.buf.push(value);
    }

    fn write_bool(&mut self, value: bool) {
        self.buf.push(u8::from(value));
    }

    fn write_i32(&mut self, value: i32) {
        self.buf.extend_from_slice(&value.to_be_bytes());
    }

    fn write_usize(&mut self, value: usize) -> Result<()> {
        let as_i32 = i32::try_from(value).context("count exceeds i32::MAX")?;
        self.write_i32(as_i32);
        Ok(())
    }

    fn write_utf(&mut self, text: &str) -> Result<()> {
        let bytes = text.as_bytes();
        let len = u16::try_from(bytes.len()).with_context(|| format!("UTF string too long for DataOutputStream: {}", bytes.len()))?;
        self.buf.extend_from_slice(&len.to_be_bytes());
        self.buf.extend_from_slice(bytes);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use std::fs::File;

    use testkit::TempDir;
    use ziparchive::{list_zip_entries, read_zip_entry};

    use super::*;

    fn mod_id(namespace: &str, name: &str) -> ModuleId {
        ModuleId {
            namespace: namespace.to_owned(),
            name: name.to_owned(),
        }
    }

    fn sample_repo(os_dep: &str, arch_dep: &str, extra_jar: Option<&str>, os_only_plugin: Option<&str>) -> CompactRepository {
        let mut descriptors = vec![
            ModuleDescriptor {
                id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, "intellij.platform.boot"),
                visibility: 2,
                dependencies: vec![mod_id(LEGACY_JPS_MODULE_NAMESPACE, "intellij.platform.util")],
                resource_paths: vec!["../lib/boot.jar".to_owned()],
            },
            ModuleDescriptor {
                id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, "intellij.platform.util"),
                visibility: 2,
                dependencies: vec![],
                resource_paths: vec!["../lib/util.jar".to_owned()],
            },
            ModuleDescriptor {
                id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, "intellij.jna.plugin"),
                visibility: 2,
                dependencies: vec![
                    mod_id("$plugin_descriptor_module", os_dep),
                    mod_id("$plugin_descriptor_module", arch_dep),
                    mod_id("$plugin_descriptor_module", "com.intellij.modules.platform"),
                ],
                resource_paths: extra_jar.map_or_else(
                    || vec!["../plugins/jna/lib/jna-plugin.jar".to_owned()],
                    |jar| vec!["../plugins/jna/lib/jna-plugin.jar".to_owned(), jar.to_owned()],
                ),
            },
        ];
        let mut plugin_headers = vec![PluginHeader {
            plugin_id: "com.intellij.jna".to_owned(),
            descriptor_module_id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, "intellij.jna.plugin"),
            included_modules: vec![IncludedModule {
                module_id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, "intellij.jna.plugin"),
                loading_rule: 0,
                required_if_available: None,
            }],
        }];
        if let Some(plugin_mod) = os_only_plugin {
            descriptors.push(ModuleDescriptor {
                id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, plugin_mod),
                visibility: 2,
                dependencies: vec![mod_id("$plugin_descriptor_module", os_dep)],
                resource_paths: vec![format!("../plugins/{plugin_mod}/lib/{plugin_mod}.jar")],
            });
            plugin_headers.push(PluginHeader {
                plugin_id: plugin_mod.to_owned(),
                descriptor_module_id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, plugin_mod),
                included_modules: vec![IncludedModule {
                    module_id: mod_id(LEGACY_JPS_MODULE_NAMESPACE, plugin_mod),
                    loading_rule: 1,
                    required_if_available: None,
                }],
            });
        }
        CompactRepository {
            generator_version: 2,
            bootstrap_module_name: Some("intellij.platform.boot".to_owned()),
            bootstrap_classpath: vec!["../lib/boot.jar".to_owned(), "../lib/util.jar".to_owned()],
            descriptors,
            plugin_headers,
        }
    }

    #[test]
    fn merges_platforms_strips_os_arch_deps_and_preserves_platform_resources() {
        let dir = TempDir::new();
        let linux_dat = dir.path().join("linux.dat");
        let win_dat = dir.path().join("win.dat");
        let mac_dat = dir.path().join("mac.dat");

        fs::write(
            &linux_dat,
            write_compact_bytes(&sample_repo(
                "com.intellij.modules.os.linux",
                "com.intellij.modules.arch.x86_64",
                None,
                None,
            ))
            .unwrap(),
        )
        .unwrap();
        fs::write(
            &win_dat,
            write_compact_bytes(&sample_repo(
                "com.intellij.modules.os.windows",
                "com.intellij.modules.arch.x86_64",
                Some("../plugins/jna/lib/jna-win.jar"),
                Some("intellij.win.only"),
            ))
            .unwrap(),
        )
        .unwrap();
        fs::write(
            &mac_dat,
            write_compact_bytes(&sample_repo(
                "com.intellij.modules.os.mac",
                "com.intellij.modules.arch.arm64",
                None,
                None,
            ))
            .unwrap(),
        )
        .unwrap();

        let out_dir = dir.path().join("merged");
        let (dat_path, jar_path) = merge_and_write_cross_platform_repository(
            &[linux_dat.as_path(), win_dat.as_path(), mac_dat.as_path()],
            &out_dir,
            1_700_000_000,
        )
        .unwrap();

        let dat_bytes = fs::read(&dat_path).unwrap();
        let dat_text = String::from_utf8_lossy(&dat_bytes);
        assert!(!dat_text.contains("com.intellij.modules.os."));
        assert!(!dat_text.contains("com.intellij.modules.arch."));

        let parsed = read_compact_file(&dat_bytes).unwrap();
        assert_eq!(parsed.bootstrap_module_name.as_deref(), Some("intellij.platform.boot"));
        assert_eq!(parsed.bootstrap_classpath, vec!["../lib/boot.jar", "../lib/util.jar"]);

        let jna = parsed.descriptors.iter().find(|d| d.id.name == "intellij.jna.plugin").unwrap();
        assert_eq!(
            jna.dependencies,
            vec![mod_id("$plugin_descriptor_module", "com.intellij.modules.platform")]
        );
        assert_eq!(
            jna.resource_paths,
            vec!["../plugins/jna/lib/jna-plugin.jar", "../plugins/jna/lib/jna-win.jar"]
        );
        assert!(parsed.descriptors.iter().any(|d| d.id.name == "intellij.win.only"));
        assert!(parsed.plugin_headers.iter().any(|h| h.plugin_id == "intellij.win.only"));

        let jar_entries = list_zip_entries(&jar_path).unwrap();
        assert_eq!(jar_entries[0].name, "META-INF/MANIFEST.MF");
        let mut jar_file = File::open(&jar_path).unwrap();
        for entry in &jar_entries {
            let content = read_zip_entry(&mut jar_file, &jar_path, entry).unwrap();
            let text = String::from_utf8(content).unwrap();
            assert!(!text.contains("com.intellij.modules.os."), "OS dep leaked into {}", entry.name);
            assert!(!text.contains("com.intellij.modules.arch."), "arch dep leaked into {}", entry.name);
        }
    }
}
