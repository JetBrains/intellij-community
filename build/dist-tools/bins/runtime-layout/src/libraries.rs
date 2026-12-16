// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The libraries of a runtime module repository, from the Bazel graph.
//!
//! A library is a library container of Bazel, and its runtime module ID comes from its label. A library that exactly
//! one module of the layout depends on folds into the descriptor of that module, when the layout places it with that
//! module, see `fold_owners`. Every other library is a library runtime module that its dependents depend on.

use std::collections::{BTreeMap, BTreeSet, HashMap};

use anyhow::{anyhow, bail};

use crate::facts::RuntimeFacts;
use crate::part::{Member, Part};

// The kinds of a layout entry, as `PluginDistributionEntry.Kind` spells them.
pub(crate) const MODULE_KIND: &str = "module";
pub(crate) const PROJECT_LIBRARY_KIND: &str = "projectLibrary";
pub(crate) const MODULE_LIBRARY_KIND: &str = "moduleLibrary";

/// Returns the runtime module ID of the library with the label `label`: the repository, the package and the target
/// name, joined by `.`. The main repository is `_main`. The ID holds no `/` and no `:`, because the descriptor of a
/// library is the file `<ID>_<namespace>.xml`.
pub(crate) fn library_id(label: &str) -> anyhow::Result<String> {
    let apparent = apparent_label(label)?;
    let (repository, target) = apparent.split_once("//").expect("an apparent label holds '//'");
    let (package, name) = target.split_once(':').expect("an apparent label names its target");
    let mut parts = vec![repository.strip_prefix('@').filter(|name| !name.is_empty()).unwrap_or("_main")];
    parts.extend(package.split('/').filter(|part| !part.is_empty()));
    parts.push(name);
    Ok(parts.join(".").replace('/', "."))
}

/// The library containers that the modules of a repository depend on, by their apparent label.
pub(crate) struct Libraries<'a> {
    /// The apparent label of every container.
    known: BTreeSet<String>,
    /// The containers of each jar file name, by apparent label.
    by_jar: HashMap<&'a str, Vec<String>>,
    /// The library labels of each module, in apparent form.
    module_libraries: HashMap<&'a str, BTreeSet<String>>,
}

impl<'a> Libraries<'a> {
    pub(crate) fn new(facts: &'a RuntimeFacts) -> anyhow::Result<Self> {
        let mut known = BTreeSet::new();
        let mut by_jar: HashMap<&str, Vec<String>> = HashMap::new();
        for (label, jars) in &facts.libraries {
            let label = apparent_label(label)?;
            for jar in jars {
                by_jar.entry(jar.as_str()).or_default().push(label.clone());
            }
            known.insert(label);
        }
        let mut module_libraries = HashMap::with_capacity(facts.modules.len());
        for (module, module_facts) in &facts.modules {
            let mut labels = BTreeSet::new();
            for dependency in &module_facts.dependencies {
                if let Some(library) = &dependency.library {
                    labels.insert(apparent_label(library)?);
                }
            }
            module_libraries.insert(module.as_str(), labels);
        }
        Ok(Self {
            known,
            by_jar,
            module_libraries,
        })
    }

    /// Returns the apparent label of the container that `member` merges.
    ///
    /// A member names the container itself, or one jar of it by the label of that jar. A jar label resolves by the jar
    /// file name to the container that a module of `part_modules` depends on. A label that no module of the part reaches
    /// this way is a library of its own, even when a container of another part holds the same jar.
    pub(crate) fn resolve(&self, member: &Member, part_modules: &[&str]) -> anyhow::Result<String> {
        let label = apparent_label(&member.library)?;
        if self.known.contains(&label) {
            return Ok(label);
        }
        let mut candidates = BTreeSet::new();
        for jar in &member.jars {
            let name = jar.rsplit('/').next().unwrap_or(jar);
            candidates.extend(self.by_jar.get(name).into_iter().flatten().cloned());
        }
        if candidates.is_empty() {
            return Ok(label);
        }
        let used: Vec<&String> = candidates
            .iter()
            .filter(|candidate| part_modules.iter().any(|module| self.depends_on(module, candidate)))
            .collect();
        match used.as_slice() {
            [only] => Ok((*only).clone()),
            [] => Ok(label),
            _ => Err(anyhow!(
                "the jar {} belongs to {} libraries, and {} of them are dependencies of the modules of its part",
                member.library,
                candidates.len(),
                used.len()
            )),
        }
    }

