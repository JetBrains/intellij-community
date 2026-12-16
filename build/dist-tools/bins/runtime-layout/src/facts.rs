// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The module facts of one distribution. The input is the facts file of each part, which its producer writes from the
//! Bazel graph. The output is the `RuntimeModuleFactsTable` of the modules and the library runtime modules that the
//! layout names.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

use anyhow::{Context, bail};
use serde::{Deserialize, Serialize};

use crate::assemble::Layout;
use crate::libraries::{MODULE_KIND, MODULE_LIBRARY_KIND, PROJECT_LIBRARY_KIND, apparent_label, library_id};

/// The facts file of one part: the facts of its member modules, and the jars of each library that they name. A library
/// dependency names the label of the library, as `str(Label)` spells it.
#[derive(Debug, Default, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub(crate) struct RuntimeFacts {
    pub modules: BTreeMap<String, ModuleFacts>,
    pub libraries: BTreeMap<String, Vec<String>>,
}

/// The `RuntimeModuleFactsTable` that `RuntimeModuleFactsMain` writes and `RuntimeModuleRepositoryMain` reads. The
/// field names and the omitted default fields follow its Kotlin serialization.
#[derive(Debug, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct FactsTable {
    pub modules: BTreeMap<String, ModuleFacts>,
    pub project_libraries: Vec<String>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct ModuleFacts {
    #[serde(default, skip_serializing_if = "is_false")]
    pub test_only: bool,
    /// The dependencies in the order of the module. The order is in the bytes of the repository, so the selection
    /// keeps it.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub dependencies: Vec<Dependency>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Dependency {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub module: Option<String>,
    #[serde(default, skip_serializing_if = "is_false")]
    pub content_module: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub library: Option<String>,
}

#[expect(clippy::trivially_copy_pass_by_ref, reason = "serde passes the field by reference")]
const fn is_false(value: &bool) -> bool {
    !*value
}

/// Reads the facts files of all parts and joins them. A module in two files must have the same facts in both.
pub(crate) fn read_facts(files: &[String]) -> anyhow::Result<RuntimeFacts> {
    let mut result = RuntimeFacts::default();
    for file in files {
        let facts: RuntimeFacts = planfile::json::read(Path::new(file))?;
        for (module, module_facts) in facts.modules {
            if let Some(known) = result.modules.get(&module)
                && *known != module_facts
            {
                bail!("{file} gives other runtime module facts for the module '{module}' than another facts file");
            }
            result.modules.insert(module, module_facts);
        }
        result.libraries.extend(facts.libraries);
    }
    Ok(result)
}

/// Returns the facts of the modules that `layout` names, the module of each module entry, the owner of each folded
/// library and the descriptor module of each plugin, and the library runtime modules of the layout.
///
/// A library dependency names the ID of the library. A module names only the library runtime modules of the layout:
/// not a library that folds into it, see `fold_owners`, and not a library that the distribution does not hold. The
/// run time fails to resolve a module whose dependency is not in the repository.
pub(crate) fn select_facts(facts: &RuntimeFacts, layout: &Layout, folded: &BTreeMap<String, String>) -> anyhow::Result<FactsTable> {
    let mut module_names = BTreeSet::new();
    let mut library_names = BTreeSet::new();
    for plugin in &layout.plugins {
        module_names.insert(plugin.descriptor_module.as_str());
        for entry in &plugin.entries {
            match entry.kind.as_str() {
                MODULE_KIND | MODULE_LIBRARY_KIND => {
                    module_names.insert(entry.name.as_str());
                }
                PROJECT_LIBRARY_KIND => {
                    library_names.insert(entry.name.as_str());
                }
                kind => bail!("the layout entry '{}' has the unknown kind '{kind}'", entry.name),
            }
        }
    }
    let mut modules = BTreeMap::new();
    for name in module_names {
        let Some(module_facts) = facts.modules.get(name) else {
            bail!("no facts file gives the runtime module facts of the module '{name}'");
        };
        let mut dependencies = Vec::with_capacity(module_facts.dependencies.len());
        for dependency in &module_facts.dependencies {
            let Some(label) = &dependency.library else {
                dependencies.push(dependency.clone());
                continue;
            };
            if folded.contains_key(&apparent_label(label)?) {
                continue;
            }
            let id = library_id(label).with_context(|| name.to_owned())?;
            if library_names.contains(id.as_str()) {
                dependencies.push(Dependency {
                    library: Some(id),
                    ..Dependency::default()
                });
            }
        }
        modules.insert(
            name.to_owned(),
            ModuleFacts {
                test_only: module_facts.test_only,
                dependencies,
            },
        );
    }
    Ok(FactsTable {
        modules,
        project_libraries: library_names.into_iter().map(str::to_owned).collect(),
    })
}

#[cfg(test)]
mod tests;
