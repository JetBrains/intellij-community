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
//! The version stamps follow the `ij_plugin` rule. The rule computes `$auto` and `$since_build` during the analysis,
//! and a value that needs the build number is [`BUILD_NUMBER_FROM_FILE`]. The writer reads that value from
//! `--build-number-file`.
//!
//! [`plan_layout`] decides the layout of the content modules. `pluginlayout` states the conventions.

use std::collections::{BTreeMap, BTreeSet};
use std::path::PathBuf;

use anyhow::{Result, bail};
use pluginlayout::{ContentModule, Layout, Loading, Placement, check_module_name, content_module_destination, merges_into_main_jar};

use crate::stamps;

/// The value of `--plugin-version`, `--since-build` or `--until-build` that the build number answers. It is the
/// `$build_number_from_file` marker of `ij_plugin.bzl` and `IjPluginPackager.kt`.
pub(crate) const BUILD_NUMBER_FROM_FILE: &str = "$build_number_from_file";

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
    pub(crate) plugin_version: BuildValue,
    pub(crate) since_build: BuildValue,
    pub(crate) until_build: BuildValue,
    /// Required when a value is [`BuildValue::FromFile`], and refused otherwise.
    pub(crate) build_number_file: Option<PathBuf>,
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

/// A version stamp: a value that the rule states, or the build number.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum BuildValue {
    Stated(String),
    FromFile,
}

impl BuildValue {
    fn parse(name: &str, value: String) -> Result<Self> {
        if value == BUILD_NUMBER_FROM_FILE {
            return Ok(Self::FromFile);
        }
        if value.trim() != value || value.contains(['\n', '\r']) {
            bail!("{name} must not hold white space at an end or a line break: {value:?}");
        }
        Ok(Self::Stated(value))
    }
}

/// The three stamps after the build number replaced each marker.
#[derive(Debug, PartialEq, Eq)]
#[cfg_attr(
    not(test),
    expect(dead_code, reason = "the run of the mode calls it with the descriptor patch over the bound jars")
)]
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
    let plugin_version = BuildValue::parse("--plugin-version", options.require("--plugin-version")?)?;
    let since_build = BuildValue::parse("--since-build", options.require("--since-build")?)?;
    let until_build = BuildValue::parse("--until-build", options.require("--until-build")?)?;
    let reads_build_number = [&plugin_version, &since_build, &until_build].contains(&&BuildValue::FromFile);
    let build_number_file = match (options.take("--build-number-file")?, reads_build_number) {
        (Some(value), true) if !value.is_empty() => Some(PathBuf::from(value)),
        (None, false) => None,
        (_, true) => bail!("--build-number-file is required, because a stamp is {BUILD_NUMBER_FROM_FILE}"),
        (Some(_), false) => bail!("--build-number-file is stated, and no stamp is {BUILD_NUMBER_FROM_FILE}"),
    };
    options.finish()?;
    Ok(BoundRequest {
        output,
        reserialized_output,
        layout,
        descriptor_module,
        content_modules,
        skip_unbound_optional_modules,
        plugin_version,
        since_build,
        until_build,
        build_number_file,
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

/// Replaces each [`BuildValue::FromFile`] with the build number, as `IjPluginPackager.kt` does. The plugin version
/// takes the build number through [`stamps::plugin_build_number`], so `263.SNAPSHOT` gives `263.99999999.0`.
#[cfg_attr(
    not(test),
    expect(dead_code, reason = "the run of the mode calls it with the descriptor patch over the bound jars")
)]
pub(crate) fn resolve_stamps(request: &BoundRequest, build_number: Option<&str>) -> Result<Stamps> {
    let number = || match build_number {
        Some(number) => Ok(number),
        None => bail!("a stamp is {BUILD_NUMBER_FROM_FILE}, and the request reads no build number"),
    };
    let stated = |value: &BuildValue| -> Result<String> {
        match value {
            BuildValue::Stated(value) => Ok(value.clone()),
            BuildValue::FromFile => Ok(number()?.to_owned()),
        }
    };
    let version = match &request.plugin_version {
        BuildValue::Stated(value) => value.clone(),
        BuildValue::FromFile => stamps::plugin_build_number(number()?)?,
    };
    Ok(Stamps {
        version,
        since_build: stated(&request.since_build)?,
        until_build: stated(&request.until_build)?,
    })
}

/// One `<module>` of `<content>`, after the includes resolved, in the order of the descriptor.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(
    not(test),
    expect(dead_code, reason = "the run of the mode calls it with the descriptor patch over the bound jars")
)]
pub(crate) struct ContentElement {
    pub(crate) name: String,
    pub(crate) loading: Loading,
}

/// Decides the layout of the content modules, and checks the binding in both directions.
///
/// `states_package` answers whether the descriptor of a bound module states `package`. The writer asks it once for each
/// bound module of `content`. An unbound optional module goes to `skippedModules` with
/// `--skip-unbound-optional-modules`, and every other unbound module fails.
#[cfg_attr(
    not(test),
    expect(dead_code, reason = "the run of the mode calls it with the descriptor patch over the bound jars")
)]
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

/// Runs the mode. The contract is fixed, and the descriptor patch over the bound jars comes next.
pub(crate) fn run(options: cli::Options) -> Result<()> {
    let request = parse(options)?;
    bail!(
        "the --bound-modules mode parses its request, and it does not write {} yet",
        request.output.display()
    )
}

#[cfg(test)]
mod tests;