    fn depends_on(&self, module: &str, label: &str) -> bool {
        self.module_libraries.get(module).is_some_and(|labels| labels.contains(label))
    }

    /// Returns the modules of `modules` that depend on each library, by apparent label.
    pub(crate) fn dependents(&self, modules: &BTreeSet<&str>) -> BTreeMap<String, BTreeSet<String>> {
        let mut result: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
        for module in modules {
            for label in self.module_libraries.get(module).into_iter().flatten() {
                result.entry(label.clone()).or_default().insert((*module).to_owned());
            }
        }
        result
    }
}

/// One library member of a part jar, with its container.
pub(crate) struct PlacedLibrary<'a> {
    pub part: &'a Part,
    pub destination: &'a str,
    pub label: &'a str,
}

/// Returns the owner of each library that folds into a module descriptor, by apparent label.
///
/// A library folds into its only dependent M when the layout places it with M: some jar of the library holds M, or holds
/// no module and lies in `lib/` itself or beside a jar of M. A library jar of another subdirectory, such as `lib/jps/`,
/// is not on the class loader of M, so the library stays a library runtime module.
pub(crate) fn fold_owners(placed: &[PlacedLibrary<'_>], dependents: &BTreeMap<String, BTreeSet<String>>) -> BTreeMap<String, String> {
    let mut owners = BTreeMap::new();
    for library in placed {
        let Some(owner) = dependents
            .get(library.label)
            .filter(|modules| modules.len() == 1)
            .and_then(|modules| modules.first())
        else {
            continue;
        };
        let jar_modules = |destination: &str| -> Vec<&str> {
            library
                .part
                .jars
                .iter()
                .filter(|jar| jar.destination == destination)
                .flat_map(|jar| {
                    jar.members
                        .iter()
                        .filter(|member| !member.module.is_empty())
                        .map(|member| member.module.as_str())
                })
                .collect()
        };
        let modules = jar_modules(library.destination);
        let directory = directory_in_lib(library.destination);
        let placed_with_owner = modules.contains(&owner.as_str())
            || (modules.is_empty()
                && (directory.is_empty()
                    || library.part.jars.iter().any(|jar| {
                        directory_in_lib(&jar.destination) == directory && jar.members.iter().any(|member| member.module == *owner)
                    })));
        if placed_with_owner {
            owners.insert(library.label.to_owned(), owner.clone());
        }
    }
    owners
}

/// The directory of a jar relative to the `lib/` directory of its plugin: empty for `lib/a.jar`, `modules` for
/// `lib/modules/a.jar`.
fn directory_in_lib(destination: &str) -> &str {
    let relative = destination.strip_prefix("lib/").unwrap_or(destination);
    relative.rsplit_once('/').map_or("", |(directory, _)| directory)
}

/// Spells a label the way the plan files do: `@lib//:x`. `str(Label)` in Starlark gives the canonical form,
/// `@@lib+//:x` for the `lib` module and `@@//:x` for the root module.
///
/// Every producer names the target, and every canonical repository is a Bazel module. The function refuses any other
/// label.
pub(crate) fn apparent_label(label: &str) -> anyhow::Result<String> {
    let apparent = match label.strip_prefix("@@").map(|canonical| canonical.split_once("//")) {
        None => label.to_owned(),
        Some(Some(("", target))) => format!("//{target}"),
        Some(Some((repository, target))) => match repository.strip_suffix('+').filter(|name| !name.contains('+')) {
            Some(name) => format!("@{name}//{target}"),
            None => bail!("the label {label} is not in the repository of a Bazel module"),
        },
        Some(None) => bail!("the label {label} has no package"),
    };
    let named = apparent.split_once("//").is_some_and(|(_, target)| target.contains(':'));
    if !named {
        bail!("the label {label} does not name its target after a ':'");
    }
    Ok(apparent)
}
