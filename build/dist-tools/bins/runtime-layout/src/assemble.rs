// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use anyhow::{Context, bail};
use serde::Serialize;

use crate::descriptor::ContentModule;
use crate::facts::RuntimeFacts;
use crate::libraries::{Libraries, MODULE_KIND, MODULE_LIBRARY_KIND, PROJECT_LIBRARY_KIND, PlacedLibrary, fold_owners, library_id};
use crate::part::{LAYOUT_ORDER, PLUGIN_ORDER, Part, PartJar};

/// The `RuntimeModuleRepositoryLayout` that `RuntimeModuleRepositoryMain` reads. The field order and the omitted absent
/// fields follow its Kotlin serialization.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Layout {
    pub plugins: Vec<PluginLayout>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PluginLayout {
    pub descriptor_module: String,
    pub additional_frontend_only_plugin: bool,
    pub entries: Vec<Entry>,
}

/// One `PluginDistributionEntry`.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Entry {
    pub kind: String,
    pub name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub relative_output_file: Option<String>,
    /// The file name of the library file of a library entry, such as `kmermaid-merman-0.7.2.jar`. The bill of materials
    /// of an installer reads it to name the library of the jar, as a `LibraryFileEntry` of the build scripts does.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub library_file: Option<String>,
    /// The apparent label of the library container of a library entry, such as `@lib//:kotlin-stdlib`. The bill of
    /// materials of an installer maps it to the library of the project model.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub label: Option<String>,
}

/// One part and how the layout takes it.
#[derive(Debug, Default)]
pub(crate) struct AssembledPart {
    pub part: Part,
    /// Marks a plugin that only the frontend process started from the IDE loads. Its files are not in the
    /// distribution, so its entries state no path.
    pub frontend_only: bool,
    /// The `<content>` order of the plugin descriptor, for a plugin part.
    pub content: Vec<ContentModule>,
}

/// One jar in the order in which `JarPackager` creates it, with its modules in the order in which it reports them.
struct Asset<'a> {
    destination: &'a str,
    modules: Vec<&'a str>,
    libraries: &'a [ResolvedLibrary],
}

struct ResolvedLibrary {
    /// The apparent label of the library container.
    label: String,
    /// The entry kind and name: a folded library is a module library of its owner, every other library a project
    /// library named by its ID.
    kind: &'static str,
    name: String,
    /// The file names of the files of the library. `JarPackager` reports one entry for each file.
    files: Vec<String>,
}

/// The layout, and the owner of each library that folds into a module descriptor, by apparent label.
pub(crate) struct Assembly {
    pub layout: Layout,
    pub folded: BTreeMap<String, String>,
}

pub(crate) fn assemble(parts: &[AssembledPart], facts: &RuntimeFacts) -> anyhow::Result<Assembly> {
    let mut seen = HashSet::new();
    for assembled in parts {
        if !seen.insert(assembled.part.descriptor_module.as_str()) {
            bail!("two parts have the descriptor module '{}'", assembled.part.descriptor_module);
        }
    }
    let libraries = Libraries::new(facts)?;
    let mut labels = Vec::with_capacity(parts.len());
    for assembled in parts {
        let part = &assembled.part;
        labels.push(resolve_labels(part, &libraries).with_context(|| part.descriptor_module.clone())?);
    }

    // The modules of the layout decide the dependents of a library. A facts file can name more modules, such as the
    // candidates of a plan that places its modules when it runs.
    let mut modules = BTreeSet::new();
    let mut placed = Vec::new();
    for (assembled, part_labels) in parts.iter().zip(&labels) {
        let part = &assembled.part;
        modules.insert(part.descriptor_module.as_str());
        for (jar, jar_labels) in part.jars.iter().zip(part_labels) {
            modules.extend(
                jar.members
                    .iter()
                    .filter(|member| !member.module.is_empty())
                    .map(|member| member.module.as_str()),
            );
            placed.extend(jar_labels.iter().map(|label| PlacedLibrary {
                part,
                destination: &jar.destination,
                label,
            }));
        }
    }
    let folded = fold_owners(&placed, &libraries.dependents(&modules));

    let mut result = Layout { plugins: Vec::new() };
    let mut ids: HashMap<String, String> = HashMap::new();
    for (assembled, part_labels) in parts.iter().zip(&labels) {
        let part = &assembled.part;
        let resolved = resolve_libraries(part, part_labels, &folded, &mut ids).with_context(|| part.descriptor_module.clone())?;
        let assets = order_assets(part, &assembled.content, &resolved);
        let mut plugin = PluginLayout {
            descriptor_module: part.descriptor_module.clone(),
            additional_frontend_only_plugin: assembled.frontend_only,
            entries: Vec::new(),
        };
        for asset in assets {
            let path = (!assembled.frontend_only).then(|| {
                if part.directory.is_empty() {
                    asset.destination.to_owned()
                } else {
                    format!("{}/{}", part.directory, asset.destination)
                }
            });
            let relative_output_file = asset.destination.strip_prefix("lib/").unwrap_or(asset.destination).to_owned();
            let entry = |kind: &str, name: &str, library_file: Option<&String>, label: Option<&String>| Entry {
                kind: kind.to_owned(),
                name: name.to_owned(),
                path: path.clone(),
                relative_output_file: Some(relative_output_file.clone()),
                library_file: library_file.cloned(),
                label: label.cloned(),
            };
            for module in &asset.modules {
                plugin.entries.push(entry(MODULE_KIND, module, None, None));
            }
            for library in asset.libraries {
                if library.files.is_empty() {
                    plugin.entries.push(entry(library.kind, &library.name, None, Some(&library.label)));
                }
                for file in &library.files {
                    plugin
                        .entries
                        .push(entry(library.kind, &library.name, Some(file), Some(&library.label)));
                }
            }
        }
        result.plugins.push(plugin);
    }
    Ok(Assembly { layout: result, folded })
}

