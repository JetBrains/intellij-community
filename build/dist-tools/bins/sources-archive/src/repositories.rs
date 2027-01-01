// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The directories of the Bazel repositories.

use std::collections::HashMap;
use std::path::Path;

use anyhow::{Context as _, Result};

/// The directory behind each `external/<repository>`. Two repositories can hold one file: `rules_jvm` lies in `community`,
/// so the `.iml` file of a module and its sources can have paths in different repositories.
#[derive(Default)]
pub(crate) struct Repositories {
    directories: HashMap<String, String>,
}

impl Repositories {
    /// `path` with the directory of its repository in place of the link to it. A file of the main repository keeps its path.
    pub(crate) fn resolve(&mut self, path: &str) -> Result<String> {
        let Some((name, relative)) = path.strip_prefix("external/").and_then(|path| path.split_once('/')) else {
            return Ok(path.to_owned());
        };
        if !self.directories.contains_key(name) {
            let link = format!("external/{name}");
            let directory = fscopy::resolve_links(Path::new(&link)).with_context(|| format!("cannot resolve {link}"))?;
            self.directories
                .insert(name.to_owned(), directory.to_string_lossy().replace('\\', "/"));
        }
        Ok(format!("{}/{relative}", self.directories[name]))
    }
}
