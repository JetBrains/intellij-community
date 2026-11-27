// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `--bound-modules` mode: the descriptor of an `ij_plugin` target, and its layout file.
//!
//! The request binds each module of the plugin to its resource jar. The descriptor module jar holds
//! `META-INF/plugin.xml`, and the jar of a content module holds `<module>.xml`. So the writer reads `<content>` and the
//! `loading` of each module when it runs, and the analysis needs neither. The `xi:include` elements resolve through the
//! same jars.
//!
//! The binding is strict in both directions. Each `<module>` of `<content>` must be bound, and each bound content
//! module must be a `<module>` of `<content>`. One exception keeps the standalone community repository buildable:
//! with `--skip-unbound-optional-modules`, an unbound `optional` or `on-demand` module leaves the descriptor and goes
//! to `skippedModules` of the layout. An unbound `required` or `embedded` module always fails.
//!
//! The version stamps are those of the plugin mode, so the descriptor has the bytes that `dist_plugin` gives. The
//! version comes from `--build-number-file`, and `--compatible-build-range` gives `since-build` and `until-build`. The
//! bridge states `EXACT` for `until_build = "$since_build"`, and `NEWER_WITH_SAME_BASELINE` otherwise.
//!
//! The patch is the one of the plugin mode, without its product facts: no marker row, no version suffix, no retained
//! `product-descriptor`, and every content module embedded. The writer seeds the descriptor cache with every `.xml`
//! entry of the bound jars. A load path that two bound jars answer fails when a lookup asks for it.
//!
//! [`plan_layout`] decides the layout of the content modules. `pluginlayout` states the conventions.

use std::collections::{BTreeMap, BTreeSet};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml::{self, Element};
use pluginlayout::{ContentModule, Layout, Loading, Placement, check_module_name, content_module_destination, merges_into_main_jar};

use crate::stamps::{self, CompatibleBuildRange};
use crate::structural::{self, Cache, ContentRequest, content_module_descriptor_file_name};

/// The entry of the plugin descriptor in the jar of the descriptor module.
const PLUGIN_DESCRIPTOR: &str = "META-INF/plugin.xml";

/// The request of one `ij_plugin` target, as the bridge rule states it.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct BoundRequest {
    pub(crate) output: PathBuf,
    /// Receives the descriptor after one more round trip, as `--reserialized-output` of the plugin mode.
    pub(crate) reserialized_output: Option<PathBuf>,
    /// Receives the layout file of the plugin.
    pub(crate) layout: PathBuf,
    /// The module whose resource jar holds `META-INF/plugin.xml`.
    pub(crate) descriptor_module: BoundModule,
    /// The bound content modules, in the order of the request.
    pub(crate) content_modules: Vec<BoundModule>,
    pub(crate) skip_unbound_optional_modules: bool,
    pub(crate) build_number_file: PathBuf,
    pub(crate) compatible_build_range: CompatibleBuildRange,
}

/// One module that the plugin binds to a target.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct BoundModule {
    pub(crate) name: String,
    /// The module output jar, which holds the resources of the module.
    pub(crate) jar: PathBuf,
    /// Whether the module packs `packed_deps` with it. Such a module has more than one jar, so it never merges into the
    /// main jar.
    pub(crate) has_packed_deps: bool,
}

/// The three version stamps of the descriptor.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Stamps {
    pub(crate) version: String,
    pub(crate) since_build: String,
    pub(crate) until_build: String,
}

/// Reads the request. Each refusal names the option.
pub(crate) fn parse(mut options: cli::Options) -> Result<BoundRequest> {
    let output = options.require("--out")?.into();
    let reserialized_output = match options.take("--reserialized-output")? {
        Some(value) if value.is_empty() => bail!("--reserialized-output must not be empty"),
        value => value.map(PathBuf::from),
    };
    let layout = options.require("--layout")?.into();
    let descriptor_module = parse_binding("--descriptor-module", &options.require("--descriptor-module")?)?;

    let with_packed_deps: Vec<String> = options.take_all("--content-module-with-packed-deps")?;
    let mut content_modules = Vec::new();
    let mut names = BTreeSet::from([descriptor_module.name.clone()]);
    for value in options.take_all("--content-module")? {
        let mut module = parse_binding("--content-module", &value)?;
        if !names.insert(module.name.clone()) {
            bail!("the module '{}' is bound twice", module.name);
        }
        module.has_packed_deps = with_packed_deps.contains(&module.name);
        content_modules.push(module);
    }
    let mut stated = BTreeSet::new();
    for name in &with_packed_deps {
        if !stated.insert(name.as_str()) {
            bail!("--content-module-with-packed-deps names '{name}' twice");
        }
        if !content_modules.iter().any(|module| module.name == *name) {
            bail!("--content-module-with-packed-deps names '{name}', which no --content-module binds");
        }
    }

    let skip_unbound_optional_modules = options.flag("--skip-unbound-optional-modules")?;
    let build_number_file = options.require("--build-number-file")?.into();
    let compatible_build_range = crate::parse_compatible_build_range(&options.require("--compatible-build-range")?)?;
    options.finish()?;
    Ok(BoundRequest {
        output,
        reserialized_output,
        layout,
        descriptor_module,
        content_modules,
        skip_unbound_optional_modules,
        build_number_file,
        compatible_build_range,
    })
}

