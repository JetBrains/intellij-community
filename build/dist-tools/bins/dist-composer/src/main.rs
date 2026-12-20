// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `dist-composer` assembles the components of a distribution into one tree, or into launch metadata only.
//! Then it writes the files that start the IDE.
//!
//! The rule `intellij_components_dist` runs it with `--composition-spec`, `--output-dir`, `--ide-config`,
//! `--fingerprint` and an optional `--trace-file`, each in the `--key=value` form. A full distribution also needs
//! `--mac-binaries`, which gets the Mach-O files of the home, see [`mac_binaries`]. Launch metadata can also name
//! `--core-classpath-file` and `--plugin-classpath-file`, which get a copy of the two metadata files of the output.
//! An optional `--home-prefix` names one directory below the output, such as `Contents` for a macOS app. Then the
//! composer writes every file below that directory, and `DevIdeConfig` names it as the home. Every failure exits with 1.
//!
//! The composer owns the composition of the component contract. [`spec`] reads the composition spec and the source
//! bindings. [`compose`] checks the components and their destinations, then [`merge`] copies the files of a full
//! distribution. [`compose`] then checks the launch class path of the copied `product-info.json`. [`local_layout`]
//! writes the layout of launch metadata. [`plugin_classpath`] joins the plugin
//! records, [`embedded_descriptors`] keeps their embedded descriptors in step with the replaced jars, [`fingerprint`]
//! computes fingerprint v5, and [`ide_config`] writes the file of `DevIdeConfig`.
//! [`placement`] checks the home placement of the spec against the manifests. A full distribution can name replacement
//! files, which take the place of the bytes of component files, see [`spec::read_replacements`].
//!
//! The rule `context_plugin_dir` runs it with `--context-plugin-executables` and one `--component-manifest` per plugin
//! component. Then the composer composes nothing and writes only the executable list of the pool, see
//! [`context_plugins`]. With `--context-plugin-tree`, `--tree-prefix` and one `--component-manifest`, it writes one
//! subtree of the plugin directory of a component as a directory artifact, see [`context_plugin_tree`].

use std::ffi::OsString;
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, bail};
use component::{classpath, manifest, paths};

use crate::compose::{ComposeOptions, DevBuildComponent, ResolvedLayoutOutput};

mod compose;
mod context_plugin_tree;
mod context_plugins;
mod embedded_descriptors;
mod fingerprint;
mod ide_config;
mod local_layout;
mod mac_binaries;
mod merge;
mod placement;
mod plugin_classpath;
mod spec;

#[cfg(test)]
mod test_support;
#[cfg(test)]
mod tests;

/// The service name and the root span name. The measurement notes read the root span by this name.
const JOB_NAME: &str = "compose distribution";

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool. It returns 0 when the composition succeeds and 1 for every failure.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let Some(mut options) = cli::ok_or_report(errors, cli::parse(args)) else {
        return 1;
    };
    let Some(tree) = cli::ok_or_report(errors, optional_path(&mut options, "--context-plugin-tree")) else {
        return 1;
    };
    if let Some(output) = tree {
        return cli::exit_code(errors, write_context_plugin_tree(options, &output), 1);
    }
    let Some(executables) = cli::ok_or_report(errors, optional_path(&mut options, "--context-plugin-executables")) else {
        return 1;
    };
    if let Some(output) = executables {
        return cli::exit_code(errors, write_context_plugin_executables(options, &output), 1);
    }
    let Some(trace_file) = cli::ok_or_report(errors, optional_path(&mut options, "--trace-file")) else {
        return 1;
    };
    trace::run_traced(JOB_NAME, trace_file.as_deref(), 1, errors, |tracer, errors| {
        let root = tracer.span(JOB_NAME);
        let result = compose_distribution(options, &root);
        root.end_after(&result);
        cli::exit_code(errors, result, 1)
    })
}

