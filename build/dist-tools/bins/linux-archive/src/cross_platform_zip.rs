// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Cross-platform portable `.zip` archive assembled directly from the six platform `resolved-layout.json` files
//! without copying any `.dist` tree.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use component::layout::read_resolved_layout;
use homestage::home::{Metadata, plan_resolved_home};
use serde_json::{Map, Value};
pub(crate) use ziparchive::cross_platform::PlatformKey;
use ziparchive::cross_platform::{
    ALL_PLATFORMS, CLION_NON_CONFLICTING_BIN_DIRS, TargetArch, TargetOs, TempDirGuard, insert_file_entry, insert_symlink_entry,
    is_skipped_bin_entry, is_skipped_root_entry, resolve_dedup_file, resolve_dedup_symlink, scratch_dir_for,
};
use ziparchive::{PlannedZipEntry, write_planned_zip};

use crate::launch_model::read_launch_model;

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
    let mut clion_bin_links: BTreeMap<String, Vec<(PlatformKey, String)>> = BTreeMap::new();
    let shared_bin_files = shared_bin_files(&by_platform, executable_name, non_conflicting_bin_dirs)?;
    for path in &shared_bin_files {
        let (source, mode) = &linux_x64.files[path];
        insert_file_entry(&mut entries, path.clone(), source.clone(), *mode & 0o777);
    }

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
            if shared_bin_files.contains(path) || is_skipped_bin_entry(rel_path, executable_name) {
                continue;
            }
            insert_file_entry(&mut entries, format!("{bin_prefix}{rel_path}"), source.clone(), *mode & 0o777);
        }
        for (path, target) in &loaded.links {
            let Some(rel_path) = path.strip_prefix("bin/") else {
                continue;
            };
            if non_conflicting_bin_dirs.iter().any(|dir| rel_path.starts_with(dir)) {
                clion_bin_links
                    .entry(path.clone())
                    .or_default()
                    .push((platform_key, target.clone()));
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

    // `sign_home` signs the native files of each platform apart, so a shared native file has another signature in each one.
    for (archive_path, candidates) in clion_bin_candidates {
        let (source, mode) = resolve_dedup_file(&archive_path, &candidates, true, &temp_dir, options.mtime)?;
        insert_file_entry(&mut entries, archive_path, source, mode & 0o777);
    }
    for (archive_path, candidates) in clion_bin_links {
        let target = resolve_dedup_symlink(&archive_path, &candidates)?;
        insert_symlink_entry(&mut entries, archive_path, target);
    }

    // Non-bin root files deduplicated across all six platforms.
    let no_extra_plugins = BTreeSet::new();
    let mut root_candidates: BTreeMap<String, Vec<(PlatformKey, PathBuf, u32)>> = BTreeMap::new();
    let mut root_links: BTreeMap<String, Vec<(PlatformKey, String)>> = BTreeMap::new();
    for platform_key in ALL_PLATFORMS {
        let loaded = &by_platform[&platform_key];
        for (path, (source, mode)) in &loaded.files {
            // A help file of one platform stays out. A help file of every platform is a shared file of the product.
            let shared_help = path.starts_with("help/") && by_platform.values().all(|platform| platform.files.contains_key(path));
            if !shared_help && is_skipped_root_entry(path, product_code, "", platform_key, &no_extra_plugins) {
                continue;
            }
            root_candidates
                .entry(path.clone())
                .or_default()
                .push((platform_key, source.clone(), *mode));
        }
        for (path, target) in &loaded.links {
            if is_skipped_root_entry(path, product_code, "", platform_key, &no_extra_plugins) {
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
        let target = resolve_dedup_symlink(&rel_path, &candidates)?;
        insert_symlink_entry(&mut entries, rel_path, target);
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

/// The files of `bin` that every platform has with equal content. The zip keeps their paths, so a product that reads
/// `bin/<path>` finds them. Each other file of `bin` goes to the directory of its platform.
fn shared_bin_files(
    by_platform: &BTreeMap<PlatformKey, LoadedPlatform>,
    executable_name: &str,
    non_conflicting_bin_dirs: &[&str],
) -> Result<BTreeSet<String>> {
    let mut platforms = by_platform.values();
    let Some(first) = platforms.next() else {
        return Ok(BTreeSet::new());
    };
    let others: Vec<&LoadedPlatform> = platforms.collect();
    let mut shared = BTreeSet::new();
    for (path, (source, _)) in &first.files {
        let Some(rel_path) = path.strip_prefix("bin/") else {
            continue;
        };
        if non_conflicting_bin_dirs.iter().any(|dir| rel_path.starts_with(dir))
            || (rel_path != "brokenPlugins.db" && is_skipped_bin_entry(rel_path, executable_name))
        {
            continue;
        }
        let Some(sources) = others
            .iter()
            .map(|platform| platform.files.get(path).map(|(source, _)| source))
            .collect::<Option<Vec<_>>>()
        else {
            continue;
        };
        if sources.iter().all(|other| *other == source) || all_equal_content(source, &sources)? {
            shared.insert(path.clone());
        }
    }
    Ok(shared)
}

fn all_equal_content(first: &Path, others: &[&PathBuf]) -> Result<bool> {
    let read = |path: &Path| fs::read(path).with_context(|| format!("cannot read {}", path.display()));
    let content = read(first)?;
    for other in others {
        if read(other)? != content {
            return Ok(false);
        }
    }
    Ok(true)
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
    use std::path::Path;

    use testkit::TempDir;
    use ziparchive::list_zip_entries;

    use super::{ALL_PLATFORMS, CrossPlatformZipOptions, PlatformInput, PlatformKey, TargetArch, TargetOs, write_cross_platform_zip};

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
                let mut extra: Vec<(&str, &[u8], u32)> = match p.os {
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
                extra.push(("help/shared.pdf", b"shared", 0o644));
                extra.push(("bin/helpers/shared.py", b"shared", 0o644));
                extra.push(("bin/brokenPlugins.db", b"broken", 0o644));
                if p.os == TargetOs::Macos {
                    extra.push(("help/mac.pdf", b"mac", 0o644));
                }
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
        assert!(entries.contains_key("help/shared.pdf"));
        assert!(entries.contains_key("bin/helpers/shared.py"));
        assert!(entries.contains_key("bin/brokenPlugins.db"));
        assert!(
            !entries
                .keys()
                .any(|name| name.starts_with("bin/") && name.ends_with("/helpers/shared.py") && name != "bin/helpers/shared.py")
        );
        assert!(!entries.contains_key("help/mac.pdf"));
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
    fn takes_one_of_the_separately_signed_files_of_a_shared_clion_bin_directory() {
        let temp = TempDir::new();
        let launch_model = temp.path().join("launch.json");
        fs::write(&launch_model, r#"{"baseFileName": "demo", "productCode": "CL"}"#).unwrap();
        let write = |cfg_of_arm: &[u8]| {
            let platforms: Vec<PlatformInput> = ALL_PLATFORMS
                .into_iter()
                .map(|p| {
                    let is_arm = p.arch == TargetArch::Aarch64;
                    let mut extra: Vec<(&str, &[u8], u32)> =
                        vec![("bin/gdb/share/gdb.cfg", if is_arm { cfg_of_arm } else { b"cfg" }, 0o644)];
                    let (exe, script, dylib): (&[u8], &[u8], &[u8]) = if is_arm {
                        (b"MZ signed for arm64", b"script signed for arm64", b"\xcf\xfa\xed\xfe arm64")
                    } else {
                        (b"MZ signed for x64", b"script signed for x64", b"\xcf\xfa\xed\xfe x64")
                    };
                    match p.os {
                        TargetOs::Windows => {
                            extra.push(("bin/gdb/win/x64/bin/addr2line.exe", exe, 0o644));
                            extra.push(("bin/mingw/lib/Activate.ps1", script, 0o644));
                        }
                        TargetOs::Macos => extra.push(("bin/lldb/mac/tool", dylib, 0o755)),
                        TargetOs::Linux => {}
                    }
                    write_fixture_platform(temp.path(), p, &extra)
                })
                .collect();
            let out = temp.path().join("demo.zip");
            write_cross_platform_zip(&CrossPlatformZipOptions {
                platforms: &platforms,
                launch_model: &launch_model,
                dependencies: &[],
                mtime: 1_700_000_000,
                compression_level: 6,
                out: &out,
            })
            .map(|()| out)
        };

        let out = write(b"cfg").unwrap();
        let mut archive = fs::File::open(&out).unwrap();
        let contents: std::collections::BTreeMap<String, Vec<u8>> = list_zip_entries(&out)
            .unwrap()
            .into_iter()
            .map(|entry| (entry.name.clone(), ziparchive::read_zip_entry(&mut archive, &out, &entry).unwrap()))
            .collect();
        assert_eq!(contents["bin/gdb/win/x64/bin/addr2line.exe"], b"MZ signed for x64");
        assert_eq!(contents["bin/mingw/lib/Activate.ps1"], b"script signed for x64");
        assert_eq!(contents["bin/lldb/mac/tool"], b"\xcf\xfa\xed\xfe arm64");

        let error = write(b"another cfg").unwrap_err();
        assert!(
            format!("{error:#}").contains("conflicting content for bin/gdb/share/gdb.cfg"),
            "{error:#}"
        );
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
}