/// Reads `<module name>=<jar>`. The cut is at the first `=`, because a module name holds none and a Bazel path can.
fn parse_binding(option: &str, value: &str) -> Result<BoundModule> {
    let Some((name, jar)) = value.split_once('=').filter(|(_, jar)| !jar.is_empty()) else {
        bail!("{option} is '<module>=<jar>', and '{value}' is not");
    };
    check_module_name(name)?;
    Ok(BoundModule {
        name: name.to_owned(),
        jar: jar.into(),
        has_packed_deps: false,
    })
}

/// The stamps of the build number, as the plugin mode computes them. `263.SNAPSHOT` gives the version `263.99999999.0`.
/// `NEWER_WITH_SAME_BASELINE` gives `263.1234` and `263.*` for `263.1234.5`, and the build number for a `.SNAPSHOT` one.
pub(crate) fn resolve_stamps(request: &BoundRequest, build_number: &str) -> Result<Stamps> {
    let (since_build, until_build) = stamps::compatible_platform_version_range(request.compatible_build_range, build_number);
    Ok(Stamps {
        version: stamps::plugin_build_number(build_number)?,
        since_build,
        until_build,
    })
}

/// One `<module>` of `<content>`, after the includes resolved, in the order of the descriptor.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct ContentElement {
    pub(crate) name: String,
    pub(crate) loading: Loading,
}

/// Decides the layout of the content modules, and checks the binding in both directions.
///
/// `states_package` answers whether the descriptor of a bound module states `package`. The writer asks it once for each
/// bound module of `content`. An unbound optional module goes to `skippedModules` with
/// `--skip-unbound-optional-modules`, and every other unbound module fails.
pub(crate) fn plan_layout(
    request: &BoundRequest,
    content: &[ContentElement],
    mut states_package: impl FnMut(&BoundModule) -> Result<bool>,
) -> Result<Layout> {
    let bound: BTreeMap<&str, &BoundModule> = request
        .content_modules
        .iter()
        .map(|module| (module.name.as_str(), module))
        .collect();
    let mut seen = BTreeSet::new();
    let mut content_modules = Vec::with_capacity(content.len());
    let mut skipped_modules = Vec::new();
    for element in content {
        if !seen.insert(element.name.as_str()) {
            bail!("the descriptor names the content module '{}' twice", element.name);
        }
        let Some(module) = bound.get(element.name.as_str()) else {
            if request.skip_unbound_optional_modules && element.loading.is_optional() {
                skipped_modules.push(element.name.clone());
                continue;
            }
            bail!(
                "the descriptor names the {} content module '{}', and the plugin binds no target to it",
                element.loading.as_str(),
                element.name
            );
        };
        let package = states_package(module)?;
        let merged = merges_into_main_jar(element.loading, package, !module.has_packed_deps);
        content_modules.push(ContentModule {
            name: element.name.clone(),
            loading: element.loading,
            placement: if merged {
                Placement::MainJar
            } else {
                Placement::Jar(content_module_destination(&element.name, element.loading))
            },
            separate_jar: package && !merged,
        });
    }
    let unnamed: Vec<&str> = bound.keys().copied().filter(|name| !seen.contains(name)).collect();
    if !unnamed.is_empty() {
        bail!(
            "the plugin binds the content modules [{}], and its descriptor names no such module",
            unnamed.join(", ")
        );
    }
    let layout = Layout {
        version: pluginlayout::VERSION,
        descriptor_module: request.descriptor_module.name.clone(),
        content_modules,
        skipped_modules,
    };
    layout.validate()?;
    Ok(layout)
}

/// Runs the mode: writes the descriptor, the reserialized descriptor when the request names one, and the layout file.
pub(crate) fn run(options: cli::Options) -> Result<()> {
    let request = parse(options)?;
    let module = &request.descriptor_module.name;
    let (descriptor, layout) = patch(&request).with_context(|| format!("could not patch the descriptor (module={module})"))?;
    let mut outputs = vec![(request.output.as_path(), descriptor.clone())];
    if let Some(reserialized_output) = &request.reserialized_output {
        let reserialized =
            crate::reserialize(&descriptor).with_context(|| format!("could not reserialize the descriptor (module={module})"))?;
        outputs.push((reserialized_output.as_path(), reserialized));
    }
    outputs.push((request.layout.as_path(), layout.to_text()?));
    for (file, text) in outputs {
        crate::write_output(file, text.as_bytes())?;
    }
    Ok(())
}

