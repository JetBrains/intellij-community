// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Injects searchable options into the jars of a JPS distribution, in place.
//!
//! The spec is a JSON array of `{ "jar": "<path>", "entries": [{ "name": "...", "file": "..." }] }`. The Bazel installers
//! take their options from [`crate::installer_jars`], which selects the jars itself.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use rayon::prelude::*;
use serde::{Deserialize, Serialize};

use crate::jar_rewrite::{self, JarChanges};

#[derive(Debug, Serialize)]
pub(crate) struct SpecOutputReport {
    #[serde(rename = "injectedJars")]
    pub(crate) injected_jars: usize,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SpecInjection {
    jar: PathBuf,
    entries: Vec<SpecEntry>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SpecEntry {
    name: String,
    file: PathBuf,
}

pub(crate) fn run_spec(spec_file: &Path) -> Result<SpecOutputReport> {
    let text = fs::read_to_string(spec_file).with_context(|| format!("cannot read {}", spec_file.display()))?;
    let injections: Vec<SpecInjection> =
        serde_json::from_str(&text).with_context(|| format!("{} is not a searchable options spec", spec_file.display()))?;

    let mut seen_jars: HashSet<&Path> = HashSet::new();
    let mut active: Vec<&SpecInjection> = Vec::new();
    for injection in &injections {
        if injection.entries.is_empty() {
            continue;
        }
        if !seen_jars.insert(injection.jar.as_path()) {
            bail!("{} lists jar '{}' more than once", spec_file.display(), injection.jar.display());
        }
        active.push(injection);
    }

    active.par_iter().try_for_each(|injection| {
        let changes = JarChanges {
            descriptor: None,
            additions: injection
                .entries
                .iter()
                .map(|entry| (entry.name.clone(), entry.file.clone()))
                .collect(),
        };
        jar_rewrite::rewrite(&injection.jar, &injection.jar, &changes)
    })?;

    Ok(SpecOutputReport {
        injected_jars: active.len(),
    })
}

#[cfg(test)]
mod tests;