/// Returns the apparent label of the container of each library member of each jar of `part`, in jar order and in merge
/// order.
fn resolve_labels(part: &Part, libraries: &Libraries<'_>) -> anyhow::Result<Vec<Vec<String>>> {
    let part_modules: Vec<&str> = part
        .jars
        .iter()
        .flat_map(|jar| jar.members.iter())
        .filter(|member| !member.module.is_empty())
        .map(|member| member.module.as_str())
        .collect();
    part.jars
        .iter()
        .map(|jar| {
            jar.members
                .iter()
                .filter(|member| !member.library.is_empty())
                .map(|member| libraries.resolve(member, &part_modules).with_context(|| jar.destination.clone()))
                .collect()
        })
        .collect()
}

/// Gives each library member of each jar of `part` its entry kind and name. Two labels with one ID fail, because the
/// repository would hold one module for two libraries.
fn resolve_libraries(
    part: &Part,
    labels: &[Vec<String>],
    folded: &BTreeMap<String, String>,
    ids: &mut HashMap<String, String>,
) -> anyhow::Result<Vec<Vec<ResolvedLibrary>>> {
    let mut result = Vec::with_capacity(part.jars.len());
    for (jar, jar_labels) in part.jars.iter().zip(labels) {
        let members = jar.members.iter().filter(|member| !member.library.is_empty());
        let mut libraries = Vec::with_capacity(jar_labels.len());
        for (member, label) in members.zip(jar_labels) {
            let (kind, name) = if let Some(owner) = folded.get(label) {
                (MODULE_LIBRARY_KIND, owner.clone())
            } else {
                let id = library_id(label)?;
                if let Some(other) = ids.insert(id.clone(), label.clone()).filter(|other| other != label) {
                    bail!("the libraries {other} and {label} have the same ID '{id}'");
                }
                (PROJECT_LIBRARY_KIND, id)
            };
            libraries.push(ResolvedLibrary {
                label: label.clone(),
                kind,
                name,
                files: member
                    .jars
                    .iter()
                    .map(|jar| jar.rsplit('/').next().unwrap_or(jar).to_owned())
                    .collect(),
            });
        }
        result.push(libraries);
    }
    Ok(result)
}

/// Returns the jars of `part` in the order in which `JarPackager` creates their assets.
///
/// A layout part keeps its part order and the merge order inside each jar. A plugin part states its jars in asset order,
/// the order of its plan file, except for the reused content module jars. The content pass of
/// `computeModuleSourcesByContent` creates each reused jar, so it goes among the other jars of that pass by
/// `<content>` order. Inside a plugin jar, the content modules come first in `<content>` order. The other modules and
/// the libraries follow in merge order, as `computeDistributionFileEntries` reports them.
fn order_assets<'a>(part: &'a Part, content: &[ContentModule], resolved: &'a [Vec<ResolvedLibrary>]) -> Vec<Asset<'a>> {
    let mut content_index: HashMap<&str, usize> = HashMap::with_capacity(content.len());
    for (position, module) in content.iter().enumerate() {
        content_index.insert(module.name.as_str(), position);
    }
    let order = if part.order == LAYOUT_ORDER {
        (0..part.jars.len()).collect()
    } else {
        plugin_asset_order(part, content, &content_index, resolved)
    };

    order
        .into_iter()
        .map(|index| {
            let jar = &part.jars[index];
            let mut modules = Vec::new();
            let mut other = Vec::new();
            for member in jar.members.iter().filter(|member| !member.module.is_empty()) {
                if part.order == PLUGIN_ORDER && content_index.contains_key(member.module.as_str()) {
                    modules.push(member.module.as_str());
                } else {
                    other.push(member.module.as_str());
                }
            }
            modules.sort_by_key(|module| content_index[module]);
            modules.extend(other);
            Asset {
                destination: &jar.destination,
                modules,
                libraries: &resolved[index],
            }
        })
        .collect()
}