/// The absolute path of an option, or `None` when the option is absent or empty.
///
/// Every option has the `--key=value` form, because the Starlark caller writes no other form. An empty value is an
/// absent option.
fn optional_path(options: &mut cli::Options, name: &str) -> Result<Option<PathBuf>> {
    match options.take(name)? {
        Some(value) if !value.is_empty() => paths::absolute_path(&value).map(Some),
        _ => Ok(None),
    }
}

/// Writes the executable list of a context plugin pool to `output`, from the manifests of the `--component-manifest`
/// options. It refuses every other option.
fn write_context_plugin_executables(mut options: cli::Options, output: &Path) -> Result<()> {
    let manifests = options
        .take_all("--component-manifest")?
        .iter()
        .map(paths::absolute_path)
        .collect::<Result<Vec<_>>>()?;
    options.finish()?;
    context_plugins::write_executables(output, &manifests)
}

/// Writes the subtree `--tree-prefix` of one component of a context plugin pool into the tree artifact `output`, see
/// [`context_plugin_tree`]. It refuses every other option.
fn write_context_plugin_tree(mut options: cli::Options, output: &Path) -> Result<()> {
    let tree_prefix = options.require("--tree-prefix")?;
    let manifest = required_path(&mut options, "--component-manifest")?;
    options.finish()?;
    context_plugin_tree::write_tree(output, &tree_prefix, &manifest)
}

fn required_path(options: &mut cli::Options, name: &str) -> Result<PathBuf> {
    paths::absolute_path(options.require(name)?)
}

