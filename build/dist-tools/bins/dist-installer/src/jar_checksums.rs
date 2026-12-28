// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Computes SHA-256 and SHA-1 checksums for every jar listed in `runtime-module-repository-layout.json` directly from
//! `resolved-layout.json`, so SBOM generation needs no copied `.dist` tree.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use checksums::{Checksums, JarChecksums};
use rayon::prelude::*;
use serde::Deserialize;

use crate::resolved_layout::{self, ResolvedLayoutEntry};

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeLayout {
    #[serde(default)]
    plugins: Vec<RuntimePlugin>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuntimePlugin {
    #[serde(default)]
    descriptor_module: String,
    #[serde(default)]
    additional_frontend_only_plugin: bool,
    #[serde(default)]
    entries: Vec<RuntimeEntry>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeEntry {
    path: Option<String>,
}

/// Computes SHA-256 and SHA-1 checksums for all jars named in `content_path` (`runtime-module-repository-layout.json`)
/// by resolving each jar's source path from `layout_path` (`resolved-layout.json`) and writes the JSON table to `out`.
pub(crate) fn write(layout_path: &Path, content_path: &Path, out: &Path) -> Result<usize> {
    let layout = resolved_layout::read(layout_path)?;
    let mut sources_by_path: BTreeMap<String, PathBuf> = BTreeMap::new();
    for entry in layout.entries {
        if let ResolvedLayoutEntry::File { path, source, metadata } = entry
            && !metadata
        {
            sources_by_path.insert(path, source);
        }
    }

    let content_text = fs::read_to_string(content_path).with_context(|| format!("cannot read {}", content_path.display()))?;
    let runtime_layout: RuntimeLayout = serde_json::from_str(&content_text)
        .with_context(|| format!("{} is not a runtime module repository layout", content_path.display()))?;

    let mut jar_paths = BTreeSet::new();
    for plugin in runtime_layout.plugins {
        if plugin.additional_frontend_only_plugin {
            continue;
        }
        for entry in plugin.entries {
            let Some(path) = entry.path else {
                bail!(
                    "An entry of the plugin {} of {} has no path",
                    plugin.descriptor_module,
                    content_path.display()
                );
            };
            jar_paths.insert(path);
        }
    }

    let mut jobs: Vec<(String, PathBuf)> = Vec::with_capacity(jar_paths.len());
    let mut missing = Vec::new();
    for jar_path in jar_paths {
        match sources_by_path.get(&jar_path) {
            Some(source) => jobs.push((jar_path, source.clone())),
            None => missing.push(jar_path),
        }
    }
    if !missing.is_empty() {
        bail!(
            "{} is missing {} jar(s) listed in {}: {}",
            layout_path.display(),
            missing.len(),
            content_path.display(),
            missing.join(", ")
        );
    }

    let computed: Vec<(String, Checksums)> = jobs
        .into_par_iter()
        .map(|(jar_path, source)| {
            let checksum = Checksums::of_file(&source).with_context(|| format!("cannot hash {jar_path} ({})", source.display()))?;
            Ok((jar_path, checksum))
        })
        .collect::<Result<Vec<_>>>()?;

    let mut jars = BTreeMap::new();
    for (jar_path, checksum) in computed {
        jars.insert(jar_path, checksum);
    }
    let count = jars.len();
    let doc = JarChecksums::new(jars);
    let encoded = serde_json::to_string_pretty(&doc).context("cannot serialize jar checksums")?;
    if let Some(parent) = out.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    fs::write(out, format!("{encoded}\n")).with_context(|| format!("cannot write {}", out.display()))?;
    Ok(count)
}

#[cfg(test)]
mod tests {
    use std::fs;

    use testkit::TempDir;

    use checksums::JarChecksums;

    use super::write;

    #[test]
    fn writes_sha256_and_sha1_for_jars_from_resolved_layout() {
        let temp = TempDir::new();
        let app_jar = temp.path().join("app.jar");
        let plugin_jar = temp.path().join("plugin.jar");
        fs::write(&app_jar, b"abc").unwrap();
        fs::write(&plugin_jar, b"").unwrap();

        let layout = temp.path().join("resolved-layout.json");
        fs::write(
            &layout,
            serde_json::json!({
                "version": 1,
                "entries": [
                    { "kind": "file", "path": "lib/app.jar", "source": app_jar.display().to_string(), "mode": 420 },
                    { "kind": "file", "path": "plugins/p/lib/plugin.jar", "source": plugin_jar.display().to_string(), "mode": 420 },
                    { "kind": "file", "path": "core-classpath.txt", "source": app_jar.display().to_string(), "mode": 420, "metadata": true }
                ]
            })
            .to_string(),
        )
        .unwrap();

        let content = temp.path().join("runtime-module-repository-layout.json");
        fs::write(
            &content,
            serde_json::json!({
                "plugins": [
                    {
                        "descriptorModule": "core",
                        "entries": [
                            { "kind": "module", "name": "core", "path": "lib/app.jar" },
                            { "kind": "projectLibrary", "name": "lib.a", "path": "lib/app.jar" }
                        ]
                    },
                    {
                        "descriptorModule": "p",
                        "entries": [
                            { "kind": "moduleLibrary", "name": "p", "path": "plugins/p/lib/plugin.jar" }
                        ]
                    },
                    {
                        "descriptorModule": "frontend.only",
                        "additionalFrontendOnlyPlugin": true,
                        "entries": [
                            { "kind": "module", "name": "frontend.only" }
                        ]
                    }
                ]
            })
            .to_string(),
        )
        .unwrap();

        let out = temp.path().join("jar-checksums.json");
        let count = write(&layout, &content, &out).unwrap();
        assert_eq!(count, 2);

        let doc = JarChecksums::read(&out).unwrap();
        assert_eq!(doc.jars.len(), 2);
        let app = &doc.jars["lib/app.jar"];
        assert_eq!(app.sha1, "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(app.sha256, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        let plugin = &doc.jars["plugins/p/lib/plugin.jar"];
        assert_eq!(plugin.sha1, "da39a3ee5e6b4b0d3255bfef95601890afd80709");
        assert_eq!(plugin.sha256, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    #[test]
    fn fails_when_jar_from_content_is_missing_from_resolved_layout() {
        let temp = TempDir::new();
        let layout = temp.path().join("resolved-layout.json");
        fs::write(&layout, r#"{"version": 1, "entries": []}"#).unwrap();
        let content = temp.path().join("content.json");
        fs::write(
            &content,
            r#"{"plugins": [{"descriptorModule": "core", "entries": [{"kind": "module", "name": "core", "path": "lib/missing.jar"}]}]}"#,
        )
        .unwrap();
        let out = temp.path().join("out.json");
        let error = write(&layout, &content, &out).unwrap_err();
        assert!(format!("{error:#}").contains("lib/missing.jar"));
    }

    #[test]
    fn fails_when_non_frontend_plugin_entry_has_no_path() {
        let temp = TempDir::new();
        let layout = temp.path().join("resolved-layout.json");
        fs::write(&layout, r#"{"version": 1, "entries": []}"#).unwrap();
        let content = temp.path().join("content.json");
        fs::write(
            &content,
            r#"{"plugins": [{"descriptorModule": "broken.plugin", "entries": [{"kind": "module", "name": "broken.plugin"}]}]}"#,
        )
        .unwrap();
        let out = temp.path().join("out.json");
        let error = write(&layout, &content, &out).unwrap_err();
        assert!(format!("{error:#}").contains("broken.plugin"));
        assert!(format!("{error:#}").contains("has no path"));
    }
}
