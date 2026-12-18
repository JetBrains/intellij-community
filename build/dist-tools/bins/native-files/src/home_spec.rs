// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Resolves regular files of a Bazel local launch (`local-layout.json` + runfile maps) without composing a full export.

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use serde::Deserialize;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct HomeSpec {
    layout: PathBuf,
    #[serde(default)]
    runfiles: BTreeMap<String, PathBuf>,
    #[serde(default)]
    directory_runfiles: BTreeMap<String, PathBuf>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocalLayout {
    version: u32,
    files: Vec<LocalLayoutFile>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocalLayoutFile {
    path: String,
    runfile: Option<String>,
    symlink_target: Option<String>,
    #[serde(default)]
    kind: Option<String>,
}

/// Reads `spec_file` and resolves every regular file entry of its `local-layout.json` to `(home-relative path, source)`.
pub(crate) fn read_files(spec_file: &Path) -> Result<Vec<(String, PathBuf)>> {
    let text = fs::read(spec_file).with_context(|| format!("cannot read {}", spec_file.display()))?;
    let spec: HomeSpec = serde_json::from_slice(&text).with_context(|| format!("{} is not a home spec", spec_file.display()))?;
    let layout_text = fs::read_to_string(&spec.layout).with_context(|| format!("cannot read {}", spec.layout.display()))?;
    let layout: LocalLayout =
        serde_json::from_str(&layout_text).with_context(|| format!("{} is not a local layout", spec.layout.display()))?;
    if layout.version != 1 {
        bail!("{} has the version {}, not 1", spec.layout.display(), layout.version);
    }

    let mut files = Vec::new();
    for file in layout.files {
        if file.symlink_target.is_some() || file.kind.as_deref() == Some("directory") {
            continue;
        }
        let Some(runfile) = file.runfile.as_deref() else {
            continue;
        };
        let source = resolve_runfile(runfile, &spec)
            .with_context(|| format!("{} names the runfile {runfile} of {}", spec.layout.display(), file.path))?;
        files.push((file.path, source));
    }
    Ok(files)
}

fn resolve_runfile(runfile: &str, spec: &HomeSpec) -> Result<PathBuf> {
    if let Some(file) = spec.runfiles.get(runfile) {
        return Ok(file.clone());
    }
    let mut parent = runfile;
    while let Some((directory, _)) = parent.rsplit_once('/') {
        if let Some(path) = spec.directory_runfiles.get(directory) {
            return Ok(path.join(&runfile[directory.len() + 1..]));
        }
        parent = directory;
    }
    bail!("no declared file or directory gives it")
}