/// Checks the composition spec first, then the output options, the unknown options, the source bindings and each
/// component manifest. It removes the output directory only after all of these checks pass.
fn compose_distribution(mut options: cli::Options, root: &trace::Span) -> Result<()> {
    let spec_file = required_path(&mut options, "--composition-spec")?;
    let spec = spec::read_composition_spec(&spec_file)?;
    let output_dir_raw = options.require("--output-dir")?;
    let output_dir = paths::absolute_path(&output_dir_raw)?;
    let ide_config = required_path(&mut options, "--ide-config")?;
    let fingerprint_file = required_path(&mut options, "--fingerprint")?;
    let mac_binaries_file = optional_path(&mut options, "--mac-binaries")?;
    let resolved_layout_file = optional_path(&mut options, "--resolved-layout")?;
    let core_classpath_file = optional_path(&mut options, "--core-classpath-file")?;
    let plugin_classpath_file = optional_path(&mut options, "--plugin-classpath-file")?;
    let home_prefix = options.take("--home-prefix")?.unwrap_or_default();
    let home = home_directory(&output_dir, (!home_prefix.is_empty()).then_some(home_prefix.as_str()))?;
    options.finish()?;
    root.tag("componentCount", spec.components.len());

    if resolved_layout_file.is_some() && spec.source_runfiles.is_some() {
        bail!("Local launch metadata must not name --resolved-layout");
    }
    let home_exec_path = {
        let dir = output_dir_raw.replace('\\', "/");
        if home_prefix.is_empty() {
            dir
        } else {
            format!("{dir}/{home_prefix}")
        }
    };

    let mut bindings = match (&spec.source_runfiles, &spec.source_bindings) {
        (Some(_), Some(_)) => bail!("Local launch metadata must not expand source bindings"),
        (Some(_), None) => None,
        (None, Some(bindings)) => Some(spec::read_source_bindings(bindings, &spec.components)?),
        // The Starlark caller always gives source bindings to a full distribution, so the composer needs no other
        // source.
        (None, None) => {
            bail!(
                "The composition spec {} requests a full distribution without source bindings, \
                 and the composer does not support that",
                spec_file.display()
            );
        }
    };
    match (&bindings, &mac_binaries_file) {
        (Some(_), None) => bail!("A full distribution requires --mac-binaries"),
        (None, Some(_)) => bail!("Local launch metadata must not name --mac-binaries"),
        _ => {}
    }
    let mut components = Vec::with_capacity(spec.components.len());
    for entry in &spec.components {
        // A component resolves the paths of its entries against the working directory. That is the execution root
        // where its action staged them, so nothing becomes absolute here for it.
        let manifest_file = paths::absolute_path(&entry.manifest)?;
        let mut component = DevBuildComponent::new(manifest::read_component_manifest(&manifest_file)?);
        if let Some(part) = &entry.plugin_classpath_part {
            component.plugin_classpath_part = Some(paths::absolute_path(part)?);
        }
        if let Some(bindings) = &mut bindings {
            // `read_source_bindings` refuses a repeated manifest, so each component takes its own bindings.
            component.source_bindings = bindings.remove(&entry.manifest);
        }
        components.push(component);
    }
    let replacements = spec::read_replacements(&spec, &spec_file)?;
    if let Some(placement) = &spec.placement {
        let manifests: Vec<&manifest::ComponentManifest> = components.iter().map(|component| &component.manifest).collect();
        placement::check_placement(&manifests, placement)?;
    }

    remove_output(&output_dir)?;
    let compose_options = ComposeOptions {
        platform_prefix: spec.platform_prefix,
        plugin_classpath_prefix: match &spec.plugin_classpath_prefix {
            Some(prefix) => Some(paths::absolute_path(prefix)?),
            None => None,
        },
        expected_components: spec.expected_components,
        additional_modules: spec.additional_modules,
        bundled_modules: spec.bundled_modules,
        source_runfiles: match &spec.source_runfiles {
            Some(runfiles) => Some(compose::absolute_keys(runfiles)?),
            None => None,
        },
        source_directory_runfiles: Some(compose::absolute_keys(&spec.source_directory_runfiles)?),
        replacements,
        resolved_layout: resolved_layout_file.map(|file| ResolvedLayoutOutput {
            file,
            home_prefix: home_prefix.clone(),
            home_exec_path,
        }),
    };
    let home = home.as_path();
    let result = compose::compose_components(&components, home, &compose_options, root)?;
    for (file, content) in [
        (
            home.join("core-classpath.txt"),
            classpath::core_classpath_text(&result.core_class_path),
        ),
        (home.join("fingerprint.txt"), result.fingerprint.clone()),
        (fingerprint_file, result.fingerprint.clone()),
    ] {
        fs::write(&file, content).with_context(|| file.display().to_string())?;
    }
    if let Some(file) = &mac_binaries_file {
        let manifests: Vec<&manifest::ComponentManifest> = components.iter().map(|component| &component.manifest).collect();
        mac_binaries::write_mac_binaries(file, &manifests)?;
    }
    for (copy, name) in [
        (core_classpath_file, "core-classpath.txt"),
        (plugin_classpath_file, component::plugin_classpath::PLUGIN_CLASSPATH),
    ] {
        if let Some(copy) = copy {
            let file = home.join(paths::from_slash(name).as_ref());
            fs::copy(&file, &copy).with_context(|| format!("copy {} to {}", file.display(), copy.display()))?;
        }
    }
    ide_config::write_dev_ide_config(
        &ide_config,
        home,
        &result.main_class,
        &result.platform_prefix,
        &result.additional_modules,
        &result.bundled_modules,
    )
}

/// The home of the IDE: `output_dir`, or its child `prefix` when the option names one.
///
/// The prefix is one directory name, such as `Contents` for a macOS app. An empty value is an absent option.
fn home_directory(output_dir: &Path, prefix: Option<&str>) -> Result<PathBuf> {
    let Some(prefix) = prefix.filter(|prefix| !prefix.is_empty()) else {
        return Ok(output_dir.to_path_buf());
    };
    if prefix.contains('/') || distpath::validate_relative_path(prefix).is_err() {
        bail!("--home-prefix must be one directory name, not {prefix:?}");
    }
    Ok(output_dir.join(prefix))
}

/// Removes the output of an earlier run. Bazel creates the declared output directory before the action runs.
fn remove_output(output_dir: &Path) -> Result<()> {
    let removed = match fs::symlink_metadata(output_dir) {
        Ok(metadata) if metadata.is_dir() => fs::remove_dir_all(output_dir),
        Ok(_) => fs::remove_file(output_dir),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error),
    };
    removed.with_context(|| output_dir.display().to_string())
}
