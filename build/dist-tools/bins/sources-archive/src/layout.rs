// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The modules of the runtime module repository layouts of the installers.

use std::collections::HashSet;
use std::fs;

use anyhow::{Context as _, Result};
use serde::Deserialize;

#[derive(Deserialize)]
struct Layout {
    plugins: Vec<Plugin>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Plugin {
    #[serde(default)]
    additional_frontend_only_plugin: bool,
    entries: Vec<Entry>,
}

#[derive(Deserialize)]
struct Entry {
    kind: String,
    name: String,
}

/// The names of the modules of `files` in layout order, each once. A plugin of the frontend alone is not in an installer.
pub(crate) fn module_names(files: &[String]) -> Result<Vec<String>> {
    let mut names = Vec::new();
    let mut seen = HashSet::new();
    for file in files {
        let text = fs::read_to_string(file).with_context(|| format!("cannot read {file}"))?;
        let layout: Layout = serde_json::from_str(&text).with_context(|| format!("cannot read the layout {file}"))?;
        let entries = layout
            .plugins
            .into_iter()
            .filter(|plugin| !plugin.additional_frontend_only_plugin)
            .flat_map(|plugin| plugin.entries);
        for entry in entries.filter(|entry| entry.kind == "module") {
            if seen.insert(entry.name.clone()) {
                names.push(entry.name);
            }
        }
    }
    Ok(names)
}
