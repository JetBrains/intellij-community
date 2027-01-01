// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The file that the `sources_archive` rule writes: the modules with open sources and their files.

use std::collections::HashMap;
use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, anyhow, bail};

#[derive(Default)]
pub(crate) struct Module {
    pub(crate) iml: String,
    pub(crate) sources: Vec<String>,
    /// The source jars of the libraries that the archive holds for the module.
    pub(crate) libraries: Vec<String>,
}

/// Reads the lines `module=<name>`, `iml=<path>`, `source=<path>` and `library=<path>`. A line belongs to the last module above it.
pub(crate) fn read(file: &Path) -> Result<HashMap<String, Module>> {
    let text = fs::read_to_string(file).with_context(|| format!("cannot read {}", file.display()))?;
    let mut modules: HashMap<String, Module> = HashMap::new();
    let mut current = None;
    for line in text.lines() {
        let (key, value) = line
            .split_once('=')
            .ok_or_else(|| anyhow!("the line '{line}' of {} has no '='", file.display()))?;
        if key == "module" {
            if modules.insert(value.to_owned(), Module::default()).is_some() {
                bail!("{} names the module {value} twice", file.display());
            }
            current = Some(value);
            continue;
        }
        let module = current
            .and_then(|name| modules.get_mut(name))
            .ok_or_else(|| anyhow!("the line '{line}' of {} is above the first module", file.display()))?;
        match key {
            "iml" => value.clone_into(&mut module.iml),
            "source" => module.sources.push(value.to_owned()),
            "library" => module.libraries.push(value.to_owned()),
            _ => bail!("the line '{line}' of {} has an unknown key", file.display()),
        }
    }
    Ok(modules)
}