/// The descriptor and the layout of the request. The stages are those of the plugin mode: the round trip, the stamps,
/// the includes and the content modules.
fn patch(request: &BoundRequest) -> Result<(String, Layout)> {
    let build_number = crate::read_text(&request.build_number_file)?.trim().to_owned();
    let stamps = resolve_stamps(request, &build_number)?;
    let cache = seed_cache(request)?;
    let source = descriptor_source(&request.descriptor_module.jar)?;

    let mut element = descriptorxml::read(&source)?;
    stamps::apply(
        &mut element,
        &stamps::Request {
            version: stamps.version,
            since_build: stamps.since_build,
            until_build: stamps.until_build,
            product_descriptor: None,
        },
    );
    structural::resolve_includes(&mut element, &cache)?;
    let content = content_elements(&element)?;
    let layout = plan_layout(request, &content, |module| states_package(&cache, &module.name))?;
    structural::embed_content_modules(
        &mut element,
        &ContentRequest {
            main_module: request.descriptor_module.name.clone(),
            refused: layout.skipped_modules.clone(),
            separate_jar: layout
                .content_modules
                .iter()
                .filter(|module| module.separate_jar)
                .map(|module| module.name.clone())
                .collect(),
            embeds: true,
            embedded: BTreeSet::new(),
            scrambled: BTreeSet::new(),
        },
        &cache,
    )?;
    Ok((descriptorxml::write(&element), layout))
}

/// Reads `META-INF/plugin.xml` from the jar of the descriptor module.
fn descriptor_source(jar: &Path) -> Result<String> {
    let mut jars = crate::Jars::default();
    let data = jars
        .read_entry(jar, PLUGIN_DESCRIPTOR)?
        .with_context(|| format!("{PLUGIN_DESCRIPTOR} is not in {}", jar.display()))?;
    String::from_utf8(data).with_context(|| format!("{PLUGIN_DESCRIPTOR} of {} is not valid UTF-8", jar.display()))
}

/// The descriptor cache of the bound jars: every `.xml` entry by its name, which is its load path. The descriptor
/// module jar comes first, then the content module jars in request order. A name that two jars hold is ambiguous.
fn seed_cache(request: &BoundRequest) -> Result<Cache> {
    let mut found: BTreeMap<String, (Vec<u8>, Vec<String>)> = BTreeMap::new();
    for module in std::iter::once(&request.descriptor_module).chain(&request.content_modules) {
        let jar = crate::open_jar(&module.jar)?;
        for entry in jar.entries().filter(|entry| entry.name.ends_with(".xml")) {
            let holder = module.jar.display().to_string();
            if let Some((_, holders)) = found.get_mut(entry.name) {
                holders.push(holder);
                continue;
            }
            let data = jar
                .data(&entry)
                .with_context(|| format!("{}: cannot read the entry '{}'", module.jar.display(), entry.name))?;
            found.insert(entry.name.to_owned(), (data.into_owned(), vec![holder]));
        }
    }
    let mut cache = Cache::default();
    for (load_path, (data, holders)) in found {
        if holders.len() == 1 {
            cache.insert(load_path, data)?;
        } else {
            cache.insert_ambiguous(load_path, holders);
        }
    }
    Ok(cache)
}

/// The `<module>` elements of every `<content>` of the root, in document order, after the includes resolved.
fn content_elements(root: &Element) -> Result<Vec<ContentElement>> {
    let mut elements = Vec::new();
    for content in root
        .children
        .iter()
        .filter_map(|node| node.as_element())
        .filter(|element| element.name == "content" && element.has_no_namespace())
    {
        for module in content
            .children
            .iter()
            .filter_map(|node| node.as_element())
            .filter(|element| element.name == "module" && element.has_no_namespace())
        {
            let Some(name) = module.attribute("name") else {
                bail!("a <module/> of <content> states no name");
            };
            let loading = Loading::parse(module.attribute("loading")).with_context(|| format!("the content module '{name}'"))?;
            elements.push(ContentElement {
                name: name.to_owned(),
                loading,
            });
        }
    }
    Ok(elements)
}

/// Whether the descriptor `<module>.xml` of a bound content module states `package` on its root.
fn states_package(cache: &Cache, module: &str) -> Result<bool> {
    let file = content_module_descriptor_file_name(module);
    cache.check_unambiguous(&file)?;
    let Some(text) = cache.get(&file) else {
        bail!("{file} of the content module {module} is in no bound jar");
    };
    Ok(descriptorxml::read(text)
        .with_context(|| file.clone())?
        .attribute("package")
        .is_some())
}

#[cfg(test)]
mod tests;