/// Merges the reused jars of a plugin part into the order of its other jars.
///
/// The content pass creates its jars first, each at the first content module it places, so their `<content>` indices
/// grow. The first jar that breaks this is the first jar of the layout pass, and every later jar belongs to that pass
/// too. A jar with a library runtime module and no module starts the layout pass, as `computeProjectLibrariesSources`
/// creates it after every module. A jar with folded libraries only does not end the content pass, because the module
/// that owns them can be a content module. It stays behind the jar before it: the generator reads a module library entry by its
/// owner and not by its place.
///
/// A reused jar that the content pass places goes among the jars of that pass by `<content>` order. A reused jar that it
/// does not place has a custom path, such as `lib/idea_rt.jar`. The layout pass creates it, so it keeps its part
/// position like any other jar of that pass.
fn plugin_asset_order(
    part: &Part,
    content: &[ContentModule],
    content_index: &HashMap<&str, usize>,
    resolved: &[Vec<ResolvedLibrary>],
) -> Vec<usize> {
    let mut main_jar = "";
    for jar in &part.jars {
        if !jar.reused && jar.members.iter().any(|member| member.module == part.descriptor_module) {
            main_jar = jar.destination.strip_prefix("lib/").unwrap_or(&jar.destination);
        }
    }
    // The `<content>` index of the first content module that the content pass places in a jar.
    let first_placed = |jar: &PartJar| -> Option<usize> {
        let relative_output_file = jar.destination.strip_prefix("lib/").unwrap_or(&jar.destination);
        jar.members
            .iter()
            .filter(|member| !member.module.is_empty())
            .filter_map(|member| content_index.get(member.module.as_str()).copied())
            .filter(|&position| placed_by_content(&content[position], relative_output_file, main_jar))
            .min()
    };

    struct Group {
        key: usize,
        jars: Vec<usize>,
    }
    let mut content_pass: Vec<Group> = Vec::new();
    let mut layout_pass = Vec::new();
    let mut reused = Vec::new();
    let mut last: Option<usize> = None;
    let mut in_layout_pass = false;
    for (index, jar) in part.jars.iter().enumerate() {
        if jar.reused
            && let Some(key) = first_placed(jar)
        {
            reused.push(Group { key, jars: vec![index] });
            continue;
        }
        let has_module = jar.members.iter().any(|member| !member.module.is_empty());
        let module_libraries_only = !has_module && resolved[index].iter().all(|library| library.kind == MODULE_LIBRARY_KIND);
        if !in_layout_pass
            && module_libraries_only
            && let Some(previous) = content_pass.last_mut()
        {
            previous.jars.push(index);
            continue;
        }
        if !in_layout_pass {
            if let Some(key) = first_placed(jar).filter(|&key| last.is_none_or(|last| key > last)) {
                last = Some(key);
                content_pass.push(Group { key, jars: vec![index] });
                continue;
            }
            in_layout_pass = true;
        }
        layout_pass.push(index);
    }
    content_pass.extend(reused);
    content_pass.sort_by_key(|group| group.key);
    content_pass.into_iter().flat_map(|group| group.jars).chain(layout_pass).collect()
}

/// Tells whether `contentModuleJarPath` gives a content module the jar that the part places it in. A module elsewhere
/// has a custom path, and the content pass leaves it to the layout. `relative_output_file` and `main_jar` are relative
/// to the `lib` directory of the plugin.
fn placed_by_content(module: &ContentModule, relative_output_file: &str, main_jar: &str) -> bool {
    if module.loading == "embedded" {
        return relative_output_file == format!("{}.jar", module.name);
    }
    relative_output_file == format!("modules/{}.jar", module.name)
        || relative_output_file == main_jar
        || (!main_jar.is_empty() && relative_output_file == format!("{}-frontend.jar", main_jar.strip_suffix(".jar").unwrap_or(main_jar)))
}
