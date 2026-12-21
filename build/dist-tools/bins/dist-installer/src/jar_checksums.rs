// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Computes SHA-256 and SHA-1 checksums for every jar listed in `runtime-module-repository-layout.json` directly from
//! `resolved-layout.json`, so SBOM generation needs no copied `.dist` tree.

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::{BufReader, Read as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use sha2::{Digest as _, Sha256};

use crate::resolved_layout::{self, ResolvedLayoutEntry};

const JAR_CHECKSUMS_VERSION: u32 = 1;
const BUFFER_SIZE: usize = 256 * 1024;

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

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct JarChecksum {
    pub(crate) sha256: String,
    pub(crate) sha1: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct JarChecksumsDocument {
    pub(crate) version: u32,
    pub(crate) jars: BTreeMap<String, JarChecksum>,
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

    let computed: Vec<(String, JarChecksum)> = jobs
        .into_par_iter()
        .map(|(jar_path, source)| {
            let checksum = compute_file_checksums(&source).with_context(|| format!("cannot hash {jar_path} ({})", source.display()))?;
            Ok((jar_path, checksum))
        })
        .collect::<Result<Vec<_>>>()?;

    let mut jars = BTreeMap::new();
    for (jar_path, checksum) in computed {
        jars.insert(jar_path, checksum);
    }
    let count = jars.len();
    let doc = JarChecksumsDocument {
        version: JAR_CHECKSUMS_VERSION,
        jars,
    };
    let encoded = serde_json::to_string_pretty(&doc).context("cannot serialize jar checksums")?;
    if let Some(parent) = out.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    fs::write(out, format!("{encoded}\n")).with_context(|| format!("cannot write {}", out.display()))?;
    Ok(count)
}

fn compute_file_checksums(path: &Path) -> Result<JarChecksum> {
    let file = File::open(path).with_context(|| format!("cannot open {}", path.display()))?;
    let mut reader = BufReader::with_capacity(BUFFER_SIZE, file);
    let mut buffer = vec![0_u8; BUFFER_SIZE];
    let mut sha256 = Sha256::new();
    let mut sha1 = Sha1::new();
    loop {
        let read = reader
            .read(&mut buffer)
            .with_context(|| format!("cannot read {}", path.display()))?;
        if read == 0 {
            break;
        }
        let chunk = &buffer[..read];
        sha256.update(chunk);
        sha1.update(chunk);
    }
    let sha256_bytes = sha256.finalize();
    let sha1_bytes = sha1.finalize();
    Ok(JarChecksum {
        sha256: hex_lower(&sha256_bytes),
        sha1: hex_lower(&sha1_bytes),
    })
}

fn hex_lower(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

/// Minimal RFC 3174 SHA-1 hasher for SPDX file checksums without adding an external crate dependency.
struct Sha1 {
    state: [u32; 5],
    block: [u8; 64],
    block_len: usize,
    total_bytes: u64,
}

impl Sha1 {
    const fn new() -> Self {
        Self {
            state: [0x6745_2301, 0xEFCD_AB89, 0x98BA_DCFE, 0x1032_5476, 0xC3D2_E1F0],
            block: [0; 64],
            block_len: 0,
            total_bytes: 0,
        }
    }

    fn update(&mut self, mut data: &[u8]) {
        self.total_bytes += data.len() as u64;
        if self.block_len > 0 {
            let need = 64 - self.block_len;
            if data.len() < need {
                self.block[self.block_len..self.block_len + data.len()].copy_from_slice(data);
                self.block_len += data.len();
                return;
            }
            self.block[self.block_len..64].copy_from_slice(&data[..need]);
            let block = self.block;
            self.compress(&block);
            self.block_len = 0;
            data = &data[need..];
        }
        while data.len() >= 64 {
            let mut block = [0_u8; 64];
            block.copy_from_slice(&data[..64]);
            self.compress(&block);
            data = &data[64..];
        }
        if !data.is_empty() {
            self.block[..data.len()].copy_from_slice(data);
            self.block_len = data.len();
        }
    }

    fn finalize(mut self) -> [u8; 20] {
        let total_bits = self.total_bytes.wrapping_mul(8);
        self.block[self.block_len] = 0x80;
        self.block_len += 1;
        if self.block_len > 56 {
            self.block[self.block_len..64].fill(0);
            let block = self.block;
            self.compress(&block);
            self.block.fill(0);
            self.block_len = 0;
        } else {
            self.block[self.block_len..56].fill(0);
        }
        self.block[56..64].copy_from_slice(&total_bits.to_be_bytes());
        let block = self.block;
        self.compress(&block);

        let mut digest = [0_u8; 20];
        for (index, word) in self.state.iter().enumerate() {
            digest[index * 4..index * 4 + 4].copy_from_slice(&word.to_be_bytes());
        }
        digest
    }

    fn compress(&mut self, block: &[u8; 64]) {
        let mut schedule = [0_u32; 80];
        for (idx, slot) in schedule.iter_mut().take(16).enumerate() {
            *slot = u32::from_be_bytes([block[idx * 4], block[idx * 4 + 1], block[idx * 4 + 2], block[idx * 4 + 3]]);
        }
        for idx in 16..80 {
            schedule[idx] = (schedule[idx - 3] ^ schedule[idx - 8] ^ schedule[idx - 14] ^ schedule[idx - 16]).rotate_left(1);
        }
        let [mut h0, mut h1, mut h2, mut h3, mut h4] = self.state;
        for (round, &word) in schedule.iter().enumerate() {
            let (mix, round_const) = match round {
                0..=19 => ((h1 & h2) | ((!h1) & h3), 0x5A82_7999_u32),
                20..=39 => (h1 ^ h2 ^ h3, 0x6ED9_EBA1_u32),
                40..=59 => ((h1 & h2) | (h1 & h3) | (h2 & h3), 0x8F1B_BCDC_u32),
                _ => (h1 ^ h2 ^ h3, 0xCA62_C1D6_u32),
            };
            let temp = h0
                .rotate_left(5)
                .wrapping_add(mix)
                .wrapping_add(h4)
                .wrapping_add(round_const)
                .wrapping_add(word);
            h4 = h3;
            h3 = h2;
            h2 = h1.rotate_left(30);
            h1 = h0;
            h0 = temp;
        }
        self.state[0] = self.state[0].wrapping_add(h0);
        self.state[1] = self.state[1].wrapping_add(h1);
        self.state[2] = self.state[2].wrapping_add(h2);
        self.state[3] = self.state[3].wrapping_add(h3);
        self.state[4] = self.state[4].wrapping_add(h4);
    }
}

#[cfg(test)]
mod tests {
    use std::fs;

    use testkit::TempDir;

    use super::{JarChecksumsDocument, Sha1, hex_lower, write};

    fn sha1_hex(input: &[u8]) -> String {
        let mut hasher = Sha1::new();
        hasher.update(input);
        hex_lower(&hasher.finalize())
    }

    #[test]
    fn sha1_matches_rfc_3174_vectors() {
        assert_eq!(sha1_hex(b""), "da39a3ee5e6b4b0d3255bfef95601890afd80709");
        assert_eq!(sha1_hex(b"abc"), "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(
            sha1_hex(b"abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
            "84983e441c3bd26ebaae4aa1f95129e5e54670f1"
        );
        let million_a = vec![b'a'; 1_000_000];
        assert_eq!(sha1_hex(&million_a), "34aa973cd4c4daa4f61eeb2bdbad27316534016f");
    }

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

        let doc: JarChecksumsDocument = serde_json::from_str(&fs::read_to_string(&out).unwrap()).unwrap();
        assert_eq!(doc.version, 1);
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
